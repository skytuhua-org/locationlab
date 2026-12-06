package org.locationlab.androidemulator.domain

import kotlinx.serialization.Serializable

@Serializable
enum class BaselineSource {
    EMULATOR_READBACK,
    GUEST_OBSERVATION,
    READBACK_AND_GUEST_AGREE,
    DEVELOPER_ESTABLISHED,
}

/**
 * "Starting Location" means the emulator's saved pre-session location, never host physical GPS.
 */
@Serializable
data class StartingBaseline(
    val coordinate: GeoCoordinate,
    val gpsSpeed: Speed? = null,
    val gpsBearingDegrees: Double? = null,
    val rawSensors: RawSensorFrame? = null,
    val source: BaselineSource,
    val capturedAtHostNanos: Long,
    val restoreStrategyId: String,
) {
    init {
        require(gpsBearingDegrees == null || (gpsBearingDegrees.isFinite() && gpsBearingDegrees >= 0.0 && gpsBearingDegrees < 360.0))
        require(capturedAtHostNanos >= 0L)
        require(restoreStrategyId.isNotBlank())
        require(
            coordinate.latitudeDegrees != 0.0 ||
                coordinate.longitudeDegrees != 0.0 ||
                source == BaselineSource.DEVELOPER_ESTABLISHED,
        )
    }
}

@Serializable
enum class RestoreStageStatus {
    NOT_ATTEMPTED,
    IN_PROGRESS,
    SUCCEEDED,
    FAILED,
    UNCONFIRMED,
    NOT_APPLICABLE,
    ;

    val isSettledSuccess: Boolean
        get() = this == SUCCEEDED || this == NOT_APPLICABLE
}

@Serializable
data class RestoreOutcome(
    val identity: SessionIdentity,
    val locationRestored: Boolean,
    val sensorValuesRestored: Boolean,
    val overrideReleaseVerified: Boolean,
    val guestObservation: RestoreStageStatus,
    val residualUncertainty: List<String> = emptyList(),
    val completedAtHostNanos: Long? = null,
) {
    init {
        require(completedAtHostNanos == null || completedAtHostNanos >= 0L)
    }

    val isFullyRestored: Boolean
        get() =
            locationRestored &&
                sensorValuesRestored &&
                overrideReleaseVerified &&
                guestObservation.isSettledSuccess &&
                residualUncertainty.isEmpty()

    val resultingState: SessionState
        get() = when {
            isFullyRestored -> SessionState.RESTORED
            guestObservation == RestoreStageStatus.IN_PROGRESS -> SessionState.RESTORING
            else -> SessionState.RESTORE_UNCONFIRMED
        }
}
