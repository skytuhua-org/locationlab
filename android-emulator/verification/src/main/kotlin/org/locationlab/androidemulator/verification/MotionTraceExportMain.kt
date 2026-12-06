package org.locationlab.androidemulator.verification

import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.MotionConfiguration
import org.locationlab.androidemulator.domain.MotionProfile
import org.locationlab.androidemulator.domain.NoiseProfile
import org.locationlab.androidemulator.domain.Quaternion
import org.locationlab.androidemulator.domain.SessionIdentity
import org.locationlab.androidemulator.simulation.SensorSynthesizer
import org.locationlab.androidemulator.simulation.TimelineCompiler
import org.locationlab.androidemulator.simulation.TrafficScheduleConfig
import java.io.BufferedWriter
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Locale

/**
 * Exports 20-second, 50 Hz REALISTIC_NOISE IMU + speed CSV traces for all 5 [MotionProfile]s
 * using the real [TimelineCompiler] and [SensorSynthesizer] pipeline for external HAR validation.
 */
object MotionTraceExporter {
    const val SAMPLE_RATE_HZ: Double = 50.0
    const val DURATION_SECONDS: Double = 20.0
    const val WARMUP_SECONDS: Double = 12.0
    const val DEFAULT_SEED: Long = 20260405L
    private const val METERS_PER_DEGREE_LAT = 111_320.0

    fun exportAll(outputDir: Path, seed: Long = DEFAULT_SEED): Map<MotionProfile, Path> {
        Files.createDirectories(outputDir)
        val outputs = linkedMapOf<MotionProfile, Path>()
        for (profile in MotionProfile.entries) {
            val file = outputDir.resolve("${profile.name.lowercase(Locale.US)}.csv")
            exportProfile(profile, file, seed)
            outputs[profile] = file
        }
        return outputs
    }

    fun exportProfile(profile: MotionProfile, outputFile: Path, seed: Long = DEFAULT_SEED) {
        val motion = MotionConfiguration(
            profile = profile,
            mount = profile.defaults.defaultMount,
            noise = NoiseProfile.REALISTIC_NOISE,
            syntheticSensorsEnabled = true,
        )
        val origin = GeoCoordinate(37.4220, -122.0840, 10.0)
        val identity = SessionIdentity(
            sessionId = "har-export-${profile.name.lowercase(Locale.US)}",
            emulatorEpoch = "har-epoch-1",
            generation = 1L,
            timelineRevision = 1L,
        )

        val (timeline, startTimeSeconds) = if (profile == MotionProfile.STATIONARY) {
            TimelineCompiler.compileHold(
                identity = identity,
                target = origin,
                motion = motion,
                seed = seed,
            ) to 0.0
        } else {
            val cruiseSpeedMps = profile.defaults.defaultMaxSpeed.metersPerSecond
            val totalCorridorMeters = (cruiseSpeedMps * (WARMUP_SECONDS + DURATION_SECONDS + 30.0)).coerceAtLeast(250.0)
            val destination = GeoCoordinate(
                latitudeDegrees = origin.latitudeDegrees + totalCorridorMeters / METERS_PER_DEGREE_LAT,
                longitudeDegrees = origin.longitudeDegrees,
                altitudeMeters = origin.altitudeMeters,
            )
            TimelineCompiler.compileDrive(
                identity = identity,
                routeVertices = listOf(origin, destination),
                motion = motion,
                seed = seed,
                maxSpeed = profile.defaults.defaultMaxSpeed,
                trafficConfig = TrafficScheduleConfig(selectionProbability = 0.0),
            ) to WARMUP_SECONDS
        }

        val sampleCount = (DURATION_SECONDS * SAMPLE_RATE_HZ).toInt()
        val dt = 1.0 / SAMPLE_RATE_HZ
        var prevAttitude: Quaternion? = null

        Files.newBufferedWriter(outputFile, StandardCharsets.UTF_8).use { writer: BufferedWriter ->
            writer.write("time_s,ax,ay,az,gx,gy,gz,mx,my,mz,speed_mps\n")
            for (i in 0 until sampleCount) {
                val relT = i * dt
                val frame = timeline.sample(startTimeSeconds + relT)
                val synth = SensorSynthesizer.synthesize(
                    frame = frame,
                    motion = motion,
                    seed = seed,
                    deliveryRateHz = SAMPLE_RATE_HZ,
                    previousAttitude = prevAttitude,
                )
                prevAttitude = synth.attitudeWorldFromBody
                val a = synth.raw.accelerometerMps2
                val g = synth.raw.gyroscopeRadPerSec
                val m = synth.raw.magneticFieldMicrotesla
                writer.write(
                    String.format(
                        Locale.US,
                        "%.4f,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f\n",
                        relT,
                        a.x, a.y, a.z,
                        g.x, g.y, g.z,
                        m.x, m.y, m.z,
                        frame.speed.metersPerSecond,
                    ),
                )
            }
        }
    }
}

fun main(args: Array<String>) {
    var outputDir = Paths.get("build", "har-traces")
    var seed = MotionTraceExporter.DEFAULT_SEED
    var idx = 0
    while (idx < args.size) {
        when (args[idx]) {
            "--output", "-o" -> if (idx + 1 < args.size) {
                outputDir = Paths.get(args[++idx])
            }
            "--seed" -> if (idx + 1 < args.size) {
                seed = args[++idx].toLong()
            }
        }
        idx++
    }
    val exported = MotionTraceExporter.exportAll(outputDir, seed)
    println("Exported ${exported.size} 50 Hz REALISTIC_NOISE traces to ${outputDir.toAbsolutePath()}:")
    for ((profile, path) in exported) {
        println("  - ${profile.name}: ${path.fileName}")
    }
}
