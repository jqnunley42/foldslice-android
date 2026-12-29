package com.foldslice.bambulan.hms

import com.foldslice.bambulan.model.BambuHmsAlert
import com.foldslice.bambulan.model.HmsSeverity

/**
 * Decodes Bambu Lab Health Management System (HMS) numeric `attr`/`code` pairs into canonical
 * uppercase `XXXX-XXXX` hex identifiers, severity levels, and plain-English guidance.
 */
object BambuHmsDecoder {
    private const val UINT32_MASK = 0xFFFF_FFFFL
    private const val HALF_WORD_MASK = 0xFFFFL
    private const val HALF_WORD_SHIFT = 16
    private const val HALF_WORD_HEX_LENGTH = 4
    private const val HEX_RADIX = 16

    private const val SEVERITY_FATAL = 1
    private const val SEVERITY_SERIOUS = 2
    private const val SEVERITY_WARNING = 3
    private const val SEVERITY_INFO = 4

    private const val MODULE_MOTION = 0x0300
    private const val MODULE_SYSTEM = 0x0500
    private const val MODULE_AMS = 0x0700
    private const val MODULE_AMS_FILAMENT_SWITCH = 0x0701
    private const val MODULE_LIDAR_CAMERA = 0x0C00
    private const val MODULE_TOOLHEAD = 0x1200

    private const val SUBCODE_MC_HOMING_MIN = 0x0A00
    private const val SUBCODE_MC_HOMING_MAX = 0x0F00
    private const val SUBCODE_MC_BED_LEVEL = 0x0D00
    private const val SUBCODE_SYSTEM_TEMP = 0x0200
    private const val SUBCODE_AMS_CUTTER = 0x4000
    private const val SUBCODE_TOOLHEAD_FAN = 0x0200
    private const val SUBCODE_TOOLHEAD_CLOG = 0x0100

    /**
     * Decodes a raw HMS `(attr, code)` pair into a structured [BambuHmsAlert].
     */
    fun decode(attr: Long, code: Long): BambuHmsAlert {
        val maskedAttr = attr and UINT32_MASK
        val maskedCode = code and UINT32_MASK
        val attrHex = formatHexGroup(maskedAttr)
        val codeHex = formatHexGroup(maskedCode)
        val severity = decodeSeverity(maskedCode)
        val (title, actionHint) = describeAlert(maskedAttr, attrHex, codeHex)
        return BambuHmsAlert(
            attrHex = attrHex,
            codeHex = codeHex,
            severity = severity,
            title = title,
            actionHint = actionHint,
        )
    }

    /**
     * Parses a decimal string or hex string (with `0x` prefix, `-` group separator, or hex digits
     * `A-F`/`a-f`) into an unsigned 32-bit value stored in a [Long], returning `null` if malformed.
     */
    internal fun parseNumericOrHex(raw: String): Long? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("-")) {
            return null
        }
        val isHexFormat =
            trimmed.startsWith("0x", ignoreCase = true) ||
                trimmed.contains('-') ||
                trimmed.any { ch -> ch in 'a'..'f' || ch in 'A'..'F' }
        val parsed =
            if (isHexFormat) {
                val cleaned =
                    trimmed
                        .removePrefix("0x")
                        .removePrefix("0X")
                        .replace("-", "")
                if (cleaned.isEmpty()) null else cleaned.toLongOrNull(HEX_RADIX)
            } else {
                trimmed.toLongOrNull()
            }
        return parsed?.let { it and UINT32_MASK }
    }

    internal fun formatHexGroup(value: Long): String {
        val unsigned = value and UINT32_MASK
        val high = (unsigned ushr HALF_WORD_SHIFT).toString(HEX_RADIX).uppercase().padStart(HALF_WORD_HEX_LENGTH, '0')
        val low = (unsigned and HALF_WORD_MASK).toString(HEX_RADIX).uppercase().padStart(HALF_WORD_HEX_LENGTH, '0')
        return "$high-$low"
    }

    private fun decodeSeverity(maskedCode: Long): HmsSeverity = when ((maskedCode and HALF_WORD_MASK).toInt()) {
        SEVERITY_FATAL -> HmsSeverity.FATAL
        SEVERITY_SERIOUS -> HmsSeverity.SERIOUS
        SEVERITY_WARNING -> HmsSeverity.WARNING
        SEVERITY_INFO -> HmsSeverity.INFO
        else -> HmsSeverity.WARNING
    }

    private fun describeAlert(maskedAttr: Long, attrHex: String, codeHex: String): Pair<String, String> {
        val modulePrefix = ((maskedAttr ushr HALF_WORD_SHIFT) and HALF_WORD_MASK).toInt()
        val subCode = (maskedAttr and HALF_WORD_MASK).toInt()
        return when (modulePrefix) {
            MODULE_MOTION -> describeMotionAlert(subCode)
            MODULE_SYSTEM -> describeSystemAlert(subCode)
            MODULE_AMS -> describeAmsAlert(subCode)
            MODULE_AMS_FILAMENT_SWITCH ->
                "Filament Track Switch / cutter alert" to
                    "Inspect the Filament Track Switch, cutter lever, and PTFE guide tubes for jams or stuck filament."
            MODULE_LIDAR_CAMERA ->
                "LiDAR / camera inspection alert" to
                    "Clean the camera lens and LiDAR sensor, check chamber lighting, and inspect the first layer."
            MODULE_TOOLHEAD -> describeToolheadAlert(subCode)
            else ->
                "Printer HMS alert ($attrHex / $codeHex)" to
                    "Review the printer touchscreen for HMS_${attrHex}_$codeHex before continuing."
        }
    }

    private fun describeMotionAlert(subCode: Int): Pair<String, String> = when {
        subCode == SUBCODE_MC_BED_LEVEL ->
            "Bed leveling / heatbed calibration issue" to
                "Clear debris under the build plate, verify plate seating, and rerun auto bed leveling."
        subCode in SUBCODE_MC_HOMING_MIN..SUBCODE_MC_HOMING_MAX ->
            "Axis homing or motion limit fault" to
                "Check build plate clearance, toolhead movement, and belt tension, then re-home the printer."
        else ->
            "Motion controller fault" to
                "Inspect axes, belts, and build volume clearance before retrying motion calibration."
    }

    private fun describeSystemAlert(subCode: Int): Pair<String, String> = when {
        subCode >= SUBCODE_SYSTEM_TEMP ->
            "System thermal or enclosure alert" to
                "Check chamber/ambient temperature, exhaust ventilation, and printer thermal sensors."
        else ->
            "System or network connectivity alert" to
                "Check printer Wi-Fi/LAN status, firmware health, and any prompt on the touchscreen."
    }

    private fun describeAmsAlert(subCode: Int): Pair<String, String> = when {
        subCode >= SUBCODE_AMS_CUTTER ->
            "AMS filament cutter or assist alert" to
                "Inspect the filament cutter blade, PTFE tube path, and AMS hub for resistance or broken filament."
        else ->
            "AMS feed or spool slot fault" to
                "Check the active AMS spool for tangles, confirm PTFE seating, and reload the filament slot."
    }

    private fun describeToolheadAlert(subCode: Int): Pair<String, String> = when {
        subCode >= SUBCODE_TOOLHEAD_FAN ->
            "Toolhead / hotend fan fault" to
                "Inspect hotend and part-cooling fans for debris, stalled blades, or loose connectors."
        subCode >= SUBCODE_TOOLHEAD_CLOG ->
            "Hotend / extruder clog or feed fault" to
                "Check nozzle temperature, clear any hotend clog, and inspect extruder gears for filament dust."
        else ->
            "Toolhead / hotend thermal fault" to
                "Verify hotend heater/thermistor cabling and ensure the nozzle reaches target temperature safely."
    }
}
