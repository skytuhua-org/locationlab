package org.locationlab.androidemulator.simulation

import org.locationlab.androidemulator.domain.MotionProfile
import org.locationlab.androidemulator.domain.PlaybackRate
import org.locationlab.androidemulator.domain.Speed
import org.locationlab.androidemulator.domain.TrafficStopEvent
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class SpeedCeilingSpan(
    val startDistanceMeters: Double,
    val endDistanceMeters: Double,
    val knownSpeedLimitMps: Double,
) {
    init {
        require(startDistanceMeters.isFinite() && startDistanceMeters >= 0.0)
        require(endDistanceMeters.isFinite() && endDistanceMeters >= startDistanceMeters)
        require(knownSpeedLimitMps.isFinite() && knownSpeedLimitMps > 0.0)
    }
}

data class DynamicMotionSample(
    val executionTimeSeconds: Double,
    val distanceMeters: Double,
    val speedMps: Double,
    val longitudinalAccelerationMps2: Double,
    val isTrafficDwell: Boolean,
    val activeTrafficStopId: String? = null,
)

class DynamicPaceProfile internal constructor(
    val path: RoundedPath,
    val motionProfile: MotionProfile,
    val maxSpeedMps: Double,
    val requestedRate: PlaybackRate,
    val effectiveRateMultiplier: Double,
    val rateLimited: Boolean,
    val totalDurationSeconds: Double,
    val trafficStopEvents: List<TrafficStopEvent>,
    internal val times: DoubleArray,
    internal val distances: DoubleArray,
    internal val speeds: DoubleArray,
    internal val accelerations: DoubleArray,
    internal val dwellStopIds: Array<String?>,
) {
    fun sampleAtTime(executionTimeSeconds: Double): DynamicMotionSample {
        require(executionTimeSeconds.isFinite())
        if (times.isEmpty()) {
            return DynamicMotionSample(0.0, 0.0, 0.0, 0.0, false, null)
        }
        val t = executionTimeSeconds.coerceIn(0.0, totalDurationSeconds)
        if (t >= totalDurationSeconds) {
            return DynamicMotionSample(
                executionTimeSeconds = totalDurationSeconds,
                distanceMeters = path.totalLengthMeters,
                speedMps = speeds.last(),
                longitudinalAccelerationMps2 = 0.0,
                isTrafficDwell = false,
                activeTrafficStopId = null,
            )
        }

        var lo = 0
        var hi = times.lastIndex - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (times[mid] <= t) lo = mid else hi = mid - 1
        }
        val t0 = times[lo]
        val t1 = times[lo + 1]
        val dt = t1 - t0
        val frac = if (dt > 1e-12) ((t - t0) / dt).coerceIn(0.0, 1.0) else 0.0

        val dwellId = dwellStopIds[lo]
        if (dwellId != null) {
            return DynamicMotionSample(
                executionTimeSeconds = t,
                distanceMeters = distances[lo],
                speedMps = 0.0,
                longitudinalAccelerationMps2 = 0.0,
                isTrafficDwell = true,
                activeTrafficStopId = dwellId,
            )
        }

        val v0 = speeds[lo]
        val v1 = speeds[lo + 1]
        val a0 = accelerations[lo]
        val a1 = accelerations[lo + 1]
        val s = (distances[lo] + (distances[lo + 1] - distances[lo]) * frac).coerceIn(0.0, path.totalLengthMeters)
        val v = (v0 + (v1 - v0) * frac).coerceIn(0.0, maxSpeedMps)
        val a = a0 + (a1 - a0) * frac
        return DynamicMotionSample(
            executionTimeSeconds = t,
            distanceMeters = s,
            speedMps = v,
            longitudinalAccelerationMps2 = a,
            isTrafficDwell = false,
            activeTrafficStopId = null,
        )
    }

    fun remainingDurationSeconds(atExecutionTimeSeconds: Double): Double =
        (totalDurationSeconds - atExecutionTimeSeconds).coerceAtLeast(0.0)
}

object DynamicPacePlanner {
    private const val BASE_STRAIGHTAWAY_FRACTION = 0.85

    fun plan(
        path: RoundedPath,
        motionProfile: MotionProfile,
        maxSpeed: Speed = motionProfile.defaults.defaultMaxSpeed,
        seed: Long = 0L,
        phaseIndex: Int = 0,
        requestedRate: PlaybackRate = PlaybackRate.ONE_X,
        trafficStops: List<PlannedTrafficStop> = emptyList(),
        knownSpeedLimits: List<SpeedCeilingSpan> = emptyList(),
        initialSpeedMps: Double = 0.0,
        terminalSpeedMps: Double = 0.0,
    ): DynamicPaceProfile {
        require(motionProfile.isMoving) { "DynamicPacePlanner requires a moving MotionProfile." }
        motionProfile.validateMaxSpeed(maxSpeed)
        require(initialSpeedMps.isFinite() && initialSpeedMps >= 0.0)
        require(terminalSpeedMps.isFinite() && terminalSpeedMps >= 0.0)

        val vMax = maxSpeed.metersPerSecond
        val defaults = motionProfile.defaults
        val aMax = defaults.longitudinalAccelerationLimitMps2
        val bMax = defaults.brakingLimitMps2
        val aLatMax = defaults.lateralAccelerationLimitMps2
        val jMax = defaults.jerkLimitMps3

        if (path.totalLengthMeters <= 1e-6) {
            return DynamicPaceProfile(
                path = path,
                motionProfile = motionProfile,
                maxSpeedMps = vMax,
                requestedRate = requestedRate,
                effectiveRateMultiplier = 1.0,
                rateLimited = false,
                totalDurationSeconds = 0.0,
                trafficStopEvents = emptyList(),
                times = doubleArrayOf(0.0),
                distances = doubleArrayOf(0.0),
                speeds = doubleArrayOf(0.0),
                accelerations = doubleArrayOf(0.0),
                dwellStopIds = arrayOf(null),
            )
        }

        val profile = integrateForRate(
            path = path,
            motionProfile = motionProfile,
            vMax = vMax,
            aMax = aMax,
            bMax = bMax,
            aLatMax = aLatMax,
            jMax = jMax,
            seed = seed,
            phaseIndex = phaseIndex,
            requestedRate = requestedRate,
            trafficStops = trafficStops,
            knownSpeedLimits = knownSpeedLimits,
            initialSpeedMps = min(initialSpeedMps, vMax),
            terminalSpeedMps = min(terminalSpeedMps, vMax),
        )

        if (requestedRate == PlaybackRate.ONE_X) {
            return profile
        }

        val reference1x = integrateForRate(
            path = path,
            motionProfile = motionProfile,
            vMax = vMax,
            aMax = aMax,
            bMax = bMax,
            aLatMax = aLatMax,
            jMax = jMax,
            seed = seed,
            phaseIndex = phaseIndex,
            requestedRate = PlaybackRate.ONE_X,
            trafficStops = trafficStops,
            knownSpeedLimits = knownSpeedLimits,
            initialSpeedMps = min(initialSpeedMps, vMax),
            terminalSpeedMps = min(terminalSpeedMps, vMax),
        )

        val effectiveRate = if (profile.totalDurationSeconds > 1e-6) {
            (reference1x.totalDurationSeconds / profile.totalDurationSeconds).coerceIn(0.0, 4.0)
        } else {
            1.0
        }
        val rateLimited = requestedRate.multiplier > 1.0 &&
            effectiveRate < requestedRate.multiplier - 0.05

        return DynamicPaceProfile(
            path = path,
            motionProfile = motionProfile,
            maxSpeedMps = vMax,
            requestedRate = requestedRate,
            effectiveRateMultiplier = effectiveRate,
            rateLimited = rateLimited,
            totalDurationSeconds = profile.totalDurationSeconds,
            trafficStopEvents = profile.trafficStopEvents,
            times = profile.times,
            distances = profile.distances,
            speeds = profile.speeds,
            accelerations = profile.accelerations,
            dwellStopIds = profile.dwellStopIds,
        )
    }

    private fun integrateForRate(
        path: RoundedPath,
        motionProfile: MotionProfile,
        vMax: Double,
        aMax: Double,
        bMax: Double,
        aLatMax: Double,
        jMax: Double,
        seed: Long,
        phaseIndex: Int,
        requestedRate: PlaybackRate,
        trafficStops: List<PlannedTrafficStop>,
        knownSpeedLimits: List<SpeedCeilingSpan>,
        initialSpeedMps: Double,
        terminalSpeedMps: Double,
    ): DynamicPaceProfile {
        val totalLen = path.totalLengthMeters
        val gridCount = max(20, min(4000, (totalLen / 1.5).toInt()))
        val ds = totalLen / gridCount
        val vEnv = DoubleArray(gridCount + 1)

        // Step 1: Spatial speed ceiling from maxSpeed, straightaway target + seeded uplift, curvature, hairpins, and stops.
        val sortedStops = trafficStops.sortedBy { it.distanceAlongPathMeters }
        val stopGridIndices = sortedStops.associateBy { stop ->
            (stop.distanceAlongPathMeters / ds).toInt().coerceIn(1, gridCount - 1)
        }

        for (i in 0..gridCount) {
            val s = i * ds
            var ceiling = vMax
            for (span in knownSpeedLimits) {
                if (s >= span.startDistanceMeters && s <= span.endDistanceMeters) {
                    ceiling = min(ceiling, span.knownSpeedLimitMps)
                }
            }

            // Smooth seeded straightaway uplift in [0, 1] every ~150 m, never exceeding ceiling.
            val bucket = (s / 150.0).toLong()
            val uplift = SeededNoise.uniform01(
                seed = seed,
                stream = NoiseStream.PACE_UPLIFT,
                index = phaseIndex.toLong() * 100_000L + bucket,
            )
            val base1x = ceiling * (BASE_STRAIGHTAWAY_FRACTION + (1.0 - BASE_STRAIGHTAWAY_FRACTION) * uplift)
            var target = min(ceiling, base1x * requestedRate.multiplier)

            val sample = path.sampleAtDistance(s)
            val absKappa = abs(sample.curvaturePerMeter)
            if (absKappa > 1e-6) {
                // Slightly conservative curvature cap (0.98) so time-integration never breaches a_lat_max.
                val vLat = sqrt((aLatMax * 0.98) / absKappa)
                target = min(target, vLat)
            }
            if (sample.isHairpinApex) {
                target = min(target, 0.5)
            }
            vEnv[i] = target.coerceIn(0.0, vMax)
        }

        // Enforce stop points and boundary speeds.
        vEnv[0] = min(vEnv[0], initialSpeedMps)
        vEnv[gridCount] = min(vEnv[gridCount], terminalSpeedMps)
        for (stopIdx in stopGridIndices.keys) {
            vEnv[stopIdx] = 0.0
        }

        // Step 2: Forward pass (acceleration limit).
        for (i in 0 until gridCount) {
            val vNextMax = sqrt(vEnv[i] * vEnv[i] + 2.0 * aMax * ds)
            if (vEnv[i + 1] > vNextMax) vEnv[i + 1] = vNextMax
        }

        // Step 3: Backward pass (braking limit — conservative 0.70*bMax leaves margin for jerk ramp-in/out).
        val bPlan = bMax * 0.70
        for (i in gridCount downTo 1) {
            val vPrevMax = sqrt(vEnv[i] * vEnv[i] + 2.0 * bPlan * ds)
            if (vEnv[i - 1] > vPrevMax) vEnv[i - 1] = vPrevMax
        }

        // Step 4: Jerk-limited forward time integration between stops and to destination.
        val timesList = ArrayList<Double>(gridCount * 2)
        val distList = ArrayList<Double>(gridCount * 2)
        val speedList = ArrayList<Double>(gridCount * 2)
        val accList = ArrayList<Double>(gridCount * 2)
        val dwellList = ArrayList<String?>(gridCount * 2)
        val stopEvents = mutableListOf<TrafficStopEvent>()

        var t = 0.0
        var s = 0.0
        var v = vEnv[0]
        var a = 0.0
        val dt = 0.05
        var nextStopPtr = 0

        timesList.add(t)
        distList.add(s)
        speedList.add(v)
        accList.add(a)
        dwellList.add(null)

        fun lookupEnv(pos: Double): Double {
            val idxF = (pos / ds).coerceIn(0.0, gridCount.toDouble())
            val i0 = idxF.toInt().coerceIn(0, gridCount - 1)
            val f = idxF - i0
            return vEnv[i0] + (vEnv[i0 + 1] - vEnv[i0]) * f
        }

        val maxSteps = 2_000_000
        var steps = 0
        while (s < totalLen - 1e-4 && steps < maxSteps) {
            steps++
            val nextStop = sortedStops.getOrNull(nextStopPtr)
            val targetDist = nextStop?.distanceAlongPathMeters ?: totalLen
            val targetEndSpeed = if (nextStop != null) 0.0 else terminalSpeedMps
            val distToTarget = (targetDist - s).coerceAtLeast(0.0)

            // Lookahead speed ceiling from spatial envelope (accounting for jerk ramp-in braking distance).
            val vEnvNow = lookupEnv(s)
            val jerkLookahead = max(ds, v * (bMax / jMax) * 0.6)
            val vEnvAhead = lookupEnv(min(totalLen, s + jerkLookahead))
            val envLimit = if (v < 0.1 && vEnvNow < 0.1) vEnvAhead else min(vEnvNow, vEnvAhead)
            val vBrakeCap = sqrt(max(0.0, targetEndSpeed * targetEndSpeed + 2.0 * bPlan * distToTarget))
            val vDesired = min(envLimit, vBrakeCap).coerceIn(0.0, vMax)

            // Jerk-limited velocity tracking: begin ramping acceleration back toward 0 when the
            // remaining ramp-out velocity delta a^2 / (2 * jMax) reaches vDesired, preventing
            // abrupt acceleration snaps at vMax or stops.
            val dvRamp = (a * a) / (2.0 * jMax)
            val aDesired = when {
                a > 0.0 && v + dvRamp >= vDesired -> 0.0
                a < 0.0 && v - dvRamp <= vDesired -> 0.0
                else -> ((vDesired - v) / dt).coerceIn(-bMax, aMax)
            }
            val maxDa = jMax * dt
            a = (a + (aDesired - a).coerceIn(-maxDa, maxDa)).coerceIn(-bMax, aMax)

            var vNext = (v + a * dt).coerceIn(0.0, vMax)

            // Ensure minimum crawl progress when accelerating from rest toward a non-zero target.
            var stepDs = 0.5 * (v + vNext) * dt
            if (v == 0.0 && vNext == 0.0 && distToTarget > 1e-3 && vDesired > 1e-4) {
                a = min(aMax, jMax * dt)
                vNext = a * dt
                stepDs = 0.5 * vNext * dt
            } else if (v == 0.0 && vNext == 0.0 && abs(a) <= 1e-4 && vDesired <= 1e-4 && distToTarget > 0.0) {
                stepDs = distToTarget
            }

            if (stepDs >= distToTarget) {
                // Arrive cleanly at targetDist (either traffic stop or path end).
                val arrivalDt = if (v + targetEndSpeed > 1e-4) {
                    (2.0 * distToTarget / (v + targetEndSpeed)).coerceIn(1e-4, dt)
                } else {
                    dt
                }
                t += arrivalDt
                s = targetDist
                v = targetEndSpeed
                a = 0.0

                timesList.add(t)
                distList.add(s)
                speedList.add(v)
                accList.add(a)
                dwellList.add(null)

                if (nextStop != null) {
                    // Emit exact fixed wall-clock red-light dwell of durationSeconds.
                    stopEvents.add(
                        TrafficStopEvent(
                            id = nextStop.id,
                            phaseIndex = phaseIndex,
                            distanceAlongPhaseMeters = s,
                            startExecutionSeconds = t,
                            durationSeconds = nextStop.durationSeconds,
                        ),
                    )
                    // Mark the previous sample as starting the dwell interval.
                    dwellList[dwellList.lastIndex] = nextStop.id
                    t += nextStop.durationSeconds.toDouble()
                    timesList.add(t)
                    distList.add(s)
                    speedList.add(0.0)
                    accList.add(0.0)
                    dwellList.add(null)
                    nextStopPtr++
                }
            } else {
                t += dt
                s += stepDs
                v = vNext
                timesList.add(t)
                distList.add(s)
                speedList.add(v)
                accList.add(a)
                dwellList.add(null)
            }
        }

        return DynamicPaceProfile(
            path = path,
            motionProfile = motionProfile,
            maxSpeedMps = vMax,
            requestedRate = requestedRate,
            effectiveRateMultiplier = requestedRate.multiplier,
            rateLimited = false,
            totalDurationSeconds = t,
            trafficStopEvents = stopEvents.toList(),
            times = timesList.toDoubleArray(),
            distances = distList.toDoubleArray(),
            speeds = speedList.toDoubleArray(),
            accelerations = accList.toDoubleArray(),
            dwellStopIds = dwellList.toTypedArray(),
        )
    }
}
