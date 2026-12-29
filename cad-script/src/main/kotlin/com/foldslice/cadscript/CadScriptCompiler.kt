package com.foldslice.cadscript

import java.io.File

/**
 * Compiles parametric CAD script source code into a validated STL file and parsed 3D meshes.
 */
interface CadScriptCompiler {
    suspend fun compile(
        source: String,
        language: CadScriptLanguage,
        outputStlFile: File,
        userApprovedExecution: Boolean = false,
    ): CadCompileResult
}
