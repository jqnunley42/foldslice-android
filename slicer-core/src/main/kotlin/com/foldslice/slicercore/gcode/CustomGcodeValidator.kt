package com.foldslice.slicercore.gcode

import com.foldslice.slicercore.model.HotendMode
import com.foldslice.slicercore.model.PrinterPreset
import com.foldslice.slicercore.model.SlicerException
import java.util.Locale

private const val ASCII_SPACE_CODE: Int = 32
private const val ASCII_DEL_CODE: Int = 127
private const val COORD_TOLERANCE_MM: Double = 1e-3

object CustomGcodeValidator {
    private val LINE_NUMBER_PREFIX_REGEX = Regex("^N\\d+\\s+")
    private val COMMAND_HEAD_REGEX = Regex("^([GM])(\\d+)")
    private val WORD_REGEX = Regex("([A-Za-z])([+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][+-]?\\d+)?)")

    fun sanitizeComment(raw: String, maxLength: Int = 200): String {
        val sb = StringBuilder(minOf(raw.length, maxLength))
        for (ch in raw) {
            if (sb.length >= maxLength) {
                break
            }
            val code = ch.code
            if (ch == '\r' || ch == '\n' || ch == '\t') {
                sb.append(' ')
            } else if (code >= ASCII_SPACE_CODE && code != ASCII_DEL_CODE && !Character.isISOControl(ch)) {
                sb.append(ch)
            }
        }
        return sb.toString().trim()
    }

    /**
     * Validates custom G-code snippets against hardware thermal caps and printable coordinates.
     * Throws [SlicerException.MalformedFormat] on out-of-range temperatures, scientific notation,
     * relative positioning (`G91`), or arc moves (`G2`/`G3`), and
     * [SlicerException.OutOfPrintableBounds] on out-of-bounds `G0`/`G1` moves.
     */
    fun validate(gcode: String, printer: PrinterPreset, hotendMode: HotendMode, label: String): List<String> {
        if (gcode.isBlank()) {
            return emptyList()
        }
        val bounds = printer.effectivePrintableBounds(hotendMode)
        val cleanedLines = mutableListOf<String>()

        for ((idx, rawLine) in gcode.lineSequence().withIndex()) {
            val lineNumber = idx + 1
            val stripped =
                rawLine
                    .replace("\r", "")
                    .filter { it == '\t' || (it.code >= ASCII_SPACE_CODE && it.code != ASCII_DEL_CODE && !Character.isISOControl(it)) }
                    .trim()
            if (stripped.isNotEmpty()) {
                cleanedLines += stripped
                val commandPart = stripped.substringBefore(';').trim()
                if (commandPart.isNotEmpty()) {
                    val normalizedCommand = commandPart.uppercase(Locale.ROOT).replaceFirst(LINE_NUMBER_PREFIX_REGEX, "")
                    val head = parseCommandHead(normalizedCommand)
                    validateCommand(
                        head = head,
                        commandPart = normalizedCommand,
                        printer = printer,
                        bounds = bounds,
                        label = label,
                        lineNumber = lineNumber,
                    )
                }
            }
        }
        return cleanedLines
    }

    private fun parseCommandHead(upperCommand: String): String {
        val match = COMMAND_HEAD_REGEX.find(upperCommand) ?: return upperCommand.split(WHITESPACE_REGEX)[0]
        val prefix = match.groupValues[1]
        val digits = match.groupValues[2].trimStart('0').ifEmpty { "0" }
        return "$prefix$digits"
    }

    private fun validateCommand(
        head: String,
        commandPart: String,
        printer: PrinterPreset,
        bounds: com.foldslice.slicercore.model.BoundingBox3,
        label: String,
        lineNumber: Int,
    ) {
        when (head) {
            "G90" -> Unit
            "G91" ->
                throw SlicerException.MalformedFormat(
                    "$label line $lineNumber: Relative positioning (G91) is not permitted in custom G-code.",
                )
            "G2", "G3" ->
                throw SlicerException.MalformedFormat(
                    "$label line $lineNumber: Arc move ($head) is not permitted in custom G-code; use bounded G0/G1 moves.",
                )
            "M104", "M109" ->
                validateTempRange(
                    commandPart = commandPart,
                    commandName = head,
                    maxTempC = printer.maxNozzleTempC,
                    label = label,
                    lineNumber = lineNumber,
                )
            "M140", "M190" ->
                validateTempRange(
                    commandPart = commandPart,
                    commandName = head,
                    maxTempC = printer.maxBedTempC,
                    label = label,
                    lineNumber = lineNumber,
                )
            "M141", "M191" ->
                validateChamberTemp(
                    commandPart = commandPart,
                    commandName = head,
                    printer = printer,
                    label = label,
                    lineNumber = lineNumber,
                )
            "G0", "G1" ->
                validateMotionCoords(
                    commandPart = commandPart,
                    bounds = bounds,
                    label = label,
                    lineNumber = lineNumber,
                )
        }
    }

    private fun validateTempRange(commandPart: String, commandName: String, maxTempC: Int, label: String, lineNumber: Int) {
        val temps = extractWords(commandPart, 'S', label, lineNumber) + extractWords(commandPart, 'R', label, lineNumber)
        for (temp in temps) {
            if (!temp.isFinite() || temp < 0.0 || temp > maxTempC.toDouble()) {
                throw SlicerException.MalformedFormat(
                    "$label line $lineNumber: $commandName temperature $temp°C exceeds printer limit [0..$maxTempC°C].",
                )
            }
        }
    }

    private fun validateChamberTemp(commandPart: String, commandName: String, printer: PrinterPreset, label: String, lineNumber: Int) {
        val temps = extractWords(commandPart, 'S', label, lineNumber) + extractWords(commandPart, 'R', label, lineNumber)
        val allowedMax = if (printer.hasActiveChamber) printer.maxChamberTempC else 0
        for (temp in temps) {
            if (!temp.isFinite() || temp < 0.0 || temp > allowedMax.toDouble()) {
                throw SlicerException.MalformedFormat(
                    "$label line $lineNumber: $commandName chamber temperature $temp°C exceeds " +
                        "${printer.displayName} limit [0..$allowedMax°C].",
                )
            }
        }
    }

    private fun validateMotionCoords(
        commandPart: String,
        bounds: com.foldslice.slicercore.model.BoundingBox3,
        label: String,
        lineNumber: Int,
    ) {
        val xValues = extractWords(commandPart, 'X', label, lineNumber)
        val yValues = extractWords(commandPart, 'Y', label, lineNumber)
        val zValues = extractWords(commandPart, 'Z', label, lineNumber)
        val xInvalid = xValues.any { x -> !x.isFinite() || x < bounds.min.x - COORD_TOLERANCE_MM || x > bounds.max.x + COORD_TOLERANCE_MM }
        val yInvalid = yValues.any { y -> !y.isFinite() || y < bounds.min.y - COORD_TOLERANCE_MM || y > bounds.max.y + COORD_TOLERANCE_MM }
        val zInvalid = zValues.any { z -> !z.isFinite() || z < bounds.min.z - COORD_TOLERANCE_MM || z > bounds.max.z + COORD_TOLERANCE_MM }
        if (xInvalid || yInvalid || zInvalid) {
            throw SlicerException.OutOfPrintableBounds(
                objectName = "$label line $lineNumber",
                printableBounds = bounds,
                message = "$label line $lineNumber contains out-of-bounds move '$commandPart'.",
            )
        }
    }

    private fun extractWords(commandPart: String, letter: Char, label: String, lineNumber: Int): List<Double> {
        val target = letter.uppercaseChar()
        val results = mutableListOf<Double>()
        for (match in WORD_REGEX.findAll(commandPart)) {
            if (match.groupValues[1][0].uppercaseChar() == target) {
                val rawValue = match.groupValues[2]
                if (rawValue.contains('e', ignoreCase = true)) {
                    throw SlicerException.MalformedFormat(
                        "$label line $lineNumber: Scientific notation in parameter '$target$rawValue' is not permitted " +
                            "(separate parameters with spaces).",
                    )
                }
                val parsed =
                    rawValue.toDoubleOrNull()
                        ?: throw SlicerException.MalformedFormat(
                            "$label line $lineNumber: Invalid numeric parameter '$target$rawValue'.",
                        )
                results += parsed
            }
        }
        return results
    }

    private val WHITESPACE_REGEX = Regex("\\s+")
}
