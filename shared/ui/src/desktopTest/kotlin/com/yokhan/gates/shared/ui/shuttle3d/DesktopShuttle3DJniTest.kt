package com.yokhan.gates.shared.ui.shuttle3d

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DesktopShuttle3DJniTest {
    @Test
    fun loadsNativeDllAndRendersRealCadGlbWithFireThrust() {
        val osName = System.getProperty("os.name").orEmpty().lowercase()
        if (!osName.contains("win")) return

        assertTrue(
            NativeShuttle3D.isLoaded(),
            "gates_shuttle_3d.dll must load cleanly via Desktop JNI loader",
        )

        val glbFile = listOf(
            File("src/commonMain/composeResources/files/gates-gauss-shuttle.glb"),
            File("shared/ui/src/commonMain/composeResources/files/gates-gauss-shuttle.glb"),
        ).firstOrNull { it.isFile }
        assertNotNull(glbFile, "gates-gauss-shuttle.glb must exist in shared/ui composeResources/files")

        val width = 160
        val height = 280
        val handle = NativeShuttle3D.nativeCreate(glbFile.readBytes(), width, height)
        assertTrue(handle != 0L, "Rust wgpu engine must initialize on Windows GPU/adapter")
        try {
            val idlePixels = IntArray(width * height)
            assertTrue(
                NativeShuttle3D.nativeRenderFrame(
                    handle = handle,
                    yawDeg = -14f,
                    pitchDeg = -10f,
                    rollDeg = 3.5f,
                    thrust = 0f,
                    dtSec = 0f,
                    zoom = ShuttlePoseCalculator.DefaultZoom,
                    outArgbPixels = idlePixels,
                ),
                "Idle frame must render cleanly via Rust wgpu",
            )
            // Corner pixel must remain transparent over starfield
            assertEquals(0, idlePixels[0], "Top-left background corner must be transparent")
            val opaqueHullCount = idlePixels.count { ((it ushr 24) and 0xFF) > 200 }
            assertTrue(opaqueHullCount > 2_000, "CAD shuttle must render substantial opaque hull pixels: $opaqueHullCount")

            val firePixels = IntArray(width * height)
            assertTrue(
                NativeShuttle3D.nativeRenderFrame(
                    handle = handle,
                    yawDeg = -14f,
                    pitchDeg = -10f,
                    rollDeg = 3.5f,
                    thrust = 1.0f,
                    dtSec = 1f / 60f,
                    zoom = ShuttlePoseCalculator.DefaultZoom,
                    outArgbPixels = firePixels,
                ),
                "FireThrust frame must render cleanly via Rust wgpu",
            )
            // Bottom third (nozzle exhaust zone) must show warm glowing pixels with FireThrust active
            val startIdx = (height * 3 / 4) * width
            var idleExhaustEnergy = 0L
            var fireExhaustEnergy = 0L
            for (i in startIdx until firePixels.size) {
                idleExhaustEnergy += (idlePixels[i] ushr 16) and 0xFF
                fireExhaustEnergy += (firePixels[i] ushr 16) and 0xFF
            }
            assertTrue(
                fireExhaustEnergy > idleExhaustEnergy + 10_000L,
                "Active FireThrust must brighten nozzle exhaust region: fire=$fireExhaustEnergy idle=$idleExhaustEnergy",
            )
        } finally {
            NativeShuttle3D.nativeDestroy(handle)
        }
    }
}
