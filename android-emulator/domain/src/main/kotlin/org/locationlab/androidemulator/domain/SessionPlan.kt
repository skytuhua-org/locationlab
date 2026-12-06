package org.locationlab.androidemulator.domain

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class SimulationMode {
    HOLD,
    DRIVE,
    GPX,
}

@Serializable
enum class GpxTimingMode {
    RECORDED,
    DYNAMIC,
}

@Serializable
enum class ReturnTarget {
    STARTING_LOCATION,
    GPX_START,
}

@Serializable
enum class TerminalPolicy {
    HOLD_AT_DESTINATION,
    RESTORE_ON_ARRIVAL,
}

@Serializable
enum class PhaseKind {
    INITIAL_RELOCATION,
    HOLD,
    TO_START_CONNECTOR,
    ROUTE_DRIVE,
    GPX_RECORDED,
    GPX_DYNAMIC,
    RETURN_CONNECTOR,
    DRIVE_BACK,
    TERMINAL_HOLD,
}

@Serializable
enum class DiscontinuityKind {
    INITIAL_RELOCATION,
    USER_PAUSE,
    USER_RESUME,
    CONFIRMED_SEGMENT_GAP,
    RATE_CHANGE,
}

@Serializable
sealed interface SimulationSource {
    @Serializable
    @SerialName("hold")
    data class HoldAt(val target: GeoCoordinate) : SimulationSource

    @Serializable
    @SerialName("drive")
    data class DriveTo(
        val origin: GeoCoordinate? = null,
        val destination: GeoCoordinate,
    ) : SimulationSource

    @Serializable
    @SerialName("gpx")
    data class GpxReplay(
        val libraryId: String,
        val trackIndex: Int = 0,
        val segmentIndex: Int = 0,
    ) : SimulationSource {
        init {
            require(libraryId.isNotBlank())
            require(trackIndex >= 0 && segmentIndex >= 0)
        }
    }
}

@Serializable
data class SimulationRequest(
    val mode: SimulationMode,
    val source: SimulationSource,
    val motion: MotionConfiguration,
    val seed: Long,
    val maxSpeed: Speed = motion.profile.defaults.defaultMaxSpeed,
    val playbackRate: PlaybackRate = PlaybackRate.ONE_X,
    val gpxTiming: GpxTimingMode? = null,
    val toStart: Boolean = false,
    val returnTarget: ReturnTarget? = null,
    val terminalPolicy: TerminalPolicy = TerminalPolicy.HOLD_AT_DESTINATION,
) {
    init {
        require(
            when (mode) {
                SimulationMode.HOLD -> source is SimulationSource.HoldAt
                SimulationMode.DRIVE -> source is SimulationSource.DriveTo
                SimulationMode.GPX -> source is SimulationSource.GpxReplay
            },
        )
        require((mode == SimulationMode.GPX) == (gpxTiming != null))
        require(mode == SimulationMode.GPX || (!toStart && returnTarget == null))
        require(terminalPolicy == TerminalPolicy.HOLD_AT_DESTINATION)
        when (mode) {
            SimulationMode.HOLD -> require(playbackRate == PlaybackRate.ONE_X)
            SimulationMode.DRIVE, SimulationMode.GPX -> {
                require(motion.profile.isMoving)
                motion.profile.validateMaxSpeed(maxSpeed)
            }
        }
    }
}

@Serializable
data class CompiledPhase(
    val index: Int,
    val kind: PhaseKind,
    val startExecutionSeconds: Double,
    val endExecutionSeconds: Double?,
    val motionProfile: MotionProfile,
    val sourceLibraryId: String? = null,
) {
    init {
        require(index >= 0)
        require(startExecutionSeconds.isFinite() && startExecutionSeconds >= 0.0)
        require(endExecutionSeconds == null || (endExecutionSeconds.isFinite() && endExecutionSeconds >= startExecutionSeconds))
    }

    val durationSeconds: Double?
        get() = endExecutionSeconds?.minus(startExecutionSeconds)
}

@Serializable
data class TimelineDiscontinuity(
    val executionTimeSeconds: Double,
    val phaseIndex: Int,
    val kind: DiscontinuityKind,
) {
    init {
        require(executionTimeSeconds.isFinite() && executionTimeSeconds >= 0.0)
        require(phaseIndex >= 0)
    }
}

@Serializable
data class TrafficStopEvent(
    val id: String,
    val phaseIndex: Int,
    val distanceAlongPhaseMeters: Double,
    val startExecutionSeconds: Double,
    val durationSeconds: Int,
) {
    init {
        require(id.isNotBlank())
        require(phaseIndex >= 0)
        require(distanceAlongPhaseMeters.isFinite() && distanceAlongPhaseMeters >= 0.0)
        require(startExecutionSeconds.isFinite() && startExecutionSeconds >= 0.0)
        require(durationSeconds in MIN_DURATION_SECONDS..MAX_DURATION_SECONDS)
    }

    companion object {
        const val MIN_DURATION_SECONDS = 5
        const val MAX_DURATION_SECONDS = 40
        const val DEFAULT_SELECTION_PROBABILITY = 0.20
        const val MIN_SPACING_METERS = 100.0
    }
}

@Serializable
data class GpxLibraryItem(
    val libraryId: String,
    val displayName: String,
    val contentSha256: String,
    val sizeBytes: Long,
    val importedAtEpochMillis: Long,
    val schemaVersion: Int,
    val trackCount: Int,
    val segmentCount: Int,
    val pointCount: Int,
    val hasCompleteTimestamps: Boolean,
    val recordedDurationSeconds: Double?,
) {
    init {
        require(libraryId.isNotBlank())
        require(displayName.isNotBlank() && displayName.length <= 256)
        require(contentSha256.matches(Regex("[0-9a-f]{64}")))
        require(sizeBytes in 1..MAX_FILE_BYTES)
        require(importedAtEpochMillis >= 0)
        require(schemaVersion >= 1)
        require(trackCount >= 0)
        require(segmentCount in 0..MAX_SEGMENTS)
        require(pointCount in 0..MAX_POINTS)
        require(
            recordedDurationSeconds == null ||
                (recordedDurationSeconds.isFinite() && recordedDurationSeconds in 0.0..MAX_RECORDED_DURATION_SECONDS),
        )
    }

    companion object {
        const val MAX_FILE_BYTES = 20L * 1024 * 1024
        const val MAX_POINTS = 100_000
        const val MAX_SEGMENTS = 1024
        const val MAX_RECORDED_DURATION_SECONDS = 48 * 3600.0
    }
}
