package org.locationlab.androidemulator.gpx

import org.locationlab.androidemulator.domain.GeoCoordinate

data class GpxPoint(
    val coordinate: GeoCoordinate,
    val timestampMillis: Long? = null,
    val elevationMeters: Double? = coordinate.altitudeMeters,
    val speedMps: Double? = null,
    val extensions: Map<String, String> = emptyMap(),
) {
    init {
        require(elevationMeters == null || elevationMeters.isFinite())
        require(speedMps == null || (speedMps.isFinite() && speedMps >= 0.0))
    }
}

data class GpxSegment(
    val points: List<GpxPoint>,
) {
    val hasCompleteTimestamps: Boolean
        get() = points.isNotEmpty() && points.all { it.timestampMillis != null }

    val recordedDurationSeconds: Double?
        get() {
            if (points.isEmpty() || !hasCompleteTimestamps) return null
            val first = points.first().timestampMillis!!
            val last = points.last().timestampMillis!!
            if (last < first) return null
            return (last - first) / 1000.0
        }
}

data class GpxTrack(
    val name: String? = null,
    val segments: List<GpxSegment>,
    val extensions: Map<String, String> = emptyMap(),
)

data class GpxRoute(
    val name: String? = null,
    val points: List<GpxPoint>,
    val extensions: Map<String, String> = emptyMap(),
)

data class GpxWaypoint(
    val name: String? = null,
    val point: GpxPoint,
)

data class GpxProvenance(
    val sourceName: String? = null,
    val creator: String? = null,
    val version: String? = null,
    val contentSha256: String,
    val sizeBytes: Long,
) {
    init {
        require(contentSha256.matches(Regex("[0-9a-f]{64}")))
        require(sizeBytes > 0L)
    }
}

data class GpxDocument(
    val provenance: GpxProvenance,
    val tracks: List<GpxTrack> = emptyList(),
    val routes: List<GpxRoute> = emptyList(),
    val waypoints: List<GpxWaypoint> = emptyList(),
) {
    val totalSegmentCount: Int
        get() = tracks.sumOf { it.segments.size } + routes.size

    val totalPointCount: Int
        get() = tracks.sumOf { t -> t.segments.sumOf { it.points.size } } +
            routes.sumOf { it.points.size } +
            waypoints.size

    fun selectSegment(trackIndex: Int = 0, segmentIndex: Int = 0): GpxSegment? {
        if (trackIndex < 0 || segmentIndex < 0) return null
        val track = tracks.getOrNull(trackIndex)
        if (track != null) {
            return track.segments.getOrNull(segmentIndex)
        }
        if (tracks.isEmpty() && trackIndex == 0) {
            val route = routes.getOrNull(segmentIndex) ?: return null
            return GpxSegment(route.points)
        }
        return null
    }

    val hasCompleteTimestamps: Boolean
        get() = selectSegment(0, 0)?.hasCompleteTimestamps == true

    val recordedDurationSeconds: Double?
        get() = selectSegment(0, 0)?.recordedDurationSeconds
}
