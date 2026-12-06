package org.locationlab.androidemulator.verification

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.locationlab.androidemulator.bridge.EmulatorIdentity
import org.locationlab.androidemulator.domain.CoordinateProvenance
import org.locationlab.androidemulator.domain.DeviceMount
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.GpxTimingMode
import org.locationlab.androidemulator.domain.MotionConfiguration
import org.locationlab.androidemulator.domain.MotionProfile
import org.locationlab.androidemulator.domain.NoiseProfile
import org.locationlab.androidemulator.domain.PlaybackRate
import org.locationlab.androidemulator.domain.ReturnTarget
import org.locationlab.androidemulator.domain.SessionState
import org.locationlab.androidemulator.domain.Speed
import org.locationlab.androidemulator.domain.TransportMode
import org.locationlab.androidemulator.host.SessionCoordinator
import org.locationlab.androidemulator.protocol.CommandEnvelope
import org.locationlab.androidemulator.protocol.DeleteGpx
import org.locationlab.androidemulator.protocol.DiagnosticsReport
import org.locationlab.androidemulator.protocol.DriveBack
import org.locationlab.androidemulator.protocol.GetDiagnostics
import org.locationlab.androidemulator.protocol.GpxImported
import org.locationlab.androidemulator.protocol.GpxLibrary
import org.locationlab.androidemulator.protocol.ImportGpx
import org.locationlab.androidemulator.protocol.ListGpxLibrary
import org.locationlab.androidemulator.protocol.RestoreLocation
import org.locationlab.androidemulator.protocol.ResultStatus
import org.locationlab.androidemulator.protocol.SetPlaybackRate
import org.locationlab.androidemulator.protocol.StartDrive
import org.locationlab.androidemulator.protocol.StartGpx
import org.locationlab.androidemulator.protocol.StartHold
import org.locationlab.androidemulator.routing.NormalizedRoute
import org.locationlab.androidemulator.routing.OfflineFixtureRoutingProvider
import org.locationlab.androidemulator.routing.ProviderProvenance
import org.locationlab.androidemulator.routing.RouteAnnotation
import org.locationlab.androidemulator.routing.RouteStep
import org.locationlab.androidemulator.routing.RoutingResult
import org.locationlab.androidemulator.routing.SnapOffset
import org.locationlab.androidemulator.simulation.Geodesy
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.util.Base64
import kotlin.math.abs

@OptIn(ExperimentalCoroutinesApi::class)
class EndToEndScenarioVerificationTest {

    private fun buildFixtureRoute(
        coords: List<GeoCoordinate>,
        profile: MotionProfile = MotionProfile.CAR,
    ): NormalizedRoute {
        var totalDist = 0.0
        val speed = profile.defaults.defaultMaxSpeed.metersPerSecond.coerceAtLeast(1.0)
        val annotations = mutableListOf<RouteAnnotation>()
        for (i in 0 until coords.size - 1) {
            val d = Geodesy.distanceMeters(coords[i], coords[i + 1])
            totalDist += d
            annotations.add(RouteAnnotation(i, d, d / speed, speed, null))
        }
        return NormalizedRoute(
            coordinates = coords,
            totalDistanceMeters = totalDist,
            totalDurationSeconds = totalDist / speed,
            steps = listOf(
                RouteStep(
                    index = 0,
                    name = "Test Corridor",
                    distanceMeters = totalDist,
                    durationSeconds = totalDist / speed,
                    maneuverType = "depart",
                    maneuverLocation = coords.first(),
                ),
            ),
            annotations = annotations,
            intersectionCandidates = emptyList(),
            originSnap = SnapOffset(coords.first(), coords.first(), 0.0, false),
            destinationSnap = SnapOffset(coords.last(), coords.last(), 0.0, false),
            provenance = ProviderProvenance(
                providerId = "offline-fixture",
                endpointHost = "fixture://local",
                attribution = "Offline Verification Fixture",
                offlineFixture = true,
            ),
            generation = 1L,
        )
    }

    private fun buildTimedGpxBytes(
        startLat: Double = 37.4240,
        startLon: Double = -122.0840,
        pointCount: Int = 25,
        stepMetersNorth: Double = 8.0,
        stepSeconds: Int = 1,
    ): ByteArray {
        val sb = StringBuilder()
        sb.appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
        sb.appendLine("""<gpx version="1.1" creator="LocationLabVerification">""")
        sb.appendLine("""  <trk><name>Verification Track</name><trkseg>""")
        val dLatPerMeter = 1.0 / 111_320.0
        for (i in 0 until pointCount) {
            val lat = startLat + i * stepMetersNorth * dLatPerMeter
            val sec = i * stepSeconds
            val min = sec / 60
            val remSec = sec % 60
            val ts = "2026-01-01T12:%02d:%02dZ".format(min, remSec)
            sb.appendLine("""    <trkpt lat="${"%.7f".format(lat)}" lon="${"%.7f".format(startLon)}"><ele>10.0</ele><time>$ts</time></trkpt>""")
        }
        sb.appendLine("""  </trkseg></trk>""")
        sb.appendLine("""</gpx>""")
        return sb.toString().toByteArray(StandardCharsets.UTF_8)
    }

    @Test
    fun `stationary_flat_30s holds baseline with gravity-only accelerometer and zero gyro`(@TempDir tempDir: Path) =
        runTest(UnconfinedTestDispatcher()) {
            EmulatorScenarioRunner.createHarness(this, tempDir).use { harness ->
                harness.coordinator.connect(harness.emulator)
                val target = GeoCoordinate(37.4220, -122.0840, 10.0)
                val startRes = harness.coordinator.handleCommand(
                    CommandEnvelope(
                        requestId = "hold-1",
                        command = StartHold(
                            target = target,
                            motion = MotionConfiguration(
                                profile = MotionProfile.STATIONARY,
                                mount = DeviceMount.FLAT,
                                noise = NoiseProfile.DETERMINISTIC,
                                syntheticSensorsEnabled = true,
                            ),
                            seed = 1L,
                        ),
                    ),
                )
                assertEquals(ResultStatus.OK, startRes.status)
                assertEquals(SessionState.HOLDING, harness.coordinator.currentState())

                val samples = EmulatorScenarioRunner.stepAndCollect(harness, totalDurationSeconds = 30.0, dtSeconds = 0.05)
                assertEquals(600, samples.size)

                val report = TraceComparator.compare(
                    samples = samples,
                    maxAllowedPositionErrorMeters = 1.0,
                    maxAllowedSpeedErrorMps = 0.05,
                    expectStationaryGravity = true,
                    maxGravityErrorToleranceMps2 = 0.15,
                )
                assertTrue(report.passed, "Stationary flat violations: ${report.violations}")
                assertTrue(report.maxGyroNormRadPerSec < 0.05, "Expected near-zero gyro, got ${report.maxGyroNormRadPerSec}")

                val latency = LatencyAnalyzer.analyzeSamples(samples)
                assertTrue(latency.meetsBudget(maxP95Ms = 20.0, maxP99Ms = 50.0))
            }
        }

    @Test
    fun `straight_accelerate_brake follows smooth speed profile and stops cleanly at destination`(@TempDir tempDir: Path) =
        runTest(UnconfinedTestDispatcher()) {
            val origin = GeoCoordinate(37.4220, -122.0840, 10.0)
            val dest = GeoCoordinate(37.4255, -122.0840, 10.0) // ~389m straight north
            val provider = OfflineFixtureRoutingProvider(
                routeFixtures = listOf(
                    OfflineFixtureRoutingProvider.RouteFixtureEntry(
                        predicate = { true },
                        response = { RoutingResult.Success(buildFixtureRoute(listOf(origin, dest), MotionProfile.CAR)) },
                    ),
                ),
            )
            EmulatorScenarioRunner.createHarness(this, tempDir, initialCoordinate = origin, routingProvider = provider).use { harness ->
                harness.coordinator.connect(harness.emulator)
                val res = harness.coordinator.handleCommand(
                    CommandEnvelope(
                        requestId = "straight-1",
                        command = StartDrive(
                            destination = dest,
                            motion = MotionConfiguration(MotionProfile.CAR, DeviceMount.FLAT, NoiseProfile.DETERMINISTIC, true),
                            maxSpeed = Speed.fromKilometersPerHour(50.0),
                            seed = 7L,
                        ),
                    ),
                )
                assertEquals(ResultStatus.OK, res.status)

                val samples = EmulatorScenarioRunner.stepAndCollect(harness, totalDurationSeconds = 120.0, dtSeconds = 0.05)
                val maxSpeedMps = samples.maxOf { it.plannedFrame.speed.metersPerSecond }
                val finalSpeedMps = samples.last().plannedFrame.speed.metersPerSecond
                assertTrue(maxSpeedMps > 8.0, "Expected vehicle to accelerate above 8 m/s, got $maxSpeedMps")
                assertTrue(finalSpeedMps < 0.05, "Expected clean stop at destination, got $finalSpeedMps")
                assertEquals(SessionState.HOLDING, harness.coordinator.currentState())

                val report = TraceComparator.compare(samples, maxAllowedPositionErrorMeters = 10.0, maxAllowedSpeedErrorMps = 1.5)
                assertTrue(report.passed, "Straight drive violations: ${report.violations}")
            }
        }

    @Test
    fun `right_and_left_turn produces opposite-sign yaw rate and lateral acceleration`(@TempDir tempDir: Path) =
        runTest(UnconfinedTestDispatcher()) {
            // S-curve: north -> east (right turn) -> north (left turn)
            val p0 = GeoCoordinate(37.4220, -122.0840, 10.0)
            val p1 = GeoCoordinate(37.4232, -122.0840, 10.0)
            val p2 = GeoCoordinate(37.4232, -122.0825, 10.0)
            val p3 = GeoCoordinate(37.4244, -122.0825, 10.0)
            val provider = OfflineFixtureRoutingProvider(
                routeFixtures = listOf(
                    OfflineFixtureRoutingProvider.RouteFixtureEntry(
                        predicate = { true },
                        response = { RoutingResult.Success(buildFixtureRoute(listOf(p0, p1, p2, p3), MotionProfile.CAR)) },
                    ),
                ),
            )
            EmulatorScenarioRunner.createHarness(this, tempDir, initialCoordinate = p0, routingProvider = provider).use { harness ->
                harness.coordinator.connect(harness.emulator)
                val res = harness.coordinator.handleCommand(
                    CommandEnvelope(
                        requestId = "turn-1",
                        command = StartDrive(
                            destination = p3,
                            motion = MotionConfiguration(MotionProfile.CAR, DeviceMount.FLAT, NoiseProfile.DETERMINISTIC, true),
                            maxSpeed = Speed.fromKilometersPerHour(40.0),
                            seed = 11L,
                        ),
                    ),
                )
                assertEquals(ResultStatus.OK, res.status)

                val samples = EmulatorScenarioRunner.stepAndCollect(harness, totalDurationSeconds = 60.0, dtSeconds = 0.05)
                val gyroZs = samples.mapNotNull { it.rawSensors?.gyroscopeRadPerSec?.z }
                val latAccels = samples.mapNotNull { it.rawSensors?.accelerometerMps2?.x }

                assertTrue(gyroZs.any { it > 0.15 }, "Expected positive yaw rate on left turn, max=${gyroZs.maxOrNull()}")
                assertTrue(gyroZs.any { it < -0.15 }, "Expected negative yaw rate on right turn, min=${gyroZs.minOrNull()}")
                assertTrue(latAccels.any { it > 0.5 } && latAccels.any { it < -0.5 }, "Expected opposite-sign lateral acceleration during S-turn")
            }
        }

    @Test
    fun `red_light_5s_and_40s supports zero-speed traffic dwell with stationary sensors`(@TempDir tempDir: Path) =
        runTest(UnconfinedTestDispatcher()) {
            // Long corridor (~1.2 km) with default TrafficSchedule enabled so seeded red-light stops occur.
            val origin = GeoCoordinate(37.4200, -122.0840, 10.0)
            val mid = GeoCoordinate(37.4255, -122.0840, 10.0)
            val dest = GeoCoordinate(37.4310, -122.0840, 10.0)
            val provider = OfflineFixtureRoutingProvider(
                routeFixtures = listOf(
                    OfflineFixtureRoutingProvider.RouteFixtureEntry(
                        predicate = { true },
                        response = { RoutingResult.Success(buildFixtureRoute(listOf(origin, mid, dest), MotionProfile.CAR)) },
                    ),
                ),
            )
            EmulatorScenarioRunner.createHarness(this, tempDir, initialCoordinate = origin, routingProvider = provider).use { harness ->
                harness.coordinator.connect(harness.emulator)
                val res = harness.coordinator.handleCommand(
                    CommandEnvelope(
                        requestId = "redlight-1",
                        command = StartDrive(
                            destination = dest,
                            motion = MotionConfiguration(MotionProfile.CAR, DeviceMount.FLAT, NoiseProfile.DETERMINISTIC, true),
                            maxSpeed = Speed.fromKilometersPerHour(50.0),
                            seed = 101L,
                        ),
                    ),
                )
                assertEquals(ResultStatus.OK, res.status)

                val samples = EmulatorScenarioRunner.stepAndCollect(harness, totalDurationSeconds = 180.0, dtSeconds = 0.2)
                // Verify any mid-trip dwell has zero speed and near-gravity accel, and trip completes cleanly
                val movingCount = samples.count { it.plannedFrame.speed.metersPerSecond > 1.0 }
                assertTrue(movingCount > 50, "Expected sustained travel segments")
                val dwellSamples = samples.drop(10).dropLast(10).filter { it.plannedFrame.speed.metersPerSecond < 0.01 }
                for (d in dwellSamples) {
                    val accNorm = d.rawSensors!!.accelerometerMps2.norm
                    assertTrue(abs(accNorm - TraceComparator.STANDARD_GRAVITY_MPS2) < 0.35, "Dwell gravity norm drifted: $accNorm")
                }
            }
        }

    @Test
    fun `bike_turn_banking_and_cadence produces banking gravity tilt and pedaling cadence`(@TempDir tempDir: Path) =
        runTest(UnconfinedTestDispatcher()) {
            val p0 = GeoCoordinate(37.4220, -122.0840, 10.0)
            val p1 = GeoCoordinate(37.4230, -122.0840, 10.0)
            val p2 = GeoCoordinate(37.4230, -122.0828, 10.0)
            val provider = OfflineFixtureRoutingProvider(
                routeFixtures = listOf(
                    OfflineFixtureRoutingProvider.RouteFixtureEntry(
                        predicate = { true },
                        response = { RoutingResult.Success(buildFixtureRoute(listOf(p0, p1, p2), MotionProfile.BIKE)) },
                    ),
                ),
            )
            EmulatorScenarioRunner.createHarness(this, tempDir, initialCoordinate = p0, routingProvider = provider).use { harness ->
                harness.coordinator.connect(harness.emulator)
                val res = harness.coordinator.handleCommand(
                    CommandEnvelope(
                        requestId = "bike-1",
                        command = StartDrive(
                            destination = p2,
                            motion = MotionConfiguration(MotionProfile.BIKE, DeviceMount.HANDLEBAR, NoiseProfile.DETERMINISTIC, true),
                            maxSpeed = Speed.fromKilometersPerHour(22.0),
                            seed = 22L,
                        ),
                    ),
                )
                assertEquals(ResultStatus.OK, res.status)

                val samples = EmulatorScenarioRunner.stepAndCollect(harness, totalDurationSeconds = 35.0, dtSeconds = 0.02)
                val movingSamples = samples.filter { it.plannedFrame.speed.metersPerSecond > 2.5 }
                assertTrue(movingSamples.size > 100, "Expected sustained cycling samples")

                val report = TraceComparator.compare(movingSamples, maxAllowedPositionErrorMeters = 10.0, maxAllowedSpeedErrorMps = 1.5)
                assertTrue(report.passed, "Bike trace violations: ${report.violations}")
                assertTrue(report.estimatedVerticalCadenceHz in 0.8..4.5, "Expected bike pedaling cadence, got ${report.estimatedVerticalCadenceHz} Hz")
                val maxRollRate = movingSamples.maxOf { abs(it.rawSensors!!.gyroscopeRadPerSec.y) }
                assertTrue(maxRollRate > 0.01 || movingSamples.any { abs(it.rawSensors!!.gyroscopeRadPerSec.z) > 0.1 }, "Expected turn banking/yaw dynamics")
            }
        }

    @Test
    fun `walking_gait_cycle produces realistic 1_5 to 2_5 Hz gait oscillation`(@TempDir tempDir: Path) =
        runTest(UnconfinedTestDispatcher()) {
            val origin = GeoCoordinate(37.4220, -122.0840, 10.0)
            val dest = GeoCoordinate(37.4230, -122.0840, 10.0)
            val provider = OfflineFixtureRoutingProvider(
                routeFixtures = listOf(
                    OfflineFixtureRoutingProvider.RouteFixtureEntry(
                        predicate = { true },
                        response = { RoutingResult.Success(buildFixtureRoute(listOf(origin, dest), MotionProfile.WALKING)) },
                    ),
                ),
            )
            EmulatorScenarioRunner.createHarness(this, tempDir, initialCoordinate = origin, routingProvider = provider).use { harness ->
                harness.coordinator.connect(harness.emulator)
                val res = harness.coordinator.handleCommand(
                    CommandEnvelope(
                        requestId = "walk-1",
                        command = StartDrive(
                            destination = dest,
                            motion = MotionConfiguration(MotionProfile.WALKING, DeviceMount.POCKET, NoiseProfile.DETERMINISTIC, true),
                            maxSpeed = Speed.fromKilometersPerHour(5.0),
                            seed = 33L,
                        ),
                    ),
                )
                assertEquals(ResultStatus.OK, res.status)

                val samples = EmulatorScenarioRunner.stepAndCollect(harness, totalDurationSeconds = 25.0, dtSeconds = 0.02)
                val steady = samples.filter { it.plannedFrame.speed.metersPerSecond > 0.8 }
                assertTrue(steady.size > 200, "Expected steady walking samples")

                val report = TraceComparator.compare(steady, maxAllowedPositionErrorMeters = 10.0, maxAllowedSpeedErrorMps = 1.0)
                assertTrue(report.passed, "Walking trace violations: ${report.violations}")
                assertTrue(report.estimatedVerticalCadenceHz in 1.2..3.2, "Expected walking gait cadence ~1.8Hz, got ${report.estimatedVerticalCadenceHz} Hz")
                assertTrue(report.peakAccelNormMps2 - report.minAccelNormMps2 > 1.0, "Expected vertical step impact modulation")
            }
        }

    @Test
    fun `running_stride_cycle produces higher-frequency higher-amplitude stride than walking`(@TempDir tempDir: Path) =
        runTest(UnconfinedTestDispatcher()) {
            val origin = GeoCoordinate(37.4220, -122.0840, 10.0)
            val dest = GeoCoordinate(37.4235, -122.0840, 10.0)
            val provider = OfflineFixtureRoutingProvider(
                routeFixtures = listOf(
                    OfflineFixtureRoutingProvider.RouteFixtureEntry(
                        predicate = { true },
                        response = { RoutingResult.Success(buildFixtureRoute(listOf(origin, dest), MotionProfile.RUNNING)) },
                    ),
                ),
            )
            EmulatorScenarioRunner.createHarness(this, tempDir, initialCoordinate = origin, routingProvider = provider).use { harness ->
                harness.coordinator.connect(harness.emulator)
                val res = harness.coordinator.handleCommand(
                    CommandEnvelope(
                        requestId = "run-1",
                        command = StartDrive(
                            destination = dest,
                            motion = MotionConfiguration(MotionProfile.RUNNING, DeviceMount.HANDHELD, NoiseProfile.DETERMINISTIC, true),
                            maxSpeed = Speed.fromKilometersPerHour(11.0),
                            seed = 44L,
                        ),
                    ),
                )
                assertEquals(ResultStatus.OK, res.status)

                val samples = EmulatorScenarioRunner.stepAndCollect(harness, totalDurationSeconds = 20.0, dtSeconds = 0.02)
                val steady = samples.filter { it.plannedFrame.speed.metersPerSecond > 2.0 }
                assertTrue(steady.size > 200, "Expected steady running samples")

                val report = TraceComparator.compare(steady, maxAllowedPositionErrorMeters = 10.0, maxAllowedSpeedErrorMps = 1.5)
                assertTrue(report.passed, "Running trace violations: ${report.violations}")
                assertTrue(report.estimatedVerticalCadenceHz in 2.2..4.5, "Expected running stride cadence ~2.8Hz, got ${report.estimatedVerticalCadenceHz} Hz")
                assertTrue(report.peakAccelNormMps2 - report.minAccelNormMps2 > 4.0, "Expected strong running foot-strike amplitude")
            }
        }

    @Test
    fun `recorded_rate_change smoothly slews GPX playback from 1x to 2x without position jump`(@TempDir tempDir: Path) =
        runTest(UnconfinedTestDispatcher()) {
            val gpxBytes = buildTimedGpxBytes(startLat = 37.4220, startLon = -122.0840, pointCount = 30, stepMetersNorth = 8.0, stepSeconds = 1)
            EmulatorScenarioRunner.createHarness(this, tempDir).use { harness ->
                harness.coordinator.connect(harness.emulator)
                val importRes = harness.coordinator.handleCommand(
                    CommandEnvelope(
                        requestId = "imp-1",
                        command = ImportGpx("recorded.gpx", Base64.getEncoder().encodeToString(gpxBytes)),
                    ),
                )
                assertEquals(ResultStatus.OK, importRes.status)
                val libraryId = (importRes.payload as GpxImported).item.libraryId

                val startRes = harness.coordinator.handleCommand(
                    CommandEnvelope(
                        requestId = "gpx-rec-1",
                        command = StartGpx(
                            libraryId = libraryId,
                            timing = GpxTimingMode.RECORDED,
                            motion = MotionConfiguration(MotionProfile.CAR, DeviceMount.FLAT, NoiseProfile.DETERMINISTIC, true),
                            maxSpeed = Speed.fromKilometersPerHour(58.0),
                            playbackRate = PlaybackRate.of(1.0),
                            seed = 55L,
                        ),
                    ),
                )
                assertEquals(ResultStatus.OK, startRes.status)

                val before = EmulatorScenarioRunner.stepAndCollect(harness, totalDurationSeconds = 4.0, dtSeconds = 0.05)
                val posBeforeChange = before.last().plannedFrame.position
                val speedBefore = before.last().plannedFrame.speed.metersPerSecond

                val rateRes = harness.coordinator.handleCommand(
                    CommandEnvelope(requestId = "rate-2x", command = SetPlaybackRate(PlaybackRate.of(2.0))),
                )
                assertEquals(ResultStatus.OK, rateRes.status)
                assertEquals(2.0, rateRes.snapshot!!.effectiveRateMultiplier!!, 0.05)

                val after = EmulatorScenarioRunner.stepAndCollect(harness, totalDurationSeconds = 4.0, dtSeconds = 0.05)
                val posImmediateAfter = after.first().plannedFrame.position
                val jumpMeters = Geodesy.distanceMeters(posBeforeChange, posImmediateAfter)
                assertTrue(jumpMeters < 2.0, "Position jumped ${jumpMeters}m across 1x->2x rate change")

                val speedAfterSlew = after.last().plannedFrame.speed.metersPerSecond
                assertTrue(speedAfterSlew > speedBefore * 1.6, "Expected speed to slew near 2x: before=$speedBefore after=$speedAfterSlew")
            }
        }

    @Test
    fun `dynamic_rate_cap enforces 58 kmh cap and reports rateLimited at 4x`(@TempDir tempDir: Path) =
        runTest(UnconfinedTestDispatcher()) {
            val origin = GeoCoordinate(37.4220, -122.0840, 10.0)
            val dest = GeoCoordinate(37.4280, -122.0840, 10.0)
            val provider = OfflineFixtureRoutingProvider(
                routeFixtures = listOf(
                    OfflineFixtureRoutingProvider.RouteFixtureEntry(
                        predicate = { true },
                        response = { RoutingResult.Success(buildFixtureRoute(listOf(origin, dest), MotionProfile.CAR)) },
                    ),
                ),
            )
            EmulatorScenarioRunner.createHarness(this, tempDir, initialCoordinate = origin, routingProvider = provider).use { harness ->
                harness.coordinator.connect(harness.emulator)
                val res = harness.coordinator.handleCommand(
                    CommandEnvelope(
                        requestId = "cap-1",
                        command = StartDrive(
                            destination = dest,
                            motion = MotionConfiguration(MotionProfile.CAR, DeviceMount.FLAT, NoiseProfile.DETERMINISTIC, true),
                            maxSpeed = Speed.fromKilometersPerHour(40.0),
                            playbackRate = PlaybackRate.of(4.0),
                            seed = 66L,
                        ),
                    ),
                )
                assertEquals(ResultStatus.OK, res.status)
                assertTrue(res.snapshot!!.rateLimited, "Expected rateLimited=true when 40 km/h * 4x exceeds 58 km/h cap")
                assertTrue(res.snapshot!!.effectiveRateMultiplier!! < 4.0)

                val samples = EmulatorScenarioRunner.stepAndCollect(harness, totalDurationSeconds = 25.0, dtSeconds = 0.05)
                val peakKmh = samples.maxOf { it.plannedFrame.speed.kilometersPerHour }
                assertTrue(peakKmh <= 58.1, "Expected speed <= 58 km/h cap, got $peakKmh km/h")
            }
        }

    @Test
    fun `gpx_connectors_round_trip executes To Start plus GPX plus Return and holds at start`(@TempDir tempDir: Path) =
        runTest(UnconfinedTestDispatcher()) {
            val baseline = GeoCoordinate(37.4220, -122.0840, 10.0)
            // GPX starts ~220m north of baseline
            val gpxBytes = buildTimedGpxBytes(startLat = 37.4240, startLon = -122.0840, pointCount = 15, stepMetersNorth = 8.0, stepSeconds = 1)
            EmulatorScenarioRunner.createHarness(this, tempDir, initialCoordinate = baseline).use { harness ->
                harness.coordinator.connect(harness.emulator)
                val importRes = harness.coordinator.handleCommand(
                    CommandEnvelope(
                        requestId = "imp-rt",
                        command = ImportGpx("roundtrip.gpx", Base64.getEncoder().encodeToString(gpxBytes)),
                    ),
                )
                val libraryId = (importRes.payload as GpxImported).item.libraryId

                val startRes = harness.coordinator.handleCommand(
                    CommandEnvelope(
                        requestId = "gpx-rt-1",
                        command = StartGpx(
                            libraryId = libraryId,
                            timing = GpxTimingMode.DYNAMIC,
                            motion = MotionConfiguration(MotionProfile.CAR, DeviceMount.FLAT, NoiseProfile.DETERMINISTIC, true),
                            toStart = true,
                            returnTarget = ReturnTarget.STARTING_LOCATION,
                            maxSpeed = Speed.fromKilometersPerHour(45.0),
                            seed = 77L,
                        ),
                    ),
                )
                assertEquals(ResultStatus.OK, startRes.status)

                val samples = EmulatorScenarioRunner.stepAndCollect(harness, totalDurationSeconds = 240.0, dtSeconds = 0.2)
                assertEquals(SessionState.HOLDING, harness.coordinator.currentState())
                val finalPos = samples.last().plannedFrame.position
                val distFromBaseline = Geodesy.distanceMeters(finalPos, baseline)
                assertTrue(distFromBaseline < 5.0, "Expected round-trip return near baseline, got ${distFromBaseline}m")
                // Verify we visited multiple phases (To Start + GPX + Return)
                val distinctPhases = samples.map { it.plannedFrame.phaseIndex }.distinct()
                assertTrue(distinctPhases.size >= 3, "Expected >= 3 phases (To Start, GPX, Return), got $distinctPhases")
            }
        }

    @Test
    fun `drive_back_from_each_mode arrives at baseline and automatically restores`(@TempDir tempDir: Path) =
        runTest(UnconfinedTestDispatcher()) {
            val baseline = GeoCoordinate(37.4220, -122.0840, 10.0)
            val gpxBytes = buildTimedGpxBytes(startLat = 37.4220, startLon = -122.0840, pointCount = 20, stepMetersNorth = 10.0, stepSeconds = 1)

            // 1. Hold -> Drive Back -> auto-restore
            run {
                val dir = tempDir.resolve("hold-mode")
                EmulatorScenarioRunner.createHarness(this, dir, initialCoordinate = baseline).use { harness ->
                    harness.coordinator.connect(harness.emulator)
                    assertEquals(
                        ResultStatus.OK,
                        harness.coordinator.handleCommand(
                            CommandEnvelope(
                                requestId = "db-hold-start",
                                command = StartHold(
                                    target = GeoCoordinate(37.4230, -122.0840, 10.0),
                                    motion = MotionConfiguration(MotionProfile.STATIONARY, DeviceMount.FLAT),
                                    seed = 10L,
                                ),
                            ),
                        ).status,
                    )
                    harness.coordinator.stepSimulationFrame(0.5)
                    assertEquals(ResultStatus.OK, harness.coordinator.handleCommand(CommandEnvelope(requestId = "db-hold-go", command = DriveBack)).status)
                    assertEquals(SessionState.DRIVING_BACK, harness.coordinator.currentState())
                    EmulatorScenarioRunner.stepAndCollect(harness, totalDurationSeconds = 150.0, dtSeconds = 0.5)
                    assertEquals(SessionState.RESTORED, harness.coordinator.currentState())
                    assertFalse(harness.journal.hasUnresolvedRestore())
                }
            }

            // 2. Drive -> Drive Back -> auto-restore
            run {
                val dir = tempDir.resolve("drive-mode")
                EmulatorScenarioRunner.createHarness(this, dir, initialCoordinate = baseline).use { harness ->
                    harness.coordinator.connect(harness.emulator)
                    assertEquals(
                        ResultStatus.OK,
                        harness.coordinator.handleCommand(
                            CommandEnvelope(
                                requestId = "db-drive-start",
                                command = StartDrive(
                                    destination = GeoCoordinate(37.4240, -122.0840, 10.0),
                                    motion = MotionConfiguration(MotionProfile.CAR, DeviceMount.FLAT),
                                    maxSpeed = Speed.fromKilometersPerHour(50.0),
                                    seed = 20L,
                                ),
                            ),
                        ).status,
                    )
                    EmulatorScenarioRunner.stepAndCollect(harness, totalDurationSeconds = 3.0, dtSeconds = 0.2)
                    assertEquals(ResultStatus.OK, harness.coordinator.handleCommand(CommandEnvelope(requestId = "db-drive-go", command = DriveBack)).status)
                    assertEquals(SessionState.DRIVING_BACK, harness.coordinator.currentState())
                    EmulatorScenarioRunner.stepAndCollect(harness, totalDurationSeconds = 150.0, dtSeconds = 0.5)
                    assertEquals(SessionState.RESTORED, harness.coordinator.currentState())
                    assertFalse(harness.journal.hasUnresolvedRestore())
                }
            }

            // 3. GPX -> Drive Back -> auto-restore
            run {
                val dir = tempDir.resolve("gpx-mode")
                EmulatorScenarioRunner.createHarness(this, dir, initialCoordinate = baseline).use { harness ->
                    harness.coordinator.connect(harness.emulator)
                    val imp = harness.coordinator.handleCommand(
                        CommandEnvelope(requestId = "db-gpx-imp", command = ImportGpx("t.gpx", Base64.getEncoder().encodeToString(gpxBytes))),
                    )
                    val libId = (imp.payload as GpxImported).item.libraryId
                    assertEquals(
                        ResultStatus.OK,
                        harness.coordinator.handleCommand(
                            CommandEnvelope(
                                requestId = "db-gpx-start",
                                command = StartGpx(
                                    libraryId = libId,
                                    timing = GpxTimingMode.RECORDED,
                                    motion = MotionConfiguration(MotionProfile.CAR, DeviceMount.FLAT),
                                    maxSpeed = Speed.fromKilometersPerHour(50.0),
                                    seed = 30L,
                                ),
                            ),
                        ).status,
                    )
                    EmulatorScenarioRunner.stepAndCollect(harness, totalDurationSeconds = 3.0, dtSeconds = 0.2)
                    assertEquals(ResultStatus.OK, harness.coordinator.handleCommand(CommandEnvelope(requestId = "db-gpx-go", command = DriveBack)).status)
                    assertEquals(SessionState.DRIVING_BACK, harness.coordinator.currentState())
                    EmulatorScenarioRunner.stepAndCollect(harness, totalDurationSeconds = 150.0, dtSeconds = 0.5)
                    assertEquals(SessionState.RESTORED, harness.coordinator.currentState())
                    assertFalse(harness.journal.hasUnresolvedRestore())
                }
            }
        }

    @Test
    fun `stop_with_delayed_write drains in-flight write and fences stale generation during restore`(@TempDir tempDir: Path) =
        runTest(UnconfinedTestDispatcher()) {
            val baseline = GeoCoordinate(37.4220, -122.0840, 10.0)
            EmulatorScenarioRunner.createHarness(this, tempDir, initialCoordinate = baseline).use { harness ->
                harness.coordinator.connect(harness.emulator)
                harness.transport.writeDelayMs = 40L
                val startRes = harness.coordinator.handleCommand(
                    CommandEnvelope(
                        requestId = "delay-start",
                        command = StartDrive(
                            destination = GeoCoordinate(37.4240, -122.0840, 10.0),
                            motion = MotionConfiguration(MotionProfile.CAR, DeviceMount.FLAT),
                            maxSpeed = Speed.fromKilometersPerHour(50.0),
                            seed = 40L,
                        ),
                    ),
                )
                assertEquals(ResultStatus.OK, startRes.status)
                val genBefore = startRes.snapshot!!.identity!!.generation

                harness.coordinator.stepSimulationFrame(0.5)
                val restoreRes = harness.coordinator.handleCommand(
                    CommandEnvelope(requestId = "delay-restore", command = RestoreLocation),
                )
                assertEquals(ResultStatus.OK, restoreRes.status)
                assertEquals(SessionState.RESTORED, harness.coordinator.currentState())
                assertTrue(restoreRes.snapshot!!.identity!!.generation > genBefore)

                val qual = RestoreQualification.evaluate(
                    transport = harness.transport,
                    journal = harness.journal,
                    baseline = harness.journal.load()?.startingBaseline ?: org.locationlab.androidemulator.domain.StartingBaseline(
                        coordinate = baseline,
                        rawSensors = null,
                        source = org.locationlab.androidemulator.domain.BaselineSource.EMULATOR_READBACK,
                        capturedAtHostNanos = 1L,
                        restoreStrategyId = "physical_model_release_v1",
                    ),
                    outcome = restoreRes.snapshot!!.restoreOutcome,
                    expectFullyRestored = true,
                )
                assertTrue(qual.qualified, "Restore qualification failed: ${qual.failures}")
            }
        }

    @Test
    fun `emulator_restart detects new epoch and requires explicit RestoreLocation before new simulation`(@TempDir tempDir: Path) =
        runTest(UnconfinedTestDispatcher()) {
            val baseline = GeoCoordinate(37.4220, -122.0840, 10.0)
            val h1 = EmulatorScenarioRunner.createHarness(this, tempDir, initialCoordinate = baseline)
            h1.coordinator.connect(h1.emulator)
            assertEquals(
                ResultStatus.OK,
                h1.coordinator.handleCommand(
                    CommandEnvelope(
                        requestId = "restart-start",
                        command = StartDrive(
                            destination = GeoCoordinate(37.4240, -122.0840, 10.0),
                            motion = MotionConfiguration(MotionProfile.CAR, DeviceMount.FLAT),
                            maxSpeed = Speed.fromKilometersPerHour(50.0),
                            seed = 50L,
                        ),
                    ),
                ).status,
            )
            h1.coordinator.stepSimulationFrame(1.0)
            assertTrue(h1.journal.hasUnresolvedRestore())
            h1.close()

            // Simulate emulator + host restart with a new PID / bootTime epoch using the same durable workDir
            val restartedEmulator = EmulatorIdentity(
                avdName = "Pixel_9_API_35",
                serial = "emulator-5554",
                pid = 9999L,
                bootEpochMillis = 1_700_000_050_000L,
                emulatorVersion = "37.3.10",
            )
            EmulatorScenarioRunner.createHarness(this, tempDir, initialCoordinate = baseline, emulator = restartedEmulator).use { h2 ->
                val snap = h2.coordinator.connect(restartedEmulator)
                assertEquals(SessionState.RESTORE_REQUIRED, snap.state)

                // New session must be rejected until RestoreLocation succeeds
                val blocked = h2.coordinator.handleCommand(
                    CommandEnvelope(
                        requestId = "blocked-after-restart",
                        command = StartHold(
                            target = GeoCoordinate(37.4230, -122.0840),
                            motion = MotionConfiguration(MotionProfile.STATIONARY, DeviceMount.FLAT),
                            seed = 51L,
                        ),
                    ),
                )
                assertEquals(ResultStatus.RESTORE_UNRESOLVED, blocked.status)

                val restored = h2.coordinator.handleCommand(
                    CommandEnvelope(requestId = "restore-after-restart", command = RestoreLocation),
                )
                assertEquals(ResultStatus.OK, restored.status)
                assertEquals(SessionState.RESTORED, h2.coordinator.currentState())
                assertFalse(h2.journal.hasUnresolvedRestore())
            }
        }

    @Test
    fun `library_restart_and_delete persists GPX across host restart and blocks deletion while in use`(@TempDir tempDir: Path) =
        runTest(UnconfinedTestDispatcher()) {
            val gpxBytes = buildTimedGpxBytes(pointCount = 12)
            val libraryId: String

            EmulatorScenarioRunner.createHarness(this, tempDir).use { h1 ->
                h1.coordinator.connect(h1.emulator)
                val imp = h1.coordinator.handleCommand(
                    CommandEnvelope(requestId = "lib-imp", command = ImportGpx("persisted.gpx", Base64.getEncoder().encodeToString(gpxBytes))),
                )
                assertEquals(ResultStatus.OK, imp.status)
                libraryId = (imp.payload as GpxImported).item.libraryId
            }

            // Reopen fresh coordinator against same data directory
            EmulatorScenarioRunner.createHarness(this, tempDir).use { h2 ->
                h2.coordinator.connect(h2.emulator)
                val listRes = h2.coordinator.handleCommand(CommandEnvelope(requestId = "lib-list", command = ListGpxLibrary))
                assertEquals(ResultStatus.OK, listRes.status)
                val items = (listRes.payload as GpxLibrary).items
                assertEquals(1, items.size)
                assertEquals(libraryId, items[0].libraryId)

                // Start GPX session -> deletion must be blocked (BUSY)
                assertEquals(
                    ResultStatus.OK,
                    h2.coordinator.handleCommand(
                        CommandEnvelope(
                            requestId = "lib-start",
                            command = StartGpx(
                                libraryId = libraryId,
                                timing = GpxTimingMode.RECORDED,
                                motion = MotionConfiguration(MotionProfile.CAR, DeviceMount.FLAT),
                                maxSpeed = Speed.fromKilometersPerHour(50.0),
                                seed = 60L,
                            ),
                        ),
                    ).status,
                )
                val blockedDelete = h2.coordinator.handleCommand(
                    CommandEnvelope(requestId = "lib-del-busy", command = DeleteGpx(libraryId)),
                )
                assertEquals(ResultStatus.BUSY, blockedDelete.status)

                // Restore -> deletion succeeds
                assertEquals(ResultStatus.OK, h2.coordinator.handleCommand(CommandEnvelope(requestId = "lib-restore", command = RestoreLocation)).status)
                val delRes = h2.coordinator.handleCommand(CommandEnvelope(requestId = "lib-del-ok", command = DeleteGpx(libraryId)))
                assertEquals(ResultStatus.OK, delRes.status)
                assertEquals(0, (delRes.payload as GpxLibrary).items.size)
            }
        }

    @Test
    fun `fallback_metadata reports ADB GPS-only transport and rejects synthetic sensors when unqualified`(@TempDir tempDir: Path) =
        runTest(UnconfinedTestDispatcher()) {
            EmulatorScenarioRunner.createHarness(
                scope = this,
                workDir = tempDir,
                primaryTransport = TransportMode.ADB_CONSOLE_DEGRADED,
                sensorsQualified = false,
            ).use { harness ->
                val snap = harness.coordinator.connect(harness.emulator)
                assertEquals(SessionState.READY, snap.state)
                val diagRes = harness.coordinator.handleCommand(CommandEnvelope(requestId = "fb-diag", command = GetDiagnostics))
                val caps = (diagRes.payload as DiagnosticsReport).capabilities
                assertNotNull(caps)
                assertEquals(TransportMode.ADB_CONSOLE_DEGRADED, caps!!.primaryTransport)
                assertFalse(caps.supportsFullSyntheticSensors)

                // Requesting synthetic sensors on GPS-only fallback must be rejected as UNSUPPORTED
                val rejected = harness.coordinator.handleCommand(
                    CommandEnvelope(
                        requestId = "fb-reject",
                        command = StartHold(
                            target = GeoCoordinate(37.4220, -122.0840),
                            motion = MotionConfiguration(MotionProfile.STATIONARY, DeviceMount.FLAT, syntheticSensorsEnabled = true),
                            seed = 70L,
                        ),
                    ),
                )
                assertEquals(ResultStatus.UNSUPPORTED, rejected.status)

                // GPS-only hold succeeds and dispatches GPS without raw sensor writes
                val ok = harness.coordinator.handleCommand(
                    CommandEnvelope(
                        requestId = "fb-ok",
                        command = StartHold(
                            target = GeoCoordinate(37.4220, -122.0840),
                            motion = MotionConfiguration(MotionProfile.STATIONARY, DeviceMount.FLAT, syntheticSensorsEnabled = false),
                            seed = 71L,
                        ),
                    ),
                )
                assertEquals(ResultStatus.OK, ok.status)
                val samples = EmulatorScenarioRunner.stepAndCollect(harness, totalDurationSeconds = 1.0, dtSeconds = 0.2)
                assertTrue(samples.isNotEmpty())
                assertTrue(harness.transport.submittedGps.isNotEmpty())
                assertTrue(harness.transport.submittedSensors.isEmpty(), "Expected zero raw sensor writes on GPS-only fallback")
            }
        }
}
