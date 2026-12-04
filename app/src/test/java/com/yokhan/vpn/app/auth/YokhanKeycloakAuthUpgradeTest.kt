package com.yokhan.gates.app.auth

import com.yokhan.gates.app.diagnostics.AndroidRecoveryDelivery
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YokhanKeycloakAuthUpgradeTest {

    @Test
    fun reloadsActiveTunnelStrictlyBeforeRevokingBootstrapAccess() = runBlocking {
        val events = mutableListOf<String>()

        YokhanKeycloakAuth.finalizeAuthenticatedProfileImport(
            isTunnelActive = { true },
            reloadTunnel = { events += "reload" },
            waitForTunnelReconnect = { events += "wait" },
            revokeBootstrap = { events += "revoke" },
        )

        assertEquals(listOf("reload", "wait", "revoke"), events)
    }

    @Test
    fun skipsReloadWhenTunnelIsStoppedAndStillRevokesBootstrap() = runBlocking {
        val events = mutableListOf<String>()

        YokhanKeycloakAuth.finalizeAuthenticatedProfileImport(
            isTunnelActive = { false },
            reloadTunnel = { events += "reload" },
            waitForTunnelReconnect = { events += "wait" },
            revokeBootstrap = { events += "revoke" },
        )

        assertEquals(listOf("revoke"), events)
    }

    @Test
    fun ignoresRevokeFailureAfterReloadingActiveTunnel() = runBlocking {
        val events = mutableListOf<String>()

        YokhanKeycloakAuth.finalizeAuthenticatedProfileImport(
            isTunnelActive = { true },
            reloadTunnel = { events += "reload" },
            waitForTunnelReconnect = { events += "wait" },
            revokeBootstrap = {
                events += "revoke_attempt"
                throw IllegalStateException("offline")
            },
        )

        assertEquals(listOf("reload", "wait", "revoke_attempt"), events)
    }

    @Test
    fun surfacesUnlinkedAccountErrorInsteadOfNoProxies() {
        val error = try {
            YokhanKeycloakAuth.throwIfUnlinkedAccountError(
                404,
                """{"error":"gates user not found","code":"GATES_USER_NOT_FOUND"}""",
            )
            null
        } catch (e: YokhanKeycloakAuth.GatesAccountAccessException) {
            e
        }
        assertNotNull(error)
        assertTrue(error!!.unlinked)
        assertFalse(error.pending)
        assertTrue(error.message!!.contains("не привязан"))
    }

    @Test
    fun surfacesPendingAccessRequestCodes() {
        for (code in listOf("GATES_DEVICE_PENDING", "REQUEST_OPEN")) {
            val error = try {
                YokhanKeycloakAuth.throwIfUnlinkedAccountError(
                    409,
                    """{"error":"pending","code":"$code"}""",
                )
                null
            } catch (e: YokhanKeycloakAuth.GatesAccountAccessException) {
                e
            }
            assertNotNull("Expected exception for $code", error)
            assertTrue("Expected pending flag for $code", error!!.pending)
            assertFalse("Expected unlinked=false for $code", error.unlinked)
        }
    }

    @Test
    fun onHostResumedResetsBusyWhenUserAbandonsBrowserTab() {
        try {
            YokhanKeycloakAuth.markAwaitingBrowserForTest()
            assertTrue(YokhanKeycloakAuth.busy.value)
            assertTrue(YokhanKeycloakAuth.awaitingBrowser.value)

            // Returning WITH a fresh callback intent must keep busy intact.
            YokhanKeycloakAuth.onHostResumed(hasPendingAuthCallbackIntent = true)
            assertTrue(YokhanKeycloakAuth.busy.value)

            // Returning WITHOUT a callback intent resets busy so UI is never stuck.
            YokhanKeycloakAuth.onHostResumed(hasPendingAuthCallbackIntent = false)
            assertFalse(YokhanKeycloakAuth.busy.value)
            assertFalse(YokhanKeycloakAuth.awaitingBrowser.value)
        } finally {
            YokhanKeycloakAuth.cancelLogin()
        }
    }

    @Test
    fun onHostResumedPreservesBusyDuringTokenExchange() {
        try {
            YokhanKeycloakAuth.markTokenExchangeInFlightForTest()
            assertTrue(YokhanKeycloakAuth.busy.value)

            YokhanKeycloakAuth.onHostResumed(hasPendingAuthCallbackIntent = false)
            assertTrue(YokhanKeycloakAuth.busy.value)

            YokhanKeycloakAuth.cancelLogin()
            assertFalse(YokhanKeycloakAuth.busy.value)
        } finally {
            YokhanKeycloakAuth.cancelLogin()
        }
    }

    @Test
    fun parseAppMeResponseParsesBackendStringDeviceArrayAndAccountLabel() {
        val raw = """
            {
              "username": "alice",
              "subject": "sub-123",
              "device": "main",
              "devices": ["phone", "main", "tablet"]
            }
        """.trimIndent()
        val parsed = parseAppMeResponse(raw)
        assertEquals("alice", parsed.accountLabel)
        assertFalse(parsed.pending)
        assertEquals(listOf("main", "phone", "tablet"), parsed.devices.map { it.name })
    }

    @Test
    fun parseAppMeResponseRecognizesPendingAccessRequest() {
        val raw = """{"status":"pending","request_id":"req-42"}"""
        val parsed = parseAppMeResponse(raw)
        assertTrue(parsed.pending)
        assertEquals("req-42", parsed.requestId)
        assertTrue(parsed.devices.isEmpty())
    }

    @Test
    fun manifestAndLinksUrlsFollowBackendContractWithoutLegacyNekoboxParam() {
        assertEquals(
            "https://app.yokhan.xyz/gates/api/app/manifest?v=3&device=main",
            buildManifestRequestUrl("https://app.yokhan.xyz/gates/", 3, "main"),
        )
        assertEquals(
            "https://app.yokhan.xyz/gates/api/app/manifest?v=3",
            buildManifestRequestUrl("https://app.yokhan.xyz/gates", 3, null),
        )
        val linksUrl = buildAppLinksRequestUrl("https://app.yokhan.xyz/gates/")
        assertEquals("https://app.yokhan.xyz/gates/api/app/links", linksUrl)
        assertFalse(linksUrl.contains("nekobox"))
    }

    @Test
    fun recoveryDeliveryIncludesCloakFallbackAndFiltersUntrustedHosts() {
        val urls = AndroidRecoveryDelivery.reportUrls("https://app.yokhan.xyz/gates")
        assertEquals(
            listOf(
                "https://app.yokhan.xyz/gates/api/app/bug-report",
                "https://cloak.yokhan.xyz/gates/api/app/bug-report",
            ),
            urls,
        )
        val filtered = AndroidRecoveryDelivery.reportUrls("https://evil.example/gates")
        assertEquals(
            listOf(
                "https://cloak.yokhan.xyz/gates/api/app/bug-report",
                "https://app.yokhan.xyz/gates/api/app/bug-report",
            ),
            filtered,
        )
    }
}
