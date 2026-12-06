package org.locationlab.androidemulator.simulation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.MotionProfile
import org.locationlab.androidemulator.domain.PlaybackRate
import org.locationlab.androidemulator.domain.Speed
import org.locationlab.androidemulator.gpx.GpxPoint
import org.locationlab.androidemulator.gpx.GpxSegment
import org.locationlab.androidemulator.gpx.RecordedTimingResult
import org.locationlab.androidemulator.gpx.RecordedTimingValidator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class TimeWarpTest {
    @Test
    fun `scales Recorded 2x circular turn kinematics exactly v=2v_rec, a=4a_rec, omega=2omega_rec`() {
        // Construct a 10 m/s circular right turn on radius R = 100 m (psi_dot = 0.1 rad/s, a_lat = 1.0 m/s^2).
        val radius = 100.0
        val speed = 10.0
        val omega = speed / radius // 0.1 rad/s
        val origin = GeoCoordinate(37.42, -122.08)
        val frame = LocalTangentFrame(origin)
        val t0 = 1_700_000_000_000L

        val points = (0..40).map { k ->
            val tau = k * 0.25 // 10 seconds total -> 1.0 rad arc
            val theta = omega * tau
            // Center at (+R, 0) so at tau=0 position=(0,0) heading North (+Y) turning right toward +X.
            val east = radius * (1.0 - cos(theta))
            val north = radius * sin(theta)
            val coord = frame.toGeoCoordinate(org.locationlab.androidemulator.domain.Vec3(east, north, 0.0))
            GpxPoint(coord, timestampMillis = t0 + (tau * 1000.0).toLong())
        }
        val valid = RecordedTimingValidator.validate(GpxSegment(points)) as RecordedTimingResult.Valid
        val fit = RecordedPathFitter.fit(valid) as RecordedFitResult.Differentiable

        val warp1x = RecordedTimeWarp.constant(fit.durationSeconds, PlaybackRate.ONE_X)
        val warp2x = RecordedTimeWarp.constant(fit.durationSeconds, PlaybackRate.of(2.0))

        // Sample mid-turn at source time tau = 5.0 s (exec t = 5.0 s at 1x, exec t = 2.5 s at 2x).
        val s1x = warp1x.warpSample(fit, 5.0)
        val s2x = warp2x.warpSample(fit, 2.5)

        assertEquals(10.0, s1x.speedMps, 0.15)
        assertEquals(20.0, s2x.speedMps, 0.30)
        assertEquals(1.0, s1x.accelerationEnuMps2.norm, 0.15)
        assertEquals(4.0, s2x.accelerationEnuMps2.norm, 0.30)
        assertEquals(0.1, s1x.courseRateRadPerSec, 0.01)
        assertEquals(0.2, s2x.courseRateRadPerSec, 0.02)
    }

    @Test
    fun `includes r_dot velocity term during 1 second slew transition and preserves source time across pause resume`() {
        val origin = GeoCoordinate(37.42, -122.08)
        val t0 = 1_700_000_000_000L
        val pts = (0..20).map { k ->
            GpxPoint(Geodesy.direct(origin, 0.0, k * 10.0), timestampMillis = t0 + k * 1000L)
        }
        val valid = RecordedTimingValidator.validate(GpxSegment(pts)) as RecordedTimingResult.Valid
        val fit = RecordedPathFitter.fit(valid) as RecordedFitResult.Differentiable

        // Slew from 1.0x to 2.0x over 1.0 s starting at t = 4.0 s.
        val warped = RecordedTimeWarp.constant(fit.durationSeconds, PlaybackRate.ONE_X)
            .withRateChange(atExecutionTimeSeconds = 4.0, newRate = PlaybackRate.of(2.0), slewDurationSeconds = 1.0)

        // Mid-slew at t = 4.5 s: u = 0.5 -> r = 1.5, r_dot = 1.5 / s, v_rec = 10 m/s -> a_actual = 15 m/s^2!
        val mid = warped.warpSample(fit, 4.5)
        assertEquals(1.5, mid.warpState.rate, 1e-6)
        assertEquals(1.5, mid.warpState.rateDerivativePerSec, 1e-6)
        assertEquals(15.0, mid.accelerationEnuMps2.y, 0.5)

        // Pause at t = 6.0 s, resume at t = 11.0 s -> source time frozen during pause, zero samples skipped.
        val paused = warped.withPause(6.0).withResume(11.0, PlaybackRate.ONE_X, rampDurationSeconds = 1.0)
        val tauAtPause = paused.evaluate(6.0).sourceTimeSeconds
        val tauMidPause = paused.evaluate(8.5).sourceTimeSeconds
        val tauAtResume = paused.evaluate(11.0).sourceTimeSeconds
        assertEquals(tauAtPause, tauMidPause, 1e-9)
        assertEquals(tauAtPause, tauAtResume, 1e-9)
        assertTrue(paused.evaluate(12.5).sourceTimeSeconds > tauAtResume)
    }

    @Test
    fun `Dynamic mode 4x rate request never exceeds 58 kmh cap and reports rateLimited`() {
        val p0 = GeoCoordinate(37.42, -122.08)
        val p1 = Geodesy.direct(p0, 0.0, 1000.0)
        val path = RoundedPath.build(listOf(p0, p1))
        val cap = Speed.fromKilometersPerHour(58.0)

        val planned = DynamicPacePlanner.plan(
            path = path,
            motionProfile = MotionProfile.CAR,
            maxSpeed = cap,
            seed = 5L,
            requestedRate = PlaybackRate.of(4.0),
        )
        assertTrue(planned.rateLimited, "4x dynamic request capped at 58 km/h must report rateLimited")
        var t = 0.0
        while (t <= planned.totalDurationSeconds) {
            assertTrue(planned.sampleAtTime(t).speedMps <= cap.metersPerSecond + 1e-6)
            t += 0.1
        }
    }
}
