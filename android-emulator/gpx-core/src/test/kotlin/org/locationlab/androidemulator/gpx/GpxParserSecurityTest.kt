package org.locationlab.androidemulator.gpx

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean

class GpxParserSecurityTest {
    private val parser = BoundedGpxParser()

    @Test
    fun `parses repository GPX fixtures cleanly with SHA-256 provenance`() {
        val fixturesDir = File("../fixtures/gpx")
        assertTrue(fixturesDir.isDirectory, "Expected fixtures directory at ${fixturesDir.absolutePath}")

        val validMixed = parser.parse(File(fixturesDir, "valid-mixed.gpx").readBytes(), "valid-mixed.gpx")
        assertEquals(1, validMixed.tracks.size)
        assertEquals(1, validMixed.routes.size)
        assertEquals(1, validMixed.waypoints.size)
        assertEquals(5, validMixed.totalPointCount)
        assertEquals(64, validMixed.provenance.contentSha256.length)
        assertEquals(12.5, validMixed.tracks[0].segments[0].points[0].elevationMeters)

        val dwell = parser.parse(File(fixturesDir, "timed-dwell.gpx").readBytes(), "timed-dwell.gpx")
        assertEquals(3, dwell.selectSegment(0, 0)?.points?.size)
        assertEquals(20.0, dwell.recordedDurationSeconds)

        val gap = parser.parse(File(fixturesDir, "multisegment-gap.gpx").readBytes(), "multisegment-gap.gpx")
        assertEquals(2, gap.tracks[0].segments.size)
    }

    @Test
    fun `blocks XXE external entity declaration`() {
        val xxe = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE gpx [
              <!ENTITY xxe SYSTEM "file:///etc/passwd">
            ]>
            <gpx version="1.1">
              <trk><name>&xxe;</name><trkseg>
                <trkpt lat="37.0" lon="-122.0"><time>2025-01-01T00:00:00Z</time></trkpt>
              </trkseg></trk>
            </gpx>
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)

        val ex = assertThrows(GpxParseException::class.java) { parser.parse(xxe) }
        assertEquals(GpxParseErrorCode.SECURITY_VIOLATION, ex.code)
    }

    @Test
    fun `blocks billion laughs entity expansion`() {
        val bomb = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE gpx [
              <!ENTITY lol "lol">
              <!ENTITY lol2 "&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;">
            ]>
            <gpx version="1.1"><trk><name>&lol2;</name><trkseg>
              <trkpt lat="0" lon="0"/>
            </trkseg></trk></gpx>
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)

        val ex = assertThrows(GpxParseException::class.java) { parser.parse(bomb) }
        assertEquals(GpxParseErrorCode.SECURITY_VIOLATION, ex.code)
    }

    @Test
    fun `enforces max byte size limit`() {
        val tightParser = BoundedGpxParser(GpxParserLimits(maxBytes = 128))
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1"><trk><name>${"A".repeat(200)}</name><trkseg><trkpt lat="0" lon="0"/></trkseg></trk></gpx>
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)

        val ex = assertThrows(GpxParseException::class.java) { tightParser.parse(xml) }
        assertEquals(GpxParseErrorCode.SIZE_LIMIT_EXCEEDED, ex.code)
    }

    @Test
    fun `enforces max point count limit`() {
        val tightParser = BoundedGpxParser(GpxParserLimits(maxPoints = 2))
        val xml = """
            <gpx version="1.1"><trk><trkseg>
              <trkpt lat="0" lon="0"/>
              <trkpt lat="0" lon="0.001"/>
              <trkpt lat="0" lon="0.002"/>
            </trkseg></trk></gpx>
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)

        val ex = assertThrows(GpxParseException::class.java) { tightParser.parse(xml) }
        assertEquals(GpxParseErrorCode.POINT_LIMIT_EXCEEDED, ex.code)
    }

    @Test
    fun `enforces max segment count limit`() {
        val tightParser = BoundedGpxParser(GpxParserLimits(maxSegments = 1))
        val xml = """
            <gpx version="1.1"><trk>
              <trkseg><trkpt lat="0" lon="0"/></trkseg>
              <trkseg><trkpt lat="1" lon="1"/></trkseg>
            </trk></gpx>
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)

        val ex = assertThrows(GpxParseException::class.java) { tightParser.parse(xml) }
        assertEquals(GpxParseErrorCode.SEGMENT_LIMIT_EXCEEDED, ex.code)
    }

    @Test
    fun `enforces 48 hour playable duration limit`() {
        val xml = """
            <gpx version="1.1"><trk><trkseg>
              <trkpt lat="0" lon="0"><time>2025-01-01T00:00:00Z</time></trkpt>
              <trkpt lat="0" lon="0.001"><time>2025-01-03T00:00:01Z</time></trkpt>
            </trkseg></trk></gpx>
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)

        val ex = assertThrows(GpxParseException::class.java) { parser.parse(xml) }
        assertEquals(GpxParseErrorCode.DURATION_LIMIT_EXCEEDED, ex.code)
    }

    @Test
    fun `enforces XML nesting depth and text length bounds`() {
        val deepXml = buildString {
            append("<gpx version=\"1.1\">")
            repeat(70) { append("<a>") }
            repeat(70) { append("</a>") }
            append("</gpx>")
        }.toByteArray(StandardCharsets.UTF_8)
        val depthEx = assertThrows(GpxParseException::class.java) { parser.parse(deepXml) }
        assertEquals(GpxParseErrorCode.DEPTH_LIMIT_EXCEEDED, depthEx.code)

        val tightText = BoundedGpxParser(GpxParserLimits(maxTextLength = 64))
        val longName = "<gpx version=\"1.1\"><trk><name>${"X".repeat(100)}</name><trkseg><trkpt lat=\"0\" lon=\"0\"/></trkseg></trk></gpx>"
            .toByteArray(StandardCharsets.UTF_8)
        val textEx = assertThrows(GpxParseException::class.java) { tightText.parse(longName) }
        assertEquals(GpxParseErrorCode.TEXT_LIMIT_EXCEEDED, textEx.code)
    }

    @Test
    fun `rejects invalid coordinates NaN Inf and malformed timestamps`() {
        val cases = listOf(
            """<gpx version="1.1"><trk><trkseg><trkpt lat="91.0" lon="0"/></trkseg></trk></gpx>""" to GpxParseErrorCode.INVALID_COORDINATE,
            """<gpx version="1.1"><trk><trkseg><trkpt lat="0" lon="181.0"/></trkseg></trk></gpx>""" to GpxParseErrorCode.INVALID_COORDINATE,
            """<gpx version="1.1"><trk><trkseg><trkpt lat="NaN" lon="0"/></trkseg></trk></gpx>""" to GpxParseErrorCode.INVALID_COORDINATE,
            """<gpx version="1.1"><trk><trkseg><trkpt lat="Infinity" lon="0"/></trkseg></trk></gpx>""" to GpxParseErrorCode.INVALID_COORDINATE,
            """<gpx version="1.1"><trk><trkseg><trkpt lat="0" lon="0"><time>not-a-timestamp</time></trkpt></trkseg></trk></gpx>""" to GpxParseErrorCode.INVALID_TIMESTAMP,
        )
        for ((xml, expectedCode) in cases) {
            val ex = assertThrows(GpxParseException::class.java) {
                parser.parse(xml.toByteArray(StandardCharsets.UTF_8))
            }
            assertEquals(expectedCode, ex.code, "Failed for XML: $xml")
        }
    }

    @Test
    fun `preserves namespaced extensions and supports cancellation`() {
        val xml = """
            <gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1" xmlns:ext="https://example.org/ext">
              <trk><trkseg>
                <trkpt lat="37.4" lon="-122.1">
                  <time>2025-01-01T00:00:00Z</time>
                  <extensions><ext:speed>12.5</ext:speed><ext:tag>highway</ext:tag></extensions>
                </trkpt>
              </trkseg></trk>
            </gpx>
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)

        val doc = parser.parse(xml)
        val pt = doc.selectSegment(0, 0)!!.points[0]
        assertEquals(12.5, pt.speedMps)
        assertEquals("highway", pt.extensions["https://example.org/ext:tag"])

        val cancelled = AtomicBoolean(true)
        val ex = assertThrows(GpxParseException::class.java) {
            parser.parse(xml, isCancelled = { cancelled.get() })
        }
        assertEquals(GpxParseErrorCode.CANCELLED, ex.code)
        assertNotNull(ex.message)
    }
}
