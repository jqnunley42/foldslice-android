package com.foldslice.viewport3d.gl

import com.foldslice.slicercore.model.MoveType
import com.foldslice.slicercore.model.SlicedPlate
import com.foldslice.slicercore.model.ToolpathBuffer

/**
 * Interleaved `x, y, z, r, g, b, a` VBO payload packed from a [SlicedPlate].
 *
 * Precomputes both travel-included and travel-excluded vertex arrays with monotonic per-layer
 * exclusive vertex indices so rendering `[0..selectedLayer]` is an O(1) zero-allocation
 * `glDrawArrays(GL_LINES, 0, count)` call.
 */
data class PackedToolpathGeometry(
    val vertexData: FloatArray,
    val layerEndVertexExclusive: IntArray,
    val layerNoTravelVertexData: FloatArray,
    val layerNoTravelEndVertexExclusive: IntArray,
    val colorMode: ToolpathColorMode = ToolpathColorMode.FEATURE_TYPE,
    val minMetricValue: Float = 0.0f,
    val maxMetricValue: Float = 0.0f,
) {
    val totalVertexCount: Int
        get() = vertexData.size / ToolpathBufferBuilder.FLOATS_PER_VERTEX

    val totalNoTravelVertexCount: Int
        get() = layerNoTravelVertexData.size / ToolpathBufferBuilder.FLOATS_PER_VERTEX

    val layerCount: Int
        get() = layerEndVertexExclusive.size

    fun endVertexForLayer(selectedLayerIndex: Int, includeTravel: Boolean): Int {
        val ends = if (includeTravel) layerEndVertexExclusive else layerNoTravelEndVertexExclusive
        if (ends.isEmpty() || selectedLayerIndex < 0) {
            return 0
        }
        return ends[selectedLayerIndex.coerceAtMost(ends.lastIndex)]
    }

    fun startVertexForLayer(selectedLayerIndex: Int, includeTravel: Boolean): Int {
        if (selectedLayerIndex <= 0) {
            return 0
        }
        val ends = if (includeTravel) layerEndVertexExclusive else layerNoTravelEndVertexExclusive
        if (ends.isEmpty()) {
            return 0
        }
        return ends[(selectedLayerIndex - 1).coerceAtMost(ends.lastIndex)]
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PackedToolpathGeometry) return false
        return vertexData.contentEquals(other.vertexData) &&
            layerEndVertexExclusive.contentEquals(other.layerEndVertexExclusive) &&
            layerNoTravelVertexData.contentEquals(other.layerNoTravelVertexData) &&
            layerNoTravelEndVertexExclusive.contentEquals(other.layerNoTravelEndVertexExclusive) &&
            colorMode == other.colorMode &&
            minMetricValue == other.minMetricValue &&
            maxMetricValue == other.maxMetricValue
    }

    override fun hashCode(): Int {
        var result = vertexData.contentHashCode()
        result = 31 * result + layerEndVertexExclusive.contentHashCode()
        result = 31 * result + layerNoTravelVertexData.contentHashCode()
        result = 31 * result + layerNoTravelEndVertexExclusive.contentHashCode()
        result = 31 * result + colorMode.hashCode()
        result = 31 * result + minMetricValue.hashCode()
        result = 31 * result + maxMetricValue.hashCode()
        return result
    }
}

/**
 * Pure-Kotlin packer converting primitive [ToolpathBuffer] arrays on a [SlicedPlate] into
 * interleaved `GL_LINES` vertex arrays without per-segment object allocations.
 */
object ToolpathBufferBuilder {
    const val FLOATS_PER_VERTEX: Int = 7
    const val VERTICES_PER_SEGMENT: Int = 2
    const val FLOATS_PER_SEGMENT: Int = FLOATS_PER_VERTEX * VERTICES_PER_SEGMENT
    const val BYTES_PER_FLOAT: Int = 4
    const val STRIDE_BYTES: Int = FLOATS_PER_VERTEX * BYTES_PER_FLOAT

    private const val ENDPOINTS_PER_SEGMENT: Int = 6
    private const val METRIC_RANGE_EPSILON: Float = 1e-5f
    private const val UNIFORM_METRIC_NORM: Float = 0.5f
    private const val RGBA_CHANNEL_COUNT: Int = 4

    private const val COLOR_OUTER_WALL_HEX: Int = 0xFF7043
    private const val COLOR_INNER_WALL_HEX: Int = 0xFFCA28
    private const val COLOR_TOP_BOTTOM_SKIN_HEX: Int = 0xEF5350
    private const val COLOR_SPARSE_INFILL_HEX: Int = 0xAB47BC
    private const val COLOR_SUPPORT_HEX: Int = 0x26A69A
    private const val COLOR_SKIRT_BRIM_HEX: Int = 0x29B6F6
    private const val COLOR_PRIME_TOWER_HEX: Int = 0xFFA726
    private const val COLOR_TRAVEL_HEX: Int = 0x4DD0E1
    private const val TRAVEL_ALPHA: Float = 0.38f
    private const val OPAQUE_ALPHA: Float = 1.0f

    private const val GRADIENT_STOP_BLUE_HEX: Int = 0x1E6BFF
    private const val GRADIENT_STOP_CYAN_HEX: Int = 0x00E5FF
    private const val GRADIENT_STOP_GREEN_HEX: Int = 0x2EE66B
    private const val GRADIENT_STOP_AMBER_HEX: Int = 0xFFB300
    private const val GRADIENT_STOP_RED_HEX: Int = 0xFF2E2E
    private const val GRADIENT_SEGMENT_COUNT: Int = 4

    private const val BYTE_MASK: Int = 0xFF
    private const val RED_SHIFT: Int = 16
    private const val GREEN_SHIFT: Int = 8
    private const val CHANNEL_MAX: Float = 255.0f

    private val OUTER_WALL_RGBA: FloatArray = rgbHexToRgba(COLOR_OUTER_WALL_HEX, OPAQUE_ALPHA)
    private val INNER_WALL_RGBA: FloatArray = rgbHexToRgba(COLOR_INNER_WALL_HEX, OPAQUE_ALPHA)
    private val TOP_BOTTOM_SKIN_RGBA: FloatArray = rgbHexToRgba(COLOR_TOP_BOTTOM_SKIN_HEX, OPAQUE_ALPHA)
    private val SPARSE_INFILL_RGBA: FloatArray = rgbHexToRgba(COLOR_SPARSE_INFILL_HEX, OPAQUE_ALPHA)
    private val SUPPORT_RGBA: FloatArray = rgbHexToRgba(COLOR_SUPPORT_HEX, OPAQUE_ALPHA)
    private val SKIRT_BRIM_RGBA: FloatArray = rgbHexToRgba(COLOR_SKIRT_BRIM_HEX, OPAQUE_ALPHA)
    private val PRIME_TOWER_RGBA: FloatArray = rgbHexToRgba(COLOR_PRIME_TOWER_HEX, OPAQUE_ALPHA)
    private val TRAVEL_RGBA: FloatArray = rgbHexToRgba(COLOR_TRAVEL_HEX, TRAVEL_ALPHA)

    private val THERMAL_STOPS_RGB: Array<FloatArray> =
        arrayOf(
            rgbHexToRgb(GRADIENT_STOP_BLUE_HEX),
            rgbHexToRgb(GRADIENT_STOP_CYAN_HEX),
            rgbHexToRgb(GRADIENT_STOP_GREEN_HEX),
            rgbHexToRgb(GRADIENT_STOP_AMBER_HEX),
            rgbHexToRgb(GRADIENT_STOP_RED_HEX),
        )

    /**
     * Returns a defensive copy of the RGBA `[r, g, b, a]` legend color for [moveType].
     */
    fun colorRgba(moveType: MoveType): FloatArray = internalColorRgba(moveType).copyOf()

    /**
     * Evaluates the perceptual blue -> cyan -> green -> amber -> red thermal gradient at [normalizedT] in `[0, 1]`.
     */
    fun thermalColorRgba(normalizedT: Float): FloatArray {
        val out = FloatArray(RGBA_CHANNEL_COUNT)
        writeThermalColor(normalizedT, out)
        return out
    }

    /**
     * Packs all layers of [plate] directly from [SlicedPlate.toolpathBuffer] into a
     * [PackedToolpathGeometry] ready for GPU VBO upload.
     * Non-finite segment coordinates are skipped so corrupt segments cannot poison GL buffers.
     */
    fun build(plate: SlicedPlate, colorMode: ToolpathColorMode = ToolpathColorMode.FEATURE_TYPE): PackedToolpathGeometry {
        val buffer = plate.toolpathBuffer
        val layerCount = buffer.layerCount
        if (layerCount == 0) {
            return PackedToolpathGeometry(
                vertexData = FloatArray(0),
                layerEndVertexExclusive = IntArray(0),
                layerNoTravelVertexData = FloatArray(0),
                layerNoTravelEndVertexExclusive = IntArray(0),
                colorMode = colorMode,
                minMetricValue = 0.0f,
                maxMetricValue = 0.0f,
            )
        }

        val endpoints = buffer.endpointsMm
        val layerEndSegments = buffer.layerEndSegmentExclusive
        val metricArray = metricArrayForMode(buffer, colorMode)
        val totalSegmentsAvailable = buffer.segmentCount

        val stats = measureBuffer(buffer, endpoints, layerEndSegments, metricArray, layerCount, totalSegmentsAvailable)
        val metricSpan = stats.maxMetricValue - stats.minMetricValue

        val allVertices = FloatArray(stats.allSegmentCount * FLOATS_PER_SEGMENT)
        val noTravelVertices = FloatArray(stats.extrusionSegmentCount * FLOATS_PER_SEGMENT)
        val layerEndsAll = IntArray(layerCount)
        val layerEndsNoTravel = IntArray(layerCount)
        val thermalScratch = FloatArray(RGBA_CHANNEL_COUNT)

        var allFloatOffset = 0
        var noTravelFloatOffset = 0
        var segCursor = 0

        for (layerIdx in 0 until layerCount) {
            val segEnd = layerEndSegments[layerIdx].coerceIn(segCursor, totalSegmentsAvailable)
            for (segIdx in segCursor until segEnd) {
                if (!isFiniteSegmentAt(endpoints, segIdx)) {
                    continue
                }
                val moveType = buffer.moveTypeAt(segIdx)
                val color = resolveSegmentColor(moveType, metricArray, segIdx, stats, metricSpan, thermalScratch)
                allFloatOffset = writeSegmentAt(allVertices, allFloatOffset, endpoints, segIdx, color)
                if (moveType != MoveType.TRAVEL) {
                    noTravelFloatOffset = writeSegmentAt(noTravelVertices, noTravelFloatOffset, endpoints, segIdx, color)
                }
            }
            layerEndsAll[layerIdx] = allFloatOffset / FLOATS_PER_VERTEX
            layerEndsNoTravel[layerIdx] = noTravelFloatOffset / FLOATS_PER_VERTEX
            segCursor = segEnd
        }

        return PackedToolpathGeometry(
            vertexData = allVertices,
            layerEndVertexExclusive = layerEndsAll,
            layerNoTravelVertexData = noTravelVertices,
            layerNoTravelEndVertexExclusive = layerEndsNoTravel,
            colorMode = colorMode,
            minMetricValue = stats.minMetricValue,
            maxMetricValue = stats.maxMetricValue,
        )
    }

    private class BufferStats(
        val allSegmentCount: Int,
        val extrusionSegmentCount: Int,
        val hasMetricRange: Boolean,
        val minMetricValue: Float,
        val maxMetricValue: Float,
    )

    private fun measureBuffer(
        buffer: ToolpathBuffer,
        endpoints: FloatArray,
        layerEndSegments: IntArray,
        metricArray: FloatArray?,
        layerCount: Int,
        totalSegmentsAvailable: Int,
    ): BufferStats {
        var allSegmentCount = 0
        var extrusionSegmentCount = 0
        var minMetric = Float.POSITIVE_INFINITY
        var maxMetric = Float.NEGATIVE_INFINITY
        var segCursor = 0

        for (layerIdx in 0 until layerCount) {
            val segEnd = layerEndSegments[layerIdx].coerceIn(segCursor, totalSegmentsAvailable)
            for (segIdx in segCursor until segEnd) {
                if (!isFiniteSegmentAt(endpoints, segIdx)) {
                    continue
                }
                allSegmentCount += 1
                val isExtrusion = buffer.moveTypeAt(segIdx) != MoveType.TRAVEL
                if (isExtrusion) {
                    extrusionSegmentCount += 1
                    val value = metricArray?.get(segIdx)
                    if (value != null && value.isFinite()) {
                        minMetric = minOf(minMetric, value)
                        maxMetric = maxOf(maxMetric, value)
                    }
                }
            }
            segCursor = segEnd
        }

        val hasMetricRange = metricArray != null && minMetric.isFinite() && maxMetric.isFinite()
        return BufferStats(
            allSegmentCount = allSegmentCount,
            extrusionSegmentCount = extrusionSegmentCount,
            hasMetricRange = hasMetricRange,
            minMetricValue = if (hasMetricRange) minMetric else 0.0f,
            maxMetricValue = if (hasMetricRange) maxMetric else 0.0f,
        )
    }

    private fun resolveSegmentColor(
        moveType: MoveType,
        metricArray: FloatArray?,
        segIdx: Int,
        stats: BufferStats,
        metricSpan: Float,
        thermalScratch: FloatArray,
    ): FloatArray {
        if (moveType == MoveType.TRAVEL) {
            return TRAVEL_RGBA
        }
        if (metricArray == null) {
            return internalColorRgba(moveType)
        }
        val normalized = normalizeMetric(metricArray[segIdx], stats.minMetricValue, metricSpan, stats.hasMetricRange)
        writeThermalColor(normalized, thermalScratch)
        return thermalScratch
    }

    private fun metricArrayForMode(buffer: ToolpathBuffer, colorMode: ToolpathColorMode): FloatArray? = when (colorMode) {
        ToolpathColorMode.FEATURE_TYPE -> null
        ToolpathColorMode.SPEED_MM_PER_S -> buffer.feedratesMmPerS
        ToolpathColorMode.VOLUMETRIC_FLOW_MM3_PER_S -> buffer.volumetricFlowsMm3PerS
    }

    private fun normalizeMetric(value: Float, minMetric: Float, metricSpan: Float, hasMetricRange: Boolean): Float {
        if (!hasMetricRange || !value.isFinite() || metricSpan <= METRIC_RANGE_EPSILON) {
            return UNIFORM_METRIC_NORM
        }
        return ((value - minMetric) / metricSpan).coerceIn(0.0f, 1.0f)
    }

    private fun writeThermalColor(normalizedT: Float, outRgba: FloatArray) {
        val clamped = if (normalizedT.isFinite()) normalizedT.coerceIn(0.0f, 1.0f) else UNIFORM_METRIC_NORM
        val scaled = clamped * GRADIENT_SEGMENT_COUNT
        val lowIndex = scaled.toInt().coerceIn(0, GRADIENT_SEGMENT_COUNT - 1)
        val highIndex = lowIndex + 1
        val frac = (scaled - lowIndex.toFloat()).coerceIn(0.0f, 1.0f)

        val lowRgb = THERMAL_STOPS_RGB[lowIndex]
        val highRgb = THERMAL_STOPS_RGB[highIndex]
        outRgba[0] = lowRgb[0] + (highRgb[0] - lowRgb[0]) * frac
        outRgba[1] = lowRgb[1] + (highRgb[1] - lowRgb[1]) * frac
        outRgba[2] = lowRgb[2] + (highRgb[2] - lowRgb[2]) * frac
        outRgba[3] = OPAQUE_ALPHA
    }

    private fun isFiniteSegmentAt(endpoints: FloatArray, segIdx: Int): Boolean {
        val base = segIdx * ENDPOINTS_PER_SEGMENT
        return endpoints[base].isFinite() &&
            endpoints[base + 1].isFinite() &&
            endpoints[base + 2].isFinite() &&
            endpoints[base + 3].isFinite() &&
            endpoints[base + 4].isFinite() &&
            endpoints[base + 5].isFinite()
    }

    private fun writeSegmentAt(target: FloatArray, startOffset: Int, endpoints: FloatArray, segIdx: Int, rgba: FloatArray): Int {
        val base = segIdx * ENDPOINTS_PER_SEGMENT
        var o = startOffset
        target[o++] = endpoints[base]
        target[o++] = endpoints[base + 1]
        target[o++] = endpoints[base + 2]
        target[o++] = rgba[0]
        target[o++] = rgba[1]
        target[o++] = rgba[2]
        target[o++] = rgba[3]

        target[o++] = endpoints[base + 3]
        target[o++] = endpoints[base + 4]
        target[o++] = endpoints[base + 5]
        target[o++] = rgba[0]
        target[o++] = rgba[1]
        target[o++] = rgba[2]
        target[o++] = rgba[3]
        return o
    }

    private fun internalColorRgba(moveType: MoveType): FloatArray = when (moveType) {
        MoveType.OUTER_WALL -> OUTER_WALL_RGBA
        MoveType.INNER_WALL -> INNER_WALL_RGBA
        MoveType.TOP_BOTTOM_SKIN -> TOP_BOTTOM_SKIN_RGBA
        MoveType.SPARSE_INFILL -> SPARSE_INFILL_RGBA
        MoveType.SUPPORT -> SUPPORT_RGBA
        MoveType.SKIRT_BRIM -> SKIRT_BRIM_RGBA
        MoveType.PRIME_TOWER -> PRIME_TOWER_RGBA
        MoveType.TRAVEL -> TRAVEL_RGBA
    }

    private fun rgbHexToRgb(rgbHex: Int): FloatArray = floatArrayOf(
        ((rgbHex shr RED_SHIFT) and BYTE_MASK) / CHANNEL_MAX,
        ((rgbHex shr GREEN_SHIFT) and BYTE_MASK) / CHANNEL_MAX,
        (rgbHex and BYTE_MASK) / CHANNEL_MAX,
    )

    private fun rgbHexToRgba(rgbHex: Int, alpha: Float): FloatArray {
        val r = ((rgbHex shr RED_SHIFT) and BYTE_MASK) / CHANNEL_MAX
        val g = ((rgbHex shr GREEN_SHIFT) and BYTE_MASK) / CHANNEL_MAX
        val b = (rgbHex and BYTE_MASK) / CHANNEL_MAX
        return floatArrayOf(r, g, b, alpha)
    }
}
