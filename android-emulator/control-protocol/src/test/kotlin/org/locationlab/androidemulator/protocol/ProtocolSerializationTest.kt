package org.locationlab.androidemulator.protocol

import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.locationlab.androidemulator.domain.AltitudeDatum
import org.locationlab.androidemulator.domain.BaselineSource
import org.locationlab.androidemulator.domain.ChannelAges
import org.locationlab.androidemulator.domain.ChannelCapability
import org.locationlab.androidemulator.domain.ChannelReadback
import org.locationlab.androidemulator.domain.ChannelReceipt
import org.locationlab.androidemulator.domain.CoordinateProvenance
import org.locationlab.androidemulator.domain.DeviceMount
import org.locationlab.androidemulator.domain.EmulatorCapabilities
import org.locationlab.androidemulator.domain.EtaEstimate
import org.locationlab.androidemulator.domain.EtaStatus
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.GpsFix
import org.locationlab.androidemulator.domain.GpxLibraryItem
import org.locationlab.androidemulator.domain.GpxTimingMode
import org.locationlab.androidemulator.domain.GuestObservation
import org.locationlab.androidemulator.domain.KinematicFrame
import org.locationlab.androidemulator.domain.MotionConfiguration
import org.locationlab.androidemulator.domain.MotionProfile
import org.locationlab.androidemulator.domain.NoiseProfile
import org.locationlab.androidemulator.domain.PlaybackRate
import org.locationlab.androidemulator.domain.Quaternion
import org.locationlab.androidemulator.domain.RawSensorFrame
import org.locationlab.androidemulator.domain.ReadbackAvailability
import org.locationlab.androidemulator.domain.RestoreOutcome
import org.locationlab.androidemulator.domain.RestoreStageStatus
import org.locationlab.androidemulator.domain.SensorChannel
import org.locationlab.androidemulator.domain.SessionIdentity
import org.locationlab.androidemulator.domain.SessionSnapshot
import org.locationlab.androidemulator.domain.SessionState
import org.locationlab.androidemulator.domain.SimulationMode
import org.locationlab.androidemulator.domain.Speed
import org.locationlab.androidemulator.domain.SubmissionOutcome
import org.locationlab.androidemulator.domain.TransportMode
import org.locationlab.androidemulator.domain.Vec3

class ProtocolSerializationTest {
    private val coordinate = GeoCoordinate(
        47.6062,
        -122.3321,
        altitudeMeters = 56.0,
        altitudeDatum = AltitudeDatum.MEAN_SEA_LEVEL,
        provenance = CoordinateProvenance.USER_SELECTED,
    )
    private val motion = MotionConfiguration(MotionProfile.CAR)

    @Test
    fun `every control command round trips in an envelope`() {
        val commands = listOf(
            StartHold(coordinate, motion, 1L),
            StartDrive(destination = coordinate, motion = motion, maxSpeed = Speed(10.0), seed = 2L),
            StartGpx("library", timing = GpxTimingMode.RECORDED, motion = motion, maxSpeed = Speed(10.0), seed = 3L),
            Pause,
            Resume,
            SetPlaybackRate(PlaybackRate.fromStep(8)),
            SetMotionProfile(MotionProfile.CAR, DeviceMount.FLAT),
            SetSensorsEnabled(true),
            SetNoiseProfile(NoiseProfile.REALISTIC_NOISE),
            DriveBack,
            RestoreLocation,
            ImportGpx("Track", "PHA+"),
            DeleteGpx("library"),
            ListGpxLibrary,
            SearchPlaces("Seattle", coordinate, 5),
            PreviewRoute(coordinate, GeoCoordinate(48.0, -123.0), MotionProfile.CAR),
            GetSnapshot,
            GetDiagnostics,
        )

        for ((index, command) in commands.withIndex()) {
            val envelope = CommandEnvelope(requestId = "request-$index", command = command)

            assertEquals(envelope, ControlProtocolJson.decodeCommandEnvelope(ControlProtocolJson.encode(envelope)))
        }
    }

    @Test
    fun `start drive uses snake case and encodes speed as meters per second`() {
        val envelope = CommandEnvelope(
            requestId = "drive",
            command = StartDrive(destination = coordinate, motion = motion, maxSpeed = Speed(10.0), seed = 7L),
        )
        val encoded = ControlProtocolJson.encode(envelope)
        val commandJson = ControlProtocolJson.json.parseToJsonElement(encoded).jsonObject.getValue("command").jsonObject

        assertTrue(encoded.contains("\"type\":\"start_drive\""))
        assertEquals(10.0, commandJson.getValue("maxSpeed").jsonPrimitive.double, 0.0)
    }

    @Test
    fun `unknown command type is wrapped in protocol decode exception`() {
        val text = """{"protocolVersion":"1.0.0","requestId":"request","command":{"type":"unknown"}}"""

        assertThrows(ProtocolDecodeException::class.java) {
            ControlProtocolJson.decodeCommandEnvelope(text)
        }
    }

    @Test
    fun `domain validation failures during command decoding are wrapped`() {
        val hold = CommandEnvelope(requestId = "hold", command = StartHold(coordinate, motion, 1L))
        val invalidCoordinate = ControlProtocolJson.encode(hold).replace("\"latitudeDegrees\":47.6062", "\"latitudeDegrees\":91.0")

        assertThrows(ProtocolDecodeException::class.java) {
            ControlProtocolJson.decodeCommandEnvelope(invalidCoordinate)
        }

        val drive = CommandEnvelope(
            requestId = "drive",
            command = StartDrive(destination = coordinate, motion = motion, maxSpeed = Speed(10.0), seed = 1L),
        )
        val stationaryDrive = ControlProtocolJson.encode(drive).replace("\"profile\":\"CAR\"", "\"profile\":\"STATIONARY\"")

        assertThrows(ProtocolDecodeException::class.java) {
            ControlProtocolJson.decodeCommandEnvelope(stationaryDrive)
        }
    }

    @Test
    fun `decoder rejects oversized frames and ignores unknown extra fields`() {
        assertThrows(ProtocolDecodeException::class.java) {
            ControlProtocolJson.decodeCommandEnvelope(" ".repeat(ControlProtocolJson.MAX_FRAME_CHARS + 1))
        }

        val envelope = CommandEnvelope(requestId = "future", command = GetSnapshot)
        val withUnknownField = ControlProtocolJson.encode(envelope).replaceFirst("{", """{"future_field":true,""")

        assertEquals(envelope, ControlProtocolJson.decodeCommandEnvelope(withUnknownField))
    }

    @Test
    fun `command results round trip each payload and populated snapshot`() {
        val snapshot = populatedSnapshot()
        val payloads = listOf(
            GpxImported(gpxItem(), duplicate = false),
            GpxLibrary(listOf(gpxItem())),
            PlaceResults(listOf(PlaceResult("Seattle", coordinate, "Washington"))),
            RoutePreviewResult(1200.0, 300.0, listOf(coordinate, GeoCoordinate(48.0, -123.0)), "Provider"),
            DiagnosticsReport(capabilities(), mapOf("transport" to "grpc")),
        )

        for (payload in payloads) {
            val result = CommandResult("request", ResultStatus.OK, snapshot = snapshot, payload = payload)

            assertEquals(result, ControlProtocolJson.decodeCommandResult(ControlProtocolJson.encode(result)))
        }
    }

    @Test
    fun `every control event round trips`() {
        val snapshot = populatedSnapshot()
        val events = listOf(
            SnapshotUpdated(snapshot),
            CommandCompleted(CommandResult("request", ResultStatus.OK, snapshot = snapshot)),
            LibraryChanged(listOf(gpxItem())),
            Heartbeat(123L),
            ProtocolError("VERSION", "Incompatible protocol."),
        )

        for (event in events) {
            assertEquals(event, ControlProtocolJson.decodeControlEvent(ControlProtocolJson.encode(event)))
        }
    }

    @Test
    fun `bootstrap ticket validates lifetime edges and redacts ticket id`() {
        val ticket = ticket(expiresAt = BootstrapTicket.MAX_LIFETIME_MILLIS)

        assertTrue(ticket.isValidAt(0L))
        assertTrue(ticket.isValidAt(BootstrapTicket.MAX_LIFETIME_MILLIS - 1))
        assertFalse(ticket.isValidAt(BootstrapTicket.MAX_LIFETIME_MILLIS))
        assertFalse(ticket.isValidAt(-1L))
        assertFalse(ticket.toString().contains(ticket.ticketId))
        assertEquals(ticket, ControlProtocolJson.decodeBootstrapTicket(ControlProtocolJson.encode(ticket)))
        assertThrows(IllegalArgumentException::class.java) {
            ticket(expiresAt = BootstrapTicket.MAX_LIFETIME_MILLIS + 1)
        }
    }

    private fun populatedSnapshot(): SessionSnapshot {
        val identity = SessionIdentity("session", "epoch", 2L, 3L)
        val frameIdentity = org.locationlab.androidemulator.domain.FrameIdentity(identity, 4L, 5L)
        val sensorFrame = RawSensorFrame(Vec3(0.0, 0.0, 9.8), Vec3.ZERO, Vec3(0.0, 25.0, -43.0))
        val restored = RestoreOutcome(identity, true, true, true, RestoreStageStatus.SUCCEEDED)

        return SessionSnapshot(
            state = SessionState.RUNNING,
            capturedAtHostNanos = 5L,
            identity = identity,
            mode = SimulationMode.DRIVE,
            motion = motion,
            requestedRate = PlaybackRate.ONE_X,
            effectiveRateMultiplier = 1.0,
            rateLimited = false,
            plannedFrame = KinematicFrame(
                executionTimeSeconds = 1.0,
                phaseIndex = 0,
                position = coordinate,
                velocityEnuMps = Vec3(0.0, 10.0, 0.0),
                accelerationEnuMps2 = Vec3.ZERO,
                speed = Speed(10.0),
                courseRadians = 0.0,
                courseRateRadPerSec = 0.0,
                curvaturePerMeter = 0.0,
                attitudeWorldFromBody = Quaternion.IDENTITY,
                angularVelocityBodyRadPerSec = Vec3.ZERO,
            ),
            latestReceipts = listOf(ChannelReceipt(SensorChannel.GPS, frameIdentity, SubmissionOutcome.ACCEPTED, 5L, 6L)),
            readbacks = listOf(ChannelReadback(SensorChannel.GPS, listOf(47.6062, -122.3321), 6L, ReadbackAvailability.AVAILABLE)),
            observations = listOf(GuestObservation(SensorChannel.GPS, listOf(47.6062, -122.3321), 4L, 7L, 1L)),
            channelAges = listOf(ChannelAges(SensorChannel.GPS, 1L, 2L, 3L)),
            eta = EtaEstimate(EtaStatus.TRAVELING, 30.0, includesModeledStops = true),
            restoreOutcome = restored,
        )
    }

    private fun capabilities() = EmulatorCapabilities(
        emulatorVersion = "35",
        systemImageFingerprint = "fingerprint",
        descriptorSha256 = mapOf("sensor" to "a".repeat(64)),
        primaryTransport = TransportMode.GRPC_CONTROLLER,
        channels = listOf(ChannelCapability(SensorChannel.GPS, TransportMode.GRPC_CONTROLLER, true, true, 10.0)),
        sensorOverrideReleaseQualified = true,
        probedAtHostNanos = 0L,
    )

    private fun gpxItem() = GpxLibraryItem(
        libraryId = "library",
        displayName = "Track",
        contentSha256 = "a".repeat(64),
        sizeBytes = 1L,
        importedAtEpochMillis = 0L,
        schemaVersion = 1,
        trackCount = 1,
        segmentCount = 1,
        pointCount = 2,
        hasCompleteTimestamps = true,
        recordedDurationSeconds = 10.0,
    )

    private fun ticket(expiresAt: Long) = BootstrapTicket(
        ticketId = "secret-ticket-id",
        avdEpoch = "avd-epoch",
        helperCertificateSha256 = "b".repeat(64),
        guestPort = 4444,
        issuedAtEpochMillis = 0L,
        expiresAtEpochMillis = expiresAt,
    )
}
