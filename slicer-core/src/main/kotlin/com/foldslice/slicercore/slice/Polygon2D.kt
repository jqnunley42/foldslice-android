package com.foldslice.slicercore.slice

import com.foldslice.slicercore.model.SeamPosition
import com.foldslice.slicercore.model.Vec2
import kotlin.math.abs
import kotlin.math.sqrt

private const val NEAR_DUP_EPSILON_MM: Double = 1e-4
private const val RDP_DEFAULT_TOLERANCE_MM: Double = 0.005
private const val MIN_REGION_AREA_MM2: Double = 0.01
private const val RANDOM_SEAM_HASH_PRIME: Long = 2_654_435_761L
private const val ZERO_LEN_SQ_EPS: Double = 1e-18
private const val CROSS_PARALLEL_EPS: Double = 1e-12
private const val CORNER_SHARPNESS_WEIGHT: Double = 1.5
private const val SEAM_HASH_MASK: Long = 0x7FFF_FFFFL

data class Rect2D(val minX: Double, val minY: Double, val maxX: Double, val maxY: Double) {
    val width: Double get() = (maxX - minX).coerceAtLeast(0.0)
    val height: Double get() = (maxY - minY).coerceAtLeast(0.0)
    val centerX: Double get() = (minX + maxX) * 0.5
    val centerY: Double get() = (minY + maxY) * 0.5

    fun contains(p: Vec2, pad: Double = 0.0): Boolean = p.x >= minX - pad && p.x <= maxX + pad && p.y >= minY - pad && p.y <= maxY + pad

    fun intersects(other: Rect2D, pad: Double = 0.0): Boolean = maxX + pad >= other.minX &&
        minX - pad <= other.maxX &&
        maxY + pad >= other.minY &&
        minY - pad <= other.maxY

    fun expanded(margin: Double): Rect2D = Rect2D(minX - margin, minY - margin, maxX + margin, maxY + margin)

    companion object {
        val EMPTY: Rect2D = Rect2D(0.0, 0.0, 0.0, 0.0)
    }
}

data class Segment2D(val a: Vec2, val b: Vec2) {
    val length: Double get() = a.distanceTo(b)
}

data class PolygonRegion2D(val outer: List<Vec2>, val holes: List<List<Vec2>> = emptyList()) {
    val bounds: Rect2D by lazy(LazyThreadSafetyMode.PUBLICATION) { Polygon2D.polygonBounds(outer) }
    val netArea: Double
        get() = Polygon2D.signedArea(outer) + holes.sumOf { Polygon2D.signedArea(it) }
}

object Polygon2D {
    /**
     * Shoelace signed area: positive for CCW winding, negative for CW winding.
     */
    fun signedArea(poly: List<Vec2>): Double {
        if (poly.size < 3) {
            return 0.0
        }
        var sum = 0.0
        for (i in poly.indices) {
            val a = poly[i]
            val b = poly[(i + 1) % poly.size]
            sum += a.x * b.y - b.x * a.y
        }
        return sum * 0.5
    }

    fun ensureWinding(poly: List<Vec2>, ccw: Boolean): List<Vec2> {
        val area = signedArea(poly)
        return when {
            ccw && area < 0.0 -> poly.asReversed()
            !ccw && area > 0.0 -> poly.asReversed()
            else -> poly
        }
    }

    fun polygonBounds(poly: List<Vec2>): Rect2D {
        if (poly.isEmpty()) {
            return Rect2D.EMPTY
        }
        var minX = poly[0].x
        var minY = poly[0].y
        var maxX = poly[0].x
        var maxY = poly[0].y
        for (i in 1 until poly.size) {
            val p = poly[i]
            if (p.x < minX) minX = p.x
            if (p.y < minY) minY = p.y
            if (p.x > maxX) maxX = p.x
            if (p.y > maxY) maxY = p.y
        }
        return Rect2D(minX, minY, maxX, maxY)
    }

    fun removeNearDuplicates(poly: List<Vec2>, epsMm: Double = NEAR_DUP_EPSILON_MM): List<Vec2> {
        if (poly.isEmpty()) {
            return emptyList()
        }
        val epsSq = epsMm * epsMm
        val out = ArrayList<Vec2>(poly.size)
        for (p in poly) {
            if (out.isEmpty() || out.last().distanceSquaredTo(p) > epsSq) {
                out += p
            }
        }
        while (out.size > 1 && out.first().distanceSquaredTo(out.last()) <= epsSq) {
            out.removeAt(out.lastIndex)
        }
        return out
    }

    /**
     * Closed-ring Ramer-Douglas-Peucker simplification splitting at the two farthest vertices
     * so start-point location does not bias output geometry.
     */
    fun simplifyRdpClosed(rawPoly: List<Vec2>, toleranceMm: Double = RDP_DEFAULT_TOLERANCE_MM): List<Vec2> {
        val poly = removeNearDuplicates(rawPoly)
        if (poly.size <= 3) {
            return poly
        }
        val idxA = 0
        var idxB = 1
        var maxDistSq = -1.0
        for (i in 1 until poly.size) {
            val dSq = poly[idxA].distanceSquaredTo(poly[i])
            if (dSq > maxDistSq) {
                maxDistSq = dSq
                idxB = i
            }
        }
        if (maxDistSq <= toleranceMm * toleranceMm) {
            return poly
        }
        val firstChain = poly.subList(idxA, idxB + 1)
        val secondChain = poly.subList(idxB, poly.size) + poly[idxA]
        val simp1 = simplifyRdpOpen(firstChain, toleranceMm)
        val simp2 = simplifyRdpOpen(secondChain, toleranceMm)
        val merged = simp1.dropLast(1) + simp2.dropLast(1)
        val cleaned = removeNearDuplicates(merged)
        return if (cleaned.size >= 3) cleaned else poly
    }

    fun simplifyRdpOpen(points: List<Vec2>, toleranceMm: Double): List<Vec2> {
        if (points.size <= 2) {
            return points
        }
        val keep = BooleanArray(points.size)
        keep[0] = true
        keep[points.lastIndex] = true
        val tolSq = toleranceMm * toleranceMm
        val stack = ArrayDeque<IntRange>()
        stack.addLast(0..points.lastIndex)
        while (stack.isNotEmpty()) {
            val range = stack.removeLast()
            val start = range.first
            val end = range.last
            if (end - start <= 1) {
                continue
            }
            val a = points[start]
            val b = points[end]
            var farthestIdx = start
            var maxDistSq = -1.0
            for (i in start + 1 until end) {
                val dSq = pointToSegmentDistanceSq(points[i], a, b)
                if (dSq > maxDistSq) {
                    maxDistSq = dSq
                    farthestIdx = i
                }
            }
            if (maxDistSq > tolSq) {
                keep[farthestIdx] = true
                stack.addLast(start..farthestIdx)
                stack.addLast(farthestIdx..end)
            }
        }
        val result = ArrayList<Vec2>()
        for (i in points.indices) {
            if (keep[i]) {
                result += points[i]
            }
        }
        return result
    }

    fun pointInPolygon(p: Vec2, poly: List<Vec2>): Boolean {
        if (poly.size < 3) {
            return false
        }
        var inside = false
        var j = poly.lastIndex
        for (i in poly.indices) {
            val pi = poly[i]
            val pj = poly[j]
            val crossesY = (pi.y > p.y) != (pj.y > p.y)
            if (crossesY) {
                val intersectX = (pj.x - pi.x) * (p.y - pi.y) / (pj.y - pi.y) + pi.x
                if (p.x < intersectX) {
                    inside = !inside
                }
            }
            j = i
        }
        return inside
    }

    fun pointInRegion(p: Vec2, region: PolygonRegion2D): Boolean {
        if (!region.bounds.contains(p, NEAR_DUP_EPSILON_MM)) {
            return false
        }
        if (!pointInPolygon(p, region.outer)) {
            return false
        }
        for (hole in region.holes) {
            if (pointInPolygon(p, hole)) {
                return false
            }
        }
        return true
    }

    fun pointToSegmentDistanceSq(p: Vec2, a: Vec2, b: Vec2): Double {
        val ab = b - a
        val lenSq = ab.lengthSquared
        if (lenSq <= ZERO_LEN_SQ_EPS) {
            return p.distanceSquaredTo(a)
        }
        val t = ((p - a).dot(ab) / lenSq).coerceIn(0.0, 1.0)
        val proj = a + ab * t
        return p.distanceSquaredTo(proj)
    }

    fun nearestPointOnPolygon(p: Vec2, poly: List<Vec2>): Pair<Vec2, Double> {
        var bestDistSq = Double.POSITIVE_INFINITY
        var bestPoint = poly.first()
        for (i in poly.indices) {
            val a = poly[i]
            val b = poly[(i + 1) % poly.size]
            val ab = b - a
            val lenSq = ab.lengthSquared
            val proj =
                if (lenSq <= ZERO_LEN_SQ_EPS) {
                    a
                } else {
                    val t = ((p - a).dot(ab) / lenSq).coerceIn(0.0, 1.0)
                    a + ab * t
                }
            val dSq = p.distanceSquaredTo(proj)
            if (dSq < bestDistSq) {
                bestDistSq = dSq
                bestPoint = proj
            }
        }
        return bestPoint to sqrt(bestDistSq)
    }

    fun distanceToPolygonBoundary(p: Vec2, poly: List<Vec2>): Double = nearestPointOnPolygon(p, poly).second

    fun signedDistanceToRegion(p: Vec2, region: PolygonRegion2D): Double {
        var minDist = distanceToPolygonBoundary(p, region.outer)
        for (hole in region.holes) {
            minDist = minOf(minDist, distanceToPolygonBoundary(p, hole))
        }
        return if (pointInRegion(p, region)) -minDist else minDist
    }

    fun distanceToRegionBoundary(p: Vec2, region: PolygonRegion2D): Double = abs(signedDistanceToRegion(p, region))

    fun hasSelfIntersection(poly: List<Vec2>): Boolean {
        val n = poly.size
        if (n < 4) {
            return false
        }
        for (i in 0 until n) {
            val a1 = poly[i]
            val a2 = poly[(i + 1) % n]
            val aMinX = minOf(a1.x, a2.x)
            val aMaxX = maxOf(a1.x, a2.x)
            val aMinY = minOf(a1.y, a2.y)
            val aMaxY = maxOf(a1.y, a2.y)
            for (j in i + 2 until n) {
                if (i == 0 && j == n - 1) {
                    continue
                }
                val b1 = poly[j]
                val b2 = poly[(j + 1) % n]
                val overlapX = aMaxX >= minOf(b1.x, b2.x) && maxOf(b1.x, b2.x) >= aMinX
                val overlapY = aMaxY >= minOf(b1.y, b2.y) && maxOf(b1.y, b2.y) >= aMinY
                if (overlapX && overlapY && segmentIntersectionParam(a1, a2, b1, b2) != null) {
                    return true
                }
            }
        }
        return false
    }

    fun segmentIntersectionParam(a1: Vec2, a2: Vec2, b1: Vec2, b2: Vec2): Pair<Double, Double>? {
        val r = a2 - a1
        val s = b2 - b1
        val denom = r.cross(s)
        if (abs(denom) <= CROSS_PARALLEL_EPS) {
            return null
        }
        val diff = b1 - a1
        val t = diff.cross(s) / denom
        val u = diff.cross(r) / denom
        return if (t in 0.0..1.0 && u in 0.0..1.0) t to u else null
    }

    fun buildRegionsFromContours(rawContours: List<List<Vec2>>): List<PolygonRegion2D> {
        val cleaned =
            rawContours
                .map { removeNearDuplicates(it) }
                .filter { it.size >= 3 && abs(signedArea(it)) >= MIN_REGION_AREA_MM2 }
        if (cleaned.isEmpty()) {
            return emptyList()
        }

        val entries =
            cleaned.mapIndexed { idx, pts ->
                val area = abs(signedArea(pts))
                ContourEntry(index = idx, points = pts, absArea = area, bounds = polygonBounds(pts))
            }

        val parents = IntArray(entries.size) { -1 }
        val depths = IntArray(entries.size)

        for (i in entries.indices) {
            val child = entries[i]
            val sample = interiorProbePoint(child.points)
            var bestParent = -1
            var bestParentArea = Double.POSITIVE_INFINITY
            var depth = 0
            for (j in entries.indices) {
                val candidate = entries[j]
                val isEnclosingCandidate = i != j && candidate.absArea > child.absArea
                if (isEnclosingCandidate && candidate.bounds.contains(sample) && pointInPolygon(sample, candidate.points)) {
                    depth += 1
                    if (candidate.absArea < bestParentArea) {
                        bestParentArea = candidate.absArea
                        bestParent = j
                    }
                }
            }
            parents[i] = bestParent
            depths[i] = depth
        }

        val holesByOuter = mutableMapOf<Int, MutableList<List<Vec2>>>()
        val regions = mutableListOf<PolygonRegion2D>()
        for (i in entries.indices) {
            if (depths[i] % 2 == 1 && parents[i] >= 0) {
                holesByOuter.getOrPut(parents[i]) { mutableListOf() } += ensureWinding(entries[i].points, ccw = false)
            }
        }
        for (i in entries.indices) {
            if (depths[i] % 2 == 0) {
                regions +=
                    PolygonRegion2D(
                        outer = ensureWinding(entries[i].points, ccw = true),
                        holes = holesByOuter[i].orEmpty(),
                    )
            }
        }
        return regions
    }

    fun rotateSeam(poly: List<Vec2>, position: SeamPosition, referencePoint: Vec2, layerIndex: Int): List<Vec2> {
        if (poly.size <= 1) {
            return poly
        }
        val startIndex =
            when (position) {
                SeamPosition.BACK -> poly.indices.maxBy { poly[it].y }
                SeamPosition.ALIGNED, SeamPosition.SCARF -> alignedSeamIndex(poly)
                SeamPosition.NEAREST -> poly.indices.minBy { poly[it].distanceSquaredTo(referencePoint) }
                SeamPosition.RANDOM -> {
                    val hash = ((layerIndex.toLong() + 1L) * RANDOM_SEAM_HASH_PRIME) xor (poly.size.toLong() shl 16)
                    ((hash and SEAM_HASH_MASK) % poly.size.toLong()).toInt()
                }
            }
        if (startIndex == 0) {
            return poly
        }
        return poly.subList(startIndex, poly.size) + poly.subList(0, startIndex)
    }

    private fun alignedSeamIndex(poly: List<Vec2>): Int {
        val bounds = polygonBounds(poly)
        val anchor = Vec2(bounds.centerX, bounds.maxY)
        var bestIdx = 0
        var bestScore = Double.POSITIVE_INFINITY
        for (i in poly.indices) {
            val prev = poly[(i + poly.size - 1) % poly.size]
            val curr = poly[i]
            val next = poly[(i + 1) % poly.size]
            val e1 = (curr - prev).normalized()
            val e2 = (next - curr).normalized()
            val turnSharpness = (1.0 - e1.dot(e2)).coerceIn(0.0, 2.0)
            // Prefer sharper rear corners so seams stay aligned and visually hidden.
            val score = curr.distanceTo(anchor) - turnSharpness * CORNER_SHARPNESS_WEIGHT
            if (score < bestScore) {
                bestScore = score
                bestIdx = i
            }
        }
        return bestIdx
    }

    private fun interiorProbePoint(poly: List<Vec2>): Vec2 {
        val ccw = ensureWinding(poly, ccw = true)
        for (i in ccw.indices) {
            val a = ccw[i]
            val b = ccw[(i + 1) % ccw.size]
            val ab = b - a
            val len = ab.length
            if (len < NEAR_DUP_EPSILON_MM) {
                continue
            }
            val mid = (a + b) * 0.5
            val leftN = Vec2(-ab.y / len, ab.x / len)
            val candidate = mid + leftN * minOf(0.01, len * 0.1)
            if (pointInPolygon(candidate, ccw)) {
                return candidate
            }
        }
        return poly[0]
    }

    private data class ContourEntry(val index: Int, val points: List<Vec2>, val absArea: Double, val bounds: Rect2D)
}
