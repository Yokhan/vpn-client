package com.yokhan.gates.windows

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class WindowsLogoutAndRecoveryTest {
    @Test
    fun `logout clears saved auth state cleanly even in access-only mode`() = runBlocking {
        val tempDir = Files.createTempDirectory("gates-logout-test").toFile()
        try {
            val store = WindowsEncryptedJsonStore(tempDir.resolve("auth-state.json"))
            store.write("""{"issuer":"https://auth.yokhan.xyz/realms/yokhan","clientId":"gates-windows","tokenEndpoint":"https://auth.yokhan.xyz/realms/yokhan/protocol/openid-connect/token","accessToken":"tok","refreshToken":"ref","expiresAtEpochSecond":9999999999}""")

            val controller = windowsAccessAcceptanceController(tempDir)
            assertTrue(controller.sessionState().signedIn)

            val result = controller.run("logout")
            assertEquals(0, result.exitCode)
            assertFalse(controller.sessionState().signedIn)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `bootstrap guidance appears for network blocked login or profile sync`() {
        val startFailed = windowsUiAccessFailureMessage(
            "login",
            WindowsAccessFailure(WindowsAccessStage.AUTHORIZATION, WindowsAccessCode.AUTH_START_FAILED),
        ).orEmpty()
        assertTrue(startFailed.contains("Мудрое Древо"))

        val transportFailed = windowsUiAccessFailureMessage(
            "import-app",
            WindowsAccessFailure(WindowsAccessStage.PROFILE, WindowsAccessCode.TRANSPORT_ERROR),
        ).orEmpty()
        assertTrue(transportFailed.contains("Мудрое Древо"))
    }

    @Test
    fun `logout stops active tunnel removes account profile and resets session ready`() = runBlocking {
        val tempDir = Files.createTempDirectory("gates-logout-teardown-").toFile()
        try {
            var running = true
            var stopCalls = 0
            val fakeService = object : WindowsRuntimeControl {
                override fun health() = RuntimeCommandResult(0, if (running) "RUNNING" else "STOPPED")
                override fun protectionStatus() = RuntimeCommandResult(0, "DISABLED")
                override fun startTunnel(configJson: String) = RuntimeCommandResult(0, "STARTED")
                override fun stop(): RuntimeCommandResult {
                    running = false
                    stopCalls += 1
                    return RuntimeCommandResult(0, "STOPPED")
                }
            }
            val controller = WindowsRuntimeController(
                allowRuntimeServiceDelegation = true,
                appDir = tempDir,
                runtimeService = fakeService,
            )
            val store = WindowsEncryptedJsonStore(tempDir.resolve("auth-state.json"))
            store.write("""{"issuer":"https://auth.yokhan.xyz/realms/yokhan","clientId":"gates-windows","tokenEndpoint":"https://auth.yokhan.xyz/realms/yokhan/protocol/openid-connect/token","accessToken":"tok","refreshToken":"ref","expiresAtEpochSecond":9999999999}""")
            val profile = """{"outbounds":[{"type":"vless","tag":"nl-tcp","server":"example.invalid","server_port":443}]}"""
            assertEquals(0, controller.storeImportedProfile("account", profile).exitCode)
            assertTrue(tempDir.resolve("runtime/account.singbox.json").isFile)
            assertTrue(controller.sessionState().signedIn)
            assertTrue(controller.sessionState().ready)

            val result = controller.run("logout")
            assertEquals(0, result.exitCode)
            assertEquals(1, stopCalls)
            assertFalse(running)
            assertFalse(tempDir.resolve("runtime/account.singbox.json").exists())
            assertFalse(controller.sessionState().signedIn)
            assertFalse(controller.sessionState().ready)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `expired bootstrap marks session not ready and surfaces clear expiry message`() = runBlocking {
        val tempDir = Files.createTempDirectory("gates-bootstrap-expiry-").toFile()
        try {
            val controller = WindowsRuntimeController(
                allowRuntimeServiceDelegation = false,
                appDir = tempDir,
                validateGeneratedConfig = { RuntimeCommandResult(0, "ok") },
            )
            val profile = """{"outbounds":[{"type":"vless","tag":"bridge","server":"203.0.113.10","server_port":443,"uuid":"00000000-0000-4000-8000-000000000001"}]}"""
            assertEquals(
                0,
                controller.storeImportedProfile(
                    source = "bootstrap",
                    json = profile,
                    subscriptionUrl = "https://app.yokhan.xyz/gates/api/bootstrap/sub/expired",
                    bootstrapExpiresAtEpochMillis = System.currentTimeMillis() - 10_000L,
                ).exitCode,
            )
            assertFalse(controller.sessionState().ready)
            val connectResult = controller.run("connect")
            assertEquals(1, connectResult.exitCode)
            val uiMsg = windowsUiResultMessage("connect", connectResult)
            assertTrue("Время разового доступа Древа истекло" in uiMsg, uiMsg)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
