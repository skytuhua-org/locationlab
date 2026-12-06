package org.locationlab.androidemulator.host

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.locationlab.androidemulator.bridge.MonotonicClock

/**
 * Injectable clock abstraction for deterministic nanosecond scheduling and tests.
 */
interface HostClock : MonotonicClock {
    override fun nanoTime(): Long
    fun currentTimeMillis(): Long
    suspend fun delayNanos(nanos: Long)

    companion object {
        val SYSTEM = object : HostClock {
            override fun nanoTime(): Long = System.nanoTime()
            override fun currentTimeMillis(): Long = System.currentTimeMillis()
            override suspend fun delayNanos(nanos: Long) {
                if (nanos <= 0L) return
                val ms = nanos / 1_000_000L
                val remNanos = (nanos % 1_000_000L).toInt()
                if (ms > 0L) {
                    delay(ms)
                } else if (remNanos > 0) {
                    delay(1L)
                }
            }
        }
    }
}

/**
 * Monotonic nanosecond scheduler that coalesces missed ticks instead of
 * queuing bursts for catch-up fast-forward.
 */
class MonotonicScheduler(
    private val clock: HostClock = HostClock.SYSTEM,
) {
    fun schedulePeriodic(
        scope: CoroutineScope,
        intervalNanos: Long,
        onTick: suspend (tickIndex: Long, hostNowNanos: Long) -> Unit,
    ): Job {
        require(intervalNanos > 0L) { "intervalNanos must be positive" }
        return scope.launch {
            val startNanos = clock.nanoTime()
            var nextTickNanos = startNanos
            var tickIndex = 0L

            while (isActive) {
                val now = clock.nanoTime()
                if (now < nextTickNanos) {
                    clock.delayNanos(nextTickNanos - now)
                    continue
                }
                onTick(tickIndex, now)
                tickIndex += 1L

                // Coalesce missed ticks: advance directly to the next future boundary
                // rather than looping catch-up ticks back-to-back.
                val afterTick = clock.nanoTime()
                nextTickNanos += intervalNanos
                if (nextTickNanos <= afterTick) {
                    val skipped = (afterTick - nextTickNanos) / intervalNanos + 1L
                    nextTickNanos += skipped * intervalNanos
                }
            }
        }
    }
}
