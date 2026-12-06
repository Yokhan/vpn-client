package com.yokhan.gates.shared.ui.shuttle3d

import com.yokhan.gates.shared.domain.ConnectionStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Shuttle3DPoseTest {
    @Test
    fun connectedAndConnectingProduceActiveThrust() {
        val connecting = ShuttlePoseCalculator.compute(
            status = ConnectionStatus.Connecting,
            elapsedSec = 1.25f,
            flamePulse = 1.1f,
            reducedMotion = false,
        )
        val connected = ShuttlePoseCalculator.compute(
            status = ConnectionStatus.Connected,
            elapsedSec = 2.4f,
            flamePulse = 1.05f,
            reducedMotion = false,
        )
        val idle = ShuttlePoseCalculator.compute(
            status = ConnectionStatus.Disconnected,
            elapsedSec = 1.0f,
            flamePulse = 1.0f,
            reducedMotion = false,
        )

        assertTrue(connecting.thrust in 0.8f..1.0f, "Connecting thrust should be full burn: ${connecting.thrust}")
        assertTrue(connected.thrust in 0.6f..1.0f, "Connected thrust should sustain cruise burn: ${connected.thrust}")
        assertEquals(0f, idle.thrust, "Disconnected shuttle should have zero FireThrust")
    }

    @Test
    fun reducedMotionLocksDeterministicHeroAngle() {
        val a = ShuttlePoseCalculator.compute(
            status = ConnectionStatus.Connected,
            elapsedSec = 0.0f,
            flamePulse = 1.0f,
            reducedMotion = true,
        )
        val b = ShuttlePoseCalculator.compute(
            status = ConnectionStatus.Connected,
            elapsedSec = 14.7f,
            flamePulse = 1.15f,
            reducedMotion = true,
        )
        assertEquals(a, b, "Reduced motion must lock pose deterministically regardless of elapsed time")
        assertTrue(a.thrust > 0.5f)
    }

    @Test
    fun renderCadencePausesInBackgroundFreezesWhenParkedAndThrottlesCalmCruise() {
        assertEquals(
            ShuttleRenderMode.Paused,
            ShuttleRenderCadence.resolve(
                isRenderActive = false,
                status = ConnectionStatus.Connected,
                reducedMotion = false,
                userYawOffsetDeg = 12f,
                userPitchOffsetDeg = 0f,
                isSettled = false,
            ),
            "Hidden tray/minimized/background host must always pause at 0 FPS",
        )
        assertEquals(
            ShuttleRenderMode.Frozen,
            ShuttleRenderCadence.resolve(
                isRenderActive = true,
                status = ConnectionStatus.Disconnected,
                reducedMotion = false,
                userYawOffsetDeg = 0f,
                userPitchOffsetDeg = 0f,
                isSettled = true,
            ),
            "Settled Disconnected shuttle must freeze completely at 0 FPS",
        )
        assertEquals(
            ShuttleRenderMode.Active60Fps,
            ShuttleRenderCadence.resolve(
                isRenderActive = true,
                status = ConnectionStatus.Disconnected,
                reducedMotion = false,
                userYawOffsetDeg = 8f,
                userPitchOffsetDeg = 0f,
                isSettled = true,
            ),
            "Dragging a parked shuttle must wake up to smooth 60 FPS",
        )
        assertEquals(
            ShuttleRenderMode.Cruise30Fps,
            ShuttleRenderCadence.resolve(
                isRenderActive = true,
                status = ConnectionStatus.Connected,
                reducedMotion = false,
                userYawOffsetDeg = 0f,
                userPitchOffsetDeg = 0f,
                isSettled = true,
            ),
            "Calm Connected cruise with no drag should throttle to 30 FPS",
        )
        assertEquals(
            ShuttleRenderMode.Active60Fps,
            ShuttleRenderCadence.resolve(
                isRenderActive = true,
                status = ConnectionStatus.Connecting,
                reducedMotion = false,
                userYawOffsetDeg = 0f,
                userPitchOffsetDeg = 0f,
                isSettled = true,
            ),
            "Ignition / Connecting state must stay at full 60 FPS",
        )
    }

    @Test
    fun flightControllerSettlesCleanlyToParkedPoseAfterDisconnect() {
        val controller = ShuttleFlightController()
        // Start in Connected cruise
        controller.step(
            status = ConnectionStatus.Connected,
            elapsedSec = 1.0f,
            flamePulse = 1.0f,
            dtSec = 0f,
            reducedMotion = false,
        )
        val parkedTarget = ShuttlePoseCalculator.compute(
            status = ConnectionStatus.Disconnected,
            elapsedSec = 2.0f,
            flamePulse = 1.0f,
            reducedMotion = false,
        )
        // Simulate 2.5 seconds of smooth spin-down at 60 FPS
        repeat(150) { i ->
            controller.step(
                status = ConnectionStatus.Disconnected,
                elapsedSec = 1.0f + i * (1f / 60f),
                flamePulse = 1.0f,
                dtSec = 1f / 60f,
                reducedMotion = false,
            )
        }
        assertTrue(
            controller.isSettledAt(parkedTarget),
            "Spring physics should settle cleanly to parked Disconnected pose so 0 FPS freeze engages",
        )
    }
}
