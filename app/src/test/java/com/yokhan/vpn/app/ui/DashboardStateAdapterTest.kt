package com.yokhan.gates.app.ui

import com.yokhan.gates.app.ui.shell.isShellSpaceActive
import com.yokhan.gates.shared.domain.ConnectionStatus
import com.yokhan.gates.shared.domain.VpnProtocol
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DashboardStateAdapterTest {

    @Test
    fun blankOrWhitespaceGroupNameOmitsDanglingSeparator() {
        val profile = vlessProfile(id = 42L, name = "Bridge-igor")

        val emptyGroupState = DashboardStateAdapter.from(
            serviceState = BaseService.State.Stopped,
            profile = profile,
            groupName = "",
            txRate = 0L,
            rxRate = 0L,
            latencyMs = null,
            connectedForMillis = 0L,
            nowMillis = 1_000L,
        )
        val blankGroupState = DashboardStateAdapter.from(
            serviceState = BaseService.State.Stopped,
            profile = profile,
            groupName = "   ",
            txRate = 0L,
            rxRate = 0L,
            latencyMs = null,
            connectedForMillis = 0L,
            nowMillis = 1_000L,
        )
        val trimmedGroupState = DashboardStateAdapter.from(
            serviceState = BaseService.State.Connected,
            profile = profile,
            groupName = "  Подписка  ",
            txRate = 1024L,
            rxRate = 2048L,
            latencyMs = 45L,
            connectedForMillis = 5_000L,
            nowMillis = 6_000L,
        )

        assertEquals(VpnProtocol.Vless, emptyGroupState.activeProfileProtocol)
        assertEquals("VLESS", emptyGroupState.activeProfileSubtitle)
        assertEquals("VLESS", blankGroupState.activeProfileSubtitle)
        assertEquals("VLESS · Подписка", trimmedGroupState.activeProfileSubtitle)
    }

    @Test
    fun errorMessageOnStoppedServiceProducesErrorStateWithPreservedMessage() {
        val state = DashboardStateAdapter.from(
            serviceState = BaseService.State.Stopped,
            profile = vlessProfile(),
            groupName = "",
            txRate = 0L,
            rxRate = 0L,
            latencyMs = null,
            connectedForMillis = 0L,
            nowMillis = 2_000L,
            errorMessage = "  Не удалось установить XHTTP-соединение  ",
        )

        assertEquals(ConnectionStatus.Error, state.connectionStatus)
        assertEquals("Не удалось установить XHTTP-соединение", state.errorMessage)
        assertFalse(state.shouldAnimateSpace)
        assertFalse(state.canRunConnectionTest)
    }

    @Test
    fun activeConnectedStateIgnoresStaleErrorMessageSafely() {
        val state = DashboardStateAdapter.from(
            serviceState = BaseService.State.Connected,
            profile = vlessProfile(),
            groupName = "Основная",
            txRate = 500L,
            rxRate = 1500L,
            latencyMs = 80L,
            connectedForMillis = 10_000L,
            nowMillis = 12_000L,
            errorMessage = "stale error",
        )

        assertEquals(ConnectionStatus.Connected, state.connectionStatus)
        assertNull(state.errorMessage)
        assertTrue(state.shouldAnimateSpace)
        assertTrue(state.canRunConnectionTest)
    }

    @Test
    fun disconnectingKeepsSpaceAnimatedInDashboardAndShell() {
        val state = DashboardStateAdapter.from(
            serviceState = BaseService.State.Stopping,
            profile = vlessProfile(),
            groupName = "Основная",
            txRate = 0L,
            rxRate = 0L,
            latencyMs = null,
            connectedForMillis = 0L,
            nowMillis = 3_000L,
        )

        assertEquals(ConnectionStatus.Disconnecting, state.connectionStatus)
        assertTrue(state.shouldAnimateSpace)
        assertFalse(state.canRunConnectionTest)
        assertTrue(isShellSpaceActive(BaseService.State.Stopping))
        assertTrue(isShellSpaceActive(BaseService.State.Connecting))
        assertTrue(isShellSpaceActive(BaseService.State.Connected))
        assertFalse(isShellSpaceActive(BaseService.State.Idle))
        assertFalse(isShellSpaceActive(BaseService.State.Stopped))
    }

    private fun vlessProfile(
        id: Long = 42L,
        name: String = "Bridge-igor",
    ): ProxyEntity {
        val bean = VMessBean().apply {
            this.name = name
            alterId = -1
        }
        return ProxyEntity(
            id = id,
            type = ProxyEntity.TYPE_VMESS,
            vmessBean = bean,
        )
    }
}
