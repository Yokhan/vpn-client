package com.yokhan.gates.windows

import java.awt.TrayIcon
import java.awt.event.ActionEvent
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WindowsWave4TrayExitUpdatesTest {
    @Test
    fun pendingTrayActionBufferQueuesLatestActionWhileBusyAndDrainsWhenIdle() {
        val buffer = PendingTrayActionBuffer()
        val dispatched = mutableListOf<String>()

        assertTrue(buffer.offerOrDispatch("toggle", busy = false) { dispatched += it })
        assertEquals(listOf("toggle"), dispatched)
        assertNull(buffer.peek())

        assertFalse(buffer.offerOrDispatch("test", busy = true) { dispatched += it })
        assertEquals("test", buffer.peek())
        assertFalse(buffer.offerOrDispatch("select-route:xhttp", busy = true) { dispatched += it })
        assertEquals("select-route:xhttp", buffer.peek())
        assertEquals(listOf("toggle"), dispatched)

        assertFalse(buffer.drainIfIdle(busy = true) { dispatched += it })
        assertEquals("select-route:xhttp", buffer.peek())

        assertTrue(buffer.drainIfIdle(busy = false) { dispatched += it })
        assertEquals(listOf("toggle", "select-route:xhttp"), dispatched)
        assertNull(buffer.peek())

        assertFalse(buffer.drainIfIdle(busy = false) { dispatched += it })
    }

    @Test
    fun nativeTrayWindowVisibilityLabelTracksWindowAndServiceStateAndRoutesClickAction() {
        assertEquals(
            "Открыть окно GATES",
            nativeTrayWindowVisibilityLabel(windowVisible = false, serviceRunning = true),
        )
        assertEquals(
            "Открыть окно GATES",
            nativeTrayWindowVisibilityLabel(windowVisible = false, serviceRunning = false),
        )
        assertEquals(
            "Свернуть в трей (служба работает)",
            nativeTrayWindowVisibilityLabel(windowVisible = true, serviceRunning = true),
        )
        assertEquals(
            "Свернуть в трей",
            nativeTrayWindowVisibilityLabel(windowVisible = true, serviceRunning = false),
        )

        var openCalls = 0
        var hideCalls = 0
        val backend = InMemoryTrayBackend()
        val tray = NativeTray(
            onOpen = { openCalls += 1 },
            onHideToTray = { hideCalls += 1 },
            onQuit = {},
            backend = backend,
            runOnUiThread = { it() },
            startWatchdog = false,
        )
        tray.install()
        val icon = backend.icons.single()
        val visibilityItem = icon.popupMenu.getItem(2)
        assertEquals("Свернуть в трей", visibilityItem.label)

        tray.updateState(
            connected = true,
            activeRouteLabel = "XHTTP",
            activeRouteTag = "xhttp",
            routes = emptyList(),
            enableRuBypass = true,
            windowVisible = true,
            serviceRunning = true,
        )
        assertEquals("Свернуть в трей (служба работает)", visibilityItem.label)
        visibilityItem.actionListeners.forEach {
            it.actionPerformed(ActionEvent(visibilityItem, ActionEvent.ACTION_PERFORMED, visibilityItem.label))
        }
        assertEquals(1, hideCalls)
        assertEquals(0, openCalls)

        tray.updateWindowVisibility(false)
        assertEquals("Открыть окно GATES", visibilityItem.label)
        visibilityItem.actionListeners.forEach {
            it.actionPerformed(ActionEvent(visibilityItem, ActionEvent.ACTION_PERFORMED, visibilityItem.label))
        }
        assertEquals(1, hideCalls)
        assertEquals(1, openCalls)

        tray.uninstall()
    }

    @Test
    fun autostartGuardsSkipPrepareWhenServiceHealthyAndBlockRetriesOnUacOrSetupFailures() {
        assertTrue(shouldSkipAutostartPrepareRuntime(launchedFromAutostart = true, runtimeMode = "tun", serviceHealthy = true))
        assertFalse(shouldSkipAutostartPrepareRuntime(launchedFromAutostart = true, runtimeMode = "tun", serviceHealthy = false))
        assertFalse(shouldSkipAutostartPrepareRuntime(launchedFromAutostart = false, runtimeMode = "tun", serviceHealthy = true))
        assertFalse(shouldSkipAutostartPrepareRuntime(launchedFromAutostart = true, runtimeMode = "proxy", serviceHealthy = true))

        assertTrue(
            isNonRetryableAutostartConnectFailure(
                RuntimeCommandResult(1, "GATES_SETUP_STAGE=uac_approval; Administrator approval was canceled."),
            ),
        )
        assertTrue(
            isNonRetryableAutostartConnectFailure(
                RuntimeCommandResult(1223, "Operation was canceled by the user"),
            ),
        )
        assertTrue(
            isNonRetryableAutostartConnectFailure(
                RuntimeCommandResult(1, "GATES_SETUP_STAGE=elevated_timeout; The wait limit expired."),
            ),
        )
        assertTrue(
            isNonRetryableAutostartConnectFailure(
                RuntimeCommandResult(1, "GATES_SETUP_STAGE=start_service; The installed GATES service could not be started."),
            ),
        )
        assertTrue(
            isNonRetryableAutostartConnectFailure(
                RuntimeCommandResult(1, "GATES Runtime can only be installed from the per-machine Program Files package."),
            ),
        )
        assertEquals(
            "GATES_SERVICE_SETUP",
            windowsUiFailureCode(
                "connect",
                RuntimeCommandResult(1, "GATES_SETUP_STAGE=elevated_timeout; wait limit expired"),
            ),
        )

        // Transient network / tunnel connect failure remains retryable.
        assertFalse(
            isNonRetryableAutostartConnectFailure(
                RuntimeCommandResult(1, "dial tcp 1.2.3.4:443: i/o timeout"),
            ),
        )
    }

    @Test
    fun sessionAutoProbeGateAllowsAtMostOncePerSessionAndThrottlesRapidFlaps() {
        var now = 100_000L
        val gate = SessionAutoProbeGate(minIntervalMillis = 30_000L, nowMillis = { now })

        assertTrue(gate.tryAcquire("1000:auto"))
        assertFalse(gate.tryAcquire("1000:auto"))

        // Even if session resets quickly (disconnect/reconnect flap), cooldown blocks spam.
        gate.reset()
        now += 5_000L
        assertFalse(gate.tryAcquire("2000:auto"))

        // Once cooldown passes on a new tunnel session, probe is allowed once again.
        now += 30_000L
        assertTrue(gate.tryAcquire("2000:auto"))
        assertFalse(gate.tryAcquire("2000:auto"))
    }

    @Test
    fun shutdownLocalRuntimeOnAppExitStopsLocalProxyAndRestoresSystemProxyWithoutStoppingService() {
        val root = Files.createTempDirectory("gates-exit-cleanup-").toFile()
        try {
            var serviceStopCalls = 0
            var localStopCalls = 0
            val registryCalls = mutableListOf<List<String>>()
            val runtimeDir = File(root, "runtime").apply { mkdirs() }
            val snapshotFile = File(runtimeDir, "system-proxy-before.json")
            snapshotFile.writeText(
                """{"proxyEnablePresent":true,"proxyEnable":0,"proxyServerPresent":false,"proxyServer":"","proxyOverridePresent":false,"proxyOverride":""}""",
                StandardCharsets.UTF_8,
            )

            val controller = WindowsRuntimeController(
                appDir = root,
                runtimeService = object : WindowsRuntimeControl {
                    override fun health() = RuntimeCommandResult(0, "RUNNING")
                    override fun startTunnel(configJson: String) = RuntimeCommandResult(0, "STARTED")
                    override fun stop(): RuntimeCommandResult {
                        serviceStopCalls += 1
                        return RuntimeCommandResult(0, "STOPPED")
                    }
                },
                stopLocalRuntime = {
                    localStopCalls += 1
                    RuntimeCommandResult(0, "Stopped local proxy")
                },
                registryCommandRunner = { args ->
                    registryCalls += args
                    RuntimeCommandResult(0, "The operation completed successfully.")
                },
            )
            controller.writeConfig(
                WindowsAppConfig(
                    runtimeMode = "proxy",
                    restoreSystemProxyOnStop = true,
                ),
            )

            val result = controller.shutdownLocalRuntimeOnAppExit(timeoutMillis = 2_000L)
            assertEquals(0, result.exitCode, result.output)
            assertEquals(0, serviceStopCalls, "App exit must not stop per-machine GatesVpn TUN service")
            assertEquals(1, localStopCalls)
            assertFalse(snapshotFile.exists(), "System proxy backup snapshot should be restored and cleared")
            assertTrue(
                registryCalls.any { "ProxyEnable" in it && "0" in it },
                "Expected ProxyEnable=0 restore call, got: $registryCalls",
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun disableSystemProxyIfNeededRespectsRestoreSystemProxyOnStopFlag() {
        val root = Files.createTempDirectory("gates-exit-no-restore-").toFile()
        try {
            val runtimeDir = File(root, "runtime").apply { mkdirs() }
            val snapshotFile = File(runtimeDir, "system-proxy-before.json")
            snapshotFile.writeText(
                """{"proxyEnablePresent":true,"proxyEnable":0,"proxyServerPresent":false,"proxyServer":"","proxyOverridePresent":false,"proxyOverride":""}""",
                StandardCharsets.UTF_8,
            )
            var registryCalled = false
            val controller = WindowsRuntimeController(
                allowRuntimeServiceDelegation = false,
                appDir = root,
                registryCommandRunner = {
                    registryCalled = true
                    RuntimeCommandResult(0, "ok")
                },
            )
            controller.writeConfig(WindowsAppConfig(restoreSystemProxyOnStop = false))

            val result = controller.disableSystemProxyIfNeeded()
            assertEquals(0, result.exitCode)
            assertFalse(registryCalled)
            assertTrue(snapshotFile.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun runBoundedAppExitCleanupCompletesWithinTimeoutEvenIfCleanupHangs() {
        val completed = CountDownLatch(1)
        val started = System.nanoTime()
        runBoundedAppExitCleanup(
            timeoutMillis = 150L,
            cleanup = { Thread.sleep(5_000L) },
            onComplete = { completed.countDown() },
        )
        assertTrue(completed.await(2, TimeUnit.SECONDS))
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
        assertTrue(elapsedMs < 1_500L, "Bounded exit waiter should not wait for hung cleanup ($elapsedMs ms)")
    }

    private class InMemoryTrayBackend : TraySystemBackend {
        val icons = mutableListOf<TrayIcon>()
        override fun isSupported(): Boolean = true
        override fun add(icon: TrayIcon) { icons += icon }
        override fun remove(icon: TrayIcon) { icons.remove(icon) }
        override fun contains(icon: TrayIcon): Boolean = icon in icons
        override fun iconSize(): Int = 16
    }
}
