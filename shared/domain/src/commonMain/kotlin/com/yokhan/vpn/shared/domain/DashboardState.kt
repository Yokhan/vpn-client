package com.yokhan.gates.shared.domain

data class DashboardState(
    val connectionStatus: ConnectionStatus,
    val activeProfileName: String,
    val activeProfileProtocol: VpnProtocol,
    val activeProfileProtocolLabel: String,
    val activeProfileSubtitle: String,
    val uploadRate: RateDisplay,
    val downloadRate: RateDisplay,
    val latency: LatencyDisplay,
    val uploadLabel: String,
    val downloadLabel: String,
    val latencyLabel: String,
    val timerLabel: String,
    val shouldAnimateSpace: Boolean,
    val canRunConnectionTest: Boolean,
    val isConnectionTestRunning: Boolean = false,
    val errorMessage: String?,
)

object DashboardStateMapper {
    fun from(snapshot: ConnectionSnapshot): DashboardState {
        val profile = snapshot.activeProfile
        return DashboardState(
            connectionStatus = snapshot.status,
            activeProfileName = profile?.name ?: "Нет конфигурации",
            activeProfileProtocol = profile?.protocol ?: VpnProtocol.Unknown,
            activeProfileProtocolLabel = profile?.protocolLabel ?: VpnProtocol.Unknown.name.uppercase(),
            activeProfileSubtitle = profile?.subtitle() ?: "Выберите профиль",
            uploadRate = RateDisplay(snapshot.traffic.uploadBytesPerSecond),
            downloadRate = RateDisplay(snapshot.traffic.downloadBytesPerSecond),
            latency = LatencyDisplay(snapshot.traffic.latencyMs),
            uploadLabel = snapshot.traffic.uploadBytesPerSecond.toRateLabel(),
            downloadLabel = snapshot.traffic.downloadBytesPerSecond.toRateLabel(),
            latencyLabel = snapshot.traffic.latencyMs?.let { "${it} мс" } ?: "--",
            timerLabel = snapshot.connectedForMillis.toTimerLabel(),
            shouldAnimateSpace = snapshot.isRunning || snapshot.status == ConnectionStatus.Disconnecting,
            canRunConnectionTest = snapshot.status == ConnectionStatus.Connected,
            isConnectionTestRunning = false,
            errorMessage = snapshot.errorMessage?.takeIf { it.isNotBlank() },
        )
    }

    private fun ProfileSummary.subtitle(): String {
        val cleanSubscription = subscriptionLabel?.trim()?.takeIf { it.isNotEmpty() }
        return cleanSubscription?.let { "$protocolLabel · $it" } ?: protocolLabel
    }

    private fun Long.toRateLabel(): String {
        require(this >= 0) { "rate must be non-negative" }
        if (this < 1024) return "$this B/s"
        val kbTenths = kotlin.math.round((this / 1024.0) * 10.0).toLong()
        if (kbTenths < 10_240L) return "${formatTenths(kbTenths)} KB/s"
        val mbTenths = kotlin.math.round((this / (1024.0 * 1024.0)) * 10.0).toLong()
        return "${formatTenths(mbTenths)} MB/s"
    }

    private fun Long.toTimerLabel(): String {
        val totalSeconds = this / 1000
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return "${hours.pad2()}:${minutes.pad2()}:${seconds.pad2()}"
    }

    private fun Long.pad2(): String = if (this < 10) "0$this" else toString()

    private fun formatTenths(tenths: Long): String {
        val whole = tenths / 10
        val frac = tenths % 10
        return if (frac == 0L) whole.toString() else "$whole.$frac"
    }
}
