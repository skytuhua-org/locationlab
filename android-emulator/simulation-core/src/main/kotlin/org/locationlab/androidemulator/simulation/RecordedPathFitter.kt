package org.locationlab.androidemulator.simulation

import org.locationlab.androidemulator.domain.CoordinateProvenance
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.Vec3
import org.locationlab.androidemulator.gpx.DwellInterval
import org.locationlab.androidemulator.gpx.RecordedTimingResult
import org.locationlab.androidemulator.gpx.TimedKnot
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign

data class RecordedKinematicsSample(
    val sourceTimeSeconds: Double,
    val coordinate: GeoCoordinate,
    val enuMeters: Vec3,
    val velocityEnuMps: Vec3,
    val accelerationEnuMps2: Vec3,
    val speedMps: Double,
    val courseRadians: Double,
    val courseRateRadPerSec: Double,
    val curvaturePerMeter: Double,
    val isDwell: Boolean,
)

enum class RecordedFitFailureReason {
    DEPARTURE_EXCEEDS_TOLERANCE,
    ACCELERATION_EXCEEDS_SENSOR_RANGE,
    ANGULAR_RATE_EXCEEDS_SENSOR_RANGE,
}

sealed interface RecordedFitResult {
    val durationSeconds: Double
    val knots: List<TimedKnot>
    val dwellIntervals: List<DwellInterval>
    val sensorsSupported: Boolean

    fun sampleAtSourceTime(sourceTimeSeconds: Double): RecordedKinematicsSample

    data class Differentiable(
        override val durationSeconds: Double,
        override val knots: List<TimedKnot>,
        override val dwellIntervals: List<DwellInterval>,
        val maxObservedDepartureMeters: Double,
        val peakAccelerationMps2: Double,
        val peakCourseRateRadPerSec: Double,
        private val frame: LocalTangentFrame,
        private val knotEnu: List<Vec3>,
        private val knotVel: List<Vec3>,
        private val fallbackCourse: Double,
    ) : RecordedFitResult {
        override val sensorsSupported: Boolean = true

        override fun sampleAtSourceTime(sourceTimeSeconds: Double): RecordedKinematicsSample {
            require(sourceTimeSeconds.isFinite())
            val tau = sourceTimeSeconds.coerceIn(0.0, durationSeconds)
            if (knots.size == 1) {
                return RecordedKinematicsSample(
                    sourceTimeSeconds = 0.0,
                    coordinate = knots[0].coordinate,
                    enuMeters = knotEnu[0],
                    velocityEnuMps = Vec3.ZERO,
                    accelerationEnuMps2 = Vec3.ZERO,
                    speedMps = 0.0,
                    courseRadians = fallbackCourse,
                    courseRateRadPerSec = 0.0,
                    curvaturePerMeter = 0.0,
                    isDwell = true,
                )
            }

            val idx = findIntervalIndex(knots, tau)
            val t0 = knots[idx].sourceTimeSeconds
            val t1 = knots[idx + 1].sourceTimeSeconds
            val dt = t1 - t0
            val p0 = knotEnu[idx]
            val p1 = knotEnu[idx + 1]
            val v0 = knotVel[idx]
            val v1 = knotVel[idx + 1]

            // Exact knot hit: return exact source coordinate to preserve knot fidelity.
            if (abs(tau - t0) <= 1e-12) {
                return sampleHermiteAt(idx, 0.0, dt, p0, p1, v0, v1, exactCoordinate = knots[idx].coordinate)
            }
            if (abs(tau - t1) <= 1e-12) {
                return sampleHermiteAt(idx, 1.0, dt, p0, p1, v0, v1, exactCoordinate = knots[idx + 1].coordinate)
            }

            val u = ((tau - t0) / dt).coerceIn(0.0, 1.0)
            return sampleHermiteAt(idx, u, dt, p0, p1, v0, v1, exactCoordinate = null)
        }

        private fun sampleHermiteAt(
            idx: Int,
            u: Double,
            dt: Double,
            p0: Vec3,
            p1: Vec3,
            v0: Vec3,
            v1: Vec3,
            exactCoordinate: GeoCoordinate?,
        ): RecordedKinematicsSample {
            val segDisp = hypot(p1.x - p0.x, p1.y - p0.y)
            val isDwell = segDisp < 1e-6 && v0.norm < 1e-9 && v1.norm < 1e-9
            if (isDwell) {
                val course = resolveStableCourse(idx)
                return RecordedKinematicsSample(
                    sourceTimeSeconds = knots[idx].sourceTimeSeconds + u * dt,
                    coordinate = exactCoordinate ?: knots[idx].coordinate,
                    enuMeters = p0,
                    velocityEnuMps = Vec3.ZERO,
                    accelerationEnuMps2 = Vec3.ZERO,
                    speedMps = 0.0,
                    courseRadians = course,
                    courseRateRadPerSec = 0.0,
                    curvaturePerMeter = 0.0,
                    isDwell = true,
                )
            }

            val u2 = u * u
            val u3 = u2 * u
            val h00 = 2.0 * u3 - 3.0 * u2 + 1.0
            val h10 = u3 - 2.0 * u2 + u
            val h01 = -2.0 * u3 + 3.0 * u2
            val h11 = u3 - u2

            val pos = Vec3(
                h00 * p0.x + h10 * dt * v0.x + h01 * p1.x + h11 * dt * v1.x,
                h00 * p0.y + h10 * dt * v0.y + h01 * p1.y + h11 * dt * v1.y,
                h00 * p0.z + h10 * dt * v0.z + h01 * p1.z + h11 * dt * v1.z,
            )

            val dh00 = (6.0 * u2 - 6.0 * u) / dt
            val dh10 = 3.0 * u2 - 4.0 * u + 1.0
            val dh01 = (-6.0 * u2 + 6.0 * u) / dt
            val dh11 = 3.0 * u2 - 2.0 * u

            val vel = Vec3(
                dh00 * p0.x + dh10 * v0.x + dh01 * p1.x + dh11 * v1.x,
                dh00 * p0.y + dh10 * v0.y + dh01 * p1.y + dh11 * v1.y,
                dh00 * p0.z + dh10 * v0.z + dh01 * p1.z + dh11 * v1.z,
            )

            val dt2 = dt * dt
            val d2h00 = (12.0 * u - 6.0) / dt2
            val d2h10 = (6.0 * u - 4.0) / dt
            val d2h01 = (-12.0 * u + 6.0) / dt2
            val d2h11 = (6.0 * u - 2.0) / dt

            val acc = Vec3(
                d2h00 * p0.x + d2h10 * v0.x + d2h01 * p1.x + d2h11 * v1.x,
                d2h00 * p0.y + d2h10 * v0.y + d2h01 * p1.y + d2h11 * v1.y,
                0.0, // Flat-road v1 vertical model unless elevation profile is enabled.
            )

            val speedSq = vel.x * vel.x + vel.y * vel.y
            val speed = kotlin.math.sqrt(speedSq)
            val course = if (speed > 1e-4) {
                Geodesy.normalizeCourseRadians(atan2(vel.x, vel.y))
            } else {
                resolveStableCourse(idx)
            }
            // psi = atan2(vx, vy) -> d(psi)/dt = (vy * ax - vx * ay) / (vx^2 + vy^2)
            val courseRate = if (speed > 1e-3) {
                (vel.y * acc.x - vel.x * acc.y) / speedSq
            } else {
                0.0
            }
            val curvature = if (speed > 1e-3) courseRate / speed else 0.0

            val coord = exactCoordinate ?: frame.toGeoCoordinate(
                enu = pos,
                preserveAltitude = knots[idx].elevationMeters != null,
                provenance = CoordinateProvenance.SIMULATED,
            )

            return RecordedKinematicsSample(
                sourceTimeSeconds = knots[idx].sourceTimeSeconds + u * dt,
                coordinate = coord,
                enuMeters = pos,
                velocityEnuMps = Vec3(vel.x, vel.y, 0.0),
                accelerationEnuMps2 = acc,
                speedMps = speed,
                courseRadians = course,
                courseRateRadPerSec = courseRate,
                curvaturePerMeter = curvature,
                isDwell = false,
            )
        }

        private fun resolveStableCourse(idx: Int): Double {
            for (k in idx downTo 0) {
                val dx = knotEnu[k + 1].x - knotEnu[k].x
                val dy = knotEnu[k + 1].y - knotEnu[k].y
                if (hypot(dx, dy) > 1e-4) return Geodesy.normalizeCourseRadians(atan2(dx, dy))
            }
            for (k in idx until knots.lastIndex) {
                val dx = knotEnu[k + 1].x - knotEnu[k].x
                val dy = knotEnu[k + 1].y - knotEnu[k].y
                if (hypot(dx, dy) > 1e-4) return Geodesy.normalizeCourseRadians(atan2(dx, dy))
            }
            return fallbackCourse
        }
    }

    /**
     * Exact location replay remains available when a differentiable sensor-coherent fit cannot
     * satisfy departure or sensor-range tolerances; synthetic sensors are disabled for this trace.
     */
    data class LocationOnlyFallback(
        val reason: RecordedFitFailureReason,
        val message: String,
        override val durationSeconds: Double,
        override val knots: List<TimedKnot>,
        override val dwellIntervals: List<DwellInterval>,
        val maxObservedDepartureMeters: Double,
        private val frame: LocalTangentFrame,
        private val knotEnu: List<Vec3>,
    ) : RecordedFitResult {
        override val sensorsSupported: Boolean = false

        override fun sampleAtSourceTime(sourceTimeSeconds: Double): RecordedKinematicsSample {
            require(sourceTimeSeconds.isFinite())
            val tau = sourceTimeSeconds.coerceIn(0.0, durationSeconds)
            if (knots.size == 1) {
                return RecordedKinematicsSample(
                    sourceTimeSeconds = 0.0,
                    coordinate = knots[0].coordinate,
                    enuMeters = knotEnu[0],
                    velocityEnuMps = Vec3.ZERO,
                    accelerationEnuMps2 = Vec3.ZERO,
                    speedMps = 0.0,
                    courseRadians = 0.0,
                    courseRateRadPerSec = 0.0,
                    curvaturePerMeter = 0.0,
                    isDwell = true,
                )
            }
            val idx = findIntervalIndex(knots, tau)
            val t0 = knots[idx].sourceTimeSeconds
            val t1 = knots[idx + 1].sourceTimeSeconds
            val dt = t1 - t0
            val u = ((tau - t0) / dt).coerceIn(0.0, 1.0)
            val p0 = knotEnu[idx]
            val p1 = knotEnu[idx + 1]
            val dx = p1.x - p0.x
            val dy = p1.y - p0.y
            val dist = hypot(dx, dy)
            val pos = Vec3(p0.x + dx * u, p0.y + dy * u, p0.z + (p1.z - p0.z) * u)
            val speed = dist / dt
            val vel = if (dist > 1e-6) Vec3(dx / dt, dy / dt, 0.0) else Vec3.ZERO
            val course = if (dist > 1e-6) Geodesy.normalizeCourseRadians(atan2(dx, dy)) else 0.0
            val coord = when {
                abs(tau - t0) <= 1e-12 -> knots[idx].coordinate
                abs(tau - t1) <= 1e-12 -> knots[idx + 1].coordinate
                else -> frame.toGeoCoordinate(pos, preserveAltitude = knots[idx].elevationMeters != null)
            }
            return RecordedKinematicsSample(
                sourceTimeSeconds = tau,
                coordinate = coord,
                enuMeters = pos,
                velocityEnuMps = vel,
                accelerationEnuMps2 = Vec3.ZERO,
                speedMps = speed,
                courseRadians = course,
                courseRateRadPerSec = 0.0,
                curvaturePerMeter = 0.0,
                isDwell = dist < 1e-6,
            )
        }
    }
}

object RecordedPathFitter {
    const val DEFAULT_MAX_DEPARTURE_METERS = 2.0
    const val DEFAULT_MAX_SUPPORTED_ACCELERATION_MPS2 = 40.0
    const val DEFAULT_MAX_SUPPORTED_COURSE_RATE_RAD_PER_SEC = 15.0

    fun fit(
        validated: RecordedTimingResult.Valid,
        maxDepartureMeters: Double = DEFAULT_MAX_DEPARTURE_METERS,
        maxSupportedAccelerationMps2: Double = DEFAULT_MAX_SUPPORTED_ACCELERATION_MPS2,
        maxSupportedCourseRateRadPerSec: Double = DEFAULT_MAX_SUPPORTED_COURSE_RATE_RAD_PER_SEC,
    ): RecordedFitResult {
        require(maxDepartureMeters.isFinite() && maxDepartureMeters > 0.0)
        require(maxSupportedAccelerationMps2.isFinite() && maxSupportedAccelerationMps2 > 0.0)
        require(maxSupportedCourseRateRadPerSec.isFinite() && maxSupportedCourseRateRadPerSec > 0.0)

        val knots = validated.knots
        require(knots.isNotEmpty())
        val frame = LocalTangentFrame(knots.first().coordinate)
        val knotEnu = knots.map { frame.toEnu(it.coordinate) }
        val n = knots.size

        if (n == 1) {
            return RecordedFitResult.Differentiable(
                durationSeconds = 0.0,
                knots = knots,
                dwellIntervals = validated.dwellIntervals,
                maxObservedDepartureMeters = 0.0,
                peakAccelerationMps2 = 0.0,
                peakCourseRateRadPerSec = 0.0,
                frame = frame,
                knotEnu = knotEnu,
                knotVel = listOf(Vec3.ZERO),
                fallbackCourse = 0.0,
            )
        }

        // Compute secant velocities per interval.
        val secantVel = Array(n - 1) { i ->
            val dt = knots[i + 1].sourceTimeSeconds - knots[i].sourceTimeSeconds
            val dp = knotEnu[i + 1] - knotEnu[i]
            if (hypot(dp.x, dp.y) < 1e-6) Vec3.ZERO else Vec3(dp.x / dt, dp.y / dt, 0.0)
        }

        // Fritsch-Carlson shape-preserving componentwise slopes (zero at dwell boundaries).
        val vx = computeShapePreservingSlopes(
            times = DoubleArray(n) { knots[it].sourceTimeSeconds },
            secants = DoubleArray(n - 1) { secantVel[it].x },
            isDwellInterval = BooleanArray(n - 1) { hypot(secantVel[it].x, secantVel[it].y) < 1e-9 },
        )
        val vy = computeShapePreservingSlopes(
            times = DoubleArray(n) { knots[it].sourceTimeSeconds },
            secants = DoubleArray(n - 1) { secantVel[it].y },
            isDwellInterval = BooleanArray(n - 1) { hypot(secantVel[it].x, secantVel[it].y) < 1e-9 },
        )

        val knotVel = List(n) { Vec3(vx[it], vy[it], 0.0) }
        val candidate = RecordedFitResult.Differentiable(
            durationSeconds = validated.durationSeconds,
            knots = knots,
            dwellIntervals = validated.dwellIntervals,
            maxObservedDepartureMeters = 0.0,
            peakAccelerationMps2 = 0.0,
            peakCourseRateRadPerSec = 0.0,
            frame = frame,
            knotEnu = knotEnu,
            knotVel = knotVel,
            fallbackCourse = 0.0,
        )

        // Audit departure, acceleration, and angular rate across every interval.
        var maxDeparture = 0.0
        var peakAcc = 0.0
        var peakCourseRate = 0.0

        for (i in 0 until n - 1) {
            val t0 = knots[i].sourceTimeSeconds
            val t1 = knots[i + 1].sourceTimeSeconds
            val p0 = knotEnu[i]
            val p1 = knotEnu[i + 1]
            val samples = 10
            for (k in 0..samples) {
                val tau = t0 + (t1 - t0) * (k.toDouble() / samples)
                val s = candidate.sampleAtSourceTime(tau)
                val dep = pointToSegmentDistance2D(s.enuMeters, p0, p1)
                maxDeparture = max(maxDeparture, dep)
                peakAcc = max(peakAcc, s.accelerationEnuMps2.norm)
                peakCourseRate = max(peakCourseRate, abs(s.courseRateRadPerSec))
            }
        }

        if (maxDeparture > maxDepartureMeters) {
            return RecordedFitResult.LocationOnlyFallback(
                reason = RecordedFitFailureReason.DEPARTURE_EXCEEDS_TOLERANCE,
                message = "Differentiable fit departed ${"%.2f".format(maxDeparture)} m from source polyline (limit $maxDepartureMeters m).",
                durationSeconds = validated.durationSeconds,
                knots = knots,
                dwellIntervals = validated.dwellIntervals,
                maxObservedDepartureMeters = maxDeparture,
                frame = frame,
                knotEnu = knotEnu,
            )
        }

        if (peakAcc > maxSupportedAccelerationMps2) {
            return RecordedFitResult.LocationOnlyFallback(
                reason = RecordedFitFailureReason.ACCELERATION_EXCEEDS_SENSOR_RANGE,
                message = "Recorded trace requires peak acceleration ${"%.2f".format(peakAcc)} m/s² (limit $maxSupportedAccelerationMps2 m/s²).",
                durationSeconds = validated.durationSeconds,
                knots = knots,
                dwellIntervals = validated.dwellIntervals,
                maxObservedDepartureMeters = maxDeparture,
                frame = frame,
                knotEnu = knotEnu,
            )
        }

        if (peakCourseRate > maxSupportedCourseRateRadPerSec) {
            return RecordedFitResult.LocationOnlyFallback(
                reason = RecordedFitFailureReason.ANGULAR_RATE_EXCEEDS_SENSOR_RANGE,
                message = "Recorded trace requires peak angular rate ${"%.2f".format(peakCourseRate)} rad/s (limit $maxSupportedCourseRateRadPerSec rad/s).",
                durationSeconds = validated.durationSeconds,
                knots = knots,
                dwellIntervals = validated.dwellIntervals,
                maxObservedDepartureMeters = maxDeparture,
                frame = frame,
                knotEnu = knotEnu,
            )
        }

        return candidate.copy(
            maxObservedDepartureMeters = maxDeparture,
            peakAccelerationMps2 = peakAcc,
            peakCourseRateRadPerSec = peakCourseRate,
        )
    }

    private fun computeShapePreservingSlopes(
        times: DoubleArray,
        secants: DoubleArray,
        isDwellInterval: BooleanArray,
    ): DoubleArray {
        val n = times.size
        val m = DoubleArray(n)
        if (n < 2) return m

        // Interior knots: weighted harmonic mean (Fritsch-Carlson) when same sign, else 0.
        for (i in 1 until n - 1) {
            if (isDwellInterval[i - 1] || isDwellInterval[i]) {
                m[i] = 0.0
                continue
            }
            val dPrev = secants[i - 1]
            val dNext = secants[i]
            if (dPrev == 0.0 || dNext == 0.0 || sign(dPrev) != sign(dNext)) {
                m[i] = 0.0
            } else {
                val hPrev = times[i] - times[i - 1]
                val hNext = times[i + 1] - times[i]
                val w1 = 2.0 * hNext + hPrev
                val w2 = hNext + 2.0 * hPrev
                m[i] = (w1 + w2) / (w1 / dPrev + w2 / dNext)
            }
        }

        // Endpoints: one-sided shape-preserving slope (0 if adjacent to dwell).
        m[0] = if (isDwellInterval[0]) 0.0 else secants[0]
        m[n - 1] = if (isDwellInterval[n - 2]) 0.0 else secants[n - 2]

        // Monotonicity clamping per interval to prevent overshoot.
        for (i in 0 until n - 1) {
            val d = secants[i]
            if (abs(d) < 1e-12 || isDwellInterval[i]) {
                m[i] = 0.0
                m[i + 1] = 0.0
            } else {
                val alpha = m[i] / d
                val beta = m[i + 1] / d
                val mag = hypot(alpha, beta)
                if (mag > 3.0) {
                    val tau = 3.0 / mag
                    m[i] = tau * alpha * d
                    m[i + 1] = tau * beta * d
                }
            }
        }
        return m
    }

    private fun pointToSegmentDistance2D(p: Vec3, a: Vec3, b: Vec3): Double {
        val abx = b.x - a.x
        val aby = b.y - a.y
        val lenSq = abx * abx + aby * aby
        if (lenSq <= 1e-18) return hypot(p.x - a.x, p.y - a.y)
        val t = (((p.x - a.x) * abx + (p.y - a.y) * aby) / lenSq).coerceIn(0.0, 1.0)
        return hypot(p.x - (a.x + t * abx), p.y - (a.y + t * aby))
    }
}

private fun findIntervalIndex(knots: List<TimedKnot>, tau: Double): Int {
    var lo = 0
    var hi = knots.lastIndex - 1
    while (lo < hi) {
        val mid = (lo + hi + 1) ushr 1
        if (knots[mid].sourceTimeSeconds <= tau) lo = mid else hi = mid - 1
    }
    return lo
}
