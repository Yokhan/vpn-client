package com.yokhan.gates.windows.service

import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class XrayLogRotationWindowsLockTest {

    @Test
    fun rotatesOversizedUnlockedLogToBackup() {
        withDirectory { directory ->
            val paths = paths(directory)
            val logFile = paths.xhttpDirectory.resolve("xray.log")
            val backupFile = paths.xhttpDirectory.resolve("xray.log.1")
            writeOversizedLog(logFile)
            val originalSize = Files.size(logFile)
            val sidecar = XrayProcessSidecar(
                paths,
                processFactory = { _, _, _ -> LockTestHandle() },
                portIsFree = { true },
                readinessProbe = { true },
            )

            sidecar.rotateLog(logFile)

            assertFalse(Files.exists(logFile))
            assertTrue(Files.isRegularFile(backupFile))
            assertEquals(originalSize, Files.size(backupFile))
        }
    }

    @Test
    fun doesNotThrowOrFailStartWhenOversizedLogIsLockedByFileChannel() {
        withDirectory { directory ->
            val paths = paths(directory)
            writeFakeExecutable(directory)
            val logFile = paths.xhttpDirectory.resolve("xray.log")
            writeOversizedLog(logFile)
            val handle = LockTestHandle()
            val sidecar = XrayProcessSidecar(
                paths,
                processFactory = { _, _, _ -> handle },
                portIsFree = { true },
                readinessProbe = { true },
            )
            val spec = spec(sha256 = executableHash(directory))

            FileChannel.open(logFile, StandardOpenOption.READ, StandardOpenOption.WRITE).use { channel ->
                channel.lock().use {
                    sidecar.rotateLog(logFile)
                    val result = sidecar.start(spec)
                    assertIs<SidecarStartResult.Started>(result)
                    assertEquals(XhttpSidecarState.READY, sidecar.state())
                    sidecar.stop()
                }
            }
        }
    }

    @Test
    fun doesNotThrowOrFailStartWhenOversizedLogIsHeldOpenByWriteStream() {
        withDirectory { directory ->
            val paths = paths(directory)
            writeFakeExecutable(directory)
            val logFile = paths.xhttpDirectory.resolve("xray.log")
            writeOversizedLog(logFile)
            val handle = LockTestHandle()
            val sidecar = XrayProcessSidecar(
                paths,
                processFactory = { _, _, _ -> handle },
                portIsFree = { true },
                readinessProbe = { true },
            )
            val spec = spec(sha256 = executableHash(directory))

            FileOutputStream(logFile.toFile(), true).use {
                sidecar.rotateLog(logFile)
                val result = sidecar.start(spec)
                assertIs<SidecarStartResult.Started>(result)
                assertEquals(XhttpSidecarState.READY, sidecar.state())
                sidecar.stop()
            }
        }
    }

    private fun writeOversizedLog(logFile: Path) {
        Files.createDirectories(logFile.parent)
        FileChannel.open(
            logFile,
            StandardOpenOption.CREATE,
            StandardOpenOption.TRUNCATE_EXISTING,
            StandardOpenOption.WRITE,
        ).use { channel ->
            channel.position(MAX_LOG_BYTES + 1023L)
            channel.write(ByteBuffer.wrap(byteArrayOf('x'.code.toByte())))
        }
        assertTrue(Files.size(logFile) > MAX_LOG_BYTES)
    }

    private fun spec(sha256: String): XhttpSidecarSpec = XhttpSidecarSpec(
        outboundTag = "xhttp",
        executableName = "xray.exe",
        executableSha256 = sha256,
        listenPort = 2090,
        required = true,
        xrayConfigJson = """{"inbounds":[],"outbounds":[]}""",
    )

    private fun paths(directory: Path): WindowsServicePaths {
        val data = directory.resolve("data")
        return WindowsServicePaths(
            launcherExecutable = directory.resolve("GATES.exe"),
            runtimeExecutable = directory.resolve("sing-box.exe"),
            dataDirectory = data,
            configFile = data.resolve("active.json"),
            logFile = data.resolve("service.log"),
            controlTokenFile = data.resolve("control.token"),
        )
    }

    private fun writeFakeExecutable(directory: Path) {
        Files.writeString(directory.resolve("xray.exe"), "synthetic-xray-binary")
    }

    private fun executableHash(directory: Path): String = MessageDigest.getInstance("SHA-256")
        .digest(Files.readAllBytes(directory.resolve("xray.exe")))
        .joinToString("") { byte -> (byte.toInt() and 0xff).toString(16).padStart(2, '0') }

    private fun withDirectory(block: (Path) -> Unit) {
        val directory = Files.createTempDirectory("gates-xray-log-lock-")
        try {
            block(directory)
        } finally {
            Files.walk(directory).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
        }
    }
}

private class LockTestHandle : SidecarProcessHandle {
    @Volatile var stopCalls = 0

    override val isAlive: Boolean
        get() = stopCalls == 0

    override fun stop(timeoutMillis: Long) {
        stopCalls += 1
    }
}
