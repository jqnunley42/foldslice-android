package com.foldslice.slicercore.parser

import com.foldslice.slicercore.model.Mesh3D
import com.foldslice.slicercore.model.SlicerException
import com.foldslice.slicercore.model.SlicerLimits
import com.foldslice.slicercore.model.Triangle
import com.foldslice.slicercore.model.Vec3
import java.io.InputStream
import java.util.Locale
import kotlin.math.abs

internal const val DEGENERATE_TRIANGLE_AREA_EPSILON: Double = 1e-10
private const val ASCII_CONTROL_SPACE: Int = 32
private const val ASCII_DEL: Int = 127

enum class MeshFormat {
    STL,
    OBJ,
    THREE_MF,
}

fun interface FormatMeshParser {
    fun parse(
        fileName: String,
        input: InputStream,
        declaredSizeBytes: Long?,
    ): List<Mesh3D>
}

object MeshImportService {
    private val stlParser: FormatMeshParser = StlParser()
    private val objParser: FormatMeshParser = ObjParser()
    private val threeMfParser: FormatMeshParser = ThreeMfMeshParser()

    fun parse(
        fileName: String,
        inputProvider: () -> InputStream,
        declaredSizeBytes: Long? = null,
    ): List<Mesh3D> {
        if (declaredSizeBytes != null && declaredSizeBytes > SlicerLimits.MAX_INPUT_BYTES) {
            throw SlicerException.FileTooLarge(actualBytes = declaredSizeBytes)
        }
        val format = detectMeshFormat(fileName)
        val parser =
            when (format) {
                MeshFormat.STL -> stlParser
                MeshFormat.OBJ -> objParser
                MeshFormat.THREE_MF -> threeMfParser
            }
        return inputProvider().use { raw ->
            val bounded = BoundedCountingInputStream(raw)
            parser.parse(fileName = fileName, input = bounded, declaredSizeBytes = declaredSizeBytes)
        }
    }
}

internal class BoundedCountingInputStream(
    private val delegate: InputStream,
    private val maxBytes: Long = SlicerLimits.MAX_INPUT_BYTES,
    private val onLimitExceeded: (Long) -> Nothing = { actual ->
        throw SlicerException.FileTooLarge(actualBytes = actual, maxBytes = maxBytes)
    },
) : InputStream() {
    var totalBytesRead: Long = 0L
        private set

    private var markedBytesRead: Long = 0L

    override fun read(): Int {
        val next = delegate.read()
        if (next != -1) {
            incrementCount(1L)
        }
        return next
    }

    override fun read(
        b: ByteArray,
        off: Int,
        len: Int,
    ): Int {
        val count = delegate.read(b, off, len)
        if (count > 0) {
            incrementCount(count.toLong())
        }
        return count
    }

    override fun skip(n: Long): Long {
        val skipped = delegate.skip(n)
        if (skipped > 0L) {
            incrementCount(skipped)
        }
        return skipped
    }

    override fun available(): Int = delegate.available()

    override fun markSupported(): Boolean = delegate.markSupported()

    override fun mark(readlimit: Int) {
        markedBytesRead = totalBytesRead
        delegate.mark(readlimit)
    }

    override fun reset() {
        delegate.reset()
        totalBytesRead = markedBytesRead
    }

    override fun close() {
        delegate.close()
    }

    private fun incrementCount(delta: Long) {
        totalBytesRead += delta
        if (totalBytesRead > maxBytes) {
            onLimitExceeded(totalBytesRead)
        }
    }
}

internal class TriangleCollector(
    private val maxTriangles: Int = SlicerLimits.MAX_TRIANGLES,
) {
    var acceptedCount: Int = 0
        private set

    var rawSubmittedCount: Int = 0
        private set

    fun validateCoordinate(
        value: Double,
        axisName: String,
    ): Double {
        if (!value.isFinite()) {
            throw SlicerException.InvalidGeometry("Non-finite $axisName coordinate: $value")
        }
        if (abs(value) > SlicerLimits.MAX_COORDINATE_ABS_MM) {
            throw SlicerException.InvalidGeometry(
                "Coordinate $axisName=$value exceeds ±${SlicerLimits.MAX_COORDINATE_ABS_MM} mm limit.",
            )
        }
        return value
    }

    fun validateVertex(
        x: Double,
        y: Double,
        z: Double,
    ): Vec3 =
        Vec3(
            x = validateCoordinate(x, "x"),
            y = validateCoordinate(y, "y"),
            z = validateCoordinate(z, "z"),
        )

    fun validateVertex(vertex: Vec3): Vec3 = validateVertex(vertex.x, vertex.y, vertex.z)

    fun addTriangle(
        target: MutableList<Triangle>,
        v0: Vec3,
        v1: Vec3,
        v2: Vec3,
    ) {
        val cv0 = validateVertex(v0)
        val cv1 = validateVertex(v1)
        val cv2 = validateVertex(v2)

        rawSubmittedCount += 1
        if (rawSubmittedCount > maxTriangles) {
            throw SlicerException.TriangleLimitExceeded(
                triangleCount = rawSubmittedCount,
                maxTriangles = maxTriangles,
            )
        }

        val cross = (cv1 - cv0).cross(cv2 - cv0)
        val area = cross.length * 0.5
        if (area <= DEGENERATE_TRIANGLE_AREA_EPSILON) {
            return
        }

        acceptedCount += 1
        if (acceptedCount > maxTriangles) {
            throw SlicerException.TriangleLimitExceeded(
                triangleCount = acceptedCount,
                maxTriangles = maxTriangles,
            )
        }

        target += Triangle(v0 = cv0, v1 = cv1, v2 = cv2, normal = cross.normalized())
    }
}

internal fun sanitizeImportedName(
    candidate: String?,
    fallbackFileName: String,
): String {
    val cleanedCandidate = cleanSingleLineLabel(candidate.orEmpty())
    if (cleanedCandidate.isNotBlank()) {
        return cleanedCandidate
    }
    val baseName =
        fallbackFileName
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .substringBeforeLast('.')
    val cleanedFallback = cleanSingleLineLabel(baseName)
    return cleanedFallback.ifBlank { "Mesh" }
}

internal fun cleanSingleLineLabel(raw: String): String {
    val sb = StringBuilder(raw.length)
    for (ch in raw) {
        val code = ch.code
        if (code >= ASCII_CONTROL_SPACE && code != ASCII_DEL && !Character.isISOControl(ch)) {
            sb.append(ch)
        } else if (ch == '\t' || ch == '\n' || ch == '\r') {
            sb.append(' ')
        }
    }
    return sb.toString().trim()
}

internal fun detectMeshFormat(fileName: String): MeshFormat {
    val normalized = fileName.trim().lowercase(Locale.ROOT)
    return when {
        normalized.endsWith(".stl") -> MeshFormat.STL
        normalized.endsWith(".obj") -> MeshFormat.OBJ
        normalized.endsWith(".3mf") -> MeshFormat.THREE_MF
        else -> throw SlicerException.MalformedFormat("Unsupported 3D mesh extension for file '$fileName'.")
    }
}
