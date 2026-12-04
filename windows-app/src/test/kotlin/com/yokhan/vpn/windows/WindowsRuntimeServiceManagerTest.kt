package com.yokhan.gates.windows

import java.io.File
import java.nio.charset.Charset
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WindowsRuntimeServiceManagerTest {

    @Test
    fun uninstallStopsServiceAndVerifiesProtectionCleanupBeforeRemovingService() {
        val assets = WindowsRuntimeServiceAssets(
            File("C:/Program Files/GATES/app/resources/gates-service/Gates.Service.exe"),
            File("C:/Program Files/GATES/app/resources/gates-service/Gates.Service.jar"),
            File("service.xml"),
        )
        val script = buildUninstallScript(assets, File("C:/Program Files/GATES/GATES.exe"))
        assertTrue(script.indexOf("WaitForStatus('Stopped'") < script.indexOf("--cleanup-protection"))
        assertTrue(script.indexOf("--cleanup-protection") < script.indexOf("${assets.wrapper.absolutePath}' uninstall"))
        assertTrue(script.contains("--runtime-service --cleanup-protection"))
        assertFalse(script.contains("java.exe"))
        assertTrue(script.contains("Protection cleanup failed; service was not uninstalled"))
        assertTrue(script.contains("Conflicting GATES service; uninstall refused"))
        assertFalse(script.contains("netsh"))
        assertFalse(script.contains("SilentlyContinue'"))
    }

    @Test
    fun servicePresenceDistinguishesMissingFromUnknownScmFailures() {
        fun presenceFor(exitCode: Int): Boolean? = WindowsRuntimeServiceManager(
            processRunner = { args, _, _ ->
                assertEquals(listOf("sc.exe", "query", "GatesVpn"), args)
                RuntimeCommandResult(exitCode, "mocked SCM result")
            },
        ).presence()

        assertEquals(true, presenceFor(0))
        assertEquals(false, presenceFor(1060))
        assertEquals(null, presenceFor(5))
        assertEquals(
            null,
            WindowsRuntimeServiceManager(processRunner = { _, _, _ -> error("SCM unavailable") }).presence(),
        )
    }

    @Test
    fun installReconcilesMatchingServiceWithoutUninstallingOrRotatingActiveToken() {
        val script = buildInstallScript(
            WindowsRuntimeServiceAssets(
                wrapper = File("C:/Program Files/GATES/app/resources/gates-service/Gates.Service.exe"),
                jar = File("C:/Program Files/GATES/app/resources/gates-service/Gates.Service.jar"),
                configuration = File("C:/Program Files/GATES/app/resources/gates-service/Gates.Service.xml"),
            ),
            "S-1-5-21-1-2-3-1001",
        )

        assertTrue(script.indexOf("Invoke-GatesNative 'sc.exe'") < script.indexOf("WriteAllText"))
        assertTrue(script.contains("service.PathName -notmatch"))
        assertTrue(script.contains("service.State -eq 'Running'"))
        assertTrue(script.contains("GATES_TOKEN_STATE=preserved"))
        assertTrue(script.contains("GATES_SERVICE_STATE=running_matching"))
        assertTrue(script.contains("GATES_SERVICE_STATE=restarting"))
        assertTrue(script.contains("Invoke-GatesNative 'taskkill.exe'"))
        assertTrue(script.contains("Get-Process xray, sing-box"))
        assertTrue(script.contains("if (-not (\$wrapperChanged -or \$launcherChanged -or \$serviceJarChanged -or \$serviceConfigChanged -or \$forceRestartService))"))
        assertTrue(script.contains("# An MSI upgrade replaces files on disk"))
        assertFalse(script.contains("// An MSI upgrade replaces files on disk"))
        val forced = buildInstallScript(
            WindowsRuntimeServiceAssets(
                wrapper = File("C:/Program Files/GATES/app/resources/gates-service/Gates.Service.exe"),
                jar = File("C:/Program Files/GATES/app/resources/gates-service/Gates.Service.jar"),
                configuration = File("C:/Program Files/GATES/app/resources/gates-service/Gates.Service.xml"),
            ),
            "S-1-5-21-1-2-3-1001",
            allowSessionRestore = false,
            forceRestart = true,
        )
        assertTrue(forced.contains("\$forceRestartService = \$true"))
        assertTrue(script.contains("if (-not \$serviceInstalled)"))
        assertTrue(script.contains("function Invoke-GatesNative"))
        assertTrue(script.contains("PSNativeCommandUseErrorActionPreference = \$false"))
        assertTrue(script.contains("ErrorActionPreference = 'Continue'"))
        assertTrue(script.contains("ErrorActionPreference = \$previousErrorActionPreference"))
        assertTrue(script.contains("finally {"))
        assertTrue(script.contains("nativeExitCode = \$LASTEXITCODE"))
        assertTrue(script.contains("'start_service' { 68; break }"))
        assertTrue(script.contains("taskQueryExit = Invoke-GatesNative 'schtasks.exe'"))
        assertFalse(Regex("(?im)^\\s*(?:&|Invoke-GatesNative).*\\buninstall\\b").containsMatchIn(script))
        assertTrue(script.contains("exit \$failureCode"))
    }

    @Test
    fun preparationDefersPersistedTunnelBeforeStartingService() {
        val script = buildInstallScript(
            WindowsRuntimeServiceAssets(File("wrapper.exe"), File("service.jar"), File("service.xml")),
            "S-1-5-21-1-2-3-1001",
            allowSessionRestore = false,
        )
        val guard = script.indexOf("if (-not \$false -and")
        val start = script.indexOf("\$stage = 'start_service'")
        assertTrue(guard >= 0 && guard < start)
        assertTrue(script.contains("Join-Path \$serviceDir 'active.json'"))
        assertTrue(script.contains("exit 70"))
        val deferred = normalizeElevatedSetupResult(RuntimeCommandResult(70, "private output"))
        assertEquals(0, deferred.exitCode)
        assertEquals(RUNTIME_ACTIVATION_DEFERRED_MESSAGE, deferred.output)
    }

    @Test
    fun elevatedWrapperReportsUacCancellationWithoutForwardingExceptionText() {
        val wrapper = buildElevatedPowerShellWrapper("ZmFrZQ==")
        val result = normalizeElevatedSetupResult(
            RuntimeCommandResult(
                1223,
                "",
            ),
        )

        assertTrue(wrapper.contains("NativeErrorCode -eq 1223"))
        assertTrue(wrapper.contains("exit 1223"))
        assertEquals(1, result.exitCode)
        assertTrue(result.output.contains("Administrator approval was canceled"))
    }

    @Test
    fun setupFailureIsReportedBySanitizedStage() {
        val result = normalizeElevatedSetupResult(
            RuntimeCommandResult(68, "private-token-value"),
        )

        assertEquals(1, result.exitCode)
        assertTrue(result.output.contains("start_service"))
        assertTrue(result.output.contains("could not be started"))
        assertFalse(result.output.contains("token"))
    }

    @Test
    fun elevatedWaitTimeoutDoesNotClaimTheElevatedChildWasCancelled() {
        val result = normalizeElevatedSetupResult(
            RuntimeCommandResult(124, "Process wait expired; elevated child termination is unverified."),
        )

        assertEquals(1, result.exitCode)
        assertTrue(result.output.contains("GATES_SETUP_STAGE=elevated_timeout"))
        assertTrue(result.output.contains("may still be running"))
    }

    @Test
    fun runtimeServiceLauncherAcceptsOnlyExactServiceAndCleanupArguments() {
        assertEquals(GatesRuntimeLauncherCommand.SERVICE,
            classifyGatesRuntimeLauncherArgs(listOf("--runtime-service")))
        assertEquals(GatesRuntimeLauncherCommand.CLEANUP_PROTECTION,
            classifyGatesRuntimeLauncherArgs(listOf("--runtime-service", "--cleanup-protection")))
        assertEquals(GatesRuntimeLauncherCommand.INVALID,
            classifyGatesRuntimeLauncherArgs(listOf("--runtime-service", "--cleanup-protection", "extra")))
        assertEquals(GatesRuntimeLauncherCommand.NOT_SERVICE,
            classifyGatesRuntimeLauncherArgs(listOf("--runtime-service-extra")))
    }

    @Test
    fun forcedRepairClearsStaleActiveStateChecksRuntimeBinariesAndAllowsTokenRecovery() {
        val script = buildInstallScript(
            WindowsRuntimeServiceAssets(
                wrapper = File("C:/Program Files/GATES/app/resources/gates-service/Gates.Service.exe"),
                jar = File("C:/Program Files/GATES/app/resources/gates-service/Gates.Service.jar"),
                configuration = File("C:/Program Files/GATES/app/resources/gates-service/Gates.Service.xml"),
            ),
            "S-1-5-21-1-2-3-1001",
            allowSessionRestore = false,
            forceRestart = true,
        )

        assertTrue(script.contains("if (-not \$tokenIsValid -and -not \$forceRestartService)"))
        assertTrue(script.contains("'sing-box.exe', 'xray.exe', 'xray.sha256'"))
        assertTrue(script.contains("GATES\\bin\\"))
        val clearIdx = script.indexOf("Remove-Item -LiteralPath (Join-Path \$serviceDir 'active.json')")
        val guardIdx = script.indexOf("if (-not \$false -and")
        assertTrue(clearIdx >= 0 && clearIdx < guardIdx)
    }

    @Test
    fun installResetsScmFailureActionsBeforeStopAndKillAndRestoresAfterStartViaCommandRunner() {
        val programFiles = Files.createTempDirectory("gates-pf-scm-").toFile()
        try {
            val installRoot = File(programFiles, "GATES").apply { mkdirs() }
            val launcher = File(installRoot, "GATES.exe").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val svcDir = File(installRoot, "app/resources/gates-service").apply { mkdirs() }
            val wrapper = File(svcDir, "Gates.Service.exe").apply { writeBytes("fake-winsw".toByteArray()) }
            File(svcDir, "Gates.Service.jar").apply { writeBytes("fake-jar".toByteArray()) }
            File(svcDir, "Gates.Service.xml").apply { writeText("<service/>") }
            val wrapperHash = MessageDigest.getInstance("SHA-256")
                .digest(wrapper.readBytes())
                .joinToString("") { "%02x".format(it.toInt() and 0xff) }

            val recordedCommands = mutableListOf<List<String>>()
            var decodedInstallScript = ""
            val fakeClient = object : WindowsRuntimeControl {
                override fun health() = RuntimeCommandResult(0, "STOPPED")
                override fun startTunnel(configJson: String) = RuntimeCommandResult(0, "STARTED")
                override fun stop() = RuntimeCommandResult(0, "STOPPED")
            }
            val manager = WindowsRuntimeServiceManager(
                client = fakeClient,
                launcherPathProvider = { launcher.absolutePath },
                programFilesPath = programFiles.absolutePath,
                pinnedWrapperSha256 = wrapperHash,
                processRunner = { args, _, _ ->
                    recordedCommands += args
                    when (args.firstOrNull()) {
                        "whoami.exe" -> RuntimeCommandResult(0, "\"DESKTOP\\user\",\"S-1-5-21-1-2-3-1001\"")
                        "powershell.exe" -> {
                            val wrapperCommand = args.last()
                            val encoded = Regex("'-EncodedCommand','([A-Za-z0-9+/=]+)'")
                                .find(wrapperCommand)
                                ?.groupValues
                                ?.get(1)
                                ?: error("Expected -EncodedCommand in elevated PowerShell wrapper")
                            decodedInstallScript = String(Base64.getDecoder().decode(encoded), Charset.forName("UTF-16LE"))
                            RuntimeCommandResult(0, "GATES_SERVICE_STATE=start_requested")
                        }
                        else -> RuntimeCommandResult(1, "unexpected command: $args")
                    }
                },
            )

            val result = manager.install(allowSessionRestore = true, forceRestart = true)
            assertEquals(0, result.exitCode, result.output)
            assertTrue(recordedCommands.any { it.firstOrNull() == "whoami.exe" })
            assertTrue(recordedCommands.any { it.firstOrNull() == "powershell.exe" })

            val resetIdx = decodedInstallScript.indexOf("Invoke-GatesNative 'sc.exe' @('failure', 'GatesVpn', 'reset=', '0', 'actions=', '\"\"')")
            val stopIdx = decodedInstallScript.indexOf("Invoke-GatesNative 'sc.exe' @('stop', 'GatesVpn')")
            val killIdx = decodedInstallScript.indexOf("Invoke-GatesNative 'taskkill.exe' @('/T', '/F', '/PID'")
            val startIdx = decodedInstallScript.indexOf("@('start')")
            val restoreIdx = decodedInstallScript.indexOf("Invoke-GatesNative 'sc.exe' @('failure', 'GatesVpn', 'reset=', '3600', 'actions=', 'restart/10000')")

            assertTrue(resetIdx >= 0, "Expected SCM failure reset command in install script")
            assertTrue(stopIdx > resetIdx, "SCM failure reset must happen before sc.exe stop")
            assertTrue(killIdx > stopIdx, "taskkill must happen after sc.exe stop")
            assertTrue(startIdx > killIdx, "service start must happen after kill")
            assertTrue(restoreIdx > startIdx, "SCM failure recovery must be restored after service starts cleanly")
        } finally {
            programFiles.deleteRecursively()
        }
    }
}
