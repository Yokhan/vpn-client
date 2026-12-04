package com.yokhan.gates.windows

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class WindowsRuntimeControllerStopTest {
    @Test
    fun proxyModeStopSucceedsWhenServiceIsNotInstalled() = runBlocking {
        val root = Files.createTempDirectory("gates-stop-proxy-absent-").toFile()
        try {
            var serviceStopCalls = 0
            var localStopCalls = 0
            val controller = WindowsRuntimeController(
                appDir = root,
                runtimeServiceInstalled = { false },
                runtimeService = object : WindowsRuntimeControl {
                    override fun health() = RuntimeCommandResult(
                        1,
                        "The per-machine GATES Runtime service is not installed or is incompatible.",
                    )
                    override fun startTunnel(configJson: String): RuntimeCommandResult = error("Must not start")
                    override fun stop(): RuntimeCommandResult {
                        serviceStopCalls += 1
                        return RuntimeCommandResult(
                            1,
                            "The per-machine GATES Runtime service is not installed or is incompatible.",
                        )
                    }
                },
                stopLocalRuntime = {
                    localStopCalls += 1
                    RuntimeCommandResult(0, "Stopped runtime. PID 4242")
                },
            )
            controller.writeConfig(
                WindowsAppConfig(
                    runtimeMode = "proxy",
                    restoreSystemProxyOnStop = false,
                    roomNetEnabled = false,
                ),
            )

            val result = controller.run("stop")
            assertEquals(0, result.exitCode, result.output)
            assertEquals(0, serviceStopCalls)
            assertEquals(1, localStopCalls)
            assertTrue(result.output.contains("Stopped runtime"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun systemProxyModeStopSucceedsWhenInstalledServiceIsStopped() = runBlocking {
        val root = Files.createTempDirectory("gates-stop-sysproxy-stopped-").toFile()
        try {
            var serviceStopCalls = 0
            var localStopCalls = 0
            val controller = WindowsRuntimeController(
                appDir = root,
                runtimeServiceInstalled = { true },
                runtimeService = object : WindowsRuntimeControl {
                    override fun health() = RuntimeCommandResult(
                        1,
                        "The per-machine GATES Runtime service is not installed or is incompatible. Connection refused",
                    )
                    override fun startTunnel(configJson: String): RuntimeCommandResult = error("Must not start")
                    override fun stop(): RuntimeCommandResult {
                        serviceStopCalls += 1
                        return RuntimeCommandResult(
                            1,
                            "The per-machine GATES Runtime service is not installed or is incompatible. Connection refused",
                        )
                    }
                },
                stopLocalRuntime = {
                    localStopCalls += 1
                    RuntimeCommandResult(0, "Stopped runtime. PID 5151")
                },
            )
            controller.writeConfig(
                WindowsAppConfig(
                    runtimeMode = "system-proxy",
                    restoreSystemProxyOnStop = false,
                    roomNetEnabled = false,
                ),
            )

            val result = controller.run("stop")
            assertEquals(0, result.exitCode, result.output)
            assertEquals(1, serviceStopCalls)
            assertEquals(1, localStopCalls)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun proxyModeStopStillDelegatesWhenServiceTunnelIsActive() = runBlocking {
        val root = Files.createTempDirectory("gates-stop-proxy-active-svc-").toFile()
        try {
            var serviceStopCalls = 0
            var localStopCalls = 0
            val controller = WindowsRuntimeController(
                appDir = root,
                runtimeServiceInstalled = { true },
                runtimeService = object : WindowsRuntimeControl {
                    override fun health() = RuntimeCommandResult(0, "RUNNING")
                    override fun startTunnel(configJson: String): RuntimeCommandResult = error("Must not start")
                    override fun stop(): RuntimeCommandResult {
                        serviceStopCalls += 1
                        return RuntimeCommandResult(0, "STOPPED")
                    }
                },
                stopLocalRuntime = {
                    localStopCalls += 1
                    RuntimeCommandResult(0, "Runtime is not running")
                },
            )
            controller.writeConfig(
                WindowsAppConfig(
                    runtimeMode = "proxy",
                    restoreSystemProxyOnStop = false,
                    roomNetEnabled = false,
                ),
            )

            val result = controller.run("stop")
            assertEquals(0, result.exitCode, result.output)
            assertEquals(1, serviceStopCalls)
            assertEquals(1, localStopCalls)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun proxyModeStopFailsWhenActiveServiceDoesNotConfirmStop() = runBlocking {
        val root = Files.createTempDirectory("gates-stop-proxy-pending-svc-").toFile()
        try {
            var serviceStopCalls = 0
            var localStopCalls = 0
            val controller = WindowsRuntimeController(
                appDir = root,
                runtimeServiceInstalled = { true },
                runtimeService = object : WindowsRuntimeControl {
                    override fun health() = RuntimeCommandResult(0, "RUNNING")
                    override fun startTunnel(configJson: String): RuntimeCommandResult = error("Must not start")
                    override fun stop(): RuntimeCommandResult {
                        serviceStopCalls += 1
                        return RuntimeCommandResult(0, "STOP_REQUESTED")
                    }
                },
                stopLocalRuntime = {
                    localStopCalls += 1
                    RuntimeCommandResult(0, "Runtime is not running")
                },
            )
            controller.writeConfig(
                WindowsAppConfig(
                    runtimeMode = "proxy",
                    restoreSystemProxyOnStop = false,
                    roomNetEnabled = false,
                ),
            )

            val result = controller.run("stop")
            assertEquals(1, result.exitCode, result.output)
            assertEquals(1, serviceStopCalls)
            assertEquals(1, localStopCalls)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun tunModeStopDelegatesToActiveRuntimeService() = runBlocking {
        val root = Files.createTempDirectory("gates-stop-tun-active-").toFile()
        try {
            var serviceStopCalls = 0
            var localStopCalls = 0
            val controller = WindowsRuntimeController(
                appDir = root,
                runtimeServiceInstalled = { true },
                runtimeService = object : WindowsRuntimeControl {
                    override fun health() = RuntimeCommandResult(0, "RUNNING")
                    override fun startTunnel(configJson: String): RuntimeCommandResult = error("Must not start")
                    override fun stop(): RuntimeCommandResult {
                        serviceStopCalls += 1
                        return RuntimeCommandResult(0, "STOPPED")
                    }
                },
                stopLocalRuntime = {
                    localStopCalls += 1
                    RuntimeCommandResult(0, "Runtime is not running")
                },
            )
            controller.writeConfig(
                WindowsAppConfig(
                    runtimeMode = "tun",
                    restoreSystemProxyOnStop = false,
                    roomNetEnabled = false,
                ),
            )

            val result = controller.run("stop")
            assertEquals(0, result.exitCode, result.output)
            assertEquals(1, serviceStopCalls)
            assertEquals(1, localStopCalls)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun proxyModeStopPropagatesLocalStopFailureWhenServiceIsAbsent() = runBlocking {
        val root = Files.createTempDirectory("gates-stop-proxy-local-fail-").toFile()
        try {
            val controller = WindowsRuntimeController(
                appDir = root,
                runtimeServiceInstalled = { false },
                runtimeService = object : WindowsRuntimeControl {
                    override fun health() = RuntimeCommandResult(1, "Not installed")
                    override fun startTunnel(configJson: String): RuntimeCommandResult = error("Must not start")
                    override fun stop(): RuntimeCommandResult = error("Must not call stop when service absent")
                },
                stopLocalRuntime = {
                    RuntimeCommandResult(1, "Failed to stop local proxy")
                },
            )
            controller.writeConfig(
                WindowsAppConfig(
                    runtimeMode = "proxy",
                    restoreSystemProxyOnStop = false,
                    roomNetEnabled = false,
                ),
            )

            val result = controller.run("stop")
            assertEquals(1, result.exitCode, result.output)
            assertTrue(result.output.contains("Failed to stop local proxy"))
        } finally {
            root.deleteRecursively()
        }
    }
}
