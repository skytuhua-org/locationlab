package org.locationlab.androidemulator.observer

import android.os.SystemClock

data class GuestClockSample(
    val elapsedRealtimeNanos: Long,
    val uptimeMillis: Long,
    val wallEpochMillis: Long,
)

data class ClockAlignmentRecord(
    val hostSentNanos: Long,
    val guestElapsedRealtimeNanos: Long,
    val hostReceivedNanos: Long,
) {
    init {
        require(hostReceivedNanos >= hostSentNanos) { "hostReceivedNanos must be >= hostSentNanos" }
    }

    val roundTripNanos: Long
        get() = hostReceivedNanos - hostSentNanos

    val estimatedOffsetNanos: Long
        get() {
            val hostMidpoint = hostSentNanos + roundTripNanos / 2L
            return hostMidpoint - guestElapsedRealtimeNanos
        }

    val uncertaintyNanos: Long
        get() = (roundTripNanos + 1L) / 2L
}

class ClockProbe(
    private val elapsedRealtimeNanosProvider: () -> Long = SystemClock::elapsedRealtimeNanos,
    private val uptimeMillisProvider: () -> Long = SystemClock::uptimeMillis,
    private val wallEpochMillisProvider: () -> Long = System::currentTimeMillis,
) {
    fun sample(): GuestClockSample = GuestClockSample(
        elapsedRealtimeNanos = elapsedRealtimeNanosProvider(),
        uptimeMillis = uptimeMillisProvider(),
        wallEpochMillis = wallEpochMillisProvider(),
    )

    fun elapsedRealtimeNanos(): Long = elapsedRealtimeNanosProvider()

    fun recordHostExchange(hostSentNanos: Long, hostReceivedNanos: Long): ClockAlignmentRecord =
        ClockAlignmentRecord(
            hostSentNanos = hostSentNanos,
            guestElapsedRealtimeNanos = elapsedRealtimeNanosProvider(),
            hostReceivedNanos = hostReceivedNanos,
        )
}
