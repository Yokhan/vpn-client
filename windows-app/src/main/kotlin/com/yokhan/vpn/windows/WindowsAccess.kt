package com.yokhan.gates.windows

import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import com.google.gson.JsonArray
import java.net.URI

private val WINDOWS_PROXY_ROUTE_IDS = setOf("bridge", "relay", "naive", "hy2", "nl-tcp", "se-hy2", "xhttp")

internal fun isWindowsProxyRouteId(value: String): Boolean =
    value.trim().lowercase() in WINDOWS_PROXY_ROUTE_IDS

internal fun windowsAutoRouteCandidates(
    routeOrder: List<String>,
    availableProxyRoutes: List<String>,
    includeUnlistedRoutes: Boolean,
): List<String> {
    val available = availableProxyRoutes.filter { it != "direct" }.distinct()
    val ordered = routeOrder.filter { it != "direct" && it in available }
    return if (includeUnlistedRoutes) ordered + available.filterNot { it in ordered } else ordered
}

internal fun validWindowsProxyRouteTags(outbounds: JsonArray?): List<String> {
    if (outbounds == null) return emptyList()
    return outbounds.mapNotNull { value ->
        runCatching {
            val outbound = value.asJsonObject
            val type = outbound.get("type")?.asString
            val tag = outbound.get("tag")?.asString.orEmpty()
            val isProxyType = type in setOf("vless", "naive", "hysteria2") ||
                (type == "socks" && tag == WINDOWS_XHTTP_ROUTE_TAG)
            val hasAddress = !outbound.get("server")?.asString.isNullOrBlank()
            val hasValidPort = outbound.get("server_port")?.asInt in 1..65535
            tag.takeIf { isProxyType && isWindowsProxyRouteId(it) && hasAddress && hasValidPort }
        }.getOrNull()
    }.distinct()
}

internal fun subscriptionJsonEndpoint(input: String): String {
    val uri = URI(input.trim())
    require(uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank())
    require(uri.rawUserInfo == null && uri.rawFragment == null)
    require(!input.contains("REPLACE_WITH_PERSONAL_TOKEN"))
    val path = uri.rawPath.orEmpty().trimEnd('/')
    val endpointPath = if (Regex("^/(?:gates/)?api/sub/[^/]+$").matches(path)) {
        "$path/singbox"
    } else {
        path
    }
    return buildString {
        append("https://")
        append(uri.rawAuthority)
        append(endpointPath)
        uri.rawQuery?.let { append('?'); append(it) }
    }
}

internal fun hasImportedTunnelProfile(json: String): Boolean = runCatching {
    val root = JsonParser.parseString(json).asJsonObject
    val outbounds = root.getAsJsonArray("outbounds") ?: return false
    outbounds.any { value ->
        val outbound = value.asJsonObject
        outbound.get("type")?.asString in setOf("vless", "naive", "hysteria2") &&
            !outbound.get("tag")?.asString.isNullOrBlank() &&
            !outbound.get("server")?.asString.isNullOrBlank() &&
            outbound.get("server_port")?.asInt in 1..65535
    }
}.getOrDefault(false)

internal fun redactedSubscriptionUrl(url: String): String = if (url.isBlank()) "" else "<redacted>"

internal fun windowsImportedProfileConfig(config: WindowsAppConfig, source: String, json: String): WindowsAppConfig {
    val outbounds = JsonParser.parseString(json).asJsonObject.getAsJsonArray("outbounds")
    val proxyTags = outbounds.mapNotNull { value ->
        val outbound = value.asJsonObject
        outbound.get("tag")?.asString?.takeIf {
            outbound.get("type")?.asString in setOf("vless", "hysteria2", "naive") && it.isNotBlank()
        }
    }.distinct()
    val tags = outbounds.mapNotNull { it.asJsonObject.get("tag")?.asString }.toSet()
    // XHTTP is the only transport that survives the current DPI, so an account
    // or bootstrap profile selects it automatically instead of leaving the user on a dead route.
    val preferredRoute = when {
        source in setOf("account", "bootstrap") && "xhttp" in tags -> "xhttp"
        config.profileSource == "bootstrap" && source != "bootstrap" &&
            config.activeRoute != "auto" && config.activeRoute !in tags ->
            if ("auto" in tags) "auto" else proxyTags.firstOrNull() ?: config.activeRoute
        else -> config.activeRoute
    }
    require(preferredRoute == "auto" || preferredRoute in tags) { "Selected route is missing from profile" }
    val order = when {
        source == "manual" && "auto" !in tags -> proxyTags
        "xhttp" in tags -> listOf("xhttp") + config.routeOrder.filter { it != "xhttp" && it in tags }
        else -> config.routeOrder
    }
    return config.copy(
        profileSource = source,
        activeRoute = preferredRoute,
        routeOrder = order,
    )
}

internal fun redactedCliArguments(command: String, arguments: List<String>): List<String> =
    if (command == "import-sub" && arguments.isNotEmpty()) listOf("<redacted>") else arguments

/**
 * Merges a valid VLESS/XHTTP outbound from `/api/app/xhttp` into a `/api/app/singbox` profile
 * when the profile does not already declare an XHTTP outbound.
 * Returns [singboxJson] verbatim if merging is unnecessary or [xhttpJson] does not contain a valid XHTTP outbound.
 */
internal fun mergeWindowsXhttpProfile(singboxJson: String, xhttpJson: String): String = runCatching {
    val singboxRoot = JsonParser.parseString(singboxJson).asJsonObject
    if (windowsXhttpOutbound(singboxRoot) != null) return@runCatching singboxJson
    val xhttpRoot = JsonParser.parseString(xhttpJson).asJsonObject
    val xhttpOutbound = windowsXhttpOutbound(xhttpRoot) ?: return@runCatching singboxJson
    val tag = xhttpOutbound.get("tag")?.asString.orEmpty()
    val server = xhttpOutbound.get("server")?.asString.orEmpty()
    val port = xhttpOutbound.get("server_port")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt ?: 0
    val uuid = xhttpOutbound.get("uuid")?.asString.orEmpty()
    if (tag != WINDOWS_XHTTP_ROUTE_TAG || server.isBlank() || port !in 1..65535 || uuid.isBlank()) {
        return@runCatching singboxJson
    }
    val outbounds = singboxRoot.getAsJsonArray("outbounds") ?: return@runCatching singboxJson
    if (outbounds.any { it.isJsonObject && it.asJsonObject.get("tag")?.asString == WINDOWS_XHTTP_ROUTE_TAG }) {
        return@runCatching singboxJson
    }
    val rebuilt = JsonArray()
    var inserted = false
    outbounds.forEach { element ->
        val obj = element.takeIf { it.isJsonObject }?.asJsonObject
        val type = obj?.get("type")?.asString
        if (!inserted && type in setOf("vless", "naive", "hysteria2")) {
            rebuilt.add(xhttpOutbound.deepCopy())
            inserted = true
        }
        if (obj != null && obj.get("tag")?.asString == "auto" && type in setOf("selector", "urltest")) {
            val autoCopy = obj.deepCopy()
            val candidates = autoCopy.getAsJsonArray("outbounds")
            if (candidates != null && candidates.none { it.isJsonPrimitive && it.asString == WINDOWS_XHTTP_ROUTE_TAG }) {
                val updatedCandidates = JsonArray().apply {
                    add(WINDOWS_XHTTP_ROUTE_TAG)
                    candidates.forEach { add(it) }
                }
                autoCopy.add("outbounds", updatedCandidates)
            }
            rebuilt.add(autoCopy)
        } else {
            rebuilt.add(element)
        }
    }
    if (!inserted) {
        rebuilt.add(xhttpOutbound.deepCopy())
    }
    singboxRoot.add("outbounds", rebuilt)
    GsonBuilder().disableHtmlEscaping().create().toJson(singboxRoot)
}.getOrDefault(singboxJson)
