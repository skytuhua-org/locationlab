package org.locationlab.androidemulator.domain

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.roundToInt

object UnitConversions {
    const val KMH_PER_MPS = 3.6
    const val KNOTS_PER_MPS = 3600.0 / 1852.0
    const val STANDARD_GRAVITY_MPS2 = 9.80665

    fun kmhToMps(kmh: Double): Double {
        require(kmh.isFinite())
        return kmh / KMH_PER_MPS
    }

    fun mpsToKmh(mps: Double): Double {
        require(mps.isFinite())
        return mps * KMH_PER_MPS
    }

    fun mpsToKnots(mps: Double): Double {
        require(mps.isFinite())
        return mps * KNOTS_PER_MPS
    }

    fun knotsToMps(knots: Double): Double {
        require(knots.isFinite())
        return knots / KNOTS_PER_MPS
    }
}

@Serializable
@JvmInline
value class Speed(val metersPerSecond: Double) {
    init {
        require(metersPerSecond.isFinite())
        require(metersPerSecond >= 0.0)
    }

    val kilometersPerHour: Double
        get() = UnitConversions.mpsToKmh(metersPerSecond)

    val knots: Double
        get() = UnitConversions.mpsToKnots(metersPerSecond)

    companion object {
        fun fromKilometersPerHour(value: Double) = Speed(UnitConversions.kmhToMps(value))

        fun fromKnots(value: Double) = Speed(UnitConversions.knotsToMps(value))

        val ZERO = Speed(0.0)
    }
}

object SpeedLimits {
    val DEFAULT_DYNAMIC_MAX = Speed.fromKilometersPerHour(58.0)
    val PRODUCT_MAX = Speed.fromKilometersPerHour(200.0)
}

@Serializable
@JvmInline
value class PlaybackRate private constructor(val step: Int) {
    init {
        require(step in MIN_STEP..MAX_STEP)
    }

    val multiplier: Double
        get() = step * INCREMENT

    companion object {
        const val MIN_STEP = 1
        const val MAX_STEP = 16
        const val INCREMENT = 0.25

        val ONE_X = fromStep(4)
        val ALL = (MIN_STEP..MAX_STEP).map(::fromStep)

        fun fromStep(step: Int): PlaybackRate {
            require(step in MIN_STEP..MAX_STEP)
            return PlaybackRate(step)
        }

        fun of(multiplier: Double): PlaybackRate {
            require(multiplier.isFinite())
            require(multiplier in INCREMENT..(MAX_STEP * INCREMENT))
            val step = (multiplier / INCREMENT).roundToInt()
            require(step in MIN_STEP..MAX_STEP && abs(multiplier - step * INCREMENT) <= 1e-9)
            return PlaybackRate(step)
        }
    }
}
