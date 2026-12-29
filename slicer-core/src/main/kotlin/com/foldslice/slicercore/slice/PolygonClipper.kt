package com.foldslice.slicercore.slice

import com.foldslice.slicercore.model.Vec2
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

private const val PARAM_EPS: Double = 1e-9
private const val MERGE_EPS: Double = 1e-6
private const val UNION_EPS: Double = 1e-7
private const val BOUNDS_INTERSECT_PAD_MM: Double = 1e-4
private const val MIN_SPACING_EPS_MM: Double = 1e-6
private const val MIN_CLIP_SEG_MM: Double = 1e-3
private const val PARALLEL_CROSS_EPS: Double = 1e-12
private const val CHAIN_STITCH_GAP_MM: Double = 0.02
private const val DEG_TO_RAD: Double = PI / 180.0

data class Interval1D(
    val start: Double,
    val end: Double,
)

object PolygonClipper {
    fun generateParallelScanlines(
        bounds: Rect2D,
        angleDeg: Double,
        spacingMm: Double,
        phaseOffsetMm: Double = 0.0,
    ): List<Segment2D> {
        if (spacingMm <= MIN_SPACING_EPS_MM || bounds.width <= 0.0 || bounds.height <= 0.0) {
            return emptyList()
        }
        val rad = angleDeg * DEG_TO_RAD
        val ux = cos(rad)
        val uy = sin(rad)
        val vx = -uy
        val vy = ux

        val corners =
            arrayOf(
                Vec2(bounds.minX, bounds.minY),
                Vec2(bounds.maxX, bounds.minY),
                Vec2(bounds.maxX, bounds.maxY),
                Vec2(bounds.minX, bounds.maxY),
            )
        var minU = Double.POSITIVE_INFINITY
        var maxU = Double.NEGATIVE_INFINITY
        var minV = Double.POSITIVE_INFINITY
        var maxV = Double.NEGATIVE_INFINITY
        for (c in corners) {
            val u = c.x * ux + c.y * uy
            val v = c.x * vx + c.y * vy
            if (u < minU) minU = u
            if (u > maxU) maxU = u
            if (v < minV) minV = v
            if (v > maxV) maxV = v
        }

        val pad = spacingMm * 0.5
        val uStart = minU - pad
        val uEnd = maxU + pad
        val normalizedPhase = ((phaseOffsetMm % spacingMm) + spacingMm) % spacingMm
        val firstIndex = floor((minV - normalizedPhase) / spacingMm).toLong()
        var v = normalizedPhase + firstIndex * spacingMm
        if (v < minV - pad) {
            v += spacingMm
        }

        val lines = mutableListOf<Segment2D>()
        while (v <= maxV + pad) {
            val a = Vec2(uStart * ux + v * vx, uStart * uy + v * vy)
            val b = Vec2(uEnd * ux + v * vx, uEnd * uy + v * vy)
            lines += Segment2D(a, b)
            v += spacingMm
        }
        return lines
    }

    /**
     * Computes sorted, disjoint parametric intervals `[t0, t1]` within `[0, 1]` where segment [a]->[b]
     * lies strictly inside [region] (inside outer and outside all holes).
     */
    fun segmentInsideIntervals(
        a: Vec2,
        b: Vec2,
        region: PolygonRegion2D,
    ): List<Interval1D> {
        val segBounds = Rect2D(minOf(a.x, b.x), minOf(a.y, b.y), maxOf(a.x, b.x), maxOf(a.y, b.y))
        if (!segBounds.intersects(region.bounds, BOUNDS_INTERSECT_PAD_MM)) {
            return emptyList()
        }
        val params = mutableListOf(0.0, 1.0)
        collectPolygonIntersections(a, b, region.outer, params)
        for (hole in region.holes) {
            collectPolygonIntersections(a, b, hole, params)
        }
        params.sort()
        val unique = ArrayList<Double>(params.size)
        for (t in params) {
            if (unique.isEmpty() || t - unique.last() > PARAM_EPS) {
                unique += t
            }
        }
        val merged = mutableListOf<Interval1D>()
        val ab = b - a
        val len = ab.length
        for (i in 0 until unique.size - 1) {
            val t0 = unique[i]
            val t1 = unique[i + 1]
            if ((t1 - t0) * len < MIN_CLIP_SEG_MM) {
                continue
            }
            val mid = a + ab * ((t0 + t1) * 0.5)
            if (Polygon2D.pointInRegion(mid, region)) {
                val prev = merged.lastOrNull()
                if (prev != null && abs(prev.end - t0) <= MERGE_EPS) {
                    merged[merged.lastIndex] = prev.copy(end = t1)
                } else {
                    merged += Interval1D(t0, t1)
                }
            }
        }
        return merged
    }

    fun unionIntervals(intervals: List<Interval1D>): List<Interval1D> {
        if (intervals.isEmpty()) {
            return emptyList()
        }
        val sorted = intervals.sortedBy { it.start }
        val result = ArrayList<Interval1D>(sorted.size)
        var cur = sorted[0]
        for (i in 1 until sorted.size) {
            val next = sorted[i]
            if (next.start <= cur.end + UNION_EPS) {
                cur = Interval1D(cur.start, maxOf(cur.end, next.end))
            } else {
                result += cur
                cur = next
            }
        }
        result += cur
        return result
    }

    fun intersectIntervals(
        a: List<Interval1D>,
        b: List<Interval1D>,
    ): List<Interval1D> {
        if (a.isEmpty() || b.isEmpty()) {
            return emptyList()
        }
        val result = mutableListOf<Interval1D>()
        var i = 0
        var j = 0
        while (i < a.size && j < b.size) {
            val start = maxOf(a[i].start, b[j].start)
            val end = minOf(a[i].end, b[j].end)
            if (end - start > PARAM_EPS) {
                result += Interval1D(start, end)
            }
            if (a[i].end < b[j].end) {
                i += 1
            } else {
                j += 1
            }
        }
        return result
    }

    fun subtractIntervals(
        base: List<Interval1D>,
        subtract: List<Interval1D>,
    ): List<Interval1D> {
        if (base.isEmpty() || subtract.isEmpty()) {
            return base
        }
        val result = mutableListOf<Interval1D>()
        for (b in base) {
            var curStart = b.start
            var idx = 0
            while (idx < subtract.size && curStart < b.end - PARAM_EPS) {
                val s = subtract[idx]
                if (s.start >= b.end - PARAM_EPS) {
                    idx = subtract.size
                } else {
                    if (s.end > curStart + PARAM_EPS) {
                        if (s.start > curStart + PARAM_EPS) {
                            result += Interval1D(curStart, s.start)
                        }
                        curStart = maxOf(curStart, s.end)
                    }
                    idx += 1
                }
            }
            if (curStart < b.end - PARAM_EPS) {
                result += Interval1D(curStart, b.end)
            }
        }
        return result
    }

    fun clipLineSegmentsToRegions(
        segments: List<Segment2D>,
        regions: List<PolygonRegion2D>,
    ): List<Segment2D> {
        val result = mutableListOf<Segment2D>()
        for (seg in segments) {
            val allIntervals = mutableListOf<Interval1D>()
            for (region in regions) {
                allIntervals += segmentInsideIntervals(seg.a, seg.b, region)
            }
            val merged = unionIntervals(allIntervals)
            val ab = seg.b - seg.a
            val len = ab.length
            for (iv in merged) {
                if ((iv.end - iv.start) * len >= MIN_CLIP_SEG_MM) {
                    result += Segment2D(seg.a + ab * iv.start, seg.a + ab * iv.end)
                }
            }
        }
        return result
    }

    fun clipLineSegmentsOutsideRegions(
        segments: List<Segment2D>,
        exclusions: List<PolygonRegion2D>,
    ): List<Segment2D> {
        val result = mutableListOf<Segment2D>()
        for (seg in segments) {
            val insideAll = mutableListOf<Interval1D>()
            for (region in exclusions) {
                insideAll += segmentInsideIntervals(seg.a, seg.b, region)
            }
            val kept = subtractIntervals(listOf(Interval1D(0.0, 1.0)), unionIntervals(insideAll))
            val ab = seg.b - seg.a
            val len = ab.length
            for (iv in kept) {
                if ((iv.end - iv.start) * len >= MIN_CLIP_SEG_MM) {
                    result += Segment2D(seg.a + ab * iv.start, seg.a + ab * iv.end)
                }
            }
        }
        return result
    }

    fun clipPolylineToRegions(
        polyline: List<Vec2>,
        regions: List<PolygonRegion2D>,
    ): List<List<Vec2>> {
        if (polyline.size < 2 || regions.isEmpty()) {
            return emptyList()
        }
        val chains = mutableListOf<MutableList<Vec2>>()
        var currentChain: MutableList<Vec2>? = null

        for (i in 0 until polyline.size - 1) {
            val a = polyline[i]
            val b = polyline[i + 1]
            val ab = b - a
            val len = ab.length
            if (len >= MIN_CLIP_SEG_MM) {
                val allIntervals = mutableListOf<Interval1D>()
                for (region in regions) {
                    allIntervals += segmentInsideIntervals(a, b, region)
                }
                val merged = unionIntervals(allIntervals).filter { (it.end - it.start) * len >= MIN_CLIP_SEG_MM }
                if (merged.isEmpty()) {
                    currentChain = null
                } else {
                    for (iv in merged) {
                        val p0 = a + ab * iv.start
                        val p1 = a + ab * iv.end
                        val active = currentChain
                        if (active != null && active.last().distanceTo(p0) <= CHAIN_STITCH_GAP_MM) {
                            active += p1
                        } else {
                            val fresh = mutableListOf(p0, p1)
                            chains += fresh
                            currentChain = fresh
                        }
                        if (iv.end < 1.0 - MERGE_EPS) {
                            currentChain = null
                        }
                    }
                }
            }
        }
        return chains.filter { it.size >= 2 }
    }

    private fun collectPolygonIntersections(
        a: Vec2,
        b: Vec2,
        poly: List<Vec2>,
        paramsOut: MutableList<Double>,
    ) {
        val r = b - a
        for (i in poly.indices) {
            val c = poly[i]
            val d = poly[(i + 1) % poly.size]
            val s = d - c
            val denom = r.cross(s)
            if (abs(denom) <= PARALLEL_CROSS_EPS) {
                continue
            }
            val diff = c - a
            val t = diff.cross(s) / denom
            val u = diff.cross(r) / denom
            val tInRange = t >= -PARAM_EPS && t <= 1.0 + PARAM_EPS
            val uInRange = u >= -PARAM_EPS && u <= 1.0 + PARAM_EPS
            if (tInRange && uInRange) {
                paramsOut += t.coerceIn(0.0, 1.0)
            }
        }
    }
}
