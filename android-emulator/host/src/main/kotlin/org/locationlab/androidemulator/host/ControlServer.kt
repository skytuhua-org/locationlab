package org.locationlab.androidemulator.host

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.locationlab.androidemulator.bridge.EmulatorAuthentication
import org.locationlab.androidemulator.protocol.CommandCompleted
import org.locationlab.androidemulator.protocol.ControlEvent
import org.locationlab.androidemulator.protocol.ControlProtocolJson
import org.locationlab.androidemulator.protocol.ProtocolDecodeException
import org.locationlab.androidemulator.protocol.ProtocolError
import org.locationlab.androidemulator.protocol.SnapshotUpdated
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.Closeable
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets

@Serializable
data class ControlAuthRequest(
    val ticketId: String? = null,
    val avdEpoch: String? = null,
    val helperCertificateSha256: String? = null,
    val sessionToken: String? = null,
)

@Serializable
data class ControlAuthResponse(
    val authenticated: Boolean,
    val sessionToken: String? = null,
    val errorCode: String? = null,
    val message: String? = null,
)

/**
 * Loopback-only TCP JSON-lines local control server.
 *
 * Security invariants:
 * - Strictly binds to loopback (`127.0.0.1` / `::1`); rejects any non-loopback host.
 * - Requires every client socket to authenticate with a valid single-use [BootstrapTicket]
 *   (or an active session token issued from one) before processing any [CommandEnvelope].
 */
class ControlServer(
    private val scope: CoroutineScope,
    private val coordinator: SessionCoordinator,
    private val bootstrap: ControllerBootstrap,
    private val bindHost: String = "127.0.0.1",
    private val requestedPort: Int = 0,
    private val events: SharedFlow<ControlEvent>? = null,
) : Closeable {

    private val authJson = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    init {
        EmulatorAuthentication.requireLoopbackHost(bindHost)
        require(requestedPort in 0..65535) { "Port must be in 0..65535." }
    }

    val boundPort: Int
        get() = serverSocket?.localPort ?: -1

    fun start(): Int {
        if (serverSocket != null) return boundPort
        val bindAddr = InetAddress.getByName(bindHost)
        require(bindAddr.isLoopbackAddress) { "ControlServer may only bind to a loopback address." }

        val socket = ServerSocket(requestedPort, 16, bindAddr)
        serverSocket = socket
        acceptJob = scope.launch(Dispatchers.IO) {
            while (isActive && !socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (_: Exception) {
                    break
                }
                launch(Dispatchers.IO) { handleClient(client) }
            }
        }
        return socket.localPort
    }

    private suspend fun handleClient(socket: Socket) {
        socket.use { sock ->
            sock.soTimeout = 30_000
            val reader = BufferedReader(InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8))
            val writer = BufferedWriter(OutputStreamWriter(sock.getOutputStream(), StandardCharsets.UTF_8))

            // First line must be an authentication handshake
            val authLine = reader.readLine() ?: return
            val authReq = try {
                authJson.decodeFromString(ControlAuthRequest.serializer(), authLine)
            } catch (_: Exception) {
                writeLine(
                    writer,
                    authJson.encodeToString(
                        ControlAuthResponse.serializer(),
                        ControlAuthResponse(false, errorCode = "INVALID_AUTH_FRAME", message = "Malformed auth frame."),
                    ),
                )
                return
            }

            val authResp = authenticate(authReq)
            writeLine(writer, authJson.encodeToString(ControlAuthResponse.serializer(), authResp))
            if (!authResp.authenticated) {
                return
            }

            val streamingEvents = events != null
            sock.soTimeout = if (streamingEvents) 0 else 15_000
            val writeLock = Any()
            val eventForwarder = events?.let { flow ->
                scope.launch(Dispatchers.IO) {
                    flow.collect { event ->
                        val encoded = ControlProtocolJson.encode(event)
                        synchronized(writeLock) {
                            runCatching { writeLine(writer, encoded) }
                        }
                    }
                }
            }

            try {
                if (streamingEvents) {
                    // Push current snapshot so newly connected controller renders live state immediately.
                    val initialSnap = ControlProtocolJson.encode(SnapshotUpdated(coordinator.currentSnapshot()) as ControlEvent)
                    synchronized(writeLock) {
                        runCatching { writeLine(writer, initialSnap) }
                    }
                }

                // Authenticated command loop
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isBlank()) continue
                    val responseLine = if (streamingEvents) {
                        val responseEvent: ControlEvent = try {
                            val envelope = ControlProtocolJson.decodeCommandEnvelope(line)
                            val result = coordinator.handleCommand(envelope)
                            CommandCompleted(result)
                        } catch (e: ProtocolDecodeException) {
                            ProtocolError("PROTOCOL_DECODE_ERROR", e.message ?: "Invalid frame")
                        }
                        ControlProtocolJson.encode(responseEvent)
                    } else {
                        try {
                            val envelope = ControlProtocolJson.decodeCommandEnvelope(line)
                            val result = coordinator.handleCommand(envelope)
                            ControlProtocolJson.encode(result)
                        } catch (e: ProtocolDecodeException) {
                            ControlProtocolJson.encode(ProtocolError("PROTOCOL_DECODE_ERROR", e.message ?: "Invalid frame") as ControlEvent)
                        }
                    }
                    synchronized(writeLock) {
                        writeLine(writer, responseLine)
                    }
                }
            } finally {
                eventForwarder?.cancel()
            }
        }
    }

    private fun authenticate(req: ControlAuthRequest): ControlAuthResponse {
        val existingToken = req.sessionToken
        if (!existingToken.isNullOrBlank()) {
            return if (bootstrap.isValidSessionToken(existingToken, req.avdEpoch)) {
                ControlAuthResponse(authenticated = true, sessionToken = existingToken)
            } else {
                ControlAuthResponse(false, errorCode = "INVALID_SESSION_TOKEN", message = "Session token rejected.")
            }
        }

        val ticketId = req.ticketId
        val avdEpoch = req.avdEpoch
        val fp = req.helperCertificateSha256
        if (ticketId.isNullOrBlank() || avdEpoch.isNullOrBlank() || fp.isNullOrBlank()) {
            return ControlAuthResponse(false, errorCode = "MISSING_CREDENTIALS", message = "Ticket credentials required.")
        }

        return when (val res = bootstrap.redeemTicket(ticketId, avdEpoch, fp)) {
            is BootstrapRedemptionResult.Authenticated -> ControlAuthResponse(
                authenticated = true,
                sessionToken = res.sessionToken.tokenValue,
            )
            is BootstrapRedemptionResult.Rejected -> ControlAuthResponse(
                authenticated = false,
                errorCode = res.reason.name,
                message = res.message,
            )
        }
    }

    private fun writeLine(writer: BufferedWriter, line: String) {
        writer.write(line)
        writer.newLine()
        writer.flush()
    }

    override fun close() {
        acceptJob?.cancel()
        runCatching { serverSocket?.close() }
        serverSocket = null
    }
}
