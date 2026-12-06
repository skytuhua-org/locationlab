package org.locationlab.androidemulator.bridge

import org.locationlab.androidemulator.domain.ChannelAges
import org.locationlab.androidemulator.domain.ChannelReadback
import org.locationlab.androidemulator.domain.ChannelReceipt
import org.locationlab.androidemulator.domain.GuestObservation
import org.locationlab.androidemulator.domain.SensorChannel
import java.util.concurrent.ConcurrentHashMap

/**
 * Separates transport submission receipts ([ChannelReceipt]), emulator readback
 * ([ChannelReadback]), and independent guest observations ([GuestObservation]).
 * Never conflates an ACCEPTED receipt with guest delivery or invents sample timestamps.
 */
class ChannelReadbackTracker(
    private val clock: MonotonicClock = MonotonicClock.SYSTEM,
) {
    private val latestReceipts = ConcurrentHashMap<SensorChannel, ChannelReceipt>()
    private val latestReadbacks = ConcurrentHashMap<SensorChannel, ChannelReadback>()
    private val latestObservations = ConcurrentHashMap<SensorChannel, GuestObservation>()

    fun recordReceipt(receipt: ChannelReceipt) {
        latestReceipts[receipt.channel] = receipt
    }

    fun recordReceipts(receipts: Iterable<ChannelReceipt>) {
        receipts.forEach(::recordReceipt)
    }

    fun recordReadback(readback: ChannelReadback) {
        latestReadbacks[readback.channel] = readback
    }

    fun recordReadbacks(readbacks: Iterable<ChannelReadback>) {
        readbacks.forEach(::recordReadback)
    }

    fun recordGuestObservation(observation: GuestObservation) {
        latestObservations[observation.channel] = observation
    }

    fun latestReceipts(): List<ChannelReceipt> =
        SensorChannel.entries.mapNotNull { latestReceipts[it] }

    fun latestReadbacks(): List<ChannelReadback> =
        SensorChannel.entries.mapNotNull { latestReadbacks[it] }

    fun latestObservations(): List<GuestObservation> =
        SensorChannel.entries.mapNotNull { latestObservations[it] }

    fun computeAges(nowHostNanos: Long = clock.nanoTime().coerceAtLeast(0L)): List<ChannelAges> {
        val channels = (latestReceipts.keys + latestReadbacks.keys + latestObservations.keys).sortedBy { it.ordinal }
        return channels.map { channel ->
            val receipt = latestReceipts[channel]
            val readback = latestReadbacks[channel]
            val observation = latestObservations[channel]
            ChannelAges(
                channel = channel,
                submittedAgeNanos = receipt?.let { (nowHostNanos - it.submittedAtHostNanos).coerceAtLeast(0L) },
                readbackAgeNanos = readback?.let { (nowHostNanos - it.readAtHostNanos).coerceAtLeast(0L) },
                observedAgeNanos = observation?.let { (nowHostNanos - it.receivedAtHostNanos).coerceAtLeast(0L) },
            )
        }
    }

    fun clear() {
        latestReceipts.clear()
        latestReadbacks.clear()
        latestObservations.clear()
    }
}
