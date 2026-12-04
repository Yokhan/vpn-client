package com.yokhan.gates.shared.ui.diagnostics

import androidx.compose.ui.graphics.Color
import com.yokhan.gates.shared.ui.design.YokhanLightPalette
import com.yokhan.gates.shared.ui.design.YokhanSpacePalette
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GatesIncidentHistoryTest {
    @Test
    fun labelsDoNotTurnStoppedOrUnknownIntoRecovery() {
        assertEquals("Подключение завершено", gatesIncidentOutcome("ended", false, false))
        assertEquals("Запись прервана", gatesIncidentOutcome("INTERRUPTED", false, false))
        assertEquals("Возможный сбой", gatesIncidentOutcome("unrecognized", false, false))
        assertEquals("Связь восстановилась", gatesIncidentOutcome("RECOVERED", true, false))
        assertEquals("Сбой записывается", gatesIncidentOutcome("RECOVERED", true, true))
    }

    @Test
    fun exportGuardBlocksRapidDoubleClicksAndAllowsAfterCooldown() {
        var now = 0L
        val guard = IncidentExportGuard(cooldownMillis = 1_000L, nowMillis = { now })
        var exported = 0

        assertTrue(guard.tryTrigger(loading = false, exporting = false) { exported += 1 })
        assertEquals(1, exported)

        now = 250L
        assertFalse(guard.canTrigger(loading = false, exporting = false))
        assertFalse(guard.tryTrigger(loading = false, exporting = false) { exported += 1 })
        assertEquals(1, exported)

        now = 999L
        assertFalse(guard.tryTrigger(loading = false, exporting = false) { exported += 1 })
        assertEquals(1, exported)

        now = 1_000L
        assertTrue(guard.canTrigger(loading = false, exporting = false))
        assertTrue(guard.tryTrigger(loading = false, exporting = false) { exported += 1 })
        assertEquals(2, exported)
    }

    @Test
    fun exportGuardBlocksWhileLoadingOrExporting() {
        val guard = IncidentExportGuard(cooldownMillis = 1_000L, nowMillis = { 5_000L })
        var exported = 0

        assertFalse(guard.tryTrigger(loading = true, exporting = false) { exported += 1 })
        assertFalse(guard.tryTrigger(loading = false, exporting = true) { exported += 1 })
        assertFalse(guard.tryTrigger(loading = true, exporting = true) { exported += 1 })
        assertEquals(0, exported)

        assertTrue(guard.tryTrigger(loading = false, exporting = false) { exported += 1 })
        assertEquals(1, exported)
    }

    @Test
    fun exportGuardBlocksReentrantAndQueuedClicksAfterBlockingDialog() {
        var now = 1_000L
        val guard = IncidentExportGuard(cooldownMillis = 1_000L, nowMillis = { now })
        var exported = 0
        var reentrantAccepted = true

        assertTrue(
            guard.tryTrigger(loading = false, exporting = false) {
                exported += 1
                reentrantAccepted = guard.tryTrigger(loading = false, exporting = false) { exported += 1 }
                // Simulate user keeping a modal FileDialog open for 3 seconds.
                now += 3_000L
            },
        )
        assertFalse(reentrantAccepted)
        assertEquals(1, exported)

        // Queued second click right after modal closes must still be rejected.
        now += 50L
        assertFalse(guard.tryTrigger(loading = false, exporting = false) { exported += 1 })
        assertEquals(1, exported)

        // Once cooldown after dialog close elapses, export works again.
        now += 950L
        assertTrue(guard.tryTrigger(loading = false, exporting = false) { exported += 1 })
        assertEquals(2, exported)
    }

    @Test
    fun resolveIncidentHistoryPaletteRespectsCustomPaletteOverride() {
        val custom = YokhanLightPalette.copy(accent = Color(0xFF336699))
        assertEquals(custom, resolveIncidentHistoryPalette(custom, YokhanSpacePalette, spaceActive = true))
        assertEquals(custom, resolveIncidentHistoryPalette(custom, YokhanLightPalette, spaceActive = false))
        assertEquals(YokhanSpacePalette, resolveIncidentHistoryPalette(YokhanLightPalette, YokhanSpacePalette, spaceActive = true))
        assertEquals(YokhanLightPalette, resolveIncidentHistoryPalette(YokhanLightPalette, YokhanLightPalette, spaceActive = false))
    }
}
