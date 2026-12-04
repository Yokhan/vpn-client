package com.yokhan.gates.windows.service

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.yokhan.gates.windows.service.wfp.AtomicDynamicRuleSession
import com.yokhan.gates.windows.service.wfp.InstalledWfpRule
import com.yokhan.gates.windows.service.wfp.WfpAction
import com.yokhan.gates.windows.service.wfp.WfpAleLayer
import com.yokhan.gates.windows.service.wfp.WfpGuardBackend
import com.yokhan.gates.windows.service.wfp.WfpInspection
import com.yokhan.gates.windows.service.wfp.WfpPolicy
import com.yokhan.gates.windows.service.wfp.WfpPolicyPlanner
import com.yokhan.gates.windows.service.wfp.WfpScope
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.file.Path
import java.util.Base64
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class LoopbackIpcIntegrationTest {

    @Test
    fun realLoopbackServerServesConcurrentReadOnlyQueriesWhileSlowStartIsRunning() {
        val enteredLaunch = CountDownLatch(1)
        val releaseLaunch = CountDownLatch(1)
        val launcher = object : TunnelLauncher {
            var persisted: ValidatedSingBoxConfig? = null
            override fun persistConfig(config: ValidatedSingBoxConfig) { persisted = config }
            override fun loadPersistedConfig(): ValidatedSingBoxConfig? = persisted
            override fun clearPersistedConfig() { persisted = null }
            override fun launch(config: ValidatedSingBoxConfig): TunnelChild {
                enteredLaunch.countDown()
                check(releaseLaunch.await(5, TimeUnit.SECONDS)) { "Timed out waiting to release slow start" }
                return CountingTunnelChild()
            }
        }
        val supervisor = SerializedTunnelSupervisor(launcher)
        val handler = SerializedServiceHandler(supervisor, TEST_TOKEN)
        val server = LoopbackControlServer(handler, port = 0)
        val serverThread = thread(name = "test-loopback-server", isDaemon = true) { server.runForever() }

        try {
            val port = server.awaitBoundPort()
            val configJson = """{"inbounds":[{"type":"tun"}],"outbounds":[{"type":"direct","tag":"default"}]}"""
            val encodedConfig = Base64.getUrlEncoder().withoutPadding().encodeToString(configJson.toByteArray())

            var startResponse: String? = null
            val startThread = thread(name = "test-slow-start", isDaemon = true) {
                startResponse = sendLoopbackCommand(port, "START_TUNNEL", encodedConfig, readTimeoutMillis = 5_000)
            }
            assertTrue(enteredLaunch.await(3, TimeUnit.SECONDS), "START_TUNNEL did not reach launch()")

            // Fire 12 concurrent read-only requests across STATUS, CONFIG_DIGEST, and PROTECTION_STATUS
            // while START_TUNNEL is blocked inside launch(). None of them should starve or reset!
            val pool = Executors.newFixedThreadPool(12)
            try {
                val futures = (0 until 12).map { index ->
                    pool.submit<String> {
                        val command = when (index % 3) {
                            0 -> "STATUS"
                            1 -> "CONFIG_DIGEST"
                            else -> "PROTECTION_STATUS"
                        }
                        sendLoopbackCommand(port, command, "", readTimeoutMillis = 2_000)
                    }
                }
                val responses = futures.map { it.get(3, TimeUnit.SECONDS) }
                responses.forEachIndexed { index, response ->
                    when (index % 3) {
                        0 -> assertEquals("2|OK|STOPPED", response)
                        1 -> assertTrue(response.startsWith("2|OK|"), "Unexpected digest response: $response")
                        else -> assertEquals("2|OK|DISABLED", response)
                    }
                }
            } finally {
                pool.shutdownNow()
            }

            releaseLaunch.countDown()
            startThread.join(5_000)
            assertFalse(startThread.isAlive, "START_TUNNEL thread did not finish")
            assertEquals("2|OK|STARTED", startResponse)
            assertEquals("2|OK|RUNNING", sendLoopbackCommand(port, "STATUS", "", readTimeoutMillis = 2_000))
        } finally {
            releaseLaunch.countDown()
            server.close()
            serverThread.join(2_000)
        }
    }

    @Test
    fun worstCaseStartTimeoutBudgetIsStrictlyBelowClientReadTimeout() {
        val budgetMs = maxStartTimeoutBudgetMillis()
        assertTrue(budgetMs < MAX_START_TIMEOUT_BUDGET_LIMIT_MILLIS, "Expected start budget < 25s, got ${budgetMs}ms")
        assertTrue(budgetMs < 30_000L, "Expected start budget strictly below 30s client read timeout, got ${budgetMs}ms")
        assertTrue(CONTROL_BACKLOG >= 32, "Expected TCP backlog >= 32, got $CONTROL_BACKLOG")
    }

    @Test
    fun passiveDiagnosticsSnapshotAndStateNeverBlockOrMutateWfp() {
        val blockCalls = AtomicInteger(0)
        val children = mutableListOf<CountingTunnelChild>()
        val launcher = object : TunnelLauncher {
            override fun launch(config: ValidatedSingBoxConfig): TunnelChild =
                CountingTunnelChild().also(children::add)
            override fun blockProtection() { blockCalls.incrementAndGet() }
            override fun protectionStatus(): ProtectionStatus = ProtectionStatus.ARMED
        }
        val supervisor = SerializedTunnelSupervisor(launcher)
        val guarded = ValidatedSingBoxConfig(
            """{"inbounds":[{"type":"tun","address":["10.0.0.1/30"]}],"outbounds":[{"type":"direct","tag":"default"}]}""",
            SelectedAppProtection(listOf("C:\\Apps\\browser.exe")),
        )
        assertEquals(TunnelStartResult.Started, supervisor.start(guarded))
        blockCalls.set(0)

        // Simulate child crash before reconcile() runs
        children.single().alive = false
        val snapshot = supervisor.diagnosticsSnapshot()
        assertNotNull(snapshot)
        assertFalse(snapshot.runtimeAlive)
        assertEquals(TunnelSupervisorState.STOPPED, supervisor.state())
        assertEquals(0, blockCalls.get(), "Passive diagnosticsSnapshot/state must never mutate WFP state")

        // Dedicated reconcile() handles dead-child WFP blocking and recovery
        assertEquals(TunnelReconcileResult.RESTARTED, supervisor.reconcile())
        assertTrue(blockCalls.get() >= 1, "reconcile() must block WFP protection on dead protected child")
        assertEquals(2, children.size)
        assertTrue(children.last().alive)
    }

    @Test
    fun stopAndPreserveSidecarReplacementInvokeRequestStopAtMostOncePerChild() {
        val children = mutableListOf<CountingTunnelChild>()
        val launcher = object : TunnelLauncher {
            override fun launch(config: ValidatedSingBoxConfig): TunnelChild =
                CountingTunnelChild().also(children::add)
        }
        val supervisor = SerializedTunnelSupervisor(launcher)
        val sharedSidecar = XhttpSidecarSpec(
            outboundTag = "xhttp",
            executableName = "xray.exe",
            executableSha256 = "a".repeat(64),
            listenPort = 2090,
            required = true,
            xrayConfigJson = "{}",
        )
        val config1 = ValidatedSingBoxConfig("""{"route":1}""", sidecar = sharedSidecar)
        val config2 = ValidatedSingBoxConfig("""{"route":2}""", sidecar = sharedSidecar)

        assertEquals(TunnelStartResult.Started, supervisor.start(config1))
        assertEquals(TunnelStartResult.Restarted, supervisor.start(config2))
        assertEquals(1, children[0].stopRequests.get(), "preserveSidecar replacement must call requestStop() once")

        assertEquals(TunnelStopResult.Stopped, supervisor.stop())
        assertEquals(1, children[1].stopRequests.get(), "stop() must call requestStop() once")
    }

    @Test
    fun alreadyRunningVerifiesProtectionPolicyAndRepairsOrFailsOnTampering() {
        val guarded = ValidatedSingBoxConfig(
            """{"inbounds":[{"type":"tun","address":["10.0.0.1/30"]}],"outbounds":[{"type":"direct","tag":"default"}]}""",
            SelectedAppProtection(listOf("C:\\Apps\\browser.exe")),
        )
        var currentStatus = ProtectionStatus.DISABLED
        var armCalls = 0
        var permitCalls = 0
        var stayTampered = false
        val launcher = object : TunnelLauncher {
            override fun launch(config: ValidatedSingBoxConfig): TunnelChild = CountingTunnelChild()
            override fun armProtection(config: ValidatedSingBoxConfig) {
                armCalls += 1
                if (!stayTampered) currentStatus = ProtectionStatus.BLOCKED
            }
            override fun permitProtection(
                config: ValidatedSingBoxConfig,
                confirmChildAlive: () -> Unit,
            ): ProtectionPermitResult {
                confirmChildAlive()
                permitCalls += 1
                if (!stayTampered) currentStatus = ProtectionStatus.ARMED
                return ProtectionPermitResult.PERMITTED
            }
            override fun blockProtection() {
                if (!stayTampered) currentStatus = ProtectionStatus.BLOCKED
            }
            override fun protectionStatus(): ProtectionStatus = currentStatus
        }
        val supervisor = SerializedTunnelSupervisor(launcher)
        assertEquals(TunnelStartResult.Started, supervisor.start(guarded))
        assertEquals(1, armCalls)
        assertEquals(1, permitCalls)

        // Healthy ARMED state -> fast-path AlreadyRunning without extra re-arm
        assertEquals(TunnelStartResult.AlreadyRunning, supervisor.start(guarded))
        assertEquals(1, armCalls)
        assertEquals(1, permitCalls)

        // Tampered WFP state (rules dropped -> ERROR) -> AlreadyRunning repairs via arm + permit
        currentStatus = ProtectionStatus.ERROR
        assertEquals(TunnelStartResult.AlreadyRunning, supervisor.start(guarded))
        assertEquals(2, armCalls)
        assertEquals(2, permitCalls)
        assertEquals(ProtectionStatus.ARMED, currentStatus)

        // Persistent tampering (cannot restore ARMED) -> fails closed instead of returning AlreadyRunning
        stayTampered = true
        currentStatus = ProtectionStatus.ERROR
        assertFailsWith<IOException> { supervisor.start(guarded) }
    }

    @Test
    fun restorePersistedLogsAndRecordsWfpRestoreFailuresInsteadOfSwallowingSilently() {
        val standing = SelectedAppProtection(listOf("C:\\Apps\\browser.exe"))
        val launcher = object : TunnelLauncher {
            override fun launch(config: ValidatedSingBoxConfig): TunnelChild = CountingTunnelChild()
            override fun loadStandingProtection(): SelectedAppProtection = standing
            override fun armProtection(config: ValidatedSingBoxConfig) {
                throw IllegalStateException("WFP FwpmFilterAdd0 failed with HRESULT 0x80320001")
            }
        }
        val supervisor = SerializedTunnelSupervisor(launcher)

        assertFalse(supervisor.restorePersisted())
        val error = supervisor.lastProtectionRestoreError
        assertNotNull(error, "Standing protection restore failure must be recorded, not swallowed")
        assertTrue(error.contains("HRESULT 0x80320001"), "Expected HRESULT detail in recorded error, got: $error")
    }

    @Test
    fun wfpProtectionStatusWithoutPolicyRejectsIncompleteSingleLayerRules() {
        val backend = InspectOnlyBackend()
        val protection = WfpSelectedAppProtection(
            coreExecutablePath = "C:\\Program Files\\GATES\\sing-box.exe",
            installationAlias = "GATES-test",
            backendFactory = { backend },
        )

        // Empty -> DISABLED
        backend.rules = emptyList()
        assertEquals(ProtectionStatus.DISABLED, protection.status())

        // IPv4-only persistent block (missing IPv6!) -> ERROR
        backend.rules = listOf(
            InstalledWfpRule(UUID.randomUUID(), WfpAction.BLOCK, true, WfpAleLayer.AUTH_CONNECT_V4, "selected-app-block"),
        )
        assertEquals(ProtectionStatus.ERROR, protection.status())

        // IPv6-only persistent block (missing IPv4!) -> ERROR
        backend.rules = listOf(
            InstalledWfpRule(UUID.randomUUID(), WfpAction.BLOCK, true, WfpAleLayer.AUTH_CONNECT_V6, "selected-app-block"),
        )
        assertEquals(ProtectionStatus.ERROR, protection.status())

        // Both IPv4 and IPv6 outbound persistent blocks, no stray rules -> BLOCKED
        backend.rules = listOf(
            InstalledWfpRule(UUID.randomUUID(), WfpAction.BLOCK, true, WfpAleLayer.AUTH_CONNECT_V4, "selected-app-block"),
            InstalledWfpRule(UUID.randomUUID(), WfpAction.BLOCK, true, WfpAleLayer.AUTH_CONNECT_V6, "selected-app-block"),
        )
        assertEquals(ProtectionStatus.BLOCKED, protection.status())

        // Complete persistent blocks PLUS stray dynamic permit -> ERROR
        backend.rules = listOf(
            InstalledWfpRule(UUID.randomUUID(), WfpAction.BLOCK, true, WfpAleLayer.AUTH_CONNECT_V4, "selected-app-block"),
            InstalledWfpRule(UUID.randomUUID(), WfpAction.BLOCK, true, WfpAleLayer.AUTH_CONNECT_V6, "selected-app-block"),
            InstalledWfpRule(UUID.randomUUID(), WfpAction.PERMIT, false, WfpAleLayer.AUTH_CONNECT_V4, "selected-app-verified-tun"),
        )
        assertEquals(ProtectionStatus.ERROR, protection.status())
    }

    @Test
    fun atomicDynamicRuleSessionAddsBeforeDeletingInSingleTransactionAndPreservesOnFailure() {
        val ops = mutableListOf<String>()
        val committedRules = linkedSetOf<UUID>()
        var openCount = 0
        var closeCount = 0
        var failOnAddKey: UUID? = null

        val controller = AtomicDynamicRuleSession(
            openSession = {
                openCount += 1
                "session-$openCount"
            },
            closeSession = {
                closeCount += 1
                committedRules.clear()
            },
            inTransaction = { _, body ->
                val staged = linkedSetOf<UUID>().apply { addAll(committedRules) }
                ops += "tx-begin"
                try {
                    body()
                    ops += "tx-commit"
                } catch (failure: Throwable) {
                    committedRules.clear()
                    committedRules.addAll(staged)
                    ops += "tx-abort"
                    throw failure
                }
            },
            addRule = { _, rule ->
                ops += "add:${rule.key}"
                if (rule.key == failOnAddKey) throw IllegalStateException("simulated BFE error")
                committedRules += rule.key
            },
            deleteRuleByKey = { _, key ->
                ops += "del:$key"
                committedRules -= key
            },
        )

        val policy1 = WfpPolicy(
            scope = WfpScope.SelectedExecutables(listOf("C:\\Apps\\browser.exe")),
            bypassAbsoluteExePaths = emptyList(),
            coreAbsoluteExePath = "C:\\GATES\\sing-box.exe",
            verifiedTunLuid = 10L,
        )
        val policy2 = policy1.copy(verifiedTunLuid = 20L)
        val rules1 = WfpPolicyPlanner.plan(policy1).filterNot { it.persistent }
        val rules2 = WfpPolicyPlanner.plan(policy2).filterNot { it.persistent }

        controller.replace(rules1)
        assertEquals(1, openCount)
        assertEquals(0, closeCount)
        assertEquals(rules1.map { it.key }.toSet(), committedRules)

        // Replacing rules2 reuses the same dynamic session and adds new rules BEFORE deleting old ones
        ops.clear()
        controller.replace(rules2)
        assertEquals(1, openCount)
        assertEquals(0, closeCount)
        val lastAddIndex = ops.indexOfLast { it.startsWith("add:") }
        val firstDelIndex = ops.indexOfFirst { it.startsWith("del:") }
        assertTrue(lastAddIndex in 0 until firstDelIndex, "New dynamic rules must be added before stale rules are deleted: $ops")
        assertEquals(rules2.map { it.key }.toSet(), committedRules)

        // If replacement fails mid-transaction, transaction aborts and previous rules remain intact
        val policy3 = policy1.copy(verifiedTunLuid = 30L)
        val rules3 = WfpPolicyPlanner.plan(policy3).filterNot { it.persistent }
        failOnAddKey = rules3.first().key
        ops.clear()
        assertFailsWith<IllegalStateException> { controller.replace(rules3) }
        assertEquals(0, closeCount, "Failed dynamic replacement must not close the active dynamic session")
        assertTrue("tx-abort" in ops)
        assertFalse(ops.any { it.startsWith("del:") }, "No stale rules may be deleted when adding fails")
        assertEquals(rules2.map { it.key }.toSet(), committedRules)
        assertEquals(rules2.map { it.key }.toSet(), controller.activeKeys())

        // Empty list closes dynamic session cleanly
        controller.replace(emptyList())
        assertEquals(1, closeCount)
        assertTrue(committedRules.isEmpty())
    }

    @Test
    fun win32ProcessJobStructLayoutAndAttachmentLifecycleAreValid() {
        val info = Win32ProcessJob.JobObjectExtendedLimitInformation()
        val expectedBasicSize = if (Native.SIZE_T_SIZE == 8) 64 else 48
        val expectedTotalSize = if (Native.SIZE_T_SIZE == 8) 144 else 112
        assertEquals(expectedBasicSize, info.basicLimitInformation.size())
        assertEquals(16, info.basicLimitInformation.offsetOf("limitFlags"))
        assertEquals(expectedBasicSize, info.offsetOf("ioInfo"))
        assertEquals(expectedBasicSize + 48, info.offsetOf("processMemoryLimit"))
        assertEquals(expectedTotalSize, info.size())

        val events = Collections.synchronizedList(mutableListOf<String>())
        val fakeJobHandle = Pointer.createConstant(0x1001L)
        val fakeProcHandle = Pointer.createConstant(0x2002L)
        val fakeApi = object : Win32ProcessJob.Kernel32JobApi {
            override fun CreateJobObjectW(jobAttributes: Pointer?, name: WString?): Pointer {
                events += "create"
                return fakeJobHandle
            }

            override fun SetInformationJobObject(
                job: Pointer,
                jobObjectInformationClass: Int,
                jobObjectInformation: Pointer,
                jobObjectInformationLength: Int,
            ): Boolean {
                assertEquals(Win32ProcessJob.JOB_OBJECT_EXTENDED_LIMIT_INFORMATION_CLASS, jobObjectInformationClass)
                assertEquals(expectedTotalSize, jobObjectInformationLength)
                assertEquals(
                    Win32ProcessJob.JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE,
                    jobObjectInformation.getInt(16L),
                )
                events += "setInfo"
                return true
            }

            override fun OpenProcess(desiredAccess: Int, inheritHandle: Boolean, processId: Int): Pointer {
                assertEquals(Win32ProcessJob.PROCESS_JOB_ASSIGN_ACCESS, desiredAccess)
                assertFalse(inheritHandle)
                events += "open:$processId"
                return fakeProcHandle
            }

            override fun AssignProcessToJobObject(job: Pointer, process: Pointer): Boolean {
                assertEquals(fakeJobHandle, job)
                assertEquals(fakeProcHandle, process)
                events += "assign"
                return true
            }

            override fun CloseHandle(handle: Pointer): Boolean {
                events += if (handle == fakeProcHandle) "closeProc" else "closeJob"
                return true
            }
        }

        val job = Win32ProcessJob(isWindowsProvider = { true }, apiFactory = { fakeApi })
        assertTrue(job.attachPid(4242))
        job.close()
        assertEquals(listOf("create", "setInfo", "open:4242", "assign", "closeProc", "closeJob"), events)
    }

    @Test
    fun stopStaleExecutableProcessesMatchesOnlyTargetAndEscalatesToDestroyForcibly() {
        var nowNanos = 0L
        var sleeps = 0
        val targetPath = Path.of("C:\\Program Files\\GATES\\sing-box.exe")
        val stubborn = FakeManagedHandle(pid = 1001L, command = targetPath.toString(), dieOnGraceful = false)
        val unrelated = FakeManagedHandle(pid = 1002L, command = "C:\\Windows\\System32\\notepad.exe", dieOnGraceful = true)
        val self = FakeManagedHandle(pid = 9999L, command = targetPath.toString(), dieOnGraceful = true)

        val stopped = stopStaleExecutableProcesses(
            executable = targetPath,
            gracefulWaitMillis = 100L,
            forceWaitMillis = 100L,
            pollIntervalMillis = 25L,
            currentPid = 9999L,
            enumerateProcesses = { listOf(stubborn, unrelated, self) },
            sleepMillis = {
                sleeps += 1
                nowNanos += TimeUnit.MILLISECONDS.toNanos(it)
            },
            nowNanos = { nowNanos },
        )

        assertEquals(1, stopped)
        assertEquals(1, stubborn.destroyCalls)
        assertEquals(1, stubborn.destroyForciblyCalls)
        assertFalse(stubborn.isAlive)
        assertEquals(0, unrelated.destroyCalls)
        assertEquals(0, self.destroyCalls)
        assertTrue(sleeps > 0)

        // When no matching stale processes exist, zero sleep occurs
        val sleepsBefore = sleeps
        assertEquals(
            0,
            stopStaleExecutableProcesses(
                executable = targetPath,
                currentPid = 9999L,
                enumerateProcesses = { listOf(unrelated, self) },
                sleepMillis = { sleeps += 1 },
            ),
        )
        assertEquals(sleepsBefore, sleeps)
    }

    private fun sendLoopbackCommand(
        port: Int,
        command: String,
        payload: String,
        readTimeoutMillis: Int,
    ): String {
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", port), 2_000)
            socket.soTimeout = readTimeoutMillis
            val input = DataInputStream(socket.getInputStream())
            val output = DataOutputStream(socket.getOutputStream())

            val clientNonce = ControlAuthentication.newNonce()
            writeFrame(output, ControlAuthentication.hello(clientNonce))
            val challenge = readLengthPrefixedFrame(input)
            val (serverNonce, serverProof) = requireNotNull(ControlAuthentication.parseChallenge(challenge)) {
                "Invalid server challenge: $challenge"
            }
            val expectedServerProof = ControlAuthentication.serverProof(TEST_TOKEN, clientNonce, serverNonce)
            assertTrue(ControlAuthentication.matches(expectedServerProof, serverProof))

            val clientProof = ControlAuthentication.clientProof(TEST_TOKEN, clientNonce, serverNonce)
            writeFrame(output, "$CURRENT_PROTOCOL_VERSION|$clientProof|$command|$payload")
            return readLengthPrefixedFrame(input)
        }
    }

    private fun writeFrame(output: DataOutputStream, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        output.writeInt(bytes.size)
        output.write(bytes)
        output.flush()
    }

    private class CountingTunnelChild : TunnelChild {
        @Volatile var alive = true
        val stopRequests = AtomicInteger(0)

        override fun isAlive(): Boolean = alive

        override fun requestStop() {
            stopRequests.incrementAndGet()
            alive = false
        }

        override fun awaitStopped(timeoutMillis: Long): Boolean = !alive
    }

    private class InspectOnlyBackend : WfpGuardBackend {
        var rules: List<InstalledWfpRule> = emptyList()
        override fun armBlocked(policy: WfpPolicy): WfpInspection = WfpInspection(rules)
        override fun permitTunnel(verifiedTunLuid: Long) = Unit
        override fun block() = Unit
        override fun disarm(): WfpInspection { rules = emptyList(); return WfpInspection(rules) }
        override fun inspect(): WfpInspection = WfpInspection(rules)
        override fun closePermitsOnly() = Unit
        override fun close() = Unit
    }

    private class FakeManagedHandle(
        override val pid: Long,
        override val command: String,
        private val dieOnGraceful: Boolean,
    ) : ManagedProcessHandle {
        @Volatile override var isAlive: Boolean = true
        var destroyCalls: Int = 0
        var destroyForciblyCalls: Int = 0

        override fun destroy(): Boolean {
            destroyCalls += 1
            if (dieOnGraceful) isAlive = false
            return true
        }

        override fun destroyForcibly(): Boolean {
            destroyForciblyCalls += 1
            isAlive = false
            return true
        }
    }

    private companion object {
        val TEST_TOKEN = "a".repeat(64)
    }
}
