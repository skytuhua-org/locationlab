package org.locationlab.androidemulator.routing

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

interface RoutingProvider {
    suspend fun route(request: RouteRequest): RoutingResult<NormalizedRoute>
}

internal data class BoundedHttpResponse(
    val statusCode: Int,
    val bodyText: String,
)

internal object BoundedHttpClient {
    fun defaultClient(policy: ProviderPolicy): OkHttpClient =
        OkHttpClient.Builder()
            .connectTimeout(policy.timeoutMillis, TimeUnit.MILLISECONDS)
            .readTimeout(policy.timeoutMillis, TimeUnit.MILLISECONDS)
            .writeTimeout(policy.timeoutMillis, TimeUnit.MILLISECONDS)
            .callTimeout(policy.timeoutMillis, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .build()

    suspend fun execute(
        client: OkHttpClient,
        request: Request,
        policy: ProviderPolicy,
    ): RoutingResult<BoundedHttpResponse> {
        val call = client.newCall(request)
        return try {
            suspendCancellableCoroutine { continuation ->
                continuation.invokeOnCancellation { call.cancel() }
                call.enqueue(
                    object : Callback {
                        override fun onFailure(call: Call, e: IOException) {
                            if (!continuation.isActive) return
                            if (call.isCanceled()) {
                                val err = if (e is InterruptedIOException && e.message?.contains("timeout", ignoreCase = true) == true) {
                                    RoutingError.Timeout(policy.timeoutMillis, e.message ?: "Call timed out")
                                } else {
                                    RoutingError.Cancelled("HTTP call cancelled")
                                }
                                continuation.resume(RoutingResult.Failure(err))
                                return
                            }
                            continuation.resume(RoutingResult.Failure(classifyIoException(e, policy.timeoutMillis)))
                        }

                        override fun onResponse(call: Call, response: Response) {
                            response.use { resp ->
                                if (!continuation.isActive) return
                                val contentLength = resp.header("Content-Length")?.toLongOrNull()
                                val headerCheck = policy.validateResponseSize(contentLengthHeader = contentLength)
                                if (headerCheck is RoutingResult.Failure) {
                                    continuation.resume(headerCheck)
                                    return
                                }

                                val body = resp.body
                                if (body == null) {
                                    continuation.resume(
                                        RoutingResult.Failure(
                                            RoutingError.InvalidResponse("Empty HTTP response body", httpStatus = resp.code),
                                        ),
                                    )
                                    return
                                }

                                val textResult = readBoundedUtf8(body.byteStream(), policy)
                                when (textResult) {
                                    is RoutingResult.Failure -> continuation.resume(textResult)
                                    is RoutingResult.Success -> continuation.resume(
                                        RoutingResult.Success(
                                            BoundedHttpResponse(
                                                statusCode = resp.code,
                                                bodyText = textResult.value,
                                            ),
                                        ),
                                    )
                                }
                            }
                        }
                    },
                )
            }
        } catch (ce: CancellationException) {
            call.cancel()
            throw ce
        }
    }

    private fun readBoundedUtf8(
        stream: java.io.InputStream,
        policy: ProviderPolicy,
    ): RoutingResult<String> {
        val maxBytes = policy.maxResponseBytes
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0L
        return try {
            while (true) {
                val read = stream.read(buffer)
                if (read == -1) break
                total += read
                if (total > maxBytes) {
                    return RoutingResult.Failure(
                        RoutingError.ProviderPolicyViolation(
                            "Response body exceeded policy limit of $maxBytes bytes",
                        ),
                    )
                }
                out.write(buffer, 0, read)
            }
            RoutingResult.Success(out.toString(Charsets.UTF_8))
        } catch (e: IOException) {
            RoutingResult.Failure(classifyIoException(e, policy.timeoutMillis))
        }
    }

    internal fun classifyIoException(e: IOException, timeoutMillis: Long): RoutingError = when (e) {
        is SocketTimeoutException -> RoutingError.Timeout(timeoutMillis, e.message ?: "Socket timed out")
        is InterruptedIOException -> {
            if (e.message?.contains("timeout", ignoreCase = true) == true) {
                RoutingError.Timeout(timeoutMillis, e.message ?: "Request timed out")
            } else {
                RoutingError.Cancelled(e.message ?: "Request interrupted")
            }
        }
        is UnknownHostException,
        is ConnectException,
        is NoRouteToHostException,
        is SocketException,
        -> RoutingError.Offline(e.message ?: e::class.java.simpleName)
        else -> RoutingError.Offline(e.message ?: e::class.java.simpleName)
    }
}
