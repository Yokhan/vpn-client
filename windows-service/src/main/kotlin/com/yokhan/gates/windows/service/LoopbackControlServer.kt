package com.yokhan.gates.windows.service

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private const val LOOPBACK_ADDRESS = "127.0.0.1"
private const val CLIENT_READ_TIMEOUT_MILLIS = 5_000
internal const val CONTROL_BACKLOG = 32
private const val CONTROL_WORKER_COUNT = 8
private const val CONTROL_QUEUE_CAPACITY = 32

class SerializedServiceHandler(
    private val supervisor: SerializedTunnelSupervisor,
    private val expectedControlToken: String,
) {
    private val mutationLock = Any()

    internal fun controlTokenForHandshake(): String = expectedControlToken

    fun handle(frame: String, clientNonce: String, serverNonce: String): String {
        val parsed = when (val result = ServiceProtocolParser.parse(frame)) {
            is ProtocolParseResult.Rejected -> return errorResponse(result.error.code.name)
            is ProtocolParseResult.Accepted -> result.request
        }
        if (!isAuthorized(parsed.authProof, clientNonce, serverNonce)) {
            return errorResponse("UNAUTHORIZED")
        }
        return when (parsed) {
            // Fast read-only queries bypass mutation serialization so status polling
            // never blocks behind a slow tunnel start/stop or preflight check.
            is StatusRequest -> successResponse(supervisor.state().name)
            is ConfigDigestRequest -> successResponse(supervisor.configurationDigest() ?: "NONE")
            is ProtectionStatusRequest -> successResponse(supervisor.protectionStatus().name)
            is StartTunnelRequest,
            is StopRequest,
            is ArmProtectionRequest,
            is DisarmProtectionRequest,
            -> synchronized(mutationLock) { handleMutatingRequest(parsed) }
        }
    }

    private fun isAuthorized(authProof: String, clientNonce: String, serverNonce: String): Boolean =
        ControlAuthentication.matches(
            ControlAuthentication.clientProof(expectedControlToken, clientNonce, serverNonce),
            authProof,
        )

    private fun handleMutatingRequest(request: ServiceRequest): String = when (request) {
        is StartTunnelRequest -> handleStart(request)
        is StopRequest -> handleStop()
        is ArmProtectionRequest -> handleArmProtection(request)
        is DisarmProtectionRequest -> handleDisarmProtection()
        is StatusRequest -> successResponse(supervisor.state().name)
        is ConfigDigestRequest -> successResponse(supervisor.configurationDigest() ?: "NONE")
        is ProtectionStatusRequest -> successResponse(supervisor.protectionStatus().name)
    }

    private fun handleArmProtection(request: ArmProtectionRequest): String {
        val payload = when (val decoded = ServiceProtocolParser.decodeConfig(request.encodedProtection)) {
            is ConfigPayloadResult.Accepted -> decoded.configBytes
            is ConfigPayloadResult.Rejected -> return errorResponse(decoded.error.code.name)
        }
        val protection = when (val validated = SingBoxConfigValidator.validateProtectionPayload(
            payload, supervisor.coreExecutablePath(), supervisor.reservedProtectionPaths(),
        )) {
            is ProtectionPayloadResult.Accepted -> validated.protection
            is ProtectionPayloadResult.Rejected -> return errorResponse(validated.error.code.name)
        }
        return try {
            supervisor.armStandingProtection(protection)
            successResponse(supervisor.protectionStatus().name)
        } catch (failure: Exception) {
            errorResponse(if (failure.message?.contains("WFP_MISSING_EXECUTABLE") == true) "MISSING_EXE" else "ARM_PROTECTION_FAILED")
        }
    }

    private fun handleDisarmProtection(): String = try {
        supervisor.disarmStandingProtection()
        successResponse(supervisor.protectionStatus().name)
    } catch (_: Exception) {
        errorResponse("DISARM_PROTECTION_FAILED")
    }

    private fun handleStop(): String = try {
        when (supervisor.stop()) {
            TunnelStopResult.Stopped -> successResponse("STOPPED")
            TunnelStopResult.StopRequested -> successResponse("STOP_REQUESTED")
            TunnelStopResult.AlreadyStopped -> successResponse("ALREADY_STOPPED")
        }
    } catch (_: IOException) {
        errorResponse("STOP_FAILED")
    }

    private fun handleStart(request: StartTunnelRequest): String {
        val payload = when (val decoded = ServiceProtocolParser.decodeConfig(request.encodedConfig)) {
            is ConfigPayloadResult.Accepted -> decoded.configBytes
            is ConfigPayloadResult.Rejected -> return errorResponse(decoded.error.code.name)
        }
        val config = when (val validated = SingBoxConfigValidator.validate(
            payload, supervisor.coreExecutablePath(), supervisor.reservedProtectionPaths(),
        )) {
            is ConfigValidationResult.Accepted -> validated.config
            is ConfigValidationResult.Rejected -> return errorResponse(validated.error.code.name)
        }
        return try {
            when (supervisor.start(config)) {
                TunnelStartResult.Started -> successResponse("STARTED")
                TunnelStartResult.Restarted -> successResponse("RESTARTED")
                TunnelStartResult.AlreadyRunning -> successResponse("ALREADY_RUNNING")
            }
        } catch (_: IOException) {
            errorResponse("LAUNCH_FAILED")
        } catch (_: IllegalArgumentException) {
            errorResponse("LAUNCH_FAILED")
        }
    }

    private fun successResponse(value: String): String = "$CURRENT_PROTOCOL_VERSION|OK|$value"

    private fun errorResponse(value: String): String = "$CURRENT_PROTOCOL_VERSION|ERROR|$value"
}

class LoopbackControlServer(
    private val handler: SerializedServiceHandler,
    private val port: Int = CONTROL_PORT,
    private val backlog: Int = CONTROL_BACKLOG,
) : AutoCloseable {
    @Volatile
    private var serverSocket: ServerSocket? = null
    private val boundPort = AtomicInteger(-1)
    private val boundLatch = CountDownLatch(1)
    private val workerCounter = AtomicInteger(0)
    private val executor = ThreadPoolExecutor(
        CONTROL_WORKER_COUNT,
        CONTROL_WORKER_COUNT,
        0L,
        TimeUnit.MILLISECONDS,
        ArrayBlockingQueue(CONTROL_QUEUE_CAPACITY),
    ) { task ->
        Thread(task, "gates-control-worker-${workerCounter.incrementAndGet()}").apply { isDaemon = true }
    }

    internal fun awaitBoundPort(timeoutMillis: Long = 5_000L): Int {
        check(boundLatch.await(timeoutMillis, TimeUnit.MILLISECONDS)) {
            "LoopbackControlServer did not bind within ${timeoutMillis}ms"
        }
        val resolved = boundPort.get()
        check(resolved > 0) { "LoopbackControlServer failed to bind" }
        return resolved
    }

    fun runForever() {
        ServerSocket(port, backlog, InetAddress.getByName(LOOPBACK_ADDRESS)).use { socket ->
            serverSocket = socket
            boundPort.set(socket.localPort)
            boundLatch.countDown()
            while (!socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (error: SocketException) {
                    if (socket.isClosed) break
                    throw error
                }
                runCatching { executor.execute { client.use(::handleClient) } }
                    .onFailure { client.close() }
            }
        }
    }

    override fun close() {
        boundLatch.countDown()
        runCatching { serverSocket?.close() }
        executor.shutdownNow()
    }

    private fun handleClient(socket: Socket) {
        try {
            socket.soTimeout = CLIENT_READ_TIMEOUT_MILLIS
            val input = DataInputStream(socket.getInputStream())
            val output = DataOutputStream(socket.getOutputStream())
            val clientNonce = ControlAuthentication.parseHello(readLengthPrefixedFrame(input))
                ?: throw InvalidFrameException()
            val serverNonce = ControlAuthentication.newNonce()
            val serverProof = ControlAuthentication.serverProof(expectedControlToken(), clientNonce, serverNonce)
            writeFrame(output, ControlAuthentication.challenge(serverNonce, serverProof))
            val response = handler.handle(readLengthPrefixedFrame(input), clientNonce, serverNonce)
            writeFrame(output, response)
        } catch (_: EOFException) {
            return
        } catch (_: InvalidFrameException) {
            return
        } catch (_: IOException) {
            return
        }
    }

    private fun expectedControlToken(): String = handler.controlTokenForHandshake()
}

internal fun readLengthPrefixedFrame(input: DataInputStream): String {
    val length = input.readInt()
    if (length <= 0 || length > MAX_FRAME_BYTES) throw InvalidFrameException()
    val frame = ByteArray(length)
    input.readFully(frame)
    return try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(frame))
            .toString()
    } catch (_: CharacterCodingException) {
        throw InvalidFrameException()
    }
}

private fun writeFrame(output: DataOutputStream, response: String) {
    val frame = response.toByteArray(Charsets.UTF_8)
    output.writeInt(frame.size)
    output.write(frame)
    output.flush()
}

private fun errorResponse(code: ProtocolErrorCode): String = "$CURRENT_PROTOCOL_VERSION|ERROR|${code.name}"

internal class InvalidFrameException : RuntimeException()
