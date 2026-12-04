package com.yokhan.gates.windows

import com.google.gson.JsonParser
import com.yokhan.gates.shared.domain.VpnProtocol

internal data class WindowsProfileRoute(
    val tag: String,
    val label: String,
    val protocol: String,
    val server: String,
)

internal fun activeRouteTitle(tag: String): String =
    when (tag.trim().lowercase()) {
        "auto" -> "АВТОМАТИЧЕСКИ"
        "bridge" -> "BRIDGE (VLESS)"
        "relay" -> "RELAY (VLESS)"
        "naive" -> "NAIVE (HTTPS)"
        "hy2" -> "HY2 (HYSTERIA2)"
        "xhttp" -> "XHTTP (XRAY)"
        "nl-tcp" -> "FINLAND VLESS (R1)"
        "se-hy2" -> "SE STOCKHOLM (HY2)"
        else -> tag.trim().uppercase()
    }

internal fun windowsRouteProtocol(route: String): VpnProtocol =
    when (route.trim().lowercase()) {
        "xhttp", "bridge", "relay", "nl-tcp" -> VpnProtocol.Vless
        "hy2", "se-hy2" -> VpnProtocol.Unknown
        "naive" -> VpnProtocol.Unknown
        else -> VpnProtocol.Unknown
    }

internal fun windowsRouteProtocolLabel(route: String): String =
    when (route.trim().lowercase()) {
        "xhttp" -> "XHTTP"
        "bridge", "relay", "nl-tcp" -> "VLESS"
        "naive" -> "HTTPS"
        "hy2", "se-hy2" -> "HYSTERIA2"
        "auto", "" -> "AUTO"
        else -> route.trim().uppercase()
    }

internal fun windowsProfileRoutes(json: String): List<WindowsProfileRoute> = runCatching {
    val outbounds = JsonParser.parseString(json).asJsonObject.getAsJsonArray("outbounds")
        ?: return emptyList()
    val valid = validWindowsProxyRouteTags(outbounds).toSet()
    outbounds.mapNotNull { value ->
        val item = value.asJsonObject
        val tag = item.get("tag")?.asString.orEmpty()
        if (tag !in valid) return@mapNotNull null
        WindowsProfileRoute(
            tag = tag,
            label = when (tag) {
                "nl-tcp" -> "Finland VLESS (r1)"
                "se-hy2" -> "SE Stockholm"
                "hy2" -> "Hysteria2"
                "bridge" -> "Bridge"
                "relay" -> "Relay"
                "naive" -> "Naive"
                "xhttp" -> "XHTTP (Xray)"
                else -> tag
            },
            protocol = when {
                item.getAsJsonObject("transport")?.get("type")?.asString == "xhttp" -> "VLESS / XHTTP"
                item.get("type")?.asString == "vless" -> "VLESS / TCP"
                item.get("type")?.asString == "hysteria2" -> "HY2 / UDP"
                item.get("type")?.asString == "naive" -> "HTTPS"
                else -> ""
            },
            server = item.get("server")?.asString.orEmpty(),
        )
    }.distinctBy { it.tag }
}.getOrDefault(emptyList())

internal fun windowsRouteTagForProfileId(id: Long, routes: List<WindowsProfileRoute>): String? =
    when {
        id == 1L -> "auto"
        id in 2L..(routes.size.toLong() + 1L) -> routes[(id - 2).toInt()].tag
        else -> null
    }
