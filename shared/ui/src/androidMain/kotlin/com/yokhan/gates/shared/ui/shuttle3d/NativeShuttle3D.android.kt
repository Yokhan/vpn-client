package com.yokhan.gates.shared.ui.shuttle3d

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.nio.ByteBuffer

/**
 * JNI entry points exported by `libgates_shuttle_3d.so` (Rust wgpu Vulkan/GLES3).
 * Kept explicitly in `app/proguard-rules.pro`.
 */
object NativeShuttle3D {
    private val loaded: Boolean by lazy {
        runCatching {
            System.loadLibrary("gates_shuttle_3d")
            true
        }.getOrDefault(false)
    }

    fun isLoaded(): Boolean = loaded

    @JvmStatic
    external fun nativeCreate(glbBytes: ByteArray, width: Int, height: Int): Long

    @JvmStatic
    external fun nativeRenderFrame(
        handle: Long,
        yawDeg: Float,
        pitchDeg: Float,
        rollDeg: Float,
        thrust: Float,
        dtSec: Float,
        zoom: Float,
        outArgbPixels: IntArray,
    ): Boolean

    @JvmStatic
    external fun nativeResize(handle: Long, width: Int, height: Int): Boolean

    @JvmStatic
    external fun nativeDestroy(handle: Long)
}

actual object Shuttle3DEngineFactory {
    actual fun isNativeLibraryAvailable(): Boolean = NativeShuttle3D.isLoaded()

    actual fun createSession(glbBytes: ByteArray, width: Int, height: Int): Shuttle3DSession? {
        if (!NativeShuttle3D.isLoaded() || glbBytes.isEmpty() || width <= 0 || height <= 0) {
            return null
        }
        val handle = runCatching {
            NativeShuttle3D.nativeCreate(glbBytes, width, height)
        }.getOrDefault(0L)
        if (handle == 0L) return null
        return AndroidShuttle3DSession(handle, width, height)
    }
}

private class AndroidShuttle3DSession(
    private var handle: Long,
    override val width: Int,
    override val height: Int,
) : Shuttle3DSession {
    private val argbPixels = IntArray(width * height)
    private val rgbaBytes = ByteArray(width * height * 4)
    private val rgbaBuffer = ByteBuffer.wrap(rgbaBytes)
    private val bitmaps = Array(2) {
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            isPremultiplied = true
        }
    }
    private val imageBitmaps = Array(2) { idx -> bitmaps[idx].asImageBitmap() }
    private var frameSlot = 0
    private var closed = false

    override fun renderFrame(
        yawDeg: Float,
        pitchDeg: Float,
        rollDeg: Float,
        thrust: Float,
        dtSec: Float,
        zoom: Float,
    ): ImageBitmap? {
        if (closed || handle == 0L) return null
        val ok = NativeShuttle3D.nativeRenderFrame(
            handle = handle,
            yawDeg = yawDeg,
            pitchDeg = pitchDeg,
            rollDeg = rollDeg,
            thrust = thrust,
            dtSec = dtSec,
            zoom = zoom,
            outArgbPixels = argbPixels,
        )
        if (!ok) return null

        // Rust outputs premultiplied 0xAARRGGBB ints; Android ARGB_8888 copyPixelsFromBuffer expects premultiplied [R, G, B, A].
        val dst = rgbaBytes
        val src = argbPixels
        var bi = 0
        for (i in src.indices) {
            val px = src[i]
            dst[bi] = ((px ushr 16) and 0xFF).toByte()
            dst[bi + 1] = ((px ushr 8) and 0xFF).toByte()
            dst[bi + 2] = (px and 0xFF).toByte()
            dst[bi + 3] = ((px ushr 24) and 0xFF).toByte()
            bi += 4
        }

        frameSlot = (frameSlot + 1) and 1
        rgbaBuffer.rewind()
        bitmaps[frameSlot].copyPixelsFromBuffer(rgbaBuffer)
        return imageBitmaps[frameSlot]
    }

    override fun close() {
        if (closed) return
        closed = true
        val h = handle
        handle = 0L
        if (h != 0L) {
            runCatching { NativeShuttle3D.nativeDestroy(h) }
        }
        bitmaps.forEach { bmp ->
            if (!bmp.isRecycled) bmp.recycle()
        }
    }
}
