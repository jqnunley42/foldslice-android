package com.foldslice.slicercore.gcode

import com.foldslice.slicercore.model.HotendMode
import com.foldslice.slicercore.model.PrinterPreset
import com.foldslice.slicercore.model.SlicerException
import java.util.Locale

private const val ASCII_SPACE_CODE: Int = 32
private const val ASCII_DEL_CODE: Int = 127
private const val COORD_TOLERANCE_MM: Double = 1e-3

object CustomGcodeValidator {
    private val WORD_REGEX = Regex("([A-Za-z])(-?\\d+(?:\\.\\d+)?)")

    fun sanitizeComment(
        raw: String,
        maxLength: Int = 200,
    ): String {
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
     * Throws [SlicerException.MalformedFormat] on out-of-range temperatures and
     * [SlicerException.OutOfPrintableBounds] on out-of-bounds absolute `G0`/`G1` moves.
     */
    fun validate(
        gcode: String,
        printer: PrinterPreset,
        hotendMode: HotendMode,
        label: String,
    ): List<String> {
        if (gcode.isBlank()) {
            return emptyList()
        }
        val bounds = printer.effectivePrintableBounds(hotendMode)
        var absoluteMode = true
        val cleanedLines = mutableListOf<String>()

        for ((idx, rawLine) in gcode.lineSequence().withIndex()) {
            val lineNumber = idx + 1
            val stripped =
                rawLine
                    .replace(
                        "\r",
                        "",
                    ).filter { it == '\t' || (it.code >= ASCII_SPACE_CODE && it.code != ASCII_DEL_CODE) }
                    .trim()
            if (stripped.isNotEmpty()) {
                cleanedLines += stripped
                val commandPart = stripped.substringBefore(';').trim()
                if (commandPart.isNotEmpty()) {
                    val head = commandPart.uppercase(Locale.ROOT).split(WHITESPACE_REGEX)[0]
                    absoluteMode =
                        validateCommand(
                            head = head,
                            commandPart = commandPart,
                            absoluteMode = absoluteMode,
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

    private fun validateCommand(
        head: String,
        commandPart: String,
        absoluteMode: Boolean,
        printer: PrinterPreset,
        bounds: com.foldslice.slicercore.model.BoundingBox3,
        label: String,
        lineNumber: Int,
    ): Boolean {
        var nextAbsolute = absoluteMode
        when (head) {
            "G90" -> nextAbsolute = true
            "G91" -> nextAbsolute = false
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
            "G0", "G1", "G00", "G01" ->
                if (absoluteMode) {
                    validateMotionCoords(
                        commandPart = commandPart,
                        bounds = bounds,
                        label = label,
                        lineNumber = lineNumber,
                    )
                }
        }
        return nextAbsolute
    }

    private fun validateTempRange(
        commandPart: String,
        commandName: String,
        maxTempC: Int,
        label: String,
        lineNumber: Int,
    ) {
        val temp = extractWord(commandPart, 'S') ?: extractWord(commandPart, 'R') ?: return
        if (!temp.isFinite() || temp < 0.0 || temp > maxTempC.toDouble()) {
            throw SlicerException.MalformedFormat(
                "$label line $lineNumber: $commandName temperature $temp°C exceeds printer limit [0..$maxTempC°C].",
            )
        }
    }

    private fun validateChamberTemp(
        commandPart: String,
        commandName: String,
        printer: PrinterPreset,
        label: String,
        lineNumber: Int,
    ) {
        val temp = extractWord(commandPart, 'S') ?: extractWord(commandPart, 'R') ?: return
        val allowedMax = if (printer.hasActiveChamber) printer.maxChamberTempC else 0
        if (!temp.isFinite() || temp < 0.0 || temp > allowedMax.toDouble()) {
            throw SlicerException.MalformedFormat(
                "$label line $lineNumber: $commandName chamber temperature $temp°C exceeds " +
                    "${printer.displayName} limit [0..$allowedMax°C].",
            )
        }
    }

    private fun validateMotionCoords(
        commandPart: String,
        bounds: com.foldslice.slicercore.model.BoundingBox3,
        label: String,
        lineNumber: Int,
    ) {
        val x = extractWord(commandPart, 'X')
        val y = extractWord(commandPart, 'Y')
        val z = extractWord(commandPart, 'Z')
        val xInvalid = x != null && (!x.isFinite() || x < bounds.min.x - COORD_TOLERANCE_MM || x > bounds.max.x + COORD_TOLERANCE_MM)
        val yInvalid = y != null && (!y.isFinite() || y < bounds.min.y - COORD_TOLERANCE_MM || y > bounds.max.y + COORD_TOLERANCE_MM)
        val zInvalid = z != null && (!z.isFinite() || z < bounds.min.z - COORD_TOLERANCE_MM || z > bounds.max.z + COORD_TOLERANCE_MM)
        if (xInvalid || yInvalid || zInvalid) {
            throw SlicerException.OutOfPrintableBounds(
                objectName = "$label line $lineNumber",
                printableBounds = bounds,
                message = "$label line $lineNumber contains out-of-bounds move '$commandPart'.",
            )
        }
    }

    private fun extractWord(
        commandPart: String,
        letter: Char,
    ): Double? {
        val target = letter.uppercaseChar()
        for (match in WORD_REGEX.findAll(commandPart)) {
            if (match.groupValues[1][0].uppercaseChar() == target) {
                return match.groupValues[2].toDoubleOrNull()
            }
        }
        return null
    }

    private val WHITESPACE_REGEX = Regex("\\s+")
}
