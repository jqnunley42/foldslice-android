package com.foldslice.app.widget

import java.util.Locale
import kotlin.math.roundToInt

private const val SECONDS_PER_MINUTE = 60
private const val MINUTES_PER_HOUR = 60
private const val WHOLE_GRAM_THRESHOLD = 100.0
private const val MAX_BADGE_CHARS = 8

/**
 * Pure-Kotlin formatting helpers for the FoldSlice Glance home screen widget.
 */
internal object WidgetFormatters {
    fun formatEstimatedDuration(seconds: Int): String {
        if (seconds <= 0) {
            return "0m"
        }
        if (seconds < SECONDS_PER_MINUTE) {
            return "<1m"
        }
        val totalMinutes = (seconds + SECONDS_PER_MINUTE / 2) / SECONDS_PER_MINUTE
        val hours = totalMinutes / MINUTES_PER_HOUR
        val minutes = totalMinutes % MINUTES_PER_HOUR
        return when {
            hours == 0 -> "${minutes}m"
            minutes == 0 -> "${hours}h"
            else -> "${hours}h ${minutes}m"
        }
    }

    fun formatGrams(grams: Double): String {
        val safeGrams = if (grams.isFinite() && grams > 0.0) grams else 0.0
        return if (safeGrams >= WHOLE_GRAM_THRESHOLD) {
            String.format(Locale.US, "%.0f g", safeGrams)
        } else {
            String.format(Locale.US, "%.1f g", safeGrams)
        }
    }

    fun formatCostUsd(costUsd: Double): String {
        val safeCost = if (costUsd.isFinite() && costUsd >= 0.0) costUsd else 0.0
        return String.format(Locale.US, "$%.2f", safeCost)
    }

    fun formatTemperature(tempC: Double?): String {
        if (tempC == null || !tempC.isFinite()) {
            return "—"
        }
        return "${tempC.roundToInt()}°C"
    }

    fun formatLayerProgress(currentLayer: Int, totalLayers: Int, progressPercent: Int): String {
        val clampedPercent = progressPercent.coerceIn(0, 100)
        return if (totalLayers > 0) {
            val safeCurrent = currentLayer.coerceIn(0, totalLayers)
            "$clampedPercent% • L$safeCurrent/$totalLayers"
        } else {
            "$clampedPercent%"
        }
    }

    fun formatPrinterBadge(printerName: String, modelId: String): String {
        val trimmedName = printerName.trim()
        val shortName = trimmedName.removePrefix("Bambu Lab ").removePrefix("Bambu ").trim()
        return when {
            shortName.isNotEmpty() && shortName.length <= MAX_BADGE_CHARS -> shortName
            modelId.isNotBlank() -> modelId.trim().take(MAX_BADGE_CHARS)
            shortName.isNotEmpty() -> shortName.take(MAX_BADGE_CHARS)
            else -> "LAN"
        }
    }

    fun formatNozzleMm(nozzleMm: Double): String {
        val safeNozzle = if (nozzleMm.isFinite() && nozzleMm > 0.0) nozzleMm else 0.4
        return String.format(Locale.US, "%.1fmm", safeNozzle)
    }
}
