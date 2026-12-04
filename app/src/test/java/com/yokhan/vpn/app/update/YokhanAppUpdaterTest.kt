package com.yokhan.gates.app.update

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class YokhanAppUpdaterTest {

    private val apiBase = "https://app.yokhan.xyz/gates"
    private val canonicalDownload = "https://fitness.yokhan.xyz/download"
    private val legacyHub = "https://app.yokhan.xyz/hub/gates"
    private val legacyCloak = "https://cloak.yokhanfitness.ru"

    @Test
    fun acceptsOnlyExpectedPackageAndOwnedSigner() {
        assertTrue(
            isTrustedApkIdentity(
                expectedPackage = "com.yokhan.gates",
                actualPackage = "com.yokhan.gates",
                expectedSignerSha256 = OWNED_SIGNER,
                actualSignerSha256 = listOf(OWNED_SIGNER.uppercase()),
            ),
        )
    }

    @Test
    fun rejectsLegacyPackageEvenWithOwnedSigner() {
        assertFalse(
            isTrustedApkIdentity(
                expectedPackage = "com.yokhan.gates",
                actualPackage = "com.buffit.gates",
                expectedSignerSha256 = OWNED_SIGNER,
                actualSignerSha256 = listOf(OWNED_SIGNER),
            ),
        )
    }

    @Test
    fun rejectsUnknownSigner() {
        assertFalse(
            isTrustedApkIdentity(
                expectedPackage = "com.yokhan.gates",
                actualPackage = "com.yokhan.gates",
                expectedSignerSha256 = OWNED_SIGNER,
                actualSignerSha256 = listOf("00".repeat(32)),
            ),
        )
    }

    @Test
    fun releaseApiUrlIncludesChannelVersionAndPackage() {
        val url = buildReleaseApiUrl(apiBase, "stable", "1.7.9", "com.yokhan.gates")
        assertTrue(url.contains("platform=android"), url)
        assertTrue(url.contains("channel=stable"), url)
        assertTrue(url.contains("version=1.7.9"), url)
        assertTrue(url.contains("package_id=com.yokhan.gates"), url)
        assertTrue(url.contains("protocol=2"), url)
    }

    @Test
    fun releaseApiUrlDefaultsToStableChannelWhenBlank() {
        val url = buildReleaseApiUrl(apiBase, "   ", "1.7.9", "com.yokhan.gates")
        assertTrue(url.contains("channel=stable"), url)
    }

    @Test
    fun releaseApiUrlFailsClearlyWhenBaseBlank() {
        assertFailsWith<IllegalArgumentException> {
            buildReleaseApiUrl("   ", "stable", "1.7.9", "com.yokhan.gates")
        }
    }

    @Test
    fun releaseApiUrlNeverUsesLegacyHubOrCloakBase() {
        val url = buildReleaseApiUrl(apiBase, "stable", "1.7.9", "com.yokhan.gates")
        assertFalse(url.contains("hub/gates"), url)
        assertFalse(url.contains(legacyHub), url)
        assertFalse(url.contains(legacyCloak), url)
    }

    @Test
    fun downloadResolutionFallsBackToCanonicalUrlNeverHub() {
        val resolved = resolveReleaseDownloadUrl(null, canonicalDownload)
        assertEquals(canonicalDownload, resolved)
        assertFalse(resolved.contains("hub/gates"), resolved)
    }

    @Test
    fun downloadResolutionPrefersApiProvidedReleaseUrl() {
        val apiUrl = "https://fitness.yokhan.xyz/download/1.7.9.apk"
        assertEquals(apiUrl, resolveReleaseDownloadUrl(apiUrl, canonicalDownload))
    }

    @Test
    fun compareSemverOrdersVersionsAndHandlesVPrefixWithoutDowngrades() {
        assertTrue(compareSemver("1.9.16", "1.9.1") > 0)
        assertTrue(compareSemver("1.10.0", "1.9.16") > 0)
        assertTrue(compareSemver("1.9.15", "1.9.16") < 0)
        assertEquals(0, compareSemver("v1.9.16", "1.9.16"))
        assertTrue(compareSemver("v1.10.0", "1.9.16") > 0)
        assertTrue(compareSemver("1.10.0", "1.10.0-beta.1") > 0)

        val release1916 = YokhanReleaseInfo(
            latestVersion = "1.9.16",
            channel = "stable",
            releaseUrl = canonicalDownload,
            mandatory = false,
            minSupportedVersion = "1.9.0",
            updateAvailable = null,
            apkAsset = null,
        )
        assertTrue(isNewerRelease(release1916, currentVersion = "1.9.1"))
        assertFalse(isNewerRelease(release1916, currentVersion = "1.9.16"))

        val olderRelease = release1916.copy(latestVersion = "1.9.15")
        assertFalse(isNewerRelease(olderRelease, currentVersion = "1.9.16"))
    }

    @Test
    fun non2xxJsonPayloadFailsAsCheckErrorInsteadOfUpToDate() {
        val res503 = parseReleaseResponse(503, """{"error":"upstream maintenance"}""")
        assertTrue(res503.isFailure)
        val msg503 = res503.exceptionOrNull()?.message.orEmpty()
        assertTrue(msg503.contains("503"), msg503)

        val res429 = parseReleaseResponse(429, """{"error":"too many requests"}""")
        assertTrue(res429.isFailure)
        val msg429 = res429.exceptionOrNull()?.message.orEmpty()
        assertTrue(msg429.contains("429"), msg429)
    }

    @Test
    fun parsesProtocol2FieldsIntoReleaseInfo() {
        val payload = """
            {
              "protocol": 2,
              "latest_version": "1.10.3",
              "channel": "stable",
              "release_url": "https://fitness.yokhan.xyz/download",
              "mandatory": false,
              "min_supported_version": "1.9.0",
              "update_available": true,
              "install_mode": "side_by_side",
              "signer_sha256": "$OWNED_SIGNER",
              "migration": {
                "required": true,
                "automatic_update": false,
                "source_package_id": "com.buffit.gates",
                "target_application_id": "com.yokhan.gates"
              },
              "asset": {
                "name": "GATES-1.10.3-arm64-v8a.apk",
                "download_url": "https://fitness.yokhan.xyz/download/GATES-1.10.3-arm64-v8a.apk"
              }
            }
        """.trimIndent()

        val parsed = parseReleaseResponse(200, payload, supportedAbis = listOf("arm64-v8a"))
        assertTrue(parsed.isSuccess)
        val info = parsed.getOrThrow()
        assertEquals("1.10.3", info.latestVersion)
        assertEquals("side_by_side", info.installMode)
        assertEquals(OWNED_SIGNER, info.signerSha256)
        val migration = assertNotNull(info.migration)
        assertTrue(migration.required)
        assertFalse(migration.automaticUpdate)
        assertEquals("com.buffit.gates", migration.sourcePackageId)
        assertEquals("com.yokhan.gates", migration.targetApplicationId)
        val asset = assertNotNull(info.apkAsset)
        assertEquals("GATES-1.10.3-arm64-v8a.apk", asset.name)
        assertEquals("https://fitness.yokhan.xyz/download/GATES-1.10.3-arm64-v8a.apk", asset.url)
    }

    @Test
    fun isValidReleasePageUrlAllowsOnlyHttpsWithHost() {
        assertTrue(isValidReleasePageUrl("https://fitness.yokhan.xyz/download"))
        assertTrue(isValidReleasePageUrl("HTTPS://github.com/Yokhan/vpn-client/releases/latest"))
        assertFalse(isValidReleasePageUrl("javascript:alert(1)"))
        assertFalse(isValidReleasePageUrl("http://fitness.yokhan.xyz/download"))
        assertFalse(isValidReleasePageUrl("file:///data/local/tmp/update.apk"))
        assertFalse(isValidReleasePageUrl("https://"))
        assertFalse(isValidReleasePageUrl("   "))
    }

    @Test
    fun downloadMutexPreventsConcurrentDoubleTapDownloads() {
        YokhanAppUpdater.releaseDownload()
        try {
            assertTrue(YokhanAppUpdater.tryAcquireDownload())
            assertTrue(YokhanAppUpdater.isDownloadInFlight())
            assertFalse(YokhanAppUpdater.tryAcquireDownload())
            YokhanAppUpdater.releaseDownload()
            assertFalse(YokhanAppUpdater.isDownloadInFlight())
            assertTrue(YokhanAppUpdater.tryAcquireDownload())
        } finally {
            YokhanAppUpdater.releaseDownload()
        }
    }

    private companion object {
        const val OWNED_SIGNER =
            "b174e202d24f73eb703265f3270c2784eba0ae80d6a1ad0979ad9b87f7d4a504"
    }
}
