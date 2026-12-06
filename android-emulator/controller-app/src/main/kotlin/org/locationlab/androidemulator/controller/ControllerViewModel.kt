package org.locationlab.androidemulator.controller

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.locationlab.androidemulator.domain.CoordinateProvenance
import org.locationlab.androidemulator.domain.DeviceMount
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.GpxLibraryItem
import org.locationlab.androidemulator.domain.GpxTimingMode
import org.locationlab.androidemulator.domain.MotionConfiguration
import org.locationlab.androidemulator.domain.MotionProfile
import org.locationlab.androidemulator.domain.NoiseProfile
import org.locationlab.androidemulator.domain.PlaybackRate
import org.locationlab.androidemulator.domain.ReturnTarget
import org.locationlab.androidemulator.domain.SessionSnapshot
import org.locationlab.androidemulator.domain.SessionState
import org.locationlab.androidemulator.domain.SimulationMode
import org.locationlab.androidemulator.domain.Speed
import org.locationlab.androidemulator.protocol.CommandCompleted
import org.locationlab.androidemulator.protocol.CommandEnvelope
import org.locationlab.androidemulator.protocol.CommandResult
import org.locationlab.androidemulator.protocol.ControlCommand
import org.locationlab.androidemulator.protocol.DeleteGpx
import org.locationlab.androidemulator.protocol.DiagnosticsReport
import org.locationlab.androidemulator.protocol.DriveBack
import org.locationlab.androidemulator.protocol.GetDiagnostics
import org.locationlab.androidemulator.protocol.GetSnapshot
import org.locationlab.androidemulator.protocol.GpxImported
import org.locationlab.androidemulator.protocol.GpxLibrary
import org.locationlab.androidemulator.protocol.ImportGpx
import org.locationlab.androidemulator.protocol.LibraryChanged
import org.locationlab.androidemulator.protocol.ListGpxLibrary
import org.locationlab.androidemulator.protocol.Pause
import org.locationlab.androidemulator.protocol.PlaceResult
import org.locationlab.androidemulator.protocol.PlaceResults
import org.locationlab.androidemulator.protocol.PreviewRoute
import org.locationlab.androidemulator.protocol.ProtocolError
import org.locationlab.androidemulator.protocol.RestoreLocation
import org.locationlab.androidemulator.protocol.ResultStatus
import org.locationlab.androidemulator.protocol.Resume
import org.locationlab.androidemulator.protocol.RoutePreviewResult
import org.locationlab.androidemulator.protocol.SearchPlaces
import org.locationlab.androidemulator.protocol.SetMotionProfile
import org.locationlab.androidemulator.protocol.SetNoiseProfile
import org.locationlab.androidemulator.protocol.SetPlaybackRate
import org.locationlab.androidemulator.protocol.SetSensorsEnabled
import org.locationlab.androidemulator.protocol.SnapshotUpdated
import org.locationlab.androidemulator.protocol.StartDrive
import org.locationlab.androidemulator.protocol.StartGpx
import org.locationlab.androidemulator.protocol.StartHold
import java.util.Base64
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

enum class MapStyleOption(val label: String, val styleUrl: String?) {
    STREETS("Streets", "https://tiles.openfreemap.org/styles/liberty"),
    SATELLITE("Light", "https://tiles.openfreemap.org/styles/positron"),
    OFFLINE_GRID("Grid", null),
}

enum class DriveTapTarget {
    ORIGIN,
    DESTINATION,
}

data class ControllerUiState(
    val selectedMode: SimulationMode = SimulationMode.HOLD,
    val snapshot: SessionSnapshot? = null,
    val diagnosticsReport: DiagnosticsReport? = null,
    val observedTelemetry: ControllerObservedTelemetry = ControllerObservedTelemetry(),
    val connected: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    // Hold mode inputs
    val holdQuery: String = "",
    val holdSearchResults: List<PlaceResult> = emptyList(),
    val selectedHoldPin: GeoCoordinate? = GeoCoordinate(
        latitudeDegrees = 37.7749,
        longitudeDegrees = -122.4194,
        provenance = CoordinateProvenance.USER_SELECTED,
    ),
    // Drive mode inputs
    val driveUseCurrentLocation: Boolean = true,
    val driveOriginPin: GeoCoordinate? = null,
    val driveTapTarget: DriveTapTarget = DriveTapTarget.DESTINATION,
    val driveDestinationQuery: String = "",
    val driveDestinationResults: List<PlaceResult> = emptyList(),
    val driveDestinationPin: GeoCoordinate? = null,
    val routePreview: RoutePreviewResult? = null,
    // GPX mode inputs
    val gpxLibrary: List<GpxLibraryItem> = emptyList(),
    val selectedGpxId: String? = null,
    val activeGpxId: String? = null,
    val pendingDeleteGpx: GpxLibraryItem? = null,
    val gpxTimingMode: GpxTimingMode = GpxTimingMode.RECORDED,
    val dynamicMaxSpeedInput: String = "58",
    val dynamicMaxSpeedError: String? = null,
    val userOverrodeMaxSpeed: Boolean = false,
    val gpxToStart: Boolean = false,
    val gpxReturnEnabled: Boolean = false,
    val gpxReturnTarget: ReturnTarget = ReturnTarget.STARTING_LOCATION,
    // Motion & sensors
    val motionProfile: MotionProfile = MotionProfile.CAR,
    val deviceMount: DeviceMount = MotionProfile.CAR.defaults.defaultMount,
    val syntheticSensorsEnabled: Boolean = true,
    val noiseProfile: NoiseProfile = NoiseProfile.REALISTIC_NOISE,
    val playbackRate: PlaybackRate = PlaybackRate.ONE_X,
    // Sheet & map UI state
    val sheetExpanded: Boolean = true,
    val showDiagnostics: Boolean = false,
    val mapStyle: MapStyleOption = MapStyleOption.STREETS,
    val manualPanActive: Boolean = false,
) {
    val sessionState: SessionState
        get() = snapshot?.state ?: if (connected) SessionState.READY else SessionState.DISCONNECTED

    val isSessionActive: Boolean
        get() = sessionState.isActiveSimulation || sessionState == SessionState.PREPARING

    val arePreparationInputsLocked: Boolean
        get() = isSessionActive

    val isMovingMode: Boolean
        get() = selectedMode == SimulationMode.DRIVE || selectedMode == SimulationMode.GPX

    val isStationaryIndicatorVisible: Boolean
        get() = selectedMode == SimulationMode.HOLD ||
            sessionState == SessionState.HOLDING ||
            sessionState == SessionState.PAUSED ||
            snapshot?.plannedFrame?.isStationary == true

    val isRestoreOrReconnectBusy: Boolean
        get() = sessionState == SessionState.RECONNECTING || sessionState == SessionState.RESTORING

    val isStartBlockedByRestore: Boolean
        get() = sessionState == SessionState.RESTORE_REQUIRED ||
            sessionState == SessionState.RESTORE_UNCONFIRMED ||
            sessionState == SessionState.RESTORING

    val canStart: Boolean
        get() = !isSessionActive && !isStartBlockedByRestore && !isRestoreOrReconnectBusy

    val canDriveBack: Boolean
        get() = sessionState.isActiveSimulation && !isRestoreOrReconnectBusy

    val canRestoreLocation: Boolean
        get() = (sessionState.isActiveSimulation ||
            sessionState == SessionState.RESTORE_REQUIRED ||
            sessionState == SessionState.RESTORE_UNCONFIRMED) && !isRestoreOrReconnectBusy

    val currentSpeedMps: Double
        get() = snapshot?.plannedFrame?.speed?.metersPerSecond ?: 0.0

    val statusBadgeText: String
        get() = conservativeStatusLabel(sessionState)

    val disabledActionExplanation: String?
        get() = when (sessionState) {
            SessionState.RECONNECTING -> "Actions paused while reconnecting to host."
            SessionState.RESTORING -> "Actions disabled while restoring starting location."
            SessionState.RESTORE_REQUIRED -> "Restore Location required before starting a new session."
            SessionState.RESTORE_UNCONFIRMED -> "Previous restore unconfirmed; retry Restore Location."
            else -> null
        }

    companion object {
        val SELECTABLE_MOVING_PROFILES: List<MotionProfile> = listOf(
            MotionProfile.CAR,
            MotionProfile.BIKE,
            MotionProfile.WALKING,
            MotionProfile.RUNNING,
        )

        fun conservativeStatusLabel(state: SessionState): String = when (state) {
            SessionState.DISCONNECTED -> "Disconnected"
            SessionState.DISCOVERING -> "Discovering"
            SessionState.READY -> "Ready"
            SessionState.PREPARING -> "Preparing"
            SessionState.RUNNING -> "Running"
            SessionState.HOLDING -> "Holding"
            SessionState.PAUSED -> "Paused"
            SessionState.DRIVING_BACK -> "Driving Back"
            SessionState.RECONNECTING -> "Reconnecting"
            SessionState.RESTORE_REQUIRED -> "Restore required"
            SessionState.RESTORING -> "Restoring"
            SessionState.RESTORED -> "Restored"
            SessionState.RESTORE_UNCONFIRMED -> "Restore unconfirmed"
        }
    }
}

class ControllerViewModel(
    private val client: ControlClient = LoopbackControlClient(),
    private val bootstrapReceiver: BootstrapReceiver = BootstrapReceiver(),
    private val observedTelemetrySource: ObservedTelemetrySource? = null,
    private val localeProvider: () -> Locale = Locale::getDefault,
    private val seedProvider: () -> Long = { 42L },
) : ViewModel() {

    private val _uiState = MutableStateFlow(ControllerUiState())
    val uiState: StateFlow<ControllerUiState> = _uiState.asStateFlow()

    private val requestCounter = AtomicLong(0L)
    private var userPickedHoldPin = false
    private var routePreviewJob: Job? = null

    init {
        viewModelScope.launch {
            client.events.collect { event ->
                when (event) {
                    is SnapshotUpdated -> applySnapshot(event.snapshot)
                    is LibraryChanged -> _uiState.update { it.copy(gpxLibrary = event.items) }
                    is ProtocolError -> _uiState.update { it.copy(errorMessage = event.message) }
                    is CommandCompleted -> event.result.snapshot?.let(::applySnapshot)
                    else -> Unit
                }
            }
        }
        observedTelemetrySource?.let { source ->
            viewModelScope.launch {
                source.telemetry.collect { observed ->
                    // Strictly controller-observed telemetry; never derived from host planned frames.
                    _uiState.update { state ->
                        val seededPin = if (!userPickedHoldPin && !state.isSessionActive && observed.gps != null) {
                            observed.gps.coordinate
                        } else {
                            state.selectedHoldPin
                        }
                        state.copy(
                            observedTelemetry = observed,
                            selectedHoldPin = seededPin,
                        )
                    }
                }
            }
        }
    }

    fun handleBootstrapIntent(rawTicketJson: String?) {
        when (val outcome = bootstrapReceiver.acceptRawTicket(rawTicketJson)) {
            is BootstrapOutcome.Rejected -> {
                _uiState.update { it.copy(errorMessage = outcome.reason) }
            }
            is BootstrapOutcome.Accepted -> {
                viewModelScope.launch {
                    val result = client.connect(outcome.ticket)
                    if (result.isSuccess) {
                        _uiState.update {
                            it.copy(
                                connected = true,
                                errorMessage = null,
                                statusMessage = "Connected (${result.getOrThrow()})",
                            )
                        }
                        rehydrateFromHost()
                    } else {
                        _uiState.update {
                            it.copy(
                                connected = false,
                                errorMessage = result.exceptionOrNull()?.message ?: "Host connection failed.",
                            )
                        }
                    }
                }
            }
        }
    }

    /**
     * Rehydrates host snapshot, library, and diagnostics on Activity recreation
     * without issuing any start or reset command that would alter the starting baseline.
     */
    fun rehydrateFromHost() {
        if (!client.isConnected) return
        viewModelScope.launch {
            val snapRes = dispatch(GetSnapshot)
            snapRes.snapshot?.let(::applySnapshot)
            val libRes = dispatch(ListGpxLibrary)
            (libRes.payload as? GpxLibrary)?.let { library ->
                _uiState.update { state ->
                    val validSelection = state.selectedGpxId?.takeIf { id -> library.items.any { it.libraryId == id } }
                        ?: library.items.firstOrNull()?.libraryId
                    state.copy(gpxLibrary = library.items, selectedGpxId = validSelection)
                }
            }
            val diagRes = dispatch(GetDiagnostics)
            (diagRes.payload as? DiagnosticsReport)?.let { report ->
                _uiState.update { it.copy(diagnosticsReport = report) }
            }
        }
    }

    fun selectMode(mode: SimulationMode) {
        if (_uiState.value.arePreparationInputsLocked) return
        _uiState.update { it.copy(selectedMode = mode, errorMessage = null) }
    }

    fun toggleSheetExpanded() {
        _uiState.update { it.copy(sheetExpanded = !it.sheetExpanded) }
    }

    fun setShowDiagnostics(show: Boolean) {
        _uiState.update { it.copy(showDiagnostics = show, sheetExpanded = true) }
        if (show && client.isConnected) {
            viewModelScope.launch {
                val res = dispatch(GetDiagnostics)
                (res.payload as? DiagnosticsReport)?.let { report ->
                    _uiState.update { it.copy(diagnosticsReport = report) }
                }
            }
        }
    }

    fun cycleMapStyle() {
        val entries = MapStyleOption.entries
        _uiState.update { state ->
            val next = entries[(entries.indexOf(state.mapStyle) + 1) % entries.size]
            state.copy(mapStyle = next)
        }
    }

    fun onUserMapPan() {
        _uiState.update { it.copy(manualPanActive = true) }
    }

    fun onRecenterMap() {
        _uiState.update { it.copy(manualPanActive = false) }
    }

    fun onMapTap(coordinate: GeoCoordinate) {
        val current = _uiState.value
        if (current.arePreparationInputsLocked) return
        when (current.selectedMode) {
            SimulationMode.HOLD -> {
                userPickedHoldPin = true
                _uiState.update { it.copy(selectedHoldPin = coordinate, errorMessage = null) }
            }
            SimulationMode.DRIVE -> {
                if (!current.driveUseCurrentLocation &&
                    (current.driveTapTarget == DriveTapTarget.ORIGIN || current.driveOriginPin == null)
                ) {
                    _uiState.update {
                        it.copy(
                            driveOriginPin = coordinate,
                            driveTapTarget = DriveTapTarget.DESTINATION,
                            errorMessage = null,
                        )
                    }
                    requestRoutePreviewIfReady()
                } else {
                    _uiState.update { it.copy(driveDestinationPin = coordinate, errorMessage = null) }
                    requestRoutePreviewIfReady()
                }
            }
            SimulationMode.GPX -> Unit
        }
    }

    // Hold inputs
    fun updateHoldQuery(query: String) {
        _uiState.update { it.copy(holdQuery = query) }
    }

    fun searchHoldPlaces() {
        val query = _uiState.value.holdQuery.trim()
        if (query.isEmpty()) return
        viewModelScope.launch {
            val res = dispatch(SearchPlaces(query = query, near = _uiState.value.selectedHoldPin))
            (res.payload as? PlaceResults)?.let { results ->
                _uiState.update { it.copy(holdSearchResults = results.results) }
            }
        }
    }

    fun selectHoldPlace(place: PlaceResult) {
        if (_uiState.value.arePreparationInputsLocked) return
        _uiState.update {
            it.copy(
                selectedHoldPin = place.coordinate,
                holdQuery = place.name,
                holdSearchResults = emptyList(),
                manualPanActive = false,
            )
        }
    }

    // Drive inputs
    fun setDriveUseCurrentLocation(useCurrent: Boolean) {
        if (_uiState.value.arePreparationInputsLocked) return
        _uiState.update {
            it.copy(
                driveUseCurrentLocation = useCurrent,
                driveOriginPin = if (useCurrent) null else it.driveOriginPin ?: it.selectedHoldPin,
                driveTapTarget = if (useCurrent) DriveTapTarget.DESTINATION else DriveTapTarget.ORIGIN,
            )
        }
        requestRoutePreviewIfReady()
    }

    fun targetDriveOrigin() {
        if (_uiState.value.arePreparationInputsLocked) return
        _uiState.update {
            it.copy(
                driveUseCurrentLocation = false,
                driveTapTarget = DriveTapTarget.ORIGIN,
            )
        }
    }

    fun targetDriveDestination() {
        if (_uiState.value.arePreparationInputsLocked) return
        _uiState.update {
            it.copy(driveTapTarget = DriveTapTarget.DESTINATION)
        }
    }

    fun updateDriveDestinationQuery(query: String) {
        _uiState.update { it.copy(driveDestinationQuery = query) }
    }

    fun searchDriveDestination() {
        val query = _uiState.value.driveDestinationQuery.trim()
        if (query.isEmpty()) return
        viewModelScope.launch {
            val res = dispatch(SearchPlaces(query = query, near = _uiState.value.driveOriginPin))
            (res.payload as? PlaceResults)?.let { results ->
                _uiState.update { it.copy(driveDestinationResults = results.results) }
            }
        }
    }

    fun selectDriveDestination(place: PlaceResult) {
        if (_uiState.value.arePreparationInputsLocked) return
        _uiState.update {
            it.copy(
                driveDestinationPin = place.coordinate,
                driveDestinationQuery = place.name,
                driveDestinationResults = emptyList(),
                manualPanActive = false,
            )
        }
        requestRoutePreviewIfReady()
    }

    private fun requestRoutePreviewIfReady() {
        val state = _uiState.value
        val origin = state.driveOriginPin ?: state.observedTelemetry.gps?.coordinate ?: state.selectedHoldPin ?: return
        val dest = state.driveDestinationPin ?: return
        if (!client.isConnected || !state.motionProfile.isMoving) return
        routePreviewJob?.cancel()
        routePreviewJob = viewModelScope.launch {
            val res = dispatch(PreviewRoute(origin = origin, destination = dest, profile = state.motionProfile))
            (res.payload as? RoutePreviewResult)?.let { preview ->
                _uiState.update { it.copy(routePreview = preview) }
            }
        }
    }

    // GPX inputs
    fun selectGpxItem(libraryId: String) {
        if (_uiState.value.arePreparationInputsLocked) return
        _uiState.update { it.copy(selectedGpxId = libraryId, errorMessage = null) }
    }

    fun importGpxBytes(displayName: String, bytes: ByteArray) {
        if (bytes.isEmpty()) {
            _uiState.update { it.copy(errorMessage = "Selected GPX file is empty.") }
            return
        }
        if (bytes.size > GpxLibraryItem.MAX_FILE_BYTES) {
            _uiState.update { it.copy(errorMessage = "GPX file exceeds the 20 MB size limit.") }
            return
        }
        val cleanName = displayName.substringAfterLast('/').substringAfterLast('\\').ifBlank { "Imported.gpx" }
        val encoded = Base64.getEncoder().encodeToString(bytes)
        viewModelScope.launch {
            val res = dispatch(ImportGpx(displayName = cleanName, contentBase64 = encoded))
            if (res.status == ResultStatus.OK) {
                (res.payload as? GpxImported)?.let { imported ->
                    _uiState.update { state ->
                        val updated = if (state.gpxLibrary.any { it.libraryId == imported.item.libraryId }) {
                            state.gpxLibrary
                        } else {
                            state.gpxLibrary + imported.item
                        }
                        state.copy(
                            gpxLibrary = updated,
                            selectedGpxId = if (!state.arePreparationInputsLocked) imported.item.libraryId else state.selectedGpxId,
                            errorMessage = null,
                        )
                    }
                }
            } else {
                _uiState.update { it.copy(errorMessage = res.message ?: "Failed to import GPX.") }
            }
        }
    }

    fun requestDeleteGpx(item: GpxLibraryItem) {
        val state = _uiState.value
        if (state.isSessionActive && state.activeGpxId == item.libraryId) {
            _uiState.update {
                it.copy(errorMessage = "Cannot delete '${item.displayName}' while it is active.")
            }
            return
        }
        _uiState.update { it.copy(pendingDeleteGpx = item, errorMessage = null) }
    }

    fun cancelDeleteGpx() {
        _uiState.update { it.copy(pendingDeleteGpx = null) }
    }

    fun confirmDeleteGpx() {
        val target = _uiState.value.pendingDeleteGpx ?: return
        if (_uiState.value.isSessionActive && _uiState.value.activeGpxId == target.libraryId) {
            _uiState.update {
                it.copy(
                    pendingDeleteGpx = null,
                    errorMessage = "Cannot delete '${target.displayName}' while it is active.",
                )
            }
            return
        }
        _uiState.update { it.copy(pendingDeleteGpx = null) }
        viewModelScope.launch {
            val res = dispatch(DeleteGpx(target.libraryId))
            if (res.status == ResultStatus.OK) {
                _uiState.update { state ->
                    val remaining = state.gpxLibrary.filterNot { it.libraryId == target.libraryId }
                    val nextSelected = if (state.selectedGpxId == target.libraryId) {
                        remaining.firstOrNull()?.libraryId
                    } else {
                        state.selectedGpxId
                    }
                    state.copy(gpxLibrary = remaining, selectedGpxId = nextSelected, errorMessage = null)
                }
            } else {
                _uiState.update { it.copy(errorMessage = res.message ?: "Unable to delete GPX item.") }
            }
        }
    }

    fun setGpxTimingMode(mode: GpxTimingMode) {
        if (_uiState.value.arePreparationInputsLocked) return
        _uiState.update { it.copy(gpxTimingMode = mode, errorMessage = null) }
    }

    fun updateDynamicMaxSpeedInput(raw: String) {
        if (_uiState.value.arePreparationInputsLocked) return
        val profile = _uiState.value.motionProfile
        val validation = SpeedFormatting.parseMaxSpeedKmh(raw, profile, localeProvider())
        val error = (validation as? SpeedValidationResult.Invalid)?.message
        _uiState.update {
            it.copy(
                dynamicMaxSpeedInput = raw,
                dynamicMaxSpeedError = error,
                userOverrodeMaxSpeed = true,
            )
        }
    }

    fun setGpxToStart(enabled: Boolean) {
        if (_uiState.value.arePreparationInputsLocked) return
        _uiState.update { it.copy(gpxToStart = enabled) }
    }

    fun setGpxReturnEnabled(enabled: Boolean) {
        if (_uiState.value.arePreparationInputsLocked) return
        _uiState.update { it.copy(gpxReturnEnabled = enabled) }
    }

    fun setGpxReturnTarget(target: ReturnTarget) {
        if (_uiState.value.arePreparationInputsLocked) return
        _uiState.update { it.copy(gpxReturnTarget = target) }
    }

    // Motion profile, mount, sensors, noise
    fun selectMotionProfile(profile: MotionProfile) {
        if (!profile.isMoving) return
        val current = _uiState.value
        val nextMount = if (profile.supports(current.deviceMount)) {
            current.deviceMount
        } else {
            profile.defaults.defaultMount
        }
        val nextSpeedInput = if (!current.userOverrodeMaxSpeed) {
            SpeedFormatting.formatKmhInput(profile.defaults.defaultMaxSpeed, localeProvider())
        } else {
            current.dynamicMaxSpeedInput
        }
        val nextSpeedError = if (current.userOverrodeMaxSpeed) {
            (SpeedFormatting.parseMaxSpeedKmh(nextSpeedInput, profile, localeProvider()) as? SpeedValidationResult.Invalid)?.message
        } else {
            null
        }
        _uiState.update {
            it.copy(
                motionProfile = profile,
                deviceMount = nextMount,
                dynamicMaxSpeedInput = nextSpeedInput,
                dynamicMaxSpeedError = nextSpeedError,
            )
        }
        if (client.isConnected) {
            viewModelScope.launch {
                dispatch(SetMotionProfile(profile = profile, mount = nextMount))
            }
        }
        val updated = _uiState.value
        if (updated.selectedMode == SimulationMode.DRIVE &&
            !updated.isSessionActive &&
            updated.driveDestinationPin != null
        ) {
            requestRoutePreviewIfReady()
        }
    }

    fun selectDeviceMount(mount: DeviceMount) {
        val profile = _uiState.value.motionProfile
        if (!profile.supports(mount)) return
        _uiState.update { it.copy(deviceMount = mount) }
        if (client.isConnected) {
            viewModelScope.launch {
                dispatch(SetMotionProfile(profile = profile, mount = mount))
            }
        }
    }

    fun setSyntheticSensorsEnabled(enabled: Boolean) {
        _uiState.update { it.copy(syntheticSensorsEnabled = enabled) }
        if (client.isConnected) {
            viewModelScope.launch {
                dispatch(SetSensorsEnabled(enabled))
            }
        }
    }

    fun setNoiseProfile(noise: NoiseProfile) {
        _uiState.update { it.copy(noiseProfile = noise) }
        if (client.isConnected) {
            viewModelScope.launch {
                dispatch(SetNoiseProfile(noise))
            }
        }
    }

    fun setPlaybackRate(rate: PlaybackRate) {
        _uiState.update { it.copy(playbackRate = rate) }
        if (client.isConnected && _uiState.value.isSessionActive) {
            viewModelScope.launch {
                dispatch(SetPlaybackRate(rate))
            }
        }
    }

    fun setPlaybackRateStep(step: Int) {
        val clamped = step.coerceIn(PlaybackRate.MIN_STEP, PlaybackRate.MAX_STEP)
        setPlaybackRate(PlaybackRate.fromStep(clamped))
    }

    // Primary execution controls
    fun startSession() {
        val state = _uiState.value
        if (!state.canStart) {
            _uiState.update { it.copy(errorMessage = state.disabledActionExplanation ?: "Cannot start right now.") }
            return
        }
        val motionConfig = MotionConfiguration(
            profile = if (state.selectedMode == SimulationMode.HOLD) MotionProfile.STATIONARY else state.motionProfile,
            mount = if (state.selectedMode == SimulationMode.HOLD) DeviceMount.FLAT else state.deviceMount,
            noise = state.noiseProfile,
            syntheticSensorsEnabled = state.syntheticSensorsEnabled,
        )

        val command: ControlCommand = when (state.selectedMode) {
            SimulationMode.HOLD -> {
                val target = state.selectedHoldPin
                if (target == null) {
                    _uiState.update { it.copy(errorMessage = "Select a pin on the map or search for a place.") }
                    return
                }
                StartHold(target = target, motion = motionConfig, seed = seedProvider())
            }
            SimulationMode.DRIVE -> {
                val dest = state.driveDestinationPin
                if (dest == null) {
                    _uiState.update { it.copy(errorMessage = "Select a destination for Drive mode.") }
                    return
                }
                val speed = resolveValidatedSpeed(state) ?: return
                StartDrive(
                    origin = if (state.driveUseCurrentLocation) null else state.driveOriginPin,
                    destination = dest,
                    motion = motionConfig,
                    maxSpeed = speed,
                    playbackRate = state.playbackRate,
                    seed = seedProvider(),
                )
            }
            SimulationMode.GPX -> {
                val gpxId = state.selectedGpxId
                if (gpxId == null) {
                    _uiState.update { it.copy(errorMessage = "Import and select a GPX file first.") }
                    return
                }
                val speed = if (state.gpxTimingMode == GpxTimingMode.DYNAMIC) {
                    resolveValidatedSpeed(state) ?: return
                } else {
                    state.motionProfile.defaults.defaultMaxSpeed
                }
                StartGpx(
                    libraryId = gpxId,
                    timing = state.gpxTimingMode,
                    motion = motionConfig,
                    maxSpeed = speed,
                    playbackRate = state.playbackRate,
                    toStart = state.gpxToStart,
                    returnTarget = if (state.gpxReturnEnabled) state.gpxReturnTarget else null,
                    seed = seedProvider(),
                )
            }
        }

        viewModelScope.launch {
            val res = dispatch(command)
            if (res.status == ResultStatus.OK) {
                val activeGpx = (command as? StartGpx)?.libraryId
                _uiState.update { it.copy(activeGpxId = activeGpx, errorMessage = null) }
                res.snapshot?.let(::applySnapshot)
            } else {
                _uiState.update { it.copy(errorMessage = res.message ?: "Failed to start session.") }
            }
        }
    }

    private fun resolveValidatedSpeed(state: ControllerUiState): Speed? {
        return when (val result = SpeedFormatting.parseMaxSpeedKmh(state.dynamicMaxSpeedInput, state.motionProfile, localeProvider())) {
            is SpeedValidationResult.Valid -> {
                _uiState.update { it.copy(dynamicMaxSpeedError = null) }
                result.speed
            }
            is SpeedValidationResult.Invalid -> {
                _uiState.update { it.copy(dynamicMaxSpeedError = result.message, errorMessage = result.message) }
                null
            }
        }
    }

    fun togglePauseResume() {
        val state = _uiState.value
        val command = when (state.sessionState) {
            SessionState.RUNNING, SessionState.DRIVING_BACK -> Pause
            SessionState.PAUSED -> Resume
            else -> return
        }
        viewModelScope.launch {
            val res = dispatch(command)
            res.snapshot?.let(::applySnapshot)
            if (res.status != ResultStatus.OK) {
                _uiState.update { it.copy(errorMessage = res.message ?: "Unable to change playback state.") }
            }
        }
    }

    fun driveBack() {
        if (!_uiState.value.canDriveBack) return
        viewModelScope.launch {
            val res = dispatch(DriveBack)
            res.snapshot?.let(::applySnapshot)
            if (res.status != ResultStatus.OK) {
                _uiState.update { it.copy(errorMessage = res.message ?: "Drive Back failed.") }
            }
        }
    }

    fun restoreLocation() {
        if (!_uiState.value.canRestoreLocation) return
        viewModelScope.launch {
            val res = dispatch(RestoreLocation)
            res.snapshot?.let(::applySnapshot)
            if (res.status != ResultStatus.OK) {
                _uiState.update { it.copy(errorMessage = res.message ?: "Restore Location failed.") }
            }
        }
    }

    fun applySnapshot(snapshot: SessionSnapshot) {
        _uiState.update { current ->
            val clearActiveGpx = !snapshot.state.isActiveSimulation
            current.copy(
                snapshot = snapshot,
                selectedMode = snapshot.mode ?: current.selectedMode,
                playbackRate = snapshot.requestedRate ?: current.playbackRate,
                activeGpxId = if (clearActiveGpx) null else current.activeGpxId,
            )
        }
    }

    private suspend fun dispatch(command: ControlCommand): CommandResult {
        val identity = _uiState.value.snapshot?.identity
        val envelope = CommandEnvelope(
            requestId = "req-${requestCounter.incrementAndGet()}",
            sessionGeneration = identity?.generation,
            expectedTimelineRevision = identity?.timelineRevision,
            command = command,
        )
        return client.send(envelope)
    }
}
