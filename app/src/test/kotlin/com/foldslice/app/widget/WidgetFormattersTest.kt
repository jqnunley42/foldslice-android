package com.foldslice.app.widget

import com.foldslice.app.network.isUsableWifiTransport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetFormattersTest {
    @Test
    fun formatsDurationsAcrossRanges() {
        assertEquals("0m", WidgetFormatters.formatEstimatedDuration(0))
        assertEquals("0m", WidgetFormatters.formatEstimatedDuration(-15))
        assertEquals("<1m", WidgetFormatters.formatEstimatedDuration(45))
        assertEquals("1m", WidgetFormatters.formatEstimatedDuration(60))
        assertEquals("15m", WidgetFormatters.formatEstimatedDuration(900))
        assertEquals("1h", WidgetFormatters.formatEstimatedDuration(3600))
        assertEquals("1h 2m", WidgetFormatters.formatEstimatedDuration(3720))
    }

    @Test
    fun formatsWeightsCostsAndTemperatures() {
        assertEquals("0.0 g", WidgetFormatters.formatGrams(0.0))
        assertEquals("0.0 g", WidgetFormatters.formatGrams(Double.NaN))
        assertEquals("18.4 g", WidgetFormatters.formatGrams(18.42))
        assertEquals("125 g", WidgetFormatters.formatGrams(125.4))

        assertEquals("$0.00", WidgetFormatters.formatCostUsd(-1.0))
        assertEquals("$2.35", WidgetFormatters.formatCostUsd(2.349))

        assertEquals("—", WidgetFormatters.formatTemperature(null))
        assertEquals("—", WidgetFormatters.formatTemperature(Double.POSITIVE_INFINITY))
        assertEquals("215°C", WidgetFormatters.formatTemperature(215.2))
    }

    @Test
    fun formatsLayerProgressPrinterBadgesAndNozzle() {
        assertEquals("42% • L84/200", WidgetFormatters.formatLayerProgress(84, 200, 42))
        assertEquals("100% • L200/200", WidgetFormatters.formatLayerProgress(250, 200, 120))
        assertEquals("15%", WidgetFormatters.formatLayerProgress(0, 0, 15))

        assertEquals("H2C", WidgetFormatters.formatPrinterBadge("Bambu Lab H2C", "H2C"))
        assertEquals("X1C", WidgetFormatters.formatPrinterBadge("Bambu X1C", "X1C"))
        assertEquals("A1_MINI", WidgetFormatters.formatPrinterBadge("Very Long Custom Printer Name", "A1_MINI"))
        assertEquals("LAN", WidgetFormatters.formatPrinterBadge("", ""))

        assertEquals("0.4mm", WidgetFormatters.formatNozzleMm(0.4))
        assertEquals("0.6mm", WidgetFormatters.formatNozzleMm(0.6))
        assertEquals("0.4mm", WidgetFormatters.formatNozzleMm(0.0))
    }

    @Test
    fun wifiTransportCheckAcceptsNonRoamingWifiAndRejectsRoamingOrNonWifi() {
        assertTrue(isUsableWifiTransport(hasWifiTransport = true, isNotRoaming = true))
        assertFalse(isUsableWifiTransport(hasWifiTransport = true, isNotRoaming = false))
        assertFalse(isUsableWifiTransport(hasWifiTransport = false, isNotRoaming = true))
        assertFalse(isUsableWifiTransport(hasWifiTransport = false, isNotRoaming = false))
    }
}
