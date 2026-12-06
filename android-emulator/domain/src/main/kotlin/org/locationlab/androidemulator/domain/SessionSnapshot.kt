package org.locationlab.androidemulator.domain

import kotlinx.serialization.Serializable

@Serializable
enum class SessionState {
    DISCONNECTED,
    DISCOVERING,
    READY,
    PREPARING,
    RUNNING,
    HOLDING,
    PAUSED,
    DRIVING_BACK,
    RECONNECTING,
    RESTORE_REQUIRED,
    RESTORING,
    RESTORED,
    RESTORE_UNCONFIRMED,
    ;

    val isActiveSimulation: Boolean
        get() = this in setOf(RUNNING, HOLDING, PAUSED, DRIVING_BACK)

    fun canTransitionTo(next: SessionState): Boolean = next in when (this) {
        DISCONNECTED -> setOf(DISCOVERING)
        DISCOVERING -> setOf(READY, DISCONNECTED)
        READY -> setOf(PREPARING, DISCONNECTED)
        PREPARING -> setOf(RUNNING, HOLDING, READY, RESTORE_REQUIRED)
        RUNNING -> setOf(PAUSED, HOLDING, DRIVING_BACK, RESTORING, RECONNECTING, RESTORE_REQUIRED)
        PAUSED -> setOf(RUNNING, DRIVING_BACK, RESTORING, RECONNECTING, RESTORE_REQUIRED)
        HOLDING -> setOf(DRIVING_BACK, RESTORING, RECONNECTING, RESTORE_REQUIRED)
        DRIVING_BACK -> setOf(RESTORING, PAUSED, RECONNECTING, RESTORE_REQUIRED)
        RECONNECTING -> setOf(RESTORE_REQUIRED, DISCONNECTED)
        RESTORE_REQUIRED -> setOf(RESTORING)
        RESTORING -> setOf(RESTORED, RESTORE_UNCONFIRMED)
        RESTORED -> setOf(READY, DISCONNECTED)
        RESTORE_UNCONFIRMED -> setOf(RESTORING, DISCONNECTED)
    }
}

@Serializable
data class SessionIdentity(
    val sessionId: String,
    val emulatorEpoch: String,
    val generation: Long,
    val timelineRevision: Long,
) {
    init {
        require(sessionId.isNotBlank() && sessionId.length <= 128)
        require(emulatorEpoch.isNotBlank() && emulatorEpoch.length <= 256)
        require(generation >= 0L)
        require(timelineRevision >= 0L)
    }

    fun nextGeneration() = copy(generation = Math.addExact(generation, 1L))

    fun nextRevision() = copy(timelineRevision = Math.addExact(timelineRevision, 1L))

    fun isSameSession(other: SessionIdentity): Boolean =
        sessionId == other.sessionId && emulatorEpoch == other.emulatorEpoch

    fun isStaleComparedTo(current: SessionIdentity): Boolean =
        !isSameSession(current) ||
            generation < current.generation ||
            (generation == current.generation && timelineRevision < current.timelineRevision)
}

@Serializable
enum class EtaStatus {
    TRAVELING,
    PAUSED,
    ARRIVED,
    NOT_APPLICABLE,
}

@Serializable
data class EtaEstimate(
    val status: EtaStatus,
    val remainingSeconds: Double?,
    val includesModeledStops: Boolean = false,
) {
    init {
        require(remainingSeconds == null || (remainingSeconds.isFinite() && remainingSeconds >= 0.0))
        require(
            when (status) {
                EtaStatus.ARRIVED, EtaStatus.NOT_APPLICABLE -> remainingSeconds == null
                EtaStatus.TRAVELING, EtaStatus.PAUSED -> remainingSeconds != null
            },
        )
    }
}

@Serializable
data class ChannelAges(
    val channel: SensorChannel,
    val submittedAgeNanos: Long? = null,
    val readbackAgeNanos: Long? = null,
    val observedAgeNanos: Long? = null,
) {
    init {
        require(listOf(submittedAgeNanos, readbackAgeNanos, observedAgeNanos).all { it == null || it >= 0L })
    }
}

@Serializable
data class SessionSnapshot(
    val state: SessionState,
    val capturedAtHostNanos: Long,
    val identity: SessionIdentity? = null,
    val mode: SimulationMode? = null,
    val motion: MotionConfiguration? = null,
    val requestedRate: PlaybackRate? = null,
    val effectiveRateMultiplier: Double? = null,
    val rateLimited: Boolean = false,
    val plannedFrame: KinematicFrame? = null,
    val latestReceipts: List<ChannelReceipt> = emptyList(),
    val readbacks: List<ChannelReadback> = emptyList(),
    val observations: List<GuestObservation> = emptyList(),
    val channelAges: List<ChannelAges> = emptyList(),
    val eta: EtaEstimate? = null,
    val restoreOutcome: RestoreOutcome? = null,
) {
    init {
        require(capturedAtHostNanos >= 0L)
        require(
            effectiveRateMultiplier == null ||
                (effectiveRateMultiplier.isFinite() && effectiveRateMultiplier in 0.0..4.0),
        )
        require(!state.isActiveSimulation && state != SessionState.RESTORING || identity != null)
    }
}
