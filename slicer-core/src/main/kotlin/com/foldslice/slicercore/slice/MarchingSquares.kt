package com.foldslice.slicercore.slice

import com.foldslice.slicercore.model.Vec2
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToLong

private const val INTERP_EPS: Double = 1e-12
private const val STITCH_QUANT_SCALE: Double = 1_000.0
private const val MASK_FULL: Int = 15
private const val MASK_BL_COMP: Int = 14
private const val MASK_BR_COMP: Int = 13
private const val MASK_TOP_COMP: Int = 11
private const val MASK_RIGHT_COMP: Int = 9
private const val MASK_TL_BIT: Int = 8
private const val MASK_TL_COMP: Int = 7

/**
 * Pure-Kotlin marching-squares iso-contour extractor with saddle disambiguation and polyline stitching.
 * Shared by both Gyroid TPMS infill generation and SDF-based polygon offset fallback.
 */
object MarchingSquares {
    fun extractIsoSegments(
        bounds: Rect2D,
        stepMm: Double,
        maxGridDimension: Int = 220,
        isoValue: Double = 0.0,
        field: (Double, Double) -> Double,
    ): List<Segment2D> {
        if (bounds.width <= 0.0 || bounds.height <= 0.0) {
            return emptyList()
        }
        val effectiveStep =
            maxOf(
                stepMm,
                bounds.width / maxGridDimension.toDouble(),
                bounds.height / maxGridDimension.toDouble(),
            )
        val nx = ceil(bounds.width / effectiveStep).toInt().coerceAtLeast(1)
        val ny = ceil(bounds.height / effectiveStep).toInt().coerceAtLeast(1)
        val dx = bounds.width / nx.toDouble()
        val dy = bounds.height / ny.toDouble()

        val values = DoubleArray((nx + 1) * (ny + 1))
        for (iy in 0..ny) {
            val y = bounds.minY + iy * dy
            val rowOffset = iy * (nx + 1)
            for (ix in 0..nx) {
                val x = bounds.minX + ix * dx
                values[rowOffset + ix] = field(x, y) - isoValue
            }
        }

        val segments = mutableListOf<Segment2D>()
        for (iy in 0 until ny) {
            val y0 = bounds.minY + iy * dy
            val y1 = y0 + dy
            val r0 = iy * (nx + 1)
            val r1 = (iy + 1) * (nx + 1)
            for (ix in 0 until nx) {
                val x0 = bounds.minX + ix * dx
                val x1 = x0 + dx
                val vBl = values[r0 + ix]
                val vBr = values[r0 + ix + 1]
                val vTr = values[r1 + ix + 1]
                val vTl = values[r1 + ix]
                val mask =
                    (if (vBl < 0.0) 1 else 0) or
                        (if (vBr < 0.0) 2 else 0) or
                        (if (vTr < 0.0) 4 else 0) or
                        (if (vTl < 0.0) MASK_TL_BIT else 0)
                if (mask == 0 || mask == MASK_FULL) {
                    continue
                }
                emitCellSegments(
                    mask = mask,
                    x0 = x0,
                    y0 = y0,
                    x1 = x1,
                    y1 = y1,
                    vBl = vBl,
                    vBr = vBr,
                    vTr = vTr,
                    vTl = vTl,
                    out = segments,
                )
            }
        }
        return segments
    }

    fun stitchSegmentsToPolylines(
        segments: List<Segment2D>,
        quantScale: Double = STITCH_QUANT_SCALE,
    ): Pair<List<List<Vec2>>, List<List<Vec2>>> {
        if (segments.isEmpty()) {
            return emptyList<List<Vec2>>() to emptyList()
        }
        val adj = mutableMapOf<GridPt, MutableList<Int>>()
        val used = BooleanArray(segments.size)

        for (i in segments.indices) {
            val seg = segments[i]
            val ka = GridPt.from(seg.a, quantScale)
            val kb = GridPt.from(seg.b, quantScale)
            if (ka == kb) {
                used[i] = true
                continue
            }
            adj.getOrPut(ka) { mutableListOf() } += i
            adj.getOrPut(kb) { mutableListOf() } += i
        }

        val closedLoops = mutableListOf<List<Vec2>>()
        val openChains = mutableListOf<List<Vec2>>()

        for (i in segments.indices) {
            if (used[i]) {
                continue
            }
            used[i] = true
            val first = segments[i]
            val chain = mutableListOf(first.a, first.b)

            // Extend forward from chain.last()
            extendChain(chain, adj, segments, used, quantScale, appendAtEnd = true)
            // Extend backward from chain.first()
            extendChain(chain, adj, segments, used, quantScale, appendAtEnd = false)

            val startKey = GridPt.from(chain.first(), quantScale)
            val endKey = GridPt.from(chain.last(), quantScale)
            if (chain.size >= 4 && startKey == endKey) {
                closedLoops += chain.dropLast(1)
            } else {
                openChains += chain
            }
        }

        return closedLoops to openChains
    }

    private fun extendChain(
        chain: MutableList<Vec2>,
        adj: Map<GridPt, MutableList<Int>>,
        segments: List<Segment2D>,
        used: BooleanArray,
        quantScale: Double,
        appendAtEnd: Boolean,
    ) {
        var keepExtending = true
        while (keepExtending) {
            val tip = if (appendAtEnd) chain.last() else chain.first()
            val tipKey = GridPt.from(tip, quantScale)
            val nextIdx = adj[tipKey]?.firstOrNull { !used[it] } ?: -1
            if (nextIdx < 0) {
                keepExtending = false
            } else {
                used[nextIdx] = true
                val seg = segments[nextIdx]
                val nextPt = if (GridPt.from(seg.a, quantScale) == tipKey) seg.b else seg.a
                if (appendAtEnd) {
                    chain += nextPt
                } else {
                    chain.add(0, nextPt)
                }
            }
        }
    }

    private fun emitCellSegments(
        mask: Int,
        x0: Double,
        y0: Double,
        x1: Double,
        y1: Double,
        vBl: Double,
        vBr: Double,
        vTr: Double,
        vTl: Double,
        out: MutableList<Segment2D>,
    ) {
        val bottom = Vec2(lerpCoord(x0, x1, vBl, vBr), y0)
        val right = Vec2(x1, lerpCoord(y0, y1, vBr, vTr))
        val top = Vec2(lerpCoord(x0, x1, vTl, vTr), y1)
        val left = Vec2(x0, lerpCoord(y0, y1, vBl, vTl))

        when (mask) {
            1, MASK_BL_COMP -> out += Segment2D(left, bottom)
            2, MASK_BR_COMP -> out += Segment2D(bottom, right)
            3, 12 -> out += Segment2D(left, right)
            4, MASK_TOP_COMP -> out += Segment2D(right, top)
            6, MASK_RIGHT_COMP -> out += Segment2D(bottom, top)
            MASK_TL_COMP, MASK_TL_BIT -> out += Segment2D(left, top)
            5 -> {
                val centerNeg = (vBl + vBr + vTr + vTl) * 0.25 < 0.0
                if (centerNeg) {
                    out += Segment2D(left, top)
                    out += Segment2D(bottom, right)
                } else {
                    out += Segment2D(left, bottom)
                    out += Segment2D(right, top)
                }
            }
            10 -> {
                val centerNeg = (vBl + vBr + vTr + vTl) * 0.25 < 0.0
                if (centerNeg) {
                    out += Segment2D(left, bottom)
                    out += Segment2D(right, top)
                } else {
                    out += Segment2D(left, top)
                    out += Segment2D(bottom, right)
                }
            }
        }
    }

    private fun lerpCoord(
        c0: Double,
        c1: Double,
        v0: Double,
        v1: Double,
    ): Double {
        val denom = v1 - v0
        if (abs(denom) <= INTERP_EPS) {
            return (c0 + c1) * 0.5
        }
        val t = (-v0 / denom).coerceIn(0.0, 1.0)
        return c0 + (c1 - c0) * t
    }

    private data class GridPt(
        val x: Long,
        val y: Long,
    ) {
        companion object {
            fun from(
                p: Vec2,
                scale: Double,
            ): GridPt = GridPt((p.x * scale).roundToLong(), (p.y * scale).roundToLong())
        }
    }
}
