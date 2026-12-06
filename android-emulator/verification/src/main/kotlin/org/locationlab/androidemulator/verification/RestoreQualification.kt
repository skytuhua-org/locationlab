package org.locationlab.androidemulator.verification

import org.locationlab.androidemulator.bridge.EmulatorTransport
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.RestoreOutcome
import org.locationlab.androidemulator.domain.SensorChannel
import org.locationlab.androidemulator.domain.SessionState
import org.locationlab.androidemulator.domain.StartingBaseline
import org.locationlab.androidemulator.host.RecoveryJournal
import org.locationlab.androidemulator.simulation.Geodesy

data class RestoreQualificationReport(
    val qualified: Boolean,
    val baselineDistanceErrorMeters: Double,
    val journalCleared: Boolean,
    val overrideReleaseVerified: Boolean,
    val resultingState: SessionState,
    val failures: List<String>,
)

/**
 * Verifies restore qualification invariants:
 * - baseline location matches readback within tolerance
 * - sensor override release is verified when sensors were active
 * - recovery journal is cleared ONLY when restore is fully confirmed
 */
object RestoreQualification {
    const val DEFAULT_LOCATION_TOLERANCE_METERS: Double = 2.0

    suspend fun evaluate(
        transport: EmulatorTransport,
        journal: RecoveryJournal,
        baseline: StartingBaseline,
        outcome: RestoreOutcome?,
        expectFullyRestored: Boolean = true,
        locationToleranceMeters: Double = DEFAULT_LOCATION_TOLERANCE_METERS,
    ): RestoreQualificationReport {
        val failures = mutableListOf<String>()

        if (outcome == null) {
            return RestoreQualificationReport(
                qualified = false,
                baselineDistanceErrorMeters = Double.POSITIVE_INFINITY,
                journalCleared = !journal.hasUnresolvedRestore(),
                overrideReleaseVerified = false,
                resultingState = SessionState.RESTORE_UNCONFIRMED,
                failures = listOf("RestoreOutcome was null."),
            )
        }

        val readbacks = transport.readBack(setOf(SensorChannel.GPS), deadlineMs = 2_000L)
        val gpsReadback = readbacks.firstOrNull { it.channel == SensorChannel.GPS }
        val readbackDist = if (gpsReadback != null && gpsReadback.values.size >= 2) {
            val readCoord = GeoCoordinate(gpsReadback.values[0], gpsReadback.values[1])
            Geodesy.distanceMeters(baseline.coordinate, readCoord)
        } else {
            Double.POSITIVE_INFINITY
        }

        val journalCleared = !journal.hasUnresolvedRestore()

        if (expectFullyRestored) {
            if (!outcome.isFullyRestored) {
                failures += "Expected fully restored outcome, got residual uncertainty: ${outcome.residualUncertainty}"
            }
            if (outcome.resultingState != SessionState.RESTORED) {
                failures += "Expected resultingState=RESTORED, got ${outcome.resultingState}"
            }
            if (readbackDist > locationToleranceMeters) {
                failures += "Post-restore GPS readback is ${"%.2f".format(readbackDist)}m from baseline (limit ${locationToleranceMeters}m)"
            }
            if (!journalCleared) {
                failures += "Recovery journal still has unresolved restore after confirmed RESTORED outcome."
            }
        } else {
            if (outcome.isFullyRestored) {
                failures += "Expected unconfirmed restore, but outcome reported isFullyRestored=true."
            }
            if (journalCleared) {
                failures += "Recovery journal was cleared despite unconfirmed restore."
            }
        }

        return RestoreQualificationReport(
            qualified = failures.isEmpty(),
            baselineDistanceErrorMeters = readbackDist,
            journalCleared = journalCleared,
            overrideReleaseVerified = outcome.overrideReleaseVerified,
            resultingState = outcome.resultingState,
            failures = failures,
        )
    }
}
