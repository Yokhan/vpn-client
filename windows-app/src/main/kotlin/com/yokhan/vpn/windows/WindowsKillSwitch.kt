package com.yokhan.gates.windows

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.yokhan.gates.shared.ui.dashboard.DashboardUiLabels

internal enum class WindowsProtectionState {
    UNAVAILABLE, DISABLED, BLOCKED, ARMED, ERROR;

    val retainsProtection: Boolean get() = this in setOf(BLOCKED, ARMED, ERROR)
}

internal fun parseWindowsProtectionState(result: RuntimeCommandResult): WindowsProtectionState =
    if (result.exitCode != 0) WindowsProtectionState.UNAVAILABLE
    else WindowsProtectionState.entries.firstOrNull { it.name == result.output.trim() }
        ?: WindowsProtectionState.UNAVAILABLE

internal fun windowsProtectionLabel(state: WindowsProtectionState): String = when (state) {
    WindowsProtectionState.UNAVAILABLE -> "Состояние защиты недоступно"
    WindowsProtectionState.DISABLED -> "Защита при обрыве выключена"
    WindowsProtectionState.BLOCKED -> "Трафик выбранных EXE заблокирован (VPN отключён)"
    WindowsProtectionState.ARMED -> "Выбранные EXE защищены (выход только через GATES)"
    WindowsProtectionState.ERROR -> "Ошибка защиты. Не считайте соединение защищённым"
}

internal fun windowsPrimaryActionIsStop(
    connected: Boolean,
    killSwitchEnabled: Boolean,
    protectionState: WindowsProtectionState,
): Boolean = when {
    connected -> true
    protectionState == WindowsProtectionState.ERROR -> true
    protectionState == WindowsProtectionState.ARMED -> true
    protectionState == WindowsProtectionState.BLOCKED && !killSwitchEnabled -> true
    else -> false
}

internal suspend fun enableWindowsKillSwitchAtomically(
    pickedExe: String?,
    resolveTarget: (String) -> String,
    readRuntimeMode: () -> String,
    addProxyExe: (String) -> RuntimeCommandResult,
    removeProxyExe: (String) -> RuntimeCommandResult,
    setRuntimeMode: suspend (String) -> RuntimeCommandResult,
    enableKillSwitch: suspend () -> RuntimeCommandResult,
): Pair<String, RuntimeCommandResult> {
    val previousRuntimeMode = readRuntimeMode()
    var addedExe: String? = null
    var switchedToTun = false

    if (pickedExe != null) {
        val resolvedExe = resolveTarget(pickedExe)
        val added = addProxyExe(resolvedExe)
        if (added.exitCode != 0) {
            return "add-app-proxy" to added
        }
        addedExe = resolvedExe
    }

    if (previousRuntimeMode != "tun") {
        val tunSet = setRuntimeMode("tun")
        if (tunSet.exitCode != 0) {
            addedExe?.let { runCatching { removeProxyExe(it) } }
            return "set-runtime" to tunSet
        }
        switchedToTun = true
    }

    val killSwitchResult = enableKillSwitch()
    if (killSwitchResult.exitCode != 0) {
        if (switchedToTun) {
            runCatching { setRuntimeMode(previousRuntimeMode) }
        }
        addedExe?.let { runCatching { removeProxyExe(it) } }
    }
    return "set-kill-switch" to killSwitchResult
}

internal fun windowsProtectionDashboardLabels(
    state: WindowsProtectionState,
    enabled: Boolean,
    connected: Boolean,
): DashboardUiLabels {
    val primaryStop = windowsPrimaryActionIsStop(connected, enabled, state)
    val base = if (primaryStop && !connected) {
        DashboardUiLabels.Russian.copy(
            connectAction = "ОТКЛЮЧИТЬ VPN",
            orbIdle = "СТОП",
        )
    } else {
        DashboardUiLabels.Russian
    }
    return when {
        state == WindowsProtectionState.BLOCKED && enabled && !connected -> base.copy(
            disconnected = "ТРАФИК ЗАБЛОКИРОВАН",
            connectAction = "ПОДКЛЮЧИТЬ VPN",
            orbIdle = "СТАРТ",
            tapConnect = "Защита при обрыве активна",
        )
        state == WindowsProtectionState.BLOCKED -> base.copy(
            disconnected = "ТРАФИК ЗАБЛОКИРОВАН",
            tapConnect = "Защита при обрыве",
        )
        state == WindowsProtectionState.ERROR -> base.copy(
            disconnected = "ЗАЩИТА НЕ ПОДТВЕРЖДЕНА",
            tapConnect = "Ошибка защиты",
        )
        state == WindowsProtectionState.ARMED && !connected -> base.copy(
            disconnected = "ЗАЩИТА АКТИВНА",
            tapConnect = "Защита при обрыве",
        )
        state == WindowsProtectionState.UNAVAILABLE && enabled -> base.copy(
            disconnected = "ЗАЩИТА НЕ ПОДТВЕРЖДЕНА",
            tapConnect = "Служба недоступна",
        )
        else -> base
    }
}

internal fun windowsProtectionPayloadJson(config: WindowsAppConfig): String =
    windowsProtectionConfig("{}", config)

internal fun windowsProtectionConfig(configJson: String, config: WindowsAppConfig): String {
    if (!config.killSwitchEnabled) return configJson
    require(config.runtimeMode == "tun") { "GATES_PROTECTION_REQUIRES_TUN" }
    val paths = config.appProxyProcessPaths.distinctBy(String::lowercase)
    require(paths.isNotEmpty() && paths.size <= 128 && paths.all(::isWindowsProtectionExe)) {
        "GATES_PROTECTION_REQUIRES_EXE_PATHS"
    }
    val names = paths.map { it.substringAfterLast('\\').lowercase() }.toSet()
    require(config.appProxyProcessNames.all { it.lowercase() in names }) {
        "GATES_PROTECTION_REQUIRES_EXE_PATHS"
    }
    require(config.appDirectProcessPaths.none { direct -> paths.any { it.equals(direct, true) } }) {
        "GATES_PROTECTION_CONFLICT"
    }
    val root = JsonParser.parseString(configJson).asJsonObject
    require(!root.has("gates_protection")) { "GATES_PROTECTION_CONFIG_CONFLICT" }
    root.add("gates_protection", JsonObject().apply {
        addProperty("schema", 1)
        add("protected_executables", JsonArray().apply { paths.forEach(::add) })
    })
    return root.toString()
}

/**
 * Builds the JSON sent to the Windows Runtime service: sing-box config plus the
 * optional selected-app protection block and the optional XHTTP sidecar spec.
 *
 * The generated `runtime/config.json` stays a pure sing-box document so local
 * `sing-box check` and proxy mode keep working; transport metadata is merged
 * only at the service boundary.
 */
internal fun windowsServiceTransportConfig(
    configJson: String,
    xhttpSpecJson: String?,
    config: WindowsAppConfig,
): String {
    var result = configJson
    if (config.killSwitchEnabled) result = windowsProtectionConfig(result, config)
    if (xhttpSpecJson.isNullOrBlank()) return result
    val root = JsonParser.parseString(result).asJsonObject
    require(!root.has("gates_xhttp")) { "GATES_XHTTP_CONFIG_CONFLICT" }
    root.add("gates_xhttp", JsonParser.parseString(xhttpSpecJson))
    return root.toString()
}

private fun isWindowsProtectionExe(path: String): Boolean {
    if (!Regex("^[A-Za-z]:\\\\").containsMatchIn(path) || !path.endsWith(".exe", true)) return false
    if (path.drop(2).any { it.isISOControl() || it in "<>:\"|?*/" }) return false
    return path.drop(3).split('\\').all {
        it.isNotEmpty() && it !in setOf(".", "..") && !it.endsWith('.') && !it.endsWith(' ')
    }
}
