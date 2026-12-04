package com.yokhan.gates.windows

import java.awt.dnd.DnDConstants
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WindowsDesktopUiWave3Test {
    private class FakeDropOps(
        private val flavorSupported: Boolean = true,
        override val dropAction: Int = DnDConstants.ACTION_COPY,
        private val reader: () -> List<File> = { emptyList() },
    ) : NativeDropEventOps {
        var acceptedAction: Int? = null
        var rejectedCount: Int = 0
        var completedValues: MutableList<Boolean> = mutableListOf()

        override fun isFileListFlavorSupported(): Boolean = flavorSupported

        override fun acceptDrop(action: Int) {
            acceptedAction = action
        }

        override fun rejectDrop() {
            check(acceptedAction == null) { "rejectDrop must never be called after acceptDrop" }
            rejectedCount += 1
        }

        override fun readFiles(): List<File> = reader()

        override fun dropComplete(success: Boolean) {
            completedValues += success
        }
    }

    @Test
    fun nativeDropRejectsUnsupportedFlavorWithoutAcceptingOrCompleting() {
        val ops = FakeDropOps(flavorSupported = false)
        var cleared = false
        var accepted = false
        handleNativeFileDrop(
            ops = ops,
            onDragCleared = { cleared = true },
            onFilesAccepted = { accepted = true },
        )
        assertTrue(cleared)
        assertFalse(accepted)
        assertNull(ops.acceptedAction)
        assertEquals(1, ops.rejectedCount)
        assertTrue(ops.completedValues.isEmpty())
    }

    @Test
    fun nativeDropNeverCallsRejectAfterAcceptWhenTransferThrows() {
        val ops = FakeDropOps(
            flavorSupported = true,
            reader = { throw IllegalStateException("clipboard/dnd read error") },
        )
        handleNativeFileDrop(
            ops = ops,
            onDragCleared = {},
            onFilesAccepted = {},
        )
        assertEquals(DnDConstants.ACTION_COPY, ops.acceptedAction)
        assertEquals(0, ops.rejectedCount)
        assertEquals(listOf(false), ops.completedValues)
    }

    @Test
    fun nativeDropCompletesFalseWhenCallbackThrowsAndCompletesTrueOnValidFiles() {
        val dir = Files.createTempDirectory("gates-drop-ops-").toFile()
        val existing = dir.resolve("app.exe").apply { writeBytes(byteArrayOf(1)) }
        val missing = dir.resolve("missing.exe")

        val throwingOps = FakeDropOps(reader = { listOf(existing) })
        handleNativeFileDrop(
            ops = throwingOps,
            onDragCleared = {},
            onFilesAccepted = { throw RuntimeException("handler error") },
        )
        assertEquals(0, throwingOps.rejectedCount)
        assertEquals(listOf(false), throwingOps.completedValues)

        val okOps = FakeDropOps(reader = { listOf(existing, missing) })
        var received: List<File> = emptyList()
        handleNativeFileDrop(
            ops = okOps,
            onDragCleared = {},
            onFilesAccepted = { received = it },
        )
        assertEquals(0, okOps.rejectedCount)
        assertEquals(listOf(existing), received)
        assertEquals(listOf(true), okOps.completedValues)
    }

    @Test
    fun droppedNonJsonExtensionsStartingWithBraceAreTreatedAsJsonProfiles() {
        assertTrue(isDroppedJsonProfileContent("json", """{"outbounds":[]}"""))
        assertTrue(isDroppedJsonProfileContent("singbox", """  {"outbounds":[]}"""))
        assertTrue(isDroppedJsonProfileContent("gates", "\uFEFF{\"outbounds\":[]}"))
        assertTrue(isDroppedJsonProfileContent("conf", "\n{\"inbounds\":[]}"))
        assertTrue(isDroppedJsonProfileContent("txt", """{"outbounds":[]}"""))
        assertFalse(isDroppedJsonProfileContent("txt", "https://app.yokhan.xyz/api/sub/token"))
        assertFalse(isDroppedJsonProfileContent("conf", "https://example.com/sub"))
    }

    @Test
    fun networkSettingsInlineValidationChecksPortRangesInequalityAndMtu() {
        val valid = validateWindowsNetworkSettingsDraft("2088", "2089", "9000")
        assertTrue(valid.isValid)
        assertNull(valid.errorMessage)
        assertEquals(2088, valid.socksPort)
        assertEquals(2089, valid.httpPort)
        assertEquals(9000, valid.tunMtu)

        val lowSocks = validateWindowsNetworkSettingsDraft("80", "2089", "9000")
        assertFalse(lowSocks.isValid)
        assertNotNull(lowSocks.errorMessage)
        assertTrue(lowSocks.errorMessage!!.contains("1024"))

        val highHttp = validateWindowsNetworkSettingsDraft("2088", "70000", "9000")
        assertFalse(highHttp.isValid)
        assertNotNull(highHttp.errorMessage)

        val samePorts = validateWindowsNetworkSettingsDraft("2088", "2088", "9000")
        assertFalse(samePorts.isValid)
        assertTrue(samePorts.errorMessage!!.contains("совпадать"))

        val lowMtu = validateWindowsNetworkSettingsDraft("2088", "2089", "1279")
        assertFalse(lowMtu.isValid)
        assertTrue(lowMtu.errorMessage!!.contains("MTU"))

        val highMtu = validateWindowsNetworkSettingsDraft("2088", "2089", "10000")
        assertFalse(highMtu.isValid)
        assertTrue(highMtu.errorMessage!!.contains("MTU"))
    }

    @Test
    fun tileRemovalTargetsRemoveNameMatchedDirectAndBothPathAndNameRules() {
        val nameOnlyState = AppRoutingState(
            routeAll = true,
            proxyProcessNames = emptyList(),
            proxyProcessPaths = emptyList(),
            directProcessNames = listOf("browser.exe"),
            directProcessPaths = emptyList(),
        )
        assertEquals(
            listOf("browser.exe"),
            windowsTileRemovalTargets(
                exeName = "browser.exe",
                path = "C:\\Program Files\\Yandex\\browser.exe",
                targetValue = "C:\\Program Files\\Yandex\\browser.exe",
                status = WindowsAppRouteStatus.DIRECT,
                state = nameOnlyState,
            ),
        )

        val bothState = AppRoutingState(
            routeAll = true,
            proxyProcessNames = emptyList(),
            proxyProcessPaths = emptyList(),
            directProcessNames = listOf("browser.exe"),
            directProcessPaths = listOf("C:\\Program Files\\Yandex\\browser.exe"),
        )
        assertEquals(
            listOf("C:\\Program Files\\Yandex\\browser.exe", "browser.exe"),
            windowsTileRemovalTargets(
                exeName = "browser.exe",
                path = "C:\\Program Files\\Yandex\\browser.exe",
                targetValue = "C:\\Program Files\\Yandex\\browser.exe",
                status = WindowsAppRouteStatus.DIRECT,
                state = bothState,
            ),
        )
    }

    @Test
    fun windowBoundsStorePersistsPositionAndMaximizedAndClampsOffscreenCoordinates() {
        val dir = Files.createTempDirectory("gates-window-bounds-").toFile()
        WindowsWindowBoundsStore.save(
            widthDp = 1140,
            heightDp = 800,
            xDp = 120,
            yDp = 90,
            maximized = true,
            appDir = dir,
        )
        val loaded = WindowsWindowBoundsStore.load(dir)
        assertEquals(1140, loaded.widthDp)
        assertEquals(800, loaded.heightDp)
        assertEquals(120, loaded.xDp)
        assertEquals(90, loaded.yDp)
        assertTrue(loaded.maximized)

        val screens = listOf(ScreenRect(0, 0, 1920, 1080))
        assertEquals(120 to 90, clampWindowPositionToScreens(120, 90, 1080, 760, screens))
        val clamped = clampWindowPositionToScreens(2600, 1400, 1080, 760, screens)
        assertEquals(840 to 320, clamped)
    }

    @Test
    fun supportBundleSuccessMessageIncludesFolderAndZipWithoutLeakingDrivePath() {
        val msg = windowsUiResultMessage(
            "support-bundle",
            RuntimeCommandResult(
                0,
                "Support bundle: C:\\Users\\alice\\AppData\\Local\\GATES\\support\\support-bundle-2026-12-04.zip\nIncluded: status.txt",
            ),
        )
        assertTrue(msg.contains("support\\support-bundle-2026-12-04.zip"), msg)
        assertFalse("C:\\" in msg, msg)
        assertFalse("alice" in msg, msg)
    }
}
