package org.locationlab.androidemulator.gpx

import org.locationlab.androidemulator.domain.AltitudeDatum
import org.locationlab.androidemulator.domain.CoordinateProvenance
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.GpxLibraryItem
import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import javax.xml.XMLConstants
import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants
import javax.xml.stream.XMLStreamException
import javax.xml.stream.XMLStreamReader

enum class GpxParseErrorCode {
    SECURITY_VIOLATION,
    SIZE_LIMIT_EXCEEDED,
    POINT_LIMIT_EXCEEDED,
    SEGMENT_LIMIT_EXCEEDED,
    DURATION_LIMIT_EXCEEDED,
    DEPTH_LIMIT_EXCEEDED,
    TEXT_LIMIT_EXCEEDED,
    INVALID_COORDINATE,
    INVALID_ELEVATION,
    INVALID_SPEED,
    INVALID_TIMESTAMP,
    MALFORMED_XML,
    EMPTY_DOCUMENT,
    CANCELLED,
}

class GpxParseException(
    val code: GpxParseErrorCode,
    override val message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

data class GpxParserLimits(
    val maxBytes: Long = GpxLibraryItem.MAX_FILE_BYTES,
    val maxPoints: Int = GpxLibraryItem.MAX_POINTS,
    val maxSegments: Int = GpxLibraryItem.MAX_SEGMENTS,
    val maxPlayableDurationSeconds: Double = GpxLibraryItem.MAX_RECORDED_DURATION_SECONDS,
    val maxXmlDepth: Int = 64,
    val maxTextLength: Int = 4096,
    val maxExtensionsPerElement: Int = 64,
) {
    init {
        require(maxBytes > 0L)
        require(maxPoints > 0)
        require(maxSegments > 0)
        require(maxPlayableDurationSeconds.isFinite() && maxPlayableDurationSeconds > 0.0)
        require(maxXmlDepth >= 8)
        require(maxTextLength >= 64)
        require(maxExtensionsPerElement >= 1)
    }
}

class BoundedGpxParser(
    private val limits: GpxParserLimits = GpxParserLimits(),
) {
    fun parse(
        bytes: ByteArray,
        sourceName: String? = null,
        isCancelled: () -> Boolean = { false },
    ): GpxDocument {
        if (bytes.isEmpty()) {
            throw GpxParseException(GpxParseErrorCode.EMPTY_DOCUMENT, "GPX input is empty.")
        }
        if (bytes.size.toLong() > limits.maxBytes) {
            throw GpxParseException(
                GpxParseErrorCode.SIZE_LIMIT_EXCEEDED,
                "GPX input exceeds maximum size of ${limits.maxBytes} bytes.",
            )
        }
        return parse(ByteArrayInputStream(bytes), sourceName, isCancelled)
    }

    fun parse(
        input: InputStream,
        sourceName: String? = null,
        isCancelled: () -> Boolean = { false },
    ): GpxDocument {
        checkCancelled(isCancelled)
        val bounded = BoundedHashingInputStream(input, limits.maxBytes, isCancelled)
        val factory = createHardenedFactory()

        val tracks = mutableListOf<GpxTrack>()
        val routes = mutableListOf<GpxRoute>()
        val waypoints = mutableListOf<GpxWaypoint>()

        var gpxCreator: String? = null
        var gpxVersion: String? = null
        var sawGpxRoot = false

        var totalPoints = 0
        var totalSegments = 0
        var depth = 0

        // Current container state
        var inTrack = false
        var currentTrackName: String? = null
        var currentTrackSegments = mutableListOf<GpxSegment>()
        var currentTrackExtensions = linkedMapOf<String, String>()

        var inSegment = false
        var currentSegmentPoints = mutableListOf<GpxPoint>()

        var inRoute = false
        var currentRouteName: String? = null
        var currentRoutePoints = mutableListOf<GpxPoint>()
        var currentRouteExtensions = linkedMapOf<String, String>()

        // Current point builder (trkpt / rtept / wpt)
        var pointKind: String? = null
        var ptLat = Double.NaN
        var ptLon = Double.NaN
        var ptEle: Double? = null
        var ptTimeMillis: Long? = null
        var ptSpeedMps: Double? = null
        var ptName: String? = null
        var ptExtensions = linkedMapOf<String, String>()

        var inExtensions = false
        var extensionsDepth = 0
        var currentText = StringBuilder()
        var captureTextFor: String? = null
        var captureExtKey: String? = null

        var reader: XMLStreamReader? = null
        try {
            reader = factory.createXMLStreamReader(bounded)
            while (reader.hasNext()) {
                checkCancelled(isCancelled)
                val event = reader.next()
                when (event) {
                    XMLStreamConstants.DTD -> {
                        throw GpxParseException(
                            GpxParseErrorCode.SECURITY_VIOLATION,
                            "DOCTYPE / DTD declarations are forbidden in GPX inputs.",
                        )
                    }

                    XMLStreamConstants.ENTITY_REFERENCE -> {
                        throw GpxParseException(
                            GpxParseErrorCode.SECURITY_VIOLATION,
                            "XML entity references are forbidden in GPX inputs.",
                        )
                    }

                    XMLStreamConstants.START_ELEMENT -> {
                        depth++
                        if (depth > limits.maxXmlDepth) {
                            throw GpxParseException(
                                GpxParseErrorCode.DEPTH_LIMIT_EXCEEDED,
                                "XML nesting depth exceeds limit of ${limits.maxXmlDepth}.",
                            )
                        }
                        val localName = reader.localName
                        val nsUri = reader.namespaceURI ?: ""

                        if (depth == 1) {
                            if (localName != "gpx") {
                                throw GpxParseException(
                                    GpxParseErrorCode.MALFORMED_XML,
                                    "Root element must be <gpx>, found <$localName>.",
                                )
                            }
                            sawGpxRoot = true
                            gpxVersion = reader.getAttributeValue(null, "version")?.take(limits.maxTextLength)
                            gpxCreator = reader.getAttributeValue(null, "creator")?.take(limits.maxTextLength)
                            continue
                        }

                        if (inExtensions) {
                            extensionsDepth++
                            currentText.setLength(0)
                            captureExtKey = if (nsUri.isNotEmpty()) "$nsUri:$localName" else localName
                            continue
                        }

                        when (localName) {
                            "trk" -> {
                                inTrack = true
                                currentTrackName = null
                                currentTrackSegments = mutableListOf()
                                currentTrackExtensions = linkedMapOf()
                            }

                            "trkseg" -> {
                                if (inTrack) {
                                    totalSegments++
                                    if (totalSegments > limits.maxSegments) {
                                        throw GpxParseException(
                                            GpxParseErrorCode.SEGMENT_LIMIT_EXCEEDED,
                                            "Segment count exceeds maximum of ${limits.maxSegments}.",
                                        )
                                    }
                                    inSegment = true
                                    currentSegmentPoints = mutableListOf()
                                }
                            }

                            "rte" -> {
                                totalSegments++
                                if (totalSegments > limits.maxSegments) {
                                    throw GpxParseException(
                                        GpxParseErrorCode.SEGMENT_LIMIT_EXCEEDED,
                                        "Segment/route count exceeds maximum of ${limits.maxSegments}.",
                                    )
                                }
                                inRoute = true
                                currentRouteName = null
                                currentRoutePoints = mutableListOf()
                                currentRouteExtensions = linkedMapOf()
                            }

                            "trkpt", "rtept", "wpt" -> {
                                totalPoints++
                                if (totalPoints > limits.maxPoints) {
                                    throw GpxParseException(
                                        GpxParseErrorCode.POINT_LIMIT_EXCEEDED,
                                        "Point count exceeds maximum of ${limits.maxPoints}.",
                                    )
                                }
                                pointKind = localName
                                ptLat = parseCoordinateAttr(reader.getAttributeValue(null, "lat"), "lat", -90.0, 90.0)
                                ptLon = parseCoordinateAttr(reader.getAttributeValue(null, "lon"), "lon", -180.0, 180.0)
                                ptEle = null
                                ptTimeMillis = null
                                ptSpeedMps = null
                                ptName = null
                                ptExtensions = linkedMapOf()
                            }

                            "ele", "time", "speed", "name" -> {
                                currentText.setLength(0)
                                captureTextFor = localName
                            }

                            "extensions" -> {
                                inExtensions = true
                                extensionsDepth = 0
                                captureExtKey = null
                            }
                        }
                    }

                    XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> {
                        if (captureTextFor != null || captureExtKey != null) {
                            val text = reader.text
                            if (currentText.length + text.length > limits.maxTextLength) {
                                throw GpxParseException(
                                    GpxParseErrorCode.TEXT_LIMIT_EXCEEDED,
                                    "Element text length exceeds limit of ${limits.maxTextLength} characters.",
                                )
                            }
                            currentText.append(text)
                        }
                    }

                    XMLStreamConstants.END_ELEMENT -> {
                        val localName = reader.localName
                        if (inExtensions) {
                            if (localName == "extensions" && extensionsDepth == 0) {
                                inExtensions = false
                                captureExtKey = null
                            } else {
                                val key = captureExtKey
                                val value = currentText.toString().trim()
                                if (key != null && value.isNotEmpty()) {
                                    val targetMap = when {
                                        pointKind != null -> ptExtensions
                                        inTrack -> currentTrackExtensions
                                        inRoute -> currentRouteExtensions
                                        else -> null
                                    }
                                    if (targetMap != null && targetMap.size < limits.maxExtensionsPerElement) {
                                        targetMap[key] = value
                                    }
                                    if (pointKind != null && localName.equals("speed", ignoreCase = true) && ptSpeedMps == null) {
                                        ptSpeedMps = parseSpeedText(value)
                                    }
                                }
                                currentText.setLength(0)
                                captureExtKey = null
                                if (extensionsDepth > 0) extensionsDepth--
                            }
                            depth--
                            continue
                        }

                        if (captureTextFor == localName) {
                            val value = currentText.toString().trim()
                            when (localName) {
                                "ele" -> if (pointKind != null && value.isNotEmpty()) {
                                    ptEle = parseElevationText(value)
                                }

                                "time" -> if (pointKind != null && value.isNotEmpty()) {
                                    ptTimeMillis = parseTimestampMillis(value)
                                }

                                "speed" -> if (pointKind != null && value.isNotEmpty()) {
                                    ptSpeedMps = parseSpeedText(value)
                                }

                                "name" -> if (value.isNotEmpty()) {
                                    when {
                                        pointKind != null -> ptName = value
                                        inTrack -> currentTrackName = value
                                        inRoute -> currentRouteName = value
                                    }
                                }
                            }
                            currentText.setLength(0)
                            captureTextFor = null
                        }

                        when (localName) {
                            "trkpt", "rtept", "wpt" -> {
                                if (pointKind == localName) {
                                    val coord = GeoCoordinate(
                                        latitudeDegrees = ptLat,
                                        longitudeDegrees = ptLon,
                                        altitudeMeters = ptEle,
                                        altitudeDatum = AltitudeDatum.UNKNOWN,
                                        provenance = CoordinateProvenance.GPX_SOURCE,
                                    )
                                    val point = GpxPoint(
                                        coordinate = coord,
                                        timestampMillis = ptTimeMillis,
                                        elevationMeters = ptEle,
                                        speedMps = ptSpeedMps,
                                        extensions = ptExtensions.toMap(),
                                    )
                                    when (localName) {
                                        "trkpt" -> if (inSegment) currentSegmentPoints.add(point)
                                        "rtept" -> if (inRoute) currentRoutePoints.add(point)
                                        "wpt" -> waypoints.add(GpxWaypoint(name = ptName, point = point))
                                    }
                                    pointKind = null
                                }
                            }

                            "trkseg" -> {
                                if (inSegment) {
                                    validateSegmentDuration(currentSegmentPoints)
                                    currentTrackSegments.add(GpxSegment(currentSegmentPoints.toList()))
                                    inSegment = false
                                }
                            }

                            "trk" -> {
                                if (inTrack) {
                                    tracks.add(
                                        GpxTrack(
                                            name = currentTrackName,
                                            segments = currentTrackSegments.toList(),
                                            extensions = currentTrackExtensions.toMap(),
                                        ),
                                    )
                                    inTrack = false
                                }
                            }

                            "rte" -> {
                                if (inRoute) {
                                    validateSegmentDuration(currentRoutePoints)
                                    routes.add(
                                        GpxRoute(
                                            name = currentRouteName,
                                            points = currentRoutePoints.toList(),
                                            extensions = currentRouteExtensions.toMap(),
                                        ),
                                    )
                                    inRoute = false
                                }
                            }
                        }

                        depth--
                    }
                }
            }
        } catch (e: GpxParseException) {
            throw e
        } catch (e: XMLStreamException) {
            val msg = e.message.orEmpty()
            val code = if (
                msg.contains("DOCTYPE", ignoreCase = true) ||
                msg.contains("entity", ignoreCase = true) ||
                msg.contains("DTD", ignoreCase = true)
            ) {
                GpxParseErrorCode.SECURITY_VIOLATION
            } else {
                GpxParseErrorCode.MALFORMED_XML
            }
            throw GpxParseException(code, "XML parse error: ${e.message}", e)
        } finally {
            try {
                reader?.close()
            } catch (_: Exception) {
                // Ignore close errors.
            }
        }

        // Drain any remaining trailing bytes so SHA-256 and byte limit reflect the complete stream.
        bounded.drainRemaining()
        checkCancelled(isCancelled)

        if (!sawGpxRoot || bounded.bytesRead == 0L) {
            throw GpxParseException(GpxParseErrorCode.EMPTY_DOCUMENT, "Input does not contain a valid <gpx> root element.")
        }

        return GpxDocument(
            provenance = GpxProvenance(
                sourceName = sourceName,
                creator = gpxCreator,
                version = gpxVersion,
                contentSha256 = bounded.sha256Hex(),
                sizeBytes = bounded.bytesRead,
            ),
            tracks = tracks.toList(),
            routes = routes.toList(),
            waypoints = waypoints.toList(),
        )
    }

    private fun validateSegmentDuration(points: List<GpxPoint>) {
        if (points.size < 2) return
        val timestamps = points.mapNotNull { it.timestampMillis }
        if (timestamps.size < 2) return
        val minT = timestamps.min()
        val maxT = timestamps.max()
        val spanSeconds = (maxT - minT) / 1000.0
        if (spanSeconds > limits.maxPlayableDurationSeconds) {
            throw GpxParseException(
                GpxParseErrorCode.DURATION_LIMIT_EXCEEDED,
                "Segment duration ${spanSeconds}s exceeds maximum of ${limits.maxPlayableDurationSeconds}s.",
            )
        }
    }

    private fun parseCoordinateAttr(raw: String?, name: String, min: Double, max: Double): Double {
        if (raw == null || raw.isBlank()) {
            throw GpxParseException(GpxParseErrorCode.INVALID_COORDINATE, "Missing required '$name' attribute.")
        }
        val value = raw.trim().toDoubleOrNull()
            ?: throw GpxParseException(GpxParseErrorCode.INVALID_COORDINATE, "Malformed '$name' coordinate: '$raw'.")
        if (!value.isFinite() || value < min || value > max) {
            throw GpxParseException(
                GpxParseErrorCode.INVALID_COORDINATE,
                "Coordinate '$name' out of range [$min, $max]: $value.",
            )
        }
        return value
    }

    private fun parseElevationText(raw: String): Double {
        val value = raw.toDoubleOrNull()
            ?: throw GpxParseException(GpxParseErrorCode.INVALID_ELEVATION, "Malformed elevation value: '$raw'.")
        if (!value.isFinite()) {
            throw GpxParseException(GpxParseErrorCode.INVALID_ELEVATION, "Non-finite elevation value: '$raw'.")
        }
        return value
    }

    private fun parseSpeedText(raw: String): Double {
        val value = raw.toDoubleOrNull()
            ?: throw GpxParseException(GpxParseErrorCode.INVALID_SPEED, "Malformed speed value: '$raw'.")
        if (!value.isFinite() || value < 0.0) {
            throw GpxParseException(GpxParseErrorCode.INVALID_SPEED, "Invalid speed value: '$raw'.")
        }
        return value
    }

    private fun parseTimestampMillis(raw: String): Long {
        return try {
            Instant.parse(raw).toEpochMilli()
        } catch (_: DateTimeParseException) {
            try {
                OffsetDateTime.parse(raw).toInstant().toEpochMilli()
            } catch (e: DateTimeParseException) {
                throw GpxParseException(GpxParseErrorCode.INVALID_TIMESTAMP, "Malformed ISO-8601 timestamp: '$raw'.", e)
            }
        }
    }

    private fun checkCancelled(isCancelled: () -> Boolean) {
        if (isCancelled()) {
            throw GpxParseException(GpxParseErrorCode.CANCELLED, "GPX parsing was cancelled.")
        }
    }

    private fun createHardenedFactory(): XMLInputFactory {
        val factory = XMLInputFactory.newFactory()
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false)
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
        factory.setProperty(XMLInputFactory.IS_REPLACING_ENTITY_REFERENCES, false)
        factory.setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, true)
        runCatching { factory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "") }
        runCatching { factory.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "") }
        return factory
    }

    private class BoundedHashingInputStream(
        input: InputStream,
        private val maxBytes: Long,
        private val isCancelled: () -> Boolean,
    ) : FilterInputStream(input) {
        private val digest = MessageDigest.getInstance("SHA-256")
        var bytesRead: Long = 0L
            private set

        override fun read(): Int {
            if (isCancelled()) {
                throw GpxParseException(GpxParseErrorCode.CANCELLED, "GPX parsing was cancelled.")
            }
            val b = super.read()
            if (b != -1) {
                bytesRead++
                if (bytesRead > maxBytes) {
                    throw GpxParseException(
                        GpxParseErrorCode.SIZE_LIMIT_EXCEEDED,
                        "GPX stream exceeds maximum size of $maxBytes bytes.",
                    )
                }
                digest.update(b.toByte())
            }
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (isCancelled()) {
                throw GpxParseException(GpxParseErrorCode.CANCELLED, "GPX parsing was cancelled.")
            }
            val count = super.read(b, off, len)
            if (count > 0) {
                bytesRead += count
                if (bytesRead > maxBytes) {
                    throw GpxParseException(
                        GpxParseErrorCode.SIZE_LIMIT_EXCEEDED,
                        "GPX stream exceeds maximum size of $maxBytes bytes.",
                    )
                }
                digest.update(b, off, count)
            }
            return count
        }

        fun drainRemaining() {
            val buf = ByteArray(4096)
            while (read(buf, 0, buf.size) != -1) {
                // Keep reading to verify limit & complete hash.
            }
        }

        fun sha256Hex(): String = digest.digest().joinToString("") { "%02x".format(it) }
    }
}
