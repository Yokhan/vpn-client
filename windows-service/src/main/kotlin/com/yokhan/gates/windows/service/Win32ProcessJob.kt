package com.yokhan.gates.windows.service

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.WString
import com.sun.jna.platform.win32.BaseTSD
import com.sun.jna.win32.StdCallLibrary
import java.lang.ref.Reference
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/**
 * Owns a Windows Job Object configured with `JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE`.
 *
 * Assigning launched `sing-box.exe` and `xray.exe` child processes to a shared
 * service-lifetime job guarantees that Windows terminates those child processes
 * immediately if `Gates.Service` crashes or is forcibly terminated, preventing
 * orphaned Wintun adapters, occupied loopback ports, and locked log files.
 */
interface ProcessJob : AutoCloseable {
    fun attach(process: Process): Boolean
    override fun close() = Unit
}

object NoopProcessJob : ProcessJob {
    override fun attach(process: Process): Boolean = false
}

class Win32ProcessJob internal constructor(
    private val isWindowsProvider: () -> Boolean = ::isWindowsOs,
    private val apiFactory: () -> Kernel32JobApi = ::loadKernel32JobApi,
) : ProcessJob {
    private val lock = Any()
    private var api: Kernel32JobApi? = null
    private var jobHandle: Pointer? = null
    private var closed = false
    private var initializationFailed = false

    override fun attach(process: Process): Boolean {
        if (!isWindowsProvider()) return false
        val pid = try {
            process.pid()
        } catch (_: Throwable) {
            return false
        }
        if (pid <= 0L || pid > Int.MAX_VALUE.toLong()) return false
        return attachPid(pid.toInt())
    }

    internal fun attachPid(pid: Int): Boolean {
        if (pid <= 0 || !isWindowsProvider()) return false
        synchronized(lock) {
            if (closed) return false
            val job = ensureJobHandleLocked() ?: return false
            val kernel = api ?: return false
            val processHandle = try {
                kernel.OpenProcess(PROCESS_JOB_ASSIGN_ACCESS, false, pid)
            } catch (failure: Throwable) {
                System.err.println("GATES Win32ProcessJob: OpenProcess failed for pid=$pid (${failure.javaClass.simpleName})")
                return false
            }
            if (!isValidHandle(processHandle)) {
                System.err.println("GATES Win32ProcessJob: OpenProcess returned null for pid=$pid (err=${Native.getLastError()})")
                return false
            }
            return try {
                val assigned = kernel.AssignProcessToJobObject(job, processHandle!!)
                if (!assigned) {
                    System.err.println(
                        "GATES Win32ProcessJob: AssignProcessToJobObject failed for pid=$pid (err=${Native.getLastError()})",
                    )
                }
                assigned
            } catch (failure: Throwable) {
                System.err.println(
                    "GATES Win32ProcessJob: AssignProcessToJobObject threw for pid=$pid (${failure.javaClass.simpleName})",
                )
                false
            } finally {
                runCatching { kernel.CloseHandle(processHandle!!) }
            }
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            val handle = jobHandle
            jobHandle = null
            val kernel = api
            if (isValidHandle(handle) && kernel != null) {
                runCatching { kernel.CloseHandle(handle!!) }
            }
        }
    }

    private fun ensureJobHandleLocked(): Pointer? {
        if (isValidHandle(jobHandle)) return jobHandle
        if (initializationFailed) return null
        return try {
            val kernel = api ?: apiFactory().also { api = it }
            val created = kernel.CreateJobObjectW(null, null)
            if (!isValidHandle(created)) {
                initializationFailed = true
                System.err.println("GATES Win32ProcessJob: CreateJobObjectW failed (err=${Native.getLastError()})")
                return null
            }
            val limitInfo = JobObjectExtendedLimitInformation().apply {
                basicLimitInformation.limitFlags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE
                write()
            }
            val configured = try {
                kernel.SetInformationJobObject(
                    created!!,
                    JOB_OBJECT_EXTENDED_LIMIT_INFORMATION_CLASS,
                    limitInfo.pointer,
                    limitInfo.size(),
                )
            } finally {
                Reference.reachabilityFence(limitInfo)
            }
            if (!configured) {
                val error = Native.getLastError()
                runCatching { kernel.CloseHandle(created) }
                initializationFailed = true
                System.err.println("GATES Win32ProcessJob: SetInformationJobObject failed (err=$error)")
                return null
            }
            jobHandle = created
            created
        } catch (failure: Throwable) {
            initializationFailed = true
            System.err.println("GATES Win32ProcessJob: initialization failed (${failure.javaClass.simpleName})")
            null
        }
    }

    internal interface Kernel32JobApi : StdCallLibrary {
        fun CreateJobObjectW(jobAttributes: Pointer?, name: WString?): Pointer?
        fun SetInformationJobObject(
            job: Pointer,
            jobObjectInformationClass: Int,
            jobObjectInformation: Pointer,
            jobObjectInformationLength: Int,
        ): Boolean
        fun OpenProcess(desiredAccess: Int, inheritHandle: Boolean, processId: Int): Pointer?
        fun AssignProcessToJobObject(job: Pointer, process: Pointer): Boolean
        fun CloseHandle(handle: Pointer): Boolean
    }

    internal open class JobObjectBasicLimitInformation : Structure() {
        @JvmField var perProcessUserTimeLimit: Long = 0L
        @JvmField var perJobUserTimeLimit: Long = 0L
        @JvmField var limitFlags: Int = 0
        @JvmField var minimumWorkingSetSize: BaseTSD.SIZE_T = BaseTSD.SIZE_T(0L)
        @JvmField var maximumWorkingSetSize: BaseTSD.SIZE_T = BaseTSD.SIZE_T(0L)
        @JvmField var activeProcessLimit: Int = 0
        @JvmField var affinity: BaseTSD.ULONG_PTR = BaseTSD.ULONG_PTR(0L)
        @JvmField var priorityClass: Int = 0
        @JvmField var schedulingClass: Int = 0

        override fun getFieldOrder(): List<String> = listOf(
            "perProcessUserTimeLimit",
            "perJobUserTimeLimit",
            "limitFlags",
            "minimumWorkingSetSize",
            "maximumWorkingSetSize",
            "activeProcessLimit",
            "affinity",
            "priorityClass",
            "schedulingClass",
        )

        fun offsetOf(fieldName: String): Int = fieldOffset(fieldName)
    }

    internal open class IoCounters : Structure() {
        @JvmField var readOperationCount: Long = 0L
        @JvmField var writeOperationCount: Long = 0L
        @JvmField var otherOperationCount: Long = 0L
        @JvmField var readTransferCount: Long = 0L
        @JvmField var writeTransferCount: Long = 0L
        @JvmField var otherTransferCount: Long = 0L

        override fun getFieldOrder(): List<String> = listOf(
            "readOperationCount",
            "writeOperationCount",
            "otherOperationCount",
            "readTransferCount",
            "writeTransferCount",
            "otherTransferCount",
        )
    }

    internal class JobObjectExtendedLimitInformation : Structure() {
        @JvmField var basicLimitInformation: JobObjectBasicLimitInformation = JobObjectBasicLimitInformation()
        @JvmField var ioInfo: IoCounters = IoCounters()
        @JvmField var processMemoryLimit: BaseTSD.SIZE_T = BaseTSD.SIZE_T(0L)
        @JvmField var jobMemoryLimit: BaseTSD.SIZE_T = BaseTSD.SIZE_T(0L)
        @JvmField var peakProcessMemoryUsed: BaseTSD.SIZE_T = BaseTSD.SIZE_T(0L)
        @JvmField var peakJobMemoryUsed: BaseTSD.SIZE_T = BaseTSD.SIZE_T(0L)

        override fun getFieldOrder(): List<String> = listOf(
            "basicLimitInformation",
            "ioInfo",
            "processMemoryLimit",
            "jobMemoryLimit",
            "peakProcessMemoryUsed",
            "peakJobMemoryUsed",
        )

        fun offsetOf(fieldName: String): Int = fieldOffset(fieldName)
    }

    companion object {
        val shared: ProcessJob = Win32ProcessJob()

        internal const val JOB_OBJECT_EXTENDED_LIMIT_INFORMATION_CLASS = 9
        internal const val JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE = 0x00002000
        internal const val PROCESS_TERMINATE = 0x0001
        internal const val PROCESS_SET_QUOTA = 0x0100
        internal const val PROCESS_JOB_ASSIGN_ACCESS = PROCESS_SET_QUOTA or PROCESS_TERMINATE

        private fun isWindowsOs(): Boolean =
            System.getProperty("os.name", "").startsWith("Windows", ignoreCase = true)

        private fun loadKernel32JobApi(): Kernel32JobApi =
            Native.load("Kernel32", Kernel32JobApi::class.java)

        private fun isValidHandle(handle: Pointer?): Boolean =
            handle != null && Pointer.nativeValue(handle) != 0L && Pointer.nativeValue(handle) != -1L
    }
}

internal interface ManagedProcessHandle {
    val pid: Long
    val command: String
    val isAlive: Boolean
    fun destroy(): Boolean
    fun destroyForcibly(): Boolean
}

internal fun stopStaleExecutableProcesses(
    executable: Path,
    gracefulWaitMillis: Long = STALE_GRACEFUL_WAIT_MILLIS,
    forceWaitMillis: Long = STALE_FORCE_WAIT_MILLIS,
    pollIntervalMillis: Long = STALE_POLL_INTERVAL_MILLIS,
    currentPid: Long = ProcessHandle.current().pid(),
    enumerateProcesses: () -> List<ManagedProcessHandle> = ::liveSystemProcesses,
    sleepMillis: (Long) -> Unit = Thread::sleep,
    nowNanos: () -> Long = System::nanoTime,
): Int {
    val expectedNormalized = runCatching { executable.toAbsolutePath().normalize().toString() }.getOrNull()
    val expectedRaw = executable.toString()
    val matching = enumerateProcesses().filter { handle ->
        if (handle.pid == currentPid || handle.command.isBlank()) return@filter false
        val normalizedCommand = runCatching { Path.of(handle.command).toAbsolutePath().normalize().toString() }.getOrNull()
        handle.command.equals(expectedRaw, ignoreCase = true) ||
            (expectedNormalized != null && handle.command.equals(expectedNormalized, ignoreCase = true)) ||
            (expectedNormalized != null && normalizedCommand != null && normalizedCommand.equals(expectedNormalized, ignoreCase = true))
    }
    if (matching.isEmpty()) return 0

    matching.forEach { handle -> runCatching { handle.destroy() } }
    awaitProcessesExit(matching, gracefulWaitMillis, pollIntervalMillis, sleepMillis, nowNanos)

    val survivors = matching.filter { handle -> runCatching { handle.isAlive }.getOrDefault(false) }
    if (survivors.isNotEmpty()) {
        survivors.forEach { handle -> runCatching { handle.destroyForcibly() } }
        awaitProcessesExit(survivors, forceWaitMillis, pollIntervalMillis, sleepMillis, nowNanos)
    }
    return matching.size
}

private fun awaitProcessesExit(
    handles: List<ManagedProcessHandle>,
    timeoutMillis: Long,
    pollIntervalMillis: Long,
    sleepMillis: (Long) -> Unit,
    nowNanos: () -> Long,
) {
    if (timeoutMillis <= 0L) return
    val deadlineNanos = nowNanos() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
    val stepMillis = pollIntervalMillis.coerceAtLeast(1L)
    while (handles.any { handle -> runCatching { handle.isAlive }.getOrDefault(false) }) {
        val remainingNanos = deadlineNanos - nowNanos()
        if (remainingNanos <= 0L) return
        val remainingMillis = TimeUnit.NANOSECONDS.toMillis(remainingNanos).coerceAtLeast(1L)
        try {
            sleepMillis(minOf(stepMillis, remainingMillis))
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return
        }
    }
}

private fun liveSystemProcesses(): List<ManagedProcessHandle> = runCatching {
    ProcessHandle.allProcesses().use { stream ->
        stream.map { handle ->
            object : ManagedProcessHandle {
                override val pid: Long = handle.pid()
                override val command: String = runCatching { handle.info().command().orElse("") }.getOrDefault("")
                override val isAlive: Boolean get() = handle.isAlive
                override fun destroy(): Boolean = handle.destroy()
                override fun destroyForcibly(): Boolean = handle.destroyForcibly()
            }
        }.toList()
    }
}.getOrDefault(emptyList())

internal const val STALE_GRACEFUL_WAIT_MILLIS = 500L
internal const val STALE_FORCE_WAIT_MILLIS = 500L
internal const val STALE_MAX_STOP_WAIT_MILLIS = STALE_GRACEFUL_WAIT_MILLIS + STALE_FORCE_WAIT_MILLIS
private const val STALE_POLL_INTERVAL_MILLIS = 50L
