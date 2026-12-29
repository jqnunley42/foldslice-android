package com.foldslice.app.viewmodel

import com.foldslice.app.data.SavedOrcaProfile
import com.foldslice.bambu3mf.profile.ProfileImportException
import com.foldslice.slicercore.model.AmsUnitType
import com.foldslice.slicercore.model.BuiltInFilaments
import com.foldslice.slicercore.model.BuiltInPrinters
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

class FoldSliceConfigController(
    private val uiState: MutableStateFlow<FoldSliceUiState>,
    private val scope: CoroutineScope,
    private val deps: FoldSliceDependencies,
    private val emitEvent: suspend (FoldSliceUiEvent) -> Unit,
) {
    fun selectPrinter(printerId: String) {
        val printer = BuiltInPrinters.byId(printerId) ?: return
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
                    if (slot.slot1Based ==
                        slot1Based
                    ) {
                        slot.copy(assignedHotendIndex = clamped)
                    } else {
                        slot
                    }
                },
            )
        }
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
            uiState.update { state ->
                state.copy(
                    activeConfig = clamped,
                    baselineConfig = baseline,
                    gcodeValidation = validation,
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
        uiState.update { state ->
            state.copy(
                activeConfig = config,
                baselineConfig = nextBaseline ?: state.baselineConfig,
                gcodeValidation = validation,
                slicedPlate = null,
                showToolpathPreview = false,
                selectedLayerIndex = 0,
                snackbarMessage = snackbar ?: state.snackbarMessage,
            )
        }
        scope.launch { deps.preferencesStore.saveActiveSlicerConfig(config) }
    }
}
