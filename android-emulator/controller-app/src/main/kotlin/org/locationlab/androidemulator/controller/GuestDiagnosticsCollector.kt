package org.locationlab.androidemulator.controller

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.locationlab.androidemulator.domain.CoordinateProvenance
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.SensorChannel
import kotlin.math.sqrt

data class ObservedGpsSample(
    val coordinate: GeoCoordinate,
    val speedMps: Double?,
    val bearingDegrees: Double?,
    val accuracyMeters: Float?,
    val guestElapsedRealtimeNanos: Long,
    val sourceLabel: String = CONTROLLER_OBSERVED_LABEL,
)

data class ObservedSensorSample(
    val channel: SensorChannel,
    val values: List<Double>,
    val guestElapsedRealtimeNanos: Long,
    val accuracy: Int,
    val sourceLabel: String = CONTROLLER_OBSERVED_LABEL,
) {
    fun magnitude(): Double = sqrt(values.sumOf { it * it })
}

/**
 * Telemetry strictly collected from Android's LocationManager and SensorManager
 * while the controller activity is foregrounded. Never populated from host frames.
 */
data class ControllerObservedTelemetry(
    val isCollecting: Boolean = false,
    val sourceLabel: String = CONTROLLER_OBSERVED_LABEL,
    val gps: ObservedGpsSample? = null,
    val sensors: Map<SensorChannel, ObservedSensorSample> = emptyMap(),
    val locationPermissionMissing: Boolean = false,
)

const val CONTROLLER_OBSERVED_LABEL = "controller-observed"

interface ObservedTelemetrySource {
    val telemetry: StateFlow<ControllerObservedTelemetry>
    fun startForegroundCollection()
    fun stopForegroundCollection()
}

/**
 * Reads real Android LocationManager & SensorManager callbacks only while foregrounded.
 * Has no API to accept or substitute outgoing host/planned frames.
 */
class GuestDiagnosticsCollector(
    context: Context,
) : ObservedTelemetrySource {

    private val appContext = context.applicationContext
    private val locationManager = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    private val sensorManager = appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager

    private val _telemetry = MutableStateFlow(ControllerObservedTelemetry())
    override val telemetry: StateFlow<ControllerObservedTelemetry> = _telemetry.asStateFlow()

    private val locationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            val coord = GeoCoordinate.orNull(
                latitudeDegrees = location.latitude,
                longitudeDegrees = location.longitude,
                altitudeMeters = if (location.hasAltitude()) location.altitude else null,
                provenance = CoordinateProvenance.GUEST_OBSERVATION,
            ) ?: return

            val sample = ObservedGpsSample(
                coordinate = coord,
                speedMps = if (location.hasSpeed()) location.speed.toDouble() else null,
                bearingDegrees = if (location.hasBearing()) location.bearing.toDouble() else null,
                accuracyMeters = if (location.hasAccuracy()) location.accuracy else null,
                guestElapsedRealtimeNanos = location.elapsedRealtimeNanos.takeIf { it > 0L }
                    ?: SystemClock.elapsedRealtimeNanos(),
                sourceLabel = CONTROLLER_OBSERVED_LABEL,
            )
            _telemetry.update { it.copy(gps = sample) }
        }

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
    }

    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val channel = mapSensorType(event.sensor.type) ?: return
            val values = event.values.map { it.toDouble() }
            if (values.any { !it.isFinite() }) return
            val sample = ObservedSensorSample(
                channel = channel,
                values = values,
                guestElapsedRealtimeNanos = event.timestamp.takeIf { it > 0L }
                    ?: SystemClock.elapsedRealtimeNanos(),
                accuracy = event.accuracy,
                sourceLabel = CONTROLLER_OBSERVED_LABEL,
            )
            _telemetry.update { current ->
                current.copy(sensors = current.sensors + (channel to sample))
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    @SuppressLint("MissingPermission")
    override fun startForegroundCollection() {
        var missingPermission = false
        try {
            if (locationManager != null && locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let { last ->
                    locationListener.onLocationChanged(last)
                }
                locationManager.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER,
                    500L,
                    0f,
                    locationListener,
                    Looper.getMainLooper(),
                )
            }
        } catch (_: SecurityException) {
            missingPermission = true
        } catch (_: IllegalArgumentException) {
            // Provider unavailable on test runner.
        }

        sensorManager?.let { manager ->
            OBSERVED_SENSOR_TYPES.forEach { type ->
                val sensor = manager.getDefaultSensor(type) ?: return@forEach
                manager.registerListener(sensorListener, sensor, SENSOR_PERIOD_US, 0)
            }
        }

        _telemetry.update {
            it.copy(
                isCollecting = true,
                locationPermissionMissing = missingPermission,
            )
        }
    }

    override fun stopForegroundCollection() {
        try {
            locationManager?.removeUpdates(locationListener)
        } catch (_: SecurityException) {
        }
        sensorManager?.unregisterListener(sensorListener)
        _telemetry.update { it.copy(isCollecting = false) }
    }

    companion object {
        const val SENSOR_PERIOD_US = 20_000
        private val OBSERVED_SENSOR_TYPES = listOf(
            Sensor.TYPE_ACCELEROMETER,
            Sensor.TYPE_GYROSCOPE,
            Sensor.TYPE_MAGNETIC_FIELD,
            Sensor.TYPE_LINEAR_ACCELERATION,
            Sensor.TYPE_GRAVITY,
            Sensor.TYPE_ROTATION_VECTOR,
        )

        fun mapSensorType(type: Int): SensorChannel? = when (type) {
            Sensor.TYPE_ACCELEROMETER -> SensorChannel.ACCELEROMETER
            Sensor.TYPE_GYROSCOPE -> SensorChannel.GYROSCOPE
            Sensor.TYPE_MAGNETIC_FIELD -> SensorChannel.MAGNETOMETER
            Sensor.TYPE_LINEAR_ACCELERATION -> SensorChannel.LINEAR_ACCELERATION
            Sensor.TYPE_GRAVITY -> SensorChannel.GRAVITY
            Sensor.TYPE_ROTATION_VECTOR -> SensorChannel.ROTATION_VECTOR
            else -> null
        }
    }
}
