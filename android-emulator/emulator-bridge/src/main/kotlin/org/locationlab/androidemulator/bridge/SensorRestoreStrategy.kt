package org.locationlab.androidemulator.bridge

import kotlinx.coroutines.delay
import org.locationlab.androidemulator.domain.BaselineSource
import org.locationlab.androidemulator.domain.CoordinateProvenance
import org.locationlab.androidemulator.domain.EmulatorCapabilities
import org.locationlab.androidemulator.domain.FrameIdentity
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.GpsFix
import org.locationlab.androidemulator.domain.RawSensorFrame
import org.locationlab.androidemulator.domain.ReadbackAvailability
import org.locationlab.androidemulator.domain.SensorChannel
import org.locationlab.androidemulator.domain.Speed
import org.locationlab.androidemulator.domain.StartingBaseline
import org.locationlab.androidemulator.domain.SubmissionOutcome
import org.locationlab.androidemulator.domain.Vec3
import kotlin.math.abs

data class CapturedPhysicalModel(
    val position: List<Double>? = null,
    val rotation: List<Double>? = null,
    val magneticField: List<Double>? = null,
    val velocity: List<Double>? = null,
)

data class BaselineCapture(
    val baseline: StartingBaseline,
    val physicalModel: CapturedPhysicalModel? = null,
)

data class SensorReleaseResult(
    val locationRestored: Boolean,
    val sensorValuesRestored: Boolean,
    val overrideReleaseVerified: Boolean,
    val residualUncertainty: List<String> = emptyList(),
)

/**
 * Build-qualified baseline capture and sensor-override release strategy.
 * Setting sensor values back to their initial numbers is NOT equivalent to releasing
 * overrides; only a qualified physical-model reset sequence may claim override release.
 */
interface SensorRestoreStrategy {
    val strategyId: String

    suspend fun captureBaseline(
        transport: EmulatorTransport,
        capabilities: EmulatorCapabilities,
        developerEstablishedFallback: GeoCoordinate? = null,
        deadlineMs: Long = EmulatorTransport.DEFAULT_READBACK_DEADLINE_MS,
    ): BaselineCapture?

    suspend fun releaseAndRestore(
        transport: EmulatorTransport,
        frame: FrameIdentity,
        baseline: StartingBaseline,
        physicalModel: CapturedPhysicalModel? = null,
        sensorsWereActive: Boolean,
        deadlineMs: Long = EmulatorTransport.DEFAULT_READBACK_DEADLINE_MS,
    ): SensorReleaseResult
}

/**
 * Qualified physical-model restore strategy for gRPC builds where `getPhysicalModel` /
 * `setPhysicalModel` release raw sensor overrides cleanly.
 */
class PhysicalModelRestoreStrategy(
    private val clock: MonotonicClock = MonotonicClock.SYSTEM,
    private val barrierDelayMs: Long = 25L,
    private val stabilityReadCount: Int = 2,
    private val coordinateToleranceDegrees: Double = 1e-4,
    private val sensorTolerance: Double = 0.25,
) : SensorRestoreStrategy {

    override val strategyId: String = STRATEGY_ID

    override suspend fun captureBaseline(
        transport: EmulatorTransport,
        capabilities: EmulatorCapabilities,
        developerEstablishedFallback: GeoCoordinate?,
        deadlineMs: Long,
    ): BaselineCapture? {
        val channels = setOf(
            SensorChannel.GPS,
            SensorChannel.ACCELEROMETER,
            SensorChannel.GYROSCOPE,
            SensorChannel.MAGNETOMETER,
        )
        val readbacks = transport.readBack(channels, deadlineMs).associateBy { it.channel }
        val gpsReadback = readbacks[SensorChannel.GPS]

        val coordinate: GeoCoordinate
        val source: BaselineSource
        var speed: Speed? = null
        var bearing: Double? = null

        if (gpsReadback != null && gpsReadback.availability == ReadbackAvailability.AVAILABLE && gpsReadback.values.size >= 2) {
            val lat = gpsReadback.values[0]
            val lon = gpsReadback.values[1]
            val alt = gpsReadback.values.getOrNull(2)
            val spd = gpsReadback.values.getOrNull(3)?.takeIf { it.isFinite() && it >= 0.0 }
            val brg = gpsReadback.values.getOrNull(4)?.takeIf { it.isFinite() && it >= 0.0 && it < 360.0 }
            if (lat == 0.0 && lon == 0.0) {
                // First-use emulator at (0, 0): require explicit developer-established baseline.
                val fallback = developerEstablishedFallback ?: return null
                coordinate = fallback
                source = BaselineSource.DEVELOPER_ESTABLISHED
            } else {
                coordinate = GeoCoordinate(
                    latitudeDegrees = lat,
                    longitudeDegrees = lon,
                    altitudeMeters = alt,
                    provenance = CoordinateProvenance.EMULATOR_READBACK,
                )
                source = BaselineSource.EMULATOR_READBACK
                speed = spd?.let(::Speed)
                bearing = brg
            }
        } else {
            val fallback = developerEstablishedFallback ?: return null
            coordinate = fallback
            source = BaselineSource.DEVELOPER_ESTABLISHED
        }

        val accel = readbacks[SensorChannel.ACCELEROMETER]?.takeIf { it.availability == ReadbackAvailability.AVAILABLE && it.values.size >= 3 }
        val gyro = readbacks[SensorChannel.GYROSCOPE]?.takeIf { it.availability == ReadbackAvailability.AVAILABLE && it.values.size >= 3 }
        val mag = readbacks[SensorChannel.MAGNETOMETER]?.takeIf { it.availability == ReadbackAvailability.AVAILABLE && it.values.size >= 3 }
        val rawSensors = if (accel != null && gyro != null && mag != null) {
            RawSensorFrame(
                accelerometerMps2 = Vec3(accel.values[0], accel.values[1], accel.values[2]),
                gyroscopeRadPerSec = Vec3(gyro.values[0], gyro.values[1], gyro.values[2]),
                magneticFieldMicrotesla = Vec3(mag.values[0], mag.values[1], mag.values[2]),
            )
        } else {
            null
        }

        val phys = if (capabilities.sensorOverrideReleaseQualified) {
            val pos = transport.getPhysicalModel(PhysicalModelTarget.POSITION, deadlineMs)
            val rot = transport.getPhysicalModel(PhysicalModelTarget.ROTATION, deadlineMs)
            val magField = transport.getPhysicalModel(PhysicalModelTarget.MAGNETIC_FIELD, deadlineMs)
            val vel = transport.getPhysicalModel(PhysicalModelTarget.VELOCITY, deadlineMs)
            CapturedPhysicalModel(
                position = pos.values.takeIf { pos.status == PhysicalModelStatus.OK && it.isNotEmpty() },
                rotation = rot.values.takeIf { rot.status == PhysicalModelStatus.OK && it.isNotEmpty() },
                magneticField = magField.values.takeIf { magField.status == PhysicalModelStatus.OK && it.isNotEmpty() },
                velocity = vel.values.takeIf { vel.status == PhysicalModelStatus.OK && it.isNotEmpty() },
            )
        } else {
            null
        }

        val baseline = StartingBaseline(
            coordinate = coordinate,
            gpsSpeed = speed,
            gpsBearingDegrees = bearing,
            rawSensors = rawSensors,
            source = source,
            capturedAtHostNanos = clock.nanoTime().coerceAtLeast(0L),
            restoreStrategyId = if (capabilities.sensorOverrideReleaseQualified) strategyId else UNQUALIFIED_STRATEGY_ID,
        )
        return BaselineCapture(baseline = baseline, physicalModel = phys)
    }

    override suspend fun releaseAndRestore(
        transport: EmulatorTransport,
        frame: FrameIdentity,
        baseline: StartingBaseline,
        physicalModel: CapturedPhysicalModel?,
        sensorsWereActive: Boolean,
        deadlineMs: Long,
    ): SensorReleaseResult {
        val uncertainty = mutableListOf<String>()

        // Stationary handoff policy: restore baseline coordinate with zero speed to avoid
        // claiming continued motion without an active source.
        val restoreFix = GpsFix(
            coordinate = baseline.coordinate,
            speed = Speed.ZERO,
            bearingDegrees = baseline.gpsBearingDegrees ?: 0.0,
            satellites = 8,
        )

        var gpsApplied = false
        for (attempt in 1..MAX_RESTORE_ATTEMPTS) {
            val receipt = transport.applyGps(frame, restoreFix, deadlineMs)
            if (receipt.outcome == SubmissionOutcome.ACCEPTED) {
                gpsApplied = true
                break
            }
        }
        if (!gpsApplied) {
            uncertainty += "Failed to apply baseline GPS location after $MAX_RESTORE_ATTEMPTS attempts."
        }

        var sensorValuesRestored = !sensorsWereActive
        var overrideReleaseVerified = !sensorsWereActive

        if (sensorsWereActive) {
            if (baseline.rawSensors != null) {
                var sensorsApplied = false
                for (attempt in 1..MAX_RESTORE_ATTEMPTS) {
                    val receipts = transport.applySensors(frame, baseline.rawSensors!!, deadlineMs)
                    if (receipts.all { it.outcome == SubmissionOutcome.ACCEPTED }) {
                        sensorsApplied = true
                        break
                    }
                }
                sensorValuesRestored = sensorsApplied
                if (!sensorsApplied) {
                    uncertainty += "Failed to restore baseline raw sensor values."
                }
            } else {
                sensorValuesRestored = false
                uncertainty += "No baseline raw sensor values captured."
            }

            if (baseline.restoreStrategyId == STRATEGY_ID) {
                val posOk = physicalModel?.position?.let {
                    transport.setPhysicalModel(PhysicalModelParameter(PhysicalModelTarget.POSITION, it), deadlineMs) == PhysicalModelStatus.OK
                } ?: (transport.setPhysicalModel(PhysicalModelParameter(PhysicalModelTarget.POSITION, listOf(0.0, 0.0, 0.0)), deadlineMs) == PhysicalModelStatus.OK)
                val rotOk = physicalModel?.rotation?.let {
                    transport.setPhysicalModel(PhysicalModelParameter(PhysicalModelTarget.ROTATION, it), deadlineMs) == PhysicalModelStatus.OK
                } ?: (transport.setPhysicalModel(PhysicalModelParameter(PhysicalModelTarget.ROTATION, listOf(0.0, 0.0, 0.0)), deadlineMs) == PhysicalModelStatus.OK)
                val velOk = transport.setPhysicalModel(
                    PhysicalModelParameter(PhysicalModelTarget.VELOCITY, listOf(0.0, 0.0, 0.0)),
                    deadlineMs,
                ) == PhysicalModelStatus.OK
                overrideReleaseVerified = posOk && rotOk && velOk
                if (!overrideReleaseVerified) {
                    uncertainty += "Physical-model override release RPCs did not all succeed."
                }
            } else {
                overrideReleaseVerified = false
                uncertainty += "Emulator build is not qualified for physical-model sensor override release."
            }
        }

        // Verify stable readback across multiple barriered reads rather than a single immediate read.
        var locationVerified = false
        if (gpsApplied) {
            var stableMatches = 0
            for (i in 0 until stabilityReadCount) {
                if (barrierDelayMs > 0L) delay(barrierDelayMs)
                val readback = transport.readBack(setOf(SensorChannel.GPS), deadlineMs).firstOrNull()
                if (readback != null && readback.availability == ReadbackAvailability.AVAILABLE && readback.values.size >= 2) {
                    val latDiff = abs(readback.values[0] - baseline.coordinate.latitudeDegrees)
                    val lonDiff = abs(readback.values[1] - baseline.coordinate.longitudeDegrees)
                    if (latDiff <= coordinateToleranceDegrees && lonDiff <= coordinateToleranceDegrees) {
                        stableMatches += 1
                    }
                }
            }
            locationVerified = stableMatches == stabilityReadCount
            if (!locationVerified) {
                uncertainty += "GPS readback did not stabilize at baseline coordinate ($stableMatches/$stabilityReadCount reads matched)."
            }
        }

        if (sensorsWereActive && sensorValuesRestored && baseline.rawSensors != null) {
            var stableSensorMatches = 0
            val expected = baseline.rawSensors!!
            for (i in 0 until stabilityReadCount) {
                if (barrierDelayMs > 0L) delay(barrierDelayMs)
                val rbs = transport.readBack(SensorChannel.REQUIRED_RAW, deadlineMs).associateBy { it.channel }
                val accelOk = matchesVec3(rbs[SensorChannel.ACCELEROMETER]?.values, expected.accelerometerMps2)
                val gyroOk = matchesVec3(rbs[SensorChannel.GYROSCOPE]?.values, expected.gyroscopeRadPerSec)
                val magOk = matchesVec3(rbs[SensorChannel.MAGNETOMETER]?.values, expected.magneticFieldMicrotesla)
                if (accelOk && gyroOk && magOk) {
                    stableSensorMatches += 1
                }
            }
            if (stableSensorMatches != stabilityReadCount) {
                sensorValuesRestored = false
                uncertainty += "Raw sensor readback did not stabilize at baseline ($stableSensorMatches/$stabilityReadCount)."
            }
        }

        return SensorReleaseResult(
            locationRestored = locationVerified,
            sensorValuesRestored = sensorValuesRestored,
            overrideReleaseVerified = overrideReleaseVerified,
            residualUncertainty = uncertainty,
        )
    }

    private fun matchesVec3(values: List<Double>?, expected: Vec3): Boolean {
        if (values == null || values.size < 3) return false
        return abs(values[0] - expected.x) <= sensorTolerance &&
            abs(values[1] - expected.y) <= sensorTolerance &&
            abs(values[2] - expected.z) <= sensorTolerance
    }

    companion object {
        const val STRATEGY_ID = "physical-model-v1"
        const val UNQUALIFIED_STRATEGY_ID = "unqualified-location-only-v1"
        const val MAX_RESTORE_ATTEMPTS = 2
    }
}
