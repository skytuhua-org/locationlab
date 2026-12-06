package org.locationlab.androidemulator.domain

import kotlinx.serialization.Serializable

@Serializable
enum class AltitudeDatum {
    WGS84_ELLIPSOID,
    MEAN_SEA_LEVEL,
    UNKNOWN,
}

@Serializable
enum class CoordinateProvenance {
    USER_SELECTED,
    SEARCH_RESULT,
    GPX_SOURCE,
    ROUTE_PROVIDER,
    EMULATOR_READBACK,
    GUEST_OBSERVATION,
    SIMULATED,
    UNSPECIFIED,
}

@Serializable
data class GeoCoordinate(
    val latitudeDegrees: Double,
    val longitudeDegrees: Double,
    val altitudeMeters: Double? = null,
    val altitudeDatum: AltitudeDatum = AltitudeDatum.UNKNOWN,
    val provenance: CoordinateProvenance = CoordinateProvenance.UNSPECIFIED,
) {
    init {
        require(latitudeDegrees.isFinite() && latitudeDegrees in -90.0..90.0)
        require(longitudeDegrees.isFinite() && longitudeDegrees in -180.0..180.0)
        require(altitudeMeters == null || altitudeMeters.isFinite())
        require(altitudeDatum == AltitudeDatum.UNKNOWN || altitudeMeters != null)
    }

    companion object {
        fun orNull(
            latitudeDegrees: Double,
            longitudeDegrees: Double,
            altitudeMeters: Double? = null,
            altitudeDatum: AltitudeDatum = AltitudeDatum.UNKNOWN,
            provenance: CoordinateProvenance = CoordinateProvenance.UNSPECIFIED,
        ): GeoCoordinate? = try {
            GeoCoordinate(latitudeDegrees, longitudeDegrees, altitudeMeters, altitudeDatum, provenance)
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
