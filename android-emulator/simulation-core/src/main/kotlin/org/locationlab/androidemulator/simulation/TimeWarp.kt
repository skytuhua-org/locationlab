package org.locationlab.androidemulator.simulation

import org.locationlab.androidemulator.domain.PlaybackRate
import org.locationlab.androidemulator.domain.Vec3
import kotlin.math.abs

data class TimeWarpState(
    val executionTimeSeconds: Double,
    val sourceTimeSeconds: Double,
    val rate: Double,
    val rateDerivativePerSec: Double,
    val isPaused: Boolean,
)

data class WarpedKinematics(
    val sourceSample: RecordedKinematicsSample,
    val warpState: TimeWarpState,
    val velocityEnuMps: Vec3,
    val accelerationEnuMps2: Vec3,
    val speedMps: Double,
    val courseRateRadPerSec: Double,
)

sealed interface RateChangeValidation {
    data object Accepted : RateChangeValidation
    data class Rejected(val reason: String) : RateChangeValidation
}

/**
 * Piecewise execution-time to source-time mapping for Recorded GPX replay.
 * Implements:
 *   d(tau)/dt = r(t)
 *   v_actual  = r * v_rec
 *   a_actual  = r^2 * a_rec + r_dot * v_rec
 *   omega_act = r * omega_rec
 * with smooth C¹ cubic Hermite slew transitions (nominally 1.0 s) and pause/resume support
 * that never skips source time.
 */
class RecordedTimeWarp private constructor(
    val totalSourceDurationSeconds: Double,
    private val segments: List<WarpSegment>,
) {
    private sealed interface WarpSegment {
        val tStart: Double
        val tEnd: Double // Double.POSITIVE_INFINITY for open-ended constant/pause tail
        val tauStart: Double
        val tauEnd: Double

        fun eval(t: Double): TimeWarpState
    }

    private data class ConstantRateSegment(
        override val tStart: Double,
        override val tEnd: Double,
        override val tauStart: Double,
        val rate: Double,
        val isPaused: Boolean,
    ) : WarpSegment {
        override val tauEnd: Double =
            if (tEnd.isInfinite()) Double.POSITIVE_INFINITY else tauStart + rate * (tEnd - tStart)

        override fun eval(t: Double): TimeWarpState {
            val dt = (t - tStart).coerceAtLeast(0.0)
            return TimeWarpState(
                executionTimeSeconds = t,
                sourceTimeSeconds = tauStart + rate * dt,
                rate = rate,
                rateDerivativePerSec = 0.0,
                isPaused = isPaused,
            )
        }
    }

    /**
     * Smooth C¹ cubic Hermite slew r(u) = r0 + (r1 - r0) * (3u^2 - 2u^3), u = (t - tStart) / duration.
     * Exact integral: tau(u) = tauStart + duration * (r0 * u + (r1 - r0) * (u^3 - 0.5 * u^4)).
     */
    private data class SlewSegment(
        override val tStart: Double,
        val duration: Double,
        override val tauStart: Double,
        val r0: Double,
        val r1: Double,
    ) : WarpSegment {
        override val tEnd: Double = tStart + duration
        override val tauEnd: Double = tauStart + duration * 0.5 * (r0 + r1)

        override fun eval(t: Double): TimeWarpState {
            val u = ((t - tStart) / duration).coerceIn(0.0, 1.0)
            val u2 = u * u
            val u3 = u2 * u
            val u4 = u3 * u
            val dr = r1 - r0
            val r = r0 + dr * (3.0 * u2 - 2.0 * u3)
            val rDot = dr * (6.0 * u - 6.0 * u2) / duration
            val tau = tauStart + duration * (r0 * u + dr * (u3 - 0.5 * u4))
            return TimeWarpState(
                executionTimeSeconds = t,
                sourceTimeSeconds = tau,
                rate = r,
                rateDerivativePerSec = rDot,
                isPaused = false,
            )
        }
    }

    fun evaluate(executionTimeSeconds: Double): TimeWarpState {
        require(executionTimeSeconds.isFinite() && executionTimeSeconds >= 0.0)
        val seg = segments.lastOrNull { executionTimeSeconds >= it.tStart } ?: segments.first()
        val raw = seg.eval(executionTimeSeconds)
        return if (raw.sourceTimeSeconds >= totalSourceDurationSeconds) {
            raw.copy(
                sourceTimeSeconds = totalSourceDurationSeconds,
                rate = 0.0,
                rateDerivativePerSec = 0.0,
            )
        } else {
            raw
        }
    }

    fun warpSample(fit: RecordedFitResult, executionTimeSeconds: Double): WarpedKinematics {
        val state = evaluate(executionTimeSeconds)
        val rec = fit.sampleAtSourceTime(state.sourceTimeSeconds)
        if (state.isPaused || state.sourceTimeSeconds >= totalSourceDurationSeconds || rec.isDwell) {
            return WarpedKinematics(
                sourceSample = rec,
                warpState = state,
                velocityEnuMps = Vec3.ZERO,
                accelerationEnuMps2 = Vec3.ZERO,
                speedMps = 0.0,
                courseRateRadPerSec = 0.0,
            )
        }
        val r = state.rate
        val rDot = state.rateDerivativePerSec
        val vActual = rec.velocityEnuMps * r
        val aActual = rec.accelerationEnuMps2 * (r * r) + rec.velocityEnuMps * rDot
        return WarpedKinematics(
            sourceSample = rec,
            warpState = state,
            velocityEnuMps = vActual,
            accelerationEnuMps2 = aActual,
            speedMps = rec.speedMps * r,
            courseRateRadPerSec = rec.courseRateRadPerSec * r,
        )
    }

    fun withRateChange(
        atExecutionTimeSeconds: Double,
        newRate: PlaybackRate,
        slewDurationSeconds: Double = DEFAULT_SLEW_SECONDS,
    ): RecordedTimeWarp {
        require(atExecutionTimeSeconds.isFinite() && atExecutionTimeSeconds >= 0.0)
        require(slewDurationSeconds.isFinite() && slewDurationSeconds >= 0.0)
        val state = evaluate(atExecutionTimeSeconds)
        val truncated = truncateAt(atExecutionTimeSeconds)
        val targetR = newRate.multiplier
        if (slewDurationSeconds <= 1e-6 || abs(state.rate - targetR) <= 1e-9) {
            truncated.add(
                ConstantRateSegment(
                    tStart = atExecutionTimeSeconds,
                    tEnd = Double.POSITIVE_INFINITY,
                    tauStart = state.sourceTimeSeconds,
                    rate = targetR,
                    isPaused = false,
                ),
            )
        } else {
            val slew = SlewSegment(
                tStart = atExecutionTimeSeconds,
                duration = slewDurationSeconds,
                tauStart = state.sourceTimeSeconds,
                r0 = state.rate,
                r1 = targetR,
            )
            truncated.add(slew)
            truncated.add(
                ConstantRateSegment(
                    tStart = slew.tEnd,
                    tEnd = Double.POSITIVE_INFINITY,
                    tauStart = slew.tauEnd,
                    rate = targetR,
                    isPaused = false,
                ),
            )
        }
        return RecordedTimeWarp(totalSourceDurationSeconds, truncated)
    }

    fun withPause(atExecutionTimeSeconds: Double): RecordedTimeWarp {
        require(atExecutionTimeSeconds.isFinite() && atExecutionTimeSeconds >= 0.0)
        val state = evaluate(atExecutionTimeSeconds)
        val truncated = truncateAt(atExecutionTimeSeconds)
        truncated.add(
            ConstantRateSegment(
                tStart = atExecutionTimeSeconds,
                tEnd = Double.POSITIVE_INFINITY,
                tauStart = state.sourceTimeSeconds,
                rate = 0.0,
                isPaused = true,
            ),
        )
        return RecordedTimeWarp(totalSourceDurationSeconds, truncated)
    }

    fun withResume(
        atExecutionTimeSeconds: Double,
        targetRate: PlaybackRate,
        rampDurationSeconds: Double = DEFAULT_SLEW_SECONDS,
    ): RecordedTimeWarp = withRateChange(atExecutionTimeSeconds, targetRate, rampDurationSeconds)

    /**
     * Exact remaining execution time until source time reaches [totalSourceDurationSeconds].
     * Returns null if currently paused with no future resume scheduled.
     */
    fun remainingExecutionSeconds(atExecutionTimeSeconds: Double): Double? {
        val state = evaluate(atExecutionTimeSeconds)
        if (state.sourceTimeSeconds >= totalSourceDurationSeconds) return 0.0
        if (state.isPaused) return null

        var t = atExecutionTimeSeconds
        for (seg in segments) {
            if (seg.tEnd <= t) continue
            val segStart = maxOf(seg.tStart, t)
            val tauAtSegStart = seg.eval(segStart).sourceTimeSeconds
            if (tauAtSegStart >= totalSourceDurationSeconds) return (segStart - atExecutionTimeSeconds).coerceAtLeast(0.0)

            if (seg.tauEnd >= totalSourceDurationSeconds) {
                return when (seg) {
                    is ConstantRateSegment -> {
                        if (seg.rate <= 1e-12) return null
                        val remainingTau = totalSourceDurationSeconds - tauAtSegStart
                        (segStart + remainingTau / seg.rate - atExecutionTimeSeconds).coerceAtLeast(0.0)
                    }

                    is SlewSegment -> {
                        // Binary search within monotonic slew segment for exact finish time.
                        var lo = segStart
                        var hi = seg.tEnd
                        for (iter in 0 until 50) {
                            val mid = 0.5 * (lo + hi)
                            if (seg.eval(mid).sourceTimeSeconds < totalSourceDurationSeconds) lo = mid else hi = mid
                        }
                        (0.5 * (lo + hi) - atExecutionTimeSeconds).coerceAtLeast(0.0)
                    }
                }
            }
            t = seg.tEnd
        }
        return null
    }

    private fun truncateAt(tCut: Double): MutableList<WarpSegment> {
        val kept = mutableListOf<WarpSegment>()
        for (seg in segments) {
            if (seg.tEnd <= tCut) {
                kept.add(seg)
            } else if (seg.tStart < tCut) {
                when (seg) {
                    is ConstantRateSegment -> kept.add(seg.copy(tEnd = tCut))
                    is SlewSegment -> {
                        // Replace partial slew with exact sub-slew up to tCut.
                        val stateAtCut = seg.eval(tCut)
                        kept.add(
                            SlewSegment(
                                tStart = seg.tStart,
                                duration = tCut - seg.tStart,
                                tauStart = seg.tauStart,
                                r0 = seg.r0,
                                r1 = stateAtCut.rate,
                            ),
                        )
                    }
                }
                break
            } else {
                break
            }
        }
        return kept
    }

    companion object {
        const val DEFAULT_SLEW_SECONDS = 1.0

        fun constant(
            totalSourceDurationSeconds: Double,
            rate: PlaybackRate = PlaybackRate.ONE_X,
        ): RecordedTimeWarp {
            require(totalSourceDurationSeconds.isFinite() && totalSourceDurationSeconds >= 0.0)
            return RecordedTimeWarp(
                totalSourceDurationSeconds = totalSourceDurationSeconds,
                segments = listOf(
                    ConstantRateSegment(
                        tStart = 0.0,
                        tEnd = Double.POSITIVE_INFINITY,
                        tauStart = 0.0,
                        rate = rate.multiplier,
                        isPaused = false,
                    ),
                ),
            )
        }

        /**
         * Validates whether a sensor-enabled Recorded trace can safely run at [proposedRate]
         * without exceeding supported physical sensor ranges.
         */
        fun validateForSensorRange(
            fit: RecordedFitResult,
            proposedRate: PlaybackRate,
            maxAccelerationMps2: Double = RecordedPathFitter.DEFAULT_MAX_SUPPORTED_ACCELERATION_MPS2,
            maxCourseRateRadPerSec: Double = RecordedPathFitter.DEFAULT_MAX_SUPPORTED_COURSE_RATE_RAD_PER_SEC,
        ): RateChangeValidation {
            if (fit !is RecordedFitResult.Differentiable) {
                return RateChangeValidation.Rejected("Trace does not support synthetic sensors.")
            }
            val r = proposedRate.multiplier
            val scaledAcc = r * r * fit.peakAccelerationMps2
            if (scaledAcc > maxAccelerationMps2) {
                return RateChangeValidation.Rejected(
                    "Rate ${r}x scales peak acceleration to ${"%.2f".format(scaledAcc)} m/s² (limit $maxAccelerationMps2 m/s²).",
                )
            }
            val scaledOmega = r * fit.peakCourseRateRadPerSec
            if (scaledOmega > maxCourseRateRadPerSec) {
                return RateChangeValidation.Rejected(
                    "Rate ${r}x scales peak angular rate to ${"%.2f".format(scaledOmega)} rad/s (limit $maxCourseRateRadPerSec rad/s).",
                )
            }
            return RateChangeValidation.Accepted
        }
    }
}
