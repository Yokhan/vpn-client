package com.yokhan.gates.app.manifest

import android.util.Log
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.nekohasekai.sagernet.BuildConfig
import net.i2p.crypto.eddsa.EdDSAEngine
import net.i2p.crypto.eddsa.EdDSAPublicKey
import net.i2p.crypto.eddsa.spec.EdDSANamedCurveTable
import net.i2p.crypto.eddsa.spec.EdDSAPublicKeySpec
import java.security.MessageDigest
import java.security.SignatureException

class YokhanRouteManifestVerifier(
    private val publicKeys: Map<String, String> = parsePublicKeys(BuildConfig.YOKHAN_ROUTE_MANIFEST_PUBLIC_KEYS),
    private val appVersionCode: Int = BuildConfig.VERSION_CODE,
) {

    fun verify(
        rawJson: String,
        nowSeconds: Long = System.currentTimeMillis() / 1000L,
        allowExpired: Boolean = false,
    ): YokhanRouteManifest {
        val manifest = parseManifest(rawJson)
        val signature = manifest.signature ?: error("Manifest is unsigned")
        require(signature.alg == "Ed25519") { "Unsupported manifest signature: ${signature.alg}" }
        require(manifest.version in SUPPORTED_MANIFEST_VERSIONS) {
            "Unsupported manifest version: ${manifest.version}"
        }
        require(manifest.routes.isNotEmpty()) { "Manifest has no routes" }
        require(manifest.minAppVersion <= appVersionCode) {
            "App version is too old for this manifest"
        }
        if (!allowExpired) {
            require(!manifest.isExpired(nowSeconds)) { "Manifest is expired" }
        }

        val publicKey = publicKeys[signature.keyId]
            ?: error("Unknown manifest key id: ${signature.keyId}")
        val payload = canonicalUnsignedPayload(rawJson)
        val signatureBytes = decodeBase64Url(signature.value)
        val publicKeyBytes = decodeBase64Url(publicKey)
        if (BuildConfig.DEBUG) {
            runCatching {
                Log.i(
                    LOG_TAG,
                    "manifest_verify version=${manifest.version} allow_expired=$allowExpired " +
                        "key_id=${signature.keyId} payload_len=${payload.size} " +
                        "payload_sha256=${sha256Hex(payload)} public_key_len=${publicKeyBytes.size} " +
                        "public_key_sha256=${sha256Hex(publicKeyBytes)} signature_len=${signatureBytes.size}",
                )
            }
        }
        require(verifyEd25519(payload, signatureBytes, publicKeyBytes)) {
            "Manifest signature is invalid"
        }
        return manifest
    }

    fun verifyOfflineFallback(
        rawJson: String,
        nowSeconds: Long = System.currentTimeMillis() / 1000L,
    ): YokhanRouteManifest = verify(rawJson, nowSeconds = nowSeconds, allowExpired = true)

    private fun verifyEd25519(payload: ByteArray, signature: ByteArray, publicKey: ByteArray): Boolean {
        require(publicKey.size == ED25519_PUBLIC_KEY_BYTES) { "Ed25519 public key must be 32 bytes" }
        if (signature.size != ED25519_SIGNATURE_BYTES) return false
        val curve = EdDSANamedCurveTable.getByName(EdDSANamedCurveTable.ED_25519)
        val verifier = EdDSAEngine(MessageDigest.getInstance(curve.hashAlgorithm))
        verifier.initVerify(EdDSAPublicKey(EdDSAPublicKeySpec(publicKey, curve)))
        verifier.update(payload)
        return try {
            verifier.verify(signature)
        } catch (_: SignatureException) {
            false
        }
    }

    companion object {
        internal val SUPPORTED_MANIFEST_VERSIONS = setOf(1, 2, 3)

        fun parsePublicKeys(value: String): Map<String, String> {
            val raw = value.trim()
            if (raw.isBlank()) return emptyMap()
            return raw.split(',')
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .associate { entry ->
                    val keyId = entry.substringBefore(':', DEFAULT_KEY_ID).trim()
                    val key = entry.substringAfter(':', entry).trim()
                    keyId to key
                }
        }

        fun decodeBase64Url(value: String): ByteArray {
            val cleaned = buildString(value.length) {
                for (ch in value) {
                    if (!ch.isWhitespace()) append(ch)
                }
            }.trimEnd('=')
            require(cleaned.length % 4 != 1) { "Invalid base64url length" }
            val out = ByteArray((cleaned.length * 3) / 4)
            var outIndex = 0
            var buffer = 0
            var bits = 0
            for (ch in cleaned) {
                val sextet = when (ch) {
                    in 'A'..'Z' -> ch.code - 'A'.code
                    in 'a'..'z' -> ch.code - 'a'.code + 26
                    in '0'..'9' -> ch.code - '0'.code + 52
                    '-', '+' -> 62
                    '_', '/' -> 63
                    else -> throw IllegalArgumentException("Invalid base64url character: $ch")
                }
                buffer = (buffer shl 6) or sextet
                bits += 6
                if (bits >= 8) {
                    bits -= 8
                    out[outIndex++] = ((buffer shr bits) and 0xFF).toByte()
                }
            }
            return if (outIndex == out.size) out else out.copyOf(outIndex)
        }

        internal fun canonicalUnsignedPayload(rawJson: String): ByteArray {
            val root = JsonParser.parseString(rawJson).asJsonObject
            return canonicalObject(root, skipSignature = true).toByteArray(Charsets.UTF_8)
        }

        internal fun parseManifest(rawJson: String): YokhanRouteManifest {
            val root = JsonParser.parseString(rawJson).asJsonObject
            val subject = root.obj("subject")
            val fallback = root.obj("fallback")
            val entriesById = parseEntries(root.arr("entries"))
            val signature = root.obj("signature")?.let {
                YokhanRouteManifestSignature(
                    alg = it.str("alg"),
                    keyId = it.str("key_id"),
                    value = it.str("value"),
                )
            }

            return YokhanRouteManifest(
                version = root.int("version"),
                manifestId = root.str("manifest_id"),
                channel = root.str("channel"),
                subject = YokhanRouteManifestSubject(
                    username = subject?.str("username").orEmpty(),
                    device = subject?.str("device").orEmpty(),
                ),
                issuedAt = root.long("issued_at"),
                expiresAt = root.long("expires_at"),
                minAppVersion = root.int("min_app_version"),
                routes = parseRoutes(root.arr("routes"), entriesById),
                fallback = YokhanRouteFallback(
                    usePreviousKnownGood = fallback?.bool("use_previous_known_good") ?: false,
                    compatibilitySubscriptionUrl = fallback?.str("compat_subscription_url").orEmpty(),
                    previousKnownGood = fallback?.obj("previous_known_good")?.let {
                        YokhanPreviousKnownGood(
                            enabled = it.bool("enabled"),
                            maxAgeSeconds = it.long("max_age_seconds"),
                        )
                    },
                ),
                policy = parsePolicy(root.obj("policy")),
                diagnostics = parseDiagnostics(root.obj("diagnostics")),
                signature = signature,
            )
        }

        private fun parseEntries(entries: JsonArray?): Map<String, YokhanRouteEndpoint> {
            if (entries == null) return emptyMap()
            return buildMap {
                for (element in entries) {
                    if (!element.isJsonObject) continue
                    val entry = element.asJsonObject
                    val id = entry.str("id")
                    if (id.isBlank()) continue
                    put(
                        id,
                        YokhanRouteEndpoint(
                            role = entry.str("role"),
                            host = entry.str("host"),
                            port = entry.int("port"),
                            transport = entry.str("transport"),
                            sni = entry.str("sni"),
                        ),
                    )
                }
            }
        }

        private fun parseRoutes(
            routes: JsonArray?,
            entriesById: Map<String, YokhanRouteEndpoint>,
        ): List<YokhanRouteRecipe> {
            if (routes == null) return emptyList()
            return routes.mapNotNull { element ->
                if (!element.isJsonObject) return@mapNotNull null
                val route = element.asJsonObject
                val transport = route.obj("transport")
                val entryId = route.str("entry_id")
                val resolvedIngress = parseEndpoint(route.obj("ingress"))
                    ?: entriesById[entryId]?.let { entry ->
                        entry.copy(
                            transport = transport?.str("network").orEmpty().ifBlank {
                                entry.transport.ifBlank { route.str("family") }
                            },
                            sni = transport?.str("sni").orEmpty().ifBlank { entry.sni },
                        )
                    }
                YokhanRouteRecipe(
                    id = route.str("id"),
                    family = route.str("family"),
                    label = route.str("label"),
                    enabled = route.bool("enabled", default = true),
                    priority = route.int("priority"),
                    stability = route.str("stability"),
                    compatibility = route.bool("compatibility"),
                    appPrimary = route.bool("app_primary"),
                    link = route.str("link"),
                    policyVersion = route.int("policy_version"),
                    ingress = resolvedIngress,
                    expectedExit = parseEndpoint(route.obj("expected_exit")),
                    health = route.obj("health")?.let { health ->
                        YokhanRouteHealth(
                            status = health.str("status"),
                            lastCheckedAt = health.long("last_checked_at"),
                            score = health.get("score")?.takeIf { it.isJsonPrimitive && !it.isJsonNull }
                                ?.let { runCatching { it.asInt }.getOrNull() },
                        )
                    },
                )
            }
        }

        private fun parsePolicy(policy: JsonObject?): YokhanManifestPolicy? {
            if (policy == null) return null
            val ruDirect = policy.obj("ru_direct")?.let {
                YokhanRuDirectPolicy(
                    required = it.bool("required"),
                    version = it.str("version"),
                )
            }
            val rawCompatibility = policy.obj("raw_compatibility")?.let {
                YokhanRawCompatibilityPolicy(
                    isolated = it.bool("isolated"),
                    risk = it.str("risk"),
                )
            }
            return YokhanManifestPolicy(
                version = policy.int("version"),
                routeOrder = parseStringArray(policy.arr("route_order")),
                selection = parseSelectionPolicy(policy.obj("selection")),
                ruDirect = ruDirect,
                rawCompatibility = rawCompatibility,
                client = parseClientPolicy(policy.obj("client")),
                preferredRoute = policy.str("preferred_route"),
                labRoutes = parseLabRoutes(policy.arr("lab_routes")),
            )
        }

        private fun parseSelectionPolicy(value: JsonObject?): YokhanRouteSelectionPolicy? {
            if (value == null) return null
            return YokhanRouteSelectionPolicy(
                mode = value.str("mode"),
                tieBreaker = value.str("tie_breaker"),
                avoidStatuses = parseStringArray(value.arr("avoid_statuses")),
                probeBeforeConnect = value.bool("probe_before_connect"),
                localProbeLimit = value.int("local_probe_limit", default = 2),
                usePreviousKnownGood = value.bool("use_previous_known_good"),
                serverHealthRole = value.str("server_health_role", default = "advisory"),
                switchMargin = value.int("switch_margin", default = 15),
                switchCooldownSeconds = value.long("switch_cooldown_seconds", default = 600L),
                challengerSuccessesRequired = value.int("challenger_successes_required", default = 2),
                quarantineInitialSeconds = value.long("quarantine_initial_seconds", default = 900L),
                quarantineMaxSeconds = value.long("quarantine_max_seconds", default = 7200L),
                networkBuckets = parseStringArray(value.arr("network_buckets")),
                quality = parseQualityPolicy(value.obj("quality")),
            )
        }

        private fun parseQualityPolicy(value: JsonObject?): YokhanRouteQualityPolicy? {
            if (value == null) return null
            return YokhanRouteQualityPolicy(
                telemetrySchema = value.int("telemetry_schema", default = 2),
                evaluationMode = value.str("evaluation_mode", default = "advisory_only"),
                autoSwitchEnabled = value.bool("auto_switch_enabled", default = false),
                activeProbeEnabled = value.bool("active_probe_enabled", default = false),
                degradedThroughputKbps = value.long("degraded_throughput_kbps", default = 256L),
                degradedTtfbMs = value.long("degraded_ttfb_ms", default = 3_000L),
                stallMaxBytes = value.long("stall_max_bytes", default = 32_768L),
                stallMinDurationMs = value.long("stall_min_duration_ms", default = 5_000L),
                softFailuresRequired = value.int("soft_failures_required", default = 2),
                verifyAfterSwitch = value.bool("verify_after_switch", default = true),
            )
        }

        private fun parseClientPolicy(value: JsonObject?): YokhanClientPolicy? {
            if (value == null) return null
            return YokhanClientPolicy(
                version = value.str("version"),
                dns = value.obj("dns")?.let {
                    YokhanDnsPolicy(
                        mode = it.str("mode"),
                        foreignResolver = it.str("foreign_resolver"),
                        ruDirectResolver = it.str("ru_direct_resolver"),
                    )
                },
                fingerprint = value.obj("fingerprint")?.let {
                    YokhanFingerprintPolicy(
                        mode = it.str("mode"),
                        default = it.str("default"),
                        allowed = parseStringArray(it.arr("allowed")),
                        rollout = it.str("rollout"),
                    )
                },
                tlsFragmentation = value.obj("tls_fragmentation")?.let {
                    YokhanTlsFragmentationPolicy(
                        mode = it.str("mode"),
                        rollout = it.str("rollout"),
                    )
                },
            )
        }

        private fun parseLabRoutes(array: JsonArray?): List<YokhanLabRoutePolicy> {
            if (array == null) return emptyList()
            return array.mapNotNull { element ->
                if (!element.isJsonObject) return@mapNotNull null
                val route = element.asJsonObject
                YokhanLabRoutePolicy(
                    id = route.str("id"),
                    family = route.str("family"),
                    enabled = route.bool("enabled"),
                    channel = route.str("channel"),
                )
            }
        }

        private fun parseDiagnostics(diagnostics: JsonObject?): YokhanManifestDiagnostics? {
            if (diagnostics == null) return null
            return YokhanManifestDiagnostics(
                expectedExit = parseEndpoint(diagnostics.obj("expected_exit")),
                requiredReportFields = parseStringArray(diagnostics.arr("required_report_fields")),
                probeTargets = parseStringArray(diagnostics.arr("probe_targets")),
            )
        }

        private fun parseEndpoint(endpoint: JsonObject?): YokhanRouteEndpoint? {
            if (endpoint == null) return null
            return YokhanRouteEndpoint(
                role = endpoint.str("role"),
                host = endpoint.str("host"),
                port = endpoint.int("port"),
                transport = endpoint.str("transport"),
                sni = endpoint.str("sni"),
            )
        }

        private fun parseStringArray(array: JsonArray?): List<String> {
            if (array == null) return emptyList()
            return array.mapNotNull { element ->
                element.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
            }
        }

        private fun canonicalElement(element: JsonElement?): String = when {
            element == null || element.isJsonNull -> "null"
            element.isJsonObject -> canonicalObject(element.asJsonObject, skipSignature = false)
            element.isJsonArray -> element.asJsonArray.joinToString(",", "[", "]") { canonicalElement(it) }
            element.isJsonPrimitive -> {
                val primitive = element.asJsonPrimitive
                when {
                    primitive.isString -> canonicalString(primitive.asString)
                    primitive.isBoolean -> primitive.asBoolean.toString()
                    primitive.isNumber -> primitive.asString
                    else -> canonicalString(primitive.asString)
                }
            }
            else -> "null"
        }

        private fun canonicalObject(obj: JsonObject, skipSignature: Boolean): String {
            val keys = obj.keySet()
                .filterNot { skipSignature && it == "signature" }
                .sorted()
            return keys.joinToString(",", "{", "}") { key ->
                "${canonicalString(key)}:${canonicalElement(obj.get(key))}"
            }
        }

        private fun canonicalString(value: String): String = buildString(value.length + 2) {
            append('"')
            for (ch in value) {
                when (ch) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\b' -> append("\\b")
                    '\u000C' -> append("\\f")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (ch.code < 0x20) {
                        append("\\u%04x".format(ch.code))
                    } else {
                        append(ch)
                    }
                }
            }
            append('"')
        }

        private fun JsonObject.obj(key: String): JsonObject? =
            get(key)?.takeIf { it.isJsonObject }?.asJsonObject

        private fun JsonObject.arr(key: String): JsonArray? =
            get(key)?.takeIf { it.isJsonArray }?.asJsonArray

        private fun JsonObject.str(key: String, default: String = ""): String =
            get(key)?.takeIf { it.isJsonPrimitive }?.asString ?: default

        private fun JsonObject.int(key: String, default: Int = 0): Int =
            get(key)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asInt }.getOrNull() } ?: default

        private fun JsonObject.long(key: String, default: Long = 0L): Long =
            get(key)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asLong }.getOrNull() } ?: default

        private fun JsonObject.bool(key: String, default: Boolean = false): Boolean =
            get(key)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asBoolean }.getOrNull() } ?: default

        private const val DEFAULT_KEY_ID = "manifest-v1"
        private const val ED25519_PUBLIC_KEY_BYTES = 32
        private const val ED25519_SIGNATURE_BYTES = 64
        private const val LOG_TAG = "GatesManifest"

        private fun sha256Hex(value: ByteArray): String {
            return MessageDigest.getInstance("SHA-256")
                .digest(value)
                .joinToString("") { byte -> "%02x".format(byte) }
        }
    }
}
