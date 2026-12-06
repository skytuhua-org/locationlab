package org.locationlab.androidemulator.simulation

import org.locationlab.androidemulator.domain.MotionProfile
import org.locationlab.androidemulator.domain.TrafficStopEvent

data class PlannedTrafficStop(
    val id: String,
    val distanceAlongPathMeters: Double,
    val durationSeconds: Int,
) {
    init {
        require(id.isNotBlank())
        require(distanceAlongPathMeters.isFinite() && distanceAlongPathMeters >= 0.0)
        require(durationSeconds in TrafficStopEvent.MIN_DURATION_SECONDS..TrafficStopEvent.MAX_DURATION_SECONDS)
    }
}

data class TrafficScheduleConfig(
    val selectionProbability: Double = TrafficStopEvent.DEFAULT_SELECTION_PROBABILITY,
    val minSpacingMeters: Double = TrafficStopEvent.MIN_SPACING_METERS,
    val minEdgeMarginMeters: Double = 20.0,
    val cornerApproachOffsetMeters: Double = 12.0,
) {
    init {
        require(selectionProbability.isFinite() && selectionProbability in 0.0..1.0)
        require(minSpacingMeters.isFinite() && minSpacingMeters >= 0.0)
        require(minEdgeMarginMeters.isFinite() && minEdgeMarginMeters >= 0.0)
        require(cornerApproachOffsetMeters.isFinite() && cornerApproachOffsetMeters >= 0.0)
    }
}

object TrafficSchedule {
    /**
     * Deterministically selects synthetic red-light stops along [path] using an isolated
     * traffic PRNG stream keyed by [seed] and [phaseIndex]. Stops are placed on straight
     * approaches (never in the middle of a corner), respect [config.minSpacingMeters], and
     * have integer durations uniformly sampled from [5, 40] seconds inclusive.
     */
    fun planStops(
        path: RoundedPath,
        motionProfile: MotionProfile,
        seed: Long,
        phaseIndex: Int = 0,
        explicitCandidateDistancesMeters: List<Double>? = null,
        config: TrafficScheduleConfig = TrafficScheduleConfig(),
    ): List<PlannedTrafficStop> {
        if (!motionProfile.defaults.trafficStopsEnabled) return emptyList()
        if (path.totalLengthMeters < 2.0 * config.minEdgeMarginMeters + 10.0) return emptyList()

        val rawCandidates = if (explicitCandidateDistancesMeters != null) {
            explicitCandidateDistancesMeters
        } else {
            // Place stop line prior to significant turn apexes so we never stop inside a corner.
            path.turnApexDistancesMeters.map { apexS ->
                (apexS - config.cornerApproachOffsetMeters).coerceAtLeast(config.minEdgeMarginMeters)
            }
        }

        val sortedCandidates = rawCandidates
            .filter { it.isFinite() && it >= config.minEdgeMarginMeters && it <= path.totalLengthMeters - config.minEdgeMarginMeters }
            .sorted()

        val result = mutableListOf<PlannedTrafficStop>()
        var lastAcceptedS = Double.NEGATIVE_INFINITY
        var stopCounter = 0

        for ((candidateIndex, candidateS) in sortedCandidates.withIndex()) {
            if (candidateS - lastAcceptedS < config.minSpacingMeters) continue

            // Avoid placing a stop in the middle of a sharp corner.
            val sample = path.sampleAtDistance(candidateS)
            if (kotlin.math.abs(sample.curvaturePerMeter) > 0.05) continue

            val selectDraw = SeededNoise.uniform01(
                seed = seed,
                stream = NoiseStream.TRAFFIC,
                index = phaseIndex.toLong() * 1_000_000L + candidateIndex.toLong() * 2L,
            )
            if (selectDraw < config.selectionProbability) {
                val durationDraw = SeededNoise.uniform01(
                    seed = seed,
                    stream = NoiseStream.TRAFFIC,
                    index = phaseIndex.toLong() * 1_000_000L + candidateIndex.toLong() * 2L + 1L,
                )
                val span = TrafficStopEvent.MAX_DURATION_SECONDS - TrafficStopEvent.MIN_DURATION_SECONDS + 1
                val durationSeconds = (TrafficStopEvent.MIN_DURATION_SECONDS + (durationDraw * span).toInt())
                    .coerceIn(TrafficStopEvent.MIN_DURATION_SECONDS, TrafficStopEvent.MAX_DURATION_SECONDS)
                result.add(
                    PlannedTrafficStop(
                        id = "traffic-p$phaseIndex-s$stopCounter",
                        distanceAlongPathMeters = candidateS,
                        durationSeconds = durationSeconds,
                    ),
                )
                lastAcceptedS = candidateS
                stopCounter++
            }
        }

        return result
    }
}
