package com.foldslice.slicercore.slice

import com.foldslice.slicercore.model.AdhesionType
import com.foldslice.slicercore.model.BoundingBox3
import com.foldslice.slicercore.model.Mesh3D
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.Triangle
import com.foldslice.slicercore.model.Vec2
import com.foldslice.slicercore.model.WallOrder
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToLong

private const val MICRON_GRID_SCALE: Double = 1_000.0
private const val PLANE_VERTEX_EPS_MM: Double = 1e-7
private const val GAP_CLOSE_TOLERANCE_MM: Double = 0.15
private const val RDP_SIMPLIFY_TOLERANCE_MM: Double = 0.005
private const val MIN_CONTOUR_AREA_MM2: Double = 0.01
private const val MIN_MODEL_HEIGHT_MM: Double = 1e-4
private const val TOP_LAYER_EPS_MM: Double = 1e-5
private const val MIN_SLICE_SEG_LEN_SQ_MM2: Double = 1e-10
private const val AUTO_BRIM_SLENDERNESS_RATIO: Double = 2.5

data class LayerSliceSpec(
    val index: Int,
    val zTopMm: Double,
    val zPlaneMm: Double,
    val layerHeightMm: Double,
)

data class WallLoop(
    val points: List<Vec2>,
    val isOuterWall: Boolean,
)

object PlanarSlicer {
    private val WARP_PRONE_MATERIALS: Set<String> = setOf("ABS", "ASA", "PC", "PA6-CF")

    fun buildLayerSchedule(
        maxZMm: Double,
        config: SlicerConfig,
    ): List<LayerSliceSpec> {
        if (maxZMm <= MIN_MODEL_HEIGHT_MM) {
            return emptyList()
        }
        val firstH = config.firstLayerHeightMm.coerceAtLeast(0.04)
        val normalH = config.layerHeightMm.coerceAtLeast(0.04)
        if (maxZMm <= firstH) {
            return listOf(
                LayerSliceSpec(
                    index = 0,
                    zTopMm = maxZMm,
                    zPlaneMm = maxZMm * 0.5,
                    layerHeightMm = maxZMm,
                ),
            )
        }
        val specs = mutableListOf<LayerSliceSpec>()
        specs +=
            LayerSliceSpec(
                index = 0,
                zTopMm = firstH,
                zPlaneMm = firstH * 0.5,
                layerHeightMm = firstH,
            )
        var k = 1
        while (true) {
            val zTop = firstH + k * normalH
            val zPlane = zTop - 0.5 * normalH
            if (zPlane >= maxZMm - TOP_LAYER_EPS_MM) {
                break
            }
            specs +=
                LayerSliceSpec(
                    index = k,
                    zTopMm = zTop,
                    zPlaneMm = zPlane,
                    layerHeightMm = normalH,
                )
            k += 1
        }
        return specs
    }

    /**
     * Slices [mesh] across [schedule] using spatial Z-bucketing, micron-grid directed segment
     * stitching, RDP simplification, outer/hole region classification, and layer-0 elephant foot comp.
     */
    fun sliceMesh(
        mesh: Mesh3D,
        schedule: List<LayerSliceSpec>,
        config: SlicerConfig,
    ): List<List<PolygonRegion2D>> {
        if (schedule.isEmpty() || mesh.triangles.isEmpty()) {
            return List(schedule.size) { emptyList() }
        }
        val buckets = buildZBuckets(mesh.triangles, schedule)
        return List(schedule.size) { layerIdx ->
            val spec = schedule[layerIdx]
            val segs = intersectBucket(buckets[layerIdx], spec.zPlaneMm)
            val contours = stitchDirectedSegments(segs)
            val simplified =
                contours
                    .map { Polygon2D.simplifyRdpClosed(it, RDP_SIMPLIFY_TOLERANCE_MM) }
                    .filter { it.size >= 3 && abs(Polygon2D.signedArea(it)) >= MIN_CONTOUR_AREA_MM2 }
            val regions = Polygon2D.buildRegionsFromContours(simplified)
            if (layerIdx == 0 && config.elephantFootCompMm > 0.0 && regions.isNotEmpty()) {
                val compensated = PolygonOffsetter.offsetRegions(regions, -config.elephantFootCompMm)
                compensated.ifEmpty { regions }
            } else {
                regions
            }
        }
    }

    /**
     * Generates wall perimeter loops for a [region] respecting `wallLoops`, `wallOrder`, and seam placement.
     * Returns `(walls, coreRegions)` where `coreRegions` is strictly inset to the inner edge of the innermost wall.
     */
    fun generateWallsAndCore(
        region: PolygonRegion2D,
        config: SlicerConfig,
        layerIndex: Int,
        initialRefPoint: Vec2,
    ): Pair<List<WallLoop>, List<PolygonRegion2D>> {
        val loopsByIndex = mutableListOf<Pair<Boolean, List<PolygonRegion2D>>>()
        val outerW = config.outerWallLineWidthMm
        val innerW = config.innerWallLineWidthMm
        val wallCount = config.wallLoops.coerceAtLeast(0)

        for (w in 0 until wallCount) {
            val inset =
                if (w == 0) {
                    -0.5 * outerW
                } else {
                    -(outerW + (w - 0.5) * innerW)
                }
            val offsetRegions = PolygonOffsetter.offsetRegion(region, inset)
            if (offsetRegions.isEmpty()) {
                break
            }
            loopsByIndex += (w == 0) to offsetRegions
        }

        val orderedGroups =
            when (config.wallOrder) {
                WallOrder.INNER_OUTER -> loopsByIndex.asReversed()
                WallOrder.OUTER_INNER -> loopsByIndex
            }

        val emitted = mutableListOf<WallLoop>()
        var refPoint = initialRefPoint
        for ((isOuter, groupRegions) in orderedGroups) {
            for (r in groupRegions) {
                val outerLoop = Polygon2D.rotateSeam(r.outer, config.seamPosition, refPoint, layerIndex)
                emitted += WallLoop(points = outerLoop, isOuterWall = isOuter)
                refPoint = outerLoop.firstOrNull() ?: refPoint
                for (hole in r.holes) {
                    val holeLoop = Polygon2D.rotateSeam(hole, config.seamPosition, refPoint, layerIndex)
                    emitted += WallLoop(points = holeLoop, isOuterWall = isOuter)
                    refPoint = holeLoop.firstOrNull() ?: refPoint
                }
            }
        }

        val coreInset =
            when {
                wallCount <= 0 -> 0.0
                wallCount == 1 -> -outerW
                else -> -(outerW + (wallCount - 1) * innerW)
            }
        val coreRegions =
            if (coreInset < 0.0) {
                PolygonOffsetter.offsetRegion(region, coreInset)
            } else {
                listOf(region)
            }

        return emitted to coreRegions
    }

    fun resolveAdhesionType(
        config: SlicerConfig,
        objectBounds: List<BoundingBox3>,
    ): AdhesionType {
        if (config.adhesionType != AdhesionType.AUTO) {
            return config.adhesionType
        }
        val material = config.activeFilament().materialFamily.uppercase()
        val needsBrimForMaterial = material in WARP_PRONE_MATERIALS
        val needsBrimForTall =
            objectBounds.any { box ->
                val minFootprint = minOf(box.sizeX, box.sizeY).coerceAtLeast(1e-3)
                box.sizeZ / minFootprint >= AUTO_BRIM_SLENDERNESS_RATIO
            }
        return if (needsBrimForMaterial || needsBrimForTall) AdhesionType.BRIM else AdhesionType.SKIRT
    }

    fun generateAdhesionLoops(
        layer0Regions: List<PolygonRegion2D>,
        objectBounds: List<BoundingBox3>,
        config: SlicerConfig,
    ): List<List<Vec2>> {
        if (layer0Regions.isEmpty()) {
            return emptyList()
        }
        val effectiveType = resolveAdhesionType(config, objectBounds)
        val lineWidth = config.defaultLineWidthMm.coerceAtLeast(0.1)
        val loops = mutableListOf<List<Vec2>>()

        when (effectiveType) {
            AdhesionType.NONE, AdhesionType.AUTO -> return emptyList()
            AdhesionType.SKIRT -> {
                val loopCount = config.skirtLoops.coerceAtLeast(1)
                val baseDist = config.skirtDistanceMm.coerceAtLeast(0.5)
                for (region in layer0Regions) {
                    val outerOnly = PolygonRegion2D(outer = region.outer)
                    for (i in 0 until loopCount) {
                        val offset = baseDist + i * lineWidth
                        PolygonOffsetter.offsetRegion(outerOnly, offset).forEach { loops += it.outer }
                    }
                }
            }
            AdhesionType.BRIM -> {
                val brimWidth = config.brimWidthMm.coerceAtLeast(lineWidth)
                val ringCount = ceil(brimWidth / lineWidth).toInt().coerceAtLeast(1)
                val startOffset = config.outerWallLineWidthMm * 0.5
                for (region in layer0Regions) {
                    val outerOnly = PolygonRegion2D(outer = region.outer)
                    for (i in 0 until ringCount) {
                        val offset = startOffset + i * lineWidth
                        PolygonOffsetter.offsetRegion(outerOnly, offset).forEach { loops += it.outer }
                    }
                }
            }
        }
        return loops
    }

    private fun buildZBuckets(
        triangles: List<Triangle>,
        schedule: List<LayerSliceSpec>,
    ): Array<MutableList<Triangle>> {
        val buckets = Array(schedule.size) { mutableListOf<Triangle>() }
        val firstZ = schedule.first().zPlaneMm
        val stepZ = if (schedule.size >= 2) schedule[1].zPlaneMm - schedule[0].zPlaneMm else 1.0
        val secondZ = if (schedule.size >= 2) schedule[1].zPlaneMm else firstZ

        for (tri in triangles) {
            val minZ = tri.minZ
            val maxZ = tri.maxZ
            if (maxZ < firstZ - PLANE_VERTEX_EPS_MM || minZ > schedule.last().zPlaneMm + PLANE_VERTEX_EPS_MM) {
                continue
            }
            val startIdx =
                if (minZ <= firstZ) {
                    0
                } else {
                    (1 + floor((minZ - secondZ) / stepZ).toInt()).coerceIn(0, schedule.lastIndex)
                }
            val endIdx =
                if (maxZ < secondZ) {
                    0
                } else {
                    (1 + ceil((maxZ - secondZ) / stepZ).toInt()).coerceIn(0, schedule.lastIndex)
                }
            for (idx in startIdx..endIdx) {
                val zPlane = schedule[idx].zPlaneMm
                if (zPlane in (minZ - PLANE_VERTEX_EPS_MM)..(maxZ + PLANE_VERTEX_EPS_MM)) {
                    buckets[idx] += tri
                }
            }
        }
        return buckets
    }

    private fun intersectBucket(
        triangles: List<Triangle>,
        zPlane: Double,
    ): List<Segment2D> {
        val segments = mutableListOf<Segment2D>()
        for (tri in triangles) {
            val seg = intersectTriangleWithZPlane(tri, zPlane) ?: continue
            segments += seg
        }
        return segments
    }

    private fun intersectTriangleWithZPlane(
        tri: Triangle,
        zPlane: Double,
    ): Segment2D? {
        val d0 = tri.v0.z - zPlane
        val d1 = tri.v1.z - zPlane
        val d2 = tri.v2.z - zPlane

        // Half-open perturbation avoids double-counting edges lying exactly on zPlane.
        val s0 = if (d0 >= 0.0) 1 else -1
        val s1 = if (d1 >= 0.0) 1 else -1
        val s2 = if (d2 >= 0.0) 1 else -1
        if (s0 == s1 && s1 == s2) {
            return null
        }

        val hits = ArrayList<Vec2>(2)
        if (s0 != s1) hits += interpolateXY(tri.v0.x, tri.v0.y, d0, tri.v1.x, tri.v1.y, d1)
        if (s1 != s2) hits += interpolateXY(tri.v1.x, tri.v1.y, d1, tri.v2.x, tri.v2.y, d2)
        if (s2 != s0) hits += interpolateXY(tri.v2.x, tri.v2.y, d2, tri.v0.x, tri.v0.y, d0)
        if (hits.size < 2) {
            return null
        }

        var a = hits[0]
        var b = hits[1]
        if (a.distanceSquaredTo(b) < MIN_SLICE_SEG_LEN_SQ_MM2) {
            return null
        }

        // Orient segment so outward XY normal points to the RIGHT of (a -> b):
        // solid stays on LEFT -> outer CCW, holes CW.
        val n = tri.unitNormal
        val t = b - a
        val cross = t.x * n.y - t.y * n.x
        if (cross > 0.0) {
            val tmp = a
            a = b
            b = tmp
        }
        return Segment2D(a, b)
    }

    private fun interpolateXY(
        x0: Double,
        y0: Double,
        d0: Double,
        x1: Double,
        y1: Double,
        d1: Double,
    ): Vec2 {
        val t = d0 / (d0 - d1)
        return Vec2(x0 + (x1 - x0) * t, y0 + (y1 - y0) * t)
    }

    private fun stitchDirectedSegments(segments: List<Segment2D>): List<List<Vec2>> {
        if (segments.isEmpty()) {
            return emptyList()
        }
        val snappedSegs = mutableListOf<SnappedSeg>()
        val outgoing = mutableMapOf<GridVertex, MutableList<Int>>()

        for (seg in segments) {
            val ka = GridVertex.from(seg.a)
            val kb = GridVertex.from(seg.b)
            if (ka == kb) {
                continue
            }
            val idx = snappedSegs.size
            snappedSegs += SnappedSeg(ka, kb, seg.a, seg.b)
            outgoing.getOrPut(ka) { mutableListOf() } += idx
        }

        val used = BooleanArray(snappedSegs.size)
        val closedContours = mutableListOf<List<Vec2>>()
        val openChains = mutableListOf<MutableList<Vec2>>()

        for (startIdx in snappedSegs.indices) {
            if (used[startIdx]) {
                continue
            }
            used[startIdx] = true
            val first = snappedSegs[startIdx]
            val pts = mutableListOf(first.a, first.b)
            var currentKey = first.kb
            var prevDir = (first.b - first.a).normalized()
            var closed = false
            var running = true

            while (running) {
                if (currentKey == first.ka) {
                    closed = true
                    running = false
                } else {
                    val candidates = outgoing[currentKey]?.filter { !used[it] }.orEmpty()
                    if (candidates.isEmpty()) {
                        running = false
                    } else {
                        val chosen = chooseContinuation(prevDir, candidates, snappedSegs)
                        used[chosen] = true
                        val nextSeg = snappedSegs[chosen]
                        pts += nextSeg.b
                        prevDir = (nextSeg.b - nextSeg.a).normalized()
                        currentKey = nextSeg.kb
                    }
                }
            }

            if (closed && pts.size >= 4) {
                closedContours += pts.dropLast(1)
            } else if (pts.size >= 2) {
                openChains += pts
            }
        }

        if (openChains.isNotEmpty()) {
            closedContours += closeOpenChains(openChains)
        }
        return closedContours
    }

    private fun chooseContinuation(
        prevDir: Vec2,
        candidates: List<Int>,
        segs: List<SnappedSeg>,
    ): Int {
        if (candidates.size == 1) {
            return candidates[0]
        }
        // Choose smoothest continuation on pinch vertices.
        return candidates.maxBy { idx ->
            val seg = segs[idx]
            prevDir.dot((seg.b - seg.a).normalized())
        }
    }

    private fun closeOpenChains(openChains: MutableList<MutableList<Vec2>>): List<List<Vec2>> {
        val closed = mutableListOf<List<Vec2>>()
        val tolSq = GAP_CLOSE_TOLERANCE_MM * GAP_CLOSE_TOLERANCE_MM
        var idx = 0
        while (idx < openChains.size) {
            val chain = openChains[idx]
            if (chain.size >= 3 && chain.last().distanceSquaredTo(chain.first()) <= tolSq) {
                closed += chain
                openChains.removeAt(idx)
                continue
            }
            val nextIdx =
                (idx + 1 until openChains.size).firstOrNull { j ->
                    openChains[j].first().distanceSquaredTo(chain.last()) <= tolSq
                }
            if (nextIdx != null) {
                chain += openChains.removeAt(nextIdx)
            } else {
                idx += 1
            }
        }
        return closed
    }

    private data class GridVertex(
        val x: Long,
        val y: Long,
    ) {
        companion object {
            fun from(p: Vec2): GridVertex =
                GridVertex(
                    x = (p.x * MICRON_GRID_SCALE).roundToLong(),
                    y = (p.y * MICRON_GRID_SCALE).roundToLong(),
                )
        }
    }

    private data class SnappedSeg(
        val ka: GridVertex,
        val kb: GridVertex,
        val a: Vec2,
        val b: Vec2,
    )
}
