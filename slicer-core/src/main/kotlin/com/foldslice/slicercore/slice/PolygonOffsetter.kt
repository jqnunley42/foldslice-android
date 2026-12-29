package com.foldslice.slicercore.slice

import com.foldslice.slicercore.model.Vec2
import kotlin.math.abs

private const val DEFAULT_MITER_LIMIT: Double = 2.5
private const val MIN_EDGE_LENGTH_MM: Double = 1e-6
private const val MIN_OFFSET_AREA_MM2: Double = 0.02
private const val OFFSET_EPSILON_MM: Double = 1e-7
private const val SDF_MIN_STEP_MM: Double = 0.08
private const val SDF_MAX_GRID_DIM: Int = 180
private const val SDF_CLEARANCE_RATIO: Double = 0.75

/**
 * Miter-limited 2D polygon offsetter supporting both outward expansion (`deltaMm > 0`)
 * and inward erosion (`deltaMm < 0`) with self-intersection checks and SDF marching-squares fallback.
 *
 * Convention:
 * - Outer polygons wind CCW (`signedArea > 0`).
 * - Hole polygons wind CW (`signedArea < 0`).
 * - For both, outward unit normal of edge `(a -> b)` is `(ty, -tx)`.
 */
object PolygonOffsetter {
    fun offsetPolygon(
        rawPoly: List<Vec2>,
        deltaMm: Double,
        miterLimit: Double = DEFAULT_MITER_LIMIT,
    ): List<List<Vec2>> {
        val poly = Polygon2D.removeNearDuplicates(rawPoly)
        if (poly.size < 3) {
            return emptyList()
        }
        if (abs(deltaMm) <= OFFSET_EPSILON_MM) {
            return listOf(poly)
        }
        val origArea = Polygon2D.signedArea(poly)
        if (abs(origArea) < MIN_OFFSET_AREA_MM2) {
            return emptyList()
        }

        val rawOffset = buildRawMiterOffset(poly, deltaMm, miterLimit)
        val cleaned = Polygon2D.removeNearDuplicates(rawOffset)
        if (isValidRawOffset(cleaned, poly, origArea, deltaMm)) {
            return listOf(cleaned)
        }

        return offsetSinglePolygonViaSdf(poly, deltaMm, origArea > 0.0)
    }

    private fun isValidRawOffset(
        candidate: List<Vec2>,
        original: List<Vec2>,
        origArea: Double,
        deltaMm: Double,
    ): Boolean {
        if (candidate.size < 3) {
            return false
        }
        val candidateArea = Polygon2D.signedArea(candidate)
        val preservesSignAndSize = candidateArea * origArea > 0.0 && abs(candidateArea) >= MIN_OFFSET_AREA_MM2
        return preservesSignAndSize &&
            !Polygon2D.hasSelfIntersection(candidate) &&
            satisfiesDistanceConstraint(candidate, original, deltaMm, origArea > 0.0)
    }

    fun offsetRegion(
        region: PolygonRegion2D,
        deltaMm: Double,
        miterLimit: Double = DEFAULT_MITER_LIMIT,
    ): List<PolygonRegion2D> {
        if (abs(deltaMm) <= OFFSET_EPSILON_MM) {
            return listOf(region)
        }
        val ccwOuter = Polygon2D.ensureWinding(region.outer, ccw = true)
        val cwHoles = region.holes.map { Polygon2D.ensureWinding(it, ccw = false) }
        val normalized = PolygonRegion2D(outer = ccwOuter, holes = cwHoles)

        val offsetOuters = offsetPolygon(ccwOuter, deltaMm, miterLimit)
        if (offsetOuters.isEmpty()) {
            return emptyList()
        }
        val offsetHoles = cwHoles.flatMap { hole -> offsetPolygon(hole, deltaMm, miterLimit) }

        if (offsetOuters.size == 1 &&
            !holesCollideOrEscape(offsetOuters[0], offsetHoles)
        ) {
            return listOf(
                PolygonRegion2D(
                    outer = Polygon2D.ensureWinding(offsetOuters[0], ccw = true),
                    holes = offsetHoles.map { Polygon2D.ensureWinding(it, ccw = false) },
                ),
            )
        }

        return offsetRegionViaSdf(normalized, deltaMm)
    }

    fun offsetRegions(
        regions: List<PolygonRegion2D>,
        deltaMm: Double,
        miterLimit: Double = DEFAULT_MITER_LIMIT,
    ): List<PolygonRegion2D> {
        if (abs(deltaMm) <= OFFSET_EPSILON_MM) {
            return regions
        }
        val out = mutableListOf<PolygonRegion2D>()
        for (region in regions) {
            out += offsetRegion(region, deltaMm, miterLimit)
        }
        return out
    }

    private fun buildRawMiterOffset(
        poly: List<Vec2>,
        deltaMm: Double,
        miterLimit: Double,
    ): List<Vec2> {
        val n = poly.size
        val normals = Array(n) { Vec2.ZERO }
        for (i in 0 until n) {
            val a = poly[i]
            val b = poly[(i + 1) % n]
            val tangent = (b - a).normalized()
            normals[i] = Vec2(tangent.y, -tangent.x)
        }

        val maxMiterDist = abs(deltaMm) * miterLimit
        val result = ArrayList<Vec2>(n + 4)

        for (i in 0 until n) {
            val prevIdx = (i + n - 1) % n
            val nPrev = normals[prevIdx]
            val nCurr = normals[i]
            val v = poly[i]

            if (nPrev.length < MIN_EDGE_LENGTH_MM || nCurr.length < MIN_EDGE_LENGTH_MM) {
                continue
            }

            val pPrev = poly[prevIdx] + nPrev * deltaMm
            val dPrev = poly[i] - poly[prevIdx]
            val pCurr = v + nCurr * deltaMm
            val dCurr = poly[(i + 1) % n] - v
            val cross = dPrev.cross(dCurr)

            val miterPoint =
                if (abs(cross) > 1e-10) {
                    val t = (pCurr - pPrev).cross(dCurr) / cross
                    pPrev + dPrev * t
                } else {
                    null
                }

            val isConvexTurn = (deltaMm > 0.0 && cross < 0.0) || (deltaMm < 0.0 && cross > 0.0)
            if (miterPoint != null && miterPoint.isFinite && miterPoint.distanceTo(v) <= maxMiterDist) {
                result += miterPoint
            } else if (isConvexTurn) {
                result += v + nPrev * deltaMm
                result += v + nCurr * deltaMm
            } else if (miterPoint != null && miterPoint.isFinite) {
                val dir = (miterPoint - v).normalized()
                result += v + dir * maxMiterDist
            } else {
                result += v + nCurr * deltaMm
            }
        }
        return result
    }

    private fun satisfiesDistanceConstraint(
        candidate: List<Vec2>,
        original: List<Vec2>,
        deltaMm: Double,
        isOuterCcw: Boolean,
    ): Boolean {
        val minAllowed = abs(deltaMm) * SDF_CLEARANCE_RATIO
        val expectInside = if (isOuterCcw) deltaMm < 0.0 else deltaMm > 0.0
        for (i in candidate.indices) {
            val a = candidate[i]
            val b = candidate[(i + 1) % candidate.size]
            val mid = (a + b) * 0.5
            if (Polygon2D.distanceToPolygonBoundary(mid, original) < minAllowed) {
                return false
            }
            if (Polygon2D.pointInPolygon(mid, original) != expectInside) {
                return false
            }
        }
        return true
    }

    private fun holesCollideOrEscape(
        outer: List<Vec2>,
        holes: List<List<Vec2>>,
    ): Boolean {
        if (holes.isEmpty()) {
            return false
        }
        for (hole in holes) {
            if (hole.any { !Polygon2D.pointInPolygon(it, outer) }) {
                return true
            }
            if (polygonsIntersect(outer, hole)) {
                return true
            }
        }
        for (i in holes.indices) {
            for (j in i + 1 until holes.size) {
                if (polygonsIntersect(holes[i], holes[j])) {
                    return true
                }
                if (Polygon2D.pointInPolygon(holes[i][0], holes[j]) ||
                    Polygon2D.pointInPolygon(holes[j][0], holes[i])
                ) {
                    return true
                }
            }
        }
        return false
    }

    private fun polygonsIntersect(
        a: List<Vec2>,
        b: List<Vec2>,
    ): Boolean {
        val ba = Polygon2D.polygonBounds(a)
        val bb = Polygon2D.polygonBounds(b)
        if (!ba.intersects(bb)) {
            return false
        }
        for (i in a.indices) {
            val a1 = a[i]
            val a2 = a[(i + 1) % a.size]
            for (j in b.indices) {
                val b1 = b[j]
                val b2 = b[(j + 1) % b.size]
                if (Polygon2D.segmentIntersectionParam(a1, a2, b1, b2) != null) {
                    return true
                }
            }
        }
        return false
    }

    private fun offsetSinglePolygonViaSdf(
        poly: List<Vec2>,
        deltaMm: Double,
        isOuterCcw: Boolean,
    ): List<List<Vec2>> {
        val pad = maxOf(abs(deltaMm) * 1.5, 0.5)
        val bounds = Polygon2D.polygonBounds(poly).expanded(pad)
        val step = maxOf(abs(deltaMm) * 0.25, SDF_MIN_STEP_MM)
        val segments =
            MarchingSquares.extractIsoSegments(
                bounds = bounds,
                stepMm = step,
                maxGridDimension = SDF_MAX_GRID_DIM,
                isoValue = deltaMm,
            ) { x, y ->
                val p = Vec2(x, y)
                val dist = Polygon2D.distanceToPolygonBoundary(p, poly)
                val inside = Polygon2D.pointInPolygon(p, poly)
                if (isOuterCcw) {
                    if (inside) -dist else dist
                } else {
                    if (inside) dist else -dist
                }
            }
        val (loops, _) = MarchingSquares.stitchSegmentsToPolylines(segments)
        return loops
            .map { Polygon2D.simplifyRdpClosed(it, toleranceMm = step * 0.2) }
            .filter { it.size >= 3 && abs(Polygon2D.signedArea(it)) >= MIN_OFFSET_AREA_MM2 }
            .map { Polygon2D.ensureWinding(it, ccw = isOuterCcw) }
    }

    private fun offsetRegionViaSdf(
        region: PolygonRegion2D,
        deltaMm: Double,
    ): List<PolygonRegion2D> {
        val pad = maxOf(abs(deltaMm) * 1.5, 0.5)
        val bounds = region.bounds.expanded(pad)
        val step = maxOf(abs(deltaMm) * 0.25, SDF_MIN_STEP_MM)
        val segments =
            MarchingSquares.extractIsoSegments(
                bounds = bounds,
                stepMm = step,
                maxGridDimension = SDF_MAX_GRID_DIM,
                isoValue = deltaMm,
            ) { x, y ->
                Polygon2D.signedDistanceToRegion(Vec2(x, y), region)
            }
        val (loops, _) = MarchingSquares.stitchSegmentsToPolylines(segments)
        val simplified =
            loops
                .map { Polygon2D.simplifyRdpClosed(it, toleranceMm = step * 0.2) }
                .filter { it.size >= 3 && abs(Polygon2D.signedArea(it)) >= MIN_OFFSET_AREA_MM2 }
        return Polygon2D.buildRegionsFromContours(simplified)
    }
}
