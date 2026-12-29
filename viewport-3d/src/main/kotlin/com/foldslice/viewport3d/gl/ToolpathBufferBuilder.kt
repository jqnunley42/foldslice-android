package com.foldslice.viewport3d.gl

import com.foldslice.slicercore.model.MoveType
import com.foldslice.slicercore.model.SlicedLayer
import com.foldslice.slicercore.model.SlicedPlate
import com.foldslice.slicercore.model.ToolpathSegment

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
) {
    val totalVertexCount: Int
        get() = vertexData.size / ToolpathBufferBuilder.FLOATS_PER_VERTEX

    val totalNoTravelVertexCount: Int
        get() = layerNoTravelVertexData.size / ToolpathBufferBuilder.FLOATS_PER_VERTEX

    val layerCount: Int
        get() = layerEndVertexExclusive.size

    fun endVertexForLayer(
        selectedLayerIndex: Int,
        includeTravel: Boolean,
    ): Int {
        val ends = if (includeTravel) layerEndVertexExclusive else layerNoTravelEndVertexExclusive
        if (ends.isEmpty() || selectedLayerIndex < 0) {
            return 0
        }
        return ends[selectedLayerIndex.coerceAtMost(ends.lastIndex)]
    }

    fun startVertexForLayer(
        selectedLayerIndex: Int,
        includeTravel: Boolean,
    ): Int {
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
            layerNoTravelEndVertexExclusive.contentEquals(other.layerNoTravelEndVertexExclusive)
    }

    override fun hashCode(): Int {
        var result = vertexData.contentHashCode()
        result = 31 * result + layerEndVertexExclusive.contentHashCode()
        result = 31 * result + layerNoTravelVertexData.contentHashCode()
        result = 31 * result + layerNoTravelEndVertexExclusive.contentHashCode()
        return result
    }
}

/**
 * Pure-Kotlin packer converting [SlicedPlate] toolpath segments into interleaved `GL_LINES`
 * vertex arrays with feature-type colors matching the UI legend.
 */
object ToolpathBufferBuilder {
    const val FLOATS_PER_VERTEX: Int = 7
    const val VERTICES_PER_SEGMENT: Int = 2
    const val FLOATS_PER_SEGMENT: Int = FLOATS_PER_VERTEX * VERTICES_PER_SEGMENT
    const val BYTES_PER_FLOAT: Int = 4
    const val STRIDE_BYTES: Int = FLOATS_PER_VERTEX * BYTES_PER_FLOAT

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

    /**
     * Returns a defensive copy of the RGBA `[r, g, b, a]` legend color for [moveType].
     */
    fun colorRgba(moveType: MoveType): FloatArray = internalColorRgba(moveType).copyOf()

    /**
     * Packs all layers of [plate] into a [PackedToolpathGeometry] ready for GPU VBO upload.
     * Non-finite segment coordinates are skipped so corrupt segments cannot poison GL buffers.
     */
    fun build(plate: SlicedPlate): PackedToolpathGeometry {
        val orderedLayers = sortedLayers(plate.layers)
        if (orderedLayers.isEmpty()) {
            return PackedToolpathGeometry(
                vertexData = FloatArray(0),
                layerEndVertexExclusive = IntArray(0),
                layerNoTravelVertexData = FloatArray(0),
                layerNoTravelEndVertexExclusive = IntArray(0),
            )
        }

        var allSegmentCount = 0
        var extrusionSegmentCount = 0
        for (layer in orderedLayers) {
            for (seg in layer.segments) {
                if (!isFiniteSegment(seg)) {
                    continue
                }
                allSegmentCount += 1
                if (seg.moveType != MoveType.TRAVEL) {
                    extrusionSegmentCount += 1
                }
            }
        }

        val allVertices = FloatArray(allSegmentCount * FLOATS_PER_SEGMENT)
        val noTravelVertices = FloatArray(extrusionSegmentCount * FLOATS_PER_SEGMENT)
        val layerEndsAll = IntArray(orderedLayers.size)
        val layerEndsNoTravel = IntArray(orderedLayers.size)

        var allFloatOffset = 0
        var noTravelFloatOffset = 0

        for (layerIdx in orderedLayers.indices) {
            val layer = orderedLayers[layerIdx]
            for (seg in layer.segments) {
                if (!isFiniteSegment(seg)) {
                    continue
                }
                val color = internalColorRgba(seg.moveType)
                allFloatOffset = writeSegment(allVertices, allFloatOffset, seg, color)
                if (seg.moveType != MoveType.TRAVEL) {
                    noTravelFloatOffset = writeSegment(noTravelVertices, noTravelFloatOffset, seg, color)
                }
            }
            layerEndsAll[layerIdx] = allFloatOffset / FLOATS_PER_VERTEX
            layerEndsNoTravel[layerIdx] = noTravelFloatOffset / FLOATS_PER_VERTEX
        }

        return PackedToolpathGeometry(
            vertexData = allVertices,
            layerEndVertexExclusive = layerEndsAll,
            layerNoTravelVertexData = noTravelVertices,
            layerNoTravelEndVertexExclusive = layerEndsNoTravel,
        )
    }

    private fun sortedLayers(layers: List<SlicedLayer>): List<SlicedLayer> {
        if (layers.size <= 1) {
            return layers
        }
        var isSorted = true
        for (i in 1 until layers.size) {
            if (layers[i].index < layers[i - 1].index) {
                isSorted = false
                break
            }
        }
        return if (isSorted) layers else layers.sortedBy { it.index }
    }

    private fun isFiniteSegment(segment: ToolpathSegment): Boolean =
        segment.startX.isFinite() &&
            segment.startY.isFinite() &&
            segment.startZ.isFinite() &&
            segment.endX.isFinite() &&
            segment.endY.isFinite() &&
            segment.endZ.isFinite()

    private fun writeSegment(
        target: FloatArray,
        startOffset: Int,
        segment: ToolpathSegment,
        rgba: FloatArray,
    ): Int {
        var o = startOffset
        target[o++] = segment.startX
        target[o++] = segment.startY
        target[o++] = segment.startZ
        target[o++] = rgba[0]
        target[o++] = rgba[1]
        target[o++] = rgba[2]
        target[o++] = rgba[3]

        target[o++] = segment.endX
        target[o++] = segment.endY
        target[o++] = segment.endZ
        target[o++] = rgba[0]
        target[o++] = rgba[1]
        target[o++] = rgba[2]
        target[o++] = rgba[3]
        return o
    }

    private fun internalColorRgba(moveType: MoveType): FloatArray =
        when (moveType) {
            MoveType.OUTER_WALL -> OUTER_WALL_RGBA
            MoveType.INNER_WALL -> INNER_WALL_RGBA
            MoveType.TOP_BOTTOM_SKIN -> TOP_BOTTOM_SKIN_RGBA
            MoveType.SPARSE_INFILL -> SPARSE_INFILL_RGBA
            MoveType.SUPPORT -> SUPPORT_RGBA
            MoveType.SKIRT_BRIM -> SKIRT_BRIM_RGBA
            MoveType.PRIME_TOWER -> PRIME_TOWER_RGBA
            MoveType.TRAVEL -> TRAVEL_RGBA
        }

    private fun rgbHexToRgba(
        rgbHex: Int,
        alpha: Float,
    ): FloatArray {
        val r = ((rgbHex shr RED_SHIFT) and BYTE_MASK) / CHANNEL_MAX
        val g = ((rgbHex shr GREEN_SHIFT) and BYTE_MASK) / CHANNEL_MAX
        val b = (rgbHex and BYTE_MASK) / CHANNEL_MAX
        return floatArrayOf(r, g, b, alpha)
    }
}
