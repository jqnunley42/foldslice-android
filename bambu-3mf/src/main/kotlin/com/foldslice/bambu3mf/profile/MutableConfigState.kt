package com.foldslice.bambu3mf.profile

import com.foldslice.slicercore.model.AdhesionType
import com.foldslice.slicercore.model.AmsSlotConfig
import com.foldslice.slicercore.model.HotendMode
import com.foldslice.slicercore.model.InfillPattern
import com.foldslice.slicercore.model.PlateType
import com.foldslice.slicercore.model.PrinterPreset
import com.foldslice.slicercore.model.SeamPosition
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.SupportMode
import com.foldslice.slicercore.model.WallOrder

internal class MutableConfigState(base: SlicerConfig) {
    var printer: PrinterPreset = base.resolvedPrinter()
    var printerPresetId: String = base.printerPresetId
    var nozzleDiameterMm: Double = base.nozzleDiameterMm
    var nozzleIsHardened: Boolean = base.nozzleIsHardened
    var hotendMode: HotendMode = base.hotendMode
    var plateType: PlateType = base.plateType
    var activeAmsSlot1Based: Int = base.activeAmsSlot1Based
    var amsSlots: MutableList<AmsSlotConfig> = base.amsSlots.toMutableList()
    var layerHeightMm: Double = base.layerHeightMm
    var firstLayerHeightMm: Double = base.firstLayerHeightMm
    var defaultLineWidthMm: Double = base.defaultLineWidthMm
    var outerWallLineWidthMm: Double = base.outerWallLineWidthMm
    var innerWallLineWidthMm: Double = base.innerWallLineWidthMm
    var topSurfaceLineWidthMm: Double = base.topSurfaceLineWidthMm
    var sparseInfillLineWidthMm: Double = base.sparseInfillLineWidthMm
    var seamPosition: SeamPosition = base.seamPosition
    var scarfSeamLengthMm: Double = base.scarfSeamLengthMm
    var elephantFootCompMm: Double = base.elephantFootCompMm
    var gapFillEnabled: Boolean = base.gapFillEnabled
    var arachneThinWallsEnabled: Boolean = base.arachneThinWallsEnabled
    var strengthPreset = base.strengthPreset
    var wallLoops: Int = base.wallLoops
    var topShellLayers: Int = base.topShellLayers
    var bottomShellLayers: Int = base.bottomShellLayers
    var infillDensityPercent: Int = base.infillDensityPercent
    var infillPattern: InfillPattern = base.infillPattern
    var wallOrder: WallOrder = base.wallOrder
    var outerWallSpeedMmPerS: Double = base.outerWallSpeedMmPerS
    var innerWallSpeedMmPerS: Double = base.innerWallSpeedMmPerS
    var sparseInfillSpeedMmPerS: Double = base.sparseInfillSpeedMmPerS
    var topSurfaceSpeedMmPerS: Double = base.topSurfaceSpeedMmPerS
    var overhangSlowdownEnabled: Boolean = base.overhangSlowdownEnabled
    var bridgeFlowRatio: Double = base.bridgeFlowRatio
    var bridgeSpeedMmPerS: Double = base.bridgeSpeedMmPerS
    var bridgeFanPercent: Int = base.bridgeFanPercent
    var supportSpeedMmPerS: Double = base.supportSpeedMmPerS
    var travelSpeedMmPerS: Double = base.travelSpeedMmPerS
    var firstLayerSpeedMmPerS: Double = base.firstLayerSpeedMmPerS
    var maxVolumetricFlowMm3PerS: Double = base.maxVolumetricFlowMm3PerS
    var defaultAccelerationMmPerS2: Double = base.defaultAccelerationMmPerS2
    var outerWallAccelerationMmPerS2: Double = base.outerWallAccelerationMmPerS2
    var supportMode: SupportMode = base.supportMode
    var supportBuildPlateOnly: Boolean = base.supportBuildPlateOnly
    var overhangThresholdDeg: Double = base.overhangThresholdDeg
    var supportZDistanceMm: Double = base.supportZDistanceMm
    var supportXySeparationMm: Double = base.supportXySeparationMm
    var supportInterfaceLayers: Int = base.supportInterfaceLayers
    var adhesionType: AdhesionType = base.adhesionType
    var brimWidthMm: Double = base.brimWidthMm
    var skirtLoops: Int = base.skirtLoops
    var skirtDistanceMm: Double = base.skirtDistanceMm
    var nozzleTempFirstLayerC: Int = base.nozzleTempFirstLayerC
    var nozzleTempOtherLayersC: Int = base.nozzleTempOtherLayersC
    var bedTempFirstLayerC: Int = base.bedTempFirstLayerC
    var bedTempOtherLayersC: Int = base.bedTempOtherLayersC
    var chamberTempC: Int = base.chamberTempC
    var retractionLengthMm: Double = base.retractionLengthMm
    var retractionSpeedMmPerS: Double = base.retractionSpeedMmPerS
    var zHopMm: Double = base.zHopMm
    var fanMinPercent: Int = base.fanMinPercent
    var fanMaxPercent: Int = base.fanMaxPercent
    var auxFanPercent: Int = base.auxFanPercent
    var exhaustFanPercent: Int = base.exhaustFanPercent
    var pressureAdvanceK: Double = base.pressureAdvanceK
    var primeTowerEnabled: Boolean = base.primeTowerEnabled
    var primeTowerWidthMm: Double = base.primeTowerWidthMm
    var flushVolumeMultiplier: Double = base.flushVolumeMultiplier
    var customStartGcode: String = base.customStartGcode
    var customEndGcode: String = base.customEndGcode
    var layerTempOverridesC: Map<Int, Int> = base.layerTempOverridesC
    var layerPaOverridesK: Map<Int, Double> = base.layerPaOverridesK
    var layerMaxVolumetricOverridesMm3PerS: Map<Int, Double> = base.layerMaxVolumetricOverridesMm3PerS

    fun updateActiveSlot(transform: (AmsSlotConfig) -> AmsSlotConfig) {
        val idx = amsSlots.indexOfFirst { it.slot1Based == activeAmsSlot1Based }
        if (idx >= 0) {
            amsSlots[idx] = transform(amsSlots[idx])
        } else if (amsSlots.isNotEmpty()) {
            amsSlots[0] = transform(amsSlots[0])
        }
    }

    fun toClampedConfig(warnings: MutableList<String>): SlicerConfig {
        val clampedNozzleFirst = clampTemp(nozzleTempFirstLayerC, printer.maxNozzleTempC, "nozzle_temperature_initial_layer", warnings)
        val clampedNozzleOther = clampTemp(nozzleTempOtherLayersC, printer.maxNozzleTempC, "nozzle_temperature", warnings)
        val clampedBedFirst = clampTemp(bedTempFirstLayerC, printer.maxBedTempC, "bed_temp_initial_layer", warnings)
        val clampedBedOther = clampTemp(bedTempOtherLayersC, printer.maxBedTempC, "bed_temp", warnings)
        val clampedChamber =
            if (!printer.hasActiveChamber) {
                if (chamberTempC > 0) {
                    warnings +=
                        "Active chamber temperature ${chamberTempC}C clamped to 0C: " +
                        "${printer.displayName} has no active chamber heater."
                }
                0
            } else {
                clampTemp(chamberTempC, printer.maxChamberTempC, "chamber_temperature", warnings)
            }

        val resolvedFanMax = maxOf(fanMinPercent, fanMaxPercent)
        val resolvedFanMin = minOf(fanMinPercent, fanMaxPercent)

        return SlicerConfig(
            printerPresetId = printerPresetId,
            nozzleDiameterMm = nozzleDiameterMm,
            nozzleIsHardened = nozzleIsHardened,
            hotendMode = if (!printer.isDualNozzle) HotendMode.SINGLE else hotendMode,
            plateType = plateType,
            activeAmsSlot1Based = activeAmsSlot1Based,
            amsSlots = amsSlots.toList(),
            layerHeightMm = layerHeightMm,
            firstLayerHeightMm = firstLayerHeightMm,
            defaultLineWidthMm = defaultLineWidthMm,
            outerWallLineWidthMm = outerWallLineWidthMm,
            innerWallLineWidthMm = innerWallLineWidthMm,
            topSurfaceLineWidthMm = topSurfaceLineWidthMm,
            sparseInfillLineWidthMm = sparseInfillLineWidthMm,
            seamPosition = seamPosition,
            scarfSeamLengthMm = scarfSeamLengthMm,
            elephantFootCompMm = elephantFootCompMm,
            gapFillEnabled = gapFillEnabled,
            arachneThinWallsEnabled = arachneThinWallsEnabled,
            strengthPreset = strengthPreset,
            wallLoops = wallLoops,
            topShellLayers = topShellLayers,
            bottomShellLayers = bottomShellLayers,
            infillDensityPercent = infillDensityPercent,
            infillPattern = infillPattern,
            wallOrder = wallOrder,
            outerWallSpeedMmPerS = outerWallSpeedMmPerS,
            innerWallSpeedMmPerS = innerWallSpeedMmPerS,
            sparseInfillSpeedMmPerS = sparseInfillSpeedMmPerS,
            topSurfaceSpeedMmPerS = topSurfaceSpeedMmPerS,
            overhangSlowdownEnabled = overhangSlowdownEnabled,
            bridgeFlowRatio = bridgeFlowRatio,
            bridgeSpeedMmPerS = bridgeSpeedMmPerS,
            bridgeFanPercent = bridgeFanPercent,
            supportSpeedMmPerS = supportSpeedMmPerS,
            travelSpeedMmPerS = travelSpeedMmPerS,
            firstLayerSpeedMmPerS = firstLayerSpeedMmPerS,
            maxVolumetricFlowMm3PerS = maxVolumetricFlowMm3PerS,
            defaultAccelerationMmPerS2 = defaultAccelerationMmPerS2,
            outerWallAccelerationMmPerS2 = outerWallAccelerationMmPerS2,
            supportMode = supportMode,
            supportBuildPlateOnly = supportBuildPlateOnly,
            overhangThresholdDeg = overhangThresholdDeg,
            supportZDistanceMm = supportZDistanceMm,
            supportXySeparationMm = supportXySeparationMm,
            supportInterfaceLayers = supportInterfaceLayers,
            adhesionType = adhesionType,
            brimWidthMm = brimWidthMm,
            skirtLoops = skirtLoops,
            skirtDistanceMm = skirtDistanceMm,
            nozzleTempFirstLayerC = clampedNozzleFirst,
            nozzleTempOtherLayersC = clampedNozzleOther,
            bedTempFirstLayerC = clampedBedFirst,
            bedTempOtherLayersC = clampedBedOther,
            chamberTempC = clampedChamber,
            retractionLengthMm = retractionLengthMm,
            retractionSpeedMmPerS = retractionSpeedMmPerS,
            zHopMm = zHopMm,
            fanMinPercent = resolvedFanMin,
            fanMaxPercent = resolvedFanMax,
            auxFanPercent = auxFanPercent,
            exhaustFanPercent = exhaustFanPercent,
            pressureAdvanceK = pressureAdvanceK,
            primeTowerEnabled = primeTowerEnabled,
            primeTowerWidthMm = primeTowerWidthMm,
            flushVolumeMultiplier = flushVolumeMultiplier,
            customStartGcode = customStartGcode,
            customEndGcode = customEndGcode,
            layerTempOverridesC = layerTempOverridesC,
            layerPaOverridesK = layerPaOverridesK,
            layerMaxVolumetricOverridesMm3PerS = layerMaxVolumetricOverridesMm3PerS,
        )
    }

    private fun clampTemp(value: Int, maxAllowed: Int, label: String, warnings: MutableList<String>): Int {
        val clamped = value.coerceIn(0, maxAllowed)
        if (clamped != value) {
            warnings += "$label ${value}C clamped to ${clamped}C for ${printer.displayName}."
        }
        return clamped
    }
}
