package com.foldslice.slicercore.parser

import com.foldslice.slicercore.model.Mesh3D
import com.foldslice.slicercore.model.SlicerException
import com.foldslice.slicercore.model.SlicerLimits
import com.foldslice.slicercore.model.Triangle
import com.foldslice.slicercore.model.Vec3
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader

internal class ObjParser(
    private val maxVertices: Int = SlicerLimits.MAX_VERTICES,
    private val maxFaceRecords: Int = SlicerLimits.MAX_FACE_RECORDS,
) : FormatMeshParser {
    override fun parse(fileName: String, input: InputStream, declaredSizeBytes: Long?): List<Mesh3D> {
        val reader = BufferedReader(InputStreamReader(input, Charsets.UTF_8))
        val vertices = mutableListOf<Vec3>()
        val collector = TriangleCollector()
        val meshes = mutableListOf<Mesh3D>()
        var currentName: String? = null
        var currentTriangles = mutableListOf<Triangle>()
        var faceRecordCount = 0

        fun flushCurrentMesh() {
            if (currentTriangles.isNotEmpty()) {
                meshes +=
                    Mesh3D(
                        name = sanitizeImportedName(currentName, fileName),
                        triangles = currentTriangles,
                    )
                currentTriangles = mutableListOf()
            }
        }

        var rawLine = reader.readLine()
        while (rawLine != null) {
            val line = rawLine.trim()
            if (line.isNotEmpty() && !line.startsWith('#')) {
                val tokens = line.split(WHITESPACE_REGEX)
                when (tokens[0]) {
                    "o" -> {
                        flushCurrentMesh()
                        currentName = line.substring(1).trim().ifBlank { null }
                    }
                    "g" -> {
                        if (currentName == null) {
                            currentName = line.substring(1).trim().ifBlank { null }
                        }
                    }
                    "v" -> {
                        if (vertices.size >= maxVertices) {
                            throw SlicerException.InvalidGeometry(
                                "OBJ vertex count exceeds maximum supported limit ($maxVertices).",
                            )
                        }
                        vertices += parseVertex(tokens, collector)
                    }
                    "f" -> {
                        faceRecordCount += 1
                        if (faceRecordCount > maxFaceRecords) {
                            throw SlicerException.TriangleLimitExceeded(
                                triangleCount = faceRecordCount,
                                maxTriangles = maxFaceRecords,
                            )
                        }
                        parseFace(tokens, vertices, collector, currentTriangles)
                    }
                }
            }
            rawLine = reader.readLine()
        }

        flushCurrentMesh()
        if (meshes.isEmpty()) {
            throw SlicerException.MalformedFormat("OBJ file contains no non-degenerate triangles.")
        }
        return meshes
    }

    private fun parseVertex(tokens: List<String>, collector: TriangleCollector): Vec3 {
        if (tokens.size < 4) {
            throw SlicerException.MalformedFormat("OBJ vertex line requires at least 3 coordinates.")
        }
        val x = parseCoord(tokens[1], "x")
        val y = parseCoord(tokens[2], "y")
        val z = parseCoord(tokens[3], "z")
        return collector.validateVertex(x, y, z)
    }

    private fun parseCoord(token: String, axis: String): Double {
        val value =
            token.toDoubleOrNull()
                ?: throw SlicerException.MalformedFormat("Invalid OBJ $axis coordinate: '$token'.")
        if (!value.isFinite()) {
            throw SlicerException.InvalidGeometry("Non-finite OBJ $axis coordinate: '$token'.")
        }
        return value
    }

    private fun parseFace(tokens: List<String>, vertices: List<Vec3>, collector: TriangleCollector, target: MutableList<Triangle>) {
        val vertexCount = tokens.size - 1
        if (vertexCount < 3) {
            throw SlicerException.MalformedFormat("OBJ face requires at least 3 vertices, got $vertexCount.")
        }
        val indices = IntArray(vertexCount)
        for (i in 0 until vertexCount) {
            indices[i] = resolveVertexIndex(tokens[i + 1], vertices.size)
        }
        val anchor = vertices[indices[0]]
        for (i in 1 until vertexCount - 1) {
            collector.addTriangle(
                target = target,
                v0 = anchor,
                v1 = vertices[indices[i]],
                v2 = vertices[indices[i + 1]],
            )
        }
    }

    private fun resolveVertexIndex(faceToken: String, vertexCount: Int): Int {
        val indexText = faceToken.substringBefore('/')
        val rawIndex =
            indexText.toIntOrNull()
                ?: throw SlicerException.MalformedFormat("Invalid OBJ face vertex index: '$faceToken'.")
        if (rawIndex == 0) {
            throw SlicerException.MalformedFormat("OBJ face vertex index cannot be 0.")
        }
        val zeroBased = if (rawIndex > 0) rawIndex - 1 else vertexCount + rawIndex
        if (zeroBased !in 0 until vertexCount) {
            throw SlicerException.MalformedFormat(
                "OBJ face index $rawIndex is out of range for $vertexCount vertices.",
            )
        }
        return zeroBased
    }

    companion object {
        private val WHITESPACE_REGEX = Regex("\\s+")
    }
}
