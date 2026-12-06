package org.locationlab.androidemulator.bridge

import java.net.InetAddress
import java.nio.charset.StandardCharsets
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

class EmulatorAuthException(message: String, cause: Throwable? = null) : SecurityException(message, cause)

enum class EmulatorAuthMode {
    JWT_JWK,
    STATIC_BEARER_TOKEN,
}

data class EmulatorEndpoint(
    val host: String,
    val port: Int,
) {
    init {
        require(port in 1..65535) { "Port must be in 1..65535, got $port" }
        EmulatorAuthentication.requireLoopbackHost(host)
    }

    override fun toString(): String = "$host:$port"
}

/**
 * Redacted credential snapshot for an emulator gRPC connection.
 */
class EmulatorCredential(
    val mode: EmulatorAuthMode,
    val authorizationHeaderValue: String,
    val issuedAtEpochSeconds: Long,
    val expiresAtEpochSeconds: Long?,
    val credentialEpoch: Long,
    val audiences: Set<String>,
) {
    fun isExpiredAt(nowEpochSeconds: Long): Boolean =
        expiresAtEpochSeconds != null && nowEpochSeconds >= expiresAtEpochSeconds

    override fun toString(): String =
        "EmulatorCredential(mode=$mode, epoch=$credentialEpoch, audiences=${audiences.size}, secret=<redacted>)"
}

/**
 * Enforces loopback-only emulator connections, local JWT/JWK signing with
 * method-scoped audiences and short expiry, credential rotation on reconnect,
 * and log redaction. Never allows unauthenticated remote endpoints.
 */
class EmulatorAuthentication(
    private val endpoint: EmulatorEndpoint,
    private val mode: EmulatorAuthMode,
    private val staticBearerToken: String? = null,
    private val allowedAudiences: Set<String> = DEFAULT_REQUIRED_AUDIENCES,
    private val tokenLifetimeSeconds: Long = DEFAULT_TOKEN_LIFETIME_SECONDS,
    private val wallClockSeconds: () -> Long = { Instant.now().epochSecond },
) {
    private data class KeyState(
        val epoch: Long,
        val kid: String,
        val keyPair: KeyPair,
    )

    private val keyStateRef = AtomicReference<KeyState?>(null)
    private var staticEpoch: Long = 1L

    init {
        requireLoopbackHost(endpoint.host)
        require(allowedAudiences.isNotEmpty()) { "At least one JWT audience must be specified." }
        require(tokenLifetimeSeconds in 1L..MAX_TOKEN_LIFETIME_SECONDS) {
            "Token lifetime must be between 1 and $MAX_TOKEN_LIFETIME_SECONDS seconds."
        }
        when (mode) {
            EmulatorAuthMode.STATIC_BEARER_TOKEN -> {
                if (staticBearerToken.isNullOrBlank()) {
                    throw EmulatorAuthException("Static bearer token mode requires a non-blank local token.")
                }
            }
            EmulatorAuthMode.JWT_JWK -> {
                keyStateRef.set(generateKeyState(1L))
            }
        }
    }

    val currentCredentialEpoch: Long
        get() = when (mode) {
            EmulatorAuthMode.JWT_JWK -> keyStateRef.get()?.epoch ?: 0L
            EmulatorAuthMode.STATIC_BEARER_TOKEN -> staticEpoch
        }

    /**
     * Rotates signing keys (for JWT/JWK) or bumps the credential epoch on reconnect.
     */
    @Synchronized
    fun rotateCredentials(): Long {
        return when (mode) {
            EmulatorAuthMode.JWT_JWK -> {
                val nextEpoch = (keyStateRef.get()?.epoch ?: 0L) + 1L
                keyStateRef.set(generateKeyState(nextEpoch))
                nextEpoch
            }
            EmulatorAuthMode.STATIC_BEARER_TOKEN -> {
                staticEpoch += 1L
                staticEpoch
            }
        }
    }

    /**
     * Exports the public JWK Set JSON to place in the emulator's jwks discovery directory.
     * Never exports private key components.
     */
    fun exportPublicJwksJson(): String {
        val state = keyStateRef.get()
            ?: throw EmulatorAuthException("Public JWKS is only available in JWT_JWK mode.")
        val pub = state.keyPair.public as RSAPublicKey
        val n = base64UrlUnsigned(pub.modulus.toByteArray())
        val e = base64UrlUnsigned(pub.publicExponent.toByteArray())
        return """{"keys":[{"kty":"RSA","use":"sig","alg":"RS256","kid":"${state.kid}","n":"$n","e":"$e"}]}"""
    }

    /**
     * Issues a fresh short-lived credential scoped strictly to [requestedAudiences].
     */
    fun issueCredential(requestedAudiences: Set<String> = allowedAudiences): EmulatorCredential {
        requireLoopbackHost(endpoint.host)
        if (requestedAudiences.isEmpty() || !allowedAudiences.containsAll(requestedAudiences)) {
            throw EmulatorAuthException("Requested audiences exceed permitted EmulatorController methods.")
        }
        val now = wallClockSeconds()
        return when (mode) {
            EmulatorAuthMode.STATIC_BEARER_TOKEN -> {
                val token = staticBearerToken
                    ?: throw EmulatorAuthException("Missing local bearer token.")
                EmulatorCredential(
                    mode = EmulatorAuthMode.STATIC_BEARER_TOKEN,
                    authorizationHeaderValue = "Bearer $token",
                    issuedAtEpochSeconds = now,
                    expiresAtEpochSeconds = null,
                    credentialEpoch = staticEpoch,
                    audiences = requestedAudiences,
                )
            }
            EmulatorAuthMode.JWT_JWK -> {
                val state = keyStateRef.get()
                    ?: throw EmulatorAuthException("JWK signing state not initialized.")
                val exp = now + tokenLifetimeSeconds
                val jwt = signJwt(state, requestedAudiences, now, exp)
                EmulatorCredential(
                    mode = EmulatorAuthMode.JWT_JWK,
                    authorizationHeaderValue = "Bearer $jwt",
                    issuedAtEpochSeconds = now,
                    expiresAtEpochSeconds = exp,
                    credentialEpoch = state.epoch,
                    audiences = requestedAudiences,
                )
            }
        }
    }

    /**
     * Verifies a JWT issued by this authenticator's current key epoch against a target method audience.
     */
    fun verifyJwtForAudience(jwt: String, requiredAudience: String): Boolean {
        val state = keyStateRef.get() ?: return false
        val parts = jwt.split('.')
        if (parts.size != 3) return false
        val signingInput = "${parts[0]}.${parts[1]}".toByteArray(StandardCharsets.US_ASCII)
        val signatureBytes = try {
            Base64.getUrlDecoder().decode(parts[2])
        } catch (_: IllegalArgumentException) {
            return false
        }
        val verifier = Signature.getInstance("SHA256withRSA")
        verifier.initVerify(state.keyPair.public)
        verifier.update(signingInput)
        if (!verifier.verify(signatureBytes)) return false

        val payloadJson = try {
            String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8)
        } catch (_: IllegalArgumentException) {
            return false
        }
        val headerJson = try {
            String(Base64.getUrlDecoder().decode(parts[0]), StandardCharsets.UTF_8)
        } catch (_: IllegalArgumentException) {
            return false
        }
        if (!headerJson.contains("\"kid\":\"${state.kid}\"")) return false

        val expMatch = Regex("\"exp\":(\\d+)").find(payloadJson) ?: return false
        val iatMatch = Regex("\"iat\":(\\d+)").find(payloadJson) ?: return false
        val exp = expMatch.groupValues[1].toLongOrNull() ?: return false
        val iat = iatMatch.groupValues[1].toLongOrNull() ?: return false
        val now = wallClockSeconds()
        if (now < iat || now >= exp) return false
        if (exp - iat > MAX_TOKEN_LIFETIME_SECONDS) return false

        return payloadJson.contains("\"$requiredAudience\"")
    }

    private fun signJwt(state: KeyState, audiences: Set<String>, iat: Long, exp: Long): String {
        val header = """{"alg":"RS256","typ":"JWT","kid":"${state.kid}"}"""
        val audArray = audiences.sorted().joinToString(",") { "\"$it\"" }
        val jti = UUID.randomUUID().toString()
        val payload = """{"iss":"locationlab-host","aud":[$audArray],"iat":$iat,"exp":$exp,"jti":"$jti"}"""
        val encodedHeader = Base64.getUrlEncoder().withoutPadding().encodeToString(header.toByteArray(StandardCharsets.UTF_8))
        val encodedPayload = Base64.getUrlEncoder().withoutPadding().encodeToString(payload.toByteArray(StandardCharsets.UTF_8))
        val signingInput = "$encodedHeader.$encodedPayload"
        val signer = Signature.getInstance("SHA256withRSA")
        signer.initSign(state.keyPair.private)
        signer.update(signingInput.toByteArray(StandardCharsets.US_ASCII))
        val signature = Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign())
        return "$signingInput.$signature"
    }

    private fun generateKeyState(epoch: Long): KeyState {
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048)
        val kp = kpg.generateKeyPair()
        return KeyState(epoch = epoch, kid = "ll-e$epoch-${UUID.randomUUID().toString().take(8)}", keyPair = kp)
    }

    private fun base64UrlUnsigned(bytes: ByteArray): String {
        val stripped = if (bytes.size > 1 && bytes[0] == 0.toByte()) bytes.copyOfRange(1, bytes.size) else bytes
        return Base64.getUrlEncoder().withoutPadding().encodeToString(stripped)
    }

    companion object {
        const val DEFAULT_TOKEN_LIFETIME_SECONDS: Long = 60L
        const val MAX_TOKEN_LIFETIME_SECONDS: Long = 300L

        val DEFAULT_REQUIRED_AUDIENCES: Set<String> = setOf(
            "/android.emulation.control.EmulatorController/setGps",
            "/android.emulation.control.EmulatorController/getGps",
            "/android.emulation.control.EmulatorController/setSensor",
            "/android.emulation.control.EmulatorController/getSensor",
            "/android.emulation.control.EmulatorController/getPhysicalModel",
            "/android.emulation.control.EmulatorController/setPhysicalModel",
            "/android.emulation.control.EmulatorController/getStatus",
        )

        private val BEARER_PATTERN = Regex("(?i)Bearer\\s+[A-Za-z0-9._~+/=-]+")
        private val JWT_PATTERN = Regex("eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+")
        private val TOKEN_KV_PATTERN = Regex("(?i)(grpc\\.token|token|secret|ticketId|authorization)\\s*[:=]\\s*[^\\s,;\"'}]+")

        fun isLoopbackHost(host: String): Boolean {
            val trimmed = host.trim()
            if (trimmed.isEmpty()) return false
            val normalized = trimmed.removePrefix("[").removeSuffix("]")
            if (normalized == "127.0.0.1" || normalized == "::1" || normalized == "0:0:0:0:0:0:0:1") {
                return true
            }
            if (normalized.equals("localhost", ignoreCase = true)) {
                return try {
                    val addrs = InetAddress.getAllByName(normalized)
                    addrs.isNotEmpty() && addrs.all { it.isLoopbackAddress }
                } catch (_: Exception) {
                    false
                }
            }
            // Reject any literal non-loopback IP or remote hostname without DNS ambiguity
            return try {
                val isIpLiteral = normalized.all { it.isDigit() || it == '.' || it == ':' || it in 'a'..'f' || it in 'A'..'F' }
                if (!isIpLiteral) return false
                InetAddress.getByName(normalized).isLoopbackAddress
            } catch (_: Exception) {
                false
            }
        }

        fun requireLoopbackHost(host: String) {
            if (!isLoopbackHost(host)) {
                throw EmulatorAuthException("Remote or non-loopback emulator endpoint rejected: '$host'. Loopback only.")
            }
        }

        fun redactSecrets(input: String): String {
            var result = BEARER_PATTERN.replace(input, "Bearer <redacted>")
            result = JWT_PATTERN.replace(result, "<redacted-jwt>")
            result = TOKEN_KV_PATTERN.replace(result) { match ->
                "${match.groupValues[1]}=<redacted>"
            }
            return result
        }
    }
}
