package org.locationlab.androidemulator.controller

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.locationlab.androidemulator.protocol.BootstrapTicket
import org.locationlab.androidemulator.protocol.CommandCompleted
import org.locationlab.androidemulator.protocol.CommandEnvelope
import org.locationlab.androidemulator.protocol.CommandResult
import org.locationlab.androidemulator.protocol.ControlEvent
import org.locationlab.androidemulator.protocol.ControlProtocolJson
import org.locationlab.androidemulator.protocol.NegotiationResult
import org.locationlab.androidemulator.protocol.ProtocolDecodeException
import org.locationlab.androidemulator.protocol.ProtocolVersion
import org.locationlab.androidemulator.protocol.ResultStatus
import org.locationlab.androidemulator.protocol.negotiate
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

interface ControlClient {
    val events: SharedFlow<ControlEvent>
    val isConnected: Boolean

    suspend fun connect(ticket: BootstrapTicket): Result<ProtocolVersion>
    suspend fun send(envelope: CommandEnvelope): CommandResult
    suspend fun disconnect()
}

/**
 * Connects strictly over ADB reverse loopback (127.0.0.1) to the local host helper.
 * Never connects to non-loopback hosts and never exposes bootstrap ticket IDs in errors.
 */
class LoopbackControlClient(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val connectTimeoutMillis: Int = 3_000,
    private val commandTimeoutMillis: Long = 10_000L,
) : ControlClient {

    private val _events = MutableSharedFlow<ControlEvent>(
        replay = 0,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val events: SharedFlow<ControlEvent> = _events.asSharedFlow()

    @Volatile
    private var socket: Socket? = null

    @Volatile
    private var writer: BufferedWriter? = null

    private var readerJob: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val pending = ConcurrentHashMap<String, CompletableDeferred<CommandResult>>()
    private val writeLock = Any()

    override val isConnected: Boolean
        get() = socket?.let { it.isConnected && !it.isClosed } == true

    override suspend fun connect(ticket: BootstrapTicket): Result<ProtocolVersion> =
        withContext(ioDispatcher) {
            val host = BootstrapReceiver.LOOPBACK_HOST
            if (!BootstrapReceiver.isLoopbackAddress(host)) {
                return@withContext Result.failure(IllegalArgumentException("Non-loopback control endpoints are forbidden."))
            }
            disconnect()
            try {
                val newSocket = Socket()
                newSocket.connect(InetSocketAddress(host, ticket.guestPort), connectTimeoutMillis)
                val bufferedWriter = BufferedWriter(OutputStreamWriter(newSocket.getOutputStream(), Charsets.UTF_8))
                val bufferedReader = BufferedReader(InputStreamReader(newSocket.getInputStream(), Charsets.UTF_8))

                // Send single-use bootstrap ticket frame on loopback connection.
                val ticketLine = ControlProtocolJson.encode(ticket)
                synchronized(writeLock) {
                    bufferedWriter.write(ticketLine)
                    bufferedWriter.newLine()
                    bufferedWriter.flush()
                }

                // Read authentication response frame from ControlServer before starting event loop.
                newSocket.soTimeout = connectTimeoutMillis
                val authRespLine = bufferedReader.readLine()
                if (authRespLine.isNullOrBlank() || !authRespLine.contains("\"authenticated\":true")) {
                    runCatching { newSocket.close() }
                    return@withContext Result.failure(IllegalStateException("Host rejected bootstrap authentication."))
                }
                newSocket.soTimeout = 0

                socket = newSocket
                writer = bufferedWriter

                readerJob = scope.launch {
                    readLoop(bufferedReader)
                }

                val agreed = when (val result = negotiate(ProtocolVersion.CURRENT, ProtocolVersion.CURRENT)) {
                    is NegotiationResult.Compatible -> result.agreed
                    is NegotiationResult.Incompatible -> {
                        disconnect()
                        return@withContext Result.failure(IllegalStateException(result.reason))
                    }
                }
                Result.success(agreed)
            } catch (_: Exception) {
                disconnect()
                // Never embed ticket contents or raw host secrets in user-facing error text.
                Result.failure(IllegalStateException("Unable to connect to local host on loopback port ${ticket.guestPort}."))
            }
        }

    private suspend fun readLoop(reader: BufferedReader) {
        try {
            while (scope.isActive) {
                val line = reader.readLine() ?: break
                if (line.isBlank()) continue
                val event = try {
                    ControlProtocolJson.decodeControlEvent(line)
                } catch (_: ProtocolDecodeException) {
                    continue
                }
                if (event is CommandCompleted) {
                    pending.remove(event.result.requestId)?.complete(event.result)
                }
                _events.emit(event)
            }
        } catch (_: Exception) {
            // Connection closed; fail pending requests cleanly.
        } finally {
            failAllPending("Connection to host closed.")
        }
    }

    override suspend fun send(envelope: CommandEnvelope): CommandResult = withContext(ioDispatcher) {
        val activeWriter = writer
        if (!isConnected || activeWriter == null) {
            return@withContext CommandResult(
                requestId = envelope.requestId,
                status = ResultStatus.FAILED,
                errorCode = "NOT_CONNECTED",
                message = "Not connected to host.",
            )
        }
        val deferred = CompletableDeferred<CommandResult>()
        pending[envelope.requestId] = deferred
        try {
            val encoded = ControlProtocolJson.encode(envelope)
            synchronized(writeLock) {
                activeWriter.write(encoded)
                activeWriter.newLine()
                activeWriter.flush()
            }
            withTimeout(commandTimeoutMillis) {
                deferred.await()
            }
        } catch (_: Exception) {
            pending.remove(envelope.requestId)
            CommandResult(
                requestId = envelope.requestId,
                status = ResultStatus.FAILED,
                errorCode = "TRANSPORT_ERROR",
                message = "Host command did not complete.",
            )
        }
    }

    override suspend fun disconnect() = withContext(ioDispatcher) {
        readerJob?.cancel()
        readerJob = null
        try {
            writer?.close()
        } catch (_: Exception) {
        }
        writer = null
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        socket = null
        failAllPending("Disconnected from host.")
    }

    private fun failAllPending(reason: String) {
        val iterator = pending.entries.iterator()
        while (iterator.hasNext()) {
            val (requestId, deferred) = iterator.next()
            iterator.remove()
            deferred.complete(
                CommandResult(
                    requestId = requestId,
                    status = ResultStatus.FAILED,
                    errorCode = "DISCONNECTED",
                    message = reason,
                ),
            )
        }
    }
}
