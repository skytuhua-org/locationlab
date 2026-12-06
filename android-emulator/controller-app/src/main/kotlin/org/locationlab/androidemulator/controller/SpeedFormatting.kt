package org.locationlab.androidemulator.controller

import org.locationlab.androidemulator.domain.EtaEstimate
import org.locationlab.androidemulator.domain.EtaStatus
import org.locationlab.androidemulator.domain.MotionProfile
import org.locationlab.androidemulator.domain.PlaybackRate
import org.locationlab.androidemulator.domain.Speed
import org.locationlab.androidemulator.domain.SpeedLimits
import org.locationlab.androidemulator.domain.UnitConversions
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.text.NumberFormat
import java.text.ParsePosition
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

sealed interface SpeedValidationResult {
    data class Valid(val speed: Speed) : SpeedValidationResult
    data class Invalid(val message: String) : SpeedValidationResult
}

object SpeedFormatting {

    fun formatSpeedKmh(speed: Speed, locale: Locale = Locale.getDefault()): String {
        val kmh = speed.metersPerSecond * UnitConversions.KMH_PER_MPS
        return formatKmhValue(kmh, locale) + " km/h"
    }

    fun formatSpeedKmh(speedMps: Double, locale: Locale = Locale.getDefault()): String {
        if (!speedMps.isFinite() || speedMps < 0.0) return "— km/h"
        val kmh = speedMps * UnitConversions.KMH_PER_MPS
        return formatKmhValue(kmh, locale) + " km/h"
    }

    fun formatKmhInput(speed: Speed, locale: Locale = Locale.getDefault()): String {
        val kmh = speed.kilometersPerHour
        val rounded = kmh.roundToInt()
        return if (abs(kmh - rounded) < 1e-6) {
            rounded.toString()
        } else {
            formatKmhValue(kmh, locale)
        }
    }

    private fun formatKmhValue(kmh: Double, locale: Locale): String {
        val formatter = DecimalFormat("0.0", DecimalFormatSymbols.getInstance(locale))
        return formatter.format(kmh)
    }

    fun parseMaxSpeedKmh(
        rawInput: String,
        profile: MotionProfile,
        locale: Locale = Locale.getDefault(),
    ): SpeedValidationResult {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            return SpeedValidationResult.Invalid("Enter a max speed in km/h.")
        }
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower == "nan" || lower.contains("inf")) {
            return SpeedValidationResult.Invalid("Speed must be a finite number.")
        }

        val parsed = parseLocaleDouble(trimmed, locale)
            ?: return SpeedValidationResult.Invalid("Enter a valid number in km/h.")

        if (!parsed.isFinite()) {
            return SpeedValidationResult.Invalid("Speed must be a finite number.")
        }
        if (parsed <= 0.0) {
            return SpeedValidationResult.Invalid("Max speed must be greater than 0 km/h.")
        }
        val productMaxKmh = SpeedLimits.PRODUCT_MAX.kilometersPerHour
        if (parsed > productMaxKmh) {
            return SpeedValidationResult.Invalid("Max speed cannot exceed ${productMaxKmh.roundToInt()} km/h.")
        }
        val profileMaxKmh = profile.defaults.maxSupportedSpeed.kilometersPerHour
        if (profile.isMoving && parsed > profileMaxKmh) {
            return SpeedValidationResult.Invalid(
                "Max speed for ${profileDisplayName(profile)} cannot exceed ${profileMaxKmh.roundToInt()} km/h.",
            )
        }
        return SpeedValidationResult.Valid(Speed.fromKilometersPerHour(parsed))
    }

    private fun parseLocaleDouble(text: String, locale: Locale): Double? {
        val formatter = NumberFormat.getNumberInstance(locale)
        formatter.isGroupingUsed = false
        val pos = ParsePosition(0)
        val number = formatter.parse(text, pos)
        if (number != null && pos.index == text.length && pos.errorIndex == -1) {
            return number.toDouble()
        }
        // Also accept invariant dot notation if locale uses comma, as long as there are no stray chars.
        if (locale != Locale.US) {
            val usFormatter = NumberFormat.getNumberInstance(Locale.US)
            usFormatter.isGroupingUsed = false
            val usPos = ParsePosition(0)
            val usNumber = usFormatter.parse(text, usPos)
            if (usNumber != null && usPos.index == text.length && usPos.errorIndex == -1) {
                return usNumber.toDouble()
            }
        }
        return null
    }

    fun formatPlaybackRate(rate: PlaybackRate, locale: Locale = Locale.US): String {
        val value = rate.multiplier
        val pattern = if (abs(value * 4.0 - (value * 4.0).roundToInt()) < 1e-6 &&
            abs(value * 2.0 - (value * 2.0).roundToInt()) > 1e-6
        ) {
            "0.00"
        } else {
            "0.0"
        }
        val formatter = DecimalFormat(pattern, DecimalFormatSymbols.getInstance(locale))
        return "${formatter.format(value)}x"
    }

    fun formatEta(eta: EtaEstimate?): String {
        if (eta == null) return "—"
        return when (eta.status) {
            EtaStatus.ARRIVED -> "Arrived"
            EtaStatus.NOT_APPLICABLE -> "—"
            EtaStatus.PAUSED -> "Paused · ${formatDurationSeconds(eta.remainingSeconds ?: 0.0)}"
            EtaStatus.TRAVELING -> formatDurationSeconds(eta.remainingSeconds ?: 0.0)
        }
    }

    fun formatDurationSeconds(seconds: Double): String {
        if (!seconds.isFinite() || seconds < 0.0) return "—"
        val total = seconds.roundToInt()
        val hours = total / 3600
        val minutes = (total % 3600) / 60
        val secs = total % 60
        return if (hours > 0) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, secs)
        } else {
            String.format(Locale.US, "%d:%02d", minutes, secs)
        }
    }

    fun profileDisplayName(profile: MotionProfile): String = when (profile) {
        MotionProfile.CAR -> "Car"
        MotionProfile.BIKE -> "Bike"
        MotionProfile.WALKING -> "Walking"
        MotionProfile.RUNNING -> "Running"
        MotionProfile.STATIONARY -> "Stationary"
    }
}
