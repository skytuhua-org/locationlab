package org.locationlab.androidemulator.controller

import org.locationlab.androidemulator.protocol.BootstrapTicket
import org.locationlab.androidemulator.protocol.ControlProtocolJson
import org.locationlab.androidemulator.protocol.ProtocolDecodeException

sealed interface BootstrapOutcome {
    data class Accepted(val ticket: BootstrapTicket) : BootstrapOutcome
    data class Rejected(val reason: String) : BootstrapOutcome
}

/**
 * Validates single-use host bootstrap tickets delivered via ADB launch intent.
 * Never logs or returns raw ticket identifiers in diagnostic strings.
 */
class BootstrapReceiver(
    private val clockMillis: () -> Long = System::currentTimeMillis,
) {
    private val consumedTicketIds = mutableSetOf<String>()

    @Synchronized
    fun acceptRawTicket(rawTicketJson: String?): BootstrapOutcome {
        if (rawTicketJson.isNullOrBlank()) {
            return BootstrapOutcome.Rejected("Missing bootstrap ticket.")
        }
        val decodedJson = if (rawTicketJson.startsWith("b64:")) {
            try {
                String(
                    java.util.Base64.getUrlDecoder().decode(rawTicketJson.removePrefix("b64:")),
                    Charsets.UTF_8,
                )
            } catch (_: IllegalArgumentException) {
                return BootstrapOutcome.Rejected("Malformed bootstrap ticket.")
            }
        } else {
            rawTicketJson
        }
        val ticket = try {
            ControlProtocolJson.decodeBootstrapTicket(decodedJson)
        } catch (_: ProtocolDecodeException) {
            return BootstrapOutcome.Rejected("Malformed bootstrap ticket.")
        } catch (_: IllegalArgumentException) {
            return BootstrapOutcome.Rejected("Invalid bootstrap ticket.")
        }
        return acceptTicket(ticket)
    }

    @Synchronized
    fun acceptTicket(ticket: BootstrapTicket): BootstrapOutcome {
        val now = clockMillis()
        if (!ticket.isValidAt(now)) {
            return BootstrapOutcome.Rejected("Bootstrap ticket is expired or not yet valid.")
        }
        if (ticket.ticketId in consumedTicketIds) {
            return BootstrapOutcome.Rejected("Bootstrap ticket has already been redeemed.")
        }
        consumedTicketIds.add(ticket.ticketId)
        return BootstrapOutcome.Accepted(ticket)
    }

    companion object {
        const val EXTRA_BOOTSTRAP_TICKET = "org.locationlab.androidemulator.EXTRA_BOOTSTRAP_TICKET"
        const val LOOPBACK_HOST = "127.0.0.1"

        fun isLoopbackAddress(host: String): Boolean =
            host == LOOPBACK_HOST || host == "localhost" || host == "::1"
    }
}
