package com.foldslice.app.viewmodel

import com.foldslice.app.data.SavedOrcaProfile
import com.foldslice.bambulan.model.AmsTrayStatus
import com.foldslice.bambulan.model.BambuLanException
import com.foldslice.bambulan.model.ServerCertificateInfo
import com.foldslice.slicercore.engine.SlicerEngineValidator
import com.foldslice.slicercore.gcode.CustomGcodeValidator
import com.foldslice.slicercore.model.BuiltInFilaments
import com.foldslice.slicercore.model.FilamentPreset
import com.foldslice.slicercore.model.HotendMode
import com.foldslice.slicercore.model.PlateObject
import com.foldslice.slicercore.model.PlateType
import com.foldslice.slicercore.model.PrinterPreset
import com.foldslice.slicercore.model.SlicedPlate
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.SlicerException
import com.foldslice.slicercore.model.SlicerWarning
import com.foldslice.slicercore.model.StrengthPreset
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.security.MessageDigest
import java.util.Locale

private const val MAX_SAFE_FILENAME_LEN = 48
private const val HEX_RGB_LENGTH = 6
private const val HEX_RGBA_LENGTH = 8

internal object FoldSliceDomainHelpers {
    fun clampConfigToPrinter(config: SlicerConfig): SlicerConfig {
        val printer = config.resolvedPrinter()
        val hotendMode = if (printer.isDualNozzle) config.hotendMode else HotendMode.SINGLE
        val nozzle =
            if (config.nozzleDiameterMm in printer.supportedNozzlesMm) {
                config.nozzleDiameterMm
            } else {
                printer.defaultNozzleMm
            }
        return config.copy(
            nozzleDiameterMm = nozzle,
            hotendMode = hotendMode,
            nozzleTempFirstLayerC = config.nozzleTempFirstLayerC.coerceIn(0, printer.maxNozzleTempC),
            nozzleTempOtherLayersC = config.nozzleTempOtherLayersC.coerceIn(0, printer.maxNozzleTempC),
            bedTempFirstLayerC = config.bedTempFirstLayerC.coerceIn(0, printer.maxBedTempC),
            bedTempOtherLayersC = config.bedTempOtherLayersC.coerceIn(0, printer.maxBedTempC),
            chamberTempC = if (printer.hasActiveChamber) config.chamberTempC.coerceIn(0, printer.maxChamberTempC) else 0,
        )
    }

    fun buildBaselineFor(config: SlicerConfig): SlicerConfig = SlicerConfig.fromPresets(
        printer = config.resolvedPrinter(),
        filament = config.activeFilament(),
        nozzleDiameterMm = config.nozzleDiameterMm,
        hotendMode = config.hotendMode,
        plateType = config.plateType,
        strengthPreset = config.strengthPreset,
        supportMode = config.supportMode,
        adhesionType = config.adhesionType,
        layerHeightMm = config.layerHeightMm,
        activeAmsSlot1Based = config.activeAmsSlot1Based,
        amsSlots = config.amsSlots,
    )

    fun computePreSliceWarnings(objects: List<PlateObject>, config: SlicerConfig): List<SlicerWarning> =
        SlicerEngineValidator.preSliceWarnings(objects = objects, config = config)

    fun validateGcode(config: SlicerConfig): GcodeValidationState {
        val printer = config.resolvedPrinter()
        val startErr = validateSingleGcodeBlock(config.customStartGcode, printer, config.hotendMode, "Custom start G-code")
        val endErr = validateSingleGcodeBlock(config.customEndGcode, printer, config.hotendMode, "Custom end G-code")
        return GcodeValidationState(startError = startErr, endError = endErr)
    }

    private fun validateSingleGcodeBlock(gcode: String, printer: PrinterPreset, hotendMode: HotendMode, label: String): String? = try {
        CustomGcodeValidator.validate(gcode, printer, hotendMode, label)
        null
    } catch (error: SlicerException) {
        error.message ?: "$label contains unsafe commands."
    }

    fun applyPrinterSelection(current: SlicerConfig, printer: PrinterPreset): Pair<SlicerConfig, SlicerConfig> {
        val nextHotend =
            when {
                !printer.isDualNozzle -> HotendMode.SINGLE
                current.hotendMode == HotendMode.SINGLE -> HotendMode.LEFT
                else -> current.hotendMode
            }
        val nextNozzle =
            if (current.nozzleDiameterMm in printer.supportedNozzlesMm) {
                current.nozzleDiameterMm
            } else {
                printer.defaultNozzleMm
            }
        val nextBaseline =
            SlicerConfig.fromPresets(
                printer = printer,
                filament = current.activeFilament(),
                nozzleDiameterMm = nextNozzle,
                hotendMode = nextHotend,
                plateType = current.plateType,
                strengthPreset = current.strengthPreset,
                supportMode = current.supportMode,
                adhesionType = current.adhesionType,
                activeAmsSlot1Based = current.activeAmsSlot1Based,
                amsSlots = current.amsSlots,
            )
        val clampedChamber =
            if (printer.hasActiveChamber) {
                current.chamberTempC.coerceIn(0, printer.maxChamberTempC)
            } else {
                0
            }
        val updated =
            current.copy(
                printerPresetId = printer.id,
                nozzleDiameterMm = nextNozzle,
                nozzleIsHardened = printer.defaultHardenedNozzle,
                hotendMode = nextHotend,
                nozzleTempFirstLayerC = current.nozzleTempFirstLayerC.coerceIn(0, printer.maxNozzleTempC),
                nozzleTempOtherLayersC = current.nozzleTempOtherLayersC.coerceIn(0, printer.maxNozzleTempC),
                bedTempFirstLayerC = current.bedTempFirstLayerC.coerceIn(0, printer.maxBedTempC),
                bedTempOtherLayersC = current.bedTempOtherLayersC.coerceIn(0, printer.maxBedTempC),
                chamberTempC = clampedChamber,
                primeTowerEnabled = nextHotend == HotendMode.DUAL || current.amsSlots.size > 1,
            )
        return updated to nextBaseline
    }

    fun applyNozzleSelection(current: SlicerConfig, nozzleDiameterMm: Double): Pair<SlicerConfig, SlicerConfig> {
        val printer = current.resolvedPrinter()
        val presetConfig =
            SlicerConfig.fromPresets(
                printer = printer,
                filament = current.activeFilament(),
                nozzleDiameterMm = nozzleDiameterMm,
                hotendMode = current.hotendMode,
                plateType = current.plateType,
                strengthPreset = current.strengthPreset,
                supportMode = current.supportMode,
                adhesionType = current.adhesionType,
                activeAmsSlot1Based = current.activeAmsSlot1Based,
                amsSlots = current.amsSlots,
            )
        val updated =
            current.copy(
                nozzleDiameterMm = presetConfig.nozzleDiameterMm,
                layerHeightMm = presetConfig.layerHeightMm,
                firstLayerHeightMm = presetConfig.firstLayerHeightMm,
                defaultLineWidthMm = presetConfig.defaultLineWidthMm,
                outerWallLineWidthMm = presetConfig.outerWallLineWidthMm,
                innerWallLineWidthMm = presetConfig.innerWallLineWidthMm,
                topSurfaceLineWidthMm = presetConfig.topSurfaceLineWidthMm,
                sparseInfillLineWidthMm = presetConfig.sparseInfillLineWidthMm,
                supportZDistanceMm = presetConfig.supportZDistanceMm,
            )
        return updated to presetConfig
    }

    fun applyFilamentValues(base: SlicerConfig, filament: FilamentPreset): SlicerConfig {
        val printer = base.resolvedPrinter()
        return base.copy(
            nozzleTempFirstLayerC = filament.nozzleTempFirstLayerC.coerceIn(0, printer.maxNozzleTempC),
            nozzleTempOtherLayersC = filament.nozzleTempOtherLayersC.coerceIn(0, printer.maxNozzleTempC),
            bedTempFirstLayerC = filament.bedTempForPlate(base.plateType).coerceIn(0, printer.maxBedTempC),
            bedTempOtherLayersC = filament.bedTempForPlate(base.plateType).coerceIn(0, printer.maxBedTempC),
            chamberTempC = if (printer.hasActiveChamber) filament.targetChamberTempC.coerceIn(0, printer.maxChamberTempC) else 0,
            maxVolumetricFlowMm3PerS = filament.maxVolumetricFlowMm3PerS,
            retractionLengthMm = filament.retractionLengthMm,
            retractionSpeedMmPerS = filament.retractionSpeedMmPerS,
            zHopMm = filament.zHopMm,
            fanMinPercent = filament.fanMinPercent,
            fanMaxPercent = filament.fanMaxPercent,
            auxFanPercent = filament.auxFanPercent,
            exhaustFanPercent = filament.exhaustFanPercent,
            pressureAdvanceK = filament.pressureAdvanceK,
        )
    }

    fun applyPlateTypeSelection(current: SlicerConfig, plateType: PlateType): Pair<SlicerConfig, SlicerConfig> {
        val printer = current.resolvedPrinter()
        val bedTemp = current.activeFilament().bedTempForPlate(plateType).coerceIn(0, printer.maxBedTempC)
        val updated =
            current.copy(
                plateType = plateType,
                bedTempFirstLayerC = bedTemp,
                bedTempOtherLayersC = bedTemp,
            )
        return updated to buildBaselineFor(updated)
    }

    fun applyStrengthPreset(current: SlicerConfig, preset: StrengthPreset): Pair<SlicerConfig, SlicerConfig> {
        val updated =
            current.copy(
                strengthPreset = preset,
                wallLoops = preset.defaultWallLoops,
                topShellLayers = preset.defaultTopShellLayers,
                bottomShellLayers = preset.defaultBottomShellLayers,
                infillDensityPercent = preset.defaultInfillDensityPercent,
                infillPattern = preset.defaultInfillPattern,
            )
        return updated to buildBaselineFor(updated)
    }

    fun matchAmsTrayToFilament(tray: AmsTrayStatus): FilamentPreset? {
        val normalized = tray.filamentType.trim().uppercase(Locale.ROOT)
        if (normalized.isBlank() || normalized == "EMPTY") {
            return null
        }
        val exactMatch = BuiltInFilaments.ALL.firstOrNull { it.materialFamily.uppercase(Locale.ROOT) == normalized }
        if (exactMatch != null) {
            return exactMatch
        }
        return when {
            normalized.contains("PETG-CF") || normalized.contains("PETG CF") -> BuiltInFilaments.PETG_CF
            normalized.contains("PA6-CF") || normalized.contains("PA-CF") || normalized.contains("PA6") -> BuiltInFilaments.PA6_CF
            normalized.contains("TPU") -> BuiltInFilaments.TPU_FOR_AMS
            normalized.contains("PETG") -> BuiltInFilaments.PETG
            normalized.contains("ASA") -> BuiltInFilaments.ASA
            normalized.contains("ABS") -> BuiltInFilaments.ABS
            normalized == "PC" || normalized.startsWith("PC ") || normalized.startsWith("PC-") -> BuiltInFilaments.PC
            normalized.contains("PLA") -> BuiltInFilaments.PLA
            else -> null
        }
    }

    fun normalizeHexColorOrNull(rawColor: String): String? {
        val hex = rawColor.trim().removePrefix("#").uppercase(Locale.ROOT)
        val isValidHex = (hex.length == HEX_RGB_LENGTH || hex.length == HEX_RGBA_LENGTH) && hex.all { it in '0'..'9' || it in 'A'..'F' }
        return if (isValidHex) "#${hex.take(HEX_RGB_LENGTH)}" else null
    }

    fun parseSavedOrcaLibrary(profiles: List<SavedOrcaProfile>): Map<String, JsonObject> {
        val library = LinkedHashMap<String, JsonObject>()
        for (profile in profiles) {
            val parsed =
                try {
                    Json.parseToJsonElement(profile.rawJson) as? JsonObject
                } catch (_: SerializationException) {
                    null
                } catch (_: IllegalArgumentException) {
                    null
                }
            if (parsed != null) {
                library[profile.name] = parsed
            }
        }
        return library
    }

    fun pinsEqual(a: String, b: String): Boolean = try {
        val bytesA = ServerCertificateInfo.normalizePin(a)
        val bytesB = ServerCertificateInfo.normalizePin(b)
        MessageDigest.isEqual(bytesA, bytesB)
    } catch (_: IllegalArgumentException) {
        false
    }

    /**
     * Builds the positional 0-based `ams_mapping` array matching 1-based `<filament id="N">`
     * entries in `slice_info.config`, filling unused filament positions with `-1`.
     */
    fun buildAmsMapping(plate: SlicedPlate, objects: List<PlateObject>): List<Int> {
        val usedSlots1Based =
            plate.summary.slotUsages
                .map { it.slot1Based }
                .filter { it >= 1 }
                .ifEmpty { objects.map { it.amsSlot1Based.coerceAtLeast(1) } }
                .ifEmpty { listOf(plate.config.activeAmsSlot1Based.coerceAtLeast(1)) }
                .toSet()
        val maxSlot = usedSlots1Based.max()
        return List(maxSlot) { index ->
            val slot1Based = index + 1
            if (slot1Based in usedSlots1Based) slot1Based - 1 else -1
        }
    }

    fun slugify(raw: String): String {
        val cleaned =
            raw
                .trim()
                .lowercase(Locale.ROOT)
                .replace(Regex("[^a-z0-9]+"), "_")
                .trim('_')
        return cleaned.take(MAX_SAFE_FILENAME_LEN).ifBlank { "foldslice_plate" }
    }

    fun userFacingLanError(error: BambuLanException): String = when (error) {
        is BambuLanException.TofuApprovalRequired -> "Printer TLS certificate approval required."
        is BambuLanException.CertificatePinMismatch -> "Printer TLS certificate changed — connection blocked."
        is BambuLanException.AuthenticationFailed -> "Printer rejected LAN access code."
        is BambuLanException.CloudSafeModeBlocksAutoStart -> "Cloud-Safe mode blocks auto-start."
        is BambuLanException.CloudSafeModeBlocksControl ->
            error.message ?: "Cloud-Safe mode blocks remote print control and chamber light commands."
        is BambuLanException.ProtocolError -> error.message ?: "Unexpected printer protocol response."
        is BambuLanException.TransportIoError -> error.message ?: "Printer unreachable on local Wi-Fi."
    }
}
