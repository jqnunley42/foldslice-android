package com.foldslice.slicercore.model

import kotlinx.serialization.Serializable

private val STANDARD_BAMBU_NOZZLES_MM: List<Double> = listOf(0.2, 0.4, 0.6, 0.8)

@Serializable
enum class HotendMode(val displayName: String) {
    SINGLE("Single Nozzle"),
    LEFT("Left Nozzle"),
    RIGHT("Right Nozzle"),
    DUAL("Dual Nozzle"),
}

@Serializable
enum class PlateType(val displayName: String) {
    TEXTURED_PEI("Textured PEI Plate"),
    SMOOTH_PEI("Smooth PEI Plate"),
    ENGINEERING_PLATE("Engineering Plate"),
}

@Serializable
data class PrinterPreset(
    val id: String,
    val displayName: String,
    val bambuModelId: String,
    val printableWidthMm: Double,
    val printableDepthMm: Double,
    val printableHeightMm: Double,
    val rightNozzleWidthMm: Double = printableWidthMm,
    val dualOverlapWidthMm: Double = printableWidthMm,
    val dualOverlapOffsetXMm: Double = 0.0,
    val supportedNozzlesMm: List<Double> = STANDARD_BAMBU_NOZZLES_MM,
    val defaultNozzleMm: Double = 0.4,
    val maxNozzleTempC: Int,
    val maxBedTempC: Int,
    val maxChamberTempC: Int,
    val hasActiveChamber: Boolean,
    val isDualNozzle: Boolean,
    val supportsVortek: Boolean,
    val defaultHardenedNozzle: Boolean = true,
) {
    fun effectivePrintableBounds(hotendMode: HotendMode = if (isDualNozzle) HotendMode.LEFT else HotendMode.SINGLE): BoundingBox3 {
        val resolvedMode = if (!isDualNozzle) HotendMode.SINGLE else hotendMode
        return when (resolvedMode) {
            HotendMode.SINGLE, HotendMode.LEFT ->
                BoundingBox3(
                    min = Vec3(0.0, 0.0, 0.0),
                    max = Vec3(printableWidthMm, printableDepthMm, printableHeightMm),
                )
            HotendMode.RIGHT ->
                BoundingBox3(
                    min = Vec3(dualOverlapOffsetXMm, 0.0, 0.0),
                    max = Vec3(minOf(printableWidthMm, dualOverlapOffsetXMm + rightNozzleWidthMm), printableDepthMm, printableHeightMm),
                )
            HotendMode.DUAL ->
                BoundingBox3(
                    min = Vec3(dualOverlapOffsetXMm, 0.0, 0.0),
                    max = Vec3(minOf(printableWidthMm, dualOverlapOffsetXMm + dualOverlapWidthMm), printableDepthMm, printableHeightMm),
                )
        }
    }

    fun effectiveBoundsForHotendIndex(
        hotendIndex: Int,
        hotendMode: HotendMode = if (isDualNozzle) HotendMode.LEFT else HotendMode.SINGLE,
    ): BoundingBox3 {
        if (!isDualNozzle) {
            return effectivePrintableBounds(HotendMode.SINGLE)
        }
        return when (hotendMode) {
            HotendMode.DUAL ->
                if (hotendIndex == 1) {
                    effectivePrintableBounds(HotendMode.RIGHT)
                } else {
                    effectivePrintableBounds(HotendMode.LEFT)
                }
            else -> effectivePrintableBounds(hotendMode)
        }
    }

    fun defaultSpawnTransform(hotendMode: HotendMode = if (isDualNozzle) HotendMode.LEFT else HotendMode.SINGLE): Transform3D {
        val bounds = effectivePrintableBounds(hotendMode)
        return Transform3D(
            translationX = bounds.center.x,
            translationY = bounds.center.y,
            translationZ = 0.0,
        )
    }
}

object BuiltInPrinters {
    val H2C: PrinterPreset =
        PrinterPreset(
            id = "bambu_h2c",
            displayName = "Bambu Lab H2C",
            bambuModelId = "O1C",
            printableWidthMm = 325.0,
            printableDepthMm = 320.0,
            printableHeightMm = 325.0,
            rightNozzleWidthMm = 305.0,
            dualOverlapWidthMm = 300.0,
            dualOverlapOffsetXMm = 25.0,
            supportedNozzlesMm = STANDARD_BAMBU_NOZZLES_MM,
            defaultNozzleMm = 0.4,
            maxNozzleTempC = 350,
            maxBedTempC = 120,
            maxChamberTempC = 65,
            hasActiveChamber = true,
            isDualNozzle = true,
            supportsVortek = true,
            defaultHardenedNozzle = true,
        )

    val H2D: PrinterPreset =
        PrinterPreset(
            id = "bambu_h2d",
            displayName = "Bambu Lab H2D",
            bambuModelId = "O1D",
            printableWidthMm = 325.0,
            printableDepthMm = 320.0,
            printableHeightMm = 325.0,
            rightNozzleWidthMm = 325.0,
            dualOverlapWidthMm = 300.0,
            dualOverlapOffsetXMm = 25.0,
            supportedNozzlesMm = STANDARD_BAMBU_NOZZLES_MM,
            defaultNozzleMm = 0.4,
            maxNozzleTempC = 350,
            maxBedTempC = 120,
            maxChamberTempC = 65,
            hasActiveChamber = true,
            isDualNozzle = true,
            supportsVortek = false,
            defaultHardenedNozzle = true,
        )

    val H2S: PrinterPreset =
        PrinterPreset(
            id = "bambu_h2s",
            displayName = "Bambu Lab H2S",
            bambuModelId = "O1S",
            printableWidthMm = 340.0,
            printableDepthMm = 320.0,
            printableHeightMm = 340.0,
            rightNozzleWidthMm = 340.0,
            dualOverlapWidthMm = 340.0,
            dualOverlapOffsetXMm = 0.0,
            supportedNozzlesMm = STANDARD_BAMBU_NOZZLES_MM,
            defaultNozzleMm = 0.4,
            maxNozzleTempC = 350,
            maxBedTempC = 120,
            maxChamberTempC = 65,
            hasActiveChamber = true,
            isDualNozzle = false,
            supportsVortek = false,
            defaultHardenedNozzle = true,
        )

    val X1C: PrinterPreset =
        PrinterPreset(
            id = "bambu_x1c",
            displayName = "Bambu Lab X1 Carbon",
            bambuModelId = "BL-P001",
            printableWidthMm = 256.0,
            printableDepthMm = 256.0,
            printableHeightMm = 256.0,
            supportedNozzlesMm = STANDARD_BAMBU_NOZZLES_MM,
            defaultNozzleMm = 0.4,
            maxNozzleTempC = 300,
            maxBedTempC = 110,
            maxChamberTempC = 0,
            hasActiveChamber = false,
            isDualNozzle = false,
            supportsVortek = false,
            defaultHardenedNozzle = true,
        )

    val P1S: PrinterPreset =
        PrinterPreset(
            id = "bambu_p1s",
            displayName = "Bambu Lab P1S",
            bambuModelId = "C12",
            printableWidthMm = 256.0,
            printableDepthMm = 256.0,
            printableHeightMm = 256.0,
            supportedNozzlesMm = STANDARD_BAMBU_NOZZLES_MM,
            defaultNozzleMm = 0.4,
            maxNozzleTempC = 300,
            maxBedTempC = 100,
            maxChamberTempC = 0,
            hasActiveChamber = false,
            isDualNozzle = false,
            supportsVortek = false,
            defaultHardenedNozzle = false,
        )

    val P1P: PrinterPreset =
        PrinterPreset(
            id = "bambu_p1p",
            displayName = "Bambu Lab P1P",
            bambuModelId = "C11",
            printableWidthMm = 256.0,
            printableDepthMm = 256.0,
            printableHeightMm = 256.0,
            supportedNozzlesMm = STANDARD_BAMBU_NOZZLES_MM,
            defaultNozzleMm = 0.4,
            maxNozzleTempC = 300,
            maxBedTempC = 100,
            maxChamberTempC = 0,
            hasActiveChamber = false,
            isDualNozzle = false,
            supportsVortek = false,
            defaultHardenedNozzle = false,
        )

    val A1: PrinterPreset =
        PrinterPreset(
            id = "bambu_a1",
            displayName = "Bambu Lab A1",
            bambuModelId = "N2S",
            printableWidthMm = 256.0,
            printableDepthMm = 256.0,
            printableHeightMm = 256.0,
            supportedNozzlesMm = STANDARD_BAMBU_NOZZLES_MM,
            defaultNozzleMm = 0.4,
            maxNozzleTempC = 300,
            maxBedTempC = 100,
            maxChamberTempC = 0,
            hasActiveChamber = false,
            isDualNozzle = false,
            supportsVortek = false,
            defaultHardenedNozzle = false,
        )

    val A1_MINI: PrinterPreset =
        PrinterPreset(
            id = "bambu_a1_mini",
            displayName = "Bambu Lab A1 mini",
            bambuModelId = "N1",
            printableWidthMm = 180.0,
            printableDepthMm = 180.0,
            printableHeightMm = 180.0,
            supportedNozzlesMm = STANDARD_BAMBU_NOZZLES_MM,
            defaultNozzleMm = 0.4,
            maxNozzleTempC = 300,
            maxBedTempC = 80,
            maxChamberTempC = 0,
            hasActiveChamber = false,
            isDualNozzle = false,
            supportsVortek = false,
            defaultHardenedNozzle = false,
        )

    val DEFAULT: PrinterPreset = H2C

    val ALL: List<PrinterPreset> =
        listOf(
            H2C,
            H2D,
            H2S,
            X1C,
            P1S,
            P1P,
            A1,
            A1_MINI,
        )

    private val byIdMap: Map<String, PrinterPreset> = ALL.associateBy { it.id }
    private val byModelIdMap: Map<String, PrinterPreset> = ALL.associateBy { it.bambuModelId }

    fun byId(id: String): PrinterPreset? = byIdMap[id]

    fun requireById(id: String): PrinterPreset = requireNotNull(byIdMap[id]) { "Unknown PrinterPreset id: '$id'" }

    fun byBambuModelId(bambuModelId: String): PrinterPreset? = byModelIdMap[bambuModelId]
}
