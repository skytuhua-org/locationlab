package org.locationlab.androidemulator.bridge

import com.google.protobuf.CodedInputStream
import com.google.protobuf.CodedOutputStream
import io.grpc.CallCredentials
import io.grpc.CallOptions
import io.grpc.ManagedChannel
import io.grpc.ManagedChannelBuilder
import io.grpc.Metadata
import io.grpc.MethodDescriptor
import io.grpc.Status
import io.grpc.StatusRuntimeException
import io.grpc.stub.ClientCalls
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.locationlab.androidemulator.domain.ChannelReadback
import org.locationlab.androidemulator.domain.ChannelReceipt
import org.locationlab.androidemulator.domain.EmulatorCapabilities
import org.locationlab.androidemulator.domain.FrameIdentity
import org.locationlab.androidemulator.domain.GpsFix
import org.locationlab.androidemulator.domain.RawSensorFrame
import org.locationlab.androidemulator.domain.ReadbackAvailability
import org.locationlab.androidemulator.domain.SensorChannel
import org.locationlab.androidemulator.domain.SubmissionOutcome
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

internal data class WireGpsState(
    val passiveUpdate: Boolean = false,
    val latitude: Double = 0.0,
    val longitude: Double = 0.0,
    val speed: Double = 0.0,
    val bearing: Double = 0.0,
    val altitude: Double = 0.0,
    val satellites: Int = 0,
)

internal enum class WireSensorTarget(val protoNumber: Int, val channel: SensorChannel?) {
    ACCELERATION(0, SensorChannel.ACCELEROMETER),
    GYROSCOPE(1, SensorChannel.GYROSCOPE),
    MAGNETIC_FIELD(2, SensorChannel.MAGNETOMETER),
    ORIENTATION(3, null),
    ;

    companion object {
        fun fromChannel(channel: SensorChannel): WireSensorTarget? = entries.firstOrNull { it.channel == channel }
    }
}

internal enum class WireRpcState(val protoNumber: Int) {
    OK(0),
    UNKNOWN(-1),
    DISABLED(-2),
    NO_SERVICE(-3),
    ;

    companion object {
        fun fromProto(number: Int): WireRpcState = entries.firstOrNull { it.protoNumber == number } ?: UNKNOWN
    }
}

internal data class WireSensorValue(
    val target: WireSensorTarget,
    val status: WireRpcState = WireRpcState.OK,
    val data: List<Float> = emptyList(),
)

internal data class WirePhysicalModelValue(
    val target: PhysicalModelTarget,
    val status: WireRpcState = WireRpcState.OK,
    val data: List<Float> = emptyList(),
)

/**
 * Internal RPC abstraction over `android.emulation.control.EmulatorController`.
 * Keeps raw wire encoding and gRPC channel mechanics encapsulated inside `:emulator-bridge`.
 */
internal interface EmulatorControllerRpcClient {
    fun setGps(state: WireGpsState, deadlineMs: Long)
    fun getGps(deadlineMs: Long): WireGpsState
    fun setSensor(value: WireSensorValue, deadlineMs: Long)
    fun getSensor(target: WireSensorTarget, deadlineMs: Long): WireSensorValue
    fun getPhysicalModel(target: PhysicalModelTarget, deadlineMs: Long): WirePhysicalModelValue
    fun setPhysicalModel(value: WirePhysicalModelValue, deadlineMs: Long)
    fun getStatus(deadlineMs: Long): EmulatorStatusInfo
    fun close()
}

/**
 * Official `android.emulation.control.EmulatorController` gRPC transport adapter.
 * Enforces loopback-only endpoints and local authentication, bounds RPC deadlines,
 * converts domain `Double` kinematics to protobuf `float` only at the bridge boundary,
 * and never exposes protobuf types outside `:emulator-bridge`.
 */
class ControllerGrpcAdapter internal constructor(
    private val rpcClient: EmulatorControllerRpcClient,
    private val clock: MonotonicClock = MonotonicClock.SYSTEM,
    private val capabilityProbe: CapabilityProbe = CapabilityProbe(clock = clock),
) : EmulatorTransport {

    constructor(
        endpoint: EmulatorEndpoint,
        authentication: EmulatorAuthentication,
        clock: MonotonicClock = MonotonicClock.SYSTEM,
    ) : this(
        rpcClient = ManagedChannelEmulatorControllerClient(endpoint, authentication),
        clock = clock,
    )

    override suspend fun probe(identity: EmulatorIdentity): EmulatorCapabilities =
        capabilityProbe.probe(this, identity, statusProvider = { deadlineMs ->
            withContext(Dispatchers.IO) { rpcClient.getStatus(deadlineMs) }
        })

    override suspend fun applyGps(
        frame: FrameIdentity,
        fix: GpsFix,
        deadlineMs: Long,
    ): ChannelReceipt {
        val submittedAt = clock.nanoTime().coerceAtLeast(0L)
        return try {
            val state = WireGpsState(
                passiveUpdate = false,
                latitude = fix.coordinate.latitudeDegrees,
                longitude = fix.coordinate.longitudeDegrees,
                speed = fix.speed.metersPerSecond,
                bearing = fix.bearingDegrees,
                altitude = fix.coordinate.altitudeMeters ?: 0.0,
                satellites = fix.satellites,
            )
            withContext(Dispatchers.IO) {
                rpcClient.setGps(state, deadlineMs)
            }
            val completedAt = clock.nanoTime().coerceAtLeast(submittedAt)
            ChannelReceipt(
                channel = SensorChannel.GPS,
                frame = frame,
                outcome = SubmissionOutcome.ACCEPTED,
                submittedAtHostNanos = submittedAt,
                completedAtHostNanos = completedAt,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: StatusRuntimeException) {
            receiptFromGrpcStatus(SensorChannel.GPS, frame, submittedAt, e.status)
        } catch (e: Exception) {
            val completedAt = clock.nanoTime().coerceAtLeast(submittedAt)
            ChannelReceipt(
                channel = SensorChannel.GPS,
                frame = frame,
                outcome = SubmissionOutcome.REJECTED,
                submittedAtHostNanos = submittedAt,
                completedAtHostNanos = completedAt,
                errorCode = "GRPC_ERROR_${e.javaClass.simpleName}",
            )
        }
    }

    override suspend fun applySensors(
        frame: FrameIdentity,
        sensors: RawSensorFrame,
        deadlineMs: Long,
    ): List<ChannelReceipt> {
        val ordered = listOf(
            WireSensorValue(
                target = WireSensorTarget.ACCELERATION,
                data = listOf(
                    sensors.accelerometerMps2.x.toFloat(),
                    sensors.accelerometerMps2.y.toFloat(),
                    sensors.accelerometerMps2.z.toFloat(),
                ),
            ),
            WireSensorValue(
                target = WireSensorTarget.GYROSCOPE,
                data = listOf(
                    sensors.gyroscopeRadPerSec.x.toFloat(),
                    sensors.gyroscopeRadPerSec.y.toFloat(),
                    sensors.gyroscopeRadPerSec.z.toFloat(),
                ),
            ),
            WireSensorValue(
                target = WireSensorTarget.MAGNETIC_FIELD,
                data = listOf(
                    sensors.magneticFieldMicrotesla.x.toFloat(),
                    sensors.magneticFieldMicrotesla.y.toFloat(),
                    sensors.magneticFieldMicrotesla.z.toFloat(),
                ),
            ),
        )

        return coroutineScope {
            ordered.map { wireValue ->
                async(Dispatchers.IO) {
                    val channel = wireValue.target.channel!!
                    val submittedAt = clock.nanoTime().coerceAtLeast(0L)
                    try {
                        rpcClient.setSensor(wireValue, deadlineMs)
                        val completedAt = clock.nanoTime().coerceAtLeast(submittedAt)
                        ChannelReceipt(
                            channel = channel,
                            frame = frame,
                            outcome = SubmissionOutcome.ACCEPTED,
                            submittedAtHostNanos = submittedAt,
                            completedAtHostNanos = completedAt,
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (e: StatusRuntimeException) {
                        receiptFromGrpcStatus(channel, frame, submittedAt, e.status)
                    } catch (e: Exception) {
                        val completedAt = clock.nanoTime().coerceAtLeast(submittedAt)
                        ChannelReceipt(
                            channel = channel,
                            frame = frame,
                            outcome = SubmissionOutcome.REJECTED,
                            submittedAtHostNanos = submittedAt,
                            completedAtHostNanos = completedAt,
                            errorCode = "GRPC_ERROR_${e.javaClass.simpleName}",
                        )
                    }
                }
            }.awaitAll()
        }
    }

    override suspend fun readBack(
        channels: Set<SensorChannel>,
        deadlineMs: Long,
    ): List<ChannelReadback> {
        return channels.map { channel ->
            val readStart = clock.nanoTime().coerceAtLeast(0L)
            try {
                when (channel) {
                    SensorChannel.GPS -> {
                        val gps = withContext(Dispatchers.IO) { rpcClient.getGps(deadlineMs) }
                        val readAt = clock.nanoTime().coerceAtLeast(readStart)
                        ChannelReadback(
                            channel = SensorChannel.GPS,
                            values = listOf(gps.latitude, gps.longitude, gps.altitude, gps.speed, gps.bearing),
                            readAtHostNanos = readAt,
                            availability = ReadbackAvailability.AVAILABLE,
                        )
                    }
                    SensorChannel.ACCELEROMETER,
                    SensorChannel.GYROSCOPE,
                    SensorChannel.MAGNETOMETER,
                    -> {
                        val target = WireSensorTarget.fromChannel(channel)!!
                        val res = withContext(Dispatchers.IO) { rpcClient.getSensor(target, deadlineMs) }
                        val readAt = clock.nanoTime().coerceAtLeast(readStart)
                        val availability = when (res.status) {
                            WireRpcState.OK -> if (res.data.size >= 3) ReadbackAvailability.AVAILABLE else ReadbackAvailability.UNCERTAIN
                            WireRpcState.DISABLED -> ReadbackAvailability.UNAVAILABLE
                            WireRpcState.NO_SERVICE -> ReadbackAvailability.UNSUPPORTED
                            WireRpcState.UNKNOWN -> ReadbackAvailability.UNCERTAIN
                        }
                        ChannelReadback(
                            channel = channel,
                            values = if (availability == ReadbackAvailability.AVAILABLE) res.data.map(Float::toDouble) else emptyList(),
                            readAtHostNanos = readAt,
                            availability = availability,
                        )
                    }
                    else -> ChannelReadback(
                        channel = channel,
                        values = emptyList(),
                        readAtHostNanos = readStart,
                        availability = ReadbackAvailability.UNSUPPORTED,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                val readAt = clock.nanoTime().coerceAtLeast(readStart)
                ChannelReadback(
                    channel = channel,
                    values = emptyList(),
                    readAtHostNanos = readAt,
                    availability = ReadbackAvailability.UNAVAILABLE,
                )
            }
        }
    }

    override suspend fun getPhysicalModel(
        target: PhysicalModelTarget,
        deadlineMs: Long,
    ): PhysicalModelParameter {
        return try {
            val res = withContext(Dispatchers.IO) { rpcClient.getPhysicalModel(target, deadlineMs) }
            PhysicalModelParameter(
                target = target,
                values = res.data.map(Float::toDouble),
                status = res.status.toPhysicalModelStatus(),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            PhysicalModelParameter(target = target, values = emptyList(), status = PhysicalModelStatus.UNKNOWN)
        }
    }

    override suspend fun setPhysicalModel(
        parameter: PhysicalModelParameter,
        deadlineMs: Long,
    ): PhysicalModelStatus {
        return try {
            withContext(Dispatchers.IO) {
                rpcClient.setPhysicalModel(
                    WirePhysicalModelValue(
                        target = parameter.target,
                        status = WireRpcState.OK,
                        data = parameter.values.map(Double::toFloat),
                    ),
                    deadlineMs,
                )
            }
            PhysicalModelStatus.OK
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            PhysicalModelStatus.UNKNOWN
        }
    }

    override fun close() {
        rpcClient.close()
    }

    private fun receiptFromGrpcStatus(
        channel: SensorChannel,
        frame: FrameIdentity,
        submittedAt: Long,
        status: Status,
    ): ChannelReceipt {
        val completedAt = clock.nanoTime().coerceAtLeast(submittedAt)
        val outcome = when (status.code) {
            Status.Code.DEADLINE_EXCEEDED -> SubmissionOutcome.TIMED_OUT
            Status.Code.CANCELLED -> SubmissionOutcome.CANCELLED_UNKNOWN
            else -> SubmissionOutcome.REJECTED
        }
        return ChannelReceipt(
            channel = channel,
            frame = frame,
            outcome = outcome,
            submittedAtHostNanos = submittedAt,
            completedAtHostNanos = completedAt,
            errorCode = "GRPC_${status.code.name}",
        )
    }

    private fun WireRpcState.toPhysicalModelStatus(): PhysicalModelStatus = when (this) {
        WireRpcState.OK -> PhysicalModelStatus.OK
        WireRpcState.NO_SERVICE -> PhysicalModelStatus.NO_SERVICE
        WireRpcState.DISABLED -> PhysicalModelStatus.DISABLED
        WireRpcState.UNKNOWN -> PhysicalModelStatus.UNKNOWN
    }
}

/**
 * Real wire-compatible gRPC client over `io.grpc.ManagedChannel` speaking binary protobuf
 * for `android.emulation.control.EmulatorController`.
 */
internal class ManagedChannelEmulatorControllerClient(
    endpoint: EmulatorEndpoint,
    private val authentication: EmulatorAuthentication,
) : EmulatorControllerRpcClient {

    private val channel: ManagedChannel = ManagedChannelBuilder
        .forAddress(endpoint.host, endpoint.port)
        .usePlaintext()
        .build()

    override fun setGps(state: WireGpsState, deadlineMs: Long) {
        unaryCall(METHOD_SET_GPS, state, deadlineMs)
    }

    override fun getGps(deadlineMs: Long): WireGpsState =
        unaryCall(METHOD_GET_GPS, Unit, deadlineMs)

    override fun setSensor(value: WireSensorValue, deadlineMs: Long) {
        unaryCall(METHOD_SET_SENSOR, value, deadlineMs)
    }

    override fun getSensor(target: WireSensorTarget, deadlineMs: Long): WireSensorValue =
        unaryCall(METHOD_GET_SENSOR, WireSensorValue(target = target), deadlineMs)

    override fun getPhysicalModel(target: PhysicalModelTarget, deadlineMs: Long): WirePhysicalModelValue =
        unaryCall(METHOD_GET_PHYSICAL_MODEL, WirePhysicalModelValue(target = target), deadlineMs)

    override fun setPhysicalModel(value: WirePhysicalModelValue, deadlineMs: Long) {
        unaryCall(METHOD_SET_PHYSICAL_MODEL, value, deadlineMs)
    }

    override fun getStatus(deadlineMs: Long): EmulatorStatusInfo =
        unaryCall(METHOD_GET_STATUS, Unit, deadlineMs)

    override fun close() {
        channel.shutdown()
        if (!channel.awaitTermination(1, TimeUnit.SECONDS)) {
            channel.shutdownNow()
        }
    }

    private fun <Req, Resp> unaryCall(
        method: MethodDescriptor<Req, Resp>,
        request: Req,
        deadlineMs: Long,
    ): Resp {
        val audience = "/${method.fullMethodName}"
        val credential = authentication.issueCredential(setOf(audience))
        val callOptions = CallOptions.DEFAULT
            .withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS)
            .withCallCredentials(BearerCallCredentials(credential.authorizationHeaderValue))
        return ClientCalls.blockingUnaryCall(channel, method, callOptions, request)
    }

    private class BearerCallCredentials(private val headerValue: String) : CallCredentials() {
        override fun applyRequestMetadata(requestInfo: RequestInfo, appExecutor: Executor, applier: MetadataApplier) {
            val headers = Metadata()
            headers.put(AUTH_HEADER_KEY, headerValue)
            applier.apply(headers)
        }
    }

    companion object {
        private const val SERVICE = "android.emulation.control.EmulatorController"
        private val AUTH_HEADER_KEY: Metadata.Key<String> =
            Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER)

        private val EMPTY_MARSHALLER = object : MethodDescriptor.Marshaller<Unit> {
            override fun stream(value: Unit): InputStream = ByteArrayInputStream(ByteArray(0))
            override fun parse(stream: InputStream) {
                stream.readAllBytes()
            }
        }

        private val GPS_MARSHALLER = object : MethodDescriptor.Marshaller<WireGpsState> {
            override fun stream(value: WireGpsState): InputStream {
                val baos = ByteArrayOutputStream()
                val out = CodedOutputStream.newInstance(baos)
                if (value.passiveUpdate) out.writeBool(1, true)
                if (value.latitude != 0.0) out.writeDouble(2, value.latitude)
                if (value.longitude != 0.0) out.writeDouble(3, value.longitude)
                if (value.speed != 0.0) out.writeDouble(4, value.speed)
                if (value.bearing != 0.0) out.writeDouble(5, value.bearing)
                if (value.altitude != 0.0) out.writeDouble(6, value.altitude)
                if (value.satellites != 0) out.writeInt32(7, value.satellites)
                out.flush()
                return ByteArrayInputStream(baos.toByteArray())
            }

            override fun parse(stream: InputStream): WireGpsState {
                val input = CodedInputStream.newInstance(stream)
                var passive = false
                var lat = 0.0
                var lon = 0.0
                var speed = 0.0
                var bearing = 0.0
                var alt = 0.0
                var sats = 0
                while (!input.isAtEnd) {
                    val tag = input.readTag()
                    when (tag ushr 3) {
                        1 -> passive = input.readBool()
                        2 -> lat = input.readDouble()
                        3 -> lon = input.readDouble()
                        4 -> speed = input.readDouble()
                        5 -> bearing = input.readDouble()
                        6 -> alt = input.readDouble()
                        7 -> sats = input.readInt32()
                        else -> input.skipField(tag)
                    }
                }
                return WireGpsState(passive, lat, lon, speed, bearing, alt, sats)
            }
        }

        private val SENSOR_MARSHALLER = object : MethodDescriptor.Marshaller<WireSensorValue> {
            override fun stream(value: WireSensorValue): InputStream {
                val baos = ByteArrayOutputStream()
                val out = CodedOutputStream.newInstance(baos)
                if (value.target.protoNumber != 0) out.writeEnum(1, value.target.protoNumber)
                if (value.status.protoNumber != 0) out.writeEnum(2, value.status.protoNumber)
                if (value.data.isNotEmpty()) {
                    val paramBytes = encodeParameterValue(value.data)
                    out.writeByteArray(3, paramBytes)
                }
                out.flush()
                return ByteArrayInputStream(baos.toByteArray())
            }

            override fun parse(stream: InputStream): WireSensorValue {
                val input = CodedInputStream.newInstance(stream)
                var target = WireSensorTarget.ACCELERATION
                var status = WireRpcState.OK
                var data = emptyList<Float>()
                while (!input.isAtEnd) {
                    val tag = input.readTag()
                    when (tag ushr 3) {
                        1 -> {
                            val num = input.readEnum()
                            target = WireSensorTarget.entries.firstOrNull { it.protoNumber == num }
                                ?: WireSensorTarget.ACCELERATION
                        }
                        2 -> status = WireRpcState.fromProto(input.readEnum())
                        3 -> data = decodeParameterValue(input.readByteArray())
                        else -> input.skipField(tag)
                    }
                }
                return WireSensorValue(target, status, data)
            }
        }

        private val PHYSICAL_MODEL_MARSHALLER = object : MethodDescriptor.Marshaller<WirePhysicalModelValue> {
            override fun stream(value: WirePhysicalModelValue): InputStream {
                val baos = ByteArrayOutputStream()
                val out = CodedOutputStream.newInstance(baos)
                if (value.target.protoNumber != 0) out.writeEnum(1, value.target.protoNumber)
                if (value.status.protoNumber != 0) out.writeEnum(2, value.status.protoNumber)
                if (value.data.isNotEmpty()) {
                    out.writeByteArray(3, encodeParameterValue(value.data))
                }
                out.flush()
                return ByteArrayInputStream(baos.toByteArray())
            }

            override fun parse(stream: InputStream): WirePhysicalModelValue {
                val input = CodedInputStream.newInstance(stream)
                var target = PhysicalModelTarget.POSITION
                var status = WireRpcState.OK
                var data = emptyList<Float>()
                while (!input.isAtEnd) {
                    val tag = input.readTag()
                    when (tag ushr 3) {
                        1 -> {
                            val num = input.readEnum()
                            target = PhysicalModelTarget.entries.firstOrNull { it.protoNumber == num }
                                ?: PhysicalModelTarget.POSITION
                        }
                        2 -> status = WireRpcState.fromProto(input.readEnum())
                        3 -> data = decodeParameterValue(input.readByteArray())
                        else -> input.skipField(tag)
                    }
                }
                return WirePhysicalModelValue(target, status, data)
            }
        }

        private val STATUS_MARSHALLER = object : MethodDescriptor.Marshaller<EmulatorStatusInfo> {
            override fun stream(value: EmulatorStatusInfo): InputStream = ByteArrayInputStream(ByteArray(0))
            override fun parse(stream: InputStream): EmulatorStatusInfo {
                val input = CodedInputStream.newInstance(stream)
                var version = "unknown"
                var uptime = 0L
                var booted = false
                while (!input.isAtEnd) {
                    val tag = input.readTag()
                    when (tag ushr 3) {
                        1 -> version = input.readString()
                        2 -> uptime = input.readUInt64()
                        3 -> booted = input.readBool()
                        else -> input.skipField(tag)
                    }
                }
                return EmulatorStatusInfo(version = version, uptimeMillis = uptime, booted = booted)
            }
        }

        private fun encodeParameterValue(data: List<Float>): ByteArray {
            val baos = ByteArrayOutputStream()
            val out = CodedOutputStream.newInstance(baos)
            val packedBytes = ByteArrayOutputStream()
            val packedOut = CodedOutputStream.newInstance(packedBytes)
            for (v in data) {
                packedOut.writeFloatNoTag(v)
            }
            packedOut.flush()
            out.writeByteArray(1, packedBytes.toByteArray())
            out.flush()
            return baos.toByteArray()
        }

        private fun decodeParameterValue(bytes: ByteArray): List<Float> {
            val input = CodedInputStream.newInstance(bytes)
            val result = mutableListOf<Float>()
            while (!input.isAtEnd) {
                val tag = input.readTag()
                val fieldNum = tag ushr 3
                val wireType = tag and 0x7
                if (fieldNum == 1 && wireType == 2) {
                    val len = input.readRawVarint32()
                    val limit = input.pushLimit(len)
                    while (input.bytesUntilLimit > 0) {
                        result += input.readFloat()
                    }
                    input.popLimit(limit)
                } else if (fieldNum == 1 && wireType == 5) {
                    result += input.readFloat()
                } else {
                    input.skipField(tag)
                }
            }
            return result
        }

        private fun <Req, Resp> unaryMethod(
            name: String,
            req: MethodDescriptor.Marshaller<Req>,
            resp: MethodDescriptor.Marshaller<Resp>,
        ): MethodDescriptor<Req, Resp> =
            MethodDescriptor.newBuilder<Req, Resp>()
                .setType(MethodDescriptor.MethodType.UNARY)
                .setFullMethodName(MethodDescriptor.generateFullMethodName(SERVICE, name))
                .setRequestMarshaller(req)
                .setResponseMarshaller(resp)
                .build()

        private val METHOD_SET_GPS = unaryMethod("setGps", GPS_MARSHALLER, EMPTY_MARSHALLER)
        private val METHOD_GET_GPS = unaryMethod("getGps", EMPTY_MARSHALLER, GPS_MARSHALLER)
        private val METHOD_SET_SENSOR = unaryMethod("setSensor", SENSOR_MARSHALLER, EMPTY_MARSHALLER)
        private val METHOD_GET_SENSOR = unaryMethod("getSensor", SENSOR_MARSHALLER, SENSOR_MARSHALLER)
        private val METHOD_GET_PHYSICAL_MODEL =
            unaryMethod("getPhysicalModel", PHYSICAL_MODEL_MARSHALLER, PHYSICAL_MODEL_MARSHALLER)
        private val METHOD_SET_PHYSICAL_MODEL =
            unaryMethod("setPhysicalModel", PHYSICAL_MODEL_MARSHALLER, EMPTY_MARSHALLER)
        private val METHOD_GET_STATUS = unaryMethod("getStatus", EMPTY_MARSHALLER, STATUS_MARSHALLER)
    }
}
