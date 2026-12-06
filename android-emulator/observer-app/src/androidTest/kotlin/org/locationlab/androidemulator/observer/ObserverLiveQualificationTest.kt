package org.locationlab.androidemulator.observer

import android.hardware.Sensor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Independent guest-OS instrumentation test executed on a live booted Android Emulator.
 * Verifies that SensorManager delivers real callbacks for the 3 required raw channels
 * (accelerometer, gyroscope, magnetometer) and exports JSONL observations.
 */
@RunWith(AndroidJUnit4::class)
class ObserverLiveQualificationTest {

    @Test
    fun observesRequiredRawSensorsAndExportsTrace() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val clockProbe = ClockProbe()
        val sensorCollector = SensorCollector(context, clockProbe)
        val locationCollector = LocationCollector(context, clockProbe)

        sensorCollector.start()
        locationCollector.start()
        try {
            // Collect real guest sensor & location callbacks for 3 seconds.
            Thread.sleep(3_000L)

            val metadata = sensorCollector.metadata()
            val requiredTypes = listOf(
                Sensor.TYPE_ACCELEROMETER,
                Sensor.TYPE_GYROSCOPE,
                Sensor.TYPE_MAGNETIC_FIELD,
            )

            for (sensorType in requiredTypes) {
                val meta = metadata.firstOrNull { it.sensorType == sensorType }
                val samples = sensorCollector.snapshotFor(sensorType)
                Log.i(
                    TAG,
                    "Required raw sensor type=$sensorType available=${meta?.available} " +
                        "name=${meta?.name} samples=${samples.size} latest=${samples.lastOrNull()?.values}",
                )
                assertTrue(
                    "Expected required raw sensor type=$sensorType to be available on AVD",
                    meta != null && meta.available,
                )
                assertTrue(
                    "Expected >=1 real guest callback for sensor type=$sensorType, got ${samples.size}",
                    samples.isNotEmpty(),
                )
                val latest = samples.last()
                assertTrue("Expected finite sensor values for type=$sensorType", latest.values.all(Float::isFinite))
                assertTrue("Expected positive elapsedRealtimeNanos", latest.receivedElapsedRealtimeNanos > 0L)
            }

            // Log optional virtual sensor availability honestly (never fail if unavailable on image).
            val optionalTypes = listOf(
                Sensor.TYPE_LINEAR_ACCELERATION,
                Sensor.TYPE_GRAVITY,
                Sensor.TYPE_ROTATION_VECTOR,
                Sensor.TYPE_GAME_ROTATION_VECTOR,
            )
            for (sensorType in optionalTypes) {
                val meta = metadata.firstOrNull { it.sensorType == sensorType }
                val samples = sensorCollector.snapshotFor(sensorType)
                Log.i(
                    TAG,
                    "Optional virtual sensor type=$sensorType available=${meta?.available} " +
                        "name=${meta?.name} samples=${samples.size}",
                )
            }

            // Export JSONL trace to app-private files for host collection.
            val exportDir = File(context.filesDir, "observations")
            val exporter = ObservationExporter(exportDir)
            val exported = exporter.exportJsonl(
                clockSample = clockProbe.sample(),
                sensorMetadata = metadata,
                locations = locationCollector.snapshot(),
                sensors = sensorCollector.snapshotAll(),
            )
            Log.i(TAG, "Exported guest observation JSONL: ${exported.absolutePath} (${exported.length()} bytes)")
            assertTrue("Expected non-empty exported JSONL trace", exported.isFile && exported.length() > 0L)
        } finally {
            locationCollector.stop()
            sensorCollector.stop()
        }
    }

    companion object {
        private const val TAG = "ObserverLiveQual"
    }
}
