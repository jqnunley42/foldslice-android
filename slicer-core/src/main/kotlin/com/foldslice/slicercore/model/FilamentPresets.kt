package com.foldslice.slicercore.model

import kotlinx.serialization.Serializable

private const val STANDARD_FILAMENT_DIAMETER_MM: Double = 1.75

@Serializable
enum class AmsUnitType(
    val displayName: String,
    val slotCapacity: Int,
) {
    AMS_2_PRO("AMS 2 Pro", 4),
    AMS_HT("AMS HT", 1),
}

@Serializable
data class AmsSlotConfig(
    val slot1Based: Int,
    val unitType: AmsUnitType = AmsUnitType.AMS_2_PRO,
    val filamentPresetId: String,
    val customColorHex: String? = null,
    val assignedHotendIndex: Int = 0,
) {
    fun resolvedFilament(): FilamentPreset = BuiltInFilaments.byId(filamentPresetId) ?: BuiltInFilaments.DEFAULT

    fun resolvedColorHex(): String = customColorHex ?: resolvedFilament().colorHex
}

@Serializable
data class FilamentPreset(
    val id: String,
    val displayName: String,
    val materialFamily: String,
    val densityGPerCm3: Double,
    val costPerKgUsd: Double,
    val colorHex: String,
    val nozzleTempFirstLayerC: Int,
    val nozzleTempOtherLayersC: Int,
    val bedTempByPlateC: Map<PlateType, Int>,
    val targetChamberTempC: Int,
    val fanMinPercent: Int,
    val fanMaxPercent: Int,
    val auxFanPercent: Int,
    val exhaustFanPercent: Int,
    val maxVolumetricFlowMm3PerS: Double,
    val retractionLengthMm: Double,
    val retractionSpeedMmPerS: Double,
    val zHopMm: Double,
    val pressureAdvanceK: Double,
    val requiresHardenedNozzle: Boolean,
    val filamentDiameterMm: Double = STANDARD_FILAMENT_DIAMETER_MM,
) {
    fun bedTempForPlate(plateType: PlateType): Int =
        bedTempByPlateC[plateType]
            ?: bedTempByPlateC[PlateType.TEXTURED_PEI]
            ?: bedTempByPlateC.values.firstOrNull()
            ?: 60
}

object BuiltInFilaments {
    val PLA: FilamentPreset =
        FilamentPreset(
            id = "bambu_pla_basic",
            displayName = "Bambu PLA Basic",
            materialFamily = "PLA",
            densityGPerCm3 = 1.24,
            costPerKgUsd = 19.99,
            colorHex = "#00AE42",
            nozzleTempFirstLayerC = 220,
            nozzleTempOtherLayersC = 220,
            bedTempByPlateC =
                mapOf(
                    PlateType.TEXTURED_PEI to 55,
                    PlateType.SMOOTH_PEI to 55,
                    PlateType.ENGINEERING_PLATE to 45,
                ),
            targetChamberTempC = 0,
            fanMinPercent = 100,
            fanMaxPercent = 100,
            auxFanPercent = 70,
            exhaustFanPercent = 70,
            maxVolumetricFlowMm3PerS = 21.0,
            retractionLengthMm = 0.8,
            retractionSpeedMmPerS = 30.0,
            zHopMm = 0.4,
            pressureAdvanceK = 0.020,
            requiresHardenedNozzle = false,
        )

    val PETG: FilamentPreset =
        FilamentPreset(
            id = "bambu_petg_hf",
            displayName = "Bambu PETG HF",
            materialFamily = "PETG",
            densityGPerCm3 = 1.27,
            costPerKgUsd = 19.99,
            colorHex = "#1E88E5",
            nozzleTempFirstLayerC = 235,
            nozzleTempOtherLayersC = 240,
            bedTempByPlateC =
                mapOf(
                    PlateType.TEXTURED_PEI to 70,
                    PlateType.SMOOTH_PEI to 70,
                    PlateType.ENGINEERING_PLATE to 70,
                ),
            targetChamberTempC = 0,
            fanMinPercent = 30,
            fanMaxPercent = 60,
            auxFanPercent = 0,
            exhaustFanPercent = 30,
            maxVolumetricFlowMm3PerS = 16.0,
            retractionLengthMm = 0.8,
            retractionSpeedMmPerS = 30.0,
            zHopMm = 0.4,
            pressureAdvanceK = 0.035,
            requiresHardenedNozzle = false,
        )

    val PETG_CF: FilamentPreset =
        FilamentPreset(
            id = "bambu_petg_cf",
            displayName = "Bambu PETG-CF",
            materialFamily = "PETG-CF",
            densityGPerCm3 = 1.25,
            costPerKgUsd = 34.99,
            colorHex = "#37474F",
            nozzleTempFirstLayerC = 255,
            nozzleTempOtherLayersC = 255,
            bedTempByPlateC =
                mapOf(
                    PlateType.TEXTURED_PEI to 70,
                    PlateType.SMOOTH_PEI to 70,
                    PlateType.ENGINEERING_PLATE to 70,
                ),
            targetChamberTempC = 0,
            fanMinPercent = 20,
            fanMaxPercent = 50,
            auxFanPercent = 0,
            exhaustFanPercent = 20,
            maxVolumetricFlowMm3PerS = 14.0,
            retractionLengthMm = 0.8,
            retractionSpeedMmPerS = 30.0,
            zHopMm = 0.4,
            pressureAdvanceK = 0.032,
            requiresHardenedNozzle = true,
        )

    val ASA: FilamentPreset =
        FilamentPreset(
            id = "bambu_asa",
            displayName = "Bambu ASA",
            materialFamily = "ASA",
            densityGPerCm3 = 1.07,
            costPerKgUsd = 29.99,
            colorHex = "#F5F5F5",
            nozzleTempFirstLayerC = 260,
            nozzleTempOtherLayersC = 260,
            bedTempByPlateC =
                mapOf(
                    PlateType.TEXTURED_PEI to 95,
                    PlateType.SMOOTH_PEI to 95,
                    PlateType.ENGINEERING_PLATE to 100,
                ),
            targetChamberTempC = 60,
            fanMinPercent = 10,
            fanMaxPercent = 30,
            auxFanPercent = 0,
            exhaustFanPercent = 0,
            maxVolumetricFlowMm3PerS = 16.0,
            retractionLengthMm = 0.8,
            retractionSpeedMmPerS = 30.0,
            zHopMm = 0.4,
            pressureAdvanceK = 0.024,
            requiresHardenedNozzle = false,
        )

    val ABS: FilamentPreset =
        FilamentPreset(
            id = "bambu_abs",
            displayName = "Bambu ABS",
            materialFamily = "ABS",
            densityGPerCm3 = 1.05,
            costPerKgUsd = 22.99,
            colorHex = "#FF6F00",
            nozzleTempFirstLayerC = 260,
            nozzleTempOtherLayersC = 260,
            bedTempByPlateC =
                mapOf(
                    PlateType.TEXTURED_PEI to 90,
                    PlateType.SMOOTH_PEI to 90,
                    PlateType.ENGINEERING_PLATE to 95,
                ),
            targetChamberTempC = 60,
            fanMinPercent = 10,
            fanMaxPercent = 40,
            auxFanPercent = 0,
            exhaustFanPercent = 0,
            maxVolumetricFlowMm3PerS = 18.0,
            retractionLengthMm = 0.8,
            retractionSpeedMmPerS = 30.0,
            zHopMm = 0.4,
            pressureAdvanceK = 0.024,
            requiresHardenedNozzle = false,
        )

    val PA6_CF: FilamentPreset =
        FilamentPreset(
            id = "bambu_pa6_cf",
            displayName = "Bambu PA6-CF",
            materialFamily = "PA6-CF",
            densityGPerCm3 = 1.19,
            costPerKgUsd = 46.99,
            colorHex = "#212121",
            nozzleTempFirstLayerC = 285,
            nozzleTempOtherLayersC = 290,
            bedTempByPlateC =
                mapOf(
                    PlateType.TEXTURED_PEI to 100,
                    PlateType.SMOOTH_PEI to 100,
                    PlateType.ENGINEERING_PLATE to 100,
                ),
            targetChamberTempC = 60,
            fanMinPercent = 0,
            fanMaxPercent = 20,
            auxFanPercent = 0,
            exhaustFanPercent = 0,
            maxVolumetricFlowMm3PerS = 12.0,
            retractionLengthMm = 1.0,
            retractionSpeedMmPerS = 30.0,
            zHopMm = 0.4,
            pressureAdvanceK = 0.028,
            requiresHardenedNozzle = true,
        )

    val PC: FilamentPreset =
        FilamentPreset(
            id = "bambu_pc",
            displayName = "Bambu PC",
            materialFamily = "PC",
            densityGPerCm3 = 1.20,
            costPerKgUsd = 39.99,
            colorHex = "#CFD8DC",
            nozzleTempFirstLayerC = 270,
            nozzleTempOtherLayersC = 270,
            bedTempByPlateC =
                mapOf(
                    PlateType.TEXTURED_PEI to 105,
                    PlateType.SMOOTH_PEI to 105,
                    PlateType.ENGINEERING_PLATE to 110,
                ),
            targetChamberTempC = 65,
            fanMinPercent = 0,
            fanMaxPercent = 25,
            auxFanPercent = 0,
            exhaustFanPercent = 0,
            maxVolumetricFlowMm3PerS = 15.0,
            retractionLengthMm = 0.8,
            retractionSpeedMmPerS = 30.0,
            zHopMm = 0.4,
            pressureAdvanceK = 0.022,
            requiresHardenedNozzle = false,
        )

    val TPU_FOR_AMS: FilamentPreset =
        FilamentPreset(
            id = "bambu_tpu_for_ams",
            displayName = "Bambu TPU for AMS",
            materialFamily = "TPU",
            densityGPerCm3 = 1.22,
            costPerKgUsd = 39.99,
            colorHex = "#FDD835",
            nozzleTempFirstLayerC = 230,
            nozzleTempOtherLayersC = 230,
            bedTempByPlateC =
                mapOf(
                    PlateType.TEXTURED_PEI to 45,
                    PlateType.SMOOTH_PEI to 45,
                    PlateType.ENGINEERING_PLATE to 40,
                ),
            targetChamberTempC = 0,
            fanMinPercent = 80,
            fanMaxPercent = 100,
            auxFanPercent = 30,
            exhaustFanPercent = 50,
            maxVolumetricFlowMm3PerS = 6.5,
            retractionLengthMm = 1.2,
            retractionSpeedMmPerS = 25.0,
            zHopMm = 0.2,
            pressureAdvanceK = 0.065,
            requiresHardenedNozzle = false,
        )

    val DEFAULT: FilamentPreset = PLA

    val ALL: List<FilamentPreset> =
        listOf(
            PLA,
            PETG,
            PETG_CF,
            ASA,
            ABS,
            PA6_CF,
            PC,
            TPU_FOR_AMS,
        )

    private val byIdMap: Map<String, FilamentPreset> = ALL.associateBy { it.id }

    fun byId(id: String): FilamentPreset? = byIdMap[id]

    fun requireById(id: String): FilamentPreset = requireNotNull(byIdMap[id]) { "Unknown FilamentPreset id: '$id'" }

    fun defaultAmsSlots(primaryFilamentId: String = PLA.id): List<AmsSlotConfig> =
        listOf(
            AmsSlotConfig(
                slot1Based = 1,
                unitType = AmsUnitType.AMS_2_PRO,
                filamentPresetId = primaryFilamentId,
                assignedHotendIndex = 0,
            ),
            AmsSlotConfig(
                slot1Based = 2,
                unitType = AmsUnitType.AMS_2_PRO,
                filamentPresetId = PETG.id,
                assignedHotendIndex = 0,
            ),
            AmsSlotConfig(
                slot1Based = 3,
                unitType = AmsUnitType.AMS_2_PRO,
                filamentPresetId = ASA.id,
                assignedHotendIndex = 1,
            ),
            AmsSlotConfig(
                slot1Based = 4,
                unitType = AmsUnitType.AMS_2_PRO,
                filamentPresetId = TPU_FOR_AMS.id,
                assignedHotendIndex = 1,
            ),
        )
}
