package com.yokhan.gates.shared.ui.shuttle3d

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import java.io.File
import java.security.MessageDigest

/**
 * JNI entry points exported by `gates_shuttle_3d.dll` (Rust wgpu DX12/Vulkan on Windows).
 */
object NativeShuttle3D {
    private const val ResourcePath = "native/windows/gates_shuttle_3d.dll"

    private val loaded: Boolean by lazy { loadNativeLibrary() }

    fun isLoaded(): Boolean = loaded

    private fun loadNativeLibrary(): Boolean {
        val osName = System.getProperty("os.name").orEmpty().lowercase()
        if (!osName.contains("win")) return false

        // 1. Check packaged Compose Desktop app resources dir (<INSTALLDIR>/app/resources/native/windows/)
        val appResDir = System.getProperty("compose.application.resources.dir")
        if (!appResDir.isNullOrBlank()) {
            val packagedDll = File(appResDir, ResourcePath)
            if (packagedDll.isFile) {
                val ok = runCatching {
                    System.load(packagedDll.absolutePath)
                    true
                }.getOrDefault(false)
                if (ok) return true
            }
        }

        // 2. Extract from classpath resource into stable content-hashed cache directory
        val stream = NativeShuttle3D::class.java.classLoader?.getResourceAsStream(ResourcePath)
            ?: return false
        val bytes = runCatching { stream.use { it.readBytes() } }.getOrNull() ?: return false
        if (bytes.isEmpty()) return false

        val shaShort = MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .take(6)
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }

        val baseDir = System.getenv("LOCALAPPDATA")
            ?.takeIf { it.isNotBlank() }
            ?.let { File(it, "GATES/native") }
            ?: File(System.getProperty("java.io.tmpdir"), "gates-native")
        runCatching { baseDir.mkdirs() }

        val targetDll = File(baseDir, "gates_shuttle_3d-$shaShort.dll")
        if (!targetDll.isFile || targetDll.length() != bytes.size.toLong()) {
            val tmpFile = File(baseDir, "gates_shuttle_3d-$shaShort.${ProcessHandle.current().pid()}.tmp")
            val wrote = runCatching {
                tmpFile.writeBytes(bytes)
                if (!tmpFile.renameTo(targetDll) && !targetDll.isFile) {
                    targetDll.writeBytes(bytes)
                }
                true
            }.getOrDefault(false)
            runCatching { tmpFile.delete() }
            if (!wrote && !targetDll.isFile) return false
        }

        return runCatching {
            System.load(targetDll.absolutePath)
            true
        }.getOrDefault(false)
    }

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
        return DesktopShuttle3DSession(handle, width, height)
    }
}

private class DesktopShuttle3DSession(
    private var handle: Long,
    override val width: Int,
    override val height: Int,
) : Shuttle3DSession {
    private val argbPixels = IntArray(width * height)
    private val bgraBytes = ByteArray(width * height * 4)
    private val imageInfo = ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.PREMUL)
    private val bitmaps = Array(2) { Bitmap().apply { allocPixels(imageInfo) } }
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

        // Rust outputs premultiplied 0xAARRGGBB ints; Skia BGRA_8888 expects premultiplied [B, G, R, A].
        val dst = bgraBytes
        val src = argbPixels
        var bi = 0
        for (i in src.indices) {
            val px = src[i]
            dst[bi] = (px and 0xFF).toByte()
            dst[bi + 1] = ((px ushr 8) and 0xFF).toByte()
            dst[bi + 2] = ((px ushr 16) and 0xFF).toByte()
            dst[bi + 3] = ((px ushr 24) and 0xFF).toByte()
            bi += 4
        }

        frameSlot = (frameSlot + 1) and 1
        val bmp = bitmaps[frameSlot]
        bmp.installPixels(imageInfo, dst, width * 4)
        return bmp.asComposeImageBitmap()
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
            runCatching { bmp.close() }
        }
    }
}
