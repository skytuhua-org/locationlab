package org.locationlab.androidemulator.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.locationlab.androidemulator.domain.DeviceMount
import org.locationlab.androidemulator.domain.EmulatorCapabilities
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.GpxLibraryItem
import org.locationlab.androidemulator.domain.GpxTimingMode
import org.locationlab.androidemulator.domain.MotionConfiguration
import org.locationlab.androidemulator.domain.MotionProfile
import org.locationlab.androidemulator.domain.NoiseProfile
import org.locationlab.androidemulator.domain.PlaybackRate
import org.locationlab.androidemulator.domain.ReturnTarget
import org.locationlab.androidemulator.domain.SessionSnapshot
import org.locationlab.androidemulator.domain.SimulationMode
import org.locationlab.androidemulator.domain.SimulationRequest
import org.locationlab.androidemulator.domain.SimulationSource
import org.locationlab.androidemulator.domain.Speed

@Serializable
sealed interface ControlCommand

@Serializable
@SerialName("start_hold")
data class StartHold(
    val target: GeoCoordinate,
    val motion: MotionConfiguration,
    val seed: Long,
) : ControlCommand {
    init {
        toSimulationRequest()
    }

    fun toSimulationRequest() =
        SimulationRequest(
            mode = SimulationMode.HOLD,
            source = SimulationSource.HoldAt(target),
            motion = motion,
            seed = seed,
        )
}

@Serializable
@SerialName("start_drive")
data class StartDrive(
    val origin: GeoCoordinate? = null,
    val destination: GeoCoordinate,
    val motion: MotionConfiguration,
    val maxSpeed: Speed,
    val playbackRate: PlaybackRate = PlaybackRate.ONE_X,
    val seed: Long,
) : ControlCommand {
    init {
        toSimulationRequest()
    }

    fun toSimulationRequest() =
        SimulationRequest(
            mode = SimulationMode.DRIVE,
            source = SimulationSource.DriveTo(origin, destination),
            motion = motion,
            seed = seed,
            maxSpeed = maxSpeed,
            playbackRate = playbackRate,
        )
}

@Serializable
@SerialName("start_gpx")
data class StartGpx(
    val libraryId: String,
    val trackIndex: Int = 0,
    val segmentIndex: Int = 0,
    val timing: GpxTimingMode,
    val motion: MotionConfiguration,
    val maxSpeed: Speed,
    val playbackRate: PlaybackRate = PlaybackRate.ONE_X,
    val toStart: Boolean = false,
    val returnTarget: ReturnTarget? = null,
    val seed: Long,
) : ControlCommand {
    init {
        toSimulationRequest()
    }

    fun toSimulationRequest() =
        SimulationRequest(
            mode = SimulationMode.GPX,
            source = SimulationSource.GpxReplay(libraryId, trackIndex, segmentIndex),
            motion = motion,
            seed = seed,
            maxSpeed = maxSpeed,
            playbackRate = playbackRate,
            gpxTiming = timing,
            toStart = toStart,
            returnTarget = returnTarget,
        )
}

@Serializable
@SerialName("pause")
data object Pause : ControlCommand

@Serializable
@SerialName("resume")
data object Resume : ControlCommand

@Serializable
@SerialName("set_playback_rate")
data class SetPlaybackRate(val rate: PlaybackRate) : ControlCommand

@Serializable
@SerialName("set_motion_profile")
data class SetMotionProfile(
    val profile: MotionProfile,
    val mount: DeviceMount? = null,
) : ControlCommand {
    init {
        require(mount == null || profile.supports(mount))
    }
}

@Serializable
@SerialName("set_sensors_enabled")
data class SetSensorsEnabled(val enabled: Boolean) : ControlCommand

@Serializable
@SerialName("set_noise_profile")
data class SetNoiseProfile(val noise: NoiseProfile) : ControlCommand

@Serializable
@SerialName("drive_back")
data object DriveBack : ControlCommand

@Serializable
@SerialName("restore_location")
data object RestoreLocation : ControlCommand

@Serializable
@SerialName("import_gpx")
data class ImportGpx(
    val displayName: String,
    val contentBase64: String,
) : ControlCommand {
    init {
        require(displayName.isNotBlank() && displayName.length <= 256)
        require(contentBase64.isNotEmpty() && contentBase64.length <= MAX_BASE64_CHARS)
    }

    companion object {
        const val MAX_BASE64_CHARS = 27_962_028
    }
}

@Serializable
@SerialName("delete_gpx")
data class DeleteGpx(val libraryId: String) : ControlCommand

@Serializable
@SerialName("list_gpx_library")
data object ListGpxLibrary : ControlCommand

@Serializable
@SerialName("search_places")
data class SearchPlaces(
    val query: String,
    val near: GeoCoordinate? = null,
    val limit: Int = 10,
) : ControlCommand {
    init {
        require(query.isNotBlank() && query.length <= 256)
        require(limit in 1..20)
    }
}

@Serializable
@SerialName("preview_route")
data class PreviewRoute(
    val origin: GeoCoordinate,
    val destination: GeoCoordinate,
    val profile: MotionProfile,
) : ControlCommand {
    init {
        require(profile.isMoving)
    }
}

@Serializable
@SerialName("get_snapshot")
data object GetSnapshot : ControlCommand

@Serializable
@SerialName("get_diagnostics")
data object GetDiagnostics : ControlCommand

@Serializable
data class CommandEnvelope(
    val protocolVersion: ProtocolVersion = ProtocolVersion.CURRENT,
    val requestId: String,
    val sessionGeneration: Long? = null,
    val expectedTimelineRevision: Long? = null,
    val command: ControlCommand,
) {
    init {
        require(requestId.isNotBlank() && requestId.length <= 128 && requestId.matches(Regex("[A-Za-z0-9._:-]+")))
        require(sessionGeneration == null || sessionGeneration >= 0L)
        require(expectedTimelineRevision == null || expectedTimelineRevision >= 0L)
    }
}

@Serializable
enum class ResultStatus {
    OK,
    REJECTED,
    STALE_GENERATION,
    STALE_REVISION,
    UNSUPPORTED,
    BUSY,
    RESTORE_UNRESOLVED,
    FAILED,
}

@Serializable
sealed interface ResultPayload

@Serializable
@SerialName("gpx_imported")
data class GpxImported(val item: GpxLibraryItem, val duplicate: Boolean) : ResultPayload

@Serializable
@SerialName("gpx_library")
data class GpxLibrary(val items: List<GpxLibraryItem>) : ResultPayload

@Serializable
data class PlaceResult(
    val name: String,
    val coordinate: GeoCoordinate,
    val address: String? = null,
) {
    init {
        require(name.isNotBlank())
    }
}

@Serializable
@SerialName("place_results")
data class PlaceResults(val results: List<PlaceResult>) : ResultPayload

@Serializable
@SerialName("route_preview")
data class RoutePreviewResult(
    val distanceMeters: Double,
    val durationSeconds: Double,
    val geometry: List<GeoCoordinate>,
    val attribution: String,
) : ResultPayload {
    init {
        require(distanceMeters.isFinite() && distanceMeters >= 0.0)
        require(durationSeconds.isFinite() && durationSeconds >= 0.0)
        require(geometry.size >= 2)
    }
}

@Serializable
@SerialName("diagnostics")
data class DiagnosticsReport(
    val capabilities: EmulatorCapabilities? = null,
    val entries: Map<String, String> = emptyMap(),
) : ResultPayload

@Serializable
data class CommandResult(
    val requestId: String,
    val status: ResultStatus,
    val snapshot: SessionSnapshot? = null,
    val payload: ResultPayload? = null,
    val errorCode: String? = null,
    val message: String? = null,
) {
    init {
        require(status == ResultStatus.OK || errorCode != null)
        require(message == null || message.length <= 1024)
    }
}

/**
 * A short-lived bootstrap ticket carries no emulator credential; the host enforces
 * single use when redeeming it.
 */
@Serializable
data class BootstrapTicket(
    val ticketId: String,
    val avdEpoch: String,
    val helperCertificateSha256: String,
    val guestPort: Int,
    val issuedAtEpochMillis: Long,
    val expiresAtEpochMillis: Long,
) {
    init {
        require(ticketId.isNotBlank())
        require(avdEpoch.isNotBlank())
        require(helperCertificateSha256.matches(Regex("[0-9a-f]{64}")))
        require(guestPort in 1..65535)
        require(issuedAtEpochMillis >= 0L)
        require(expiresAtEpochMillis > issuedAtEpochMillis)
        require(expiresAtEpochMillis - issuedAtEpochMillis <= MAX_LIFETIME_MILLIS)
    }

    fun isValidAt(nowEpochMillis: Long): Boolean =
        nowEpochMillis >= issuedAtEpochMillis && nowEpochMillis < expiresAtEpochMillis

    override fun toString(): String = "BootstrapTicket(ticketId=<redacted>)"

    companion object {
        const val MAX_LIFETIME_MILLIS = 30_000L
    }
}

@Serializable
sealed interface ControlEvent

@Serializable
@SerialName("snapshot_updated")
data class SnapshotUpdated(val snapshot: SessionSnapshot) : ControlEvent

@Serializable
@SerialName("command_completed")
data class CommandCompleted(val result: CommandResult) : ControlEvent

@Serializable
@SerialName("library_changed")
data class LibraryChanged(val items: List<GpxLibraryItem>) : ControlEvent

@Serializable
@SerialName("heartbeat")
data class Heartbeat(val hostMonotonicNanos: Long) : ControlEvent {
    init {
        require(hostMonotonicNanos >= 0L)
    }
}

@Serializable
@SerialName("protocol_error")
data class ProtocolError(val code: String, val message: String) : ControlEvent
