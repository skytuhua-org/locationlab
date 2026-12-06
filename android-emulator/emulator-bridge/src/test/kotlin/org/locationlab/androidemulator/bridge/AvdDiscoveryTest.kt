package org.locationlab.androidemulator.bridge

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class AvdDiscoveryTest {

    @Test
    fun `parses adb devices -l and filters online emulators`() {
        val output = """
            List of devices attached
            emulator-5554          device product:sdk_gphone64_arm64 model:sdk_gphone64_arm64 device:emu64a transport_id:1
            emulator-5556          offline transport_id:2
            R5CT1234567            device product:dm1q model:SM_S911U1 device:dm1q transport_id:3
        """.trimIndent()

        val all = AvdDiscovery.parseAdbDevices(output)
        assertEquals(3, all.size)

        val onlineEmulators = all.filter { it.isEmulator && it.isOnline }
        assertEquals(1, onlineEmulators.size)
        assertEquals("emulator-5554", onlineEmulators[0].serial)
        assertEquals("emu64a", onlineEmulators[0].device)
        assertEquals("1", onlineEmulators[0].transportId)
    }

    @Test
    fun `merges pid ini and pid info ini and detects PID reuse via boot epoch`(@TempDir tempDir: Path) {
        Files.writeString(
            tempDir.resolve("pid_4242.ini"),
            """
            port.serial=5554
            grpc.port=8554
            grpc.token=super-secret-token-value
            avd.id=Pixel_9_API_35
            avd.name=Pixel_9_API_35
            avd.dir=/home/dev/.android/avd/Pixel_9_API_35.avd
            """.trimIndent(),
        )
        Files.writeString(
            tempDir.resolve("pid_4242_info.ini"),
            """
            cmdline=emulator -avd Pixel_9_API_35
            """.trimIndent(),
        )

        var currentBootEpoch = 1_700_000_000_000L
        val discovery = AvdDiscovery(
            processInspector = ProcessInspector { pid -> if (pid == 4242L) currentBootEpoch else null },
            adbRunner = { _, _ ->
                SubprocessResult(
                    exitCode = 0,
                    stdout = "List of devices attached\nemulator-5554 device device:emu64a transport_id:1\n",
                    stderr = "",
                )
            },
        )

        val first = discovery.discoverRunningEmulators(extraDiscoveryDirs = listOf(tempDir))
        assertEquals(1, first.size)
        val firstIdentity = first[0].identity
        assertEquals("Pixel_9_API_35", firstIdentity.avdName)
        assertEquals("emulator-5554", firstIdentity.serial)
        assertEquals(4242L, firstIdentity.pid)
        assertEquals(8554, firstIdentity.grpcPort)
        assertFalse(first[0].toString().contains("super-secret-token-value"))

        // Simulate PID reuse / emulator restart with identical PID & serial but new process start epoch
        currentBootEpoch += 60_000L
        val second = discovery.discoverRunningEmulators(extraDiscoveryDirs = listOf(tempDir))
        assertEquals(1, second.size)
        val secondIdentity = second[0].identity

        assertFalse(firstIdentity.isSameRuntimeInstance(secondIdentity))
        assertTrue(secondIdentity.hasRestartedSince(firstIdentity))
        assertNotEquals(firstIdentity.emulatorEpoch, secondIdentity.emulatorEpoch)
        assertNotEquals(firstIdentity.epochSha256, secondIdentity.epochSha256)
    }

    @Test
    fun `discovers Android SDK from ANDROID_SDK_ROOT`(@TempDir tempDir: Path) {
        val platformTools = Files.createDirectories(tempDir.resolve("platform-tools"))
        val emulatorDir = Files.createDirectories(tempDir.resolve("emulator"))
        Files.writeString(platformTools.resolve("adb"), "")
        Files.writeString(emulatorDir.resolve("emulator"), "")

        val discovery = AvdDiscovery(
            env = mapOf("ANDROID_SDK_ROOT" to tempDir.toString()),
            osName = "Linux",
            userHome = tempDir,
        )
        val sdk = discovery.discoverSdk()
        assertNotNull(sdk)
        assertEquals(tempDir, sdk!!.sdkRoot)
        assertEquals(platformTools.resolve("adb"), sdk.adbExecutable)
        assertEquals(emulatorDir.resolve("emulator"), sdk.emulatorExecutable)
    }

    @Test
    fun `authentication enforces loopback only, method-scoped JWT, expiry, rotation, and redaction`() {
        // Remote endpoints must be rejected
        assertThrows(EmulatorAuthException::class.java) {
            EmulatorEndpoint("192.168.1.50", 8554)
        }
        assertThrows(EmulatorAuthException::class.java) {
            EmulatorEndpoint("0.0.0.0", 8554)
        }
        assertThrows(EmulatorAuthException::class.java) {
            EmulatorEndpoint("example.com", 8554)
        }

        var nowSec = 1_700_000_000L
        val auth = EmulatorAuthentication(
            endpoint = EmulatorEndpoint("127.0.0.1", 8554),
            mode = EmulatorAuthMode.JWT_JWK,
            tokenLifetimeSeconds = 30L,
            wallClockSeconds = { nowSec },
        )

        val jwks = auth.exportPublicJwksJson()
        assertTrue(jwks.contains("\"kty\":\"RSA\""))
        assertFalse(jwks.contains("\"d\":")) // Never leaks private key

        val setGpsAud = "/android.emulation.control.EmulatorController/setGps"
        val getGpsAud = "/android.emulation.control.EmulatorController/getGps"
        val cred = auth.issueCredential(setOf(setGpsAud))
        val rawJwt = cred.authorizationHeaderValue.removePrefix("Bearer ")

        assertTrue(auth.verifyJwtForAudience(rawJwt, setGpsAud))
        assertFalse(auth.verifyJwtForAudience(rawJwt, getGpsAud))
        assertFalse(cred.toString().contains(rawJwt))

        // Redaction utility scrubs bearer tokens and JWTs
        val redacted = EmulatorAuthentication.redactSecrets("Auth failed: Bearer $rawJwt grpc.token=abc123")
        assertFalse(redacted.contains(rawJwt))
        assertFalse(redacted.contains("abc123"))

        // Expiry invalidates JWT
        nowSec += 31L
        assertFalse(auth.verifyJwtForAudience(rawJwt, setGpsAud))

        // Rotation on reconnect invalidates prior epoch tokens even if within time window
        nowSec -= 20L
        assertTrue(auth.verifyJwtForAudience(rawJwt, setGpsAud))
        val nextEpoch = auth.rotateCredentials()
        assertEquals(2L, nextEpoch)
        assertFalse(auth.verifyJwtForAudience(rawJwt, setGpsAud))
    }
}
