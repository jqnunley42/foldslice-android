package com.foldslice.cadscript

import java.util.Locale

/**
 * Parses and updates top-level OpenSCAD Customizer parameter assignments before the first `module` or `function`.
 */
object OpenScadCustomizerParser {
    private const val DEFAULT_GROUP: String = "Parameters"
    private const val HIDDEN_GROUP: String = "hidden"
    private const val DECIMAL_INFERRED_STEP: Double = 0.1
    private const val INTEGER_INFERRED_STEP: Double = 1.0

    private val GROUP_HEADER_REGEX = Regex("""^\s*/\*\s*\[([^\]]+)]\s*\*/\s*$""")
    private val STOP_DECLARATION_REGEX = Regex("""^\s*(?:module|function)\s*(?:[A-Za-z_][A-Za-z0-9_]*\s*)?\(""")
    private val ASSIGNMENT_REGEX = Regex("""^(\s*)([A-Za-z_][A-Za-z0-9_]*)(\s*=\s*)(.+)$""")
    private val NUMBER_LITERAL_REGEX = Regex("""^[+-]?(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][+-]?\d+)?$""")
    private val LINE_COMMENT_BRACKET_REGEX = Regex("""//\s*\[([^\]]+)]""")
    private val LINE_WITH_ENDING_REGEX = Regex("""([^\r\n]*)(\r\n|\n|\r|$)""")

    /**
     * Parses visible top-level Customizer parameters, tracking `/* [Group] */` and skipping `/* [Hidden] */`.
     */
    fun parse(source: String): List<CustomizerParameter> {
        val normalized = source.replace("\r\n", "\n").replace('\r', '\n')
        val state = ScanState()
        for (line in normalized.lineSequence()) {
            if (!state.consumeForParse(line)) {
                break
            }
        }
        return state.parameters
    }

    /**
     * Replaces targeted top-level Customizer assignment values while preserving inline `// [...]` comments and line endings.
     */
    fun applyParameterValues(source: String, overrides: Map<String, String>): String {
        if (overrides.isEmpty()) {
            return source
        }
        val output = StringBuilder(source.length)
        val state = ScanState()
        for (match in LINE_WITH_ENDING_REGEX.findAll(source)) {
            if (!match.range.isEmpty() || match.value.isNotEmpty()) {
                val line = match.groupValues[1]
                val ending = match.groupValues[2]
                output.append(state.rewriteLine(line, overrides)).append(ending)
            }
        }
        return output.toString()
    }

    private class ScanState {
        val parameters = mutableListOf<CustomizerParameter>()
        private var currentGroup = DEFAULT_GROUP
        private var inHiddenGroup = false
        private var inBlockComment = false
        private var stopped = false

        fun consumeForParse(line: String): Boolean {
            val groupMatch = if (!inBlockComment) GROUP_HEADER_REGEX.matchEntire(line) else null
            if (groupMatch != null) {
                updateGroup(groupMatch.groupValues[1].trim())
                return true
            }
            val strippedLine = stripCommentsPreservingLine(line, inBlockComment)
            inBlockComment = strippedLine.endsInBlockComment
            val codeOnly = strippedLine.code
            if (codeOnly.isNotBlank() && STOP_DECLARATION_REGEX.containsMatchIn(codeOnly)) {
                return false
            }
            if (codeOnly.isNotBlank() && !inHiddenGroup) {
                parseAssignmentLine(line, currentGroup)?.let { parameters += it }
            }
            return true
        }

        fun rewriteLine(line: String, overrides: Map<String, String>): String {
            if (stopped) {
                return line
            }
            val groupMatch = if (!inBlockComment) GROUP_HEADER_REGEX.matchEntire(line) else null
            if (groupMatch != null) {
                updateGroup(groupMatch.groupValues[1].trim())
                return line
            }
            val stripped = stripCommentsPreservingLine(line, inBlockComment)
            inBlockComment = stripped.endsInBlockComment
            if (stripped.code.isNotBlank() && STOP_DECLARATION_REGEX.containsMatchIn(stripped.code)) {
                stopped = true
                return line
            }
            return if (inHiddenGroup) line else rewriteAssignmentLine(line, overrides)
        }

        private fun updateGroup(parsedGroup: String) {
            if (parsedGroup.equals(HIDDEN_GROUP, ignoreCase = true)) {
                inHiddenGroup = true
                currentGroup = parsedGroup
            } else {
                inHiddenGroup = false
                currentGroup = parsedGroup.ifEmpty { DEFAULT_GROUP }
            }
        }
    }

    private fun parseAssignmentLine(rawLine: String, group: String): CustomizerParameter? {
        val parts = splitTopLevelAssignment(rawLine) ?: return null
        val name = parts.name
        val valueRaw = parts.valueRaw.trim()
        val trailingComment = parts.trailing.substring(1)
        val bracketSpec = extractBracketSpec(trailingComment)
        val label = humanizeName(name)

        return when {
            valueRaw == "true" || valueRaw == "false" -> {
                CustomizerParameter(
                    name = name,
                    label = label,
                    group = group,
                    type = CustomizerParamType.BOOLEAN,
                    currentValue = valueRaw,
                )
            }
            isQuotedStringLiteral(valueRaw) -> {
                val unquoted = unquoteStringLiteral(valueRaw)
                val options = parseOptionSpec(bracketSpec).orEmpty()
                CustomizerParameter(
                    name = name,
                    label = label,
                    group = group,
                    type = CustomizerParamType.STRING_OPTION,
                    currentValue = unquoted,
                    options = options,
                )
            }
            NUMBER_LITERAL_REGEX.matches(valueRaw) -> {
                parseNumericParameter(name, label, group, valueRaw, bracketSpec)
            }
            else -> null
        }
    }

    private fun parseNumericParameter(
        name: String,
        label: String,
        group: String,
        valueRaw: String,
        bracketSpec: String?,
    ): CustomizerParameter {
        if (bracketSpec != null) {
            val dropdownOptions = parseOptionSpec(bracketSpec)
            if (dropdownOptions != null && dropdownOptions.isNotEmpty()) {
                return CustomizerParameter(
                    name = name,
                    label = label,
                    group = group,
                    type = CustomizerParamType.STRING_OPTION,
                    currentValue = valueRaw,
                    options = dropdownOptions,
                )
            }

            val range = parseRangeSpec(bracketSpec)
            if (range != null) {
                return CustomizerParameter(
                    name = name,
                    label = label,
                    group = group,
                    type = CustomizerParamType.NUMBER,
                    currentValue = valueRaw,
                    min = range.min,
                    max = range.max,
                    step = range.step,
                )
            }
        }

        return CustomizerParameter(
            name = name,
            label = label,
            group = group,
            type = CustomizerParamType.NUMBER,
            currentValue = valueRaw,
        )
    }

    private fun rewriteAssignmentLine(rawLine: String, overrides: Map<String, String>): String {
        val parts = splitTopLevelAssignment(rawLine) ?: return rawLine
        val override = overrides[parts.name] ?: return rawLine
        val valueTrimmed = parts.valueRaw.trim()
        val leadingWs = parts.valueRaw.takeWhile { it.isWhitespace() }
        val trailingWs = parts.valueRaw.takeLastWhile { it.isWhitespace() }
        val formattedReplacement = formatSafeReplacementValue(parts.name, valueTrimmed, override)
        return "${parts.indent}${parts.name}${parts.equalsPart}$leadingWs$formattedReplacement$trailingWs${parts.trailing}"
    }

    private fun formatSafeReplacementValue(paramName: String, originalValue: String, override: String): String {
        val trimmedOverride = override.trim()
        require(!trimmedOverride.contains('\n') && !trimmedOverride.contains('\r')) {
            "Override value for parameter '$paramName' must not contain newlines."
        }

        return when {
            originalValue == "true" || originalValue == "false" -> {
                val lower = trimmedOverride.lowercase(Locale.ROOT)
                require(lower == "true" || lower == "false") {
                    "Boolean parameter '$paramName' requires 'true' or 'false', got '$override'."
                }
                lower
            }
            isQuotedStringLiteral(originalValue) -> {
                val inner = if (isQuotedStringLiteral(trimmedOverride)) unquoteStringLiteral(trimmedOverride) else override
                quoteStringLiteral(inner)
            }
            NUMBER_LITERAL_REGEX.matches(originalValue) -> {
                require(NUMBER_LITERAL_REGEX.matches(trimmedOverride) && trimmedOverride.toDoubleOrNull()?.isFinite() == true) {
                    "Numeric parameter '$paramName' requires a finite number, got '$override'."
                }
                trimmedOverride
            }
            else -> throw IllegalArgumentException("Unsupported assignment literal for parameter '$paramName': '$originalValue'.")
        }
    }

    private fun splitTopLevelAssignment(line: String): AssignmentParts? {
        val match = ASSIGNMENT_REGEX.matchEntire(line) ?: return null
        val indent = match.groupValues[1]
        val name = match.groupValues[2]
        val equalsPart = match.groupValues[3]
        val rest = match.groupValues[4]
        val semiIndex = findTopLevelSemicolon(rest)
        if (semiIndex < 0) {
            return null
        }
        return AssignmentParts(
            indent = indent,
            name = name,
            equalsPart = equalsPart,
            valueRaw = rest.substring(0, semiIndex),
            trailing = rest.substring(semiIndex),
        )
    }

    private fun findTopLevelSemicolon(text: String): Int {
        var inString = false
        var escaped = false
        for (i in text.indices) {
            val ch = text[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
                continue
            }
            if (ch == '"') {
                inString = true
            } else if (ch == '/' && i + 1 < text.length && text[i + 1] == '/') {
                return -1
            } else if (ch == ';') {
                return i
            }
        }
        return -1
    }

    private fun extractBracketSpec(commentPart: String): String? = LINE_COMMENT_BRACKET_REGEX.find(commentPart)?.groupValues?.get(1)?.trim()

    private fun parseRangeSpec(spec: String): NumericRange? {
        if (spec.contains(',')) {
            return null
        }
        val tokens = spec.split(':').map { it.trim() }
        return when (tokens.size) {
            2 -> buildTwoPartRange(tokens[0], tokens[1])
            3 -> buildThreePartRange(tokens[0], tokens[1], tokens[2])
            else -> null
        }
    }

    private fun buildTwoPartRange(minToken: String, maxToken: String): NumericRange? {
        val min = minToken.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
        val max = maxToken.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
        if (min > max) {
            return null
        }
        val hasDecimal = minToken.contains('.') || maxToken.contains('.')
        val inferredStep = if (hasDecimal) DECIMAL_INFERRED_STEP else INTEGER_INFERRED_STEP
        return NumericRange(min = min, max = max, step = inferredStep)
    }

    private fun buildThreePartRange(minToken: String, stepToken: String, maxToken: String): NumericRange? {
        val min = minToken.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
        val step = stepToken.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
        val max = maxToken.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
        if (step <= 0.0 || min > max) {
            return null
        }
        return NumericRange(min = min, max = max, step = step)
    }

    private fun parseOptionSpec(spec: String?): List<String>? {
        if (spec == null || !spec.contains(',')) {
            return null
        }
        val options =
            spec
                .split(',')
                .map { raw -> raw.trim() }
                .filter { it.isNotEmpty() }
                .map { entry ->
                    val candidate = entry.substringBefore(':').trim()
                    if (isQuotedStringLiteral(candidate)) unquoteStringLiteral(candidate) else candidate
                }
        return options.ifEmpty { null }
    }

    private fun isQuotedStringLiteral(value: String): Boolean = value.length >= 2 && value.startsWith('"') && value.endsWith('"')

    private fun unquoteStringLiteral(value: String): String {
        val inner = value.substring(1, value.length - 1)
        val out = StringBuilder(inner.length)
        var i = 0
        while (i < inner.length) {
            val ch = inner[i]
            if (ch == '\\' && i + 1 < inner.length) {
                val next = inner[i + 1]
                when (next) {
                    '"' -> out.append('"')
                    '\\' -> out.append('\\')
                    'n' -> out.append('\n')
                    't' -> out.append('\t')
                    else -> out.append(next)
                }
                i += 2
            } else {
                out.append(ch)
                i += 1
            }
        }
        return out.toString()
    }

    private fun quoteStringLiteral(value: String): String = buildString(value.length + 2) {
        append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                else -> append(ch)
            }
        }
        append('"')
    }

    private fun humanizeName(name: String): String = name
        .split('_')
        .filter { it.isNotEmpty() }
        .joinToString(" ") { part -> part.replaceFirstChar { it.titlecase(Locale.ROOT) } }
        .ifEmpty { name }

    private fun stripCommentsPreservingLine(line: String, startInBlockComment: Boolean): StrippedLine {
        val out = StringBuilder(line.length)
        var i = 0
        var inBlock = startInBlockComment
        var inString = false
        var escaped = false

        while (i < line.length) {
            val ch = line[i]
            val next = if (i + 1 < line.length) line[i + 1] else '\u0000'
            when {
                inBlock -> {
                    if (ch == '*' && next == '/') {
                        inBlock = false
                        i += 2
                    } else {
                        i += 1
                    }
                }
                inString -> {
                    out.append(ch)
                    if (escaped) {
                        escaped = false
                    } else if (ch == '\\') {
                        escaped = true
                    } else if (ch == '"') {
                        inString = false
                    }
                    i += 1
                }
                ch == '/' && next == '/' -> break
                ch == '/' && next == '*' -> {
                    inBlock = true
                    out.append(' ')
                    i += 2
                }
                ch == '"' -> {
                    inString = true
                    out.append(ch)
                    i += 1
                }
                else -> {
                    out.append(ch)
                    i += 1
                }
            }
        }
        return StrippedLine(code = out.toString(), endsInBlockComment = inBlock)
    }

    private data class AssignmentParts(
        val indent: String,
        val name: String,
        val equalsPart: String,
        val valueRaw: String,
        val trailing: String,
    )

    private data class NumericRange(val min: Double, val max: Double, val step: Double)

    private data class StrippedLine(val code: String, val endsInBlockComment: Boolean)
}
