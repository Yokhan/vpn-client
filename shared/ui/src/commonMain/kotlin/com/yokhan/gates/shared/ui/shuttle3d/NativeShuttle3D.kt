package com.yokhan.gates.shared.ui.shuttle3d

import androidx.compose.ui.graphics.ImageBitmap
import com.yokhan.gates.shared.domain.ConnectionStatus
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * Pure Kotlin pose & thrust telemetry for the native Rust wgpu 3D shuttle renderer.
 * Shared identically between Windows (DX12/Vulkan) and Android (Vulkan/GLES3).
 */
data class ShuttlePose(
    val yawDeg: Float,
    val pitchDeg: Float,
    val rollDeg: Float,
    val thrust: Float,
    val zoom: Float,
)

/**
 * Adaptive GPU rendering cadence for [GatesShuttle3DView] across Windows & Android:
 * - [Paused]: window hidden to tray, minimized, or Android activity paused -> 0 FPS, 0% GPU/CPU.
 * - [Frozen]: settled parked state (`Disconnected`/`Error` with no drag) or Reduced Motion -> renders final settled frame once, then sleeps at 0 FPS until interaction or state change.
 * - [Cruise30Fps]: calm `Connected` cruise flight with no user drag -> 30 FPS (visually silky, 50% lower GPU & battery draw).
 * - [Active60Fps]: user drag inspection, `Connecting`/`Disconnecting` ignition, or spring settling transitions -> full 60 FPS.
 */
enum class ShuttleRenderMode(val minFrameIntervalSec: Float) {
    Paused(Float.POSITIVE_INFINITY),
    Frozen(Float.POSITIVE_INFINITY),
    Cruise30Fps(1f / 30f),
    Active60Fps(0f),
}

object ShuttleRenderCadence {
    fun resolve(
        isRenderActive: Boolean,
        status: ConnectionStatus,
        reducedMotion: Boolean,
        userYawOffsetDeg: Float,
        userPitchOffsetDeg: Float,
        isSettled: Boolean,
    ): ShuttleRenderMode {
        if (!isRenderActive) return ShuttleRenderMode.Paused
        val userInteracting = abs(userYawOffsetDeg) > 0.05f || abs(userPitchOffsetDeg) > 0.05f
        if (reducedMotion) return if (isSettled) ShuttleRenderMode.Frozen else ShuttleRenderMode.Active60Fps
        if (userInteracting) return ShuttleRenderMode.Active60Fps

        return when (status) {
            ConnectionStatus.Disconnected,
            ConnectionStatus.Error,
            -> if (isSettled) ShuttleRenderMode.Frozen else ShuttleRenderMode.Active60Fps

            ConnectionStatus.Connected ->
                if (isSettled) ShuttleRenderMode.Cruise30Fps else ShuttleRenderMode.Active60Fps

            ConnectionStatus.Connecting,
            ConnectionStatus.Disconnecting,
            -> ShuttleRenderMode.Active60Fps
        }
    }
}

/**
 * Heavy, spring-damped multi-ton spacecraft flight physics.
 * Eliminates rapid toy-like wobbling in favor of authoritative 3/4 orbital flight attitude,
 * smooth state transitions, subtle ignition rumble, and optional interactive 3D drag inspection.
 */
class ShuttleFlightController {
    private var currentYaw = 0f
    private var currentPitch = 9f
    private var currentRoll = 0f
    private var currentThrust = 0f
    private var currentZoom = ShuttlePoseCalculator.DefaultZoom
    private var initialized = false

    fun step(
        status: ConnectionStatus,
        elapsedSec: Float,
        flamePulse: Float,
        dtSec: Float,
        reducedMotion: Boolean,
        userYawOffsetDeg: Float = 0f,
        userPitchOffsetDeg: Float = 0f,
    ): ShuttlePose {
        val target = ShuttlePoseCalculator.compute(
            status = status,
            elapsedSec = elapsedSec,
            flamePulse = flamePulse,
            reducedMotion = reducedMotion,
            userYawOffsetDeg = userYawOffsetDeg,
            userPitchOffsetDeg = userPitchOffsetDeg,
        )
        if (!initialized || reducedMotion || dtSec <= 0f) {
            initialized = true
            currentYaw = target.yawDeg
            currentPitch = target.pitchDeg
            currentRoll = target.rollDeg
            currentThrust = target.thrust
            currentZoom = target.zoom
            return target
        }

        val dt = dtSec.coerceIn(0.001f, 0.05f)
        // Heavy spacecraft angular inertia + crisp thruster response
        val angAlpha = 1f - exp(-dt * 4.2f)
        val thrustAlpha = 1f - exp(-dt * 6.5f)
        currentYaw += (target.yawDeg - currentYaw) * angAlpha
        currentPitch += (target.pitchDeg - currentPitch) * angAlpha
        currentRoll += (target.rollDeg - currentRoll) * angAlpha
        currentThrust += (target.thrust - currentThrust) * thrustAlpha
        currentZoom += (target.zoom - currentZoom) * angAlpha

        return ShuttlePose(
            yawDeg = currentYaw,
            pitchDeg = currentPitch,
            rollDeg = currentRoll,
            thrust = currentThrust,
            zoom = currentZoom,
        )
    }

    /**
     * Returns true when spring physics have smoothly converged to [target] (zero residual motion or thrust),
     * allowing [GatesShuttle3DView] to freeze at 0 FPS in parked states or drop to 30 FPS in calm cruise.
     */
    fun isSettledAt(target: ShuttlePose): Boolean {
        if (!initialized) return false
        return abs(currentYaw - target.yawDeg) < 0.08f &&
            abs(currentPitch - target.pitchDeg) < 0.08f &&
            abs(currentRoll - target.rollDeg) < 0.08f &&
            abs(currentThrust - target.thrust) < 0.008f &&
            abs(currentZoom - target.zoom) < 0.003f
    }

    /** Snaps spring state cleanly to [target] right before freezing so the final parked frame is exact. */
    fun snapTo(target: ShuttlePose): ShuttlePose {
        initialized = true
        currentYaw = target.yawDeg
        currentPitch = target.pitchDeg
        currentRoll = target.rollDeg
        currentThrust = target.thrust
        currentZoom = target.zoom
        return target
    }
}

object ShuttlePoseCalculator {
    const val DefaultRenderWidth = 420
    const val DefaultRenderHeight = 560
    const val DefaultZoom = 0.74f

    fun compute(
        status: ConnectionStatus,
        elapsedSec: Float,
        flamePulse: Float,
        reducedMotion: Boolean,
        userYawOffsetDeg: Float = 0f,
        userPitchOffsetDeg: Float = 0f,
    ): ShuttlePose {
        val pulseOffset = ((flamePulse - 1f) * 0.9f).coerceIn(-0.08f, 0.14f)
        val clampedUserYaw = userYawOffsetDeg.coerceIn(-48f, 48f)
        val clampedUserPitch = userPitchOffsetDeg.coerceIn(-30f, 30f)

        if (reducedMotion) {
            val staticThrust = when (status) {
                ConnectionStatus.Connecting -> 0.96f
                ConnectionStatus.Connected -> 0.88f
                ConnectionStatus.Disconnecting -> 0.94f
                ConnectionStatus.Disconnected,
                ConnectionStatus.Error,
                -> 0f
            }
            return ShuttlePose(
                yawDeg = clampedUserYaw,
                pitchDeg = (9f + clampedUserPitch).coerceIn(-30f, 40f),
                rollDeg = 0f,
                thrust = staticThrust,
                zoom = DefaultZoom,
            )
        }

        val t = elapsedSec.coerceAtLeast(0f)
        val base = when (status) {
            ConnectionStatus.Connecting -> {
                // Symmetrical straight-up launch ignition with tight heavy engine rumble
                val rumble = sin(t * 28f) * 0.28f
                ShuttlePose(
                    yawDeg = sin(t * 0.7f) * 1.2f,
                    pitchDeg = 11f + cos(t * 0.9f) * 0.9f + rumble,
                    rollDeg = sin(t * 0.8f) * 0.8f,
                    thrust = (0.96f + pulseOffset * 0.25f).coerceIn(0.88f, 1.0f),
                    zoom = DefaultZoom + 0.02f,
                )
            }

            ConnectionStatus.Connected -> {
                // Majestic straight-upward ascent with dignified subtle orbital inertia (never crooked or wobbly!)
                ShuttlePose(
                    yawDeg = sin(t * 0.42f) * 2.2f,
                    pitchDeg = 9f + cos(t * 0.34f) * 1.4f,
                    rollDeg = sin(t * 0.29f) * 1.4f,
                    thrust = (0.88f + pulseOffset).coerceIn(0.78f, 0.98f),
                    zoom = DefaultZoom,
                )
            }

            ConnectionStatus.Disconnecting -> ShuttlePose(
                yawDeg = 0f,
                pitchDeg = 14f,
                rollDeg = 0f,
                thrust = 0.96f,
                zoom = DefaultZoom + 0.03f,
            )

            ConnectionStatus.Disconnected,
            ConnectionStatus.Error,
            -> ShuttlePose(
                // Clean static parked attitude -> converges & freezes at 0 FPS / 0% GPU until interaction or connect!
                yawDeg = 0f,
                pitchDeg = 8f,
                rollDeg = 0f,
                thrust = 0f,
                zoom = DefaultZoom,
            )
        }

        return base.copy(
            yawDeg = (base.yawDeg + clampedUserYaw).coerceIn(-62f, 62f),
            pitchDeg = (base.pitchDeg + clampedUserPitch).coerceIn(-32f, 45f),
        )
    }
}

/**
 * Platform-specific native Rust wgpu session (Windows DX12/Vulkan DLL, Android Vulkan/GLES3 SO).
 */
interface Shuttle3DSession {
    val width: Int
    val height: Int

    fun renderFrame(
        yawDeg: Float,
        pitchDeg: Float,
        rollDeg: Float,
        thrust: Float,
        dtSec: Float,
        zoom: Float,
    ): ImageBitmap?

    fun close()
}

expect object Shuttle3DEngineFactory {
    fun isNativeLibraryAvailable(): Boolean
    fun createSession(glbBytes: ByteArray, width: Int, height: Int): Shuttle3DSession?
}
