package org.locationlab.androidemulator.protocol

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

@Serializable(with = ProtocolVersionSerializer::class)
data class ProtocolVersion(val major: Int, val minor: Int, val patch: Int) : Comparable<ProtocolVersion> {
    init {
        require(major >= 0 && minor >= 0 && patch >= 0)
    }

    override fun compareTo(other: ProtocolVersion): Int =
        compareValuesBy(this, other, ProtocolVersion::major, ProtocolVersion::minor, ProtocolVersion::patch)

    override fun toString(): String = "$major.$minor.$patch"

    companion object {
        val CURRENT = ProtocolVersion(1, 0, 0)
        private val VERSION_PATTERN = Regex("(0|[1-9]\\d*)\\.(0|[1-9]\\d*)\\.(0|[1-9]\\d*)")

        fun parse(text: String): ProtocolVersion {
            val match = VERSION_PATTERN.matchEntire(text) ?: throw IllegalArgumentException("Invalid protocol version.")
            val components = (1..3).map { match.groupValues[it].toIntOrNull() ?: throw IllegalArgumentException("Invalid protocol version.") }
            return ProtocolVersion(components[0], components[1], components[2])
        }

        fun parseOrNull(text: String): ProtocolVersion? = try {
            parse(text)
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

object ProtocolVersionSerializer : KSerializer<ProtocolVersion> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("ProtocolVersion", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: ProtocolVersion) {
        encoder.encodeString(value.toString())
    }

    override fun deserialize(decoder: Decoder): ProtocolVersion = ProtocolVersion.parse(decoder.decodeString())
}

@Serializable
sealed interface NegotiationResult {
    @Serializable
    @SerialName("compatible")
    data class Compatible(val agreed: ProtocolVersion) : NegotiationResult

    @Serializable
    @SerialName("incompatible")
    data class Incompatible(val reason: String) : NegotiationResult
}

fun negotiate(local: ProtocolVersion, remote: ProtocolVersion): NegotiationResult =
    if (local.major != remote.major || (local.major == 0 && local.minor != remote.minor)) {
        NegotiationResult.Incompatible("Protocol versions are incompatible.")
    } else {
        NegotiationResult.Compatible(minOf(local, remote))
    }
