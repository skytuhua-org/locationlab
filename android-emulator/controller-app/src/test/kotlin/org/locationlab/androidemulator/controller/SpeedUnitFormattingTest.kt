package org.locationlab.androidemulator.controller

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.locationlab.androidemulator.domain.EtaEstimate
import org.locationlab.androidemulator.domain.EtaStatus
import org.locationlab.androidemulator.domain.MotionProfile
import org.locationlab.androidemulator.domain.PlaybackRate
import org.locationlab.androidemulator.domain.Speed
import java.util.Locale

class SpeedUnitFormattingTest {

    @Test
    fun `formats speed in kmh using mps times 3_6 and never exposes mps`() {
        val speed58 = Speed.fromKilometersPerHour(58.0)
        val formatted = SpeedFormatting.formatSpeedKmh(speed58, Locale.US)
        assertEquals("58.0 km/h", formatted)
        assertTrue(!formatted.contains("m/s"))
        assertEquals("36.0 km/h", SpeedFormatting.formatSpeedKmh(10.0, Locale.US))
    }

    @Test
    fun `default dynamic max speed is 58 kmh for Car and profile defaults match`() {
        assertEquals("58", SpeedFormatting.formatKmhInput(MotionProfile.CAR.defaults.defaultMaxSpeed, Locale.US))
        assertEquals("22", SpeedFormatting.formatKmhInput(MotionProfile.BIKE.defaults.defaultMaxSpeed, Locale.US))
        assertEquals("5", SpeedFormatting.formatKmhInput(MotionProfile.WALKING.defaults.defaultMaxSpeed, Locale.US))
        assertEquals("11", SpeedFormatting.formatKmhInput(MotionProfile.RUNNING.defaults.defaultMaxSpeed, Locale.US))
    }

    @Test
    fun `parses valid kmh values across locales`() {
        val us = SpeedFormatting.parseMaxSpeedKmh("58.5", MotionProfile.CAR, Locale.US)
        assertTrue(us is SpeedValidationResult.Valid)
        assertEquals(58.5, (us as SpeedValidationResult.Valid).speed.kilometersPerHour, 1e-6)

        val de = SpeedFormatting.parseMaxSpeedKmh("42,5", MotionProfile.CAR, Locale.GERMANY)
        assertTrue(de is SpeedValidationResult.Valid)
        assertEquals(42.5, (de as SpeedValidationResult.Valid).speed.kilometersPerHour, 1e-6)
    }

    @Test
    fun `rejects negative zero NaN infinity and over-200 values`() {
        val invalidInputs = listOf("", "   ", "0", "-5", "NaN", "Infinity", "-Infinity", "200.1", "250", "58abc")
        invalidInputs.forEach { raw ->
            val result = SpeedFormatting.parseMaxSpeedKmh(raw, MotionProfile.CAR, Locale.US)
            assertTrue(result is SpeedValidationResult.Invalid, "Expected '$raw' to be rejected")
        }
    }

    @Test
    fun `rejects speed above profile supported max`() {
        val tooFastWalking = SpeedFormatting.parseMaxSpeedKmh("15", MotionProfile.WALKING, Locale.US)
        assertTrue(tooFastWalking is SpeedValidationResult.Invalid)
        val okWalking = SpeedFormatting.parseMaxSpeedKmh("6.5", MotionProfile.WALKING, Locale.US)
        assertTrue(okWalking is SpeedValidationResult.Valid)
    }

    @Test
    fun `formats all 16 playback rates cleanly`() {
        assertEquals(16, PlaybackRate.ALL.size)
        assertEquals("0.25x", SpeedFormatting.formatPlaybackRate(PlaybackRate.fromStep(1)))
        assertEquals("0.5x", SpeedFormatting.formatPlaybackRate(PlaybackRate.fromStep(2)))
        assertEquals("1.0x", SpeedFormatting.formatPlaybackRate(PlaybackRate.ONE_X))
        assertEquals("1.25x", SpeedFormatting.formatPlaybackRate(PlaybackRate.fromStep(5)))
        assertEquals("4.0x", SpeedFormatting.formatPlaybackRate(PlaybackRate.fromStep(16)))
    }

    @Test
    fun `formats ETA states`() {
        assertEquals("—", SpeedFormatting.formatEta(null))
        assertEquals("Arrived", SpeedFormatting.formatEta(EtaEstimate(EtaStatus.ARRIVED, null)))
        assertEquals("2:05", SpeedFormatting.formatEta(EtaEstimate(EtaStatus.TRAVELING, 125.0)))
        assertEquals("Paused · 1:00", SpeedFormatting.formatEta(EtaEstimate(EtaStatus.PAUSED, 60.0)))
    }
}
