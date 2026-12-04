package com.yokhan.gates.app.ui

import com.yokhan.gates.shared.domain.ConnectionSnapshot
import com.yokhan.gates.shared.domain.ConnectionStatus
import com.yokhan.gates.shared.domain.DashboardState
import com.yokhan.gates.shared.domain.DashboardStateMapper
import com.yokhan.gates.shared.domain.ProfileSummary
import com.yokhan.gates.shared.domain.TrafficSnapshot
import com.yokhan.gates.shared.domain.VpnProtocol
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.database.ProxyEntity

internal object DashboardStateAdapter {
    fun from(
        serviceState: BaseService.State,
        profile: ProxyEntity?,
        groupName: String?,
        txRate: Long,
        rxRate: Long,
        latencyMs: Long?,
        connectedForMillis: Long,
        nowMillis: Long,
        connectionTestRunning: Boolean = false,
        errorMessage: String? = null,
    ): DashboardState {
        val normalizedError = errorMessage?.trim()?.takeIf { it.isNotEmpty() }
        val baseStatus = serviceState.toSharedStatus()
        val effectiveStatus = if (normalizedError != null && baseStatus == ConnectionStatus.Disconnected) {
            ConnectionStatus.Error
        } else {
            baseStatus
        }
        val effectiveError = if (effectiveStatus == ConnectionStatus.Error) normalizedError else null
        return DashboardStateMapper.from(
            ConnectionSnapshot(
                status = effectiveStatus,
                activeProfile = profile?.toProfileSummary(groupName),
                traffic = TrafficSnapshot(
                    uploadBytesPerSecond = txRate.coerceAtLeast(0L),
                    downloadBytesPerSecond = rxRate.coerceAtLeast(0L),
                    latencyMs = latencyMs?.coerceAtLeast(0L),
                    capturedAtMillis = nowMillis.coerceAtLeast(0L),
                ),
                connectedForMillis = connectedForMillis.coerceAtLeast(0L),
                errorMessage = effectiveError,
            ),
        ).let { mapped ->
            mapped.copy(
                shouldAnimateSpace = mapped.shouldAnimateSpace || effectiveStatus == ConnectionStatus.Disconnecting,
                isConnectionTestRunning = connectionTestRunning,
            )
        }
    }

    private fun BaseService.State.toSharedStatus(): ConnectionStatus {
        return when (this) {
            BaseService.State.Connected -> ConnectionStatus.Connected
            BaseService.State.Connecting -> ConnectionStatus.Connecting
            BaseService.State.Stopping -> ConnectionStatus.Disconnecting
            BaseService.State.Idle -> ConnectionStatus.Disconnected
            BaseService.State.Stopped -> ConnectionStatus.Disconnected
        }
    }

    private fun ProxyEntity.toProfileSummary(groupName: String?): ProfileSummary {
        return ProfileSummary(
            id = id,
            name = displayName().orEmpty(),
            protocol = displayType().toVpnProtocol(),
            protocolLabel = displayType().ifBlank { VpnProtocol.Unknown.name.uppercase() },
            subscriptionLabel = groupName?.trim()?.takeIf { it.isNotEmpty() },
        )
    }

    private fun String.toVpnProtocol(): VpnProtocol {
        return when (uppercase()) {
            "VLESS" -> VpnProtocol.Vless
            "VMESS" -> VpnProtocol.Vmess
            "TROJAN" -> VpnProtocol.Trojan
            "SHADOWSOCKS", "SS" -> VpnProtocol.Shadowsocks
            "SOCKS", "SOCKS5" -> VpnProtocol.Socks
            "WIREGUARD", "WG" -> VpnProtocol.WireGuard
            else -> VpnProtocol.Unknown
        }
    }
}
