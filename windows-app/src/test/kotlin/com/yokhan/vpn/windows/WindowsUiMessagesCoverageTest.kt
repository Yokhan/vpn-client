package com.yokhan.gates.windows

import com.yokhan.gates.shared.domain.ConnectionStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WindowsUiMessagesCoverageTest {
    @Test
    fun everyKnownCommandReturnsTailoredSecretFreeFailureMessage() {
        val commands = listOf(
            "test",
            "probe-routes",
            "reconnect",
            "sync-runtime",
            "support-bundle",
            "disable-system-proxy",
            "enable-system-proxy",
            "set-ru-bypass",
            "set-whole-traffic",
            "set-bypass-lan",
            "set-block-quic",
            "set-route-order",
            "set-kill-switch",
            "prepare-runtime",
            "save-network-settings",
            "login",
            "login-qr",
            "logout",
            "import-app",
            "access-request",
            "import-sub",
            "report-bug",
            "check-update",
            "update",
            "connect",
            "stop",
            "set-route",
            "set-runtime",
            "set-tun-routing",
            "add-app-proxy",
            "add-app-direct",
            "remove-app-proxy",
            "remove-app-direct",
            "enable-autostart",
            "disable-autostart",
        )
        val rawFailure = RuntimeCommandResult(
            exitCode = 1,
            output = "IOException at C:\\Users\\secret\\AppData\\Local\\GATES\\config.json token=abc password=xyz",
        )

        for (command in commands) {
            val message = windowsUiResultMessage(command, rawFailure)
            assertTrue(message.isNotBlank(), "Empty failure message for $command")
            assertFalse(
                message == "Не удалось сохранить изменения.",
                "Command $command fell through to generic save-failure copy",
            )
            assertFalse("C:\\" in message, "Raw path leaked for $command: $message")
            assertFalse("token=" in message, "Token leaked for $command: $message")
            assertFalse("password=" in message, "Password leaked for $command: $message")
            assertFalse("IOException" in message, "Exception leaked for $command: $message")
        }
    }

    @Test
    fun protectionConflictAndExePathMessagesReferenceGatesConsistently() {
        val conflict = RuntimeCommandResult(1, "GATES_PROTECTION_CONFLICT")
        val conflictMessage = windowsUiResultMessage("set-kill-switch", conflict)
        assertEquals("GATES_PROTECTION_CONFLICT", windowsUiFailureCode("set-kill-switch", conflict))
        assertTrue("Через GATES" in conflictMessage, conflictMessage)
        assertTrue(".exe" in conflictMessage, conflictMessage)
        assertFalse("Через VPN" in conflictMessage, conflictMessage)

        val requiresExe = RuntimeCommandResult(1, "GATES_PROTECTION_REQUIRES_EXE_PATHS")
        val requiresExeMessage = windowsUiResultMessage("set-kill-switch", requiresExe)
        assertTrue("Через GATES" in requiresExeMessage, requiresExeMessage)
        assertFalse("Через VPN" in requiresExeMessage, requiresExeMessage)
    }

    @Test
    fun connectCommandSurfacesForwardedAccessFailureBeforeGenericConnectCode() {
        val pendingResult = RuntimeCommandResult(
            exitCode = 403,
            output = "import-app exit=403\nAccess pending",
            accessFailure = WindowsAccessFailure(
                stage = WindowsAccessStage.PROFILE,
                code = WindowsAccessCode.ACCESS_PENDING,
                httpStatus = 403,
            ),
            accessPending = true,
        )
        val message = windowsUiResultMessage("connect", pendingResult)
        assertTrue("ожидает одобрения" in message, message)
        assertFalse("GATES_CONNECT_FAILED" in message, message)
    }

    @Test
    fun saveNetworkSettingsSanitizesPathsAndPreservesLocalizedValidationErrors() {
        val successWithPath = RuntimeCommandResult(
            0,
            "Сетевые настройки применены.\nSaved to C:\\Users\\alice\\AppData\\Local\\GATES\\app-config.json",
        )
        val successMessage = windowsUiResultMessage("save-network-settings", successWithPath)
        assertEquals("Сетевые настройки применены.", successMessage)
        assertFalse("C:\\" in successMessage)

        val validationError = RuntimeCommandResult(1, "Порты должны быть в диапазоне 1024..65535.")
        assertEquals(
            "Порты должны быть в диапазоне 1024..65535.",
            windowsUiResultMessage("save-network-settings", validationError),
        )

        val rawPathError = RuntimeCommandResult(1, "Ошибка записи C:\\Users\\alice\\AppData\\app-config.json")
        val sanitizedError = windowsUiResultMessage("save-network-settings", rawPathError)
        assertEquals("Не удалось применить сетевые настройки.", sanitizedError)
        assertFalse("C:\\" in sanitizedError)
    }

    @Test
    fun errorClassificationAndStatusBarVisibilityDistinguishInfoFromErrors() {
        assertFalse(windowsStatusBarVisible(""))
        assertFalse(windowsStatusBarVisible("Подключено."))
        assertFalse(windowsStatusBarVisible("Отключено."))
        assertTrue(windowsStatusBarVisible("Активный маршрут обновлён."))

        assertTrue(isWindowsUiErrorMessage("Не удалось подключиться. Код: GATES_CONNECT_FAILED."))
        assertTrue(isWindowsUiErrorMessage("Проверка соединения завершилась с ошибками. Подробности в разделе диагностики."))
        assertFalse(isWindowsUiErrorMessage("Активный маршрут обновлён."))
        assertFalse(isWindowsUiErrorMessage("Сетевые настройки применены."))
    }

    @Test
    fun dashboardStateEnforcesErrorMessageDisconnectingAnimationAndBusyTestGate() {
        val errorState = dashboardState(
            status = ConnectionStatus.Error,
            activeRoute = "bridge",
            busy = false,
            errorMessage = "Не удалось подключиться.",
        )
        assertEquals("Не удалось подключиться.", errorState.errorMessage)
        assertFalse(errorState.canRunConnectionTest)
        assertFalse(errorState.shouldAnimateSpace)

        val disconnectingState = dashboardState(
            status = ConnectionStatus.Disconnecting,
            activeRoute = "bridge",
            busy = true,
            errorMessage = "ignored",
        )
        assertTrue(disconnectingState.shouldAnimateSpace)
        assertFalse(disconnectingState.canRunConnectionTest)
        assertNull(disconnectingState.errorMessage)

        val connectedBusyState = dashboardState(
            status = ConnectionStatus.Connected,
            activeRoute = "bridge",
            busy = true,
        )
        assertFalse(connectedBusyState.canRunConnectionTest)

        val connectedIdleState = dashboardState(
            status = ConnectionStatus.Connected,
            activeRoute = "bridge",
            busy = false,
        )
        assertTrue(connectedIdleState.canRunConnectionTest)
    }
}
