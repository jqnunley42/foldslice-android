package com.foldslice.app.viewmodel

import com.foldslice.app.security.SavedCompanionConfig
import com.foldslice.cadscript.CadDiagnostic
import com.foldslice.cadscript.CadMarkdownExtractor
import com.foldslice.cadscript.CadScriptException
import com.foldslice.cadscript.CadScriptLanguage
import com.foldslice.cadscript.OpenScadCustomizerParser
import com.foldslice.cadscript.OpenScadSecurityValidator
import com.foldslice.slicercore.model.Mesh3D
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Locale

/**
 * Manages the Gemini Script-to-STL Studio lifecycle: markdown extraction, OpenSCAD customizer
 * parameters, offline WASM compilation, user-approved remote FreeCAD execution, and encrypted
 * companion server credentials (keeping raw bearer tokens out of [FoldSliceUiState]).
 */
class CadScriptController(
    private val uiState: MutableStateFlow<FoldSliceUiState>,
    private val scope: CoroutineScope,
    private val deps: FoldSliceDependencies,
    private val emitEvent: suspend (FoldSliceUiEvent) -> Unit,
    private val onPlaceMeshesOnPlate: (List<Mesh3D>, String) -> Unit,
) {
    private var compileJob: Job? = null

    fun loadSavedCompanionConfig() {
        scope.launch {
            val saved =
                withContext(deps.dispatchers.io) {
                    runCatching { deps.credentialStore.loadCompanionConfig() }.getOrNull()
                }
            uiState.update { state ->
                state.copy(
                    cadStudio =
                    state.cadStudio.copy(
                        savedCompanionUrl = saved?.serverUrl,
                        hasCompanionToken = !saved?.bearerToken.isNullOrBlank(),
                    ),
                )
            }
        }
    }

    fun handleIncomingSharedText(text: String) {
        val extracted = CadMarkdownExtractor.extract(text)
        if (extracted == null) {
            uiState.update {
                it.copy(
                    cadStudio =
                    it.cadStudio.copy(
                        isOpen = true,
                        source = text,
                        originalSource = text,
                        extractedFromMarkdown = false,
                        errorMessage = "No fenced OpenSCAD or FreeCAD Python code block was detected; review the pasted text.",
                    ),
                )
            }
            return
        }
        val params =
            if (extracted.language == CadScriptLanguage.OPENSCAD) {
                OpenScadCustomizerParser.parse(extracted.source)
            } else {
                emptyList()
            }
        uiState.update { state ->
            state.copy(
                cadStudio =
                state.cadStudio.copy(
                    isOpen = true,
                    language = extracted.language,
                    source = extracted.source,
                    originalSource = extracted.source,
                    customizerParameters = params,
                    parameterOverrides = emptyMap(),
                    diagnostics = emptyList(),
                    compiledResult = null,
                    needsFreeCadApproval = extracted.language == CadScriptLanguage.FREECAD_PYTHON,
                    errorMessage = null,
                    extractedFromMarkdown = extracted.extractedFromMarkdown,
                ),
            )
        }
    }

    fun handleIncomingScriptFile(fileName: String, content: String) {
        val lower = fileName.lowercase(Locale.ROOT)
        val language =
            when {
                lower.endsWith(".py") || lower.endsWith(".fcmacro") -> CadScriptLanguage.FREECAD_PYTHON
                else -> CadScriptLanguage.OPENSCAD
            }
        val normalized = content.replace("\r\n", "\n").replace('\r', '\n')
        val params = if (language == CadScriptLanguage.OPENSCAD) OpenScadCustomizerParser.parse(normalized) else emptyList()
        uiState.update { state ->
            state.copy(
                cadStudio =
                state.cadStudio.copy(
                    isOpen = true,
                    language = language,
                    source = normalized,
                    originalSource = normalized,
                    customizerParameters = params,
                    parameterOverrides = emptyMap(),
                    diagnostics = emptyList(),
                    compiledResult = null,
                    needsFreeCadApproval = language == CadScriptLanguage.FREECAD_PYTHON,
                    errorMessage = null,
                    extractedFromMarkdown = false,
                ),
            )
        }
    }

    fun openCadStudio() {
        uiState.update { it.copy(cadStudio = it.cadStudio.copy(isOpen = true)) }
    }

    fun closeCadStudio() {
        uiState.update { it.copy(cadStudio = it.cadStudio.copy(isOpen = false)) }
    }

    fun updateCadScriptSource(text: String) {
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
        val current = uiState.value.cadStudio
        val params = if (current.language == CadScriptLanguage.OPENSCAD) OpenScadCustomizerParser.parse(normalized) else emptyList()
        uiState.update { state ->
            state.copy(
                cadStudio =
                state.cadStudio.copy(
                    source = normalized,
                    originalSource = normalized,
                    customizerParameters = params,
                    parameterOverrides = emptyMap(),
                    compiledResult = null,
                    errorMessage = null,
                    needsFreeCadApproval = state.cadStudio.language == CadScriptLanguage.FREECAD_PYTHON,
                ),
            )
        }
    }

    fun updateCadCustomizerParam(name: String, value: String) {
        val current = uiState.value.cadStudio
        if (current.language != CadScriptLanguage.OPENSCAD) {
            return
        }
        val updatedOverrides = current.parameterOverrides + (name to value)
        val rewrittenSource = OpenScadCustomizerParser.applyParameterValues(current.originalSource, updatedOverrides)
        val reparsed = OpenScadCustomizerParser.parse(rewrittenSource)
        uiState.update { state ->
            state.copy(
                cadStudio =
                state.cadStudio.copy(
                    source = rewrittenSource,
                    customizerParameters = reparsed,
                    parameterOverrides = updatedOverrides,
                    compiledResult = null,
                    errorMessage = null,
                ),
            )
        }
    }

    fun compileCadScript(userApprovedFreeCadExecution: Boolean = false) {
        val studio = uiState.value.cadStudio
        if (studio.isCompiling) {
            return
        }
        if (studio.source.isBlank()) {
            uiState.update { it.copy(cadStudio = it.cadStudio.copy(errorMessage = "Enter or paste a CAD script before compiling.")) }
            return
        }
        if (studio.language == CadScriptLanguage.FREECAD_PYTHON && !userApprovedFreeCadExecution) {
            uiState.update {
                it.copy(
                    cadStudio =
                    it.cadStudio.copy(
                        needsFreeCadApproval = true,
                        errorMessage =
                        "FreeCAD Python executes remotely on your configured HTTPS companion server. " +
                            "Approve execution to continue.",
                    ),
                )
            }
            return
        }
        if (studio.language == CadScriptLanguage.OPENSCAD) {
            try {
                OpenScadSecurityValidator.validate(studio.source)
            } catch (violation: CadScriptException.SecurityPolicyViolation) {
                val message = violation.message ?: "Blocked by offline OpenSCAD security policy."
                val diag = CadDiagnostic(line = null, column = null, isError = true, message = message)
                uiState.update {
                    it.copy(
                        cadStudio =
                        it.cadStudio.copy(
                            diagnostics = listOf(diag),
                            errorMessage = message,
                            compiledResult = null,
                        ),
                    )
                }
                return
            }
        }
        compileJob?.cancel()
        uiState.update {
            it.copy(
                cadStudio =
                it.cadStudio.copy(
                    isCompiling = true,
                    diagnostics = emptyList(),
                    errorMessage = null,
                    needsFreeCadApproval = false,
                ),
            )
        }
        compileJob =
            scope.launch {
                val outputFile = withContext(deps.dispatchers.io) { deps.cadOutputFileProvider(studio.language.extension) }
                try {
                    val result =
                        when (studio.language) {
                            CadScriptLanguage.OPENSCAD ->
                                deps.openScadCompiler.compile(
                                    source = studio.source,
                                    language = CadScriptLanguage.OPENSCAD,
                                    outputStlFile = outputFile,
                                    userApprovedExecution = false,
                                )
                            CadScriptLanguage.FREECAD_PYTHON -> {
                                val companionCfg =
                                    withContext(deps.dispatchers.io) {
                                        deps.credentialStore.loadCompanionConfig()
                                    }
                                if (companionCfg == null || companionCfg.serverUrl.isBlank() || companionCfg.bearerToken.isBlank()) {
                                    uiState.update {
                                        it.copy(
                                            cadStudio =
                                            it.cadStudio.copy(
                                                isCompiling = false,
                                                errorMessage = "Configure your HTTPS CAD companion server URL and bearer token first.",
                                            ),
                                        )
                                    }
                                    return@launch
                                }
                                deps.companionClientFactory(companionCfg).compile(
                                    source = studio.source,
                                    language = CadScriptLanguage.FREECAD_PYTHON,
                                    outputStlFile = outputFile,
                                    userApprovedExecution = true,
                                )
                            }
                        }
                    val warningDiags =
                        result.warnings.map { warning ->
                            CadDiagnostic(line = null, column = null, isError = false, message = warning)
                        }
                    uiState.update { state ->
                        state.copy(
                            cadStudio =
                            state.cadStudio.copy(
                                isCompiling = false,
                                compiledResult = result,
                                diagnostics = warningDiags,
                                errorMessage = null,
                            ),
                            snackbarMessage = "Compiled ${result.triangleCount} triangles successfully.",
                        )
                    }
                } catch (cancelled: CancellationException) {
                    uiState.update { it.copy(cadStudio = it.cadStudio.copy(isCompiling = false)) }
                    throw cancelled
                } catch (error: CadScriptException.CompileFailed) {
                    updateCompileFailure(error.message ?: "CAD compilation failed.", error.diagnostics)
                } catch (error: CadScriptException.UserApprovalRequired) {
                    uiState.update {
                        it.copy(
                            cadStudio =
                            it.cadStudio.copy(
                                isCompiling = false,
                                needsFreeCadApproval = true,
                                errorMessage = error.message,
                            ),
                        )
                    }
                } catch (error: CadScriptException) {
                    updateCompileFailure(error.message ?: "CAD compilation error.", emptyList())
                } catch (error: IOException) {
                    updateCompileFailure("Unable to access CAD output file (${error.javaClass.simpleName}).", emptyList())
                }
            }
    }

    fun placeCompiledCadOnPlate() {
        val result = uiState.value.cadStudio.compiledResult
        if (result == null || result.meshes.isEmpty()) {
            uiState.update { it.copy(snackbarMessage = "Compile a CAD script before placing it on the build plate.") }
            return
        }
        val label = uiState.value.cadStudio.language.displayName
        onPlaceMeshesOnPlate(result.meshes, label)
        uiState.update { it.copy(cadStudio = it.cadStudio.copy(isOpen = false)) }
    }

    fun copyCadErrorPromptForGemini() {
        val studio = uiState.value.cadStudio
        val diagnostics =
            studio.diagnostics.ifEmpty {
                studio.errorMessage
                    ?.takeIf { it.isNotBlank() }
                    ?.let { listOf(CadDiagnostic(line = null, column = null, isError = true, message = it)) }
                    ?: emptyList()
            }
        val prompt = CadMarkdownExtractor.formatErrorPromptForGemini(studio.language, studio.source, diagnostics)
        scope.launch {
            emitEvent(FoldSliceUiEvent.CopyToClipboard(label = "Gemini CAD Repair Prompt", text = prompt))
        }
        uiState.update { it.copy(snackbarMessage = "Copied repair prompt for Gemini.") }
    }

    fun saveCompanionConfig(url: String, token: String) {
        val trimmedUrl = url.trim()
        val trimmedToken = token.trim()
        if (!trimmedUrl.startsWith("https://", ignoreCase = true)) {
            uiState.update {
                it.copy(
                    cadStudio =
                    it.cadStudio.copy(
                        errorMessage = "Companion server URL must use https:// (cleartext http:// is blocked).",
                    ),
                )
            }
            return
        }
        if (trimmedToken.isBlank()) {
            uiState.update { it.copy(cadStudio = it.cadStudio.copy(errorMessage = "Companion bearer token is required.")) }
            return
        }
        val cfg = SavedCompanionConfig(serverUrl = trimmedUrl, bearerToken = trimmedToken)
        scope.launch {
            withContext(deps.dispatchers.io) { deps.credentialStore.saveCompanionConfig(cfg) }
            uiState.update { state ->
                state.copy(
                    cadStudio =
                    state.cadStudio.copy(
                        savedCompanionUrl = cfg.serverUrl,
                        hasCompanionToken = true,
                        errorMessage = null,
                    ),
                    snackbarMessage = "Saved CAD companion credentials securely.",
                )
            }
        }
    }

    fun clearCompanionConfig() {
        scope.launch {
            withContext(deps.dispatchers.io) { deps.credentialStore.clearCompanionConfig() }
            uiState.update { state ->
                state.copy(
                    cadStudio =
                    state.cadStudio.copy(
                        savedCompanionUrl = null,
                        hasCompanionToken = false,
                        errorMessage = null,
                    ),
                    snackbarMessage = "Cleared saved CAD companion credentials.",
                )
            }
        }
    }

    private fun updateCompileFailure(message: String, diagnostics: List<CadDiagnostic>) {
        uiState.update { state ->
            state.copy(
                cadStudio =
                state.cadStudio.copy(
                    isCompiling = false,
                    compiledResult = null,
                    diagnostics = diagnostics,
                    errorMessage = message,
                ),
            )
        }
    }
}
