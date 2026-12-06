package org.locationlab.androidemulator.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class MotionProfileTest {
    @Test
    fun `profile defaults match the specified speeds and cadence`() {
        assertEquals(58.0, MotionProfile.CAR.defaults.defaultMaxSpeed.kilometersPerHour, 1e-12)
        assertEquals(200.0, MotionProfile.CAR.defaults.maxSupportedSpeed.kilometersPerHour, 1e-12)
        assertEquals(22.0, MotionProfile.BIKE.defaults.defaultMaxSpeed.kilometersPerHour, 1e-12)
        assertEquals(60.0, MotionProfile.BIKE.defaults.maxSupportedSpeed.kilometersPerHour, 1e-12)
        assertEquals(5.0, MotionProfile.WALKING.defaults.defaultMaxSpeed.kilometersPerHour, 1e-12)
        assertEquals(8.0, MotionProfile.WALKING.defaults.maxSupportedSpeed.kilometersPerHour, 1e-12)
        assertEquals(11.0, MotionProfile.RUNNING.defaults.defaultMaxSpeed.kilometersPerHour, 1e-12)
        assertEquals(25.0, MotionProfile.RUNNING.defaults.maxSupportedSpeed.kilometersPerHour, 1e-12)
        assertEquals(0.0, MotionProfile.STATIONARY.defaults.defaultMaxSpeed.kilometersPerHour, 1e-12)
        assertEquals(0.0, MotionProfile.STATIONARY.defaults.maxSupportedSpeed.kilometersPerHour, 1e-12)
        assertEquals(0.0, MotionProfile.CAR.defaults.cadenceHz)
        assertEquals(1.3, MotionProfile.BIKE.defaults.cadenceHz)
        assertEquals(1.8, MotionProfile.WALKING.defaults.cadenceHz)
        assertEquals(2.7, MotionProfile.RUNNING.defaults.cadenceHz)
        assertEquals(0.0, MotionProfile.STATIONARY.defaults.cadenceHz)
    }

    @Test
    fun `all profile defaults and mounts are valid`() {
        for (profile in MotionProfile.entries) {
            assertTrue(profile.supports(profile.defaults.defaultMount))
            assertEquals(profile, MotionConfiguration(profile).profile)
            assertTrue(profile.defaults.defaultMaxSpeed.metersPerSecond <= profile.defaults.maxSupportedSpeed.metersPerSecond)
        }
        assertFalse(MotionProfile.STATIONARY.isMoving)
        assertTrue(MotionProfile.CAR.isMoving)
    }

    @Test
    fun `moving profile speed limits include inclusive boundaries`() {
        assertEquals(60.0, MotionProfile.BIKE.validateMaxSpeed(Speed.fromKilometersPerHour(60.0)).kilometersPerHour, 1e-12)
        assertEquals(200.0, MotionProfile.CAR.validateMaxSpeed(Speed.fromKilometersPerHour(200.0)).kilometersPerHour, 1e-12)
        assertThrows(IllegalArgumentException::class.java) {
            MotionProfile.BIKE.validateMaxSpeed(Speed.fromKilometersPerHour(60.01))
        }
        assertThrows(IllegalArgumentException::class.java) {
            MotionProfile.CAR.validateMaxSpeed(Speed.fromKilometersPerHour(200.01))
        }
        for (profile in MotionProfile.entries.filter { it.isMoving }) {
            assertThrows(IllegalArgumentException::class.java) { profile.validateMaxSpeed(Speed.ZERO) }
        }
    }

    @Test
    fun `stationary accepts only zero speed`() {
        assertEquals(Speed.ZERO, MotionProfile.STATIONARY.validateMaxSpeed(Speed.ZERO))
        assertThrows(IllegalArgumentException::class.java) {
            MotionProfile.STATIONARY.validateMaxSpeed(Speed.fromKilometersPerHour(0.01))
        }
    }

    @Test
    fun `configuration rejects unsupported mounts`() {
        assertThrows(IllegalArgumentException::class.java) {
            MotionConfiguration(MotionProfile.CAR, DeviceMount.HANDLEBAR)
        }
        assertThrows(IllegalArgumentException::class.java) {
            MotionConfiguration(MotionProfile.RUNNING, DeviceMount.FLAT)
        }
    }

    @Test
    fun `mount attitude returns gravity in the device frame`() {
        val gravityWorld = Vec3(0.0, 0.0, -UnitConversions.STANDARD_GRAVITY_MPS2)
        val flatReading = -DeviceMount.FLAT.attitudeInVehicleFrame().inverse().rotate(gravityWorld)
        val pocketReading = -DeviceMount.POCKET.attitudeInVehicleFrame().inverse().rotate(gravityWorld)

        assertVectorEquals(Vec3(0.0, 0.0, UnitConversions.STANDARD_GRAVITY_MPS2), flatReading)
        assertVectorEquals(Vec3(0.0, UnitConversions.STANDARD_GRAVITY_MPS2, 0.0), pocketReading)
    }

    @Test
    fun `hold accepts every profile while drive and GPX enforce request rules`() {
        val target = GeoCoordinate(47.0, -122.0)
        for (profile in MotionProfile.entries) {
            SimulationRequest(
                SimulationMode.HOLD,
                SimulationSource.HoldAt(target),
                MotionConfiguration(profile),
                seed = 1L,
                maxSpeed = Speed(500.0),
            )
        }

        assertThrows(IllegalArgumentException::class.java) {
            SimulationRequest(
                SimulationMode.DRIVE,
                SimulationSource.DriveTo(destination = target),
                MotionConfiguration(MotionProfile.STATIONARY),
                seed = 1L,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            SimulationRequest(
                SimulationMode.GPX,
                SimulationSource.GpxReplay("library"),
                MotionConfiguration(MotionProfile.CAR),
                seed = 1L,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            SimulationRequest(
                SimulationMode.DRIVE,
                SimulationSource.DriveTo(destination = target),
                MotionConfiguration(MotionProfile.CAR),
                seed = 1L,
                gpxTiming = GpxTimingMode.RECORDED,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            SimulationRequest(
                SimulationMode.DRIVE,
                SimulationSource.DriveTo(destination = target),
                MotionConfiguration(MotionProfile.CAR),
                seed = 1L,
                toStart = true,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            SimulationRequest(
                SimulationMode.HOLD,
                SimulationSource.HoldAt(target),
                MotionConfiguration(MotionProfile.CAR),
                seed = 1L,
                playbackRate = PlaybackRate.fromStep(8),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            SimulationRequest(
                SimulationMode.HOLD,
                SimulationSource.HoldAt(target),
                MotionConfiguration(MotionProfile.CAR),
                seed = 1L,
                terminalPolicy = TerminalPolicy.RESTORE_ON_ARRIVAL,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            SimulationRequest(
                SimulationMode.HOLD,
                SimulationSource.DriveTo(destination = target),
                MotionConfiguration(MotionProfile.CAR),
                seed = 1L,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            SimulationRequest(
                SimulationMode.DRIVE,
                SimulationSource.DriveTo(destination = target),
                MotionConfiguration(MotionProfile.WALKING),
                seed = 1L,
                maxSpeed = Speed.fromKilometersPerHour(9.0),
            )
        }
        SimulationRequest(
            SimulationMode.GPX,
            SimulationSource.GpxReplay("library"),
            MotionConfiguration(MotionProfile.CAR),
            seed = 1L,
            gpxTiming = GpxTimingMode.DYNAMIC,
        )
    }

    private fun assertVectorEquals(expected: Vec3, actual: Vec3) {
        assertEquals(expected.x, actual.x, 1e-12)
        assertEquals(expected.y, actual.y, 1e-12)
        assertEquals(expected.z, actual.z, 1e-12)
    }
}
