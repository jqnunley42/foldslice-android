package com.foldslice.slicercore.model

import kotlinx.serialization.Serializable
import java.io.File
import kotlin.math.sqrt

private const val FLOATS_PER_SEGMENT: Int = 6
private const val BYTE_MASK: Int = 0xFF
private const val DEFAULT_ACCUM_SEG_CAPACITY: Int = 4_096
private const val DEFAULT_ACCUM_LAYER_CAPACITY: Int = 128
private const val MAX_ARRAY_GROWTH_STEP: Int = 1_048_576

@Serializable
enum class MoveType(val displayName: String) {
    OUTER_WALL("Outer Wall"),
    INNER_WALL("Inner Wall"),
    TOP_BOTTOM_SKIN("Top / Bottom Skin"),
    SPARSE_INFILL("Sparse Infill"),
    SUPPORT("Support"),
    SKIRT_BRIM("Skirt / Brim"),
    PRIME_TOWER("Prime Tower"),
    TRAVEL("Travel"),
}

@Serializable
enum class SlicerWarningCode {
    PRIME_TOWER_OMITTED_COLLISION,
    HARDENED_NOZZLE_REQUIRED,
    AMS_SLOT_MISMATCH,
}

@Serializable
data class SlicerWarning(val code: SlicerWarningCode, val message: String)

@Serializable
data class ToolpathSegment(
    val startX: Float,
    val startY: Float,
    val startZ: Float,
    val endX: Float,
    val endY: Float,
    val endZ: Float,
    val moveType: MoveType,
    val extrudedMm3: Double = 0.0,
    val feedrateMmPerS: Double = 0.0,
    val amsSlot1Based: Int = 1,
    val hotendIndex: Int = 0,
    val fanPercentOverride: Int? = null,
    val isBridge: Boolean = false,
    val overhangRatio: Double = 0.0,
) {
    val isExtrusion: Boolean
        get() = moveType != MoveType.TRAVEL && extrudedMm3 > 0.0

    val lengthMm: Double
        get() {
            val dx = (endX - startX).toDouble()
            val dy = (endY - startY).toDouble()
            val dz = (endZ - startZ).toDouble()
            return sqrt(dx * dx + dy * dy + dz * dz)
        }
}

@Serializable
data class SlicedLayer(val index: Int, val zHeightMm: Double, val layerHeightMm: Double, val segments: List<ToolpathSegment>)

/**
 * Primitive-array-backed toolpath store eliminating boxed segment and layer allocations on large prints.
 */
class ToolpathBuffer(
    val endpointsMm: FloatArray,
    val moveTypes: ByteArray,
    val feedratesMmPerS: FloatArray,
    val volumetricFlowsMm3PerS: FloatArray,
    val amsSlots1Based: ByteArray,
    val layerEndSegmentExclusive: IntArray,
) {
    init {
        val count = moveTypes.size
        require(endpointsMm.size == count * FLOATS_PER_SEGMENT) {
            "endpointsMm size (${endpointsMm.size}) must equal moveTypes.size * 6 (${count * FLOATS_PER_SEGMENT})."
        }
        require(feedratesMmPerS.size == count) {
            "feedratesMmPerS size (${feedratesMmPerS.size}) must equal moveTypes.size ($count)."
        }
        require(volumetricFlowsMm3PerS.size == count) {
            "volumetricFlowsMm3PerS size (${volumetricFlowsMm3PerS.size}) must equal moveTypes.size ($count)."
        }
        require(amsSlots1Based.size == count) {
            "amsSlots1Based size (${amsSlots1Based.size}) must equal moveTypes.size ($count)."
        }
    }

    val segmentCount: Int
        get() = moveTypes.size

    val layerCount: Int
        get() = layerEndSegmentExclusive.size

    fun startSegmentForLayer(layerIdx: Int): Int {
        require(layerIdx in 0 until layerCount) { "layerIdx $layerIdx out of bounds [0, $layerCount)." }
        return if (layerIdx == 0) 0 else layerEndSegmentExclusive[layerIdx - 1]
    }

    fun endSegmentForLayer(layerIdx: Int): Int {
        require(layerIdx in 0 until layerCount) { "layerIdx $layerIdx out of bounds [0, $layerCount)." }
        return layerEndSegmentExclusive[layerIdx]
    }

    fun moveTypeAt(segIdx: Int): MoveType = MoveType.entries[moveTypes[segIdx].toInt() and BYTE_MASK]

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ToolpathBuffer) return false
        return endpointsMm.contentEquals(other.endpointsMm) &&
            moveTypes.contentEquals(other.moveTypes) &&
            feedratesMmPerS.contentEquals(other.feedratesMmPerS) &&
            volumetricFlowsMm3PerS.contentEquals(other.volumetricFlowsMm3PerS) &&
            amsSlots1Based.contentEquals(other.amsSlots1Based) &&
            layerEndSegmentExclusive.contentEquals(other.layerEndSegmentExclusive)
    }

    override fun hashCode(): Int {
        var result = endpointsMm.contentHashCode()
        result = 31 * result + moveTypes.contentHashCode()
        result = 31 * result + feedratesMmPerS.contentHashCode()
        result = 31 * result + volumetricFlowsMm3PerS.contentHashCode()
        result = 31 * result + amsSlots1Based.contentHashCode()
        result = 31 * result + layerEndSegmentExclusive.contentHashCode()
        return result
    }

    companion object {
        val EMPTY: ToolpathBuffer =
            ToolpathBuffer(
                endpointsMm = FloatArray(0),
                moveTypes = ByteArray(0),
                feedratesMmPerS = FloatArray(0),
                volumetricFlowsMm3PerS = FloatArray(0),
                amsSlots1Based = ByteArray(0),
                layerEndSegmentExclusive = IntArray(0),
            )
    }
}

/**
 * Growable primitive-array builder for streaming layers into a compact [ToolpathBuffer].
 */
class ToolpathBufferAccumulator(
    initialSegmentCapacity: Int = DEFAULT_ACCUM_SEG_CAPACITY,
    initialLayerCapacity: Int = DEFAULT_ACCUM_LAYER_CAPACITY,
) {
    private var endpointsMm = FloatArray(initialSegmentCapacity.coerceAtLeast(16) * FLOATS_PER_SEGMENT)
    private var moveTypes = ByteArray(initialSegmentCapacity.coerceAtLeast(16))
    private var feedratesMmPerS = FloatArray(initialSegmentCapacity.coerceAtLeast(16))
    private var volumetricFlowsMm3PerS = FloatArray(initialSegmentCapacity.coerceAtLeast(16))
    private var amsSlots1Based = ByteArray(initialSegmentCapacity.coerceAtLeast(16))
    private var layerEndSegmentExclusive = IntArray(initialLayerCapacity.coerceAtLeast(8))

    var segmentCount: Int = 0
        private set

    var layerCount: Int = 0
        private set

    fun addSegment(
        startX: Float,
        startY: Float,
        startZ: Float,
        endX: Float,
        endY: Float,
        endZ: Float,
        moveType: MoveType,
        feedrateMmPerS: Float,
        volumetricFlowMm3PerS: Float,
        amsSlot1Based: Int,
    ) {
        ensureSegmentCapacity(segmentCount + 1)
        val base = segmentCount * FLOATS_PER_SEGMENT
        endpointsMm[base] = startX
        endpointsMm[base + 1] = startY
        endpointsMm[base + 2] = startZ
        endpointsMm[base + 3] = endX
        endpointsMm[base + 4] = endY
        endpointsMm[base + 5] = endZ
        moveTypes[segmentCount] = moveType.ordinal.toByte()
        feedratesMmPerS[segmentCount] = feedrateMmPerS
        volumetricFlowsMm3PerS[segmentCount] = if (moveType == MoveType.TRAVEL) 0f else volumetricFlowMm3PerS.coerceAtLeast(0f)
        amsSlots1Based[segmentCount] = amsSlot1Based.coerceIn(1, BYTE_MASK).toByte()
        segmentCount += 1
    }

    fun finishLayer() {
        ensureLayerCapacity(layerCount + 1)
        layerEndSegmentExclusive[layerCount] = segmentCount
        layerCount += 1
    }

    fun build(): ToolpathBuffer = ToolpathBuffer(
        endpointsMm = endpointsMm.copyOf(segmentCount * FLOATS_PER_SEGMENT),
        moveTypes = moveTypes.copyOf(segmentCount),
        feedratesMmPerS = feedratesMmPerS.copyOf(segmentCount),
        volumetricFlowsMm3PerS = volumetricFlowsMm3PerS.copyOf(segmentCount),
        amsSlots1Based = amsSlots1Based.copyOf(segmentCount),
        layerEndSegmentExclusive = layerEndSegmentExclusive.copyOf(layerCount),
    )

    private fun ensureSegmentCapacity(required: Int) {
        if (required <= moveTypes.size) {
            return
        }
        val current = moveTypes.size
        val grown = (current + minOf(current, MAX_ARRAY_GROWTH_STEP)).coerceAtLeast(required)
        endpointsMm = endpointsMm.copyOf(grown * FLOATS_PER_SEGMENT)
        moveTypes = moveTypes.copyOf(grown)
        feedratesMmPerS = feedratesMmPerS.copyOf(grown)
        volumetricFlowsMm3PerS = volumetricFlowsMm3PerS.copyOf(grown)
        amsSlots1Based = amsSlots1Based.copyOf(grown)
    }

    private fun ensureLayerCapacity(required: Int) {
        if (required <= layerEndSegmentExclusive.size) {
            return
        }
        val grown = (layerEndSegmentExclusive.size * 2).coerceAtLeast(required)
        layerEndSegmentExclusive = layerEndSegmentExclusive.copyOf(grown)
    }
}

@Serializable
data class FilamentSlotUsage(
    val slot1Based: Int,
    val filamentType: String,
    val colorHex: String,
    val usedMeters: Double,
    val usedGrams: Double,
    val estimatedCostUsd: Double,
)

@Serializable
data class PrintSummary(
    val estimatedTimeSeconds: Int,
    val totalFilamentGrams: Double,
    val totalFilamentMeters: Double,
    val totalCostUsd: Double,
    val peakNozzleTempC: Int,
    val peakBedTempC: Int,
    val peakChamberTempC: Int,
    val slotUsages: List<FilamentSlotUsage>,
    val layerCount: Int,
)

data class SlicedPlate(
    val plateName: String,
    val printerPreset: PrinterPreset,
    val config: SlicerConfig,
    val toolpathBuffer: ToolpathBuffer,
    val layerHeightsMm: FloatArray,
    val hasSupports: Boolean,
    val gcodeFile: File,
    val gcodeMd5Uppercase: String,
    val summary: PrintSummary,
    val warnings: List<SlicerWarning> = emptyList(),
) {
    fun deleteGcodeFile() {
        if (gcodeFile.exists()) {
            gcodeFile.delete()
        }
    }

    fun readGcodeUtf8(): String = gcodeFile.readText(Charsets.UTF_8)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SlicedPlate) return false
        return plateName == other.plateName &&
            printerPreset == other.printerPreset &&
            config == other.config &&
            toolpathBuffer == other.toolpathBuffer &&
            layerHeightsMm.contentEquals(other.layerHeightsMm) &&
            hasSupports == other.hasSupports &&
            gcodeFile == other.gcodeFile &&
            gcodeMd5Uppercase == other.gcodeMd5Uppercase &&
            summary == other.summary &&
            warnings == other.warnings
    }

    override fun hashCode(): Int {
        var result = plateName.hashCode()
        result = 31 * result + printerPreset.hashCode()
        result = 31 * result + config.hashCode()
        result = 31 * result + toolpathBuffer.hashCode()
        result = 31 * result + layerHeightsMm.contentHashCode()
        result = 31 * result + hasSupports.hashCode()
        result = 31 * result + gcodeFile.hashCode()
        result = 31 * result + gcodeMd5Uppercase.hashCode()
        result = 31 * result + summary.hashCode()
        result = 31 * result + warnings.hashCode()
        return result
    }
}

object SlicerLimits {
    const val MAX_INPUT_BYTES: Long = 100L * 1024L * 1024L
    const val MAX_3MF_UNCOMPRESSED_BYTES: Long = 150L * 1024L * 1024L
    const val MAX_ZIP_COMPRESSION_RATIO: Long = 50L
    const val MAX_TRIANGLES: Int = 500_000
    const val MAX_VERTICES: Int = 1_000_000
    const val MAX_FACE_RECORDS: Int = 1_000_000
    const val MAX_COORDINATE_ABS_MM: Double = 10_000.0
}

sealed class SlicerException(message: String, cause: Throwable? = null) : RuntimeException(message, cause) {
    class FileTooLarge(
        val actualBytes: Long,
        val maxBytes: Long = SlicerLimits.MAX_INPUT_BYTES,
        message: String = "Input file size ($actualBytes bytes) exceeds limit of $maxBytes bytes.",
    ) : SlicerException(message)

    class UncompressedSizeLimitExceeded(
        val uncompressedBytes: Long,
        val maxBytes: Long = SlicerLimits.MAX_3MF_UNCOMPRESSED_BYTES,
        message: String = "Uncompressed archive payload ($uncompressedBytes bytes) exceeds limit of $maxBytes bytes.",
    ) : SlicerException(message)

    class ZipBombDetected(
        val entryName: String,
        val compressionRatio: Long,
        val maxRatio: Long = SlicerLimits.MAX_ZIP_COMPRESSION_RATIO,
        message: String = "Suspicious ZIP compression ratio ($compressionRatio:1 > $maxRatio:1) in entry '$entryName'.",
    ) : SlicerException(message)

    class ZipPathTraversal(
        val entryName: String,
        message: String = "Unsafe ZIP path traversal or invalid archive entry path '$entryName'.",
    ) : SlicerException(message)

    class TriangleLimitExceeded(
        val triangleCount: Int,
        val maxTriangles: Int = SlicerLimits.MAX_TRIANGLES,
        message: String = "Mesh triangle count ($triangleCount) exceeds maximum supported limit of $maxTriangles.",
    ) : SlicerException(message)

    class InvalidGeometry(message: String, cause: Throwable? = null) : SlicerException(message, cause)

    class MalformedFormat(message: String, cause: Throwable? = null) : SlicerException(message, cause)

    class OutOfPrintableBounds(
        val objectName: String,
        val objectBounds: BoundingBox3? = null,
        val printableBounds: BoundingBox3? = null,
        message: String = "Object '$objectName' exceeds the active printer printable build volume.",
    ) : SlicerException(message)

    class Cancelled(message: String = "Slicing operation was cancelled.") : SlicerException(message)
}
