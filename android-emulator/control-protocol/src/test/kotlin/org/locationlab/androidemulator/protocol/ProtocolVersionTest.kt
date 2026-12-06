package org.locationlab.androidemulator.protocol

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class ProtocolVersionTest {
    @Test
    fun `protocol version parsing is strict`() {
        assertEquals(ProtocolVersion(1, 2, 3), ProtocolVersion.parse("1.2.3"))
        for (invalid in listOf("1.0", "01.0.0", "1.0.0-rc1", "1.0.0+build", "-1.0.0", "1.0.2147483648")) {
            assertThrows(IllegalArgumentException::class.java) { ProtocolVersion.parse(invalid) }
            assertNull(ProtocolVersion.parseOrNull(invalid))
        }
    }

    @Test
    fun `compatible versions negotiate the lower version`() {
        assertEquals(
            NegotiationResult.Compatible(ProtocolVersion(1, 0, 3)),
            negotiate(ProtocolVersion(1, 2, 0), ProtocolVersion(1, 0, 3)),
        )
    }

    @Test
    fun `different major and zero-major minor versions are incompatible`() {
        assertInstanceOf(
            NegotiationResult.Incompatible::class.java,
            negotiate(ProtocolVersion(2, 0, 0), ProtocolVersion(1, 9, 9)),
        )
        assertInstanceOf(
            NegotiationResult.Incompatible::class.java,
            negotiate(ProtocolVersion(0, 1, 0), ProtocolVersion(0, 2, 0)),
        )
    }

    @Test
    fun `protocol version serializes as a string`() {
        val encoded = ControlProtocolJson.json.encodeToString(ProtocolVersion.serializer(), ProtocolVersion.CURRENT)

        assertEquals("\"1.0.0\"", encoded)
        assertEquals(ProtocolVersion.CURRENT, ControlProtocolJson.json.decodeFromString(ProtocolVersion.serializer(), encoded))
    }
}
