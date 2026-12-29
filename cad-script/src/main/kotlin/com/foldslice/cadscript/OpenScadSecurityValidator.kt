package com.foldslice.cadscript

/**
 * Enforces the offline OpenSCAD sandbox security policy and parses OpenSCAD compiler diagnostics.
 */
object OpenScadSecurityValidator {
    private val FORBIDDEN_DIRECTIVES =
        listOf(
            "import()" to Regex("""(?<![A-Za-z0-9_$])import\s*\("""),
            "surface()" to Regex("""(?<![A-Za-z0-9_$])surface\s*\("""),
            "include <...>" to Regex("""(?<![A-Za-z0-9_$])include\s*<"""),
            "use <...>" to Regex("""(?<![A-Za-z0-9_$])use\s*<"""),
        )

    private val LINE_NUMBER_REGEX = Regex("""\bline\s+(\d+)(?:\s*,\s*col(?:umn)?\s+(\d+)|:(\d+))?""", RegexOption.IGNORE_CASE)
    private val PARSER_ERROR_PREFIX_REGEX = Regex("""^Parser error\b""", RegexOption.IGNORE_CASE)
    private val CANT_PARSE_REGEX = Regex("""^Can't parse file\b""", RegexOption.IGNORE_CASE)

    /**
     * Scans OpenSCAD source outside comments and string literals and rejects filesystem read directives.
     */
    fun validate(source: String) {
        val scrubbed = stripCommentsAndStringContents(source)
        for ((directiveName, regex) in FORBIDDEN_DIRECTIVES) {
            val match = regex.find(scrubbed) ?: continue
            val lineNumber = countLineNumber(scrubbed, match.range.first)
            throw CadScriptException.SecurityPolicyViolation(
                "Blocked OpenSCAD directive '$directiveName' at line $lineNumber: " +
                    "FoldSlice's offline OpenSCAD sandbox forbids filesystem read directives (import, surface, include, use).",
            )
        }
    }

    /**
     * Parses OpenSCAD stdout/stderr lines into structured [CadDiagnostic] entries.
     */
    fun parseDiagnostics(lines: Iterable<String>): List<CadDiagnostic> {
        val diagnostics = mutableListOf<CadDiagnostic>()
        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty()) {
                continue
            }
            val parsed = parseSingleLine(line)
            if (parsed != null) {
                diagnostics += parsed
            }
        }
        return diagnostics
    }

    /**
     * Convenience overload parsing multi-line OpenSCAD output text into [CadDiagnostic] entries.
     */
    fun parseDiagnostics(output: String): List<CadDiagnostic> = parseDiagnostics(output.lineSequence().asIterable())

    private fun parseSingleLine(line: String): CadDiagnostic? {
        val isError: Boolean
        val message: String
        when {
            line.startsWith("ERROR:", ignoreCase = true) -> {
                isError = true
                message = line.substringAfter(':').trim().ifEmpty { line }
            }
            line.startsWith("WARNING:", ignoreCase = true) -> {
                isError = false
                message = line.substringAfter(':').trim().ifEmpty { line }
            }
            PARSER_ERROR_PREFIX_REGEX.containsMatchIn(line) || CANT_PARSE_REGEX.containsMatchIn(line) -> {
                isError = true
                message = line
            }
            else -> return null
        }

        val locMatch = LINE_NUMBER_REGEX.find(line)
        val lineNum = locMatch?.groupValues?.get(1)?.toIntOrNull()
        val colNum =
            locMatch
                ?.let { match ->
                    match.groupValues[2].ifEmpty { match.groupValues[3] }
                }?.toIntOrNull()

        return CadDiagnostic(
            line = lineNum,
            column = colNum,
            isError = isError,
            message = message,
        )
    }

    private fun stripCommentsAndStringContents(source: String): String {
        val normalized = source.replace("\r\n", "\n").replace('\r', '\n')
        val out = StringBuilder(normalized.length)
        var i = 0
        var inLineComment = false
        var inBlockComment = false
        var inString = false
        var escaped = false

        while (i < normalized.length) {
            val ch = normalized[i]
            val next = if (i + 1 < normalized.length) normalized[i + 1] else '\u0000'
            when {
                inLineComment -> {
                    if (ch == '\n') {
                        inLineComment = false
                        out.append('\n')
                    } else {
                        out.append(' ')
                    }
                    i += 1
                }
                inBlockComment -> {
                    if (ch == '*' && next == '/') {
                        inBlockComment = false
                        out.append("  ")
                        i += 2
                    } else {
                        out.append(if (ch == '\n') '\n' else ' ')
                        i += 1
                    }
                }
                inString -> {
                    if (escaped) {
                        escaped = false
                    } else if (ch == '\\') {
                        escaped = true
                    } else if (ch == '"') {
                        inString = false
                        out.append('"')
                    } else if (ch == '\n') {
                        out.append('\n')
                    }
                    i += 1
                }
                ch == '/' && next == '/' -> {
                    inLineComment = true
                    out.append("  ")
                    i += 2
                }
                ch == '/' && next == '*' -> {
                    inBlockComment = true
                    out.append("  ")
                    i += 2
                }
                ch == '"' -> {
                    inString = true
                    out.append('"')
                    i += 1
                }
                else -> {
                    out.append(ch)
                    i += 1
                }
            }
        }
        return out.toString()
    }

    private fun countLineNumber(text: String, offset: Int): Int {
        var line = 1
        for (i in 0 until offset) {
            if (text[i] == '\n') {
                line += 1
            }
        }
        return line
    }
}
