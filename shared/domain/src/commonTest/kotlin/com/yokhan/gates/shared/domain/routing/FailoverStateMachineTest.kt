package com.yokhan.gates.shared.domain.routing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FailoverStateMachineTest {
    @Test
    fun tunnelConnectionDoesNotBecomeKnownGoodWithoutQualityEvidence() {
        val transition = reduceFailover(
            FailoverSnapshot(),
            FailoverEvent.TunnelConnected("bridge"),
        )

        assertEquals(FailoverState.Connected, transition.snapshot.state)
        assertEquals("", transition.snapshot.previousKnownGoodRouteId)
        assertTrue(transition.actions.isEmpty())
    }

    @Test
    fun twoSoftFailuresStartEvaluation() {
        val connected = FailoverSnapshot(state = FailoverState.Connected, currentRouteId = "bridge")
        val suspect = reduceFailover(
            connected,
            FailoverEvent.QualityObserved("bridge", ConnectionQualityClass.Degraded),
        ).snapshot
        val evaluating = reduceFailover(
            suspect,
            FailoverEvent.QualityObserved("bridge", ConnectionQualityClass.Stalled),
        )

        assertEquals(FailoverState.Suspect, suspect.state)
        assertEquals(FailoverState.Evaluating, evaluating.snapshot.state)
        assertEquals(FailoverActionType.EvaluateCandidate, evaluating.actions.single().type)
    }

    @Test
    fun hardFailureStartsEvaluationImmediately() {
        val transition = reduceFailover(
            FailoverSnapshot(state = FailoverState.Connected, currentRouteId = "bridge"),
            FailoverEvent.QualityObserved("bridge", ConnectionQualityClass.Down),
        )

        assertEquals(FailoverState.Evaluating, transition.snapshot.state)
    }

    @Test
    fun advisoryModeNeverRequestsApplySwitch() {
        val transition = reduceFailover(
            FailoverSnapshot(state = FailoverState.Evaluating, currentRouteId = "bridge"),
            FailoverEvent.CandidateSelected("naive", nowEpochSeconds = 1_000),
        )

        assertEquals(FailoverState.Evaluating, transition.snapshot.state)
        assertEquals(FailoverActionType.RecommendSwitch, transition.actions.single().type)
        assertFalse(transition.actions.any { it.type == FailoverActionType.ApplySwitch })
    }

    @Test
    fun failedCandidateRequestsRollbackAndQuarantine() {
        val transition = reduceFailover(
            FailoverSnapshot(
                state = FailoverState.Verifying,
                currentRouteId = "naive",
                candidateRouteId = "naive",
                previousKnownGoodRouteId = "bridge",
            ),
            FailoverEvent.VerifyFailed("naive"),
        )

        assertEquals(FailoverState.Rollback, transition.snapshot.state)
        assertEquals("bridge", transition.snapshot.currentRouteId)
        assertEquals("", transition.snapshot.candidateRouteId)
        assertEquals(
            listOf(FailoverActionType.Quarantine, FailoverActionType.Rollback),
            transition.actions.map { it.type },
        )
    }

    @Test
    fun softFailureRespectsCooldownInAutomaticMode() {
        val transition = reduceFailover(
            FailoverSnapshot(
                state = FailoverState.Evaluating,
                currentRouteId = "bridge",
                lastSwitchAtEpochSeconds = 900,
            ),
            FailoverEvent.CandidateSelected("naive", nowEpochSeconds = 1_000),
            FailoverPolicy(executionMode = FailoverExecutionMode.Automatic),
        )

        assertEquals(FailoverState.Evaluating, transition.snapshot.state)
        assertEquals(FailoverActionType.RecommendSwitch, transition.actions.single().type)
    }

    @Test
    fun hardFailureBypassesCooldownInAutomaticMode() {
        val transition = reduceFailover(
            FailoverSnapshot(
                state = FailoverState.Evaluating,
                currentRouteId = "bridge",
                lastSwitchAtEpochSeconds = 900,
                hasHardFailure = true,
            ),
            FailoverEvent.CandidateSelected("naive", nowEpochSeconds = 1_000),
            FailoverPolicy(executionMode = FailoverExecutionMode.Automatic),
        )

        assertEquals(FailoverState.Switching, transition.snapshot.state)
        assertEquals(FailoverActionType.ApplySwitch, transition.actions.single().type)
    }

    @Test
    fun failedCandidateWithoutKnownGoodFailsOffline() {
        val transition = reduceFailover(
            FailoverSnapshot(
                state = FailoverState.Verifying,
                currentRouteId = "naive",
                candidateRouteId = "naive",
            ),
            FailoverEvent.VerifyFailed("naive"),
        )

        assertEquals(FailoverState.Offline, transition.snapshot.state)
        assertEquals(listOf(FailoverActionType.Quarantine), transition.actions.map { it.type })
    }

    @Test
    fun verifiedCandidateBecomesKnownGood() {
        val transition = reduceFailover(
            FailoverSnapshot(
                state = FailoverState.Verifying,
                currentRouteId = "naive",
                candidateRouteId = "naive",
                previousKnownGoodRouteId = "bridge",
            ),
            FailoverEvent.VerifyPassed("naive"),
        )

        assertEquals(FailoverState.Connected, transition.snapshot.state)
        assertEquals("naive", transition.snapshot.previousKnownGoodRouteId)
        assertEquals(FailoverActionType.RecordKnownGood, transition.actions.single().type)
    }

    @Test
    fun reducerIsDeterministicForSameSequence() {
        val events = listOf<FailoverEvent>(
            FailoverEvent.TunnelConnected("bridge"),
            FailoverEvent.QualityObserved("bridge", ConnectionQualityClass.Degraded),
            FailoverEvent.QualityObserved("bridge", ConnectionQualityClass.Stalled),
            FailoverEvent.CandidateSelected("naive", 1_000),
        )

        fun replay(): FailoverSnapshot = events.fold(FailoverSnapshot()) { snapshot, event ->
            reduceFailover(snapshot, event).snapshot
        }

        assertEquals(replay(), replay())
    }

    @Test
    fun rollbackRestoresCurrentRouteIdAndAcceptsQualityObservedForKnownGoodRoute() {
        val rolledBack = reduceFailover(
            FailoverSnapshot(
                state = FailoverState.Verifying,
                currentRouteId = "naive",
                candidateRouteId = "naive",
                previousKnownGoodRouteId = "bridge",
                consecutiveSoftFailures = 2,
                hasHardFailure = true,
            ),
            FailoverEvent.VerifyFailed("naive"),
        )

        assertEquals(FailoverState.Rollback, rolledBack.snapshot.state)
        assertEquals("bridge", rolledBack.snapshot.currentRouteId)
        assertEquals("", rolledBack.snapshot.candidateRouteId)
        assertEquals(0, rolledBack.snapshot.consecutiveSoftFailures)
        assertFalse(rolledBack.snapshot.hasHardFailure)
        assertEquals(
            listOf(
                FailoverAction(FailoverActionType.Quarantine, "naive"),
                FailoverAction(FailoverActionType.Rollback, "bridge"),
            ),
            rolledBack.actions,
        )

        val staleObservation = reduceFailover(
            rolledBack.snapshot,
            FailoverEvent.QualityObserved("naive", ConnectionQualityClass.Healthy),
        )
        assertEquals(rolledBack.snapshot, staleObservation.snapshot)
        assertTrue(staleObservation.actions.isEmpty())

        val recovered = reduceFailover(
            rolledBack.snapshot,
            FailoverEvent.QualityObserved("bridge", ConnectionQualityClass.Healthy),
        )
        assertEquals(FailoverState.Connected, recovered.snapshot.state)
        assertEquals("bridge", recovered.snapshot.currentRouteId)
        assertEquals("bridge", recovered.snapshot.previousKnownGoodRouteId)
        assertEquals(
            listOf(FailoverAction(FailoverActionType.RecordKnownGood, "bridge")),
            recovered.actions,
        )
    }

    @Test
    fun switchAppliedOnlyAppliesWhenSwitchingAndCandidateMatches() {
        val switching = FailoverSnapshot(
            state = FailoverState.Switching,
            currentRouteId = "bridge",
            candidateRouteId = "naive",
            previousKnownGoodRouteId = "bridge",
        )

        val applied = reduceFailover(
            switching,
            FailoverEvent.SwitchApplied("naive", nowEpochSeconds = 1_500),
        )
        assertEquals(FailoverState.Verifying, applied.snapshot.state)
        assertEquals("naive", applied.snapshot.currentRouteId)
        assertEquals(1_500L, applied.snapshot.lastSwitchAtEpochSeconds)
        assertEquals(
            listOf(FailoverAction(FailoverActionType.VerifyCandidate, "naive")),
            applied.actions,
        )

        val mismatchedCandidate = reduceFailover(
            switching,
            FailoverEvent.SwitchApplied("xhttp", nowEpochSeconds = 1_500),
        )
        assertEquals(switching, mismatchedCandidate.snapshot)
        assertTrue(mismatchedCandidate.actions.isEmpty())

        val invalidStates = listOf(
            FailoverState.Offline,
            FailoverState.Connected,
            FailoverState.Suspect,
            FailoverState.Evaluating,
            FailoverState.Verifying,
            FailoverState.Rollback,
        )
        for (state in invalidStates) {
            val snapshot = FailoverSnapshot(
                state = state,
                currentRouteId = "bridge",
                candidateRouteId = "naive",
            )
            val transition = reduceFailover(
                snapshot,
                FailoverEvent.SwitchApplied("naive", nowEpochSeconds = 1_500),
            )
            assertEquals(snapshot, transition.snapshot)
            assertTrue(transition.actions.isEmpty())
        }
    }

    @Test
    fun verifyPassedOnlyTransitionsToConnectedFromVerifyingOrRollback() {
        val rollbackSnapshot = FailoverSnapshot(
            state = FailoverState.Rollback,
            currentRouteId = "bridge",
            previousKnownGoodRouteId = "bridge",
        )
        val verifiedRollback = reduceFailover(
            rollbackSnapshot,
            FailoverEvent.VerifyPassed("bridge"),
        )
        assertEquals(FailoverState.Connected, verifiedRollback.snapshot.state)
        assertEquals("bridge", verifiedRollback.snapshot.currentRouteId)
        assertEquals("bridge", verifiedRollback.snapshot.previousKnownGoodRouteId)
        assertEquals(
            listOf(FailoverAction(FailoverActionType.RecordKnownGood, "bridge")),
            verifiedRollback.actions,
        )

        val staleRollbackVerify = reduceFailover(
            rollbackSnapshot,
            FailoverEvent.VerifyPassed("naive"),
        )
        assertEquals(rollbackSnapshot, staleRollbackVerify.snapshot)
        assertTrue(staleRollbackVerify.actions.isEmpty())

        val invalidStates = listOf(
            FailoverState.Offline,
            FailoverState.Connected,
            FailoverState.Suspect,
            FailoverState.Evaluating,
            FailoverState.Switching,
        )
        for (state in invalidStates) {
            val snapshot = FailoverSnapshot(
                state = state,
                currentRouteId = if (state == FailoverState.Offline) "" else "bridge",
                candidateRouteId = "naive",
            )
            val transition = reduceFailover(snapshot, FailoverEvent.VerifyPassed("bridge"))
            assertEquals(snapshot, transition.snapshot)
            assertTrue(transition.actions.isEmpty())
        }
    }

    @Test
    fun verifyFailedOnlyTriggersRollbackFromVerifyingOrSwitching() {
        val switching = FailoverSnapshot(
            state = FailoverState.Switching,
            currentRouteId = "bridge",
            candidateRouteId = "naive",
            previousKnownGoodRouteId = "bridge",
        )
        val failedSwitch = reduceFailover(switching, FailoverEvent.VerifyFailed("naive"))
        assertEquals(FailoverState.Rollback, failedSwitch.snapshot.state)
        assertEquals("bridge", failedSwitch.snapshot.currentRouteId)
        assertEquals("", failedSwitch.snapshot.candidateRouteId)
        assertEquals(
            listOf(
                FailoverAction(FailoverActionType.Quarantine, "naive"),
                FailoverAction(FailoverActionType.Rollback, "bridge"),
            ),
            failedSwitch.actions,
        )

        val mismatchedVerify = reduceFailover(
            FailoverSnapshot(
                state = FailoverState.Verifying,
                currentRouteId = "naive",
                candidateRouteId = "naive",
                previousKnownGoodRouteId = "bridge",
            ),
            FailoverEvent.VerifyFailed("xhttp"),
        )
        assertEquals(FailoverState.Verifying, mismatchedVerify.snapshot.state)
        assertTrue(mismatchedVerify.actions.isEmpty())

        val invalidStates = listOf(
            FailoverState.Offline,
            FailoverState.Connected,
            FailoverState.Suspect,
            FailoverState.Evaluating,
            FailoverState.Rollback,
        )
        for (state in invalidStates) {
            val snapshot = FailoverSnapshot(
                state = state,
                currentRouteId = if (state == FailoverState.Offline) "" else "bridge",
                previousKnownGoodRouteId = "bridge",
            )
            val transition = reduceFailover(snapshot, FailoverEvent.VerifyFailed("naive"))
            assertEquals(snapshot, transition.snapshot)
            assertTrue(transition.actions.isEmpty())
        }
    }

    @Test
    fun candidateSelectedRejectsSelfSwitchInAdvisoryAndAutomaticModes() {
        val evaluating = FailoverSnapshot(
            state = FailoverState.Evaluating,
            currentRouteId = "bridge",
            previousKnownGoodRouteId = "bridge",
        )

        val advisory = reduceFailover(
            evaluating,
            FailoverEvent.CandidateSelected("bridge", nowEpochSeconds = 2_000),
            FailoverPolicy(executionMode = FailoverExecutionMode.Advisory),
        )
        assertEquals(evaluating, advisory.snapshot)
        assertTrue(advisory.actions.isEmpty())

        val automatic = reduceFailover(
            evaluating,
            FailoverEvent.CandidateSelected("bridge", nowEpochSeconds = 2_000),
            FailoverPolicy(executionMode = FailoverExecutionMode.Automatic),
        )
        assertEquals(evaluating, automatic.snapshot)
        assertTrue(automatic.actions.isEmpty())
    }

    @Test
    fun tunnelDisconnectedPreservesCooldownAndPreviousKnownGoodRoute() {
        val connected = FailoverSnapshot(
            state = FailoverState.Connected,
            currentRouteId = "naive",
            candidateRouteId = "xhttp",
            previousKnownGoodRouteId = "bridge",
            consecutiveSoftFailures = 1,
            lastSwitchAtEpochSeconds = 1_000,
            hasHardFailure = true,
        )

        val disconnected = reduceFailover(connected, FailoverEvent.TunnelDisconnected)
        assertEquals(FailoverState.Offline, disconnected.snapshot.state)
        assertEquals("", disconnected.snapshot.currentRouteId)
        assertEquals("", disconnected.snapshot.candidateRouteId)
        assertEquals("bridge", disconnected.snapshot.previousKnownGoodRouteId)
        assertEquals(1_000L, disconnected.snapshot.lastSwitchAtEpochSeconds)
        assertEquals(0, disconnected.snapshot.consecutiveSoftFailures)
        assertFalse(disconnected.snapshot.hasHardFailure)
        assertTrue(disconnected.actions.isEmpty())

        val reconnected = reduceFailover(
            disconnected.snapshot,
            FailoverEvent.TunnelConnected("naive"),
        ).snapshot
        val suspect = reduceFailover(
            reconnected,
            FailoverEvent.QualityObserved("naive", ConnectionQualityClass.Degraded),
        ).snapshot
        val evaluating = reduceFailover(
            suspect,
            FailoverEvent.QualityObserved("naive", ConnectionQualityClass.Stalled),
        ).snapshot
        val cooldownBlocked = reduceFailover(
            evaluating,
            FailoverEvent.CandidateSelected("xhttp", nowEpochSeconds = 1_100),
            FailoverPolicy(executionMode = FailoverExecutionMode.Automatic),
        )

        assertEquals(FailoverState.Evaluating, cooldownBlocked.snapshot.state)
        assertEquals("bridge", cooldownBlocked.snapshot.previousKnownGoodRouteId)
        assertEquals(
            listOf(FailoverAction(FailoverActionType.RecommendSwitch, "xhttp")),
            cooldownBlocked.actions,
        )
    }
}
