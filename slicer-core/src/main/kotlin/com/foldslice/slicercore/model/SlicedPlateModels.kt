package com.foldslice.slicercore.model

import kotlinx.serialization.Serializable
import kotlin.math.sqrt

@Serializable
enum class MoveType(
    val displayName: String,
) {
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
data class SlicedLayer(
    val index: Int,
    val zHeightMm: Double,
    val layerHeightMm: Double,
    val segments: List<ToolpathSegment>,
)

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

@Serializable
data class SlicedPlate(
    val plateName: String,
    val printerPreset: PrinterPreset,
    val config: SlicerConfig,
    val layers: List<SlicedLayer>,
    val gcode: String,
    val summary: PrintSummary,
)

object SlicerLimits {
    const val MAX_INPUT_BYTES: Long = 100L * 1024L * 1024L
    const val MAX_3MF_UNCOMPRESSED_BYTES: Long = 150L * 1024L * 1024L
    const val MAX_ZIP_COMPRESSION_RATIO: Long = 50L
    const val MAX_TRIANGLES: Int = 500_000
    const val MAX_COORDINATE_ABS_MM: Double = 10_000.0
}

sealed class SlicerException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause) {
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

    class InvalidGeometry(
        message: String,
        cause: Throwable? = null,
    ) : SlicerException(message, cause)

    class MalformedFormat(
        message: String,
        cause: Throwable? = null,
    ) : SlicerException(message, cause)

    class OutOfPrintableBounds(
        val objectName: String,
        val objectBounds: BoundingBox3? = null,
        val printableBounds: BoundingBox3? = null,
        message: String = "Object '$objectName' exceeds the active printer printable build volume.",
    ) : SlicerException(message)

    class Cancelled(
        message: String = "Slicing operation was cancelled.",
    ) : SlicerException(message)
}
