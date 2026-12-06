package org.locationlab.androidemulator.simulation

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

enum class NoiseStream(val salt: Long) {
    TRAFFIC(0x1a2b3c4d5e6f7081L),
    PACE_UPLIFT(0x2b3c4d5e6f708192L),
    GPS_WANDER(0x3c4d5e6f708192a3L),
    ACCEL(0x4d5e6f708192a3b4L),
    GYRO(0x5e6f708192a3b4c5L),
    MAG(0x6f708192a3b4c5d6L),
    ATTITUDE(0x708192a3b4c5d6e7L),
    VIBRATION(0x0192a3b4c5d6e7f8L),
}

/**
 * Pure, stateless, indexed per-channel deterministic PRNG and band-limited noise evaluator.
 * Uses SplitMix64 keyed by (seed, stream, index) so:
 *  - Identical (seed, stream, time) always produces the exact same value regardless of dropped
 *    packets, frame skips, seeks, or UI refresh cadence.
 *  - Different channels never advance or perturb one another's RNG state.
 *  - High-frequency signals are Nyquist-limited below 0.45 * deliveryRateHz to prevent aliasing.
 */
object SeededNoise {
    const val DEFAULT_DELIVERY_RATE_HZ = 50.0
    private const val NYQUIST_SAFETY_FACTOR = 0.45

    fun hash64(seed: Long, stream: NoiseStream, index: Long): Long {
        var z = seed xor stream.salt xor (index * -0x61c8864680b583ebL)
        z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
        z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
        return z xor (z ushr 31)
    }

    /** Uniform double in [0.0, 1.0). */
    fun uniform01(seed: Long, stream: NoiseStream, index: Long): Double {
        val bits = hash64(seed, stream, index) ushr 11
        return bits * (1.0 / (1L shl 53).toDouble())
    }

    /** Standard normal N(0, 1) via Box-Muller on two independent indexed draws. */
    fun gaussian(seed: Long, stream: NoiseStream, index: Long): Double {
        val u1 = uniform01(seed, stream, index * 2L).coerceAtLeast(1e-12)
        val u2 = uniform01(seed, stream, index * 2L + 1L)
        return sqrt(-2.0 * ln(u1)) * cos(2.0 * PI * u2)
    }

    /**
     * Evaluates a smooth, C¹-continuous colored noise process with zero mean, approximate [rms],
     * correlation timescale [correlationSeconds], and strict bound [-bound, +bound].
     */
    fun smoothColoredNoise(
        seed: Long,
        stream: NoiseStream,
        timeSeconds: Double,
        correlationSeconds: Double,
        rms: Double,
        bound: Double,
        axisIndex: Int = 0,
    ): Double {
        require(timeSeconds.isFinite())
        require(correlationSeconds.isFinite() && correlationSeconds > 0.0)
        require(rms.isFinite() && rms >= 0.0)
        require(bound.isFinite() && bound >= 0.0)
        if (rms == 0.0 || bound == 0.0) return 0.0

        val scaled = timeSeconds / correlationSeconds
        val k0 = floor(scaled).toLong()
        val u = scaled - k0.toDouble()
        val axisOffset = axisIndex.toLong() * 1_000_000_007L

        val v0 = gaussian(seed, stream, axisOffset + k0)
        val v1 = gaussian(seed, stream, axisOffset + k0 + 1L)
        // Smoothstep interpolation preserves C¹ continuity with zero derivative at knots.
        val smooth = u * u * (3.0 - 2.0 * u)
        // Variance of (1-s)X0 + sX1 averaged over u in [0,1] is ~0.7285; normalize to preserve target RMS.
        val raw = ((1.0 - smooth) * v0 + smooth * v1) * (rms / 0.8535)
        return raw.coerceIn(-bound, bound)
    }

    /**
     * Evaluates a deterministic band-limited sum-of-sinusoids signal in [lowHz, effectiveHighHz]
     * where effectiveHighHz <= 0.45 * deliveryRateHz (Nyquist anti-aliasing).
     */
    fun bandLimitedSignal(
        seed: Long,
        stream: NoiseStream,
        timeSeconds: Double,
        lowHz: Double,
        highHz: Double,
        rms: Double,
        deliveryRateHz: Double = DEFAULT_DELIVERY_RATE_HZ,
        axisIndex: Int = 0,
    ): Double {
        require(timeSeconds.isFinite())
        require(lowHz.isFinite() && lowHz >= 0.0)
        require(highHz.isFinite() && highHz >= lowHz)
        require(rms.isFinite() && rms >= 0.0)
        require(deliveryRateHz.isFinite() && deliveryRateHz > 0.0)
        if (rms == 0.0 || highHz <= 0.0) return 0.0

        val nyquistCap = deliveryRateHz * NYQUIST_SAFETY_FACTOR
        val effectiveHigh = min(highHz, nyquistCap)
        if (effectiveHigh <= 1e-6) return 0.0
        val effectiveLow = min(lowHz, effectiveHigh * 0.5)

        // Scale amplitude proportionally when bandwidth is narrowed by a degraded delivery rate.
        val requestedSpan = (highHz - lowHz).coerceAtLeast(1e-6)
        val effectiveSpan = (effectiveHigh - effectiveLow).coerceAtLeast(0.0)
        val bandwidthScale = if (highHz > nyquistCap) {
            sqrt((effectiveSpan / requestedSpan).coerceIn(0.0, 1.0))
        } else {
            1.0
        }
        if (bandwidthScale <= 1e-6) return 0.0

        val components = 8
        val amplitudePerComponent = (rms * bandwidthScale) * sqrt(2.0 / components.toDouble())
        val axisSalt = axisIndex.toLong() * 1009L
        var sum = 0.0
        for (k in 0 until components) {
            val frac = (k + 0.5) / components.toDouble()
            val freq = effectiveLow + frac * effectiveSpan
            val phase = 2.0 * PI * uniform01(seed, stream, axisSalt + k.toLong())
            sum += amplitudePerComponent * sin(2.0 * PI * freq * timeSeconds + phase)
        }
        return sum
    }

    /**
     * Indexed white-like measurement noise quantized to an explicit execution-time grid
     * (default 50 Hz) with smooth interpolation so evaluating at any timestamp is deterministic.
     */
    fun gridMeasurementNoise(
        seed: Long,
        stream: NoiseStream,
        timeSeconds: Double,
        rms: Double,
        deliveryRateHz: Double = DEFAULT_DELIVERY_RATE_HZ,
        axisIndex: Int = 0,
    ): Double {
        require(timeSeconds.isFinite())
        require(rms.isFinite() && rms >= 0.0)
        require(deliveryRateHz.isFinite() && deliveryRateHz > 0.0)
        if (rms == 0.0) return 0.0

        val gridIndex = floor(timeSeconds * deliveryRateHz + 1e-9).toLong()
        val axisOffset = axisIndex.toLong() * 10_000_003L
        return gaussian(seed, stream, axisOffset + gridIndex) * rms
    }
}
