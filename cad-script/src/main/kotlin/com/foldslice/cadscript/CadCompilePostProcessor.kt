package com.foldslice.cadscript

import com.foldslice.slicercore.model.BoundingBox3
import com.foldslice.slicercore.model.Mesh3D
import com.foldslice.slicercore.model.SlicerException
import com.foldslice.slicercore.model.SlicerLimits
import com.foldslice.slicercore.parser.MeshImportService
import java.io.File
import java.security.MessageDigest
import java.util.Locale

private const val HEX_CHARS: String = "0123456789abcdef"
private const val HIGH_NIBBLE_SHIFT: Int = 4
private const val NIBBLE_MASK: Int = 0x0F
private const val BYTE_MASK: Int = 0xFF

/**
 * Shared STL persistence, bounds aggregation, SHA-256 hashing, and `:slicer-core` validation pipeline.
 */
internal object CadCompilePostProcessor {
    fun sha256Hex(source: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(source.toByteArray(Charsets.UTF_8))
        val chars = CharArray(digest.size * 2)
        for (i in digest.indices) {
            val value = digest[i].toInt() and BYTE_MASK
            chars[i * 2] = HEX_CHARS[value ushr HIGH_NIBBLE_SHIFT]
            chars[i * 2 + 1] = HEX_CHARS[value and NIBBLE_MASK]
        }
        return String(chars)
    }

    fun writeAndParseStl(
        stlBytes: ByteArray,
        outputStlFile: File,
        warnings: List<String>,
        diagnostics: List<CadDiagnostic>,
        sourceHash: String,
        maxOutputBytes: Long,
    ): CadCompileResult {
        val byteCount = stlBytes.size.toLong()
        if (byteCount > maxOutputBytes) {
            throw CadScriptException.OutputLimitExceeded(
                "Compiled STL output ($byteCount bytes) exceeds maximum allowed size of $maxOutputBytes bytes.",
            )
        }
        if (byteCount == 0L) {
            throw CadScriptException.CompileFailed(
                diagnostics = diagnostics,
                message = "CAD compilation produced an empty STL payload.",
            )
        }

        ensureParentDirExists(outputStlFile, diagnostics)

        outputStlFile.writeBytes(stlBytes)
        val parseFileName =
            if (outputStlFile.name.lowercase(Locale.ROOT).endsWith(".stl")) {
                outputStlFile.name
            } else {
                "${outputStlFile.name}.stl"
            }

        val meshes =
            try {
                MeshImportService.parse(
                    fileName = parseFileName,
                    inputProvider = { outputStlFile.inputStream() },
                    declaredSizeBytes = byteCount,
                )
            } catch (e: SlicerException.FileTooLarge) {
                deleteQuietly(outputStlFile)
                throw CadScriptException.OutputLimitExceeded(
                    message = e.message ?: "Compiled STL exceeds parser size limit.",
                    cause = e,
                )
            } catch (e: SlicerException) {
                deleteQuietly(outputStlFile)
                throw CadScriptException.CompileFailed(
                    diagnostics = diagnostics,
                    message = e.message ?: "Compiled STL failed geometry validation.",
                    cause = e,
                )
            }

        val triangleCount = validateAndCountTriangles(meshes, outputStlFile, diagnostics)
        val combinedBounds = computeCombinedBounds(meshes)
        return CadCompileResult(
            stlFile = outputStlFile,
            meshes = meshes,
            triangleCount = triangleCount,
            bounds = combinedBounds,
            warnings = warnings,
            sourceHash = sourceHash,
        )
    }

    private fun validateAndCountTriangles(meshes: List<Mesh3D>, outputStlFile: File, diagnostics: List<CadDiagnostic>): Int {
        var total = 0L
        for (mesh in meshes) {
            total += mesh.triangleCount.toLong()
        }
        if (meshes.isEmpty() || total == 0L) {
            deleteQuietly(outputStlFile)
            throw CadScriptException.CompileFailed(
                diagnostics = diagnostics,
                message = "Compiled STL contains no non-degenerate triangles.",
            )
        }
        if (total > SlicerLimits.MAX_TRIANGLES.toLong()) {
            deleteQuietly(outputStlFile)
            throw CadScriptException.CompileFailed(
                diagnostics = diagnostics,
                message = "Compiled STL triangle count ($total) exceeds maximum limit of ${SlicerLimits.MAX_TRIANGLES}.",
            )
        }
        return total.toInt()
    }

    private fun computeCombinedBounds(meshes: List<Mesh3D>): BoundingBox3 {
        val nonEmpty = meshes.filter { it.triangles.isNotEmpty() }
        if (nonEmpty.isEmpty()) {
            return BoundingBox3.EMPTY
        }
        var acc = nonEmpty[0].bounds
        for (i in 1 until nonEmpty.size) {
            acc = acc.union(nonEmpty[i].bounds)
        }
        return acc
    }

    private fun ensureParentDirExists(outputStlFile: File, diagnostics: List<CadDiagnostic>) {
        val parentDir = outputStlFile.parentFile ?: return
        if (parentDir.exists()) {
            return
        }
        if (!parentDir.mkdirs() && !parentDir.exists()) {
            throw CadScriptException.CompileFailed(
                diagnostics = diagnostics,
                message = "Failed to create output directory '${parentDir.path}' for compiled STL.",
            )
        }
    }

    private fun deleteQuietly(file: File) {
        if (file.exists()) {
            file.delete()
        }
    }
}
