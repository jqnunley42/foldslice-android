package com.foldslice.slicercore.parser

import com.foldslice.slicercore.model.Mesh3D
import com.foldslice.slicercore.model.SlicerException
import com.foldslice.slicercore.model.SlicerLimits
import com.foldslice.slicercore.model.Triangle
import com.foldslice.slicercore.model.Vec3
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val STL_HEADER_BYTES: Int = 80
private const val STL_PREAMBLE_BYTES: Int = 84
private const val STL_BINARY_RECORD_BYTES: Int = 50
private const val STL_PEEK_BYTES: Int = 4096
private const val STL_ASCII_SAMPLE_BYTES: Int = 512
private const val STL_MAX_UINT32: Long = 0xFFFF_FFFFL
private const val SOLID_PREFIX: String = "solid"
private const val ASCII_PRINTABLE_MIN: Int = 32
private const val ASCII_PRINTABLE_MAX: Int = 126
private const val ASCII_TAB: Int = 9
private const val ASCII_LF: Int = 10
private const val ASCII_CR: Int = 13

internal class StlParser : FormatMeshParser {
    override fun parse(
        fileName: String,
        input: InputStream,
        declaredSizeBytes: Long?,
    ): List<Mesh3D> {
        val buffered = BufferedInputStream(input, STL_PEEK_BYTES)
        buffered.mark(STL_PEEK_BYTES)

        val preamble = readUpTo(buffered, STL_PREAMBLE_BYTES)
        if (preamble.size < STL_PREAMBLE_BYTES) {
            buffered.reset()
            return parseAsciiStl(fileName, buffered)
        }

        val triCount = readUnsignedInt32LE(preamble, STL_HEADER_BYTES)
        val expectedBinarySize = STL_PREAMBLE_BYTES.toLong() + STL_BINARY_RECORD_BYTES.toLong() * triCount
        val startsWithSolid = headerStartsWithSolid(preamble)

        val treatAsBinary =
            when {
                declaredSizeBytes != null && declaredSizeBytes == expectedBinarySize && triCount <= STL_MAX_UINT32 -> true
                !startsWithSolid -> true
                else -> !looksLikeAsciiAfterHeader(buffered)
            }

        buffered.reset()
        return if (treatAsBinary) {
            parseBinaryStl(fileName, buffered, declaredSizeBytes)
        } else {
            parseAsciiStl(fileName, buffered)
        }
    }

    private fun parseBinaryStl(
        fileName: String,
        input: InputStream,
        declaredSizeBytes: Long?,
    ): List<Mesh3D> {
        val preamble = readExact(input, STL_PREAMBLE_BYTES, "Binary STL header is truncated.")
        val headerText = String(preamble, 0, STL_HEADER_BYTES, Charsets.US_ASCII)
        val triCountLong = readUnsignedInt32LE(preamble, STL_HEADER_BYTES)

        if (triCountLong > SlicerLimits.MAX_TRIANGLES.toLong()) {
            val reported = triCountLong.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            throw SlicerException.TriangleLimitExceeded(triangleCount = reported)
        }

        val expectedSize = STL_PREAMBLE_BYTES.toLong() + STL_BINARY_RECORD_BYTES.toLong() * triCountLong
        if (declaredSizeBytes != null && declaredSizeBytes < expectedSize) {
            throw SlicerException.MalformedFormat(
                "Truncated binary STL: declared $declaredSizeBytes bytes, expected at least $expectedSize bytes.",
            )
        }

        val triCount = triCountLong.toInt()
        val collector = TriangleCollector()
        val triangles = ArrayList<Triangle>(minOf(triCount, 16_384))
        val recordBytes = ByteArray(STL_BINARY_RECORD_BYTES)
        val recordBuffer = ByteBuffer.wrap(recordBytes).order(ByteOrder.LITTLE_ENDIAN)

        for (i in 0 until triCount) {
            val read = readInto(input, recordBytes, STL_BINARY_RECORD_BYTES)
            if (read < STL_BINARY_RECORD_BYTES) {
                throw SlicerException.MalformedFormat(
                    "Truncated binary STL at triangle $i of $triCount.",
                )
            }
            recordBuffer.rewind()
            // Skip stored normal (12 bytes) and recompute exact normal from vertices.
            val v0x = recordBuffer.getFloat(12).toDouble()
            val v0y = recordBuffer.getFloat(16).toDouble()
            val v0z = recordBuffer.getFloat(20).toDouble()
            val v1x = recordBuffer.getFloat(24).toDouble()
            val v1y = recordBuffer.getFloat(28).toDouble()
            val v1z = recordBuffer.getFloat(32).toDouble()
            val v2x = recordBuffer.getFloat(36).toDouble()
            val v2y = recordBuffer.getFloat(40).toDouble()
            val v2z = recordBuffer.getFloat(44).toDouble()

            val v0 = collector.validateVertex(v0x, v0y, v0z)
            val v1 = collector.validateVertex(v1x, v1y, v1z)
            val v2 = collector.validateVertex(v2x, v2y, v2z)
            collector.addTriangle(triangles, v0, v1, v2)
        }

        if (triangles.isEmpty()) {
            throw SlicerException.MalformedFormat("Binary STL contains no non-degenerate triangles.")
        }

        val meshName = sanitizeImportedName(candidate = null, fallbackFileName = fileName).ifBlank { cleanSingleLineLabel(headerText) }
        return listOf(Mesh3D(name = meshName, triangles = triangles))
    }

    private fun parseAsciiStl(
        fileName: String,
        input: InputStream,
    ): List<Mesh3D> {
        val reader = BufferedReader(InputStreamReader(input, Charsets.UTF_8))
        val context = AsciiParseContext(fileName = fileName, collector = TriangleCollector())

        var rawLine = reader.readLine()
        while (rawLine != null) {
            val line = rawLine.trim()
            if (line.isNotEmpty()) {
                context.consumeLine(line)
            }
            rawLine = reader.readLine()
        }

        if (context.state != AsciiState.EXPECT_SOLID) {
            throw SlicerException.MalformedFormat("Truncated ASCII STL file (ended in state ${context.state}).")
        }
        if (context.meshes.isEmpty()) {
            throw SlicerException.MalformedFormat("ASCII STL contains no non-degenerate triangles.")
        }
        return context.meshes
    }

    private inner class AsciiParseContext(
        private val fileName: String,
        private val collector: TriangleCollector,
    ) {
        val meshes = mutableListOf<Mesh3D>()
        var state: AsciiState = AsciiState.EXPECT_SOLID
            private set
        private var currentTriangles = mutableListOf<Triangle>()
        private var currentSolidName: String? = null
        private val vertices = ArrayList<Vec3>(3)

        fun consumeLine(line: String) {
            val lower = line.lowercase()
            state =
                when (state) {
                    AsciiState.EXPECT_SOLID -> handleExpectSolid(line, lower)
                    AsciiState.IN_SOLID -> handleInSolid(line, lower)
                    AsciiState.IN_FACET -> handleInFacet(line, lower)
                    AsciiState.IN_LOOP -> handleInLoop(line, lower)
                    AsciiState.AFTER_LOOP -> handleAfterLoop(line, lower)
                }
        }

        private fun handleExpectSolid(
            line: String,
            lower: String,
        ): AsciiState {
            val validHeader =
                lower.startsWith(SOLID_PREFIX) &&
                    (line.length == SOLID_PREFIX.length || line[SOLID_PREFIX.length].isWhitespace())
            if (!validHeader) {
                throw SlicerException.MalformedFormat("Expected 'solid' header in ASCII STL.")
            }
            currentSolidName = line.substring(SOLID_PREFIX.length).trim().ifBlank { null }
            currentTriangles = mutableListOf()
            return AsciiState.IN_SOLID
        }

        private fun handleInSolid(
            line: String,
            lower: String,
        ): AsciiState =
            when {
                lower.startsWith("facet") -> AsciiState.IN_FACET
                lower.startsWith("endsolid") -> {
                    if (currentTriangles.isNotEmpty()) {
                        meshes +=
                            Mesh3D(
                                name = sanitizeImportedName(currentSolidName, fileName),
                                triangles = currentTriangles,
                            )
                    }
                    AsciiState.EXPECT_SOLID
                }
                else -> throw SlicerException.MalformedFormat("Unexpected token in ASCII STL solid: '$line'.")
            }

        private fun handleInFacet(
            line: String,
            lower: String,
        ): AsciiState {
            if (!lower.startsWith("outer") || !lower.contains("loop")) {
                throw SlicerException.MalformedFormat("Expected 'outer loop' in ASCII STL, got '$line'.")
            }
            vertices.clear()
            return AsciiState.IN_LOOP
        }

        private fun handleInLoop(
            line: String,
            lower: String,
        ): AsciiState =
            when {
                lower.startsWith("vertex") -> {
                    if (vertices.size >= 3) {
                        throw SlicerException.MalformedFormat("ASCII STL facet contains more than 3 vertices.")
                    }
                    vertices += parseVertexLine(line, collector)
                    AsciiState.IN_LOOP
                }
                lower == "endloop" -> {
                    if (vertices.size != 3) {
                        throw SlicerException.MalformedFormat("ASCII STL facet has ${vertices.size} vertices instead of 3.")
                    }
                    collector.addTriangle(currentTriangles, vertices[0], vertices[1], vertices[2])
                    AsciiState.AFTER_LOOP
                }
                else -> throw SlicerException.MalformedFormat("Expected 'vertex' or 'endloop' in ASCII STL, got '$line'.")
            }

        private fun handleAfterLoop(
            line: String,
            lower: String,
        ): AsciiState {
            if (lower != "endfacet") {
                throw SlicerException.MalformedFormat("Expected 'endfacet' in ASCII STL, got '$line'.")
            }
            return AsciiState.IN_SOLID
        }
    }

    private fun parseVertexLine(
        line: String,
        collector: TriangleCollector,
    ): Vec3 {
        val parts = line.split(WHITESPACE_REGEX)
        if (parts.size < 4) {
            throw SlicerException.MalformedFormat("Malformed ASCII STL vertex line: '$line'.")
        }
        val x = parseFiniteDouble(parts[1], "x")
        val y = parseFiniteDouble(parts[2], "y")
        val z = parseFiniteDouble(parts[3], "z")
        return collector.validateVertex(x, y, z)
    }

    private fun parseFiniteDouble(
        token: String,
        axis: String,
    ): Double {
        val parsed =
            token.toDoubleOrNull()
                ?: throw SlicerException.MalformedFormat("Invalid numeric $axis coordinate in STL: '$token'.")
        if (!parsed.isFinite()) {
            throw SlicerException.InvalidGeometry("Non-finite $axis coordinate in STL: '$token'.")
        }
        return parsed
    }

    private fun headerStartsWithSolid(preamble: ByteArray): Boolean {
        var idx = 0
        while (idx < STL_HEADER_BYTES && preamble[idx].toInt() in WHITE_BYTES) {
            idx += 1
        }
        if (idx + SOLID_PREFIX.length > STL_HEADER_BYTES) {
            return false
        }
        for (offset in SOLID_PREFIX.indices) {
            val ch = (preamble[idx + offset].toInt() and 0xFF).toChar().lowercaseChar()
            if (ch != SOLID_PREFIX[offset]) {
                return false
            }
        }
        val after = idx + SOLID_PREFIX.length
        return after >= STL_HEADER_BYTES || preamble[after].toInt() in WHITE_BYTES
    }

    private fun looksLikeAsciiAfterHeader(buffered: BufferedInputStream): Boolean {
        val sample = readUpTo(buffered, STL_ASCII_SAMPLE_BYTES)
        if (sample.isEmpty()) {
            return false
        }
        for (b in sample) {
            val code = b.toInt() and 0xFF
            val isPrintable = code in ASCII_PRINTABLE_MIN..ASCII_PRINTABLE_MAX
            val isWhitespace = code == ASCII_TAB || code == ASCII_LF || code == ASCII_CR
            if (!isPrintable && !isWhitespace) {
                return false
            }
        }
        val text = String(sample, Charsets.US_ASCII).lowercase()
        return text.contains("facet") || text.contains("endsolid")
    }

    private fun readUpTo(
        input: InputStream,
        maxBytes: Int,
    ): ByteArray {
        val buffer = ByteArray(maxBytes)
        val count = readInto(input, buffer, maxBytes)
        return if (count == maxBytes) buffer else buffer.copyOf(count)
    }

    private fun readExact(
        input: InputStream,
        count: Int,
        errorMessage: String,
    ): ByteArray {
        val buffer = ByteArray(count)
        val read = readInto(input, buffer, count)
        if (read < count) {
            throw SlicerException.MalformedFormat(errorMessage)
        }
        return buffer
    }

    private fun readInto(
        input: InputStream,
        target: ByteArray,
        expected: Int,
    ): Int {
        var total = 0
        while (total < expected) {
            val n = input.read(target, total, expected - total)
            if (n <= 0) {
                break
            }
            total += n
        }
        return total
    }

    private fun readUnsignedInt32LE(
        bytes: ByteArray,
        offset: Int,
    ): Long {
        val b0 = bytes[offset].toLong() and 0xFFL
        val b1 = bytes[offset + 1].toLong() and 0xFFL
        val b2 = bytes[offset + 2].toLong() and 0xFFL
        val b3 = bytes[offset + 3].toLong() and 0xFFL
        return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
    }

    private enum class AsciiState {
        EXPECT_SOLID,
        IN_SOLID,
        IN_FACET,
        IN_LOOP,
        AFTER_LOOP,
    }

    companion object {
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val WHITE_BYTES = setOf(' '.code, '\t'.code, '\r'.code, '\n'.code)
    }
}
