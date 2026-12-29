package com.foldslice.cadscript

import java.util.Locale

/**
 * CAD script extracted from a Gemini chat response or raw pasted text.
 */
data class ExtractedCadScript(val language: CadScriptLanguage, val source: String, val extractedFromMarkdown: Boolean)

/**
 * Extracts runnable OpenSCAD or FreeCAD Python scripts from Gemini replies and formats repair prompts.
 */
object CadMarkdownExtractor {
    private const val MIN_FENCE_TICKS: Int = 3
    private val FENCE_OPEN_REGEX = Regex("""^\s*(`{3,})\s*([^\s`]*)[^\n]*$""")

    private val FREECAD_STRONG_PATTERNS =
        listOf(
            Regex("""(?m)^\s*import\s+FreeCAD\b"""),
            Regex("""(?m)^\s*from\s+FreeCAD\s+import\b"""),
            Regex("""(?m)^\s*import\s+Part\b"""),
            Regex("""(?m)^\s*from\s+Part\s+import\b"""),
            Regex("""\bFreeCAD\.newDocument\s*\("""),
            Regex("""\bPart\.make[A-Za-z0-9_]*\s*\("""),
            Regex("""\bApp\.newDocument\s*\("""),
        )

    private val OPENSCAD_PATTERNS =
        listOf(
            Regex("""(?<![A-Za-z0-9_$])cube\s*\("""),
            Regex("""(?<![A-Za-z0-9_$])cylinder\s*\("""),
            Regex("""(?<![A-Za-z0-9_$])sphere\s*\("""),
            Regex("""(?<![A-Za-z0-9_$])difference\s*\("""),
            Regex("""(?<![A-Za-z0-9_$])union\s*\("""),
            Regex("""(?<![A-Za-z0-9_$])intersection\s*\("""),
            Regex("""(?<![A-Za-z0-9_$])linear_extrude\s*\("""),
            Regex("""(?<![A-Za-z0-9_$])rotate_extrude\s*\("""),
            Regex("""(?<![A-Za-z0-9_$])module\s+[A-Za-z_][A-Za-z0-9_]*\s*\("""),
            Regex("""[$]fn\s*="""),
            Regex("""[$]fa\s*="""),
            Regex("""[$]fs\s*="""),
        )

    /**
     * Extracts the largest supported fenced CAD code block (`openscad`, `scad`, `python`, `py`, `freecad`).
     * Falls back to heuristic detection on raw script text when no matching fenced block exists.
     */
    fun extract(replyText: String): ExtractedCadScript? {
        val normalized = normalizeLineEndings(replyText)
        if (normalized.isBlank()) {
            return null
        }

        val fencedBlocks = parseFencedCadBlocks(normalized)
        if (fencedBlocks.isNotEmpty()) {
            return fencedBlocks.maxBy { it.source.length }
        }

        val detectedLanguage = detectRawLanguage(normalized) ?: return null
        return ExtractedCadScript(
            language = detectedLanguage,
            source = normalized.trim(),
            extractedFromMarkdown = false,
        )
    }

    /**
     * Builds a ready-to-paste Gemini follow-up prompt containing compiler diagnostics and the failing source.
     */
    fun formatErrorPromptForGemini(language: CadScriptLanguage, source: String, diagnostics: List<CadDiagnostic>): String {
        val normalizedSource = normalizeLineEndings(source).trimEnd('\n')
        val fenceTag =
            when (language) {
                CadScriptLanguage.OPENSCAD -> "openscad"
                CadScriptLanguage.FREECAD_PYTHON -> "python"
            }
        val fence = chooseSafeFence(normalizedSource)
        val diagnosticsBlock = formatDiagnosticsList(diagnostics)
        val policyNote =
            if (language == CadScriptLanguage.OPENSCAD) {
                "\nKeep the script self-contained and do not use import(), surface(), include <...>, or use <...>."
            } else {
                ""
            }

        return buildString {
            appendLine("The following ${language.displayName} script failed to compile in FoldSlice.")
            appendLine("Please fix all reported errors and return one complete, self-contained runnable `$fenceTag` code block.")
            if (policyNote.isNotEmpty()) {
                appendLine(policyNote.trimStart())
            }
            appendLine()
            appendLine("Compiler diagnostics:")
            appendLine(diagnosticsBlock)
            appendLine()
            appendLine("Original script:")
            appendLine("$fence$fenceTag")
            appendLine(normalizedSource)
            append(fence)
        }
    }

    private fun parseFencedCadBlocks(normalized: String): List<ExtractedCadScript> {
        val lines = normalized.split('\n')
        val results = mutableListOf<ExtractedCadScript>()

        var inBlock = false
        var activeFenceLength = 0
        var activeLanguage: CadScriptLanguage? = null
        val blockLines = mutableListOf<String>()

        for (line in lines) {
            if (!inBlock) {
                val openMatch = FENCE_OPEN_REGEX.matchEntire(line)
                if (openMatch != null) {
                    inBlock = true
                    activeFenceLength = openMatch.groupValues[1].length
                    activeLanguage = mapFenceTagToLanguage(openMatch.groupValues[2])
                    blockLines.clear()
                }
            } else if (isClosingFence(line, activeFenceLength)) {
                val language = activeLanguage
                if (language != null) {
                    val content = blockLines.joinToString("\n").trim('\n')
                    if (content.isNotBlank()) {
                        results +=
                            ExtractedCadScript(
                                language = language,
                                source = content,
                                extractedFromMarkdown = true,
                            )
                    }
                }
                inBlock = false
                activeFenceLength = 0
                activeLanguage = null
                blockLines.clear()
            } else {
                blockLines += line
            }
        }
        return results
    }

    private fun isClosingFence(line: String, minTicks: Int): Boolean {
        val trimmed = line.trim()
        if (trimmed.length < minTicks) {
            return false
        }
        for (ch in trimmed) {
            if (ch != '`') {
                return false
            }
        }
        return true
    }

    private fun mapFenceTagToLanguage(rawTag: String): CadScriptLanguage? = when (rawTag.trim().lowercase(Locale.ROOT)) {
        "openscad", "scad" -> CadScriptLanguage.OPENSCAD
        "python", "py", "freecad" -> CadScriptLanguage.FREECAD_PYTHON
        else -> null
    }

    private fun detectRawLanguage(text: String): CadScriptLanguage? {
        val hasFreeCad = FREECAD_STRONG_PATTERNS.any { it.containsMatchIn(text) }
        val hasOpenScad = OPENSCAD_PATTERNS.any { it.containsMatchIn(text) }
        return when {
            hasFreeCad -> CadScriptLanguage.FREECAD_PYTHON
            hasOpenScad -> CadScriptLanguage.OPENSCAD
            else -> null
        }
    }

    private fun formatDiagnosticsList(diagnostics: List<CadDiagnostic>): String {
        if (diagnostics.isEmpty()) {
            return "- No structured diagnostics were reported."
        }
        return diagnostics.joinToString("\n") { diag ->
            val severity = if (diag.isError) "ERROR" else "WARNING"
            val location =
                when {
                    diag.line != null && diag.column != null -> " (line ${diag.line}, col ${diag.column})"
                    diag.line != null -> " (line ${diag.line})"
                    else -> ""
                }
            "- [$severity]$location ${diag.message}"
        }
    }

    private fun chooseSafeFence(source: String): String {
        var maxRun = 0
        var currentRun = 0
        for (ch in source) {
            if (ch == '`') {
                currentRun += 1
                if (currentRun > maxRun) {
                    maxRun = currentRun
                }
            } else {
                currentRun = 0
            }
        }
        return "`".repeat(maxOf(MIN_FENCE_TICKS, maxRun + 1))
    }

    private fun normalizeLineEndings(text: String): String = text.replace("\r\n", "\n").replace('\r', '\n')
}
