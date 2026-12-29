package com.foldslice.app.viewmodel

import com.foldslice.app.data.SavedOrcaProfile
import com.foldslice.bambu3mf.profile.ProfileImportException
import com.foldslice.slicercore.model.AmsUnitType
import com.foldslice.slicercore.model.BuiltInFilaments
import com.foldslice.slicercore.model.HotendMode
import com.foldslice.slicercore.model.PlateType
import com.foldslice.slicercore.model.SettingKey
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.StrengthPreset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale

private const val AMS_TRAYS_PER_UNIT = 4
private const val MIN_BRIDGE_FLOW = 0.5
private const val MAX_BRIDGE_FLOW = 1.5
private const val MIN_BRIDGE_SPEED = 5.0
private const val MAX_BRIDGE_SPEED = 200.0
private const val MIN_FAN_PERCENT = 0
private const val MAX_FAN_PERCENT = 100
private const val MIN_SCARF_LENGTH_MM = 0.0
private const val MAX_SCARF_LENGTH_MM = 50.0
private const val MIN_PA_K = 0.0
private const val MAX_PA_K = 0.5

class FoldSliceConfigController(
    private val uiState: MutableStateFlow<FoldSliceUiState>,
    private val scope: CoroutineScope,
    private val deps: FoldSliceDependencies,
    private val emitEvent: suspend (FoldSliceUiEvent) -> Unit,
    private val onActiveSliceInvalidated: () -> Unit = {},
    private val onConfigPersisted: () -> Unit = {},
) {
    fun selectPrinter(printerId: String) {
        val printer = com.foldslice.slicercore.model.BuiltInPrinters.byId(printerId) ?: return
        applyPresetUpdate { current -> FoldSliceDomainHelpers.applyPrinterSelection(current, printer) }
    }

    fun selectNozzle(nozzleDiameterMm: Double) {
        applyPresetUpdate { current -> FoldSliceDomainHelpers.applyNozzleSelection(current, nozzleDiameterMm) }
    }

    fun selectHotendMode(mode: HotendMode) {
        applyPresetUpdate { current ->
            val printer = current.resolvedPrinter()
            val resolved = if (printer.isDualNozzle) mode else HotendMode.SINGLE
            val updated = current.copy(hotendMode = resolved, primeTowerEnabled = resolved == HotendMode.DUAL || current.primeTowerEnabled)
            updated to FoldSliceDomainHelpers.buildBaselineFor(updated)
        }
    }

    fun selectPlateType(plateType: PlateType) {
        applyPresetUpdate { current -> FoldSliceDomainHelpers.applyPlateTypeSelection(current, plateType) }
    }

    fun selectActiveAmsSlot(slot1Based: Int) {
        applyPresetUpdate { current ->
            val slot = current.amsSlots.firstOrNull { it.slot1Based == slot1Based }
            if (slot == null) {
                current to FoldSliceDomainHelpers.buildBaselineFor(current)
            } else {
                val updated =
                    FoldSliceDomainHelpers.applyFilamentValues(
                        current.copy(activeAmsSlot1Based = slot1Based),
                        slot.resolvedFilament(),
                    )
                updated to FoldSliceDomainHelpers.buildBaselineFor(updated)
            }
        }
    }

    fun assignFilamentToAmsSlot(slot1Based: Int, filamentPresetId: String) {
        val filament = BuiltInFilaments.byId(filamentPresetId) ?: return
        applyPresetUpdate { current ->
            val updatedSlots =
                current.amsSlots.map { slot ->
                    if (slot.slot1Based == slot1Based) slot.copy(filamentPresetId = filament.id, customColorHex = null) else slot
                }
            val withSlots = current.copy(amsSlots = updatedSlots)
            val updated =
                if (slot1Based == current.activeAmsSlot1Based) {
                    FoldSliceDomainHelpers.applyFilamentValues(withSlots, filament)
                } else {
                    withSlots
                }
            updated to FoldSliceDomainHelpers.buildBaselineFor(updated)
        }
    }

    fun updateAmsSlotUnitType(slot1Based: Int, unitType: AmsUnitType) {
        updateConfig { current ->
            current.copy(
                amsSlots = current.amsSlots.map { slot -> if (slot.slot1Based == slot1Based) slot.copy(unitType = unitType) else slot },
            )
        }
    }

    fun updateAmsSlotHotend(slot1Based: Int, hotendIndex: Int) {
        val clamped = if (uiState.value.activePrinter.isDualNozzle) hotendIndex.coerceIn(0, 1) else 0
        updateConfig { current ->
            current.copy(
                amsSlots =
                current.amsSlots.map { slot ->
                    if (slot.slot1Based == slot1Based) slot.copy(assignedHotendIndex = clamped) else slot
                },
            )
        }
    }

    fun setNozzleIsHardened(hardened: Boolean) {
        updateConfig { current -> current.copy(nozzleIsHardened = hardened) }
    }

    fun setSlotPressureAdvanceOverride(slot1Based: Int, paK: Double?) {
        val sanitized = paK?.takeIf { it.isFinite() }?.coerceIn(MIN_PA_K, MAX_PA_K)
        updateConfig { current ->
            current.copy(
                amsSlots =
                current.amsSlots.map { slot ->
                    if (slot.slot1Based == slot1Based) slot.copy(pressureAdvanceOverrideK = sanitized) else slot
                },
            )
        }
    }

    fun setOverhangSlowdownEnabled(enabled: Boolean) {
        updateConfig { current -> current.copy(overhangSlowdownEnabled = enabled) }
    }

    fun setBridgeFlowRatio(ratio: Double) {
        if (!ratio.isFinite()) return
        updateConfig { current -> current.copy(bridgeFlowRatio = ratio.coerceIn(MIN_BRIDGE_FLOW, MAX_BRIDGE_FLOW)) }
    }

    fun setBridgeSpeedMmPerS(speedMmPerS: Double) {
        if (!speedMmPerS.isFinite()) return
        updateConfig { current -> current.copy(bridgeSpeedMmPerS = speedMmPerS.coerceIn(MIN_BRIDGE_SPEED, MAX_BRIDGE_SPEED)) }
    }

    fun setBridgeFanPercent(percent: Int) {
        updateConfig { current -> current.copy(bridgeFanPercent = percent.coerceIn(MIN_FAN_PERCENT, MAX_FAN_PERCENT)) }
    }

    fun setScarfSeamLengthMm(lengthMm: Double) {
        if (!lengthMm.isFinite()) return
        updateConfig { current -> current.copy(scarfSeamLengthMm = lengthMm.coerceIn(MIN_SCARF_LENGTH_MM, MAX_SCARF_LENGTH_MM)) }
    }

    fun setGapFillEnabled(enabled: Boolean) {
        updateConfig { current -> current.copy(gapFillEnabled = enabled) }
    }

    fun setArachneThinWallsEnabled(enabled: Boolean) {
        updateConfig { current -> current.copy(arachneThinWallsEnabled = enabled) }
    }

    /**
     * Maps the most recent printer telemetry AMS trays into [SlicerConfig.amsSlots] and surfaces
     * any unmatched materials as a clear user notice.
     */
    fun syncAmsFromPrinter() {
        val trays = uiState.value.lastTelemetry?.amsTrays.orEmpty()
        if (trays.isEmpty()) {
            uiState.update { it.copy(snackbarMessage = "No AMS tray data available yet. Refresh printer status first.") }
            return
        }
        val current = uiState.value.activeConfig
        val unmatched = mutableListOf<String>()
        var matchedCount = 0
        val traysBySlot = trays.associateBy { tray -> tray.amsIndex * AMS_TRAYS_PER_UNIT + tray.trayIndex + 1 }
        val updatedSlots =
            current.amsSlots.map { slot ->
                val tray = traysBySlot[slot.slot1Based] ?: return@map slot
                val preset = FoldSliceDomainHelpers.matchAmsTrayToFilament(tray)
                if (preset == null) {
                    val label = tray.filamentType.trim().ifBlank { "Empty" }
                    unmatched += "Slot ${slot.slot1Based} ($label)"
                    slot
                } else {
                    matchedCount += 1
                    val colorHex = FoldSliceDomainHelpers.normalizeHexColorOrNull(tray.colorHex)
                    slot.copy(filamentPresetId = preset.id, customColorHex = colorHex)
                }
            }
        val activeSlot = updatedSlots.firstOrNull { it.slot1Based == current.activeAmsSlot1Based }
        val withSlots = current.copy(amsSlots = updatedSlots)
        val updated =
            if (activeSlot != null) {
                FoldSliceDomainHelpers.applyFilamentValues(withSlots, activeSlot.resolvedFilament())
            } else {
                withSlots
            }
        val mismatchNotice = if (unmatched.isNotEmpty()) " Unmatched: ${unmatched.joinToString(", ")}." else ""
        val message = "Synced $matchedCount AMS slot${if (matchedCount == 1) "" else "s"} from printer.$mismatchNotice"
        commitConfig(
            config = FoldSliceDomainHelpers.clampConfigToPrinter(updated),
            nextBaseline = FoldSliceDomainHelpers.buildBaselineFor(updated),
            snackbar = message,
        )
    }

    fun selectStrengthPreset(preset: StrengthPreset) {
        applyPresetUpdate { current -> FoldSliceDomainHelpers.applyStrengthPreset(current, preset) }
    }

    fun updateConfig(transform: (SlicerConfig) -> SlicerConfig) {
        val updated = FoldSliceDomainHelpers.clampConfigToPrinter(transform(uiState.value.activeConfig))
        commitConfig(updated, nextBaseline = null)
    }

    fun resetSetting(key: SettingKey) {
        val current = uiState.value
        commitConfig(current.activeConfig.resetSetting(key, current.baselineConfig), nextBaseline = null)
    }

    fun resetAllModifiedSettings() {
        val baseline = uiState.value.baselineConfig
        commitConfig(baseline, nextBaseline = null, snackbar = "Reset all modified settings to active preset.")
    }

    fun updateSearchQuery(query: String) {
        uiState.update { it.copy(advancedSearchQuery = query) }
    }

    fun toggleModifiedOnly() {
        uiState.update { it.copy(showModifiedOnly = !it.showModifiedOnly) }
    }

    fun toggleSectionExpanded(section: AdvancedSection) {
        uiState.update { current ->
            val next = if (section in current.expandedSections) current.expandedSections - section else current.expandedSections + section
            current.copy(expandedSections = next)
        }
    }

    fun importOrcaProfileJson(jsonText: String) {
        val current = uiState.value
        val library = FoldSliceDomainHelpers.parseSavedOrcaLibrary(current.savedOrcaProfiles)
        try {
            val result = deps.profileManager.importProfileJson(jsonText = jsonText, baseConfig = current.activeConfig, library = library)
            val clamped = FoldSliceDomainHelpers.clampConfigToPrinter(result.config)
            val baseline = FoldSliceDomainHelpers.buildBaselineFor(clamped)
            val validation = FoldSliceDomainHelpers.validateGcode(clamped)
            val savedEntry =
                SavedOrcaProfile(
                    id = "${result.profileType.name.lowercase(Locale.ROOT)}_${FoldSliceDomainHelpers.slugify(result.profileName)}",
                    name = result.profileName,
                    profileType = result.profileType.name,
                    rawJson = jsonText,
                    importedAtEpochMs = deps.clockMs(),
                )
            onActiveSliceInvalidated()
            uiState.update { state ->
                state.copy(
                    activeConfig = clamped,
                    baselineConfig = baseline,
                    gcodeValidation = validation,
                    preSliceWarnings = FoldSliceDomainHelpers.computePreSliceWarnings(state.objects, clamped),
                    slicedPlate = null,
                    showToolpathPreview = false,
                    selectedLayerIndex = 0,
                    pendingDialog = PendingDialog.OrcaImportResult(result),
                )
            }
            scope.launch {
                deps.preferencesStore.saveOrcaProfile(savedEntry)
                deps.preferencesStore.saveActiveSlicerConfig(clamped)
            }
            onConfigPersisted()
        } catch (error: ProfileImportException) {
            uiState.update {
                it.copy(snackbarMessage = error.message ?: "Failed to import OrcaSlicer / Bambu Studio JSON profile.")
            }
        }
    }

    fun loadSavedOrcaProfile(profile: SavedOrcaProfile) {
        importOrcaProfileJson(profile.rawJson)
    }

    fun deleteSavedOrcaProfile(profileId: String) {
        scope.launch { deps.preferencesStore.deleteOrcaProfile(profileId) }
    }

    fun exportOrcaProfileJson(profileName: String = uiState.value.currentPlateName) {
        val json = deps.profileManager.exportProcessAndFilamentJson(uiState.value.activeConfig, profileName)
        val artifact =
            ExportedArtifact(
                target = ExportTarget.ORCA_JSON,
                fileName = "${FoldSliceDomainHelpers.slugify(profileName)}.json",
                mimeType = ExportTarget.ORCA_JSON.mimeType,
                bytes = json.toByteArray(Charsets.UTF_8),
            )
        scope.launch { emitEvent(FoldSliceUiEvent.LaunchCreateDocument(artifact)) }
    }

    private fun applyPresetUpdate(updater: (SlicerConfig) -> Pair<SlicerConfig, SlicerConfig>) {
        val (updated, baseline) = updater(uiState.value.activeConfig)
        commitConfig(FoldSliceDomainHelpers.clampConfigToPrinter(updated), nextBaseline = baseline)
    }

    private fun commitConfig(config: SlicerConfig, nextBaseline: SlicerConfig?, snackbar: String? = null) {
        val validation = FoldSliceDomainHelpers.validateGcode(config)
        onActiveSliceInvalidated()
        uiState.update { state ->
            state.copy(
                activeConfig = config,
                baselineConfig = nextBaseline ?: state.baselineConfig,
                gcodeValidation = validation,
                preSliceWarnings = FoldSliceDomainHelpers.computePreSliceWarnings(state.objects, config),
                slicedPlate = null,
                showToolpathPreview = false,
                selectedLayerIndex = 0,
                snackbarMessage = snackbar ?: state.snackbarMessage,
            )
        }
        scope.launch { deps.preferencesStore.saveActiveSlicerConfig(config) }
        onConfigPersisted()
    }
}
