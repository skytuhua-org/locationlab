package org.locationlab.androidemulator.controller

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.locationlab.androidemulator.domain.CoordinateProvenance
import org.locationlab.androidemulator.domain.DeviceMount
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.GpxLibraryItem
import org.locationlab.androidemulator.domain.GpxTimingMode
import org.locationlab.androidemulator.domain.KinematicFrame
import org.locationlab.androidemulator.domain.MotionProfile
import org.locationlab.androidemulator.domain.NoiseProfile
import org.locationlab.androidemulator.domain.PlaybackRate
import org.locationlab.androidemulator.domain.Quaternion
import org.locationlab.androidemulator.domain.SessionIdentity
import org.locationlab.androidemulator.domain.SessionSnapshot
import org.locationlab.androidemulator.domain.SessionState
import org.locationlab.androidemulator.domain.SimulationMode
import org.locationlab.androidemulator.domain.Speed
import org.locationlab.androidemulator.domain.Vec3
import org.locationlab.androidemulator.protocol.BootstrapTicket
import org.locationlab.androidemulator.protocol.CommandEnvelope
import org.locationlab.androidemulator.protocol.CommandResult
import org.locationlab.androidemulator.protocol.ControlCommand
import org.locationlab.androidemulator.protocol.ControlEvent
import org.locationlab.androidemulator.protocol.ControlProtocolJson
import org.locationlab.androidemulator.protocol.DeleteGpx
import org.locationlab.androidemulator.protocol.DiagnosticsReport
import org.locationlab.androidemulator.protocol.GetDiagnostics
import org.locationlab.androidemulator.protocol.GetSnapshot
import org.locationlab.androidemulator.protocol.GpxLibrary
import org.locationlab.androidemulator.protocol.ListGpxLibrary
import org.locationlab.androidemulator.protocol.PreviewRoute
import org.locationlab.androidemulator.protocol.ProtocolVersion
import org.locationlab.androidemulator.protocol.ResultStatus
import org.locationlab.androidemulator.protocol.RoutePreviewResult
import org.locationlab.androidemulator.protocol.StartGpx
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
class ControllerViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var fakeClient: FakeControlClient
    private lateinit var fakeObserved: FakeObservedTelemetrySource

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        fakeClient = FakeControlClient()
        fakeObserved = FakeObservedTelemetrySource()
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `switching motion profiles auto-updates dynamic max speed unless user overrode it`() = runTest {
        val vm = ControllerViewModel(
            client = fakeClient,
            observedTelemetrySource = fakeObserved,
            localeProvider = { Locale.US },
        )
        assertEquals(MotionProfile.CAR, vm.uiState.value.motionProfile)
        assertEquals("58", vm.uiState.value.dynamicMaxSpeedInput)

        vm.selectMotionProfile(MotionProfile.BIKE)
        assertEquals("22", vm.uiState.value.dynamicMaxSpeedInput)
        assertEquals(DeviceMount.HANDLEBAR, vm.uiState.value.deviceMount)

        vm.selectMotionProfile(MotionProfile.WALKING)
        assertEquals("5", vm.uiState.value.dynamicMaxSpeedInput)

        vm.selectMotionProfile(MotionProfile.RUNNING)
        assertEquals("11", vm.uiState.value.dynamicMaxSpeedInput)

        // User overrides speed -> subsequent profile switch preserves override
        vm.updateDynamicMaxSpeedInput("10")
        assertTrue(vm.uiState.value.userOverrodeMaxSpeed)
        vm.selectMotionProfile(MotionProfile.CAR)
        assertEquals("10", vm.uiState.value.dynamicMaxSpeedInput)
    }

    @Test
    fun `gpx defaults to Recorded timing and enforces delete confirmation and active-item guard`() = runTest {
        val item1 = sampleGpxItem("gpx-1", "Commute.gpx")
        val item2 = sampleGpxItem("gpx-2", "Loop.gpx")
        fakeClient.connected = true
        fakeClient.libraryItems = mutableListOf(item1, item2)

        val vm = ControllerViewModel(
            client = fakeClient,
            observedTelemetrySource = fakeObserved,
            localeProvider = { Locale.US },
        )
        assertEquals(GpxTimingMode.RECORDED, vm.uiState.value.gpxTimingMode)

        vm.rehydrateFromHost()
        advanceUntilIdle()
        assertEquals(2, vm.uiState.value.gpxLibrary.size)
        assertEquals("gpx-1", vm.uiState.value.selectedGpxId)

        // Start GPX session with gpx-1
        vm.selectMode(SimulationMode.GPX)
        vm.startSession()
        advanceUntilIdle()
        assertTrue(fakeClient.sentCommands.any { it is StartGpx && it.libraryId == "gpx-1" })

        // Simulate active running snapshot
        vm.applySnapshot(runningSnapshot(SimulationMode.GPX))

        // Deleting active item is blocked
        vm.requestDeleteGpx(item1)
        assertNull(vm.uiState.value.pendingDeleteGpx)
        assertNotNull(vm.uiState.value.errorMessage)

        // Deleting non-active item requires confirmation
        vm.requestDeleteGpx(item2)
        assertEquals(item2, vm.uiState.value.pendingDeleteGpx)
        vm.confirmDeleteGpx()
        advanceUntilIdle()
        assertTrue(fakeClient.sentCommands.any { it is DeleteGpx && it.libraryId == "gpx-2" })
        assertEquals(1, vm.uiState.value.gpxLibrary.size)
    }

    @Test
    fun `diagnostics never copies planned frame into controller-observed fields`() = runTest {
        val vm = ControllerViewModel(
            client = fakeClient,
            observedTelemetrySource = fakeObserved,
            localeProvider = { Locale.US },
        )
        val snapshot = runningSnapshot(SimulationMode.DRIVE)
        vm.applySnapshot(snapshot)

        assertNotNull(vm.uiState.value.snapshot?.plannedFrame)
        assertNull(vm.uiState.value.observedTelemetry.gps)
        assertTrue(vm.uiState.value.observedTelemetry.sensors.isEmpty())
        assertEquals(CONTROLLER_OBSERVED_LABEL, vm.uiState.value.observedTelemetry.sourceLabel)
    }

    @Test
    fun `bootstrap receiver validates single-use tickets and rejects expired or malformed tickets`() = runTest {
        var now = 1_000_000L
        val receiver = BootstrapReceiver(clockMillis = { now })

        // Malformed rejected
        assertTrue(receiver.acceptRawTicket("{not-json") is BootstrapOutcome.Rejected)

        val validTicket = BootstrapTicket(
            ticketId = "secret-ticket-xyz",
            avdEpoch = "emulator-5554:boot-1",
            helperCertificateSha256 = "a".repeat(64),
            guestPort = 18765,
            issuedAtEpochMillis = 995_000L,
            expiresAtEpochMillis = 1_020_000L,
        )
        assertFalse(validTicket.toString().contains("secret-ticket-xyz"))

        val json = ControlProtocolJson.encode(validTicket)
        assertTrue(receiver.acceptRawTicket(json) is BootstrapOutcome.Accepted)
        // Replay rejected
        val replay = receiver.acceptRawTicket(json)
        assertTrue(replay is BootstrapOutcome.Rejected)
        assertFalse((replay as BootstrapOutcome.Rejected).reason.contains("secret-ticket-xyz"))

        // Expired rejected
        now = 2_000_000L
        val expiredTicket = validTicket.copy(ticketId = "another-ticket")
        assertTrue(receiver.acceptTicket(expiredTicket) is BootstrapOutcome.Rejected)
    }

    @Test
    fun `rehydrateFromHost fetches snapshot without issuing start or restore`() = runTest {
        fakeClient.connected = true
        fakeClient.nextSnapshot = runningSnapshot(SimulationMode.DRIVE)
        val vm = ControllerViewModel(
            client = fakeClient,
            observedTelemetrySource = fakeObserved,
            localeProvider = { Locale.US },
        )

        vm.rehydrateFromHost()
        advanceUntilIdle()

        assertEquals(
            listOf(GetSnapshot::class, ListGpxLibrary::class, GetDiagnostics::class),
            fakeClient.sentCommands.map { it::class },
        )
        assertEquals(SessionState.RUNNING, vm.uiState.value.sessionState)
    }

    @Test
    fun `reconnecting and restoring disable drive back and restore with explanation`() = runTest {
        val vm = ControllerViewModel(
            client = fakeClient,
            observedTelemetrySource = fakeObserved,
            localeProvider = { Locale.US },
        )
        val id = SessionIdentity("s1", "epoch-1", 1L, 1L)
        vm.applySnapshot(SessionSnapshot(state = SessionState.RECONNECTING, capturedAtHostNanos = 10L, identity = id))
        assertFalse(vm.uiState.value.canDriveBack)
        assertFalse(vm.uiState.value.canRestoreLocation)
        assertNotNull(vm.uiState.value.disabledActionExplanation)

        vm.applySnapshot(SessionSnapshot(state = SessionState.RESTORING, capturedAtHostNanos = 20L, identity = id))
        assertFalse(vm.uiState.value.canDriveBack)
        assertFalse(vm.uiState.value.canRestoreLocation)
        assertFalse(vm.uiState.value.canStart)
        assertNotNull(vm.uiState.value.disabledActionExplanation)
    }

    @Test
    fun `realistic noise is enabled by default`() = runTest {
        val vm = ControllerViewModel(
            client = fakeClient,
            observedTelemetrySource = fakeObserved,
            localeProvider = { Locale.US },
        )
        assertEquals(NoiseProfile.REALISTIC_NOISE, vm.uiState.value.noiseProfile)
    }

    @Test
    fun `switching profile in Drive mode with destination selected re-previews route`() = runTest {
        fakeClient.connected = true
        val vm = ControllerViewModel(
            client = fakeClient,
            observedTelemetrySource = fakeObserved,
            localeProvider = { Locale.US },
        )
        vm.selectMode(SimulationMode.DRIVE)
        val dest = GeoCoordinate(37.7850, -122.4090, provenance = CoordinateProvenance.USER_SELECTED)
        vm.onMapTap(dest)
        advanceUntilIdle()

        assertEquals(1, fakeClient.sentCommands.filterIsInstance<PreviewRoute>().size)
        assertEquals(MotionProfile.CAR, fakeClient.sentCommands.filterIsInstance<PreviewRoute>().last().profile)

        vm.selectMotionProfile(MotionProfile.BIKE)
        advanceUntilIdle()
        val bikePreviews = fakeClient.sentCommands.filterIsInstance<PreviewRoute>()
        assertEquals(2, bikePreviews.size)
        assertEquals(MotionProfile.BIKE, bikePreviews.last().profile)
        assertEquals(600.0, vm.uiState.value.routePreview?.durationSeconds)

        vm.selectMotionProfile(MotionProfile.WALKING)
        advanceUntilIdle()
        val walkPreviews = fakeClient.sentCommands.filterIsInstance<PreviewRoute>()
        assertEquals(3, walkPreviews.size)
        assertEquals(MotionProfile.WALKING, walkPreviews.last().profile)
        assertEquals(1800.0, vm.uiState.value.routePreview?.durationSeconds)
    }

    @Test
    fun `targeting destination in Drive mode preserves Pin A origin choice`() = runTest {
        fakeClient.connected = true
        val vm = ControllerViewModel(
            client = fakeClient,
            observedTelemetrySource = fakeObserved,
            localeProvider = { Locale.US },
        )
        vm.selectMode(SimulationMode.DRIVE)
        vm.setDriveUseCurrentLocation(false)
        assertFalse(vm.uiState.value.driveUseCurrentLocation)
        assertEquals(DriveTapTarget.ORIGIN, vm.uiState.value.driveTapTarget)

        val originPin = GeoCoordinate(37.7700, -122.4200, provenance = CoordinateProvenance.USER_SELECTED)
        vm.onMapTap(originPin)
        assertEquals(originPin, vm.uiState.value.driveOriginPin)
        assertEquals(DriveTapTarget.DESTINATION, vm.uiState.value.driveTapTarget)

        // Targeting destination card must NOT clobber Pin A mode or origin pin
        vm.targetDriveDestination()
        assertFalse(vm.uiState.value.driveUseCurrentLocation)
        assertEquals(originPin, vm.uiState.value.driveOriginPin)
        assertEquals(DriveTapTarget.DESTINATION, vm.uiState.value.driveTapTarget)

        // Next map tap sets destination while keeping Pin A origin intact
        val destPin = GeoCoordinate(37.7900, -122.4000, provenance = CoordinateProvenance.USER_SELECTED)
        vm.onMapTap(destPin)
        advanceUntilIdle()
        assertEquals(originPin, vm.uiState.value.driveOriginPin)
        assertEquals(destPin, vm.uiState.value.driveDestinationPin)
        assertFalse(vm.uiState.value.driveUseCurrentLocation)
    }

    private fun sampleGpxItem(id: String, name: String) = GpxLibraryItem(
        libraryId = id,
        displayName = name,
        contentSha256 = "b".repeat(64),
        sizeBytes = 1024L,
        importedAtEpochMillis = 1_700_000_000_000L,
        schemaVersion = 1,
        trackCount = 1,
        segmentCount = 1,
        pointCount = 50,
        hasCompleteTimestamps = true,
        recordedDurationSeconds = 120.0,
    )

    private fun runningSnapshot(mode: SimulationMode) = SessionSnapshot(
        state = SessionState.RUNNING,
        capturedAtHostNanos = 100L,
        identity = SessionIdentity("sess-1", "avd-1", 1L, 1L),
        mode = mode,
        requestedRate = PlaybackRate.ONE_X,
        plannedFrame = KinematicFrame(
            executionTimeSeconds = 12.0,
            phaseIndex = 0,
            position = GeoCoordinate(37.7750, -122.4190, provenance = CoordinateProvenance.SIMULATED),
            velocityEnuMps = Vec3(0.0, 10.0, 0.0),
            accelerationEnuMps2 = Vec3.ZERO,
            speed = Speed(10.0),
            courseRadians = 0.0,
            courseRateRadPerSec = 0.0,
            curvaturePerMeter = 0.0,
            attitudeWorldFromBody = Quaternion.IDENTITY,
            angularVelocityBodyRadPerSec = Vec3.ZERO,
        ),
    )

    private class FakeControlClient : ControlClient {
        private val _events = MutableSharedFlow<ControlEvent>()
        override val events: SharedFlow<ControlEvent> = _events

        var connected: Boolean = false
        override val isConnected: Boolean get() = connected

        val sentCommands = mutableListOf<ControlCommand>()
        var libraryItems = mutableListOf<GpxLibraryItem>()
        var nextSnapshot: SessionSnapshot? = null

        override suspend fun connect(ticket: BootstrapTicket): Result<ProtocolVersion> {
            connected = true
            return Result.success(ProtocolVersion.CURRENT)
        }

        override suspend fun send(envelope: CommandEnvelope): CommandResult {
            val cmd = envelope.command
            sentCommands.add(cmd)
            return when (cmd) {
                is ListGpxLibrary -> CommandResult(
                    requestId = envelope.requestId,
                    status = ResultStatus.OK,
                    payload = GpxLibrary(libraryItems.toList()),
                )
                is GetSnapshot -> CommandResult(
                    requestId = envelope.requestId,
                    status = ResultStatus.OK,
                    snapshot = nextSnapshot,
                )
                is GetDiagnostics -> CommandResult(
                    requestId = envelope.requestId,
                    status = ResultStatus.OK,
                    payload = DiagnosticsReport(),
                )
                is PreviewRoute -> {
                    val duration = when (cmd.profile) {
                        MotionProfile.CAR -> 300.0
                        MotionProfile.BIKE -> 600.0
                        MotionProfile.WALKING -> 1800.0
                        MotionProfile.RUNNING -> 900.0
                        MotionProfile.STATIONARY -> 0.0
                    }
                    CommandResult(
                        requestId = envelope.requestId,
                        status = ResultStatus.OK,
                        payload = RoutePreviewResult(
                            geometry = listOf(cmd.origin, cmd.destination),
                            distanceMeters = 2500.0,
                            durationSeconds = duration,
                            attribution = "test",
                        ),
                    )
                }
                is DeleteGpx -> {
                    libraryItems.removeAll { it.libraryId == cmd.libraryId }
                    CommandResult(requestId = envelope.requestId, status = ResultStatus.OK)
                }
                else -> CommandResult(requestId = envelope.requestId, status = ResultStatus.OK)
            }
        }

        override suspend fun disconnect() {
            connected = false
        }
    }

    private class FakeObservedTelemetrySource : ObservedTelemetrySource {
        private val _telemetry = MutableStateFlow(ControllerObservedTelemetry())
        override val telemetry: StateFlow<ControllerObservedTelemetry> = _telemetry
        override fun startForegroundCollection() = Unit
        override fun stopForegroundCollection() = Unit
    }
}
