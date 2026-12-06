package org.locationlab.androidemulator.host

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.locationlab.androidemulator.bridge.EmulatorTransport
import org.locationlab.androidemulator.domain.ChannelReceipt
import org.locationlab.androidemulator.domain.SensorBundle
import org.locationlab.androidemulator.domain.SessionIdentity
import org.locationlab.androidemulator.domain.SubmissionOutcome
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class DispatcherMetrics(
    val dispatchedBundles: Long,
    val coalescedBundles: Long,
    val droppedStaleBundles: Long,
    val stallPauseCount: Long,
)

/**
 * Bounded latest-value frame dispatcher:
 * - At most 1 logical [SensorBundle] in flight + 1 replaceable latest pending bundle.
 * - 250 ms RPC deadline per write.
 * - 250 ms sustained dispatch stall triggers [onSafetyPause].
 * - Checks generation and emulator epoch BEFORE dispatch and AFTER EVERY await.
 * - Never retries stale motion frames.
 */
class FrameDispatcher(
    private val scope: CoroutineScope,
    private val transport: EmulatorTransport,
    private val currentIdentityProvider: () -> SessionIdentity?,
    private val clock: HostClock = HostClock.SYSTEM,
    private val rpcDeadlineMs: Long = DEFAULT_RPC_DEADLINE_MS,
    private val stallThresholdNanos: Long = DEFAULT_STALL_THRESHOLD_NANOS,
    private val onReceipts: suspend (List<ChannelReceipt>) -> Unit = {},
    private val onSafetyPause: suspend (reason: String) -> Unit = {},
) {
    private val lock = Mutex()
    private var inFlightJob: Job? = null
    private var pendingBundle: SensorBundle? = null
    private var inFlightStartedAtNanos: Long? = null
    private val accepting = AtomicBoolean(true)

    private val dispatchedCount = AtomicLong(0L)
    private val coalescedCount = AtomicLong(0L)
    private val droppedStaleCount = AtomicLong(0L)
    private val stallPauseCount = AtomicLong(0L)

    fun metrics(): DispatcherMetrics = DispatcherMetrics(
        dispatchedBundles = dispatchedCount.get(),
        coalescedBundles = coalescedCount.get(),
        droppedStaleBundles = droppedStaleCount.get(),
        stallPauseCount = stallPauseCount.get(),
    )

    fun setAccepting(enabled: Boolean) {
        accepting.set(enabled)
    }

    /**
     * Submits a logical bundle. If another bundle is already in flight, this bundle replaces
     * the single pending slot (coalescing missed ticks). Returns false if rejected as stale
     * or because the dispatcher is frozen.
     */
    suspend fun submit(bundle: SensorBundle): Boolean {
        if (!accepting.get()) {
            droppedStaleCount.incrementAndGet()
            return false
        }
        val current = currentIdentityProvider()
        if (current == null || bundle.frame.session.isStaleComparedTo(current)) {
            droppedStaleCount.incrementAndGet()
            return false
        }

        var triggerStall = false
        lock.withLock {
            if (!accepting.get()) {
                droppedStaleCount.incrementAndGet()
                return false
            }
            val now = clock.nanoTime()
            val started = inFlightStartedAtNanos
            if (inFlightJob?.isActive == true && started != null && (now - started) >= stallThresholdNanos) {
                triggerStall = true
            }

            if (inFlightJob == null || inFlightJob?.isActive != true) {
                startDispatchLocked(bundle, now)
            } else {
                val previousPending = pendingBundle
                if (previousPending != null) {
                    coalescedCount.incrementAndGet()
                }
                pendingBundle = if (bundle.gps == null && previousPending?.gps != null) {
                    bundle.copy(gps = previousPending.gps)
                } else {
                    bundle
                }
            }
        }

        if (triggerStall) {
            stallPauseCount.incrementAndGet()
            onSafetyPause("Dispatch stalled for >= ${stallThresholdNanos / 1_000_000L} ms.")
        }
        return true
    }

    /**
     * Stops accepting new motion bundles, clears any pending bundle, and waits up to [timeoutMs]
     * for the in-flight RPC to finish (cancelling it if it exceeds the drain window).
     */
    suspend fun drainInFlight(timeoutMs: Long = DEFAULT_DRAIN_TIMEOUT_MS): Boolean {
        accepting.set(false)
        val jobToDrain = lock.withLock {
            pendingBundle = null
            inFlightJob
        }
        if (jobToDrain == null || !jobToDrain.isActive) return true

        val drained = withTimeoutOrNull(timeoutMs) {
            jobToDrain.join()
            true
        } ?: false

        if (!drained) {
            jobToDrain.cancel(CancellationException("FrameDispatcher drain timed out after ${timeoutMs}ms"))
            jobToDrain.join()
        }
        return drained
    }

    private fun startDispatchLocked(initialBundle: SensorBundle, nowNanos: Long) {
        inFlightStartedAtNanos = nowNanos
        val launched = CompletableDeferred<Unit>()
        inFlightJob = scope.launch {
            launched.await()
            var next: SensorBundle? = initialBundle
            try {
                while (next != null) {
                    val bundle = next
                    dispatchSingleBundle(bundle)
                    next = lock.withLock {
                        val candidate = pendingBundle
                        pendingBundle = null
                        if (candidate != null && accepting.get()) {
                            inFlightStartedAtNanos = clock.nanoTime()
                            candidate
                        } else {
                            inFlightStartedAtNanos = null
                            null
                        }
                    }
                }
            } finally {
                lock.withLock {
                    inFlightStartedAtNanos = null
                    if (pendingBundle == null) {
                        inFlightJob = null
                    }
                }
            }
        }
        launched.complete(Unit)
    }

    private suspend fun dispatchSingleBundle(bundle: SensorBundle) {
        // Gate 1: Check generation and epoch BEFORE dispatch
        if (!isStillCurrent(bundle)) {
            droppedStaleCount.incrementAndGet()
            return
        }

        val startNanos = clock.nanoTime()
        val receipts = mutableListOf<ChannelReceipt>()

        val gps = bundle.gps
        if (gps != null) {
            val receipt = try {
                transport.applyGps(bundle.frame, gps, rpcDeadlineMs)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                ChannelReceipt(
                    channel = org.locationlab.androidemulator.domain.SensorChannel.GPS,
                    frame = bundle.frame,
                    outcome = SubmissionOutcome.REJECTED,
                    submittedAtHostNanos = startNanos.coerceAtLeast(0L),
                    completedAtHostNanos = clock.nanoTime().coerceAtLeast(startNanos.coerceAtLeast(0L)),
                    errorCode = "TRANSPORT_${e.javaClass.simpleName}",
                )
            }
            // Gate 2: Check generation and epoch AFTER GPS await
            if (!isStillCurrent(bundle)) {
                droppedStaleCount.incrementAndGet()
                return
            }
            receipts += receipt
        }

        val raw = bundle.raw
        if (raw != null) {
            val sensorReceipts = try {
                transport.applySensors(bundle.frame, raw, rpcDeadlineMs)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                val now = clock.nanoTime().coerceAtLeast(startNanos.coerceAtLeast(0L))
                org.locationlab.androidemulator.domain.SensorChannel.REQUIRED_RAW.map { ch ->
                    ChannelReceipt(
                        channel = ch,
                        frame = bundle.frame,
                        outcome = SubmissionOutcome.REJECTED,
                        submittedAtHostNanos = startNanos.coerceAtLeast(0L),
                        completedAtHostNanos = now,
                        errorCode = "TRANSPORT_${e.javaClass.simpleName}",
                    )
                }
            }
            // Gate 3: Check generation and epoch AFTER sensor await
            if (!isStillCurrent(bundle)) {
                droppedStaleCount.incrementAndGet()
                return
            }
            receipts += sensorReceipts
        }

        dispatchedCount.incrementAndGet()
        if (receipts.isNotEmpty()) {
            onReceipts(receipts)
        }

        val elapsed = clock.nanoTime() - startNanos
        if (elapsed >= stallThresholdNanos) {
            stallPauseCount.incrementAndGet()
            onSafetyPause("RPC dispatch took ${elapsed / 1_000_000L} ms (>= ${stallThresholdNanos / 1_000_000L} ms threshold).")
        }
    }

    private fun isStillCurrent(bundle: SensorBundle): Boolean {
        if (!accepting.get()) return false
        val current = currentIdentityProvider() ?: return false
        return !bundle.frame.session.isStaleComparedTo(current)
    }

    companion object {
        const val DEFAULT_RPC_DEADLINE_MS: Long = 250L
        const val DEFAULT_STALL_THRESHOLD_NANOS: Long = 250_000_000L
        const val DEFAULT_DRAIN_TIMEOUT_MS: Long = 1_000L
    }
}
