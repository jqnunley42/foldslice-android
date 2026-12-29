package com.foldslice.cadscript

import com.foldslice.slicercore.model.BoundingBox3
import com.foldslice.slicercore.model.Mesh3D
import kotlinx.serialization.Serializable
import java.io.File

/**
 * Supported parametric CAD scripting languages for the Gemini Script-to-STL pipeline.
 */
@Serializable
enum class CadScriptLanguage(val displayName: String, val extension: String) {
    OPENSCAD("OpenSCAD", "scad"),
    FREECAD_PYTHON("FreeCAD Python", "py"),
}

/**
 * Supported UI control types for OpenSCAD Customizer parameters.
 */
@Serializable
enum class CustomizerParamType {
    NUMBER,
    BOOLEAN,
    STRING_OPTION,
}

/**
 * A parsed top-level OpenSCAD Customizer parameter exposed for interactive editing.
 */
@Serializable
data class CustomizerParameter(
    val name: String,
    val label: String,
    val group: String,
    val type: CustomizerParamType,
    val currentValue: String,
    val min: Double? = null,
    val max: Double? = null,
    val step: Double? = null,
    val options: List<String> = emptyList(),
)

/**
 * A single compiler error or warning emitted while validating or compiling a CAD script.
 */
@Serializable
data class CadDiagnostic(val line: Int?, val column: Int?, val isError: Boolean, val message: String)

/**
 * Parsed result of a successful CAD script compilation into validated STL mesh geometry.
 */
data class CadCompileResult(
    val stlFile: File,
    val meshes: List<Mesh3D>,
    val triangleCount: Int,
    val bounds: BoundingBox3,
    val warnings: List<String>,
    val sourceHash: String,
)

/**
 * Shared runtime limits and sandbox constants for `:cad-script`.
 */
object CadScriptLimits {
    const val DEFAULT_COMPILE_TIMEOUT_MS: Long = 30_000L
    const val MAX_STL_OUTPUT_BYTES: Long = 50L * 1024L * 1024L
    const val OPENSCAD_ASSET_PATH: String = "openscad/openscad.js"
    const val OPENSCAD_RUNNER_ASSET_PATH: String = "openscad/runner.html"
    const val OPENSCAD_SANDBOX_ORIGIN: String = "https://openscad.foldslice.internal"
}

/**
 * Typed failure hierarchy for CAD script validation, sandboxing, and compilation.
 */
sealed class CadScriptException(message: String, cause: Throwable? = null) : RuntimeException(message, cause) {
    /** Raised when a script or endpoint violates FoldSlice offline or transport security policy. */
    class SecurityPolicyViolation(message: String, cause: Throwable? = null) : CadScriptException(message, cause)

    /** Raised when CAD compilation fails or produces invalid/empty geometry. */
    class CompileFailed(val diagnostics: List<CadDiagnostic>, message: String, cause: Throwable? = null) :
        CadScriptException(message, cause)

    /** Raised when CAD compilation exceeds the configured timeout budget. */
    class CompileTimeout(message: String, cause: Throwable? = null) : CadScriptException(message, cause)

    /** Raised when generated STL output exceeds the configured byte limit. */
    class OutputLimitExceeded(message: String, cause: Throwable? = null) : CadScriptException(message, cause)

    /** Raised when remote FreeCAD Python execution is attempted without explicit user approval. */
    class UserApprovalRequired(message: String, cause: Throwable? = null) : CadScriptException(message, cause)

    /** Raised on companion server transport, authentication, or protocol failures. */
    class CompanionError(message: String, cause: Throwable? = null) : CadScriptException(message, cause)
}
