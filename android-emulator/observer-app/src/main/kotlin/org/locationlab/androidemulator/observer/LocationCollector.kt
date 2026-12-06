package org.locationlab.androidemulator.observer

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.HandlerThread

data class LocationObservation(
    val receivedElapsedRealtimeNanos: Long,
    val locationElapsedRealtimeNanos: Long,
    val provider: String,
    val latitudeDegrees: Double,
    val longitudeDegrees: Double,
    val altitudeMeters: Double?,
    val speedMps: Float?,
    val bearingDegrees: Float?,
    val accuracyMeters: Float?,
)

class BoundedRingBuffer<T>(private val capacity: Int) {
    init {
        require(capacity > 0) { "capacity must be > 0" }
    }

    private val deque = ArrayDeque<T>(capacity)
    private var totalInsertedCount: Long = 0L

    @Synchronized
    fun add(item: T) {
        if (deque.size == capacity) {
            deque.removeFirst()
        }
        deque.addLast(item)
        totalInsertedCount++
    }

    @Synchronized
    fun snapshot(): List<T> = deque.toList()

    @Synchronized
    fun latest(): T? = deque.lastOrNull()

    @Synchronized
    fun size(): Int = deque.size

    @Synchronized
    fun totalCount(): Long = totalInsertedCount

    @Synchronized
    fun clear() {
        deque.clear()
        totalInsertedCount = 0L
    }
}

/**
 * Observes raw LocationManager.GPS_PROVIDER callbacks on a dedicated callback thread.
 * Preserves absence of optional fields (altitude, speed, bearing, accuracy) as null — never 0.
 */
class LocationCollector(
    private val locationManager: LocationManager?,
    private val clockProbe: ClockProbe = ClockProbe(),
    private val bufferCapacity: Int = DEFAULT_BUFFER_CAPACITY,
    private val onObservation: ((LocationObservation) -> Unit)? = null,
) {
    constructor(
        context: Context,
        clockProbe: ClockProbe = ClockProbe(),
        bufferCapacity: Int = DEFAULT_BUFFER_CAPACITY,
        onObservation: ((LocationObservation) -> Unit)? = null,
    ) : this(
        locationManager = context.applicationContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager,
        clockProbe = clockProbe,
        bufferCapacity = bufferCapacity,
        onObservation = onObservation,
    )

    private val buffer = BoundedRingBuffer<LocationObservation>(bufferCapacity)
    private var callbackThread: HandlerThread? = null

    @Volatile
    var isRunning: Boolean = false
        private set

    @Volatile
    var permissionMissing: Boolean = false
        private set

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            recordLocation(location)
        }

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
    }

    fun recordLocation(location: Location): LocationObservation {
        val receivedNanos = clockProbe.elapsedRealtimeNanos()
        val locNanos = location.elapsedRealtimeNanos.takeIf { it > 0L } ?: receivedNanos
        val observation = LocationObservation(
            receivedElapsedRealtimeNanos = receivedNanos,
            locationElapsedRealtimeNanos = locNanos,
            provider = location.provider ?: LocationManager.GPS_PROVIDER,
            latitudeDegrees = location.latitude,
            longitudeDegrees = location.longitude,
            altitudeMeters = if (location.hasAltitude()) location.altitude else null,
            speedMps = if (location.hasSpeed()) location.speed else null,
            bearingDegrees = if (location.hasBearing()) location.bearing else null,
            accuracyMeters = if (location.hasAccuracy()) location.accuracy else null,
        )
        buffer.add(observation)
        onObservation?.invoke(observation)
        return observation
    }

    @SuppressLint("MissingPermission")
    fun start(minTimeMs: Long = 0L, minDistanceM: Float = 0f) {
        if (isRunning) return
        permissionMissing = false
        val thread = HandlerThread("LocationObserverThread").apply { start() }
        callbackThread = thread
        try {
            locationManager?.requestLocationUpdates(
                LocationManager.GPS_PROVIDER,
                minTimeMs,
                minDistanceM,
                listener,
                thread.looper,
            )
            isRunning = true
        } catch (_: SecurityException) {
            permissionMissing = true
            thread.quitSafely()
            callbackThread = null
            isRunning = false
        } catch (_: IllegalArgumentException) {
            thread.quitSafely()
            callbackThread = null
            isRunning = false
        }
    }

    fun stop() {
        try {
            locationManager?.removeUpdates(listener)
        } catch (_: SecurityException) {
        }
        callbackThread?.quitSafely()
        callbackThread = null
        isRunning = false
    }

    fun snapshot(): List<LocationObservation> = buffer.snapshot()

    fun latest(): LocationObservation? = buffer.latest()

    fun totalCount(): Long = buffer.totalCount()

    fun clear() = buffer.clear()

    fun observedCadenceHz(): Double {
        val samples = buffer.snapshot()
        if (samples.size < 2) return 0.0
        val recent = if (samples.size > 20) samples.takeLast(20) else samples
        val deltaNanos = recent.last().receivedElapsedRealtimeNanos - recent.first().receivedElapsedRealtimeNanos
        if (deltaNanos <= 0L) return 0.0
        return (recent.size - 1) * 1_000_000_000.0 / deltaNanos.toDouble()
    }

    companion object {
        const val DEFAULT_BUFFER_CAPACITY = 4096
    }
}
