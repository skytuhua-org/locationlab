package org.locationlab.androidemulator.simulation

import org.locationlab.androidemulator.domain.CoordinateProvenance
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.Vec3
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

data class PathSample(
    val distanceMeters: Double,
    val coordinate: GeoCoordinate,
    val enuMeters: Vec3,
    val courseRadians: Double,
    val curvaturePerMeter: Double,
    val isHairpinApex: Boolean = false,
)

/**
 * Curvature-continuous (G²) execution path constructed from source polyline vertices using
 * symmetric quintic Bézier fillets with zero curvature at segment joins and strictly bounded
 * departure from the source polyline (default <= 2 m).
 */
class RoundedPath private constructor(
    val sourceVertices: List<GeoCoordinate>,
    val frame: LocalTangentFrame,
    val maxDepartureMeters: Double,
    val maxObservedDepartureMeters: Double,
    private val pieces: List<Piece>,
    val totalLengthMeters: Double,
    val hairpinDistancesMeters: List<Double>,
    val turnApexDistancesMeters: List<Double>,
) {
    private sealed interface Piece {
        val startDistance: Double
        val length: Double
        val endDistance: Double
            get() = startDistance + length

        fun sampleAtLocalDistance(localS: Double): LocalSample
    }

    private data class LocalSample(
        val enu: Vec3,
        val courseRadians: Double,
        val curvaturePerMeter: Double,
        val isHairpinApex: Boolean = false,
    )

    private class LinePiece(
        override val startDistance: Double,
        val start: Vec3,
        val end: Vec3,
        override val length: Double,
        val courseRadians: Double,
    ) : Piece {
        override fun sampleAtLocalDistance(localS: Double): LocalSample {
            val u = if (length > 0.0) (localS / length).coerceIn(0.0, 1.0) else 0.0
            val p = Vec3(
                start.x + (end.x - start.x) * u,
                start.y + (end.y - start.y) * u,
                start.z + (end.z - start.z) * u,
            )
            return LocalSample(p, courseRadians, 0.0, false)
        }
    }

    private class QuinticFilletPiece(
        override val startDistance: Double,
        val b0: Vec3,
        val b1: Vec3,
        val b2: Vec3,
        val b3: Vec3,
        val b4: Vec3,
        val b5: Vec3,
        val arcLengths: DoubleArray, // size N+1, u = i / N
        val isHairpin: Boolean,
    ) : Piece {
        override val length: Double = arcLengths.last()

        override fun sampleAtLocalDistance(localS: Double): LocalSample {
            val s = localS.coerceIn(0.0, length)
            val u = invertArcLength(s)
            val p = eval(u)
            val d1 = deriv1(u)
            val d2 = deriv2(u)
            val speedSq = d1.x * d1.x + d1.y * d1.y
            val course = if (speedSq > 1e-18) {
                Geodesy.normalizeCourseRadians(atan2(d1.x, d1.y))
            } else {
                Geodesy.normalizeCourseRadians(atan2(b5.x - b0.x, b5.y - b0.y))
            }
            // Clockwise-from-north signed curvature: positive for right turns.
            val curvature = if (speedSq > 1e-18) {
                (d1.y * d2.x - d1.x * d2.y) / (speedSq * kotlin.math.sqrt(speedSq))
            } else {
                0.0
            }
            val atHairpinApex = isHairpin && abs(u - 0.5) < 0.08
            return LocalSample(p, course, curvature, atHairpinApex)
        }

        private fun invertArcLength(s: Double): Double {
            val n = arcLengths.size - 1
            if (s <= 0.0) return 0.0
            if (s >= length) return 1.0
            var lo = 0
            var hi = n
            while (lo + 1 < hi) {
                val mid = (lo + hi) ushr 1
                if (arcLengths[mid] <= s) lo = mid else hi = mid
            }
            val s0 = arcLengths[lo]
            val s1 = arcLengths[hi]
            val frac = if (s1 > s0) (s - s0) / (s1 - s0) else 0.0
            return (lo + frac) / n.toDouble()
        }

        fun eval(u: Double): Vec3 {
            val t = 1.0 - u
            val t2 = t * t
            val t3 = t2 * t
            val t4 = t3 * t
            val t5 = t4 * t
            val u2 = u * u
            val u3 = u2 * u
            val u4 = u3 * u
            val u5 = u4 * u
            val w0 = t5
            val w1 = 5.0 * t4 * u
            val w2 = 10.0 * t3 * u2
            val w3 = 10.0 * t2 * u3
            val w4 = 5.0 * t * u4
            val w5 = u5
            return Vec3(
                w0 * b0.x + w1 * b1.x + w2 * b2.x + w3 * b3.x + w4 * b4.x + w5 * b5.x,
                w0 * b0.y + w1 * b1.y + w2 * b2.y + w3 * b3.y + w4 * b4.y + w5 * b5.y,
                w0 * b0.z + w1 * b1.z + w2 * b2.z + w3 * b3.z + w4 * b4.z + w5 * b5.z,
            )
        }

        fun deriv1(u: Double): Vec3 {
            val t = 1.0 - u
            val t2 = t * t
            val t3 = t2 * t
            val t4 = t3 * t
            val u2 = u * u
            val u3 = u2 * u
            val u4 = u3 * u
            val w0 = 5.0 * t4
            val w1 = 20.0 * t3 * u
            val w2 = 30.0 * t2 * u2
            val w3 = 20.0 * t * u3
            val w4 = 5.0 * u4
            return Vec3(
                w0 * (b1.x - b0.x) + w1 * (b2.x - b1.x) + w2 * (b3.x - b2.x) + w3 * (b4.x - b3.x) + w4 * (b5.x - b4.x),
                w0 * (b1.y - b0.y) + w1 * (b2.y - b1.y) + w2 * (b3.y - b2.y) + w3 * (b4.y - b3.y) + w4 * (b5.y - b4.y),
                w0 * (b1.z - b0.z) + w1 * (b2.z - b1.z) + w2 * (b3.z - b2.z) + w3 * (b4.z - b3.z) + w4 * (b5.z - b4.z),
            )
        }

        fun deriv2(u: Double): Vec3 {
            val t = 1.0 - u
            val t2 = t * t
            val t3 = t2 * t
            val u2 = u * u
            val u3 = u2 * u
            val d0x = b2.x - 2.0 * b1.x + b0.x
            val d1x = b3.x - 2.0 * b2.x + b1.x
            val d2x = b4.x - 2.0 * b3.x + b2.x
            val d3x = b5.x - 2.0 * b4.x + b3.x
            val d0y = b2.y - 2.0 * b1.y + b0.y
            val d1y = b3.y - 2.0 * b2.y + b1.y
            val d2y = b4.y - 2.0 * b3.y + b2.y
            val d3y = b5.y - 2.0 * b4.y + b3.y
            val d0z = b2.z - 2.0 * b1.z + b0.z
            val d1z = b3.z - 2.0 * b2.z + b1.z
            val d2z = b4.z - 2.0 * b3.z + b2.z
            val d3z = b5.z - 2.0 * b4.z + b3.z
            val w0 = 20.0 * t3
            val w1 = 60.0 * t2 * u
            val w2 = 60.0 * t * u2
            val w3 = 20.0 * u3
            return Vec3(
                w0 * d0x + w1 * d1x + w2 * d2x + w3 * d3x,
                w0 * d0y + w1 * d1y + w2 * d2y + w3 * d3y,
                w0 * d0z + w1 * d1z + w2 * d2z + w3 * d3z,
            )
        }
    }

    fun sampleAtDistance(distanceMeters: Double): PathSample {
        require(distanceMeters.isFinite())
        val s = distanceMeters.coerceIn(0.0, totalLengthMeters)
        if (pieces.isEmpty()) {
            val origin = sourceVertices.first()
            return PathSample(0.0, origin, Vec3.ZERO, 0.0, 0.0, false)
        }
        val piece = findPiece(s)
        val local = piece.sampleAtLocalDistance(s - piece.startDistance)
        val coord = frame.toGeoCoordinate(
            enu = local.enu,
            preserveAltitude = sourceVertices.first().altitudeMeters != null,
            provenance = CoordinateProvenance.SIMULATED,
        )
        return PathSample(
            distanceMeters = s,
            coordinate = coord,
            enuMeters = local.enu,
            courseRadians = local.courseRadians,
            curvaturePerMeter = local.curvaturePerMeter,
            isHairpinApex = local.isHairpinApex,
        )
    }

    private fun findPiece(s: Double): Piece {
        var lo = 0
        var hi = pieces.lastIndex
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (pieces[mid].endDistance < s) lo = mid + 1 else hi = mid
        }
        return pieces[lo]
    }

    companion object {
        const val DEFAULT_MAX_DEPARTURE_METERS = 2.0
        private const val ALPHA = 0.35
        private const val BETA = 0.70
        // Exact midpoint factor for B(0.5) - P = 2 * ((1 + 5(1-ALPHA) + 10(1-BETA))/32) * d * sin(|delta|/2)
        private const val MIDPOINT_DEPARTURE_FACTOR = 2.0 * (1.0 + 5.0 * (1.0 - ALPHA) + 10.0 * (1.0 - BETA)) / 32.0
        private const val HAIRPIN_THRESHOLD_RAD = PI - 0.25 // ~165.7 deg
        private const val ARC_TABLE_STEPS = 64

        fun build(
            sourceVertices: List<GeoCoordinate>,
            maxDepartureMeters: Double = DEFAULT_MAX_DEPARTURE_METERS,
        ): RoundedPath {
            require(sourceVertices.isNotEmpty()) { "RoundedPath requires at least one vertex." }
            require(maxDepartureMeters.isFinite() && maxDepartureMeters > 0.0)

            // Validate adjacent edges for near-antipodal ambiguity.
            for (i in 0 until sourceVertices.lastIndex) {
                Geodesy.inverse(sourceVertices[i], sourceVertices[i + 1])
            }

            val frame = LocalTangentFrame(sourceVertices.first())
            val rawEnu = sourceVertices.map { frame.toEnu(it) }
            val filtered = mutableListOf(rawEnu.first())
            for (i in 1 until rawEnu.size) {
                val prev = filtered.last()
                val curr = rawEnu[i]
                if (hypot(curr.x - prev.x, curr.y - prev.y) >= 1e-3) {
                    filtered.add(curr)
                }
            }

            if (filtered.size == 1) {
                return RoundedPath(
                    sourceVertices = sourceVertices.toList(),
                    frame = frame,
                    maxDepartureMeters = maxDepartureMeters,
                    maxObservedDepartureMeters = 0.0,
                    pieces = emptyList(),
                    totalLengthMeters = 0.0,
                    hairpinDistancesMeters = emptyList(),
                    turnApexDistancesMeters = emptyList(),
                )
            }

            val nSeg = filtered.size - 1
            val segLen = DoubleArray(nSeg)
            val segDir = Array(nSeg) { Vec3.ZERO }
            val segCourse = DoubleArray(nSeg)
            for (i in 0 until nSeg) {
                val dx = filtered[i + 1].x - filtered[i].x
                val dy = filtered[i + 1].y - filtered[i].y
                val dz = filtered[i + 1].z - filtered[i].z
                val len = hypot(dx, dy)
                segLen[i] = len
                segDir[i] = Vec3(dx / len, dy / len, dz / len)
                segCourse[i] = Geodesy.normalizeCourseRadians(atan2(dx, dy))
            }

            // Compute symmetric fillet arm distance d[i] for each interior vertex i in 1..filtered.lastIndex-1
            val cornerD = DoubleArray(filtered.size)
            val cornerHairpin = BooleanArray(filtered.size)
            val cornerTurnAngle = DoubleArray(filtered.size)

            for (i in 1 until filtered.lastIndex) {
                val dPsi = Geodesy.shortestAngleDeltaRadians(segCourse[i - 1], segCourse[i])
                val absTurn = abs(dPsi)
                cornerTurnAngle[i] = absTurn
                if (absTurn < 1e-5) {
                    cornerD[i] = 0.0
                    continue
                }
                val isHairpin = absTurn >= HAIRPIN_THRESHOLD_RAD
                cornerHairpin[i] = isHairpin
                val halfSpanLimit = 0.45 * min(segLen[i - 1], segLen[i])
                val sinHalf = sin(absTurn / 2.0).coerceAtLeast(1e-6)
                val departureLimit = (maxDepartureMeters * 0.98) / (MIDPOINT_DEPARTURE_FACTOR * sinHalf)
                cornerD[i] = min(halfSpanLimit, departureLimit).coerceAtLeast(0.0)
            }

            val pieces = mutableListOf<Piece>()
            val hairpinDistances = mutableListOf<Double>()
            val turnApexDistances = mutableListOf<Double>()
            var cumulativeS = 0.0
            var maxObservedDeparture = 0.0

            for (i in 0 until nSeg) {
                val dStart = cornerD[i]
                val dEnd = cornerD[i + 1]
                val lineStart = filtered[i] + segDir[i] * dStart
                val lineEnd = filtered[i + 1] - segDir[i] * dEnd
                val lineLen = (segLen[i] - dStart - dEnd).coerceAtLeast(0.0)
                if (lineLen > 1e-6) {
                    pieces.add(LinePiece(cumulativeS, lineStart, lineEnd, lineLen, segCourse[i]))
                    cumulativeS += lineLen
                }

                // Append fillet at vertex i+1 if interior and dEnd > 0.
                if (i + 1 < filtered.lastIndex && dEnd > 1e-4) {
                    val vertex = filtered[i + 1]
                    val uIn = segDir[i]
                    val uOut = segDir[i + 1]
                    val q0 = vertex - uIn * dEnd
                    val q1 = vertex + uOut * dEnd
                    val b0 = q0
                    val b1 = q0 + uIn * (ALPHA * dEnd)
                    val b2 = q0 + uIn * (BETA * dEnd)
                    val b3 = q1 - uOut * (BETA * dEnd)
                    val b4 = q1 - uOut * (ALPHA * dEnd)
                    val b5 = q1

                    val arcLengths = buildArcLengthTable(b0, b1, b2, b3, b4, b5)
                    val fillet = QuinticFilletPiece(
                        startDistance = cumulativeS,
                        b0 = b0,
                        b1 = b1,
                        b2 = b2,
                        b3 = b3,
                        b4 = b4,
                        b5 = b5,
                        arcLengths = arcLengths,
                        isHairpin = cornerHairpin[i + 1],
                    )
                    val midPoint = fillet.eval(0.5)
                    val departure = pointToPolylineDistance2D(midPoint, q0, vertex, q1)
                    maxObservedDeparture = max(maxObservedDeparture, departure)

                    val apexS = cumulativeS + fillet.length * 0.5
                    if (cornerHairpin[i + 1]) {
                        hairpinDistances.add(apexS)
                    }
                    if (cornerTurnAngle[i + 1] >= Math.toRadians(25.0)) {
                        turnApexDistances.add(apexS)
                    }

                    pieces.add(fillet)
                    cumulativeS += fillet.length
                }
            }

            return RoundedPath(
                sourceVertices = sourceVertices.toList(),
                frame = frame,
                maxDepartureMeters = maxDepartureMeters,
                maxObservedDepartureMeters = maxObservedDeparture,
                pieces = pieces.toList(),
                totalLengthMeters = cumulativeS,
                hairpinDistancesMeters = hairpinDistances.toList(),
                turnApexDistancesMeters = turnApexDistances.toList(),
            )
        }

        private fun buildArcLengthTable(
            b0: Vec3,
            b1: Vec3,
            b2: Vec3,
            b3: Vec3,
            b4: Vec3,
            b5: Vec3,
        ): DoubleArray {
            val table = DoubleArray(ARC_TABLE_STEPS + 1)
            val tmp = QuinticFilletPiece(0.0, b0, b1, b2, b3, b4, b5, DoubleArray(2), false)
            var prev = b0
            var acc = 0.0
            for (k in 1..ARC_TABLE_STEPS) {
                val u = k.toDouble() / ARC_TABLE_STEPS
                val curr = tmp.eval(u)
                acc += hypot(curr.x - prev.x, curr.y - prev.y)
                table[k] = acc
                prev = curr
            }
            return table
        }

        private fun pointToPolylineDistance2D(p: Vec3, a: Vec3, b: Vec3, c: Vec3): Double =
            min(pointToSegmentDistance2D(p, a, b), pointToSegmentDistance2D(p, b, c))

        private fun pointToSegmentDistance2D(p: Vec3, a: Vec3, b: Vec3): Double {
            val abx = b.x - a.x
            val aby = b.y - a.y
            val lenSq = abx * abx + aby * aby
            if (lenSq <= 1e-18) return hypot(p.x - a.x, p.y - a.y)
            val t = (((p.x - a.x) * abx + (p.y - a.y) * aby) / lenSq).coerceIn(0.0, 1.0)
            val projX = a.x + t * abx
            val projY = a.y + t * aby
            return hypot(p.x - projX, p.y - projY)
        }
    }
}
