package org.locationlab.androidemulator.host

import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.KinematicFrame
import org.locationlab.androidemulator.domain.MotionConfiguration
import org.locationlab.androidemulator.domain.MotionProfile
import org.locationlab.androidemulator.domain.Quaternion
import org.locationlab.androidemulator.domain.RawSensorFrame
import org.locationlab.androidemulator.domain.SimulationMode
import org.locationlab.androidemulator.domain.SimulationRequest
import org.locationlab.androidemulator.domain.SimulationSource
import org.locationlab.androidemulator.domain.Speed
import org.locationlab.androidemulator.domain.StartingBaseline
import org.locationlab.androidemulator.domain.UnitConversions
import org.locationlab.androidemulator.domain.Vec3
import org.locationlab.androidemulator.protocol.PlaceResult
import org.locationlab.androidemulator.protocol.RoutePreviewResult
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pluggable compiled timeline interface so Stage 3 can wire `:simulation-core`
 * directly into `:host` without modifying `SessionCoordinator`.
 */
interface HostTimeline {
    val totalDurationSeconds: Double?
    val sourceLibraryId: String?
    val isHoldOnly: Boolean

    fun sample(executionTimeSeconds: Double): KinematicFrame
    fun synthesizeSensors(frame: KinematicFrame, motion: MotionConfiguration): RawSensorFrame
}

/**
 * Pluggable timeline compiler interface.
 */
interface HostTimelineCompiler {
    fun compile(
        request: SimulationRequest,
        baseline: StartingBaseline,
        gpxBytes: ByteArray? = null,
    ): HostTimeline

    fun compileDriveBack(
        fromPosition: GeoCoordinate,
        toBaseline: StartingBaseline,
        motion: MotionConfiguration,
        maxSpeed: Speed,
    ): HostTimeline
}

/**
 * Pluggable routing and place-search gateway so Stage 3 can wire `:routing`
 * cleanly into `:host`.
 */
interface HostRoutingGateway {
    suspend fun searchPlaces(query: String, near: GeoCoordinate?, limit: Int): List<PlaceResult>
    suspend fun previewRoute(origin: GeoCoordinate, destination: GeoCoordinate, profile: MotionProfile): RoutePreviewResult
}

object DefaultHostRoutingGateway : HostRoutingGateway {
    override suspend fun searchPlaces(query: String, near: GeoCoordinate?, limit: Int): List<PlaceResult> = emptyList()

    override suspend fun previewRoute(
        origin: GeoCoordinate,
        destination: GeoCoordinate,
        profile: MotionProfile,
    ): RoutePreviewResult {
        val dist = haversineMeters(origin, destination)
        val speed = profile.defaults.defaultMaxSpeed.metersPerSecond.coerceAtLeast(1.0)
        return RoutePreviewResult(
            distanceMeters = dist,
            durationSeconds = dist / speed,
            geometry = listOf(origin, destination),
            attribution = "Offline straight-line preview (no routing provider configured)",
        )
    }
}

/**
 * Deterministic default timeline compiler used when `:simulation-core` is not yet wired.
 */
object DefaultHostTimelineCompiler : HostTimelineCompiler {
    override fun compile(
        request: SimulationRequest,
        baseline: StartingBaseline,
        gpxBytes: ByteArray?,
    ): HostTimeline {
        return when (val src = request.source) {
            is SimulationSource.HoldAt -> StaticHoldTimeline(src.target)
            is SimulationSource.DriveTo -> {
                val origin = src.origin ?: baseline.coordinate
                LinearSegmentTimeline(
                    origin = origin,
                    destination = src.destination,
                    speedMps = request.maxSpeed.metersPerSecond.coerceAtLeast(0.5),
                    sourceLibraryId = null,
                )
            }
            is SimulationSource.GpxReplay -> {
                LinearSegmentTimeline(
                    origin = baseline.coordinate,
                    destination = baseline.coordinate,
                    speedMps = request.maxSpeed.metersPerSecond.coerceAtLeast(0.5),
                    sourceLibraryId = src.libraryId,
                )
            }
        }
    }

    override fun compileDriveBack(
        fromPosition: GeoCoordinate,
        toBaseline: StartingBaseline,
        motion: MotionConfiguration,
        maxSpeed: Speed,
    ): HostTimeline = LinearSegmentTimeline(
        origin = fromPosition,
        destination = toBaseline.coordinate,
        speedMps = maxSpeed.metersPerSecond.coerceAtLeast(1.0),
        sourceLibraryId = null,
    )
}

internal class StaticHoldTimeline(private val target: GeoCoordinate) : HostTimeline {
    override val totalDurationSeconds: Double? = null
    override val sourceLibraryId: String? = null
    override val isHoldOnly: Boolean = true

    override fun sample(executionTimeSeconds: Double): KinematicFrame = KinematicFrame(
        executionTimeSeconds = executionTimeSeconds.coerceAtLeast(0.0),
        phaseIndex = 0,
        position = target,
        velocityEnuMps = Vec3.ZERO,
        accelerationEnuMps2 = Vec3.ZERO,
        speed = Speed.ZERO,
        courseRadians = 0.0,
        courseRateRadPerSec = 0.0,
        curvaturePerMeter = 0.0,
        attitudeWorldFromBody = Quaternion.IDENTITY,
        angularVelocityBodyRadPerSec = Vec3.ZERO,
    )

    override fun synthesizeSensors(frame: KinematicFrame, motion: MotionConfiguration): RawSensorFrame =
        stationarySensors(frame.attitudeWorldFromBody, motion)
}

internal class LinearSegmentTimeline(
    private val origin: GeoCoordinate,
    private val destination: GeoCoordinate,
    private val speedMps: Double,
    override val sourceLibraryId: String?,
) : HostTimeline {
    private val distanceMeters: Double = haversineMeters(origin, destination)
    override val totalDurationSeconds: Double = if (distanceMeters <= 1e-6) 0.0 else distanceMeters / speedMps
    override val isHoldOnly: Boolean = false

    private val courseRad: Double = initialBearingRadians(origin, destination)

    override fun sample(executionTimeSeconds: Double): KinematicFrame {
        val t = executionTimeSeconds.coerceAtLeast(0.0)
        val arrived = totalDurationSeconds <= 0.0 || t >= totalDurationSeconds
        val fraction = if (arrived) 1.0 else (t / totalDurationSeconds).coerceIn(0.0, 1.0)
        val lat = origin.latitudeDegrees + (destination.latitudeDegrees - origin.latitudeDegrees) * fraction
        val lon = origin.longitudeDegrees + (destination.longitudeDegrees - origin.longitudeDegrees) * fraction
        val speed = if (arrived) Speed.ZERO else Speed(speedMps)
        val vel = if (arrived) {
            Vec3.ZERO
        } else {
            Vec3(sin(courseRad) * speedMps, cos(courseRad) * speedMps, 0.0)
        }
        return KinematicFrame(
            executionTimeSeconds = t,
            phaseIndex = 0,
            position = GeoCoordinate(lat, lon),
            velocityEnuMps = vel,
            accelerationEnuMps2 = Vec3.ZERO,
            speed = speed,
            courseRadians = courseRad,
            courseRateRadPerSec = 0.0,
            curvaturePerMeter = 0.0,
            attitudeWorldFromBody = Quaternion.fromCourseClockwiseFromNorth(courseRad),
            angularVelocityBodyRadPerSec = Vec3.ZERO,
        )
    }

    override fun synthesizeSensors(frame: KinematicFrame, motion: MotionConfiguration): RawSensorFrame =
        stationarySensors(frame.attitudeWorldFromBody, motion)
}

internal fun stationarySensors(attitudeWorldFromBody: Quaternion, motion: MotionConfiguration): RawSensorFrame {
    val totalAttitude = (attitudeWorldFromBody * motion.mount.attitudeInVehicleFrame()).normalized()
    val worldToBody = totalAttitude.conjugate()
    val gravityUpWorld = Vec3(0.0, 0.0, UnitConversions.STANDARD_GRAVITY_MPS2)
    val magWorld = Vec3(0.0, 25.0, -43.30127018922193)
    return RawSensorFrame(
        accelerometerMps2 = worldToBody.rotate(gravityUpWorld),
        gyroscopeRadPerSec = Vec3.ZERO,
        magneticFieldMicrotesla = worldToBody.rotate(magWorld),
    )
}

internal fun haversineMeters(a: GeoCoordinate, b: GeoCoordinate): Double {
    val r = 6_371_000.0
    val dLat = Math.toRadians(b.latitudeDegrees - a.latitudeDegrees)
    val dLon = Math.toRadians(b.longitudeDegrees - a.longitudeDegrees)
    val lat1 = Math.toRadians(a.latitudeDegrees)
    val lat2 = Math.toRadians(b.latitudeDegrees)
    val h = sin(dLat / 2) * sin(dLat / 2) + cos(lat1) * cos(lat2) * sin(dLon / 2) * sin(dLon / 2)
    return 2.0 * r * atan2(sqrt(h), sqrt((1.0 - h).coerceAtLeast(0.0)))
}

internal fun initialBearingRadians(a: GeoCoordinate, b: GeoCoordinate): Double {
    val lat1 = Math.toRadians(a.latitudeDegrees)
    val lat2 = Math.toRadians(b.latitudeDegrees)
    val dLon = Math.toRadians(b.longitudeDegrees - a.longitudeDegrees)
    val y = sin(dLon) * cos(lat2)
    val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
    val raw = atan2(y, x)
    val twoPi = 2.0 * Math.PI
    val normalized = ((raw % twoPi) + twoPi) % twoPi
    return if (normalized >= twoPi) 0.0 else normalized
}
