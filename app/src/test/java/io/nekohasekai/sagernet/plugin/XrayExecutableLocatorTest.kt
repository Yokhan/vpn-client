package io.nekohasekai.sagernet.plugin

import com.yokhan.vpn.app.routing.XraySidecarBinaryState
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class XrayExecutableLocatorTest {

    private val tempDirs = mutableListOf<File>()

    @AfterTest
    fun cleanup() {
        tempDirs.forEach { dir -> dir.walkBottomUp().forEach { it.delete() } }
    }

    private fun tempDir(): File = Files.createTempDirectory("xray-locator-test").toFile()
        .also { tempDirs += it }

    @Test
    fun missingBinaryIsReportedAsMissing() {
        val resolution = XrayExecutableLocator.resolve(tempDir())

        val unavailable = assertIs<XrayExecutableResolution.Unavailable>(resolution)
        assertEquals(XraySidecarBinaryState.Missing, unavailable.state)
    }

    @Test
    fun aDirectoryCannotBeExecutedAsTheSidecar() {
        val dir = tempDir()
        File(dir, XrayExecutableLocator.BINARY_NAME).mkdirs()

        val resolution = XrayExecutableLocator.resolve(dir)

        val unavailable = assertIs<XrayExecutableResolution.Unavailable>(resolution)
        assertEquals(XraySidecarBinaryState.NotExecutable, unavailable.state)
    }

    @Test
    fun pinnedHashMismatchFailsClosed() {
        val dir = tempDir()
        File(dir, XrayExecutableLocator.BINARY_NAME).writeBytes(byteArrayOf(0x7f, 0x45, 0x4c, 0x46))

        val resolution = XrayExecutableLocator.resolve(dir, expectedSha256 = "00".repeat(32))

        val unavailable = assertIs<XrayExecutableResolution.Unavailable>(resolution)
        assertEquals(XraySidecarBinaryState.HashMismatch, unavailable.state)
    }

    @Test
    fun matchingPinnedHashIsVerified() {
        val dir = tempDir()
        val binary = File(dir, XrayExecutableLocator.BINARY_NAME)
        binary.writeBytes(byteArrayOf(0x7f, 0x45, 0x4c, 0x46))
        val digest = XrayExecutableLocator.sha256(binary)

        val resolution = XrayExecutableLocator.resolve(dir, expectedSha256 = digest)

        if (binary.canExecute()) {
            val available = assertIs<XrayExecutableResolution.Available>(resolution)
            assertTrue(available.hashVerified)
            assertEquals(binary.absolutePath, available.file.absolutePath)
        } else {
            val unavailable = assertIs<XrayExecutableResolution.Unavailable>(resolution)
            assertEquals(XraySidecarBinaryState.NotExecutable, unavailable.state)
        }
    }

    @Test
    fun assetOnlyPackagingIsRejectedWithAnActionableReason() {
        val resolution = XrayExecutableLocator.assetOnly("xray/libxray.so")

        val unavailable = assertIs<XrayExecutableResolution.Unavailable>(resolution)
        assertEquals(XraySidecarBinaryState.AssetOnly, unavailable.state)
        assertTrue(unavailable.detail.contains("jniLibs"))
    }

    @Test
    fun pinnedDigestsExistForAllSupportedAndroidAbis() {
        val platformClass = io.nekohasekai.sagernet.bg.proto.XraySidecarPlatform
        val sha256Pattern = Regex("^[0-9a-f]{64}$")
        val arm64 = platformClass.pinnedSha256ForAbi("arm64-v8a")
        val x8664 = platformClass.pinnedSha256ForAbi("x86_64")

        assertEquals(io.nekohasekai.sagernet.BuildConfig.YOKHAN_PINNED_XRAY_SHA256_ARM64, arm64)
        assertEquals(io.nekohasekai.sagernet.BuildConfig.YOKHAN_PINNED_XRAY_SHA256_X86_64, x8664)
        assertTrue(sha256Pattern.matches(arm64.orEmpty()))
        assertTrue(sha256Pattern.matches(x8664.orEmpty()))
        assertEquals(null, platformClass.pinnedSha256ForAbi("armeabi-v7a"))
    }

    @Test
    fun pinnedDigestsMatchShippedJniLibsOnDisk() {
        val jniLibsDir = listOf(
            File("src/main/jniLibs"),
            File("app/src/main/jniLibs"),
        ).firstOrNull { it.isDirectory }
            ?: error("Could not locate src/main/jniLibs from ${File(".").absolutePath}")

        val pinned = io.nekohasekai.sagernet.bg.proto.XraySidecarPlatform.PINNED_SHA256_BY_ABI
        assertEquals(setOf("arm64-v8a", "x86_64"), pinned.keys)

        for ((abi, expectedSha256) in pinned) {
            val binary = File(jniLibsDir, "$abi/${XrayExecutableLocator.BINARY_NAME}")
            assertTrue(binary.isFile, "Expected shipped Xray binary at ${binary.absolutePath}")
            val actualSha256 = XrayExecutableLocator.sha256(binary)
            assertEquals(
                expectedSha256,
                actualSha256,
                "XraySidecarPlatform.PINNED_SHA256_BY_ABI[$abi] drifted from ${binary.path}",
            )
        }
    }
}
