package com.yokhan.gates.shared.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DashboardStateMapperTest {
    @Test
    fun mapsConnectedStateToAnimatedDashboard() {
        val state = DashboardStateMapper.from(
            ConnectionSnapshot(
                status = ConnectionStatus.Connected,
                activeProfile = ProfileSummary(
                    id = 42,
                    name = "Bridge-igor",
                    protocol = VpnProtocol.Vless,
                    subscriptionLabel = "Подписка #1776115554141",
                ),
                traffic = TrafficSnapshot(
                    uploadBytesPerSecond = 12_492,
                    downloadBytesPerSecond = 49_869,
                    latencyMs = 103,
                    capturedAtMillis = 1_000,
                ),
                connectedForMillis = 84_000,
            ),
        )

        assertEquals(ConnectionStatus.Connected, state.connectionStatus)
        assertEquals("Bridge-igor", state.activeProfileName)
        assertEquals("VLESS", state.activeProfileProtocolLabel)
        assertEquals("VLESS · Подписка #1776115554141", state.activeProfileSubtitle)
        assertEquals(RateDisplay(12_492), state.uploadRate)
        assertEquals(RateDisplay(49_869), state.downloadRate)
        assertEquals(LatencyDisplay(103), state.latency)
        assertEquals("12.2 KB/s", state.uploadLabel)
        assertEquals("48.7 KB/s", state.downloadLabel)
        assertEquals("103 мс", state.latencyLabel)
        assertEquals("00:01:24", state.timerLabel)
        assertTrue(state.shouldAnimateSpace)
        assertTrue(state.canRunConnectionTest)
        assertFalse(state.isConnectionTestRunning)
    }

    @Test
    fun mapsDisconnectedStateWithoutProfileSafely() {
        val state = DashboardStateMapper.from(
            ConnectionSnapshot(
                status = ConnectionStatus.Disconnected,
                activeProfile = null,
                traffic = TrafficSnapshot(
                    uploadBytesPerSecond = 0,
                    downloadBytesPerSecond = 0,
                    capturedAtMillis = 0,
                ),
            ),
        )

        assertEquals("Нет конфигурации", state.activeProfileName)
        assertEquals("Выберите профиль", state.activeProfileSubtitle)
        assertEquals(RateDisplay(0), state.uploadRate)
        assertEquals(RateDisplay(0), state.downloadRate)
        assertEquals(LatencyDisplay(null), state.latency)
        assertEquals("0 B/s", state.uploadLabel)
        assertEquals("--", state.latencyLabel)
        assertFalse(state.shouldAnimateSpace)
        assertFalse(state.canRunConnectionTest)
    }

    @Test
    fun animatesWhileConnectingButDoesNotAllowConnectionTest() {
        val state = DashboardStateMapper.from(
            ConnectionSnapshot(
                status = ConnectionStatus.Connecting,
                activeProfile = ProfileSummary(
                    id = 7,
                    name = "Relay-igor",
                    protocol = VpnProtocol.Vless,
                ),
                traffic = TrafficSnapshot(
                    uploadBytesPerSecond = 0,
                    downloadBytesPerSecond = 0,
                    capturedAtMillis = 0,
                ),
            ),
        )

        assertTrue(state.shouldAnimateSpace)
        assertFalse(state.canRunConnectionTest)
    }

    @Test
    fun preservesProtocolLabelWhenProtocolEnumIsUnknown() {
        val state = DashboardStateMapper.from(
            ConnectionSnapshot(
                status = ConnectionStatus.Disconnected,
                activeProfile = ProfileSummary(
                    id = 8,
                    name = "Custom-profile",
                    protocol = VpnProtocol.Unknown,
                    protocolLabel = "TUIC",
                    subscriptionLabel = "Manual",
                ),
                traffic = TrafficSnapshot(
                    uploadBytesPerSecond = 0,
                    downloadBytesPerSecond = 0,
                    capturedAtMillis = 0,
                ),
            ),
        )

        assertEquals("TUIC", state.activeProfileProtocolLabel)
        assertEquals("TUIC · Manual", state.activeProfileSubtitle)
    }

    @Test
    fun rejectsNegativeTelemetryValues() {
        assertFailsWith<IllegalArgumentException> {
            RateDisplay(-1)
        }
        assertFailsWith<IllegalArgumentException> {
            LatencyDisplay(-1)
        }
    }

    @Test
    fun omitsSeparatorWhenSubscriptionLabelIsEmptyOrBlank() {
        val emptyGroup = DashboardStateMapper.from(
            ConnectionSnapshot(
                status = ConnectionStatus.Disconnected,
                activeProfile = ProfileSummary(
                    id = 9,
                    name = "Bridge-empty",
                    protocol = VpnProtocol.Vless,
                    subscriptionLabel = "",
                ),
                traffic = TrafficSnapshot(0, 0, capturedAtMillis = 0),
            ),
        )
        val blankGroup = DashboardStateMapper.from(
            ConnectionSnapshot(
                status = ConnectionStatus.Disconnected,
                activeProfile = ProfileSummary(
                    id = 10,
                    name = "Bridge-blank",
                    protocol = VpnProtocol.Vless,
                    subscriptionLabel = "   ",
                ),
                traffic = TrafficSnapshot(0, 0, capturedAtMillis = 0),
            ),
        )
        val trimmedGroup = DashboardStateMapper.from(
            ConnectionSnapshot(
                status = ConnectionStatus.Disconnected,
                activeProfile = ProfileSummary(
                    id = 11,
                    name = "Bridge-trim",
                    protocol = VpnProtocol.Vless,
                    subscriptionLabel = "  Manual  ",
                ),
                traffic = TrafficSnapshot(0, 0, capturedAtMillis = 0),
            ),
        )

        assertEquals("VLESS", emptyGroup.activeProfileSubtitle)
        assertEquals("VLESS", blankGroup.activeProfileSubtitle)
        assertEquals("VLESS · Manual", trimmedGroup.activeProfileSubtitle)
    }

    @Test
    fun formatsRateAroundOneMegabyteBoundaryWithout1024Kb() {
        val justBelowBoundary = DashboardStateMapper.from(
            ConnectionSnapshot(
                status = ConnectionStatus.Connected,
                activeProfile = null,
                traffic = TrafficSnapshot(
                    uploadBytesPerSecond = 1_048_524,
                    downloadBytesPerSecond = 1_048_525,
                    capturedAtMillis = 1_000,
                ),
            ),
        )
        val atBoundary = DashboardStateMapper.from(
            ConnectionSnapshot(
                status = ConnectionStatus.Connected,
                activeProfile = null,
                traffic = TrafficSnapshot(
                    uploadBytesPerSecond = 1_048_575,
                    downloadBytesPerSecond = 1_048_576,
                    capturedAtMillis = 1_000,
                ),
            ),
        )
        val fractionalMegabytes = DashboardStateMapper.from(
            ConnectionSnapshot(
                status = ConnectionStatus.Connected,
                activeProfile = null,
                traffic = TrafficSnapshot(
                    uploadBytesPerSecond = 1_024,
                    downloadBytesPerSecond = 1_572_864,
                    capturedAtMillis = 1_000,
                ),
            ),
        )

        assertEquals("1023.9 KB/s", justBelowBoundary.uploadLabel)
        assertEquals("1 MB/s", justBelowBoundary.downloadLabel)
        assertEquals("1 MB/s", atBoundary.uploadLabel)
        assertEquals("1 MB/s", atBoundary.downloadLabel)
        assertEquals("1 KB/s", fractionalMegabytes.uploadLabel)
        assertEquals("1.5 MB/s", fractionalMegabytes.downloadLabel)
    }

    @Test
    fun animatesSpaceWhileDisconnectingWithoutAllowingConnectionTest() {
        val state = DashboardStateMapper.from(
            ConnectionSnapshot(
                status = ConnectionStatus.Disconnecting,
                activeProfile = ProfileSummary(
                    id = 12,
                    name = "Bridge-igor",
                    protocol = VpnProtocol.Vless,
                ),
                traffic = TrafficSnapshot(0, 0, capturedAtMillis = 1_000),
            ),
        )

        assertTrue(state.shouldAnimateSpace)
        assertFalse(state.canRunConnectionTest)
    }

    @Test
    fun mapsErrorMessageFaithfullyAndFiltersBlankMessages() {
        val withMessage = DashboardStateMapper.from(
            ConnectionSnapshot(
                status = ConnectionStatus.Error,
                activeProfile = null,
                traffic = TrafficSnapshot(0, 0, capturedAtMillis = 1_000),
                errorMessage = "Туннель не ответил",
            ),
        )
        val blankMessage = DashboardStateMapper.from(
            ConnectionSnapshot(
                status = ConnectionStatus.Error,
                activeProfile = null,
                traffic = TrafficSnapshot(0, 0, capturedAtMillis = 1_000),
                errorMessage = "   ",
            ),
        )

        assertEquals(ConnectionStatus.Error, withMessage.connectionStatus)
        assertEquals("Туннель не ответил", withMessage.errorMessage)
        assertFalse(withMessage.shouldAnimateSpace)
        assertFalse(withMessage.canRunConnectionTest)
        assertNull(blankMessage.errorMessage)
    }
}
