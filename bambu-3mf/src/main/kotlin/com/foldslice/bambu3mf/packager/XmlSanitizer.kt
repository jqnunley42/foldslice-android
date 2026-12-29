package com.foldslice.bambu3mf.packager

import java.util.Locale
import kotlin.math.abs

internal object XmlSanitizer {
    private const val CONTROL_CHAR_LIMIT: Int = 0x20
    private const val DEL_CHAR_CODE: Int = 0x7F
    private const val NON_CHAR_FFFE: Int = 0xFFFE
    private const val NON_CHAR_FFFF: Int = 0xFFFF
    private const val HEX_LEN_RGB: Int = 6
    private const val HEX_LEN_RGBA: Int = 8
    private const val DEFAULT_COLOR_HEX: String = "#00AE42"
    private const val ZERO_EPSILON: Double = 1e-12

    /**
     * Strips ASCII control characters (`0x00..0x1F`, `0x7F`), XML 1.0 invalid non-characters,
     * and lone UTF-16 surrogates from untrusted user metadata before XML escaping.
     */
    fun stripControlCharacters(raw: String): String {
        val out = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch.isHighSurrogate() && i + 1 < raw.length && raw[i + 1].isLowSurrogate()) {
                val codePoint = Character.toCodePoint(ch, raw[i + 1])
                if (isValidXmlCodePoint(codePoint)) {
                    out.append(ch)
                    out.append(raw[i + 1])
                }
                i += 2
                continue
            }
            if (!ch.isSurrogate() && isValidXmlCodePoint(ch.code)) {
                out.append(ch)
            }
            i += 1
        }
        return out.toString()
    }

    /**
     * Strips control/invalid characters and escapes XML 1.0 special characters for element text
     * and quoted attribute values.
     */
    fun escapeXml(raw: String): String {
        val cleaned = stripControlCharacters(raw)
        val out = StringBuilder(cleaned.length + 16)
        for (ch in cleaned) {
            when (ch) {
                '&' -> out.append("&amp;")
                '<' -> out.append("&lt;")
                '>' -> out.append("&gt;")
                '"' -> out.append("&quot;")
                '\'' -> out.append("&apos;")
                else -> out.append(ch)
            }
        }
        return out.toString()
    }

    fun formatDecimal(
        value: Double,
        decimals: Int = 2,
    ): String {
        val normalized = if (!value.isFinite() || abs(value) <= ZERO_EPSILON) 0.0 else value
        return String.format(Locale.US, "%.${decimals}f", normalized)
    }

    fun formatCompactDecimal(
        value: Double,
        maxDecimals: Int = 4,
    ): String {
        val formatted = formatDecimal(value, maxDecimals)
        if (!formatted.contains('.')) {
            return formatted
        }
        val trimmed = formatted.trimEnd('0').trimEnd('.')
        return if (trimmed == "-0" || trimmed.isEmpty()) "0" else trimmed
    }

    fun normalizeColorHexRgb(
        rawColor: String,
        fallback: String = DEFAULT_COLOR_HEX,
    ): String {
        val stripped = rawColor.trim().removePrefix("#").uppercase(Locale.US)
        val isHexOnly = stripped.all { it in '0'..'9' || it in 'A'..'F' }
        if (!isHexOnly) {
            return fallback
        }
        return when (stripped.length) {
            HEX_LEN_RGB -> "#$stripped"
            HEX_LEN_RGBA -> "#${stripped.substring(0, HEX_LEN_RGB)}"
            else -> fallback
        }
    }

    private fun isValidXmlCodePoint(codePoint: Int): Boolean {
        if (codePoint < CONTROL_CHAR_LIMIT || codePoint == DEL_CHAR_CODE) {
            return false
        }
        val low16 = codePoint and NON_CHAR_FFFF
        return low16 != NON_CHAR_FFFE && low16 != NON_CHAR_FFFF
    }
}
