package org.locationlab.androidemulator.simulation

import org.locationlab.androidemulator.domain.AltitudeDatum
import org.locationlab.androidemulator.domain.CoordinateProvenance
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.Vec3
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

data class GeodesicInverseResult(
    val distanceMeters: Double,
    val initialBearingRadians: Double,
    val finalBearingRadians: Double,
)

object Geodesy {
    const val WGS84_A = 6_378_137.0
    const val WGS84_F = 1.0 / 298.257223563
    const val WGS84_B = WGS84_A * (1.0 - WGS84_F)
    const val WGS84_E2 = 2.0 * WGS84_F - WGS84_F * WGS84_F
    private const val ANTIPODAL_THRESHOLD_RAD = PI - 1e-4

    fun normalizeCourseRadians(radians: Double): Double {
        require(radians.isFinite())
        val twoPi = 2.0 * PI
        var normalized = radians % twoPi
        if (normalized < 0.0) normalized += twoPi
        if (normalized >= twoPi) normalized = 0.0
        return normalized
    }

    fun normalizeLongitudeDegrees(longitudeDegrees: Double): Double {
        require(longitudeDegrees.isFinite())
        var lon = (longitudeDegrees + 180.0) % 360.0
        if (lon < 0.0) lon += 360.0
        lon -= 180.0
        return if (lon == -180.0 && longitudeDegrees > 0.0) 180.0 else lon
    }

    fun shortestAngleDeltaRadians(fromRadians: Double, toRadians: Double): Double {
        require(fromRadians.isFinite() && toRadians.isFinite())
        var delta = (toRadians - fromRadians) % (2.0 * PI)
        if (delta <= -PI) delta += 2.0 * PI
        if (delta > PI) delta -= 2.0 * PI
        return delta
    }

    fun inverse(from: GeoCoordinate, to: GeoCoordinate): GeodesicInverseResult {
        val phi1 = Math.toRadians(from.latitudeDegrees)
        val phi2 = Math.toRadians(to.latitudeDegrees)
        val dLon = Math.toRadians(normalizeLongitudeDegrees(to.longitudeDegrees - from.longitudeDegrees))

        if (abs(phi1 - phi2) < 1e-13 && abs(dLon) < 1e-13) {
            return GeodesicInverseResult(0.0, 0.0, 0.0)
        }

        // Check spherical separation to reject ambiguous near-antipodal edges before iteration.
        val cosCentral = (sin(phi1) * sin(phi2) + cos(phi1) * cos(phi2) * cos(dLon)).coerceIn(-1.0, 1.0)
        val centralAngle = kotlin.math.acos(cosCentral)
        if (centralAngle >= ANTIPODAL_THRESHOLD_RAD) {
            throw IllegalArgumentException(
                "Near-antipodal geodesic edge rejected (central angle ${Math.toDegrees(centralAngle)} deg).",
            )
        }

        val u1 = kotlin.math.atan((1.0 - WGS84_F) * kotlin.math.tan(phi1))
        val u2 = kotlin.math.atan((1.0 - WGS84_F) * kotlin.math.tan(phi2))
        val sinU1 = sin(u1)
        val cosU1 = cos(u1)
        val sinU2 = sin(u2)
        val cosU2 = cos(u2)

        var lambda = dLon
        var sinSigma = 0.0
        var cosSigma = 0.0
        var sigma = 0.0
        var cosSqAlpha = 0.0
        var cos2SigmaM = 0.0
        var converged = false

        for (iter in 0 until 200) {
            val sinLambda = sin(lambda)
            val cosLambda = cos(lambda)
            val t1 = cosU2 * sinLambda
            val t2 = cosU1 * sinU2 - sinU1 * cosU2 * cosLambda
            sinSigma = hypot(t1, t2)
            if (sinSigma == 0.0) {
                return GeodesicInverseResult(0.0, 0.0, 0.0)
            }
            cosSigma = sinU1 * sinU2 + cosU1 * cosU2 * cosLambda
            sigma = atan2(sinSigma, cosSigma)
            val sinAlpha = cosU1 * cosU2 * sinLambda / sinSigma
            cosSqAlpha = (1.0 - sinAlpha * sinAlpha).coerceAtLeast(0.0)
            cos2SigmaM = if (cosSqAlpha == 0.0) 0.0 else cosSigma - 2.0 * sinU1 * sinU2 / cosSqAlpha
            val c = WGS84_F / 16.0 * cosSqAlpha * (4.0 + WGS84_F * (4.0 - 3.0 * cosSqAlpha))
            val prevLambda = lambda
            lambda = dLon + (1.0 - c) * WGS84_F * sinAlpha * (
                sigma + c * sinSigma * (cos2SigmaM + c * cosSigma * (-1.0 + 2.0 * cos2SigmaM * cos2SigmaM))
                )
            if (abs(lambda - prevLambda) < 1e-12) {
                converged = true
                break
            }
        }

        if (!converged) {
            throw IllegalArgumentException("Geodesic inverse failed to converge (likely near-antipodal).")
        }

        val uSq = cosSqAlpha * (WGS84_A * WGS84_A - WGS84_B * WGS84_B) / (WGS84_B * WGS84_B)
        val aCoeff = 1.0 + uSq / 16384.0 * (4096.0 + uSq * (-768.0 + uSq * (320.0 - 175.0 * uSq)))
        val bCoeff = uSq / 1024.0 * (256.0 + uSq * (-128.0 + uSq * (74.0 - 47.0 * uSq)))
        val deltaSigma = bCoeff * sinSigma * (
            cos2SigmaM + bCoeff / 4.0 * (
                cosSigma * (-1.0 + 2.0 * cos2SigmaM * cos2SigmaM) -
                    bCoeff / 6.0 * cos2SigmaM * (-3.0 + 4.0 * sinSigma * sinSigma) * (-3.0 + 4.0 * cos2SigmaM * cos2SigmaM)
                )
            )
        val distance = WGS84_B * aCoeff * (sigma - deltaSigma)
        val alpha1 = normalizeCourseRadians(atan2(cosU2 * sin(lambda), cosU1 * sinU2 - sinU1 * cosU2 * cos(lambda)))
        val alpha2 = normalizeCourseRadians(atan2(cosU1 * sin(lambda), -sinU1 * cosU2 + cosU1 * sinU2 * cos(lambda)))

        return GeodesicInverseResult(distance, alpha1, alpha2)
    }

    fun distanceMeters(from: GeoCoordinate, to: GeoCoordinate): Double = inverse(from, to).distanceMeters

    fun initialBearingRadians(from: GeoCoordinate, to: GeoCoordinate): Double = inverse(from, to).initialBearingRadians

    fun direct(
        from: GeoCoordinate,
        bearingRadians: Double,
        distanceMeters: Double,
        provenance: CoordinateProvenance = CoordinateProvenance.SIMULATED,
    ): GeoCoordinate {
        require(bearingRadians.isFinite())
        require(distanceMeters.isFinite() && distanceMeters >= 0.0)
        if (distanceMeters == 0.0) {
            return from.copy(provenance = provenance)
        }

        val phi1 = Math.toRadians(from.latitudeDegrees)
        val lambda1 = Math.toRadians(from.longitudeDegrees)
        val alpha1 = bearingRadians
        val sinAlpha1 = sin(alpha1)
        val cosAlpha1 = cos(alpha1)

        val tanU1 = (1.0 - WGS84_F) * kotlin.math.tan(phi1)
        val cosU1 = 1.0 / sqrt(1.0 + tanU1 * tanU1)
        val sinU1 = tanU1 * cosU1
        val sigma1 = atan2(tanU1, cosAlpha1)
        val sinAlpha = cosU1 * sinAlpha1
        val cosSqAlpha = 1.0 - sinAlpha * sinAlpha
        val uSq = cosSqAlpha * (WGS84_A * WGS84_A - WGS84_B * WGS84_B) / (WGS84_B * WGS84_B)
        val aCoeff = 1.0 + uSq / 16384.0 * (4096.0 + uSq * (-768.0 + uSq * (320.0 - 175.0 * uSq)))
        val bCoeff = uSq / 1024.0 * (256.0 + uSq * (-128.0 + uSq * (74.0 - 47.0 * uSq)))

        var sigma = distanceMeters / (WGS84_B * aCoeff)
        var sinSigma: Double
        var cosSigma: Double
        var cos2SigmaM: Double
        var iter = 0
        do {
            cos2SigmaM = cos(2.0 * sigma1 + sigma)
            sinSigma = sin(sigma)
            cosSigma = cos(sigma)
            val deltaSigma = bCoeff * sinSigma * (
                cos2SigmaM + bCoeff / 4.0 * (
                    cosSigma * (-1.0 + 2.0 * cos2SigmaM * cos2SigmaM) -
                        bCoeff / 6.0 * cos2SigmaM * (-3.0 + 4.0 * sinSigma * sinSigma) * (-3.0 + 4.0 * cos2SigmaM * cos2SigmaM)
                    )
                )
            val prevSigma = sigma
            sigma = distanceMeters / (WGS84_B * aCoeff) + deltaSigma
            iter++
            if (abs(sigma - prevSigma) < 1e-12) break
        } while (iter < 200)

        val tmp = sinU1 * sinSigma - cosU1 * cosSigma * cosAlpha1
        val phi2 = atan2(
            sinU1 * cosSigma + cosU1 * sinSigma * cosAlpha1,
            (1.0 - WGS84_F) * hypot(sinAlpha, tmp),
        )
        val lambda = atan2(sinSigma * sinAlpha1, cosU1 * cosSigma - sinU1 * sinSigma * cosAlpha1)
        val c = WGS84_F / 16.0 * cosSqAlpha * (4.0 + WGS84_F * (4.0 - 3.0 * cosSqAlpha))
        val l = lambda - (1.0 - c) * WGS84_F * sinAlpha * (
            sigma + c * sinSigma * (cos2SigmaM + c * cosSigma * (-1.0 + 2.0 * cos2SigmaM * cos2SigmaM))
            )

        val latDeg = Math.toDegrees(phi2).coerceIn(-90.0, 90.0)
        val lonDeg = normalizeLongitudeDegrees(Math.toDegrees(lambda1 + l))
        return GeoCoordinate(
            latitudeDegrees = latDeg,
            longitudeDegrees = lonDeg,
            altitudeMeters = from.altitudeMeters,
            altitudeDatum = from.altitudeDatum,
            provenance = provenance,
        )
    }

    internal fun toEcef(coord: GeoCoordinate): Vec3 {
        val lat = Math.toRadians(coord.latitudeDegrees)
        val lon = Math.toRadians(coord.longitudeDegrees)
        val h = coord.altitudeMeters ?: 0.0
        val sinLat = sin(lat)
        val cosLat = cos(lat)
        val n = WGS84_A / sqrt(1.0 - WGS84_E2 * sinLat * sinLat)
        val x = (n + h) * cosLat * cos(lon)
        val y = (n + h) * cosLat * sin(lon)
        val z = (n * (1.0 - WGS84_E2) + h) * sinLat
        return Vec3(x, y, z)
    }

    internal fun fromEcef(
        ecef: Vec3,
        preserveAltitude: Boolean,
        altitudeDatum: AltitudeDatum,
        provenance: CoordinateProvenance,
    ): GeoCoordinate {
        val lon = atan2(ecef.y, ecef.x)
        val p = hypot(ecef.x, ecef.y)
        var lat = atan2(ecef.z, p * (1.0 - WGS84_E2))
        var h = 0.0
        for (i in 0 until 8) {
            val sinLat = sin(lat)
            val n = WGS84_A / sqrt(1.0 - WGS84_E2 * sinLat * sinLat)
            h = if (abs(cos(lat)) > 1e-10) p / cos(lat) - n else abs(ecef.z) / abs(sinLat) - n * (1.0 - WGS84_E2)
            val nextLat = atan2(ecef.z, p * (1.0 - WGS84_E2 * n / (n + h)))
            if (abs(nextLat - lat) < 1e-13) {
                lat = nextLat
                break
            }
            lat = nextLat
        }
        val alt = if (preserveAltitude) h else null
        val datum = if (preserveAltitude) altitudeDatum else AltitudeDatum.UNKNOWN
        return GeoCoordinate(
            latitudeDegrees = Math.toDegrees(lat).coerceIn(-90.0, 90.0),
            longitudeDegrees = normalizeLongitudeDegrees(Math.toDegrees(lon)),
            altitudeMeters = alt,
            altitudeDatum = datum,
            provenance = provenance,
        )
    }
}

/**
 * Local East-North-Up (ENU) tangent frame anchored at [origin] using WGS84 ECEF projection.
 * Handles the antimeridian without discontinuity and supports rebasing onto a new origin.
 */
class LocalTangentFrame(val origin: GeoCoordinate) {
    private val originEcef: Vec3 = Geodesy.toEcef(origin)
    private val sinLat: Double = sin(Math.toRadians(origin.latitudeDegrees))
    private val cosLat: Double = cos(Math.toRadians(origin.latitudeDegrees))
    private val sinLon: Double = sin(Math.toRadians(origin.longitudeDegrees))
    private val cosLon: Double = cos(Math.toRadians(origin.longitudeDegrees))

    fun toEnu(coordinate: GeoCoordinate): Vec3 {
        val d = Geodesy.toEcef(coordinate) - originEcef
        val east = -sinLon * d.x + cosLon * d.y
        val north = -sinLat * cosLon * d.x - sinLat * sinLon * d.y + cosLat * d.z
        val up = cosLat * cosLon * d.x + cosLat * sinLon * d.y + sinLat * d.z
        return Vec3(east, north, up)
    }

    fun toGeoCoordinate(
        enu: Vec3,
        preserveAltitude: Boolean = origin.altitudeMeters != null,
        provenance: CoordinateProvenance = CoordinateProvenance.SIMULATED,
    ): GeoCoordinate {
        val dx = -sinLon * enu.x - sinLat * cosLon * enu.y + cosLat * cosLon * enu.z
        val dy = cosLon * enu.x - sinLat * sinLon * enu.y + cosLat * sinLon * enu.z
        val dz = cosLat * enu.y + sinLat * enu.z
        return Geodesy.fromEcef(
            ecef = originEcef + Vec3(dx, dy, dz),
            preserveAltitude = preserveAltitude,
            altitudeDatum = origin.altitudeDatum,
            provenance = provenance,
        )
    }

    fun rebase(newOrigin: GeoCoordinate): LocalTangentFrame = LocalTangentFrame(newOrigin)
}
