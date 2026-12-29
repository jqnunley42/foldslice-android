package com.foldslice.slicercore.support

import com.foldslice.slicercore.model.BoundingBox3
import com.foldslice.slicercore.model.Mesh3D
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.SlicerException
import com.foldslice.slicercore.model.SupportMode
import com.foldslice.slicercore.model.Triangle
import com.foldslice.slicercore.model.Vec2
import com.foldslice.slicercore.slice.LayerSliceSpec
import com.foldslice.slicercore.slice.Polygon2D
import com.foldslice.slicercore.slice.PolygonRegion2D
import com.foldslice.slicercore.slice.Segment2D
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

private const val DEG_TO_RAD: Double = PI / 180.0
private const val MIN_OVERHANG_DEG: Double = 15.0
private const val MAX_OVERHANG_DEG: Double = 75.0
private const val SUPPORT_GRID_MM: Double = 2.0
private const val TREE_TIP_GRID_MM: Double = 3.0
private const val TREE_BASE_RADIUS_MM: Double = 1.4
private const val TREE_MAX_RADIUS_MM: Double = 6.0
private const val TREE_BASE_FLARE_MM: Double = 2.0
private const val TREE_BASE_MAX_RADIUS_MM: Double = 8.0
private const val TREE_TAPER_PER_MM: Double = 0.04
private const val TREE_RING_SIDES: Int = 12
private const val MIN_SUPPORT_SEG_MM: Double = 0.05
private const val CLIP_SAMPLES_PER_MM: Double = 4.0
private const val FIRST_LAYER_CLEAR_MM: Double = 0.05
private const val PRINTABLE_MARGIN_MM: Double = 0.05
private const val MAX_TRI_SUBDIVISIONS: Int = 24
private const val OVERHANG_TOP_EPS_MM: Double = 1e-4
private const val PUSH_DIR_EPS_SQ: Double = 1e-8

data class LayerSupportPaths(val bodyPaths: List<List<Vec2>> = emptyList(), val interfacePaths: List<List<Vec2>> = emptyList())

object SupportGenerator {
    fun generate(
        meshes: List<Mesh3D>,
        schedule: List<LayerSliceSpec>,
        combinedLayerRegions: List<List<PolygonRegion2D>>,
        printableBounds: BoundingBox3,
        config: SlicerConfig,
        isCancelled: () -> Boolean = { false },
    ): Map<Int, LayerSupportPaths> {
        checkCancelled(isCancelled)
        if (config.supportMode == SupportMode.OFF || schedule.size <= 1 || meshes.isEmpty()) {
            return emptyMap()
        }
        val thresholdDeg = config.overhangThresholdDeg.coerceIn(MIN_OVERHANG_DEG, MAX_OVERHANG_DEG)
        // Triangle inclined by alpha from vertical satisfies -normal.z > sin(alpha).
        val minDownComponent = sin(thresholdDeg * DEG_TO_RAD)
        val xySep = config.supportXySeparationMm.coerceAtLeast(0.05)
        val zGap = config.supportZDistanceMm.coerceAtLeast(0.0)
        val firstLayerH = schedule.first().layerHeightMm

        val overhangs =
            collectOverhangSamples(
                meshes = meshes,
                schedule = schedule,
                combinedLayerRegions = combinedLayerRegions,
                minDownComponent = minDownComponent,
                firstLayerH = firstLayerH,
                zGap = zGap,
                xySep = xySep,
                buildPlateOnly = config.supportBuildPlateOnly,
                isCancelled = isCancelled,
            )
        if (overhangs.isEmpty()) {
            return emptyMap()
        }

        return when (config.supportMode) {
            SupportMode.OFF -> emptyMap()
            SupportMode.NORMAL ->
                generateNormalSupports(
                    overhangs = overhangs,
                    schedule = schedule,
                    regionsByLayer = combinedLayerRegions,
                    printableBounds = printableBounds,
                    config = config,
                    xySep = xySep,
                    isCancelled = isCancelled,
                )
            SupportMode.TREE ->
                generateTreeSupports(
                    overhangs = overhangs,
                    schedule = schedule,
                    regionsByLayer = combinedLayerRegions,
                    printableBounds = printableBounds,
                    config = config,
                    xySep = xySep,
                    isCancelled = isCancelled,
                )
        }
    }

    private fun checkCancelled(isCancelled: () -> Boolean) {
        if (isCancelled()) {
            throw SlicerException.Cancelled()
        }
    }

    private fun collectOverhangSamples(
        meshes: List<Mesh3D>,
        schedule: List<LayerSliceSpec>,
        combinedLayerRegions: List<List<PolygonRegion2D>>,
        minDownComponent: Double,
        firstLayerH: Double,
        zGap: Double,
        xySep: Double,
        buildPlateOnly: Boolean,
        isCancelled: () -> Boolean,
    ): List<OverhangSample> {
        val samples = mutableListOf<OverhangSample>()
        for (mesh in meshes) {
            checkCancelled(isCancelled)
            for (tri in mesh.triangles) {
                checkCancelled(isCancelled)
                val isOverhangCandidate = tri.maxZ > firstLayerH + FIRST_LAYER_CLEAR_MM && tri.unitNormal.z < -minDownComponent
                if (isOverhangCandidate) {
                    collectTriangleOverhangSamples(tri, schedule, combinedLayerRegions, zGap, xySep, buildPlateOnly, samples)
                }
            }
        }
        return samples
    }

    private fun collectTriangleOverhangSamples(
        tri: Triangle,
        schedule: List<LayerSliceSpec>,
        combinedLayerRegions: List<List<PolygonRegion2D>>,
        zGap: Double,
        xySep: Double,
        buildPlateOnly: Boolean,
        samples: MutableList<OverhangSample>,
    ) {
        sampleTrianglePoints(tri, SUPPORT_GRID_MM) { px, py, pz ->
            val topLayer = findHighestLayerAtOrBelow(schedule, pz - zGap)
            if (topLayer < 0) {
                return@sampleTrianglePoints
            }
            val p = Vec2(px, py)
            if (isBlockedByModel(p, combinedLayerRegions[topLayer], xySep)) {
                return@sampleTrianglePoints
            }
            val baseLayer = computeBaseLayer(p, topLayer, combinedLayerRegions, xySep, zGap, schedule)
            if (buildPlateOnly && baseLayer > 0) {
                return@sampleTrianglePoints
            }
            if (baseLayer <= topLayer) {
                samples += OverhangSample(point = p, baseLayer = baseLayer, topLayer = topLayer)
            }
        }
    }

    private fun computeBaseLayer(
        p: Vec2,
        topLayer: Int,
        regionsByLayer: List<List<PolygonRegion2D>>,
        xySep: Double,
        zGap: Double,
        schedule: List<LayerSliceSpec>,
    ): Int {
        val gapLayers = ceil(zGap / schedule.last().layerHeightMm.coerceAtLeast(0.05)).toInt().coerceAtLeast(1)
        for (k in topLayer - 1 downTo 0) {
            if (isBlockedByModel(p, regionsByLayer[k], xySep * 0.5)) {
                return (k + gapLayers + 1).coerceAtMost(topLayer + 1)
            }
        }
        return 0
    }

    private fun generateNormalSupports(
        overhangs: List<OverhangSample>,
        schedule: List<LayerSliceSpec>,
        regionsByLayer: List<List<PolygonRegion2D>>,
        printableBounds: BoundingBox3,
        config: SlicerConfig,
        xySep: Double,
        isCancelled: () -> Boolean,
    ): Map<Int, LayerSupportPaths> {
        val cellMap = mutableMapOf<CellKey, CellSpan>()
        for (sample in overhangs) {
            val key =
                CellKey(
                    gx = floor(sample.point.x / SUPPORT_GRID_MM).toInt(),
                    gy = floor(sample.point.y / SUPPORT_GRID_MM).toInt(),
                )
            val existing = cellMap[key]
            if (existing == null) {
                cellMap[key] = CellSpan(sample.baseLayer, sample.topLayer)
            } else {
                cellMap[key] =
                    CellSpan(
                        minLayer = minOf(existing.minLayer, sample.baseLayer),
                        maxLayer = maxOf(existing.maxLayer, sample.topLayer),
                    )
            }
        }

        val interfaceLayers = config.supportInterfaceLayers.coerceAtLeast(0)
        val interfaceStep = (config.defaultLineWidthMm * 1.35).coerceAtLeast(0.45)
        val out = linkedMapOf<Int, LayerSupportPaths>()

        for (layerIdx in schedule.indices) {
            checkCancelled(isCancelled)
            val bodyCells = mutableListOf<CellKey>()
            val interfaceCells = mutableListOf<CellKey>()
            for ((key, span) in cellMap) {
                if (layerIdx !in span.minLayer..span.maxLayer) {
                    continue
                }
                val isInterface = interfaceLayers > 0 && layerIdx >= span.maxLayer - interfaceLayers + 1
                if (isInterface) {
                    interfaceCells += key
                } else {
                    bodyCells += key
                }
            }
            if (bodyCells.isEmpty() && interfaceCells.isEmpty()) {
                continue
            }
            val modelRegions = regionsByLayer[layerIdx]
            val bodyPaths = emitNormalGridPaths(bodyCells, layerIdx, modelRegions, printableBounds, xySep)
            val interfacePaths = emitInterfacePaths(interfaceCells, layerIdx, interfaceStep, modelRegions, printableBounds, xySep)
            if (bodyPaths.isNotEmpty() || interfacePaths.isNotEmpty()) {
                out[layerIdx] = LayerSupportPaths(bodyPaths = bodyPaths, interfacePaths = interfacePaths)
            }
        }
        return out
    }

    private fun emitNormalGridPaths(
        cells: List<CellKey>,
        layerIdx: Int,
        modelRegions: List<PolygonRegion2D>,
        printableBounds: BoundingBox3,
        xySep: Double,
    ): List<List<Vec2>> {
        if (cells.isEmpty()) {
            return emptyList()
        }
        val paths = mutableListOf<List<Vec2>>()
        val cellSet = cells.toSet()
        val evenLayer = layerIdx % 2 == 0
        for (cell in cells) {
            val x0 = cell.gx * SUPPORT_GRID_MM
            val y0 = cell.gy * SUPPORT_GRID_MM
            val x1 = x0 + SUPPORT_GRID_MM
            val y1 = y0 + SUPPORT_GRID_MM
            val cx = (x0 + x1) * 0.5
            val cy = (y0 + y1) * 0.5
            val segs = mutableListOf<Segment2D>()
            if (evenLayer) {
                segs += Segment2D(Vec2(x0, cy), Vec2(x1, cy))
                if (CellKey(cell.gx, cell.gy - 1) !in cellSet) {
                    segs += Segment2D(Vec2(x0, y0), Vec2(x1, y0))
                }
                if (CellKey(cell.gx, cell.gy + 1) !in cellSet) {
                    segs += Segment2D(Vec2(x0, y1), Vec2(x1, y1))
                }
            } else {
                segs += Segment2D(Vec2(cx, y0), Vec2(cx, y1))
                if (CellKey(cell.gx - 1, cell.gy) !in cellSet) {
                    segs += Segment2D(Vec2(x0, y0), Vec2(x0, y1))
                }
                if (CellKey(cell.gx + 1, cell.gy) !in cellSet) {
                    segs += Segment2D(Vec2(x1, y0), Vec2(x1, y1))
                }
            }
            for (seg in segs) {
                paths += clipSegmentOutsideModel(seg.a, seg.b, modelRegions, printableBounds, xySep)
            }
        }
        return paths
    }

    private fun emitInterfacePaths(
        cells: List<CellKey>,
        layerIdx: Int,
        stepMm: Double,
        modelRegions: List<PolygonRegion2D>,
        printableBounds: BoundingBox3,
        xySep: Double,
    ): List<List<Vec2>> {
        if (cells.isEmpty()) {
            return emptyList()
        }
        val paths = mutableListOf<List<Vec2>>()
        val horizontal = layerIdx % 2 == 0
        for (cell in cells) {
            val x0 = cell.gx * SUPPORT_GRID_MM
            val y0 = cell.gy * SUPPORT_GRID_MM
            val x1 = x0 + SUPPORT_GRID_MM
            val y1 = y0 + SUPPORT_GRID_MM
            val count = floor(SUPPORT_GRID_MM / stepMm).toInt().coerceAtLeast(1)
            for (i in 0..count) {
                val offset = i * stepMm
                val seg =
                    if (horizontal) {
                        val y = (y0 + offset).coerceAtMost(y1)
                        Segment2D(Vec2(x0, y), Vec2(x1, y))
                    } else {
                        val x = (x0 + offset).coerceAtMost(x1)
                        Segment2D(Vec2(x, y0), Vec2(x, y1))
                    }
                paths += clipSegmentOutsideModel(seg.a, seg.b, modelRegions, printableBounds, xySep)
            }
        }
        return paths
    }

    private fun generateTreeSupports(
        overhangs: List<OverhangSample>,
        schedule: List<LayerSliceSpec>,
        regionsByLayer: List<List<PolygonRegion2D>>,
        printableBounds: BoundingBox3,
        config: SlicerConfig,
        xySep: Double,
        isCancelled: () -> Boolean,
    ): Map<Int, LayerSupportPaths> {
        val tipsByLayer = groupTreeTipsByLayer(overhangs)
        val maxLayer = tipsByLayer.keys.maxOrNull() ?: return emptyMap()
        val interfaceLayers = config.supportInterfaceLayers.coerceAtLeast(0)
        val activeNodes = mutableListOf<TreeNode>()
        val out = linkedMapOf<Int, LayerSupportPaths>()

        for (layerIdx in maxLayer downTo 0) {
            checkCancelled(isCancelled)
            val modelRegions = regionsByLayer[layerIdx]
            val layerH = schedule[layerIdx].layerHeightMm

            // 1. Spawn new tip branches arriving at this overhang ceiling layer.
            val newTips = tipsByLayer[layerIdx].orEmpty()
            for (tip in newTips) {
                activeNodes += TreeNode(pos = tip, radius = TREE_BASE_RADIUS_MM, isTipLayersLeft = interfaceLayers)
            }
            if (activeNodes.isEmpty()) {
                continue
            }

            // 2. Push branches cleanly outside model contours + XY separation.
            for (i in activeNodes.indices) {
                val node = activeNodes[i]
                val safePos = pushOutsideModel(node.pos, node.radius, modelRegions, printableBounds, xySep)
                activeNodes[i] = node.copy(pos = safePos)
            }

            // 3. Emit hollow branch perimeter rings & tip interface caps.
            val bodyPaths = mutableListOf<List<Vec2>>()
            val interfacePaths = mutableListOf<List<Vec2>>()
            for (node in activeNodes) {
                val ringRadius =
                    if (layerIdx == 0) {
                        (node.radius + TREE_BASE_FLARE_MM).coerceAtMost(TREE_BASE_MAX_RADIUS_MM)
                    } else {
                        node.radius
                    }
                val ring = buildCircleSegments(node.pos, ringRadius)
                for (seg in ring) {
                    val clipped = clipSegmentOutsideModel(seg.a, seg.b, modelRegions, printableBounds, xySep)
                    if (node.isTipLayersLeft > 0) {
                        interfacePaths += clipped
                    } else {
                        bodyPaths += clipped
                    }
                }
                if (node.isTipLayersLeft > 0) {
                    val crossA =
                        clipSegmentOutsideModel(
                            Vec2(node.pos.x - ringRadius * 0.7, node.pos.y),
                            Vec2(node.pos.x + ringRadius * 0.7, node.pos.y),
                            modelRegions,
                            printableBounds,
                            xySep,
                        )
                    interfacePaths += crossA
                }
            }
            if (bodyPaths.isNotEmpty() || interfacePaths.isNotEmpty()) {
                out[layerIdx] = LayerSupportPaths(bodyPaths = bodyPaths, interfacePaths = interfacePaths)
            }

            // 4. Descend: gently widen trunks and merge nearby branches whose merged trunk stays clear.
            val depthFromTopMm = schedule[maxLayer].zTopMm - schedule[layerIdx].zTopMm
            val mergeDist = (2.5 + depthFromTopMm * 0.35).coerceAtMost(10.0)
            val aged =
                activeNodes.map { node ->
                    node.copy(
                        radius = (node.radius + TREE_TAPER_PER_MM * layerH).coerceAtMost(TREE_MAX_RADIUS_MM),
                        isTipLayersLeft = (node.isTipLayersLeft - 1).coerceAtLeast(0),
                    )
                }
            val merged = mergeNearbyNodes(aged, mergeDist, modelRegions, printableBounds, xySep)
            activeNodes.clear()
            activeNodes += merged
        }
        return out
    }

    private fun groupTreeTipsByLayer(overhangs: List<OverhangSample>): Map<Int, List<Vec2>> {
        val grouped = mutableMapOf<Int, MutableMap<CellKey, MutableList<Vec2>>>()
        for (sample in overhangs) {
            val layerMap = grouped.getOrPut(sample.topLayer) { mutableMapOf() }
            val key =
                CellKey(
                    gx = floor(sample.point.x / TREE_TIP_GRID_MM).toInt(),
                    gy = floor(sample.point.y / TREE_TIP_GRID_MM).toInt(),
                )
            layerMap.getOrPut(key) { mutableListOf() } += sample.point
        }
        return grouped.mapValues { (_, cells) ->
            cells.values.map { pts ->
                val sumX = pts.sumOf { it.x }
                val sumY = pts.sumOf { it.y }
                Vec2(sumX / pts.size, sumY / pts.size)
            }
        }
    }

    private fun mergeNearbyNodes(
        nodes: List<TreeNode>,
        mergeDist: Double,
        modelRegions: List<PolygonRegion2D>,
        printableBounds: BoundingBox3,
        xySep: Double,
    ): List<TreeNode> {
        val consumed = BooleanArray(nodes.size)
        val merged = mutableListOf<TreeNode>()
        for (i in nodes.indices) {
            if (consumed[i]) {
                continue
            }
            consumed[i] = true
            var accX = nodes[i].pos.x
            var accY = nodes[i].pos.y
            var accArea = nodes[i].radius * nodes[i].radius
            var count = 1
            var maxTipLeft = nodes[i].isTipLayersLeft
            for (j in i + 1 until nodes.size) {
                if (consumed[j]) {
                    continue
                }
                val centerSoFar = Vec2(accX / count, accY / count)
                if (centerSoFar.distanceTo(nodes[j].pos) <= mergeDist) {
                    val candidatePos = Vec2((accX + nodes[j].pos.x) / (count + 1), (accY + nodes[j].pos.y) / (count + 1))
                    if (!isBlockedByModel(candidatePos, modelRegions, xySep)) {
                        consumed[j] = true
                        accX += nodes[j].pos.x
                        accY += nodes[j].pos.y
                        accArea += nodes[j].radius * nodes[j].radius
                        count += 1
                        maxTipLeft = maxOf(maxTipLeft, nodes[j].isTipLayersLeft)
                    }
                }
            }
            val finalPos =
                clampToPrintableXY(
                    Vec2(accX / count, accY / count),
                    printableBounds,
                    marginMm = 0.5,
                )
            merged +=
                TreeNode(
                    pos = finalPos,
                    radius = sqrt(accArea).coerceIn(TREE_BASE_RADIUS_MM, TREE_MAX_RADIUS_MM),
                    isTipLayersLeft = maxTipLeft,
                )
        }
        return merged
    }

    private fun pushOutsideModel(
        pos: Vec2,
        radius: Double,
        modelRegions: List<PolygonRegion2D>,
        printableBounds: BoundingBox3,
        xySep: Double,
    ): Vec2 {
        var cur = pos
        val minClearance = xySep + 0.15
        for (region in modelRegions) {
            val signedDist = Polygon2D.signedDistanceToRegion(cur, region)
            if (signedDist >= minClearance) {
                continue
            }
            var (nearest, bestDist) = Polygon2D.nearestPointOnPolygon(cur, region.outer)
            for (hole in region.holes) {
                val (holeNearest, holeDist) = Polygon2D.nearestPointOnPolygon(cur, hole)
                if (holeDist < bestDist) {
                    bestDist = holeDist
                    nearest = holeNearest
                }
            }
            var dir = if (signedDist < 0.0) nearest - cur else cur - nearest
            if (dir.lengthSquared < PUSH_DIR_EPS_SQ) {
                dir = Vec2(cur.x - region.bounds.centerX, cur.y - region.bounds.centerY)
            }
            val unit = if (dir.lengthSquared < PUSH_DIR_EPS_SQ) Vec2(1.0, 0.0) else dir.normalized()
            cur = nearest + unit * (minClearance + radius * 0.2)
        }
        return clampToPrintableXY(cur, printableBounds, marginMm = 0.5)
    }

    private fun clampToPrintableXY(p: Vec2, bounds: BoundingBox3, marginMm: Double): Vec2 = Vec2(
        x = p.x.coerceIn(bounds.min.x + marginMm, bounds.max.x - marginMm),
        y = p.y.coerceIn(bounds.min.y + marginMm, bounds.max.y - marginMm),
    )

    private fun buildCircleSegments(center: Vec2, radius: Double): List<Segment2D> {
        val pts =
            List(TREE_RING_SIDES) { i ->
                val angle = 2.0 * PI * i.toDouble() / TREE_RING_SIDES.toDouble()
                Vec2(center.x + radius * cos(angle), center.y + radius * sin(angle))
            }
        return List(TREE_RING_SIDES) { i -> Segment2D(pts[i], pts[(i + 1) % TREE_RING_SIDES]) }
    }

    private fun clipSegmentOutsideModel(
        a: Vec2,
        b: Vec2,
        modelRegions: List<PolygonRegion2D>,
        printableBounds: BoundingBox3,
        xySep: Double,
    ): List<List<Vec2>> {
        val len = a.distanceTo(b)
        if (len < MIN_SUPPORT_SEG_MM) {
            return emptyList()
        }
        val samples = ceil(len * CLIP_SAMPLES_PER_MM).toInt().coerceAtLeast(2)
        val chains = mutableListOf<List<Vec2>>()
        var runStart: Vec2? = null
        var lastValid: Vec2? = null
        val ab = b - a

        for (i in 0..samples) {
            val t = i.toDouble() / samples.toDouble()
            val p = a + ab * t
            val inBounds =
                p.x >= printableBounds.min.x + PRINTABLE_MARGIN_MM &&
                    p.x <= printableBounds.max.x - PRINTABLE_MARGIN_MM &&
                    p.y >= printableBounds.min.y + PRINTABLE_MARGIN_MM &&
                    p.y <= printableBounds.max.y - PRINTABLE_MARGIN_MM
            val valid = inBounds && !isBlockedByModel(p, modelRegions, xySep)
            if (valid) {
                if (runStart == null) {
                    runStart = p
                }
                lastValid = p
            } else {
                val rs = runStart
                val lv = lastValid
                if (rs != null && lv != null && rs.distanceTo(lv) >= MIN_SUPPORT_SEG_MM) {
                    chains += listOf(rs, lv)
                }
                runStart = null
                lastValid = null
            }
        }
        val rs = runStart
        val lv = lastValid
        if (rs != null && lv != null && rs.distanceTo(lv) >= MIN_SUPPORT_SEG_MM) {
            chains += listOf(rs, lv)
        }
        return chains
    }

    private fun isBlockedByModel(p: Vec2, modelRegions: List<PolygonRegion2D>, xySep: Double): Boolean {
        for (region in modelRegions) {
            if (!region.bounds.contains(p, xySep)) {
                continue
            }
            if (Polygon2D.pointInRegion(p, region) || Polygon2D.distanceToRegionBoundary(p, region) < xySep) {
                return true
            }
        }
        return false
    }

    private fun sampleTrianglePoints(tri: Triangle, spacingMm: Double, emit: (Double, Double, Double) -> Unit) {
        val c = tri.centroid
        emit(c.x, c.y, c.z)
        val maxEdge = maxOf(tri.v0.distanceTo(tri.v1), tri.v1.distanceTo(tri.v2), tri.v2.distanceTo(tri.v0))
        val steps = ceil(maxEdge / spacingMm).toInt().coerceIn(1, MAX_TRI_SUBDIVISIONS)
        for (i in 0..steps) {
            val u = i.toDouble() / steps.toDouble()
            for (j in 0..(steps - i)) {
                val v = j.toDouble() / steps.toDouble()
                val w = 1.0 - u - v
                emit(
                    tri.v0.x * w + tri.v1.x * u + tri.v2.x * v,
                    tri.v0.y * w + tri.v1.y * u + tri.v2.y * v,
                    tri.v0.z * w + tri.v1.z * u + tri.v2.z * v,
                )
            }
        }
    }

    private fun findHighestLayerAtOrBelow(schedule: List<LayerSliceSpec>, zLimit: Double): Int {
        var result = -1
        for (spec in schedule) {
            if (spec.zTopMm <= zLimit + OVERHANG_TOP_EPS_MM) {
                result = spec.index
            } else {
                break
            }
        }
        return result
    }

    private data class OverhangSample(val point: Vec2, val baseLayer: Int, val topLayer: Int)

    private data class CellKey(val gx: Int, val gy: Int)

    private data class CellSpan(val minLayer: Int, val maxLayer: Int)

    private data class TreeNode(val pos: Vec2, val radius: Double, val isTipLayersLeft: Int)
}
