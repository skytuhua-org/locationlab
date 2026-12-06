package org.locationlab.androidemulator.observer

import android.hardware.Sensor
import android.location.Location
import android.location.LocationManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ObserverCollectorTest {

    @Test
    fun locationCollectorPreservesFieldAbsenceAsNullAndEnforcesRingBufferCap() {
        var fakeClock = 1_000_000_000L
        val clockProbe = ClockProbe(elapsedRealtimeNanosProvider = { fakeClock })
        val collector = LocationCollector(
            locationManager = null,
            clockProbe = clockProbe,
            bufferCapacity = 3,
        )

        // Location without speed, bearing, or altitude -> must remain null, never 0
        val bareLocation = Location(LocationManager.GPS_PROVIDER).apply {
            latitude = 37.7749
            longitude = -122.4194
            elapsedRealtimeNanos = 1_000_000_000L
        }
        val obs1 = collector.recordLocation(bareLocation)
        assertNull(obs1.altitudeMeters)
        assertNull(obs1.speedMps)
        assertNull(obs1.bearingDegrees)

        // Add 3 more samples to exceed capacity 3 and check cadence
        for (i in 1..3) {
            fakeClock += 1_000_000_000L
            val loc = Location(LocationManager.GPS_PROVIDER).apply {
                latitude = 37.7749 + i * 0.0001
                longitude = -122.4194
                speed = 10.0f
                bearing = 90.0f
                altitude = 15.0
                elapsedRealtimeNanos = fakeClock
            }
            collector.recordLocation(loc)
        }

        assertEquals(3, collector.snapshot().size)
        assertEquals(4L, collector.totalCount())
        assertEquals(1.0, collector.observedCadenceHz(), 1e-3)
        assertEquals(10.0f, collector.latest()?.speedMps)
        assertEquals(90.0f, collector.latest()?.bearingDegrees)
        assertEquals(15.0, collector.latest()?.altitudeMeters ?: -1.0, 1e-6)
    }

    @Test
    fun sensorCollectorTracksRequiredAndOptionalChannelsAndComputesCadence() {
        var fakeClock = 10_000_000_000L
        val clockProbe = ClockProbe(elapsedRealtimeNanosProvider = { fakeClock })
        val collector = SensorCollector(
            sensorManager = null,
            clockProbe = clockProbe,
            bufferCapacityPerChannel = 5,
        )

        assertEquals(20_000, SensorCollector.REQUESTED_PERIOD_US)
        assertEquals(0, SensorCollector.ZERO_BATCH_LATENCY_US)
        assertTrue(Sensor.TYPE_ACCELEROMETER in SensorCollector.REQUIRED_RAW_TYPES)
        assertTrue(Sensor.TYPE_GYROSCOPE in SensorCollector.REQUIRED_RAW_TYPES)
        assertTrue(Sensor.TYPE_MAGNETIC_FIELD in SensorCollector.REQUIRED_RAW_TYPES)
        assertTrue(Sensor.TYPE_ROTATION_VECTOR in SensorCollector.OPTIONAL_VIRTUAL_TYPES)

        val meta = collector.probeMetadata()
        assertEquals(SensorCollector.ALL_TRACKED_TYPES.size, meta.size)
        assertTrue(meta.all { !it.available })

        // Simulate 50 Hz accelerometer callbacks (20 ms spacing)
        for (i in 0 until 8) {
            val eventTs = 10_000_000_000L + i * 20_000_000L
            fakeClock = eventTs + 500_000L
            collector.recordSensorEvent(
                sensorType = Sensor.TYPE_ACCELEROMETER,
                eventTimestampNanos = eventTs,
                values = listOf(0.0f, 0.0f, 9.80665f),
                accuracy = 3,
            )
        }

        assertEquals(5, collector.snapshotFor(Sensor.TYPE_ACCELEROMETER).size)
        assertEquals(8L, collector.totalCountFor(Sensor.TYPE_ACCELEROMETER))
        assertEquals(50.0, collector.observedCadenceHz(Sensor.TYPE_ACCELEROMETER), 1e-2)
    }

    @Test
    fun clockProbeComputesOffsetAndUncertainty() {
        val probe = ClockProbe(
            elapsedRealtimeNanosProvider = { 500_000_000L },
            uptimeMillisProvider = { 500L },
            wallEpochMillisProvider = { 1_700_000_000_000L },
        )
        val alignment = probe.recordHostExchange(
            hostSentNanos = 1_000_000_000L,
            hostReceivedNanos = 1_004_000_000L,
        )
        assertEquals(4_000_000L, alignment.roundTripNanos)
        assertEquals(502_000_000L, alignment.estimatedOffsetNanos)
        assertEquals(2_000_000L, alignment.uncertaintyNanos)
    }

    @Test
    fun exporterWritesValidJsonlToAppPrivateDirectory() {
        val tempDir: File = Files.createTempDirectory("observer-export-test").toFile()
        try {
            val exporter = ObservationExporter(tempDir)
            val clock = GuestClockSample(123456789L, 123L, 1_700_000_000_000L)
            val meta = listOf(
                SensorMetadata(
                    sensorType = Sensor.TYPE_ACCELEROMETER,
                    typeName = "ACCELEROMETER",
                    isRequiredRaw = true,
                    available = true,
                    name = "Goldfish 3-axis Accelerometer",
                    vendor = "AOSP",
                    version = 1,
                    maximumRange = 39.24f,
                    resolution = 0.001f,
                    minDelayUs = 10_000,
                ),
            )
            val loc = LocationObservation(
                receivedElapsedRealtimeNanos = 200_000_000L,
                locationElapsedRealtimeNanos = 199_000_000L,
                provider = "gps",
                latitudeDegrees = 37.7749,
                longitudeDegrees = -122.4194,
                altitudeMeters = null,
                speedMps = null,
                bearingDegrees = null,
                accuracyMeters = 3.0f,
            )
            val sensor = SensorObservation(
                sensorType = Sensor.TYPE_ACCELEROMETER,
                typeName = "ACCELEROMETER",
                eventTimestampNanos = 200_000_000L,
                receivedElapsedRealtimeNanos = 200_100_000L,
                values = listOf(0.0f, 0.0f, 9.81f),
                accuracy = 3,
            )

            val file = exporter.exportJsonl(
                clockSample = clock,
                sensorMetadata = meta,
                locations = listOf(loc),
                sensors = listOf(sensor),
            )
            assertTrue(file.isFile)
            val lines = file.readLines()
            assertEquals(4, lines.size)
            assertTrue(lines[0].contains("\"record_type\":\"clock_sample\""))
            assertTrue(lines[1].contains("\"record_type\":\"sensor_metadata\""))
            assertTrue(lines[2].contains("\"speed_mps\":null"))
            assertTrue(lines[2].contains("\"bearing_degrees\":null"))
            assertFalse(lines[2].contains("\"speed_mps\":0"))
            assertTrue(lines[3].contains("\"record_type\":\"sensor\""))
            assertNotNull(file.absolutePath)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
