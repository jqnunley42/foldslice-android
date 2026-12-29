package com.foldslice.slicercore.infill

import com.foldslice.slicercore.model.InfillPattern
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.Vec2
import com.foldslice.slicercore.slice.Interval1D
import com.foldslice.slicercore.slice.MarchingSquares
import com.foldslice.slicercore.slice.Polygon2D
import com.foldslice.slicercore.slice.PolygonClipper
import com.foldslice.slicercore.slice.PolygonRegion2D
import com.foldslice.slicercore.slice.Rect2D
import com.foldslice.slicercore.slice.Segment2D
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private const val INV_SQRT_2: Double = 0.7071067811865476
private const val GYROID_AREA_FACTOR: Double = 2.83
private const val GYROID_MIN_STEP_MM: Double = 0.4
private const val GYROID_MAX_STEP_MM: Double = 2.0
private const val GYROID_MAX_GRID_DIM: Int = 220
private const val GYROID_CELLS_PER_WAVELENGTH: Double = 10.0
private const val MIN_INFILL_SEG_LEN_MM: Double = 0.01
private const val ZIGZAG_MAX_FACTOR: Double = 2.5
private const val CHAIN_JOIN_TOLERANCE_MM: Double = 0.02
private const val INTERVAL_END_EPS: Double = 1e-6
private const val FULL_COVERAGE_EPS: Double = 0.02

data class LayerInfillResult(val skinPaths: List<List<Vec2>>, val sparsePaths: List<List<Vec2>>)

object SkinAndInfillGenerator {
    fun generate(
        layerIndex: Int,
        zHeightMm: Double,
        allLayerRegions: List<List<PolygonRegion2D>>,
        coreRegions: List<PolygonRegion2D>,
        config: SlicerConfig,
    ): LayerInfillResult {
        if (coreRegions.isEmpty()) {
            return LayerInfillResult(emptyList(), emptyList())
        }
        val totalLayers = allLayerRegions.size
        val isBoundaryFullSolid =
            layerIndex < config.bottomShellLayers ||
                layerIndex >= totalLayers - config.topShellLayers

        val combinedBounds = mergeBounds(coreRegions)
        val skinAngle = if (layerIndex % 2 == 0) 45.0 else 135.0
        val skinSpacing = config.topSurfaceLineWidthMm.coerceAtLeast(0.1)

        if (isBoundaryFullSolid) {
            val scanlines = PolygonClipper.generateParallelScanlines(combinedBounds, skinAngle, skinSpacing)
            val clipped = PolygonClipper.clipLineSegmentsToRegions(scanlines, coreRegions)
            val paths = chainZigZag(clipped, coreRegions, skinSpacing * ZIGZAG_MAX_FACTOR)
            return LayerInfillResult(skinPaths = paths, sparsePaths = emptyList())
        }

        val neighborLayers = collectNeighborLayerRegions(layerIndex, allLayerRegions, config)
        val skinSegments = generateMixedSkinSegments(combinedBounds, skinAngle, skinSpacing, coreRegions, neighborLayers)
        val skinPaths = chainZigZag(skinSegments, coreRegions, skinSpacing * ZIGZAG_MAX_FACTOR)

        val sparsePaths =
            if (config.infillDensityPercent <= 0) {
                emptyList()
            } else {
                generateSparseInfill(
                    layerIndex = layerIndex,
                    zHeightMm = zHeightMm,
                    bounds = combinedBounds,
                    coreRegions = coreRegions,
                    neighborLayers = neighborLayers,
                    config = config,
                )
            }

        return LayerInfillResult(skinPaths = skinPaths, sparsePaths = sparsePaths)
    }

    private fun collectNeighborLayerRegions(
        layerIndex: Int,
        allLayerRegions: List<List<PolygonRegion2D>>,
        config: SlicerConfig,
    ): List<List<PolygonRegion2D>> {
        val neighbors = mutableListOf<List<PolygonRegion2D>>()
        val bottomStart = layerIndex - config.bottomShellLayers
        for (j in bottomStart until layerIndex) {
            neighbors += if (j in allLayerRegions.indices) allLayerRegions[j] else emptyList()
        }
        val topEnd = layerIndex + config.topShellLayers
        for (j in layerIndex + 1..topEnd) {
            neighbors += if (j in allLayerRegions.indices) allLayerRegions[j] else emptyList()
        }
        return neighbors
    }

    private fun generateMixedSkinSegments(
        bounds: Rect2D,
        angleDeg: Double,
        spacingMm: Double,
        coreRegions: List<PolygonRegion2D>,
        neighborLayers: List<List<PolygonRegion2D>>,
    ): List<Segment2D> {
        val lines = PolygonClipper.generateParallelScanlines(bounds, angleDeg, spacingMm)
        val out = mutableListOf<Segment2D>()
        for (line in lines) {
            val coreIvs = insideUnionIntervals(line.a, line.b, coreRegions)
            if (coreIvs.isEmpty()) {
                continue
            }
            val coveredBoth = intersectNeighborIntervals(line.a, line.b, coreIvs, neighborLayers)
            val skinIvs = PolygonClipper.subtractIntervals(coreIvs, coveredBoth)
            appendIntervalSegments(line, skinIvs, out)
        }
        return out
    }

    private fun generateSparseInfill(
        layerIndex: Int,
        zHeightMm: Double,
        bounds: Rect2D,
        coreRegions: List<PolygonRegion2D>,
        neighborLayers: List<List<PolygonRegion2D>>,
        config: SlicerConfig,
    ): List<List<Vec2>> {
        val density = (config.infillDensityPercent / 100.0).coerceIn(0.01, 1.0)
        val lineW = config.sparseInfillLineWidthMm.coerceAtLeast(0.1)

        return when (config.infillPattern) {
            InfillPattern.RECTILINEAR -> {
                val spacing = lineW / density
                val angle = if (layerIndex % 2 == 0) 45.0 else -45.0
                val segs = clipSparseLines(bounds, angle, spacing, 0.0, coreRegions, neighborLayers)
                chainZigZag(segs, coreRegions, spacing * ZIGZAG_MAX_FACTOR)
            }
            InfillPattern.GRID -> {
                // Two crossed line families per layer: double spacing to preserve target density.
                val spacing = 2.0 * lineW / density
                val segsA = clipSparseLines(bounds, 45.0, spacing, 0.0, coreRegions, neighborLayers)
                val segsB = clipSparseLines(bounds, -45.0, spacing, 0.0, coreRegions, neighborLayers)
                chainZigZag(segsA, coreRegions, spacing * ZIGZAG_MAX_FACTOR) +
                    chainZigZag(segsB, coreRegions, spacing * ZIGZAG_MAX_FACTOR)
            }
            InfillPattern.CUBIC -> {
                // Three 120-degree line families phase-shifted along Z form 3D tilted cube cells.
                val spacing = 3.0 * lineW / density
                val zShift = zHeightMm * INV_SQRT_2
                val paths = mutableListOf<List<Vec2>>()
                val familyAngles = doubleArrayOf(0.0, 120.0, 240.0)
                for (angle in familyAngles) {
                    val segs = clipSparseLines(bounds, angle, spacing, zShift, coreRegions, neighborLayers)
                    paths += chainZigZag(segs, coreRegions, spacing * ZIGZAG_MAX_FACTOR)
                }
                paths
            }
            InfillPattern.GYROID -> {
                val paths = mutableListOf<List<Vec2>>()
                for (region in coreRegions) {
                    paths +=
                        generateGyroidInfill(
                            zHeightMm = zHeightMm,
                            bounds = region.bounds,
                            lineWidthMm = lineW,
                            density = density,
                            coreRegions = listOf(region),
                            neighborLayers = neighborLayers,
                        )
                }
                paths
            }
        }
    }

    private fun clipSparseLines(
        bounds: Rect2D,
        angleDeg: Double,
        spacingMm: Double,
        phaseOffsetMm: Double,
        coreRegions: List<PolygonRegion2D>,
        neighborLayers: List<List<PolygonRegion2D>>,
    ): List<Segment2D> {
        val scanlines = PolygonClipper.generateParallelScanlines(bounds, angleDeg, spacingMm, phaseOffsetMm)
        val out = mutableListOf<Segment2D>()
        for (line in scanlines) {
            val coreIvs = insideUnionIntervals(line.a, line.b, coreRegions)
            if (coreIvs.isEmpty()) {
                continue
            }
            val sparseIvs = intersectNeighborIntervals(line.a, line.b, coreIvs, neighborLayers)
            appendIntervalSegments(line, sparseIvs, out)
        }
        return out
    }

    /**
     * Generates true 3D implicit gyroid infill (`sin(kx)cos(ky) + sin(ky)cos(kz) + sin(kz)cos(kx) = 0`)
     * via marching squares, stitched into smooth connected polylines and strictly clipped inside [coreRegions].
     */
    private fun generateGyroidInfill(
        zHeightMm: Double,
        bounds: Rect2D,
        lineWidthMm: Double,
        density: Double,
        coreRegions: List<PolygonRegion2D>,
        neighborLayers: List<List<PolygonRegion2D>>,
    ): List<List<Vec2>> {
        val wavelength = (GYROID_AREA_FACTOR * lineWidthMm / density).coerceAtLeast(lineWidthMm * 3.0)
        val k = 2.0 * PI / wavelength
        val step = (wavelength / GYROID_CELLS_PER_WAVELENGTH).coerceIn(GYROID_MIN_STEP_MM, GYROID_MAX_STEP_MM)
        val cosKz = cos(k * zHeightMm)
        val sinKz = sin(k * zHeightMm)

        val isoSegments =
            MarchingSquares.extractIsoSegments(
                bounds = bounds.expanded(step * 0.5),
                stepMm = step,
                maxGridDimension = GYROID_MAX_GRID_DIM,
                isoValue = 0.0,
            ) { x, y ->
                val kx = k * x
                val ky = k * y
                sin(kx) * cos(ky) + sin(ky) * cosKz + sinKz * cos(kx)
            }

        val (closedLoops, openChains) = MarchingSquares.stitchSegmentsToPolylines(isoSegments)
        val rawPolylines = mutableListOf<List<Vec2>>()
        for (loop in closedLoops) {
            if (loop.size >= 3) {
                rawPolylines += loop + loop.first()
            }
        }
        rawPolylines += openChains

        val clippedChains = mutableListOf<List<Vec2>>()
        for (poly in rawPolylines) {
            val coreChains = PolygonClipper.clipPolylineToRegions(poly, coreRegions)
            for (chain in coreChains) {
                clippedChains += filterChainToSparseInterior(chain, neighborLayers)
            }
        }
        return clippedChains.filter { it.size >= 2 }
    }

    private fun filterChainToSparseInterior(chain: List<Vec2>, neighborLayers: List<List<PolygonRegion2D>>): List<List<Vec2>> {
        if (neighborLayers.isEmpty()) {
            return listOf(chain)
        }
        val kept = mutableListOf<MutableList<Vec2>>()
        var active: MutableList<Vec2>? = null

        for (i in 0 until chain.size - 1) {
            val a = chain[i]
            val b = chain[i + 1]
            if (a.distanceTo(b) >= MIN_INFILL_SEG_LEN_MM) {
                val sparseIvs = intersectNeighborIntervals(a, b, listOf(Interval1D(0.0, 1.0)), neighborLayers)
                if (sparseIvs.isEmpty()) {
                    active = null
                } else {
                    active = appendSparseChainIntervals(a, b, sparseIvs, kept, active)
                }
            }
        }
        return kept
    }

    private fun appendSparseChainIntervals(
        a: Vec2,
        b: Vec2,
        sparseIvs: List<Interval1D>,
        kept: MutableList<MutableList<Vec2>>,
        initialActive: MutableList<Vec2>?,
    ): MutableList<Vec2>? {
        val ab = b - a
        var active = initialActive
        for (iv in sparseIvs) {
            val p0 = a + ab * iv.start
            val p1 = a + ab * iv.end
            val cur = active
            if (cur != null && cur.last().distanceTo(p0) <= CHAIN_JOIN_TOLERANCE_MM) {
                cur += p1
            } else {
                val fresh = mutableListOf(p0, p1)
                kept += fresh
                active = fresh
            }
            if (iv.end < 1.0 - INTERVAL_END_EPS) {
                active = null
            }
        }
        return active
    }

    private fun insideUnionIntervals(a: Vec2, b: Vec2, regions: List<PolygonRegion2D>): List<Interval1D> {
        if (regions.isEmpty()) {
            return emptyList()
        }
        val all = mutableListOf<Interval1D>()
        for (region in regions) {
            all += PolygonClipper.segmentInsideIntervals(a, b, region)
        }
        return PolygonClipper.unionIntervals(all)
    }

    private fun intersectNeighborIntervals(
        a: Vec2,
        b: Vec2,
        initial: List<Interval1D>,
        neighborLayers: List<List<PolygonRegion2D>>,
    ): List<Interval1D> {
        var remaining = initial
        for (layerRegions in neighborLayers) {
            if (remaining.isEmpty()) {
                return emptyList()
            }
            if (layerRegions.isEmpty()) {
                return emptyList()
            }
            val covered = insideUnionIntervals(a, b, layerRegions)
            remaining = PolygonClipper.intersectIntervals(remaining, covered)
        }
        return remaining
    }

    private fun appendIntervalSegments(line: Segment2D, intervals: List<Interval1D>, out: MutableList<Segment2D>) {
        val ab = line.b - line.a
        val len = ab.length
        for (iv in intervals) {
            if ((iv.end - iv.start) * len >= MIN_INFILL_SEG_LEN_MM) {
                out += Segment2D(line.a + ab * iv.start, line.a + ab * iv.end)
            }
        }
    }

    private fun chainZigZag(segments: List<Segment2D>, coreRegions: List<PolygonRegion2D>, maxLinkDistMm: Double): List<List<Vec2>> {
        if (segments.isEmpty()) {
            return emptyList()
        }
        val chains = mutableListOf<List<Vec2>>()
        var current = mutableListOf(segments[0].a, segments[0].b)
        for (i in 1 until segments.size) {
            val seg = segments[i]
            val tip = current.last()
            val dA = tip.distanceTo(seg.a)
            val dB = tip.distanceTo(seg.b)
            val (nextStart, nextEnd, dist) =
                if (dA <= dB) {
                    Triple(seg.a, seg.b, dA)
                } else {
                    Triple(seg.b, seg.a, dB)
                }
            val canConnect =
                dist <= maxLinkDistMm &&
                    linkStaysInsideCore(tip, nextStart, coreRegions)
            if (canConnect) {
                current += nextStart
                current += nextEnd
            } else {
                chains += current
                current = mutableListOf(nextStart, nextEnd)
            }
        }
        chains += current
        return chains
    }

    private fun linkStaysInsideCore(a: Vec2, b: Vec2, coreRegions: List<PolygonRegion2D>): Boolean {
        if (a.distanceTo(b) < MIN_INFILL_SEG_LEN_MM) {
            return true
        }
        val mid = (a + b) * 0.5
        if (coreRegions.none { Polygon2D.pointInRegion(mid, it) }) {
            return false
        }
        val ivs = insideUnionIntervals(a, b, coreRegions)
        return ivs.size == 1 && ivs[0].start <= FULL_COVERAGE_EPS && ivs[0].end >= 1.0 - FULL_COVERAGE_EPS
    }

    private fun mergeBounds(regions: List<PolygonRegion2D>): Rect2D {
        var minX = regions[0].bounds.minX
        var minY = regions[0].bounds.minY
        var maxX = regions[0].bounds.maxX
        var maxY = regions[0].bounds.maxY
        for (i in 1 until regions.size) {
            val b = regions[i].bounds
            if (b.minX < minX) minX = b.minX
            if (b.minY < minY) minY = b.minY
            if (b.maxX > maxX) maxX = b.maxX
            if (b.maxY > maxY) maxY = b.maxY
        }
        return Rect2D(minX, minY, maxX, maxY)
    }
}
