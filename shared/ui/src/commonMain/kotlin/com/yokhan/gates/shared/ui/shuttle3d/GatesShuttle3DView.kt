package com.yokhan.gates.shared.ui.shuttle3d

import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.yokhan.gates.shared.domain.ConnectionStatus
import kotlin.concurrent.Volatile
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import nb4a.shared_ui.generated.resources.Res
import org.jetbrains.compose.resources.ExperimentalResourceApi

/**
 * Platform foreground/visibility signal for [GatesShuttle3DView]:
 * - Windows Desktop: `windowVisible && !windowState.isMinimized` (0 FPS when hidden to tray or minimized)
 * - Android: `activityForeground` (`onResume` -> `true`, `onPause`/`onStop` -> `false`, 0 FPS in background)
 */
val LocalShuttleRenderActive = compositionLocalOf { true }

private object CachedShuttleModelBytes {
    @Volatile
    private var cached: ByteArray? = null

    @OptIn(ExperimentalResourceApi::class)
    suspend fun loadOrGet(): ByteArray? {
        cached?.let { return it }
        return try {
            val bytes = Res.readBytes("files/gates-gauss-shuttle.glb")
            if (bytes.isNotEmpty()) {
                cached = bytes
                bytes
            } else {
                null
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }
}

/**
 * Hardware-accelerated native Rust wgpu 3D PBR + GPU FireThrust shuttle composable.
 * Runs identically on Windows (DX12/Vulkan) and Android (Vulkan/GLES3) via JNI offscreen 4x MSAA.
 * Falls back cleanly via [fallbackContent] if native library or GPU adapter is unavailable.
 */
@Composable
fun GatesShuttle3DView(
    connectionStatus: ConnectionStatus,
    flamePulse: State<Float>,
    modifier: Modifier = Modifier,
    renderWidth: Int = ShuttlePoseCalculator.DefaultRenderWidth,
    renderHeight: Int = ShuttlePoseCalculator.DefaultRenderHeight,
    userYawOffsetDeg: Float = 0f,
    userPitchOffsetDeg: Float = 0f,
    fallbackContent: @Composable () -> Unit,
) {
    val nativeReady = remember { Shuttle3DEngineFactory.isNativeLibraryAvailable() }
    var session by remember { mutableStateOf<Shuttle3DSession?>(null) }
    var currentFrame by remember { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember { mutableStateOf(!nativeReady) }
    val flightController = remember { ShuttleFlightController() }

    val isRenderActive = LocalShuttleRenderActive.current
    val latestStatus by rememberUpdatedState(connectionStatus)
    val latestUserYaw by rememberUpdatedState(userYawOffsetDeg)
    val latestUserPitch by rememberUpdatedState(userPitchOffsetDeg)

    LaunchedEffect(nativeReady, renderWidth, renderHeight) {
        if (!nativeReady) {
            failed = true
            return@LaunchedEffect
        }
        val glbBytes = CachedShuttleModelBytes.loadOrGet()
        if (glbBytes == null) {
            failed = true
            return@LaunchedEffect
        }
        val created = withContext(Dispatchers.Default) {
            Shuttle3DEngineFactory.createSession(glbBytes, renderWidth, renderHeight)
        }
        if (created == null) {
            failed = true
            return@LaunchedEffect
        }
        session = created
        failed = false
    }

    DisposableEffect(Unit) {
        onDispose {
            val s = session
            session = null
            s?.close()
        }
    }

    // Adaptive GPU loop:
    // - Tray / minimized / Android background (`isRenderActive == false`): 0 FPS (loop cancelled, last frame cached)
    // - Parked `Disconnected`/`Error` (once spring physics settle): renders exact parked frame, then sleeps at 0 FPS via snapshotFlow
    // - Calm `Connected` cruise: 30 FPS (halves GPU & battery usage with identical smooth flight & breathing plumes)
    // - Active drag / `Connecting` / `Disconnecting` / transitions: full 60 FPS
    LaunchedEffect(session, isRenderActive) {
        val activeSession = session ?: return@LaunchedEffect
        if (!isRenderActive) {
            return@LaunchedEffect
        }

        val motionScale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
        val reducedMotion = motionScale <= 0f

        var lastFrameNanos = 0L
        var elapsedSec = 0f
        var accumulatedCruiseDt = 0f
        var renderedInitialFrame = false

        while (isActive) {
            val status = latestStatus
            val userYaw = latestUserYaw
            val userPitch = latestUserPitch

            if (reducedMotion) {
                val target = ShuttlePoseCalculator.compute(
                    status = status,
                    elapsedSec = 0f,
                    flamePulse = 1f,
                    reducedMotion = true,
                    userYawOffsetDeg = userYaw,
                    userPitchOffsetDeg = userPitch,
                )
                val pose = flightController.snapTo(target)
                val bmp = withContext(Dispatchers.Default) {
                    activeSession.renderFrame(
                        yawDeg = pose.yawDeg,
                        pitchDeg = pose.pitchDeg,
                        rollDeg = pose.rollDeg,
                        thrust = pose.thrust,
                        dtSec = 0f,
                        zoom = pose.zoom,
                    )
                }
                if (bmp != null) {
                    currentFrame = bmp
                } else {
                    failed = true
                    return@LaunchedEffect
                }
                // Sleep at 0 FPS until connection status or manual drag changes
                snapshotFlow { Triple(latestStatus, latestUserYaw, latestUserPitch) }
                    .first { (s, y, p) ->
                        s != status || abs(y - userYaw) > 0.05f || abs(p - userPitch) > 0.05f
                    }
                continue
            }

            val frameNanos = withFrameNanos { it }
            val dtSec = if (lastFrameNanos == 0L) {
                1f / 60f
            } else {
                ((frameNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
            }
            lastFrameNanos = frameNanos
            elapsedSec += dtSec

            val curStatus = latestStatus
            val curUserYaw = latestUserYaw
            val curUserPitch = latestUserPitch
            val target = ShuttlePoseCalculator.compute(
                status = curStatus,
                elapsedSec = elapsedSec,
                flamePulse = flamePulse.value,
                reducedMotion = false,
                userYawOffsetDeg = curUserYaw,
                userPitchOffsetDeg = curUserPitch,
            )
            val settledBeforeStep = renderedInitialFrame && flightController.isSettledAt(target)
            val mode = ShuttleRenderCadence.resolve(
                isRenderActive = true,
                status = curStatus,
                reducedMotion = false,
                userYawOffsetDeg = curUserYaw,
                userPitchOffsetDeg = curUserPitch,
                isSettled = settledBeforeStep,
            )

            if (mode == ShuttleRenderMode.Cruise30Fps) {
                accumulatedCruiseDt += dtSec
                if (accumulatedCruiseDt < mode.minFrameIntervalSec) {
                    continue
                }
            }
            val effectiveDt = if (mode == ShuttleRenderMode.Cruise30Fps) {
                accumulatedCruiseDt.coerceIn(0.001f, 0.05f).also { accumulatedCruiseDt = 0f }
            } else {
                accumulatedCruiseDt = 0f
                dtSec
            }

            val pose = if (mode == ShuttleRenderMode.Frozen) {
                flightController.snapTo(target)
            } else {
                flightController.step(
                    status = curStatus,
                    elapsedSec = elapsedSec,
                    flamePulse = flamePulse.value,
                    dtSec = effectiveDt,
                    reducedMotion = false,
                    userYawOffsetDeg = curUserYaw,
                    userPitchOffsetDeg = curUserPitch,
                )
            }

            val bmp = withContext(Dispatchers.Default) {
                activeSession.renderFrame(
                    yawDeg = pose.yawDeg,
                    pitchDeg = pose.pitchDeg,
                    rollDeg = pose.rollDeg,
                    thrust = pose.thrust,
                    dtSec = if (mode == ShuttleRenderMode.Frozen) 0f else effectiveDt,
                    zoom = pose.zoom,
                )
            }
            if (bmp != null) {
                currentFrame = bmp
                renderedInitialFrame = true
            } else {
                failed = true
                return@LaunchedEffect
            }

            // If we just rendered the final settled parked frame (`Disconnected`/`Error`), freeze completely at 0 FPS!
            val settledAfterStep = flightController.isSettledAt(target)
            val nextMode = ShuttleRenderCadence.resolve(
                isRenderActive = true,
                status = curStatus,
                reducedMotion = false,
                userYawOffsetDeg = curUserYaw,
                userPitchOffsetDeg = curUserPitch,
                isSettled = settledAfterStep,
            )
            if (nextMode == ShuttleRenderMode.Frozen) {
                lastFrameNanos = 0L
                snapshotFlow { Triple(latestStatus, latestUserYaw, latestUserPitch) }
                    .first { (s, y, p) ->
                        s != curStatus || abs(y - curUserYaw) > 0.05f || abs(p - curUserPitch) > 0.05f
                    }
            }
        }
    }

    val frame = currentFrame
    if (failed) {
        fallbackContent()
    } else if (frame != null) {
        Image(
            bitmap = frame,
            contentDescription = null,
            contentScale = ContentScale.Fit,
            filterQuality = FilterQuality.Medium,
            modifier = modifier,
        )
    }
}
