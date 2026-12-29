package com.foldslice.slicercore.slice

import com.foldslice.slicercore.model.Vec2
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

private const val INT_SCALE: Double = 100_000.0
private const val INV_INT_SCALE: Double = 1.0 / INT_SCALE
private const val MIN_AREA_MM2: Double = 0.015
private const val MIN_SEG_LEN_MM: Double = 1e-4
private const val CROSS_EPS: Double = 1e-12
private const val T_EPS: Double = 1e-9
private const val ARC_MAX_STEP_RAD: Double = PI / 12.0
private const val MAX_ARC_SEGMENTS: Int = 16
private const val STRAIGHT_DIST_TOL_MM: Double = 0.0025
private const val STRAIGHT_DIST_REL_TOL: Double = 0.001
private const val ARC_DIST_REL_TOL: Double = 0.025
private const val SIDE_PROBE_EPS_MM: Double = 0.0015
private const val MIN_PROBE_EPS_MM: Double = 1e-4
private const val BOOL_PROBE_MM: Double = 0.001
private const val MIN_SPLIT_PARAM_DELTA: Double = 1e-8
private const val MAX_SPATIAL_GRID_DIM: Int = 64
private const val COLLINEAR_TOL_MM: Double = 1e-5
private const val MITER_DET_EPS: Double = 1e-10
private const val LOW_32_MASK: Long = 0xFFFF_FFFFL
private const val LOOP_MAX_STEPS_FACTOR: Int = 2
private const val EXPANSION_PROBE_SLACK_MM: Double = 0.05
private const val MIN_ARC_SWEEP_RAD: Double = 1e-4

/**
 * Pure-Kotlin integer-scaled (`SCALE = 100_000.0`, 0.00001 mm resolution) polygon offset and
 * boolean union/difference solver based on exact miter/arc offsetting, sweep-line segment
 * intersection splitting, signed-distance/winding arrangement filtering, and leftmost-turn
 * loop extraction.
 */
object IntegerPolygonClipper {
    const val SCALE: Double = INT_SCALE

    fun offsetPolygonExact(poly: List<Vec2>, deltaMm: Double, isOuterCcw: Boolean, miterLimit: Double = 2.5): List<List<Vec2>> {
        val cleaned = Polygon2D.removeNearDuplicates(poly)
        if (cleaned.size < 3 || abs(Polygon2D.signedArea(cleaned)) < MIN_AREA_MM2) {
            return emptyList()
        }
        val oriented = Polygon2D.ensureWinding(cleaned, ccw = isOuterCcw)
        val region =
            if (isOuterCcw) {
                PolygonRegion2D(outer = oriented)
            } else {
                // Treat hole boundary in isolation by wrapping it in an expanded outer frame
                val rawSegs = buildLoopRawSegments(oriented, deltaMm, miterLimit)
                val atomic = splitAndDeduplicate(rawSegs)
                val edgeIndex = EdgeDistanceIndex(listOf(oriented))
                val kept =
                    atomic.filter { seg ->
                        keepHoleOffsetSegment(seg, oriented, edgeIndex, deltaMm)
                    }
                val loops = extractLoops(kept)
                return loops
                    .filter { it.size >= 3 && abs(Polygon2D.signedArea(it)) >= MIN_AREA_MM2 }
                    .map { Polygon2D.ensureWinding(it, ccw = false) }
            }
        return offsetRegionExact(region, deltaMm, miterLimit).map { it.outer }
    }

    fun offsetRegionExact(region: PolygonRegion2D, deltaMm: Double, miterLimit: Double = 2.5): List<PolygonRegion2D> {
        val ccwOuter = Polygon2D.ensureWinding(Polygon2D.removeNearDuplicates(region.outer), ccw = true)
        if (ccwOuter.size < 3 || abs(Polygon2D.signedArea(ccwOuter)) < MIN_AREA_MM2) {
            return emptyList()
        }
        val cwHoles =
            region.holes
                .map { Polygon2D.ensureWinding(Polygon2D.removeNearDuplicates(it), ccw = false) }
                .filter { it.size >= 3 && abs(Polygon2D.signedArea(it)) >= MIN_AREA_MM2 }
        val normalized = PolygonRegion2D(outer = ccwOuter, holes = cwHoles)

        val rawSegs = mutableListOf<RawSeg>()
        rawSegs += buildLoopRawSegments(ccwOuter, deltaMm, miterLimit)
        for (hole in cwHoles) {
            rawSegs += buildLoopRawSegments(hole, deltaMm, miterLimit)
        }
        if (rawSegs.isEmpty()) {
            return emptyList()
        }

        val atomic = splitAndDeduplicate(rawSegs)
        if (atomic.isEmpty()) {
            return emptyList()
        }

        val allLoops = ArrayList<List<Vec2>>(1 + cwHoles.size)
        allLoops += ccwOuter
        allLoops += cwHoles
        val edgeIndex = EdgeDistanceIndex(allLoops)
        val kept = atomic.filter { seg -> keepRegionOffsetSegment(seg, normalized, edgeIndex, deltaMm) }
        if (kept.isEmpty()) {
            return emptyList()
        }

        val extracted = extractLoops(kept)
        val validContours =
            extracted
                .map { Polygon2D.removeNearDuplicates(it, epsMm = 5e-4) }
                .filter { it.size >= 3 && abs(Polygon2D.signedArea(it)) >= MIN_AREA_MM2 }
        if (validContours.isEmpty()) {
            return emptyList()
        }

        val regions = assembleDirectedRegions(validContours)
        return regions.filter { candidate ->
            val probe = findInteriorProbe(candidate)
            if (probe == null) {
                false
            } else {
                val sd = signedDistanceFast(probe, normalized, edgeIndex)
                if (deltaMm < 0.0) {
                    sd <= deltaMm * 0.5
                } else {
                    sd <= deltaMm + maxOf(EXPANSION_PROBE_SLACK_MM, deltaMm * 0.25)
                }
            }
        }
    }

    private fun assembleDirectedRegions(directedLoops: List<List<Vec2>>): List<PolygonRegion2D> {
        val outers = directedLoops.filter { Polygon2D.signedArea(it) > 0.0 }
        val holes = directedLoops.filter { Polygon2D.signedArea(it) < 0.0 }
        if (outers.isEmpty()) {
            return emptyList()
        }
        val outerEntries =
            outers.map { poly ->
                DirectedOuterEntry(poly, abs(Polygon2D.signedArea(poly)), Polygon2D.polygonBounds(poly), mutableListOf())
            }
        for (hole in holes) {
            val holeArea = abs(Polygon2D.signedArea(hole))
            val probe = findLoopInteriorProbe(hole)
            val parent =
                outerEntries
                    .filter { it.absArea > holeArea && it.bounds.contains(probe) && Polygon2D.pointInPolygon(probe, it.outer) }
                    .minByOrNull { it.absArea }
            if (parent != null) {
                parent.holes += Polygon2D.ensureWinding(hole, ccw = false)
            }
        }
        return outerEntries.map { PolygonRegion2D(outer = it.outer, holes = it.holes) }
    }

    private fun findLoopInteriorProbe(poly: List<Vec2>): Vec2 {
        val oriented = Polygon2D.ensureWinding(poly, ccw = true)
        for (i in oriented.indices) {
            val a = oriented[i]
            val b = oriented[(i + 1) % oriented.size]
            val ab = b - a
            val len = ab.length
            if (len >= MIN_SEG_LEN_MM) {
                val mid = (a + b) * 0.5
                val leftN = Vec2(-ab.y / len, ab.x / len)
                val probe = mid + leftN * minOf(0.01, len * 0.1)
                if (Polygon2D.pointInPolygon(probe, oriented)) {
                    return probe
                }
            }
        }
        return poly[0]
    }

    private data class DirectedOuterEntry(
        val outer: List<Vec2>,
        val absArea: Double,
        val bounds: Rect2D,
        val holes: MutableList<List<Vec2>>,
    )

    fun unionRegions(a: List<PolygonRegion2D>, b: List<PolygonRegion2D>): List<PolygonRegion2D> {
        if (a.isEmpty()) return b
        if (b.isEmpty()) return a
        return booleanRegions(a, b, isDifference = false)
    }

    fun differenceRegions(subject: List<PolygonRegion2D>, clip: List<PolygonRegion2D>): List<PolygonRegion2D> {
        if (subject.isEmpty()) return emptyList()
        if (clip.isEmpty()) return subject
        return booleanRegions(subject, clip, isDifference = true)
    }

    private fun booleanRegions(subject: List<PolygonRegion2D>, clip: List<PolygonRegion2D>, isDifference: Boolean): List<PolygonRegion2D> {
        val rawSegs = mutableListOf<RawSeg>()
        appendRegionEdges(subject, flipWinding = false, rawSegs)
        appendRegionEdges(clip, flipWinding = isDifference, rawSegs)
        if (rawSegs.isEmpty()) {
            return emptyList()
        }

        val atomic = splitAndDeduplicate(rawSegs, cancelOpposites = true)
        val kept =
            atomic.filter { seg ->
                val a = seg.a.toVec2()
                val b = seg.b.toVec2()
                val ab = b - a
                val len = ab.length
                if (len < MIN_SEG_LEN_MM) {
                    false
                } else {
                    val mid = (a + b) * 0.5
                    val leftN = Vec2(-ab.y / len, ab.x / len)
                    val probeDist = minOf(BOOL_PROBE_MM, len * 0.25).coerceAtLeast(MIN_PROBE_EPS_MM)
                    val leftIn = isPointInBooleanResult(mid + leftN * probeDist, subject, clip, isDifference)
                    val rightIn = isPointInBooleanResult(mid - leftN * probeDist, subject, clip, isDifference)
                    leftIn && !rightIn
                }
            }
        if (kept.isEmpty()) {
            return emptyList()
        }

        val contours =
            extractLoops(kept)
                .map { Polygon2D.removeNearDuplicates(it, epsMm = 5e-4) }
                .filter { it.size >= 3 && abs(Polygon2D.signedArea(it)) >= MIN_AREA_MM2 }
        return Polygon2D.buildRegionsFromContours(contours)
    }

    private fun appendRegionEdges(regions: List<PolygonRegion2D>, flipWinding: Boolean, out: MutableList<RawSeg>) {
        for (region in regions) {
            val outer = Polygon2D.ensureWinding(Polygon2D.removeNearDuplicates(region.outer), ccw = !flipWinding)
            appendLoopEdges(outer, out)
            for (hole in region.holes) {
                val orientedHole = Polygon2D.ensureWinding(Polygon2D.removeNearDuplicates(hole), ccw = flipWinding)
                appendLoopEdges(orientedHole, out)
            }
        }
    }

    private fun appendLoopEdges(loop: List<Vec2>, out: MutableList<RawSeg>) {
        if (loop.size < 3) return
        for (i in loop.indices) {
            val pa = IPt.fromVec2(loop[i])
            val pb = IPt.fromVec2(loop[(i + 1) % loop.size])
            if (pa != pb) {
                out += RawSeg(pa, pb, isArcCap = false)
            }
        }
    }

    private fun isPointInBooleanResult(
        p: Vec2,
        subject: List<PolygonRegion2D>,
        clip: List<PolygonRegion2D>,
        isDifference: Boolean,
    ): Boolean {
        val inA = subject.any { Polygon2D.pointInRegion(p, it) }
        val inB = clip.any { Polygon2D.pointInRegion(p, it) }
        return if (isDifference) inA && !inB else inA || inB
    }

    private fun buildLoopRawSegments(poly: List<Vec2>, deltaMm: Double, miterLimit: Double): List<RawSeg> {
        val activeEdges = buildInitialShiftedEdges(poly, deltaMm)
        if (activeEdges.size < 3) {
            return emptyList()
        }
        val caps = mutableListOf<RawSeg>()
        val radius = abs(deltaMm)
        val maxMiterDist = radius * miterLimit

        var changed = true
        while (changed && activeEdges.size >= 3) {
            changed = false
            caps.clear()
            val count = activeEdges.size
            val starts = Array(count) { activeEdges[it].shiftedA }
            val ends = Array(count) { activeEdges[it].shiftedB }
            val cornerBridge = arrayOfNulls<Pair<Vec2, Vec2>>(count)

            for (i in 0 until count) {
                val prevIdx = (i + count - 1) % count
                val ePrev = activeEdges[prevIdx]
                val eCurr = activeEdges[i]
                val v = eCurr.origStart
                val dPrev = ePrev.dir
                val dCurr = eCurr.dir
                val cross = dPrev.cross(dCurr)
                val isConvexExpand = (deltaMm > 0.0 && cross > 0.0) || (deltaMm < 0.0 && cross < 0.0)
                val pPrev = ePrev.shiftedB
                val pCurr = eCurr.shiftedA

                if (abs(cross) <= MITER_DET_EPS) {
                    if (dPrev.dot(dCurr) < 0.0 && isConvexExpand) {
                        appendArcCap(v, pPrev, pCurr, radius, deltaMm > 0.0, caps)
                    } else if (pPrev.distanceTo(pCurr) > MIN_SEG_LEN_MM) {
                        cornerBridge[i] = pPrev to pCurr
                    }
                } else {
                    val t = (pCurr - pPrev).cross(dCurr) / cross
                    val miter = pPrev + dPrev * t
                    val miterOk = miter.isFinite && miter.distanceTo(v) <= maxMiterDist
                    if (isConvexExpand) {
                        if (miterOk) {
                            ends[prevIdx] = miter
                            starts[i] = miter
                        } else {
                            appendArcCap(v, pPrev, pCurr, radius, ccw = deltaMm > 0.0, caps)
                        }
                    } else {
                        val maxConcaveDist = maxOf(radius * 4.0, ePrev.origLen + eCurr.origLen)
                        if (miter.isFinite && miter.distanceTo(v) <= maxConcaveDist) {
                            ends[prevIdx] = miter
                            starts[i] = miter
                        } else if (pPrev.distanceTo(pCurr) > MIN_SEG_LEN_MM) {
                            cornerBridge[i] = pPrev to pCurr
                        }
                    }
                }
            }

            val nextEdges = ArrayList<ShiftedEdge>(count)
            for (i in 0 until count) {
                val e = activeEdges[i]
                if ((ends[i] - starts[i]).dot(e.dir) > 0.0) {
                    nextEdges += e.copy(trimStart = starts[i], trimEnd = ends[i])
                } else {
                    changed = true
                }
            }

            if (changed) {
                activeEdges.clear()
                activeEdges += nextEdges
            } else {
                return emitActiveRingSegments(nextEdges, cornerBridge, caps)
            }
        }
        return emptyList()
    }

    private fun buildInitialShiftedEdges(poly: List<Vec2>, deltaMm: Double): MutableList<ShiftedEdge> {
        val list = mutableListOf<ShiftedEdge>()
        val n = poly.size
        for (i in 0 until n) {
            val a = poly[i]
            val b = poly[(i + 1) % n]
            val d = b - a
            val len = d.length
            if (len >= MIN_SEG_LEN_MM) {
                val t = d / len
                val norm = Vec2(t.y, -t.x)
                val sa = a + norm * deltaMm
                val sb = b + norm * deltaMm
                list += ShiftedEdge(origStart = a, dir = t, origLen = len, shiftedA = sa, shiftedB = sb, trimStart = sa, trimEnd = sb)
            }
        }
        return list
    }

    private fun emitActiveRingSegments(
        edges: List<ShiftedEdge>,
        cornerBridge: Array<Pair<Vec2, Vec2>?>,
        caps: List<RawSeg>,
    ): List<RawSeg> {
        val out = ArrayList<RawSeg>(edges.size + caps.size)
        for (i in edges.indices) {
            val bridge = cornerBridge[i]
            if (bridge != null) {
                val bp0 = IPt.fromVec2(bridge.first)
                val bp1 = IPt.fromVec2(bridge.second)
                if (bp0 != bp1) {
                    out += RawSeg(bp0, bp1, isArcCap = false)
                }
            }
            val e = edges[i]
            val pa = IPt.fromVec2(e.trimStart)
            val pb = IPt.fromVec2(e.trimEnd)
            if (pa != pb) {
                out += RawSeg(pa, pb, isArcCap = false)
            }
        }
        out += caps
        return out
    }

    private data class ShiftedEdge(
        val origStart: Vec2,
        val dir: Vec2,
        val origLen: Double,
        val shiftedA: Vec2,
        val shiftedB: Vec2,
        val trimStart: Vec2,
        val trimEnd: Vec2,
    )

    private fun appendArcCap(center: Vec2, start: Vec2, end: Vec2, radius: Double, ccw: Boolean, out: MutableList<RawSeg>) {
        val a0 = atan2(start.y - center.y, start.x - center.x)
        val a1 = atan2(end.y - center.y, end.x - center.x)
        var sweep = a1 - a0
        if (ccw) {
            while (sweep < 0.0) sweep += 2.0 * PI
        } else {
            while (sweep > 0.0) sweep -= 2.0 * PI
        }
        val absSweep = abs(sweep)
        if (absSweep < MIN_ARC_SWEEP_RAD) return
        val steps = ceil(absSweep / ARC_MAX_STEP_RAD).toInt().coerceIn(1, MAX_ARC_SEGMENTS)
        var prev = IPt.fromVec2(start)
        for (s in 1..steps) {
            val pt =
                if (s == steps) {
                    IPt.fromVec2(end)
                } else {
                    val ang = a0 + sweep * (s.toDouble() / steps.toDouble())
                    IPt.fromVec2(Vec2(center.x + radius * cos(ang), center.y + radius * sin(ang)))
                }
            if (pt != prev) {
                out += RawSeg(prev, pt, isArcCap = true)
                prev = pt
            }
        }
    }

    private fun splitAndDeduplicate(rawSegs: List<RawSeg>, cancelOpposites: Boolean = false): List<RawSeg> {
        val n = rawSegs.size
        if (n == 0) return emptyList()

        val sorted =
            rawSegs
                .filter { it.a != it.b }
                .sortedBy { minOf(it.a.x, it.b.x) }
        val m = sorted.size
        val splitPoints = Array(m) { mutableListOf(0.0, 1.0) }

        for (i in 0 until m) {
            val si = sorted[i]
            val iMinX = minOf(si.a.x, si.b.x)
            val iMaxX = maxOf(si.a.x, si.b.x)
            val iMinY = minOf(si.a.y, si.b.y)
            val iMaxY = maxOf(si.a.y, si.b.y)
            for (j in i + 1 until m) {
                val sj = sorted[j]
                val jMinX = minOf(sj.a.x, sj.b.x)
                if (jMinX > iMaxX + 2L) {
                    break
                }
                val jMaxX = maxOf(sj.a.x, sj.b.x)
                val jMinY = minOf(sj.a.y, sj.b.y)
                val jMaxY = maxOf(sj.a.y, sj.b.y)
                val overlap = jMaxX >= iMinX - 2L && jMaxY >= iMinY - 2L && iMaxY >= jMinY - 2L
                if (overlap) {
                    recordSegmentIntersections(si, sj, splitPoints[i], splitPoints[j])
                }
            }
        }

        val edgeCounts = linkedMapOf<EdgeKey, EdgeMeta>()
        for (i in 0 until m) {
            val seg = sorted[i]
            val params = splitPoints[i]
            params.sort()
            var prevPt = seg.a
            var prevT = -1.0
            for (t in params) {
                if (t - prevT < MIN_SPLIT_PARAM_DELTA) {
                    continue
                }
                prevT = t
                val pt =
                    when {
                        t <= T_EPS -> seg.a
                        t >= 1.0 - T_EPS -> seg.b
                        else -> IPt.lerp(seg.a, seg.b, t)
                    }
                if (pt != prevPt) {
                    val fwd = EdgeKey(prevPt, pt)
                    val rev = EdgeKey(pt, prevPt)
                    if (cancelOpposites && edgeCounts.containsKey(rev)) {
                        edgeCounts.remove(rev)
                    } else {
                        val existing = edgeCounts[fwd]
                        if (existing == null) {
                            edgeCounts[fwd] = EdgeMeta(isArcCap = seg.isArcCap)
                        } else if (!seg.isArcCap) {
                            edgeCounts[fwd] = EdgeMeta(isArcCap = false)
                        }
                    }
                    prevPt = pt
                }
            }
        }

        return edgeCounts.entries.map { (key, meta) -> RawSeg(key.a, key.b, meta.isArcCap) }
    }

    private fun recordSegmentIntersections(si: RawSeg, sj: RawSeg, outI: MutableList<Double>, outJ: MutableList<Double>) {
        val ax = (si.b.x - si.a.x).toDouble()
        val ay = (si.b.y - si.a.y).toDouble()
        val bx = (sj.b.x - sj.a.x).toDouble()
        val by = (sj.b.y - sj.a.y).toDouble()
        val denom = crossSign128(si.b.x - si.a.x, si.b.y - si.a.y, sj.b.x - sj.a.x, sj.b.y - sj.a.y)
        val dx = (sj.a.x - si.a.x).toDouble()
        val dy = (sj.a.y - si.a.y).toDouble()
        val denomD = ax * by - ay * bx

        if (denom == 0 || abs(denomD) <= CROSS_EPS) {
            // Check collinear overlap
            val segLenI = sqrt(ax * ax + ay * ay)
            if (segLenI <= 0.0) return
            val perpDistMm = abs((dx * ay - dy * ax) / segLenI) * INV_INT_SCALE
            if (perpDistMm <= COLLINEAR_TOL_MM) {
                val invLenSqI = 1.0 / (ax * ax + ay * ay)
                val t0 = ((sj.a.x - si.a.x) * ax + (sj.a.y - si.a.y) * ay) * invLenSqI
                val t1 = ((sj.b.x - si.a.x) * ax + (sj.b.y - si.a.y) * ay) * invLenSqI
                if (t0 > T_EPS && t0 < 1.0 - T_EPS) outI += t0
                if (t1 > T_EPS && t1 < 1.0 - T_EPS) outI += t1

                val lenSqJ = bx * bx + by * by
                if (lenSqJ > 0.0) {
                    val invLenSqJ = 1.0 / lenSqJ
                    val u0 = ((si.a.x - sj.a.x) * bx + (si.a.y - sj.a.y) * by) * invLenSqJ
                    val u1 = ((si.b.x - sj.a.x) * bx + (si.b.y - sj.a.y) * by) * invLenSqJ
                    if (u0 > T_EPS && u0 < 1.0 - T_EPS) outJ += u0
                    if (u1 > T_EPS && u1 < 1.0 - T_EPS) outJ += u1
                }
            }
            return
        }

        val t = (dx * by - dy * bx) / denomD
        val u = (dx * ay - dy * ax) / denomD
        val tInRange = t >= -T_EPS && t <= 1.0 + T_EPS
        val uInRange = u >= -T_EPS && u <= 1.0 + T_EPS
        if (tInRange && uInRange) {
            val ct = t.coerceIn(0.0, 1.0)
            val cu = u.coerceIn(0.0, 1.0)
            if (ct > T_EPS && ct < 1.0 - T_EPS) outI += ct
            if (cu > T_EPS && cu < 1.0 - T_EPS) outJ += cu
        }
    }

    private fun keepRegionOffsetSegment(seg: RawSeg, region: PolygonRegion2D, edgeIndex: EdgeDistanceIndex, deltaMm: Double): Boolean {
        val a = seg.a.toVec2()
        val b = seg.b.toVec2()
        val ab = b - a
        val len = ab.length
        if (len < MIN_SEG_LEN_MM) {
            return false
        }
        val mid = (a + b) * 0.5
        val sd = signedDistanceFast(mid, region, edgeIndex)
        val tol =
            if (seg.isArcCap) {
                maxOf(STRAIGHT_DIST_TOL_MM, abs(deltaMm) * ARC_DIST_REL_TOL)
            } else {
                maxOf(STRAIGHT_DIST_TOL_MM, abs(deltaMm) * STRAIGHT_DIST_REL_TOL)
            }
        val distOk =
            if (deltaMm < 0.0) {
                sd <= deltaMm + tol
            } else {
                sd >= deltaMm - tol
            }
        if (!distOk) {
            return false
        }
        val leftN = Vec2(-ab.y / len, ab.x / len)
        val probe = minOf(SIDE_PROBE_EPS_MM, len * 0.25).coerceAtLeast(MIN_PROBE_EPS_MM)
        val sdLeft = signedDistanceFast(mid + leftN * probe, region, edgeIndex)
        val sdRight = signedDistanceFast(mid - leftN * probe, region, edgeIndex)
        return sdLeft < sdRight
    }

    private fun keepHoleOffsetSegment(seg: RawSeg, holeCw: List<Vec2>, edgeIndex: EdgeDistanceIndex, deltaMm: Double): Boolean {
        val a = seg.a.toVec2()
        val b = seg.b.toVec2()
        val ab = b - a
        val len = ab.length
        if (len < MIN_SEG_LEN_MM) {
            return false
        }
        val mid = (a + b) * 0.5
        val dist = edgeIndex.distanceToBoundary(mid)
        val insideHole = Polygon2D.pointInPolygon(mid, holeCw)
        // Hole convention: outside hole is solid (sd < 0), inside hole is void (sd > 0).
        val sd = if (insideHole) dist else -dist
        val tol =
            if (seg.isArcCap) {
                maxOf(STRAIGHT_DIST_TOL_MM, abs(deltaMm) * ARC_DIST_REL_TOL)
            } else {
                maxOf(STRAIGHT_DIST_TOL_MM, abs(deltaMm) * STRAIGHT_DIST_REL_TOL)
            }
        val distOk =
            if (deltaMm < 0.0) {
                sd <= deltaMm + tol
            } else {
                sd >= deltaMm - tol
            }
        if (!distOk) {
            return false
        }
        val leftN = Vec2(-ab.y / len, ab.x / len)
        val probe = minOf(SIDE_PROBE_EPS_MM, len * 0.25).coerceAtLeast(MIN_PROBE_EPS_MM)
        val pL = mid + leftN * probe
        val pR = mid - leftN * probe
        val sdL = if (Polygon2D.pointInPolygon(pL, holeCw)) edgeIndex.distanceToBoundary(pL) else -edgeIndex.distanceToBoundary(pL)
        val sdR = if (Polygon2D.pointInPolygon(pR, holeCw)) edgeIndex.distanceToBoundary(pR) else -edgeIndex.distanceToBoundary(pR)
        return sdL < sdR
    }

    private fun signedDistanceFast(p: Vec2, region: PolygonRegion2D, edgeIndex: EdgeDistanceIndex): Double {
        val dist = edgeIndex.distanceToBoundary(p)
        return if (Polygon2D.pointInRegion(p, region)) -dist else dist
    }

    private fun extractLoops(segments: List<RawSeg>): List<List<Vec2>> {
        val outgoing = mutableMapOf<IPt, MutableList<Int>>()
        for (i in segments.indices) {
            outgoing.getOrPut(segments[i].a) { mutableListOf() } += i
        }
        val used = BooleanArray(segments.size)
        val loops = mutableListOf<List<Vec2>>()
        val maxSteps = segments.size * LOOP_MAX_STEPS_FACTOR + 4

        for (startIdx in segments.indices) {
            if (used[startIdx]) continue
            used[startIdx] = true
            val first = segments[startIdx]
            val loopPts = mutableListOf(first.a.toVec2(), first.b.toVec2())
            var prevPt = first.a
            var curPt = first.b
            var closed = false
            var steps = 0
            var running = true

            while (running && steps < maxSteps) {
                steps += 1
                if (curPt == first.a) {
                    closed = true
                    running = false
                } else {
                    val candidates = outgoing[curPt]?.filter { !used[it] }.orEmpty()
                    if (candidates.isEmpty()) {
                        running = false
                    } else {
                        val nextIdx =
                            if (candidates.size == 1) {
                                candidates[0]
                            } else {
                                pickLeftmostTurn(prevPt, curPt, candidates, segments)
                            }
                        used[nextIdx] = true
                        val nextSeg = segments[nextIdx]
                        prevPt = curPt
                        curPt = nextSeg.b
                        loopPts += curPt.toVec2()
                    }
                }
            }

            if (closed && loopPts.size >= 4) {
                loops += loopPts.dropLast(1)
            }
        }
        return loops
    }

    private fun pickLeftmostTurn(prevPt: IPt, curPt: IPt, candidates: List<Int>, segments: List<RawSeg>): Int {
        val inAng = atan2((curPt.y - prevPt.y).toDouble(), (curPt.x - prevPt.x).toDouble())
        var bestIdx = candidates[0]
        var bestTurn = Double.NEGATIVE_INFINITY
        for (idx in candidates) {
            val nextPt = segments[idx].b
            val outAng = atan2((nextPt.y - curPt.y).toDouble(), (nextPt.x - curPt.x).toDouble())
            var turn = outAng - inAng
            while (turn <= -PI) turn += 2.0 * PI
            while (turn > PI) turn -= 2.0 * PI
            if (turn > bestTurn) {
                bestTurn = turn
                bestIdx = idx
            }
        }
        return bestIdx
    }

    private fun findInteriorProbe(region: PolygonRegion2D): Vec2? {
        val outer = region.outer
        if (outer.size < 3) return null
        val edgeCount = outer.size
        for (i in 0 until edgeCount) {
            val a = outer[i]
            val b = outer[(i + 1) % edgeCount]
            val ab = b - a
            val len = ab.length
            if (len < MIN_SEG_LEN_MM) continue
            val mid = (a + b) * 0.5
            val leftN = Vec2(-ab.y / len, ab.x / len)
            var nudge = minOf(0.05, len * 0.25)
            repeat(6) {
                val p = mid + leftN * nudge
                if (Polygon2D.pointInRegion(p, region)) {
                    return p
                }
                nudge *= 0.4
            }
        }
        return null
    }

    /**
     * Exact overflow-free sign of 64-bit integer cross product `(ax * by - ay * bx)` using
     * 32-bit half-word splitting (compatible with all JVM and Android API levels).
     */
    internal fun crossSign128(ax: Long, ay: Long, bx: Long, by: Long): Int {
        val p1 = mul64To128(ax, by)
        val p2 = mul64To128(ay, bx)
        return compare128(p1.hi, p1.lo, p2.hi, p2.lo)
    }

    private fun mul64To128(a: Long, b: Long): Int128 {
        val neg = (a < 0L) xor (b < 0L)
        val ua = if (a < 0L) -a else a
        val ub = if (b < 0L) -b else b
        val aLo = ua and LOW_32_MASK
        val aHi = ua ushr 32
        val bLo = ub and LOW_32_MASK
        val bHi = ub ushr 32

        val p0 = aLo * bLo
        val p1 = aLo * bHi
        val p2 = aHi * bLo
        val p3 = aHi * bHi

        val mid = (p0 ushr 32) + (p1 and LOW_32_MASK) + (p2 and LOW_32_MASK)
        var lo = (p0 and LOW_32_MASK) or ((mid and LOW_32_MASK) shl 32)
        var hi = p3 + (p1 ushr 32) + (p2 ushr 32) + (mid ushr 32)

        if (neg && (lo != 0L || hi != 0L)) {
            lo = lo.inv() + 1L
            hi = hi.inv() + if (lo == 0L) 1L else 0L
        }
        return Int128(hi, lo)
    }

    private fun compare128(aHi: Long, aLo: Long, bHi: Long, bLo: Long): Int {
        if (aHi != bHi) return if (aHi < bHi) -1 else 1
        val uaLo = aLo + Long.MIN_VALUE
        val ubLo = bLo + Long.MIN_VALUE
        return when {
            uaLo < ubLo -> -1
            uaLo > ubLo -> 1
            else -> 0
        }
    }

    private data class Int128(val hi: Long, val lo: Long)

    private data class IPt(val x: Long, val y: Long) {
        fun toVec2(): Vec2 = Vec2(x.toDouble() * INV_INT_SCALE, y.toDouble() * INV_INT_SCALE)

        companion object {
            fun fromVec2(v: Vec2): IPt = IPt(
                x = (v.x * INT_SCALE).roundToLong(),
                y = (v.y * INT_SCALE).roundToLong(),
            )

            fun lerp(a: IPt, b: IPt, t: Double): IPt = IPt(
                x = (a.x.toDouble() + (b.x - a.x).toDouble() * t).roundToLong(),
                y = (a.y.toDouble() + (b.y - a.y).toDouble() * t).roundToLong(),
            )
        }
    }

    private data class RawSeg(val a: IPt, val b: IPt, val isArcCap: Boolean)

    private data class EdgeKey(val a: IPt, val b: IPt)

    private data class EdgeMeta(val isArcCap: Boolean)

    private class EdgeDistanceIndex(loops: List<List<Vec2>>) {
        private val edges = mutableListOf<Segment2D>()
        private val minX: Double
        private val minY: Double
        private val cellW: Double
        private val cellH: Double
        private val nx: Int
        private val ny: Int
        private val buckets: Array<IntArray>
        private val useGrid: Boolean

        init {
            var bx0 = Double.POSITIVE_INFINITY
            var by0 = Double.POSITIVE_INFINITY
            var bx1 = Double.NEGATIVE_INFINITY
            var by1 = Double.NEGATIVE_INFINITY
            for (loop in loops) {
                if (loop.size < 2) continue
                for (i in loop.indices) {
                    val a = loop[i]
                    val b = loop[(i + 1) % loop.size]
                    edges += Segment2D(a, b)
                    bx0 = minOf(bx0, a.x, b.x)
                    by0 = minOf(by0, a.y, b.y)
                    bx1 = maxOf(bx1, a.x, b.x)
                    by1 = maxOf(by1, a.y, b.y)
                }
            }
            if (edges.size >= 48 && bx1 > bx0 && by1 > by0) {
                useGrid = true
                minX = bx0
                minY = by0
                val spanX = bx1 - bx0
                val spanY = by1 - by0
                val dim = ceil(sqrt(edges.size.toDouble())).toInt().coerceIn(4, MAX_SPATIAL_GRID_DIM)
                nx = dim
                ny = dim
                cellW = spanX / nx.toDouble()
                cellH = spanY / ny.toDouble()
                val temp = Array(nx * ny) { mutableListOf<Int>() }
                for (ei in edges.indices) {
                    val s = edges[ei]
                    val cx0 = floor((minOf(s.a.x, s.b.x) - minX) / cellW).toInt().coerceIn(0, nx - 1)
                    val cx1 = floor((maxOf(s.a.x, s.b.x) - minX) / cellW).toInt().coerceIn(0, nx - 1)
                    val cy0 = floor((minOf(s.a.y, s.b.y) - minY) / cellH).toInt().coerceIn(0, ny - 1)
                    val cy1 = floor((maxOf(s.a.y, s.b.y) - minY) / cellH).toInt().coerceIn(0, ny - 1)
                    for (cy in cy0..cy1) {
                        val row = cy * nx
                        for (cx in cx0..cx1) {
                            temp[row + cx] += ei
                        }
                    }
                }
                buckets = Array(nx * ny) { temp[it].toIntArray() }
            } else {
                useGrid = false
                minX = 0.0
                minY = 0.0
                cellW = 1.0
                cellH = 1.0
                nx = 1
                ny = 1
                buckets = emptyArray()
            }
        }

        fun distanceToBoundary(p: Vec2): Double {
            if (!useGrid) {
                return bruteForceDistance(p)
            }
            val cx = floor((p.x - minX) / cellW).toInt().coerceIn(0, nx - 1)
            val cy = floor((p.y - minY) / cellH).toInt().coerceIn(0, ny - 1)
            val maxRing = maxOf(cx, nx - 1 - cx, cy, ny - 1 - cy)
            var bestDistSq = Double.POSITIVE_INFINITY
            val cellSize = minOf(cellW, cellH)

            for (ring in 0..maxRing) {
                if (ring > 0) {
                    val minPossible = (ring - 1) * cellSize
                    if (minPossible * minPossible >= bestDistSq) {
                        break
                    }
                }
                val x0 = (cx - ring).coerceAtLeast(0)
                val x1 = (cx + ring).coerceAtMost(nx - 1)
                val y0 = (cy - ring).coerceAtLeast(0)
                val y1 = (cy + ring).coerceAtMost(ny - 1)
                for (ry in y0..y1) {
                    val isBorderRow = ry == cy - ring || ry == cy + ring
                    val row = ry * nx
                    for (rx in x0..x1) {
                        val isBorderCol = rx == cx - ring || rx == cx + ring
                        if (ring > 0 && !isBorderRow && !isBorderCol) {
                            continue
                        }
                        val bucket = buckets[row + rx]
                        for (ei in bucket) {
                            val s = edges[ei]
                            val dSq = Polygon2D.pointToSegmentDistanceSq(p, s.a, s.b)
                            if (dSq < bestDistSq) {
                                bestDistSq = dSq
                            }
                        }
                    }
                }
            }
            return if (bestDistSq.isFinite()) sqrt(bestDistSq) else bruteForceDistance(p)
        }

        private fun bruteForceDistance(p: Vec2): Double {
            var bestSq = Double.POSITIVE_INFINITY
            for (s in edges) {
                val dSq = Polygon2D.pointToSegmentDistanceSq(p, s.a, s.b)
                if (dSq < bestSq) bestSq = dSq
            }
            return if (bestSq.isFinite()) sqrt(bestSq) else 0.0
        }
    }
}
