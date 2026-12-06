package org.locationlab.androidemulator.host

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.locationlab.androidemulator.bridge.EmulatorAuthException
import org.locationlab.androidemulator.bridge.EmulatorIdentity
import org.locationlab.androidemulator.bridge.EmulatorTransport
import org.locationlab.androidemulator.bridge.PhysicalModelParameter
import org.locationlab.androidemulator.bridge.PhysicalModelStatus
import org.locationlab.androidemulator.bridge.PhysicalModelTarget
import org.locationlab.androidemulator.bridge.SubprocessResult
import org.locationlab.androidemulator.bridge.SubprocessRunner
import org.locationlab.androidemulator.domain.ChannelReadback
import org.locationlab.androidemulator.domain.ChannelReceipt
import org.locationlab.androidemulator.domain.EmulatorCapabilities
import org.locationlab.androidemulator.domain.FrameIdentity
import org.locationlab.androidemulator.domain.GpsFix
import org.locationlab.androidemulator.domain.RawSensorFrame
import org.locationlab.androidemulator.domain.SensorChannel
import org.locationlab.androidemulator.domain.SubmissionOutcome
import org.locationlab.androidemulator.domain.TransportMode
import org.locationlab.androidemulator.protocol.CommandEnvelope
import org.locationlab.androidemulator.protocol.ControlProtocolJson
import org.locationlab.androidemulator.protocol.GetSnapshot
import org.locationlab.androidemulator.protocol.ResultStatus
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.nio.file.Path

class ControllerBootstrapSecurityTest {

    @Test
    fun `enforces single-use 30s ticket, rejects replay, expiry, wrong AVD, and wrong fingerprint`() {
        var nowMs = 1_700_000_000_000L
        val adbCommands = mutableListOf<List<String>>()
        val bootstrap = ControllerBootstrap(
            subprocessRunner = SubprocessRunner { cmd, _ ->
                adbCommands += cmd
                SubprocessResult(0, "", "")
            },
            wallClockMillis = { nowMs },
        )

        // ADB reverse setup
        assertTrue(bootstrap.setupAdbReverse("emulator-5554", guestPort = 18554, hostPort = 28554))
        assertEquals(listOf("adb", "-s", "emulator-5554", "reverse", "tcp:18554", "tcp:28554"), adbCommands[0])

        val ticket = bootstrap.issueTicket(avdEpoch = "Pixel_9@emulator-5554#pid=1#boot=100", guestPort = 18554)
        assertFalse(ticket.toString().contains(ticket.ticketId))

        // Wrong AVD epoch rejected without consuming ticket
        val wrongAvd = bootstrap.redeemTicket(ticket.ticketId, "Other@emulator-5556#pid=2#boot=200", bootstrap.helperCertificateSha256)
        assertTrue(wrongAvd is BootstrapRedemptionResult.Rejected)
        assertEquals(BootstrapRejectionReason.WRONG_AVD_EPOCH, (wrongAvd as BootstrapRedemptionResult.Rejected).reason)

        // Wrong pinned fingerprint rejected
        val wrongFp = bootstrap.redeemTicket(ticket.ticketId, ticket.avdEpoch, "a".repeat(64))
        assertEquals(BootstrapRejectionReason.FINGERPRINT_MISMATCH, (wrongFp as BootstrapRedemptionResult.Rejected).reason)

        // First valid redemption succeeds
        val ok = bootstrap.redeemTicket(ticket.ticketId, ticket.avdEpoch, bootstrap.helperCertificateSha256)
        assertTrue(ok is BootstrapRedemptionResult.Authenticated)
        val sessionToken = (ok as BootstrapRedemptionResult.Authenticated).sessionToken
        assertFalse(sessionToken.toString().contains(sessionToken.tokenValue))
        assertTrue(bootstrap.isValidSessionToken(sessionToken.tokenValue, ticket.avdEpoch))

        // Replay of the same ticket is rejected
        val replay = bootstrap.redeemTicket(ticket.ticketId, ticket.avdEpoch, bootstrap.helperCertificateSha256)
        assertEquals(BootstrapRejectionReason.ALREADY_USED, (replay as BootstrapRedemptionResult.Rejected).reason)

        // Expired ticket (>30s) is rejected
        val expiringTicket = bootstrap.issueTicket(avdEpoch = ticket.avdEpoch, guestPort = 18554, lifetimeMillis = 30_000L)
        nowMs += 30_001L
        val expired = bootstrap.redeemTicket(expiringTicket.ticketId, ticket.avdEpoch, bootstrap.helperCertificateSha256)
        assertEquals(BootstrapRejectionReason.EXPIRED, (expired as BootstrapRedemptionResult.Rejected).reason)
    }

    @Test
    fun `control server enforces loopback bind and authenticated ticket handshake`(@TempDir tempDir: Path) = runTest {
        val journal = RecoveryJournal(tempDir.resolve("journal.json"))
        val gpxRepo = GpxLibraryRepository(tempDir.resolve("gpx"))
        val bootstrap = ControllerBootstrap()
        val transport = object : EmulatorTransport {
            override suspend fun probe(identity: EmulatorIdentity) = EmulatorCapabilities(
                "37.3.10", "fp", emptyMap(), TransportMode.GRPC_CONTROLLER, emptyList(), true, 1L,
            )
            override suspend fun applyGps(frame: FrameIdentity, fix: GpsFix, deadlineMs: Long) =
                ChannelReceipt(SensorChannel.GPS, frame, SubmissionOutcome.ACCEPTED, 1L, 2L)
            override suspend fun applySensors(frame: FrameIdentity, sensors: RawSensorFrame, deadlineMs: Long) = emptyList<ChannelReceipt>()
            override suspend fun readBack(channels: Set<SensorChannel>, deadlineMs: Long) = emptyList<ChannelReadback>()
            override suspend fun getPhysicalModel(target: PhysicalModelTarget, deadlineMs: Long) =
                PhysicalModelParameter(target, emptyList(), PhysicalModelStatus.OK)
            override suspend fun setPhysicalModel(parameter: PhysicalModelParameter, deadlineMs: Long) = PhysicalModelStatus.OK
            override fun close() = Unit
        }
        val coordinator = SessionCoordinator(this, transport, journal, gpxRepo)

        // Non-loopback bind host must be rejected
        assertThrows(EmulatorAuthException::class.java) {
            ControlServer(this, coordinator, bootstrap, bindHost = "0.0.0.0", requestedPort = 0)
        }

        val server = ControlServer(this, coordinator, bootstrap, bindHost = "127.0.0.1", requestedPort = 0)
        val port = server.start()
        assertTrue(port > 0)

        val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
        val ticket = bootstrap.issueTicket("avd-epoch-1", guestPort = port)

        // Valid ticket authenticates and allows GetSnapshot
        Socket("127.0.0.1", port).use { sock ->
            val writer = BufferedWriter(OutputStreamWriter(sock.getOutputStream(), StandardCharsets.UTF_8))
            val reader = BufferedReader(InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8))

            val authReq = ControlAuthRequest(
                ticketId = ticket.ticketId,
                avdEpoch = ticket.avdEpoch,
                helperCertificateSha256 = bootstrap.helperCertificateSha256,
            )
            writer.write(json.encodeToString(ControlAuthRequest.serializer(), authReq))
            writer.newLine()
            writer.flush()

            val authResp = json.decodeFromString(ControlAuthResponse.serializer(), reader.readLine())
            assertTrue(authResp.authenticated)
            assertNotNull(authResp.sessionToken)

            val cmdLine = ControlProtocolJson.encode(CommandEnvelope(requestId = "snap-1", command = GetSnapshot))
            writer.write(cmdLine)
            writer.newLine()
            writer.flush()

            val result = ControlProtocolJson.decodeCommandResult(reader.readLine())
            assertEquals(ResultStatus.OK, result.status)
            assertNotNull(result.snapshot)
        }

        // Replaying the same ticket on a second connection is rejected
        Socket("127.0.0.1", port).use { sock ->
            val writer = BufferedWriter(OutputStreamWriter(sock.getOutputStream(), StandardCharsets.UTF_8))
            val reader = BufferedReader(InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8))

            val replayReq = ControlAuthRequest(
                ticketId = ticket.ticketId,
                avdEpoch = ticket.avdEpoch,
                helperCertificateSha256 = bootstrap.helperCertificateSha256,
            )
            writer.write(json.encodeToString(ControlAuthRequest.serializer(), replayReq))
            writer.newLine()
            writer.flush()

            val authResp = json.decodeFromString(ControlAuthResponse.serializer(), reader.readLine())
            assertFalse(authResp.authenticated)
            assertEquals("ALREADY_USED", authResp.errorCode)
        }

        server.close()
        gpxRepo.close()
    }

    @Test
    fun `AvdOwnerLock enforces single owner per AVD`(@TempDir tempDir: Path) {
        val lock1 = AvdOwnerLock.tryAcquire(tempDir, "Pixel_9_API_35")
        assertNotNull(lock1)

        // Second acquire in same JVM/host for same AVD must fail
        val lock2 = AvdOwnerLock.tryAcquire(tempDir, "Pixel_9_API_35")
        assertNull(lock2)

        lock1!!.close()

        // After release, re-acquire succeeds
        val lock3 = AvdOwnerLock.tryAcquire(tempDir, "Pixel_9_API_35")
        assertNotNull(lock3)
        lock3!!.close()
    }
}
