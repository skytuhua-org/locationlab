package org.locationlab.androidemulator.host

import kotlinx.coroutines.withTimeoutOrNull
import org.locationlab.androidemulator.bridge.CapturedPhysicalModel
import org.locationlab.androidemulator.bridge.EmulatorTransport
import org.locationlab.androidemulator.bridge.PhysicalModelRestoreStrategy
import org.locationlab.androidemulator.bridge.SensorRestoreStrategy
import org.locationlab.androidemulator.domain.FrameIdentity
import org.locationlab.androidemulator.domain.RestoreOutcome
import org.locationlab.androidemulator.domain.RestoreStageStatus
import org.locationlab.androidemulator.domain.SessionIdentity
import org.locationlab.androidemulator.domain.StartingBaseline

fun interface GuestRestoreVerifier {
    suspend fun verifyGuestObservation(baseline: StartingBaseline, sensorsWereActive: Boolean): RestoreStageStatus

    companion object {
        val NOT_CONNECTED = GuestRestoreVerifier { _, _ -> RestoreStageStatus.NOT_APPLICABLE }
    }
}

/**
 * Transactional restore coordinator:
 * 1. Increments generation, rejects new motion, drains in-flight RPCs, and persists `RESTORING`.
 * 2. Restores baseline location + releases sensor overrides via [SensorRestoreStrategy].
 * 3. Verifies readback stability and optional guest observation within the 15-second budget.
 * 4. Clears the unresolved journal marker ONLY when [RestoreOutcome.isFullyRestored] is true;
 *    retains `RESTORE_UNCONFIRMED` on uncertainty or timeout.
 */
class RestoreCoordinator(
    private val transport: EmulatorTransport,
    private val journal: RecoveryJournal,
    private val restoreStrategy: SensorRestoreStrategy = PhysicalModelRestoreStrategy(),
    private val guestVerifier: GuestRestoreVerifier = GuestRestoreVerifier.NOT_CONNECTED,
    private val clock: HostClock = HostClock.SYSTEM,
    private val rpcDeadlineMs: Long = DEFAULT_RESTORE_RPC_DEADLINE_MS,
    private val totalBudgetMs: Long = DEFAULT_TOTAL_RESTORE_BUDGET_MS,
) {
    suspend fun executeRestore(
        currentIdentity: SessionIdentity,
        baseline: StartingBaseline,
        physicalModel: CapturedPhysicalModel? = null,
        sensorsWereActive: Boolean,
        frameDispatcher: FrameDispatcher? = null,
        onGenerationIncremented: (SessionIdentity) -> Unit = {},
    ): RestoreOutcome {
        // Step 1: Increment generation immediately to fence off all prior motion frames
        val restoreIdentity = currentIdentity.nextGeneration()
        onGenerationIncremented(restoreIdentity)

        // Persist RESTORING state before mutating emulator
        runCatching { journal.markRestoring(restoreIdentity) }

        // Step 2: Stop accepting new motion and drain in-flight RPCs
        val residual = mutableListOf<String>()
        if (frameDispatcher != null) {
            val drainedCleanly = frameDispatcher.drainInFlight()
            if (!drainedCleanly) {
                residual += "In-flight motion RPC did not drain cleanly before restore; cancelled with unknown outcome."
            }
        }

        // Step 3 & 4: Execute restore + stability verification within total budget
        val restoreFrame = FrameIdentity(
            session = restoreIdentity,
            sequence = 0L,
            plannedHostTimeNanos = clock.nanoTime().coerceAtLeast(0L),
        )

        val outcome = withTimeoutOrNull(totalBudgetMs) {
            val releaseResult = try {
                restoreStrategy.releaseAndRestore(
                    transport = transport,
                    frame = restoreFrame,
                    baseline = baseline,
                    physicalModel = physicalModel,
                    sensorsWereActive = sensorsWereActive,
                    deadlineMs = rpcDeadlineMs,
                )
            } catch (e: Exception) {
                residual += "Restore transport failure: ${e.javaClass.simpleName}: ${e.message}"
                null
            }

            if (releaseResult == null) {
                RestoreOutcome(
                    identity = restoreIdentity,
                    locationRestored = false,
                    sensorValuesRestored = !sensorsWereActive,
                    overrideReleaseVerified = !sensorsWereActive,
                    guestObservation = RestoreStageStatus.UNCONFIRMED,
                    residualUncertainty = residual,
                    completedAtHostNanos = clock.nanoTime().coerceAtLeast(0L),
                )
            } else {
                residual += releaseResult.residualUncertainty
                val guestStatus = try {
                    guestVerifier.verifyGuestObservation(baseline, sensorsWereActive)
                } catch (_: Exception) {
                    residual += "Guest observation verification failed."
                    RestoreStageStatus.UNCONFIRMED
                }

                RestoreOutcome(
                    identity = restoreIdentity,
                    locationRestored = releaseResult.locationRestored,
                    sensorValuesRestored = releaseResult.sensorValuesRestored,
                    overrideReleaseVerified = releaseResult.overrideReleaseVerified,
                    guestObservation = guestStatus,
                    residualUncertainty = residual,
                    completedAtHostNanos = clock.nanoTime().coerceAtLeast(0L),
                )
            }
        } ?: RestoreOutcome(
            identity = restoreIdentity,
            locationRestored = false,
            sensorValuesRestored = false,
            overrideReleaseVerified = false,
            guestObservation = RestoreStageStatus.UNCONFIRMED,
            residualUncertainty = residual + "Automatic restore reconciliation timed out after ${totalBudgetMs}ms.",
            completedAtHostNanos = clock.nanoTime().coerceAtLeast(0L),
        )

        // Step 5: Persist outcome; clears unresolved marker ONLY if outcome.isFullyRestored
        runCatching { journal.recordRestoreOutcome(outcome) }
        return outcome
    }

    companion object {
        const val DEFAULT_RESTORE_RPC_DEADLINE_MS: Long = 2_000L
        const val DEFAULT_TOTAL_RESTORE_BUDGET_MS: Long = 15_000L
    }
}
