package org.locationlab.androidemulator.observer

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import java.util.concurrent.ConcurrentHashMap

data class SensorMetadata(
    val sensorType: Int,
    val typeName: String,
    val isRequiredRaw: Boolean,
    val available: Boolean,
    val name: String? = null,
    val vendor: String? = null,
    val version: Int? = null,
    val maximumRange: Float? = null,
    val resolution: Float? = null,
    val minDelayUs: Int? = null,
    val requestedPeriodUs: Int = SensorCollector.REQUESTED_PERIOD_US,
    val requestedBatchLatencyUs: Int = SensorCollector.ZERO_BATCH_LATENCY_US,
)

data class SensorObservation(
    val sensorType: Int,
    val typeName: String,
    val eventTimestampNanos: Long,
    val receivedElapsedRealtimeNanos: Long,
    val values: List<Float>,
    val accuracy: Int,
)

/**
 * Observes Android SensorManager callbacks on a dedicated callback thread.
 * Requests 20,000 us sampling period and 0 us batch latency for required raw sensors
 * (accelerometer, gyroscope, magnetometer) and probes optional derived virtual sensors.
 */
class SensorCollector(
    private val sensorManager: SensorManager?,
    private val clockProbe: ClockProbe = ClockProbe(),
    private val bufferCapacityPerChannel: Int = DEFAULT_BUFFER_CAPACITY,
    private val onObservation: ((SensorObservation) -> Unit)? = null,
) {
    constructor(
        context: Context,
        clockProbe: ClockProbe = ClockProbe(),
        bufferCapacityPerChannel: Int = DEFAULT_BUFFER_CAPACITY,
        onObservation: ((SensorObservation) -> Unit)? = null,
    ) : this(
        sensorManager = context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager,
        clockProbe = clockProbe,
        bufferCapacityPerChannel = bufferCapacityPerChannel,
        onObservation = onObservation,
    )

    private val buffers = ConcurrentHashMap<Int, BoundedRingBuffer<SensorObservation>>()
    private val metadataMap = ConcurrentHashMap<Int, SensorMetadata>()
    private var callbackThread: HandlerThread? = null

    @Volatile
    var isRunning: Boolean = false
        private set

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            recordSensorEvent(
                sensorType = event.sensor.type,
                eventTimestampNanos = event.timestamp,
                values = event.values.toList(),
                accuracy = event.accuracy,
            )
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    fun probeMetadata(): List<SensorMetadata> {
        val result = mutableListOf<SensorMetadata>()
        ALL_TRACKED_TYPES.forEach { type ->
            val sensor = sensorManager?.getDefaultSensor(type)
            val meta = if (sensor != null) {
                SensorMetadata(
                    sensorType = type,
                    typeName = sensorTypeName(type),
                    isRequiredRaw = type in REQUIRED_RAW_TYPES,
                    available = true,
                    name = sensor.name,
                    vendor = sensor.vendor,
                    version = sensor.version,
                    maximumRange = sensor.maximumRange,
                    resolution = sensor.resolution,
                    minDelayUs = sensor.minDelay,
                )
            } else {
                SensorMetadata(
                    sensorType = type,
                    typeName = sensorTypeName(type),
                    isRequiredRaw = type in REQUIRED_RAW_TYPES,
                    available = false,
                )
            }
            metadataMap[type] = meta
            result.add(meta)
        }
        return result
    }

    fun start() {
        if (isRunning) return
        probeMetadata()
        val thread = HandlerThread("SensorObserverThread").apply { start() }
        val handler = Handler(thread.looper)
        callbackThread = thread

        sensorManager?.let { manager ->
            ALL_TRACKED_TYPES.forEach { type ->
                val sensor = manager.getDefaultSensor(type) ?: return@forEach
                buffers.computeIfAbsent(type) { BoundedRingBuffer(bufferCapacityPerChannel) }
                manager.registerListener(
                    listener,
                    sensor,
                    REQUESTED_PERIOD_US,
                    ZERO_BATCH_LATENCY_US,
                    handler,
                )
            }
        }
        isRunning = true
    }

    fun stop() {
        sensorManager?.unregisterListener(listener)
        callbackThread?.quitSafely()
        callbackThread = null
        isRunning = false
    }

    fun recordSensorEvent(
        sensorType: Int,
        eventTimestampNanos: Long,
        values: List<Float>,
        accuracy: Int,
    ): SensorObservation {
        val receivedNanos = clockProbe.elapsedRealtimeNanos()
        val obs = SensorObservation(
            sensorType = sensorType,
            typeName = sensorTypeName(sensorType),
            eventTimestampNanos = eventTimestampNanos.takeIf { it > 0L } ?: receivedNanos,
            receivedElapsedRealtimeNanos = receivedNanos,
            values = values,
            accuracy = accuracy,
        )
        buffers.computeIfAbsent(sensorType) { BoundedRingBuffer(bufferCapacityPerChannel) }.add(obs)
        onObservation?.invoke(obs)
        return obs
    }

    fun metadata(): List<SensorMetadata> = ALL_TRACKED_TYPES.mapNotNull { metadataMap[it] }

    fun snapshotFor(sensorType: Int): List<SensorObservation> = buffers[sensorType]?.snapshot().orEmpty()

    fun snapshotAll(): List<SensorObservation> =
        ALL_TRACKED_TYPES.flatMap { buffers[it]?.snapshot().orEmpty() }
            .sortedBy { it.receivedElapsedRealtimeNanos }

    fun latestFor(sensorType: Int): SensorObservation? = buffers[sensorType]?.latest()

    fun totalCountFor(sensorType: Int): Long = buffers[sensorType]?.totalCount() ?: 0L

    fun observedCadenceHz(sensorType: Int): Double {
        val samples = buffers[sensorType]?.snapshot().orEmpty()
        if (samples.size < 2) return 0.0
        val recent = if (samples.size > 50) samples.takeLast(50) else samples
        val deltaNanos = recent.last().eventTimestampNanos - recent.first().eventTimestampNanos
        if (deltaNanos <= 0L) return 0.0
        return (recent.size - 1) * 1_000_000_000.0 / deltaNanos.toDouble()
    }

    fun clear() {
        buffers.values.forEach { it.clear() }
    }

    companion object {
        const val REQUESTED_PERIOD_US = 20_000
        const val ZERO_BATCH_LATENCY_US = 0
        const val DEFAULT_BUFFER_CAPACITY = 8192

        val REQUIRED_RAW_TYPES: Set<Int> = setOf(
            Sensor.TYPE_ACCELEROMETER,
            Sensor.TYPE_GYROSCOPE,
            Sensor.TYPE_MAGNETIC_FIELD,
        )

        val OPTIONAL_VIRTUAL_TYPES: List<Int> = listOf(
            Sensor.TYPE_LINEAR_ACCELERATION,
            Sensor.TYPE_GRAVITY,
            Sensor.TYPE_ROTATION_VECTOR,
            Sensor.TYPE_GAME_ROTATION_VECTOR,
        )

        val ALL_TRACKED_TYPES: List<Int> = listOf(
            Sensor.TYPE_ACCELEROMETER,
            Sensor.TYPE_GYROSCOPE,
            Sensor.TYPE_MAGNETIC_FIELD,
            Sensor.TYPE_LINEAR_ACCELERATION,
            Sensor.TYPE_GRAVITY,
            Sensor.TYPE_ROTATION_VECTOR,
            Sensor.TYPE_GAME_ROTATION_VECTOR,
        )

        fun sensorTypeName(type: Int): String = when (type) {
            Sensor.TYPE_ACCELEROMETER -> "ACCELEROMETER"
            Sensor.TYPE_GYROSCOPE -> "GYROSCOPE"
            Sensor.TYPE_MAGNETIC_FIELD -> "MAGNETIC_FIELD"
            Sensor.TYPE_LINEAR_ACCELERATION -> "LINEAR_ACCELERATION"
            Sensor.TYPE_GRAVITY -> "GRAVITY"
            Sensor.TYPE_ROTATION_VECTOR -> "ROTATION_VECTOR"
            Sensor.TYPE_GAME_ROTATION_VECTOR -> "GAME_ROTATION_VECTOR"
            else -> "TYPE_$type"
        }
    }
}
