package com.yokhan.gates.app.manifest

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import net.i2p.crypto.eddsa.EdDSAEngine
import net.i2p.crypto.eddsa.EdDSAPrivateKey
import net.i2p.crypto.eddsa.EdDSAPublicKey
import net.i2p.crypto.eddsa.KeyPairGenerator
import net.i2p.crypto.eddsa.spec.EdDSANamedCurveTable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.MessageDigest
import java.util.Base64

class YokhanRouteManifestVerifierTest {

    private val curve = EdDSANamedCurveTable.getByName(EdDSANamedCurveTable.ED_25519)

    private data class SigningKey(
        val keyId: String,
        val privateKey: EdDSAPrivateKey,
        val publicKeyBase64Url: String,
    )

    private fun generateSigningKey(keyId: String = "manifest-test-k1"): SigningKey {
        val pair = KeyPairGenerator().generateKeyPair()
        val pub = pair.public as EdDSAPublicKey
        val priv = pair.private as EdDSAPrivateKey
        val encodedPub = Base64.getUrlEncoder().withoutPadding().encodeToString(pub.abyte)
        return SigningKey(keyId, priv, encodedPub)
    }

    private fun signManifest(unsignedJson: String, key: SigningKey): String {
        val payload = YokhanRouteManifestVerifier.canonicalUnsignedPayload(unsignedJson)
        val signer = EdDSAEngine(MessageDigest.getInstance(curve.hashAlgorithm))
        signer.initSign(key.privateKey)
        signer.update(payload)
        val sigBase64Url = Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign())

        val root = JsonParser.parseString(unsignedJson).asJsonObject
        val signatureObj = JsonObject().apply {
            addProperty("alg", "Ed25519")
            addProperty("key_id", key.keyId)
            addProperty("value", sigBase64Url)
        }
        root.add("signature", signatureObj)
        return root.toString()
    }

    private fun sampleV2UnsignedJson(
        issuedAt: Long = 1_700_000_000L,
        expiresAt: Long = 1_700_000_900L,
        version: Int = 2,
    ): String = """
        {
          "version": $version,
          "manifest_id": "stable-1-alice-main",
          "channel": "stable",
          "subject": {"username": "alice", "device": "main"},
          "issued_at": $issuedAt,
          "expires_at": $expiresAt,
          "min_app_version": 1000,
          "routes": [
            {
              "id": "nl-tcp",
              "family": "vless-reality-vision",
              "label": "NL Core",
              "enabled": true,
              "priority": 100,
              "stability": "stable",
              "app_primary": true,
              "link": "vless://uuid@nl.example.org:443#NL",
              "policy_version": 2,
              "ingress": {"role": "entry", "host": "nl.example.org", "port": 443, "transport": "tcp", "sni": "nl.example.org"},
              "health": {"status": "healthy", "score": 95, "last_checked_at": $issuedAt}
            }
          ],
          "fallback": {"use_previous_known_good": true}
        }
    """.trimIndent()

    private fun sampleV3UnsignedJson(
        issuedAt: Long = 1_700_000_000L,
        expiresAt: Long = 1_700_000_900L,
    ): String = """
        {
          "version": 3,
          "schema": "gates-manifest-v3",
          "manifest_id": "stable-7-alice-main",
          "channel": "stable",
          "subject": {"username": "alice", "device": "main"},
          "issued_at": $issuedAt,
          "expires_at": $expiresAt,
          "refresh_after": ${issuedAt + 450},
          "generation": 7,
          "min_app_version": 1000,
          "min_client_capabilities": ["manifest.v3"],
          "entries": [
            {"id": "entry-xhttp", "host": "edge.example.org", "port": 443, "role": "entry", "enabled": true}
          ],
          "routes": [
            {
              "id": "xhttp",
              "entry_id": "entry-xhttp",
              "family": "vless-xhttp",
              "label": "Edge XHTTP",
              "enabled": true,
              "priority": 100,
              "stability": "stable",
              "app_primary": true,
              "policy_version": 3,
              "transport": {
                "schema": "gates-transport-recipe/1",
                "kind": "xray",
                "network": "xhttp",
                "security": "reality",
                "alpn": ["h2"],
                "sni": "cdn.example.org",
                "path": "/xhttp"
              },
              "credential_ref": "vless_uuid",
              "expected_exit": {"role": "core", "country": "NL"},
              "health": {"status": "healthy", "score": 99, "last_checked_at": $issuedAt}
            }
          ],
          "fallback": {
            "use_previous_known_good": true,
            "previous_known_good": {"enabled": true, "max_age_seconds": 86400},
            "stale_max_age_seconds": 86400
          }
        }
    """.trimIndent()

    @Test
    fun verifiesSignedV2ManifestWithinValidityWindow() {
        val key = generateSigningKey()
        val verifier = YokhanRouteManifestVerifier(
            publicKeys = mapOf(key.keyId to key.publicKeyBase64Url),
            appVersionCode = 2000,
        )
        val signed = signManifest(sampleV2UnsignedJson(), key)

        val manifest = verifier.verify(signed, nowSeconds = 1_700_000_100L)

        assertEquals(2, manifest.version)
        assertEquals("stable-1-alice-main", manifest.manifestId)
        assertEquals("alice", manifest.subject.username)
        assertEquals(1, manifest.routes.size)
        assertEquals("nl-tcp", manifest.routes.single().id)
    }

    @Test
    fun verifiesSignedV3ManifestAndResolvesEntryIngress() {
        val key = generateSigningKey()
        val verifier = YokhanRouteManifestVerifier(
            publicKeys = mapOf(key.keyId to key.publicKeyBase64Url),
            appVersionCode = 2000,
        )
        val signed = signManifest(sampleV3UnsignedJson(), key)

        val manifest = verifier.verify(signed, nowSeconds = 1_700_000_100L)

        assertEquals(3, manifest.version)
        assertEquals("stable-7-alice-main", manifest.manifestId)
        val route = manifest.routes.single()
        assertEquals("xhttp", route.id)
        assertEquals("vless-xhttp", route.family)
        assertEquals("edge.example.org", route.ingress?.host)
        assertEquals(443, route.ingress?.port)
        assertEquals("xhttp", route.ingress?.transport)
        assertEquals("cdn.example.org", route.ingress?.sni)
    }

    @Test
    fun rejectsExpiredManifestOnFreshVerifyButAcceptsInOfflineFallback() {
        val key = generateSigningKey()
        val verifier = YokhanRouteManifestVerifier(
            publicKeys = mapOf(key.keyId to key.publicKeyBase64Url),
            appVersionCode = 2000,
        )
        val signed = signManifest(sampleV3UnsignedJson(issuedAt = 1_700_000_000L, expiresAt = 1_700_000_900L), key)
        val afterExpiry = 1_700_010_000L

        try {
            verifier.verify(signed, nowSeconds = afterExpiry, allowExpired = false)
            fail("Expected fresh verify to reject expired manifest")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("expired", ignoreCase = true))
        }

        val offline = verifier.verifyOfflineFallback(signed, nowSeconds = afterExpiry)
        assertEquals(3, offline.version)
        assertEquals("stable-7-alice-main", offline.manifestId)

        val fallbackResult = YokhanRouteManifestClient.resolveOfflineFallback(
            rawCachedJson = signed,
            verifier = verifier,
            fetchError = IllegalStateException("network offline"),
        )
        assertTrue(fallbackResult is YokhanRouteManifestResult.Cached)
        assertEquals("stable-7-alice-main", (fallbackResult as YokhanRouteManifestResult.Cached).manifest.manifestId)
    }

    @Test
    fun rejectsForgedSignatureEvenInOfflineFallback() {
        val key = generateSigningKey()
        val verifier = YokhanRouteManifestVerifier(
            publicKeys = mapOf(key.keyId to key.publicKeyBase64Url),
            appVersionCode = 2000,
        )
        val signed = signManifest(sampleV3UnsignedJson(), key)
        val tampered = signed.replace("edge.example.org", "attacker.example.org")

        for (allowExpired in listOf(false, true)) {
            try {
                verifier.verify(tampered, nowSeconds = 1_700_000_100L, allowExpired = allowExpired)
                fail("Expected forged signature rejection for allowExpired=$allowExpired")
            } catch (expected: IllegalArgumentException) {
                assertTrue(expected.message.orEmpty().contains("signature is invalid", ignoreCase = true))
            }
        }

        val fallbackResult = YokhanRouteManifestClient.resolveOfflineFallback(
            rawCachedJson = tampered,
            verifier = verifier,
            fetchError = IllegalStateException("offline"),
        )
        assertTrue(fallbackResult is YokhanRouteManifestResult.Unavailable)
    }

    @Test
    fun rejectsUnsupportedManifestVersion() {
        val key = generateSigningKey()
        val verifier = YokhanRouteManifestVerifier(
            publicKeys = mapOf(key.keyId to key.publicKeyBase64Url),
            appVersionCode = 2000,
        )
        val signedV4 = signManifest(sampleV2UnsignedJson(version = 4), key)

        try {
            verifier.verify(signedV4, nowSeconds = 1_700_000_100L)
            fail("Expected unsupported version 4 to be rejected")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("Unsupported manifest version"))
        }
    }

    @Test
    fun routeIdFromProfileNameMatchesXhttpNlTcpAndLegacyRoutes() {
        assertEquals("xhttp", YokhanRouteManifestManager.routeIdFromProfileName("Edge-xhttp"))
        assertEquals("xhttp", YokhanRouteManifestManager.routeIdFromProfileName("Edge-xhttp-phone"))
        assertEquals("nl-tcp", YokhanRouteManifestManager.routeIdFromProfileName("GATES NL-TCP"))
        assertEquals("bridge", YokhanRouteManifestManager.routeIdFromProfileName("Bridge-1"))
        assertEquals("relay", YokhanRouteManifestManager.routeIdFromProfileName("Relay-FI"))
        assertEquals("naive", YokhanRouteManifestManager.routeIdFromProfileName("Naive-TLS"))
        assertEquals("hy2", YokhanRouteManifestManager.routeIdFromProfileName("HY2-Backup"))
        assertNull(YokhanRouteManifestManager.routeIdFromProfileName("Custom Profile"))
    }
}
