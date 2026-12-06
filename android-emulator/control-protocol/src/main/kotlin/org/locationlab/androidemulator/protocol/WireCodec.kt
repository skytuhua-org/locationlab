package org.locationlab.androidemulator.protocol

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class ProtocolDecodeException(message: String, cause: Throwable) : IllegalArgumentException(message, cause)

object ControlProtocolJson {
    val json = Json {
        classDiscriminator = "type"
        encodeDefaults = true
        explicitNulls = false
        ignoreUnknownKeys = true
    }

    const val MAX_FRAME_CHARS = 32 * 1024 * 1024

    fun encode(value: CommandEnvelope): String = json.encodeToString(CommandEnvelope.serializer(), value)

    fun encode(value: CommandResult): String = json.encodeToString(CommandResult.serializer(), value)

    fun encode(value: ControlEvent): String = json.encodeToString(ControlEvent.serializer(), value)

    fun encode(value: BootstrapTicket): String = json.encodeToString(BootstrapTicket.serializer(), value)

    fun decodeCommandEnvelope(text: String): CommandEnvelope =
        decode(text, CommandEnvelope.serializer())

    fun decodeCommandResult(text: String): CommandResult =
        decode(text, CommandResult.serializer())

    fun decodeControlEvent(text: String): ControlEvent =
        decode(text, ControlEvent.serializer())

    fun decodeBootstrapTicket(text: String): BootstrapTicket =
        decode(text, BootstrapTicket.serializer())

    private fun <T> decode(text: String, deserializer: DeserializationStrategy<T>): T {
        if (text.length > MAX_FRAME_CHARS) {
            throw ProtocolDecodeException("Control-protocol frame exceeds the maximum size.", IllegalArgumentException())
        }
        return try {
            json.decodeFromString(deserializer, text)
        } catch (exception: ProtocolDecodeException) {
            throw exception
        } catch (exception: SerializationException) {
            throw ProtocolDecodeException("Invalid control-protocol frame.", exception)
        } catch (exception: IllegalArgumentException) {
            throw ProtocolDecodeException("Invalid control-protocol frame.", exception)
        }
    }
}
