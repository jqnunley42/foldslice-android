package com.foldslice.slicercore.slice

import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.Vec2
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min

private const val MIN_STROKE_AREA_DIFF_MM2: Double = 0.08
private const val MIN_LINE_WIDTH_FLOOR_MM: Double = 0.12
private const val MIN_THIN_WALL_WIDTH_FLOOR_MM: Double = 0.15
private const val MIN_SCAN_STEP_MM: Double = 0.15
private const val MAX_SCAN_STEP_MM: Double = 0.40
private const val MAX_SCAN_STEPS_PER_BAND: Int = 250
private const val SCAN_LINK_FACTOR: Double = 2.6
private const val ANGLE_BINS: Int = 180
private const val RAD_TO_DEG: Double = 180.0 / PI
private const val ENDPOINT_EXTEND_FACTOR: Double = 0.5
private const val THIN_WALL_REL_MIN_WIDTH: Double = 0.5
private const val GAP_FILL_REL_MIN_WIDTH: Double = 0.25
private const val MIN_STROKE_LENGTH_FACTOR: Double = 0.75
private const val MIN_STROKE_LENGTH_FLOOR_MM: Double = 0.30
private const val MIN_EDGE_LEN_EPS_MM: Double = 1e-4

data class VariableWidthPoint(val pos: Vec2, val lineWidthMm: Double)

data class VariableWidthStroke(val points: List<VariableWidthPoint>) {
    val totalLengthMm: Double
        get() {
            var sum = 0.0
            for (i in 0 until points.size - 1) {
                sum += points[i].pos.distanceTo(points[i + 1].pos)
            }
            return sum
        }
}

data class ThinWallDecomposition(val thickCoreRegions: List<PolygonRegion2D>, val thinWallStrokes: List<VariableWidthStroke>)

/**
 * Pure-Kotlin Arachne-style variable-width thin-wall detector and inter-wall gap-fill generator
 * using morphological opening and dominant-axis perpendicular chord pairing.
 */
object ThinWallGenerator {
    fun decomposeArachneThinWalls(region: PolygonRegion2D, config: SlicerConfig): ThinWallDecomposition {
        if (!config.arachneThinWallsEnabled) {
            return ThinWallDecomposition(listOf(region), emptyList())
        }
        val outerW = config.outerWallLineWidthMm.coerceAtLeast(MIN_THIN_WALL_WIDTH_FLOOR_MM)
        val minLineW = max(MIN_THIN_WALL_WIDTH_FLOOR_MM, outerW * THIN_WALL_REL_MIN_WIDTH)
        val minDetectW = minLineW * THIN_WALL_REL_MIN_WIDTH
        val maxDetectW = outerW * 2.0

        val eroded = PolygonOffsetter.offsetRegion(region, -outerW)
        if (eroded.isEmpty()) {
            val strokes =
                extractThinStrokes(
                    bands = listOf(region),
                    minDetectWidthMm = minDetectW,
                    maxDetectWidthMm = maxDetectW,
                    minEmitWidthMm = minLineW,
                    maxEmitWidthMm = maxDetectW,
                )
            return if (strokes.isNotEmpty()) {
                ThinWallDecomposition(emptyList(), strokes)
            } else {
                ThinWallDecomposition(listOf(region), emptyList())
            }
        }

        val opened = PolygonOffsetter.offsetRegions(eroded, outerW)
        val regionArea = abs(region.netArea)
        val openedArea = opened.sumOf { abs(it.netArea) }
        if (regionArea - openedArea < MIN_STROKE_AREA_DIFF_MM2) {
            return ThinWallDecomposition(listOf(region), emptyList())
        }

        val thinBands = IntegerPolygonClipper.differenceRegions(listOf(region), opened)
        if (thinBands.isEmpty()) {
            return ThinWallDecomposition(listOf(region), emptyList())
        }

        val strokes =
            extractThinStrokes(
                bands = thinBands,
                minDetectWidthMm = minDetectW,
                maxDetectWidthMm = maxDetectW,
                minEmitWidthMm = minLineW,
                maxEmitWidthMm = maxDetectW,
            )
        return if (strokes.isEmpty()) {
            ThinWallDecomposition(listOf(region), emptyList())
        } else {
            ThinWallDecomposition(opened, strokes)
        }
    }

    fun generateGapFill(coreRegions: List<PolygonRegion2D>, config: SlicerConfig): List<VariableWidthStroke> {
        if (!config.gapFillEnabled || coreRegions.isEmpty()) {
            return emptyList()
        }
        val innerW = config.innerWallLineWidthMm.coerceAtLeast(MIN_LINE_WIDTH_FLOOR_MM)
        val minDetectW = max(MIN_LINE_WIDTH_FLOOR_MM, innerW * GAP_FILL_REL_MIN_WIDTH)
        val maxDetectW = innerW * 2.0

        val eroded = PolygonOffsetter.offsetRegions(coreRegions, -innerW * 0.5)
        if (eroded.isEmpty()) {
            return extractThinStrokes(
                bands = coreRegions,
                minDetectWidthMm = minDetectW,
                maxDetectWidthMm = maxDetectW,
                minEmitWidthMm = minDetectW,
                maxEmitWidthMm = maxDetectW,
            )
        }

        val opened = PolygonOffsetter.offsetRegions(eroded, innerW * 0.5)
        val coreArea = coreRegions.sumOf { abs(it.netArea) }
        val openedArea = opened.sumOf { abs(it.netArea) }
        if (coreArea - openedArea < MIN_STROKE_AREA_DIFF_MM2) {
            return emptyList()
        }

        val gapSlivers = IntegerPolygonClipper.differenceRegions(coreRegions, opened)
        if (gapSlivers.isEmpty()) {
            return emptyList()
        }
        return extractThinStrokes(
            bands = gapSlivers,
            minDetectWidthMm = minDetectW,
            maxDetectWidthMm = maxDetectW,
            minEmitWidthMm = minDetectW,
            maxEmitWidthMm = maxDetectW,
        )
    }

    private fun extractThinStrokes(
        bands: List<PolygonRegion2D>,
        minDetectWidthMm: Double,
        maxDetectWidthMm: Double,
        minEmitWidthMm: Double,
        maxEmitWidthMm: Double,
    ): List<VariableWidthStroke> {
        val strokes = mutableListOf<VariableWidthStroke>()
        val minStrokeLen = max(MIN_STROKE_LENGTH_FLOOR_MM, minEmitWidthMm * MIN_STROKE_LENGTH_FACTOR)

        for (band in bands) {
            val dominantDeg = findDominantAxisDeg(band)
            val scanAngleDeg = dominantDeg + 90.0
            val bandBounds = band.bounds
            val maxSpan = max(bandBounds.width, bandBounds.height)
            val stepMm =
                max(
                    min(MAX_SCAN_STEP_MM, max(MIN_SCAN_STEP_MM, minEmitWidthMm * 0.6)),
                    maxSpan / MAX_SCAN_STEPS_PER_BAND.toDouble(),
                )
            val scanlines = PolygonClipper.generateParallelScanlines(bandBounds, scanAngleDeg, stepMm)
            if (scanlines.isEmpty()) {
                continue
            }

            val samplesByScan = ArrayList<List<MidSample>>(scanlines.size)
            for (line in scanlines) {
                val intervals = PolygonClipper.segmentInsideIntervals(line.a, line.b, band)
                if (intervals.isEmpty()) {
                    samplesByScan.add(emptyList())
                    continue
                }
                val ab = line.b - line.a
                val len = ab.length
                val row = mutableListOf<MidSample>()
                for (iv in intervals) {
                    val width = (iv.end - iv.start) * len
                    if (width >= minDetectWidthMm && width < maxDetectWidthMm) {
                        val mid = line.a + ab * ((iv.start + iv.end) * 0.5)
                        row += MidSample(mid, width.coerceIn(minEmitWidthMm, maxEmitWidthMm))
                    }
                }
                samplesByScan += row
            }

            val rawStrokes = chainSamplesAcrossScans(samplesByScan, maxLinkDistMm = stepMm * SCAN_LINK_FACTOR)
            for (strokePts in rawStrokes) {
                val extended = extendStrokeEndsInsideBand(strokePts, band, stepMm * ENDPOINT_EXTEND_FACTOR)
                val stroke = VariableWidthStroke(extended)
                if (stroke.points.size >= 2 && stroke.totalLengthMm >= minStrokeLen) {
                    strokes += stroke
                }
            }
        }
        return strokes
    }

    private fun findDominantAxisDeg(region: PolygonRegion2D): Double {
        val bins = DoubleArray(ANGLE_BINS)
        val loops = listOf(region.outer) + region.holes
        for (loop in loops) {
            for (i in loop.indices) {
                val a = loop[i]
                val b = loop[(i + 1) % loop.size]
                val d = b - a
                val len = d.length
                if (len < MIN_EDGE_LEN_EPS_MM) continue
                var deg = atan2(d.y, d.x) * RAD_TO_DEG
                while (deg < 0.0) deg += 180.0
                while (deg >= 180.0) deg -= 180.0
                val bin = deg.toInt().coerceIn(0, ANGLE_BINS - 1)
                bins[bin] += len
            }
        }
        var bestBin = 0
        var bestWeight = -1.0
        for (i in bins.indices) {
            if (bins[i] > bestWeight) {
                bestWeight = bins[i]
                bestBin = i
            }
        }
        return bestBin.toDouble()
    }

    private fun chainSamplesAcrossScans(samplesByScan: List<List<MidSample>>, maxLinkDistMm: Double): List<List<VariableWidthPoint>> {
        val activeChains = mutableListOf<MutableList<VariableWidthPoint>>()
        val finishedChains = mutableListOf<List<VariableWidthPoint>>()
        val maxLinkSq = maxLinkDistMm * maxLinkDistMm

        for (row in samplesByScan) {
            if (row.isEmpty()) {
                finishedChains += activeChains
                activeChains.clear()
                continue
            }
            val matchedChain = BooleanArray(activeChains.size)
            val matchedSample = BooleanArray(row.size)

            // Greedy closest-pair matching between previous scan tips and current scan midpoints
            var keepMatching = true
            while (keepMatching) {
                var bestCi = -1
                var bestSi = -1
                var bestDistSq = maxLinkSq
                for (ci in activeChains.indices) {
                    if (matchedChain[ci]) continue
                    val tip = activeChains[ci].last().pos
                    for (si in row.indices) {
                        if (matchedSample[si]) continue
                        val dSq = tip.distanceSquaredTo(row[si].pos)
                        if (dSq <= bestDistSq) {
                            bestDistSq = dSq
                            bestCi = ci
                            bestSi = si
                        }
                    }
                }
                if (bestCi < 0) {
                    keepMatching = false
                } else {
                    matchedChain[bestCi] = true
                    matchedSample[bestSi] = true
                    val sample = row[bestSi]
                    activeChains[bestCi] += VariableWidthPoint(sample.pos, sample.widthMm)
                }
            }

            val nextActive = mutableListOf<MutableList<VariableWidthPoint>>()
            for (ci in activeChains.indices) {
                if (matchedChain[ci]) {
                    nextActive += activeChains[ci]
                } else {
                    finishedChains += activeChains[ci]
                }
            }
            for (si in row.indices) {
                if (!matchedSample[si]) {
                    val sample = row[si]
                    nextActive += mutableListOf(VariableWidthPoint(sample.pos, sample.widthMm))
                }
            }
            activeChains.clear()
            activeChains += nextActive
        }
        finishedChains += activeChains
        return finishedChains
    }

    private fun extendStrokeEndsInsideBand(
        pts: List<VariableWidthPoint>,
        band: PolygonRegion2D,
        extendMm: Double,
    ): List<VariableWidthPoint> {
        if (pts.size < 2 || extendMm <= 0.0) {
            return pts
        }
        val out = pts.toMutableList()
        val startDir = (out[0].pos - out[1].pos).normalized()
        val extStart = out[0].pos + startDir * extendMm
        if (Polygon2D.pointInRegion(extStart, band)) {
            out[0] = VariableWidthPoint(extStart, out[0].lineWidthMm)
        }
        val last = out.lastIndex
        val endDir = (out[last].pos - out[last - 1].pos).normalized()
        val extEnd = out[last].pos + endDir * extendMm
        if (Polygon2D.pointInRegion(extEnd, band)) {
            out[last] = VariableWidthPoint(extEnd, out[last].lineWidthMm)
        }
        return out
    }

    private data class MidSample(val pos: Vec2, val widthMm: Double)
}
