package com.yokhan.gates.shared.ui.dashboard

import com.yokhan.gates.shared.domain.ConnectionStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class YokhanDashboardHelpersTest {
    private val labels = DashboardUiLabels.Russian

    @Test
    fun connectionStatusRowMapsAllStatusesExhaustivelyIncludingError() {
        assertEquals(
            DashboardStatusDisplay("ПОДКЛЮЧЕНО", DashboardStatusTone.Connected),
            resolveConnectionStatusRowDisplay(ConnectionStatus.Connected, labels),
        )
        assertEquals(
            DashboardStatusDisplay("ПОДКЛЮЧЕНИЕ", DashboardStatusTone.InProgress),
            resolveConnectionStatusRowDisplay(ConnectionStatus.Connecting, labels),
        )
        assertEquals(
            DashboardStatusDisplay("ОСТАНОВКА", DashboardStatusTone.InProgress),
            resolveConnectionStatusRowDisplay(ConnectionStatus.Disconnecting, labels),
        )
        assertEquals(
            DashboardStatusDisplay("Нажмите для подключения", DashboardStatusTone.Neutral),
            resolveConnectionStatusRowDisplay(ConnectionStatus.Disconnected, labels),
        )
        assertEquals(
            DashboardStatusDisplay("Ошибка подключения", DashboardStatusTone.Error),
            resolveConnectionStatusRowDisplay(ConnectionStatus.Error, labels),
        )
    }

    @Test
    fun telemetryStripMapsAllStatusesExhaustively() {
        assertEquals(
            DashboardStatusDisplay("ПОДКЛЮЧЕНО", DashboardStatusTone.Connected),
            resolveTelemetryStatusDisplay(ConnectionStatus.Connected, labels),
        )
        assertEquals(
            DashboardStatusDisplay("ПОДКЛЮЧЕНИЕ", DashboardStatusTone.InProgress),
            resolveTelemetryStatusDisplay(ConnectionStatus.Connecting, labels),
        )
        assertEquals(
            DashboardStatusDisplay("ОСТАНОВКА", DashboardStatusTone.InProgress),
            resolveTelemetryStatusDisplay(ConnectionStatus.Disconnecting, labels),
        )
        assertEquals(
            DashboardStatusDisplay("ОТКЛЮЧЕНО", DashboardStatusTone.Neutral),
            resolveTelemetryStatusDisplay(ConnectionStatus.Disconnected, labels),
        )
        assertEquals(
            DashboardStatusDisplay("ОШИБКА", DashboardStatusTone.Error),
            resolveTelemetryStatusDisplay(ConnectionStatus.Error, labels),
        )
    }

    @Test
    fun visibleConnectionErrorShowsTrimmedErrorAndHidesBlankOrConnected() {
        assertEquals(
            "Таймаут рукопожатия",
            resolveVisibleConnectionError(ConnectionStatus.Error, "  Таймаут рукопожатия  "),
        )
        assertNull(resolveVisibleConnectionError(ConnectionStatus.Error, "   "))
        assertNull(resolveVisibleConnectionError(ConnectionStatus.Error, null))
        assertNull(resolveVisibleConnectionError(ConnectionStatus.Connected, "Устаревшая ошибка"))
    }

    @Test
    fun connectionTestButtonRequiresCanRunTestAndNotRunning() {
        assertFalse(canRequestConnectionTest(canRunTest = false, testRunning = false))
        assertFalse(canRequestConnectionTest(canRunTest = false, testRunning = true))
        assertFalse(canRequestConnectionTest(canRunTest = true, testRunning = true))
        assertTrue(canRequestConnectionTest(canRunTest = true, testRunning = false))
    }

    @Test
    fun rocketTokensMatchSourceOfTruthAndKeepScaledFlameWithinScene() {
        assertEquals(-28, DashboardRocketTokens.RocketY)
        assertEquals(284, rocketSceneHeight())
        val rocketTop = DashboardRocketTokens.RocketVerticalBleed + DashboardRocketTokens.RocketY
        assertEquals(0, rocketTop)
        val maxFlameBottom = rocketTop + DashboardRocketTokens.FlameY +
            DashboardRocketTokens.FlameHeight * DashboardRocketTokens.FlameMaxScale
        assertTrue(maxFlameBottom <= rocketSceneHeight())
    }

    @Test
    fun rapidReconnectMidDisconnectResetsRocketBelowOrb() {
        assertTrue(shouldResetRocketForLaunch(currentYOffset = -0.35f, currentAlpha = 1f))
        assertTrue(shouldResetRocketForLaunch(currentYOffset = -0.01f, currentAlpha = 1f))
        assertTrue(shouldResetRocketForLaunch(currentYOffset = 1.15f, currentAlpha = 0f))
        assertFalse(shouldResetRocketForLaunch(currentYOffset = 0.45f, currentAlpha = 0.8f))
        assertFalse(shouldResetRocketForLaunch(currentYOffset = 0f, currentAlpha = 1f))
    }

    @Test
    fun signalIndicatorReflectsConnectionStatus() {
        assertEquals(
            SignalIndicatorSpec(litBars = 0, pulsing = false, dotTone = SignalDotTone.Muted),
            resolveSignalIndicator(ConnectionStatus.Disconnected),
        )
        assertEquals(
            SignalIndicatorSpec(litBars = 0, pulsing = false, dotTone = SignalDotTone.Error),
            resolveSignalIndicator(ConnectionStatus.Error),
        )
        assertEquals(
            SignalIndicatorSpec(litBars = 2, pulsing = true, dotTone = SignalDotTone.Active),
            resolveSignalIndicator(ConnectionStatus.Connecting),
        )
        assertEquals(
            SignalIndicatorSpec(litBars = 1, pulsing = true, dotTone = SignalDotTone.Active),
            resolveSignalIndicator(ConnectionStatus.Disconnecting),
        )
        assertEquals(
            SignalIndicatorSpec(litBars = 4, pulsing = false, dotTone = SignalDotTone.Active),
            resolveSignalIndicator(ConnectionStatus.Connected),
        )
    }
}
