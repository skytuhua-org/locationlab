package org.locationlab.androidemulator.verification

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.locationlab.androidemulator.bridge.AdbConsoleAdapter
import org.locationlab.androidemulator.bridge.AvdDiscovery
import org.locationlab.androidemulator.bridge.ControllerGrpcAdapter
import org.locationlab.androidemulator.bridge.EmulatorAuthMode
import org.locationlab.androidemulator.bridge.EmulatorAuthentication
import org.locationlab.androidemulator.bridge.EmulatorEndpoint
import org.locationlab.androidemulator.bridge.EmulatorTransport
import org.locationlab.androidemulator.bridge.MonotonicClock
import org.locationlab.androidemulator.bridge.PhysicalModelParameter
import org.locationlab.androidemulator.bridge.PhysicalModelRestoreStrategy
import org.locationlab.androidemulator.bridge.PhysicalModelTarget
import org.locationlab.androidemulator.domain.DeviceMount
import org.locationlab.androidemulator.domain.FrameIdentity
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.GpsFix
import org.locationlab.androidemulator.domain.KinematicFrame
import org.locationlab.androidemulator.domain.MotionConfiguration
import org.locationlab.androidemulator.domain.MotionProfile
import org.locationlab.androidemulator.domain.NoiseProfile
import org.locationlab.androidemulator.domain.Quaternion
import org.locationlab.androidemulator.domain.RawSensorFrame
import org.locationlab.androidemulator.domain.ReadbackAvailability
import org.locationlab.androidemulator.domain.SensorChannel
import org.locationlab.androidemulator.domain.SessionIdentity
import org.locationlab.androidemulator.domain.Speed
import org.locationlab.androidemulator.domain.SubmissionOutcome
import org.locationlab.androidemulator.domain.Vec3
import org.locationlab.androidemulator.simulation.SensorSynthesizer
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.time.Instant
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.system.exitProcess

private data class ProbeResult(
    val id: String,
    val status: String, // PASS, WARN, FAIL
    val detail: String,
    val metrics: Map<String, String> = emptyMap(),
)

/**
 * Live M0/M7 qualification harness executed against a real booted official Android Emulator AVD.
 *
 * Exercises:
 * 1. AVD discovery + capability probe (gRPC when token/port discovered, plus adb emu console).
 * 2. Baseline capture before first mutation.
 * 3. Stationary flat + GPS fix write/readback verification.
 * 4. 10 m/s speed & bearing round-trip probe.
 * 5. Multi-modal 50 Hz burst probes (Car, Bike, Walking, Running) using SensorSynthesizer.
 * 6. Sensor override release & physical-model pose-response restoration verification (M0 gate).
 * 7. Official `adb emu` console fallback probe.
 */
fun main(args: Array<String>) {
    val outputIdx = args.indexOf("--output")
    val outputDir: Path = if (outputIdx >= 0 && outputIdx + 1 < args.size) {
        Paths.get(args[outputIdx + 1])
    } else {
        Paths.get("build", "evidence")
    }
    Files.createDirectories(outputDir)

    val results = mutableListOf<ProbeResult>()
    val discovery = AvdDiscovery()
    val sdk = discovery.discoverSdk()
    val emulators = discovery.discoverRunningEmulators()

    println("=== LocationLab Live Android Emulator Qualification ===")
    println("Timestamp: ${Instant.now()}")
    println("SDK root: ${sdk?.sdkRoot ?: "not found"}")
    println("Discovered emulators: ${emulators.size}")

    if (emulators.isEmpty()) {
        results += ProbeResult(
            id = "avd_discovery",
            status = "FAIL",
            detail = "No running Android Emulator AVD discovered via adb / pid_*.ini.",
        )
        writeReports(outputDir, results, mapOf("sdkRoot" to (sdk?.sdkRoot?.toString() ?: "none")))
        exitProcess(1)
    }

    val target = emulators.first()
    val identity = target.identity
    val meta = linkedMapOf(
        "timestamp" to Instant.now().toString(),
        "osName" to System.getProperty("os.name", "unknown"),
        "osArch" to System.getProperty("os.arch", "unknown"),
        "avdName" to identity.avdName,
        "serial" to identity.serial,
        "emulatorVersion" to identity.emulatorVersion,
        "systemImageFingerprint" to identity.systemImageFingerprint,
        "grpcPort" to (identity.grpcPort?.toString() ?: "none"),
        "hasGrpcToken" to (!target.grpcToken.isNullOrBlank()).toString(),
    )
    results += ProbeResult(
        id = "avd_discovery",
        status = "PASS",
        detail = "Discovered AVD=${identity.avdName} serial=${identity.serial} grpcPort=${identity.grpcPort}",
        metrics = mapOf(
            "serial" to identity.serial,
            "grpcPort" to (identity.grpcPort?.toString() ?: "none"),
        ),
    )

    val grpcPort = identity.grpcPort
    val grpcToken = target.grpcToken
    val adbExec = sdk?.adbExecutable?.toString() ?: "adb"

    runBlocking {
        // Primary transport: official gRPC if discovered with auth token; otherwise adb console.
        val grpcTransport: ControllerGrpcAdapter? = if (grpcPort != null && !grpcToken.isNullOrBlank()) {
            val endpoint = EmulatorEndpoint("127.0.0.1", grpcPort)
            val auth = EmulatorAuthentication(
                endpoint = endpoint,
                mode = EmulatorAuthMode.STATIC_BEARER_TOKEN,
                staticBearerToken = grpcToken,
            )
            ControllerGrpcAdapter(endpoint = endpoint, authentication = auth)
        } else {
            null
        }

        val adbTransport = AdbConsoleAdapter(
            serial = identity.serial,
            adbExecutable = adbExec,
        )

        try {
            val primary: EmulatorTransport = grpcTransport ?: adbTransport
            val transportName = if (grpcTransport != null) "GRPC_OFFICIAL" else "ADB_CONSOLE_DEGRADED"
            meta["selectedTransport"] = transportName

            // Probe 1: Capability probe
            val caps = primary.probe(identity)
            val writableRaw = caps.channels.filter { it.channel.isRequiredRaw && it.writable }.map { it.channel }
            val capPass = writableRaw.size == 3
            results += ProbeResult(
                id = "capability_probe",
                status = if (capPass) "PASS" else "FAIL",
                detail = "transport=${caps.primaryTransport}, version=${caps.emulatorVersion}, writableRaw=$writableRaw",
                metrics = mapOf(
                    "transport" to caps.primaryTransport.name,
                    "emulatorVersion" to caps.emulatorVersion,
                    "writableRawChannels" to writableRaw.size.toString(),
                ),
            )

            // Probe 2: Baseline capture before first mutation
            val restoreStrategy = PhysicalModelRestoreStrategy(barrierDelayMs = 100L, stabilityReadCount = 2)
            val fallbackCoord = GeoCoordinate(latitudeDegrees = 37.4220, longitudeDegrees = -122.0840, altitudeMeters = 10.0)
            val baselineCapture = restoreStrategy.captureBaseline(
                transport = primary,
                capabilities = caps,
                developerEstablishedFallback = fallbackCoord,
            )
            if (baselineCapture == null) {
                results += ProbeResult(
                    id = "baseline_capture",
                    status = "FAIL",
                    detail = "Could not capture starting baseline.",
                )
                return@runBlocking
            }
            results += ProbeResult(
                id = "baseline_capture",
                status = "PASS",
                detail = "Captured baseline from ${baselineCapture.baseline.source}: " +
                    "lat=${baselineCapture.baseline.coordinate.latitudeDegrees}, " +
                    "lon=${baselineCapture.baseline.coordinate.longitudeDegrees}, " +
                    "physicalModelCaptured=${baselineCapture.physicalModel != null}",
            )

            val session = SessionIdentity(
                sessionId = "live-qual-${System.currentTimeMillis()}",
                emulatorEpoch = identity.emulatorEpoch,
                generation = 1L,
                timelineRevision = 1L,
            )
            var seq = 0L
            fun nextFrame(): FrameIdentity = FrameIdentity(
                session = session,
                sequence = ++seq,
                plannedHostTimeNanos = MonotonicClock.SYSTEM.nanoTime().coerceAtLeast(0L),
            )

            // Probe 3: Stationary flat + GPS fix write/readback
            val stationaryGps = GpsFix(
                coordinate = GeoCoordinate(37.4220, -122.0840, altitudeMeters = 10.0),
                speed = Speed.ZERO,
                bearingDegrees = 0.0,
                satellites = 8,
            )
            val stationarySensors = RawSensorFrame(
                accelerometerMps2 = Vec3(0.0, 0.0, SensorSynthesizer.GRAVITY_MPS2),
                gyroscopeRadPerSec = Vec3.ZERO,
                magneticFieldMicrotesla = SensorSynthesizer.DEFAULT_MAGNETIC_FIELD_ENU_UT,
            )
            val gpsReceipt = primary.applyGps(nextFrame(), stationaryGps)
            val sensorReceipts = primary.applySensors(nextFrame(), stationarySensors)
            delay(200L)
            val readback = primary.readBack(
                setOf(
                    SensorChannel.GPS,
                    SensorChannel.ACCELEROMETER,
                    SensorChannel.GYROSCOPE,
                    SensorChannel.MAGNETOMETER,
                ),
            ).associateBy { it.channel }

            val accelRb = readback[SensorChannel.ACCELEROMETER]
            val gyroRb = readback[SensorChannel.GYROSCOPE]
            val magRb = readback[SensorChannel.MAGNETOMETER]
            val accelErr = accelRb?.values?.takeIf { it.size >= 3 }?.let {
                Vec3(it[0], it[1], it[2] - SensorSynthesizer.GRAVITY_MPS2).norm
            }
            val gyroErr = gyroRb?.values?.takeIf { it.size >= 3 }?.let {
                Vec3(it[0], it[1], it[2]).norm
            }
            val magErr = magRb?.values?.takeIf { it.size >= 3 }?.let {
                (Vec3(it[0], it[1], it[2]) - SensorSynthesizer.DEFAULT_MAGNETIC_FIELD_ENU_UT).norm
            }
            val statOk = gpsReceipt.outcome == SubmissionOutcome.ACCEPTED &&
                sensorReceipts.all { it.outcome == SubmissionOutcome.ACCEPTED } &&
                (accelErr != null && accelErr <= 0.15) &&
                (gyroErr != null && gyroErr <= 0.02) &&
                (magErr != null && magErr <= 0.5)
            results += ProbeResult(
                id = "stationary_flat_write_readback",
                status = if (statOk) "PASS" else "FAIL",
                detail = "gps=${gpsReceipt.outcome}, accelErr=${fmt(accelErr)} m/s^2, gyroErr=${fmt(gyroErr)} rad/s, magErr=${fmt(magErr)} uT",
                metrics = mapOf(
                    "accelErrMps2" to fmt(accelErr),
                    "gyroErrRadPerSec" to fmt(gyroErr),
                    "magErrMicrotesla" to fmt(magErr),
                ),
            )

            // Probe 4: 10 m/s speed & bearing round-trip (gRPC)
            if (grpcTransport != null) {
                val movingGps = GpsFix(
                    coordinate = GeoCoordinate(37.4225, -122.0835, altitudeMeters = 12.0),
                    speed = Speed.fromMetersPerSecond(10.0),
                    bearingDegrees = 90.0,
                    satellites = 10,
                )
                val mvReceipt = grpcTransport.applyGps(nextFrame(), movingGps)
                delay(200L)
                val gpsRb = grpcTransport.readBack(setOf(SensorChannel.GPS)).firstOrNull()
                val rbLat = gpsRb?.values?.getOrNull(0)
                val rbLon = gpsRb?.values?.getOrNull(1)
                val rbSpeed = gpsRb?.values?.getOrNull(3)
                val rbBearing = gpsRb?.values?.getOrNull(4)
                val latOk = rbLat != null && abs(rbLat - 37.4225) < 1e-4
                val lonOk = rbLon != null && abs(rbLon - (-122.0835)) < 1e-4
                val speedOk = rbSpeed != null && abs(rbSpeed - 10.0) < 0.5
                val bearingOk = rbBearing != null && abs(rbBearing - 90.0) < 3.0
                val mvOk = mvReceipt.outcome == SubmissionOutcome.ACCEPTED && latOk && lonOk && speedOk && bearingOk
                results += ProbeResult(
                    id = "grpc_gps_10mps_roundtrip",
                    status = if (mvOk) "PASS" else "WARN",
                    detail = "outcome=${mvReceipt.outcome}, lat=${fmt(rbLat)}, lon=${fmt(rbLon)}, speed=${fmt(rbSpeed)} m/s, bearing=${fmt(rbBearing)} deg",
                    metrics = mapOf(
                        "readbackSpeedMps" to fmt(rbSpeed),
                        "readbackBearingDeg" to fmt(rbBearing),
                    ),
                )
            }

            // Probe 5: Multi-modal 50 Hz sensor synthesis & injection burst (Car, Bike, Walking, Running)
            val profilesToProbe = listOf(
                Triple(MotionProfile.CAR, 10.0, 0.1),     // 10 m/s right turn R=100m
                Triple(MotionProfile.BIKE, 6.0, 0.25),    // 6 m/s banked turn + pedal cadence
                Triple(MotionProfile.WALKING, 1.4, 0.0),  // 1.4 m/s walking gait
                Triple(MotionProfile.RUNNING, 3.0, 0.0),  // 3.0 m/s running stride
            )
            val burstLatenciesMs = mutableListOf<Double>()
            var totalAccepted = 0
            var totalAttempted = 0
            val burstFramesPerProfile = if (grpcTransport != null) 25 else 5
            val stepDelayMs = if (grpcTransport != null) 20L else 200L

            for ((profile, speedMps, courseRate) in profilesToProbe) {
                val cfg = MotionConfiguration(
                    profile = profile,
                    mount = DeviceMount.FLAT,
                    noise = NoiseProfile.DETERMINISTIC,
                )
                var prevQ: Quaternion? = null
                for (i in 0 until burstFramesPerProfile) {
                    val t = i * (stepDelayMs / 1000.0)
                    val psi = (courseRate * t).mod(2.0 * Math.PI)
                    val latAccel = speedMps * courseRate
                    val accelEnu = Vec3(latAccel * cos(psi), -latAccel * sin(psi), 0.0)
                    val velEnu = Vec3(speedMps * sin(psi), speedMps * cos(psi), 0.0)
                    val kf = KinematicFrame(
                        executionTimeSeconds = t,
                        phaseIndex = 0,
                        position = GeoCoordinate(37.4220, -122.0840, 10.0),
                        velocityEnuMps = velEnu,
                        accelerationEnuMps2 = accelEnu,
                        speed = Speed.fromMetersPerSecond(speedMps),
                        courseRadians = psi,
                        courseRateRadPerSec = courseRate,
                        curvaturePerMeter = if (speedMps > 0.0) courseRate / speedMps else 0.0,
                        attitudeWorldFromBody = Quaternion.fromCourseClockwiseFromNorth(psi),
                        angularVelocityBodyRadPerSec = Vec3(0.0, 0.0, -courseRate),
                    )
                    val synth = SensorSynthesizer.synthesize(kf, cfg, seed = 42L, previousAttitude = prevQ)
                    prevQ = synth.attitudeWorldFromBody
                    val startNs = MonotonicClock.SYSTEM.nanoTime()
                    val receipts = primary.applySensors(nextFrame(), synth.raw)
                    val elapsedMs = (MonotonicClock.SYSTEM.nanoTime() - startNs) / 1_000_000.0
                    burstLatenciesMs += elapsedMs
                    totalAttempted += receipts.size
                    totalAccepted += receipts.count { it.outcome == SubmissionOutcome.ACCEPTED }
                }
            }
            val sortedLat = burstLatenciesMs.sorted()
            val p95Ms = if (sortedLat.isNotEmpty()) sortedLat[((sortedLat.size - 1) * 0.95).toInt()] else Double.NaN
            val p50Ms = if (sortedLat.isNotEmpty()) sortedLat[sortedLat.size / 2] else Double.NaN
            val burstOk = totalAccepted == totalAttempted && totalAccepted > 0
            results += ProbeResult(
                id = "multimodal_sensor_burst",
                status = if (burstOk) "PASS" else "FAIL",
                detail = "profiles=[CAR,BIKE,WALKING,RUNNING], accepted=$totalAccepted/$totalAttempted, p50=${fmt(p50Ms)} ms, p95=${fmt(p95Ms)} ms",
                metrics = mapOf(
                    "acceptedChannels" to totalAccepted.toString(),
                    "attemptedChannels" to totalAttempted.toString(),
                    "p50BundleMs" to fmt(p50Ms),
                    "p95BundleMs" to fmt(p95Ms),
                ),
            )

            // Probe 6: Restore & Sensor Override Release verification (M0 critical gate)
            val restoreRes = restoreStrategy.releaseAndRestore(
                transport = primary,
                frame = nextFrame(),
                baseline = baselineCapture.baseline,
                physicalModel = baselineCapture.physicalModel,
                sensorsWereActive = true,
            )
            // Independently test whether a subsequent physical-model rotation affects accelerometer readback.
            var poseResponseObserved = false
            var poseDetail = "skipped (no gRPC)"
            if (grpcTransport != null) {
                val beforeRot = grpcTransport.readBack(setOf(SensorChannel.ACCELEROMETER)).firstOrNull()?.values
                val rotStatus = grpcTransport.setPhysicalModel(
                    PhysicalModelParameter(PhysicalModelTarget.ROTATION, listOf(0.0, 90.0, 0.0)),
                )
                delay(250L)
                val afterRot = grpcTransport.readBack(setOf(SensorChannel.ACCELEROMETER)).firstOrNull()?.values
                // Restore rotation back to baseline [0, 0, 0]
                grpcTransport.setPhysicalModel(
                    PhysicalModelParameter(
                        PhysicalModelTarget.ROTATION,
                        baselineCapture.physicalModel?.rotation ?: listOf(0.0, 0.0, 0.0),
                    ),
                )
                delay(150L)
                if (beforeRot != null && afterRot != null && beforeRot.size >= 3 && afterRot.size >= 3) {
                    val delta = Vec3(
                        afterRot[0] - beforeRot[0],
                        afterRot[1] - beforeRot[1],
                        afterRot[2] - beforeRot[2],
                    ).norm
                    poseResponseObserved = delta > 1.0
                    poseDetail = "rotStatus=$rotStatus, accelDelta=${fmt(delta)} m/s^2"
                } else {
                    poseDetail = "rotStatus=$rotStatus, readback unavailable"
                }
            }
            val restoreStatus = when {
                restoreRes.locationRestored && restoreRes.sensorValuesRestored && poseResponseObserved -> "PASS"
                restoreRes.locationRestored && restoreRes.sensorValuesRestored -> "WARN"
                else -> "FAIL"
            }
            results += ProbeResult(
                id = "restore_and_override_release",
                status = restoreStatus,
                detail = "locRestored=${restoreRes.locationRestored}, sensorRestored=${restoreRes.sensorValuesRestored}, " +
                    "overrideReleased=${restoreRes.overrideReleaseVerified}, poseResponse=$poseResponseObserved ($poseDetail), " +
                    "uncertainty=${restoreRes.residualUncertainty}",
                metrics = mapOf(
                    "locationRestored" to restoreRes.locationRestored.toString(),
                    "sensorValuesRestored" to restoreRes.sensorValuesRestored.toString(),
                    "poseResponseObserved" to poseResponseObserved.toString(),
                ),
            )

            // Probe 7: Official `adb emu` console fallback probe
            val adbCaps = adbTransport.probe(identity)
            val adbGpsReceipt = adbTransport.applyGps(nextFrame(), stationaryGps)
            val adbSensorReceipts = adbTransport.applySensors(nextFrame(), stationarySensors)
            val adbOk = adbGpsReceipt.outcome == SubmissionOutcome.ACCEPTED &&
                adbSensorReceipts.all { it.outcome == SubmissionOutcome.ACCEPTED } &&
                !adbTransport.bearingMetadataSupported
            results += ProbeResult(
                id = "adb_console_fallback",
                status = if (adbOk) "PASS" else "FAIL",
                detail = "transport=${adbCaps.primaryTransport}, gps=${adbGpsReceipt.outcome}, " +
                    "sensorsAccepted=${adbSensorReceipts.count { it.outcome == SubmissionOutcome.ACCEPTED }}/${adbSensorReceipts.size}, " +
                    "bearingClaimed=${adbTransport.bearingMetadataSupported}",
            )
        } finally {
            grpcTransport?.close()
            adbTransport.close()
        }
    }

    writeReports(outputDir, results, meta)

    println("\n=== Qualification Summary ===")
    results.forEach { r ->
        println("[${r.status}] ${r.id}: ${r.detail}")
    }
    val failures = results.filter { it.status == "FAIL" }
    if (failures.isNotEmpty()) {
        System.err.println("Qualification FAILED (${failures.size} failed probe(s)).")
        exitProcess(1)
    }
    println("Qualification complete (${results.count { it.status == "PASS" }} PASS, ${results.count { it.status == "WARN" }} WARN, 0 FAIL).")
}

private fun fmt(value: Double?): String =
    if (value == null || !value.isFinite()) "n/a" else String.format(Locale.US, "%.4f", value)

private fun jsonEscape(s: String): String =
    s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")

private fun writeReports(outputDir: Path, results: List<ProbeResult>, meta: Map<String, String>) {
    val json = buildString {
        appendLine("{")
        appendLine("  \"metadata\": {")
        meta.entries.forEachIndexed { idx, (k, v) ->
            val comma = if (idx < meta.size - 1) "," else ""
            appendLine("    \"${jsonEscape(k)}\": \"${jsonEscape(v)}\"$comma")
        }
        appendLine("  },")
        appendLine("  \"probes\": [")
        results.forEachIndexed { idx, r ->
            val comma = if (idx < results.size - 1) "," else ""
            appendLine("    {")
            appendLine("      \"id\": \"${jsonEscape(r.id)}\",")
            appendLine("      \"status\": \"${jsonEscape(r.status)}\",")
            appendLine("      \"detail\": \"${jsonEscape(r.detail)}\"")
            appendLine("    }$comma")
        }
        appendLine("  ]")
        appendLine("}")
    }
    Files.writeString(outputDir.resolve("qualification-report.json"), json)

    val md = buildString {
        appendLine("# LocationLab Live Android Emulator Qualification Report")
        appendLine()
        meta.forEach { (k, v) -> appendLine("- **$k**: `$v`") }
        appendLine()
        appendLine("| Probe | Status | Detail |")
        appendLine("|---|---|---|")
        results.forEach { r ->
            appendLine("| `${r.id}` | **${r.status}** | ${r.detail} |")
        }
    }
    Files.writeString(outputDir.resolve("qualification-report.md"), md)
}
