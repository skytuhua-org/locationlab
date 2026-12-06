package org.locationlab.androidemulator.host

import org.locationlab.androidemulator.bridge.SubprocessRunner
import org.locationlab.androidemulator.protocol.BootstrapTicket
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

enum class BootstrapRejectionReason {
    UNKNOWN_TICKET,
    ALREADY_USED,
    EXPIRED,
    WRONG_AVD_EPOCH,
    FINGERPRINT_MISMATCH,
}

sealed interface BootstrapRedemptionResult {
    data class Authenticated(val sessionToken: ControlSessionToken) : BootstrapRedemptionResult
    data class Rejected(val reason: BootstrapRejectionReason, val message: String) : BootstrapRedemptionResult
}

/**
 * Redacted session token returned after redeeming a single-use [BootstrapTicket].
 */
class ControlSessionToken(
    val tokenValue: String,
    val avdEpoch: String,
    val issuedAtEpochMillis: Long,
) {
    override fun toString(): String = "ControlSessionToken(avdEpoch=$avdEpoch, token=<redacted>)"
}

/**
 * Manages:
 * - Pinned helper public-key SHA-256 fingerprint
 * - ADB reverse port forwarding (`adb -s <serial> reverse tcp:<guestPort> tcp:<hostPort>`)
 * - Single-use 30-second [BootstrapTicket] issuance and redemption scoped to AVD epoch + fingerprint
 * - Rejection of replay, expiry, wrong AVD identity, and mismatched fingerprint
 */
class ControllerBootstrap(
    val helperCertificateSha256: String = generatePinnedFingerprint(),
    private val subprocessRunner: SubprocessRunner = SubprocessRunner.DEFAULT,
    private val wallClockMillis: () -> Long = System::currentTimeMillis,
    private val adbExecutable: String = "adb",
) {
    private data class IssuedRecord(
        val ticket: BootstrapTicket,
        var redeemed: Boolean = false,
    )

    private val random = SecureRandom()
    private val issuedTickets = ConcurrentHashMap<String, IssuedRecord>()
    private val activeSessions = ConcurrentHashMap<String, ControlSessionToken>()

    init {
        require(helperCertificateSha256.matches(Regex("[0-9a-f]{64}"))) {
            "helperCertificateSha256 must be a 64-character lowercase hex SHA-256."
        }
    }

    fun setupAdbReverse(
        serial: String,
        guestPort: Int,
        hostPort: Int,
        timeoutMs: Long = 5_000L,
    ): Boolean {
        require(serial.isNotBlank() && serial.startsWith("emulator-")) { "Invalid emulator serial '$serial'." }
        require(guestPort in 1..65535 && hostPort in 1..65535) { "Ports must be in 1..65535." }
        val result = subprocessRunner.run(
            listOf(adbExecutable, "-s", serial, "reverse", "tcp:$guestPort", "tcp:$hostPort"),
            timeoutMs,
        )
        return !result.timedOut && result.exitCode == 0
    }

    fun removeAdbReverse(serial: String, guestPort: Int, timeoutMs: Long = 5_000L): Boolean {
        require(serial.isNotBlank() && serial.startsWith("emulator-"))
        require(guestPort in 1..65535)
        val result = subprocessRunner.run(
            listOf(adbExecutable, "-s", serial, "reverse", "--remove", "tcp:$guestPort"),
            timeoutMs,
        )
        return !result.timedOut && result.exitCode == 0
    }

    fun issueTicket(
        avdEpoch: String,
        guestPort: Int,
        lifetimeMillis: Long = BootstrapTicket.MAX_LIFETIME_MILLIS,
    ): BootstrapTicket {
        require(lifetimeMillis in 1L..BootstrapTicket.MAX_LIFETIME_MILLIS) {
            "Bootstrap ticket lifetime must be in 1..${BootstrapTicket.MAX_LIFETIME_MILLIS} ms."
        }
        val now = wallClockMillis()
        val ticketId = randomToken(24)
        val ticket = BootstrapTicket(
            ticketId = ticketId,
            avdEpoch = avdEpoch,
            helperCertificateSha256 = helperCertificateSha256,
            guestPort = guestPort,
            issuedAtEpochMillis = now,
            expiresAtEpochMillis = now + lifetimeMillis,
        )
        issuedTickets[ticketId] = IssuedRecord(ticket = ticket, redeemed = false)
        return ticket
    }

    @Synchronized
    fun redeemTicket(
        ticketId: String,
        avdEpoch: String,
        presentedFingerprintSha256: String,
    ): BootstrapRedemptionResult {
        val record = issuedTickets[ticketId]
            ?: return BootstrapRedemptionResult.Rejected(
                BootstrapRejectionReason.UNKNOWN_TICKET,
                "Bootstrap ticket not recognized.",
            )

        if (record.redeemed) {
            return BootstrapRedemptionResult.Rejected(
                BootstrapRejectionReason.ALREADY_USED,
                "Bootstrap ticket has already been redeemed (replay rejected).",
            )
        }

        val now = wallClockMillis()
        if (!record.ticket.isValidAt(now)) {
            return BootstrapRedemptionResult.Rejected(
                BootstrapRejectionReason.EXPIRED,
                "Bootstrap ticket expired.",
            )
        }

        if (record.ticket.avdEpoch != avdEpoch) {
            return BootstrapRedemptionResult.Rejected(
                BootstrapRejectionReason.WRONG_AVD_EPOCH,
                "Bootstrap ticket does not match the target AVD epoch.",
            )
        }

        if (!constantTimeEquals(record.ticket.helperCertificateSha256, presentedFingerprintSha256)) {
            return BootstrapRedemptionResult.Rejected(
                BootstrapRejectionReason.FINGERPRINT_MISMATCH,
                "Helper certificate fingerprint mismatch.",
            )
        }

        // Single-use: mark redeemed before issuing session token
        record.redeemed = true
        val token = ControlSessionToken(
            tokenValue = randomToken(32),
            avdEpoch = avdEpoch,
            issuedAtEpochMillis = now,
        )
        activeSessions[token.tokenValue] = token
        return BootstrapRedemptionResult.Authenticated(token)
    }

    fun isValidSessionToken(tokenValue: String, expectedAvdEpoch: String? = null): Boolean {
        val session = activeSessions[tokenValue] ?: return false
        return expectedAvdEpoch == null || session.avdEpoch == expectedAvdEpoch
    }

    fun revokeAllSessions() {
        activeSessions.clear()
        issuedTickets.clear()
    }

    private fun randomToken(numBytes: Int): String {
        val bytes = ByteArray(numBytes)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) {
            diff = diff or (a[i].code xor b[i].code)
        }
        return diff == 0
    }

    companion object {
        fun generatePinnedFingerprint(): String {
            val kpg = KeyPairGenerator.getInstance("RSA")
            kpg.initialize(2048)
            val kp = kpg.generateKeyPair()
            val digest = MessageDigest.getInstance("SHA-256").digest(kp.public.encoded)
            return digest.joinToString("") { "%02x".format(it) }
        }
    }
}
