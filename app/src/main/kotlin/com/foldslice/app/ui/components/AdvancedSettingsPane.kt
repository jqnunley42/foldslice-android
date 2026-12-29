package com.foldslice.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.foldslice.app.data.SavedOrcaProfile
import com.foldslice.app.viewmodel.AdvancedSection
import com.foldslice.app.viewmodel.FoldSliceUiState
import com.foldslice.slicercore.model.AdhesionType
import com.foldslice.slicercore.model.AmsUnitType
import com.foldslice.slicercore.model.BuiltInFilaments
import com.foldslice.slicercore.model.HotendMode
import com.foldslice.slicercore.model.InfillPattern
import com.foldslice.slicercore.model.SeamPosition
import com.foldslice.slicercore.model.SettingKey
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.SupportMode
import com.foldslice.slicercore.model.WallOrder
import java.util.Locale

private val MIN_TOUCH = 48.dp
private val INPUT_WIDTH = 86.dp
private const val FLOAT_EPSILON = 1e-6

private data class DoubleSpec(val min: Double, val max: Double, val step: Double, val unit: String, val decimals: Int)

private data class IntSpec(val min: Int, val max: Int, val step: Int, val unit: String)

private object AdvSpecs {
    val LAYER_HEIGHT = DoubleSpec(0.04, 0.80, 0.02, "mm", 2)
    val FIRST_LAYER_HEIGHT = DoubleSpec(0.08, 0.60, 0.02, "mm", 2)
    val LINE_WIDTH = DoubleSpec(0.20, 1.20, 0.02, "mm", 2)
    val ELEPHANT_FOOT = DoubleSpec(0.0, 1.0, 0.05, "mm", 2)
    val WALL_LOOPS = IntSpec(1, 20, 1, "")
    val SHELL_LAYERS = IntSpec(0, 30, 1, "")
    val INFILL_PERCENT = IntSpec(0, 100, 5, "%")
    val PRINT_SPEED = DoubleSpec(10.0, 600.0, 10.0, "mm/s", 0)
    val SURFACE_SPEED = DoubleSpec(10.0, 500.0, 10.0, "mm/s", 0)
    val TRAVEL_SPEED = DoubleSpec(50.0, 1000.0, 25.0, "mm/s", 0)
    val FIRST_LAYER_SPEED = DoubleSpec(10.0, 200.0, 5.0, "mm/s", 0)
    val VOLUMETRIC_FLOW = DoubleSpec(1.0, 50.0, 0.5, "mm³/s", 1)
    val ACCELERATION = DoubleSpec(500.0, 20_000.0, 500.0, "mm/s²", 0)
    val OVERHANG_DEG = DoubleSpec(10.0, 80.0, 5.0, "°", 0)
    val SUPPORT_Z = DoubleSpec(0.0, 1.0, 0.04, "mm", 2)
    val SUPPORT_XY = DoubleSpec(0.1, 2.0, 0.05, "mm", 2)
    val SUPPORT_INTERFACE = IntSpec(0, 8, 1, "")
    val BRIM_WIDTH = DoubleSpec(0.0, 30.0, 1.0, "mm", 0)
    val SKIRT_LOOPS = IntSpec(0, 10, 1, "")
    val SKIRT_DIST = DoubleSpec(0.5, 20.0, 0.5, "mm", 1)
    val RETRACTION_LEN = DoubleSpec(0.0, 5.0, 0.1, "mm", 1)
    val RETRACTION_SPEED = DoubleSpec(10.0, 100.0, 5.0, "mm/s", 0)
    val Z_HOP = DoubleSpec(0.0, 2.0, 0.1, "mm", 1)
    val FAN_PERCENT = IntSpec(0, 100, 5, "%")
    val PRESSURE_ADVANCE = DoubleSpec(0.0, 0.25, 0.005, "K", 3)
    val PRIME_TOWER_WIDTH = DoubleSpec(10.0, 80.0, 5.0, "mm", 0)
    val FLUSH_MULTIPLIER = DoubleSpec(0.2, 3.0, 0.1, "×", 1)
    val SCARF_SEAM_LENGTH = DoubleSpec(0.0, 50.0, 1.0, "mm", 1)
    val BRIDGE_FLOW = DoubleSpec(0.5, 1.5, 0.05, "×", 2)
    val BRIDGE_SPEED = DoubleSpec(5.0, 200.0, 5.0, "mm/s", 0)
}

private class SettingRowFilter(val query: String, val modifiedOnly: Boolean, val modifiedKeys: Set<SettingKey>) {
    fun matches(key: SettingKey, extraKeywords: String = ""): Boolean {
        if (modifiedOnly && key !in modifiedKeys) return false
        if (query.isBlank()) return true
        val needle = query.trim().lowercase(Locale.ROOT)
        return key.displayName.lowercase(Locale.ROOT).contains(needle) ||
            extraKeywords.lowercase(Locale.ROOT).contains(needle)
    }

    fun shouldShowSection(keys: List<SettingKey>, extraKeywords: String = ""): Boolean {
        if (!modifiedOnly && query.isBlank()) return true
        return keys.any { matches(it, extraKeywords) }
    }
}

private class AdvCallbacks(
    val filter: SettingRowFilter,
    val onUpdateConfig: ((SlicerConfig) -> SlicerConfig) -> Unit,
    val onResetSetting: (SettingKey) -> Unit,
)

@Composable
fun AdvancedSettingsPane(
    state: FoldSliceUiState,
    onSearchQueryChange: (String) -> Unit,
    onToggleModifiedOnly: () -> Unit,
    onToggleSection: (AdvancedSection) -> Unit,
    onUpdateConfig: ((SlicerConfig) -> SlicerConfig) -> Unit,
    onResetSetting: (SettingKey) -> Unit,
    onResetAllModified: () -> Unit,
    onSelectHotendMode: (HotendMode) -> Unit,
    onUpdateAmsSlotUnitType: (Int, AmsUnitType) -> Unit,
    onUpdateAmsSlotHotend: (Int, Int) -> Unit,
    onAssignFilamentToSlot: (Int, String) -> Unit,
    onRequestImportOrcaJson: () -> Unit,
    onRequestExportOrcaJson: () -> Unit,
    onLoadSavedOrcaProfile: (SavedOrcaProfile) -> Unit,
    onDeleteSavedOrcaProfile: (String) -> Unit,
    modifier: Modifier = Modifier,
    onSetSlotPaOverride: (slot1Based: Int, paK: Double?) -> Unit = { _, _ -> },
    onSyncAmsFromPrinter: () -> Unit = {},
) {
    val modified = state.modifiedKeys
    val filter = SettingRowFilter(state.advancedSearchQuery, state.showModifiedOnly, modified)
    val callbacks = AdvCallbacks(filter, onUpdateConfig, onResetSetting)
    val autoExpandAll = state.advancedSearchQuery.isNotBlank() || state.showModifiedOnly

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        OutlinedTextField(
            value = state.advancedSearchQuery,
            onValueChange = onSearchQueryChange,
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            placeholder = { Text("Search settings (e.g. chamber, scarf, bridge)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = state.showModifiedOnly,
                onClick = onToggleModifiedOnly,
                label = { Text("Modified Only (${modified.size})") },
                modifier = Modifier.heightIn(min = MIN_TOUCH),
            )
            Spacer(modifier = Modifier.weight(1f))
            if (modified.isNotEmpty()) {
                TextButton(onClick = onResetAllModified, modifier = Modifier.heightIn(min = MIN_TOUCH)) {
                    Icon(Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Reset All")
                }
            }
        }

        QualityAccordion(autoExpandAll || AdvancedSection.QUALITY in state.expandedSections, state.activeConfig, callbacks) {
            onToggleSection(AdvancedSection.QUALITY)
        }
        StrengthAccordion(autoExpandAll || AdvancedSection.STRENGTH in state.expandedSections, state.activeConfig, callbacks) {
            onToggleSection(AdvancedSection.STRENGTH)
        }
        SpeedAccordion(autoExpandAll || AdvancedSection.SPEED_FLOW in state.expandedSections, state.activeConfig, callbacks) {
            onToggleSection(AdvancedSection.SPEED_FLOW)
        }
        SupportAccordion(autoExpandAll || AdvancedSection.SUPPORT in state.expandedSections, state.activeConfig, callbacks) {
            onToggleSection(AdvancedSection.SUPPORT)
        }
        ThermalAccordion(autoExpandAll || AdvancedSection.THERMAL in state.expandedSections, state, callbacks) {
            onToggleSection(AdvancedSection.THERMAL)
        }
        MultiMaterialAccordion(
            expanded = autoExpandAll || AdvancedSection.MULTI_MATERIAL in state.expandedSections,
            state = state,
            callbacks = callbacks,
            onToggle = { onToggleSection(AdvancedSection.MULTI_MATERIAL) },
            onSelectHotendMode = onSelectHotendMode,
            onUpdateAmsSlotUnitType = onUpdateAmsSlotUnitType,
            onUpdateAmsSlotHotend = onUpdateAmsSlotHotend,
            onAssignFilamentToSlot = onAssignFilamentToSlot,
            onSetSlotPaOverride = onSetSlotPaOverride,
            onSyncAmsFromPrinter = onSyncAmsFromPrinter,
        )
        ProfilesAndGcodeAccordion(
            expanded = autoExpandAll || AdvancedSection.PROFILES_GCODE in state.expandedSections,
            state = state,
            callbacks = callbacks,
            onToggle = { onToggleSection(AdvancedSection.PROFILES_GCODE) },
            onRequestImportOrcaJson = onRequestImportOrcaJson,
            onRequestExportOrcaJson = onRequestExportOrcaJson,
            onLoadSavedOrcaProfile = onLoadSavedOrcaProfile,
            onDeleteSavedOrcaProfile = onDeleteSavedOrcaProfile,
        )
    }
}

@Composable
private fun AccordionCard(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifiedCount: Int = 0,
    content: @Composable () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = MIN_TOUCH)
                    .clickable { onToggle() }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                if (modifiedCount > 0) {
                    Text(
                        "$modifiedCount mod",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = if (expanded) "Collapse $title" else "Expand $title",
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    content()
                }
            }
        }
    }
}

@Composable
private fun QualityAccordion(expanded: Boolean, config: SlicerConfig, cb: AdvCallbacks, onToggle: () -> Unit) {
    val keys =
        listOf(
            SettingKey.LAYER_HEIGHT_MM,
            SettingKey.FIRST_LAYER_HEIGHT_MM,
            SettingKey.DEFAULT_LINE_WIDTH_MM,
            SettingKey.OUTER_WALL_LINE_WIDTH_MM,
            SettingKey.INNER_WALL_LINE_WIDTH_MM,
            SettingKey.TOP_SURFACE_LINE_WIDTH_MM,
            SettingKey.SPARSE_INFILL_LINE_WIDTH_MM,
            SettingKey.SEAM_POSITION,
            SettingKey.SCARF_SEAM_LENGTH_MM,
            SettingKey.ELEPHANT_FOOT_COMP_MM,
            SettingKey.GAP_FILL_ENABLED,
            SettingKey.ARACHNE_THIN_WALLS_ENABLED,
        )
    if (!cb.filter.shouldShowSection(keys, "scarf seam gap fill arachne thin wall")) return
    AccordionCard(AdvancedSection.QUALITY.title, expanded, onToggle, keys.count { it in cb.filter.modifiedKeys }) {
        MaybeDoubleRow(SettingKey.LAYER_HEIGHT_MM, config.layerHeightMm, AdvSpecs.LAYER_HEIGHT, cb) { v ->
            cb.onUpdateConfig { it.copy(layerHeightMm = v) }
        }
        MaybeDoubleRow(SettingKey.FIRST_LAYER_HEIGHT_MM, config.firstLayerHeightMm, AdvSpecs.FIRST_LAYER_HEIGHT, cb) { v ->
            cb.onUpdateConfig { it.copy(firstLayerHeightMm = v) }
        }
        MaybeDoubleRow(SettingKey.DEFAULT_LINE_WIDTH_MM, config.defaultLineWidthMm, AdvSpecs.LINE_WIDTH, cb) { v ->
            cb.onUpdateConfig { it.copy(defaultLineWidthMm = v) }
        }
        MaybeDoubleRow(SettingKey.OUTER_WALL_LINE_WIDTH_MM, config.outerWallLineWidthMm, AdvSpecs.LINE_WIDTH, cb) { v ->
            cb.onUpdateConfig { it.copy(outerWallLineWidthMm = v) }
        }
        MaybeDoubleRow(SettingKey.INNER_WALL_LINE_WIDTH_MM, config.innerWallLineWidthMm, AdvSpecs.LINE_WIDTH, cb) { v ->
            cb.onUpdateConfig { it.copy(innerWallLineWidthMm = v) }
        }
        MaybeDoubleRow(SettingKey.TOP_SURFACE_LINE_WIDTH_MM, config.topSurfaceLineWidthMm, AdvSpecs.LINE_WIDTH, cb) { v ->
            cb.onUpdateConfig { it.copy(topSurfaceLineWidthMm = v) }
        }
        MaybeDoubleRow(SettingKey.SPARSE_INFILL_LINE_WIDTH_MM, config.sparseInfillLineWidthMm, AdvSpecs.LINE_WIDTH, cb) { v ->
            cb.onUpdateConfig { it.copy(sparseInfillLineWidthMm = v) }
        }
        if (cb.filter.matches(SettingKey.SEAM_POSITION, "scarf seam")) {
            EnumChipsRow(SettingKey.SEAM_POSITION, SeamPosition.entries, config.seamPosition, { it.displayName }, cb) { v ->
                cb.onUpdateConfig { it.copy(seamPosition = v) }
            }
        }
        MaybeDoubleRow(SettingKey.SCARF_SEAM_LENGTH_MM, config.scarfSeamLengthMm, AdvSpecs.SCARF_SEAM_LENGTH, cb) { v ->
            cb.onUpdateConfig { it.copy(scarfSeamLengthMm = v) }
        }
        MaybeDoubleRow(SettingKey.ELEPHANT_FOOT_COMP_MM, config.elephantFootCompMm, AdvSpecs.ELEPHANT_FOOT, cb) { v ->
            cb.onUpdateConfig { it.copy(elephantFootCompMm = v) }
        }
        if (cb.filter.matches(SettingKey.GAP_FILL_ENABLED, "gap fill")) {
            SwitchSettingRow(SettingKey.GAP_FILL_ENABLED, config.gapFillEnabled, cb) { v ->
                cb.onUpdateConfig { it.copy(gapFillEnabled = v) }
            }
        }
        if (cb.filter.matches(SettingKey.ARACHNE_THIN_WALLS_ENABLED, "arachne thin walls")) {
            SwitchSettingRow(SettingKey.ARACHNE_THIN_WALLS_ENABLED, config.arachneThinWallsEnabled, cb) { v ->
                cb.onUpdateConfig { it.copy(arachneThinWallsEnabled = v) }
            }
        }
    }
}

@Composable
private fun StrengthAccordion(expanded: Boolean, config: SlicerConfig, cb: AdvCallbacks, onToggle: () -> Unit) {
    val keys =
        listOf(
            SettingKey.WALL_LOOPS,
            SettingKey.TOP_SHELL_LAYERS,
            SettingKey.BOTTOM_SHELL_LAYERS,
            SettingKey.INFILL_DENSITY_PERCENT,
            SettingKey.INFILL_PATTERN,
            SettingKey.WALL_ORDER,
        )
    if (!cb.filter.shouldShowSection(keys)) return
    AccordionCard(AdvancedSection.STRENGTH.title, expanded, onToggle, keys.count { it in cb.filter.modifiedKeys }) {
        MaybeIntRow(SettingKey.WALL_LOOPS, config.wallLoops, AdvSpecs.WALL_LOOPS, cb) { v ->
            cb.onUpdateConfig { it.copy(wallLoops = v) }
        }
        MaybeIntRow(SettingKey.TOP_SHELL_LAYERS, config.topShellLayers, AdvSpecs.SHELL_LAYERS, cb) { v ->
            cb.onUpdateConfig { it.copy(topShellLayers = v) }
        }
        MaybeIntRow(SettingKey.BOTTOM_SHELL_LAYERS, config.bottomShellLayers, AdvSpecs.SHELL_LAYERS, cb) { v ->
            cb.onUpdateConfig { it.copy(bottomShellLayers = v) }
        }
        MaybeIntRow(SettingKey.INFILL_DENSITY_PERCENT, config.infillDensityPercent, AdvSpecs.INFILL_PERCENT, cb) { v ->
            cb.onUpdateConfig { it.copy(infillDensityPercent = v) }
        }
        if (cb.filter.matches(SettingKey.INFILL_PATTERN)) {
            EnumChipsRow(SettingKey.INFILL_PATTERN, InfillPattern.entries, config.infillPattern, { it.displayName }, cb) { v ->
                cb.onUpdateConfig { it.copy(infillPattern = v) }
            }
        }
        if (cb.filter.matches(SettingKey.WALL_ORDER)) {
            EnumChipsRow(SettingKey.WALL_ORDER, WallOrder.entries, config.wallOrder, { it.displayName }, cb) { v ->
                cb.onUpdateConfig { it.copy(wallOrder = v) }
            }
        }
    }
}

@Composable
private fun SpeedAccordion(expanded: Boolean, config: SlicerConfig, cb: AdvCallbacks, onToggle: () -> Unit) {
    val keys =
        listOf(
            SettingKey.OUTER_WALL_SPEED_MM_PER_S,
            SettingKey.INNER_WALL_SPEED_MM_PER_S,
            SettingKey.SPARSE_INFILL_SPEED_MM_PER_S,
            SettingKey.TOP_SURFACE_SPEED_MM_PER_S,
            SettingKey.BRIDGE_FLOW_RATIO,
            SettingKey.BRIDGE_SPEED_MM_PER_S,
            SettingKey.SUPPORT_SPEED_MM_PER_S,
            SettingKey.TRAVEL_SPEED_MM_PER_S,
            SettingKey.FIRST_LAYER_SPEED_MM_PER_S,
            SettingKey.OVERHANG_SLOWDOWN_ENABLED,
            SettingKey.MAX_VOLUMETRIC_FLOW_MM3_PER_S,
            SettingKey.DEFAULT_ACCELERATION_MM_PER_S2,
            SettingKey.OUTER_WALL_ACCELERATION_MM_PER_S2,
        )
    if (!cb.filter.shouldShowSection(keys, "overhang bridge slow down flow speed")) return
    AccordionCard(AdvancedSection.SPEED_FLOW.title, expanded, onToggle, keys.count { it in cb.filter.modifiedKeys }) {
        MaybeDoubleRow(SettingKey.OUTER_WALL_SPEED_MM_PER_S, config.outerWallSpeedMmPerS, AdvSpecs.PRINT_SPEED, cb) { v ->
            cb.onUpdateConfig { it.copy(outerWallSpeedMmPerS = v) }
        }
        MaybeDoubleRow(SettingKey.INNER_WALL_SPEED_MM_PER_S, config.innerWallSpeedMmPerS, AdvSpecs.PRINT_SPEED, cb) { v ->
            cb.onUpdateConfig { it.copy(innerWallSpeedMmPerS = v) }
        }
        MaybeDoubleRow(SettingKey.SPARSE_INFILL_SPEED_MM_PER_S, config.sparseInfillSpeedMmPerS, AdvSpecs.PRINT_SPEED, cb) { v ->
            cb.onUpdateConfig { it.copy(sparseInfillSpeedMmPerS = v) }
        }
        MaybeDoubleRow(SettingKey.TOP_SURFACE_SPEED_MM_PER_S, config.topSurfaceSpeedMmPerS, AdvSpecs.SURFACE_SPEED, cb) { v ->
            cb.onUpdateConfig { it.copy(topSurfaceSpeedMmPerS = v) }
        }
        MaybeDoubleRow(SettingKey.BRIDGE_FLOW_RATIO, config.bridgeFlowRatio, AdvSpecs.BRIDGE_FLOW, cb) { v ->
            cb.onUpdateConfig { it.copy(bridgeFlowRatio = v) }
        }
        MaybeDoubleRow(SettingKey.BRIDGE_SPEED_MM_PER_S, config.bridgeSpeedMmPerS, AdvSpecs.BRIDGE_SPEED, cb) { v ->
            cb.onUpdateConfig { it.copy(bridgeSpeedMmPerS = v) }
        }
        MaybeDoubleRow(SettingKey.SUPPORT_SPEED_MM_PER_S, config.supportSpeedMmPerS, AdvSpecs.SURFACE_SPEED, cb) { v ->
            cb.onUpdateConfig { it.copy(supportSpeedMmPerS = v) }
        }
        MaybeDoubleRow(SettingKey.TRAVEL_SPEED_MM_PER_S, config.travelSpeedMmPerS, AdvSpecs.TRAVEL_SPEED, cb) { v ->
            cb.onUpdateConfig { it.copy(travelSpeedMmPerS = v) }
        }
        MaybeDoubleRow(SettingKey.FIRST_LAYER_SPEED_MM_PER_S, config.firstLayerSpeedMmPerS, AdvSpecs.FIRST_LAYER_SPEED, cb) { v ->
            cb.onUpdateConfig { it.copy(firstLayerSpeedMmPerS = v) }
        }
        if (cb.filter.matches(SettingKey.OVERHANG_SLOWDOWN_ENABLED, "overhang slow down")) {
            SwitchSettingRow(SettingKey.OVERHANG_SLOWDOWN_ENABLED, config.overhangSlowdownEnabled, cb) { v ->
                cb.onUpdateConfig { it.copy(overhangSlowdownEnabled = v) }
            }
        }
        MaybeDoubleRow(SettingKey.MAX_VOLUMETRIC_FLOW_MM3_PER_S, config.maxVolumetricFlowMm3PerS, AdvSpecs.VOLUMETRIC_FLOW, cb) { v ->
            cb.onUpdateConfig { it.copy(maxVolumetricFlowMm3PerS = v) }
        }
        MaybeDoubleRow(SettingKey.DEFAULT_ACCELERATION_MM_PER_S2, config.defaultAccelerationMmPerS2, AdvSpecs.ACCELERATION, cb) { v ->
            cb.onUpdateConfig { it.copy(defaultAccelerationMmPerS2 = v) }
        }
        MaybeDoubleRow(SettingKey.OUTER_WALL_ACCELERATION_MM_PER_S2, config.outerWallAccelerationMmPerS2, AdvSpecs.ACCELERATION, cb) { v ->
            cb.onUpdateConfig { it.copy(outerWallAccelerationMmPerS2 = v) }
        }
    }
}

@Composable
private fun SupportAccordion(expanded: Boolean, config: SlicerConfig, cb: AdvCallbacks, onToggle: () -> Unit) {
    val keys =
        listOf(
            SettingKey.SUPPORT_MODE,
            SettingKey.SUPPORT_BUILD_PLATE_ONLY,
            SettingKey.OVERHANG_THRESHOLD_DEG,
            SettingKey.SUPPORT_Z_DISTANCE_MM,
            SettingKey.SUPPORT_XY_SEPARATION_MM,
            SettingKey.SUPPORT_INTERFACE_LAYERS,
            SettingKey.ADHESION_TYPE,
            SettingKey.BRIM_WIDTH_MM,
            SettingKey.SKIRT_LOOPS,
            SettingKey.SKIRT_DISTANCE_MM,
        )
    if (!cb.filter.shouldShowSection(keys)) return
    AccordionCard(AdvancedSection.SUPPORT.title, expanded, onToggle, keys.count { it in cb.filter.modifiedKeys }) {
        if (cb.filter.matches(SettingKey.SUPPORT_MODE)) {
            EnumChipsRow(SettingKey.SUPPORT_MODE, SupportMode.entries, config.supportMode, { it.displayName }, cb) { v ->
                cb.onUpdateConfig { it.copy(supportMode = v) }
            }
        }
        if (cb.filter.matches(SettingKey.SUPPORT_BUILD_PLATE_ONLY)) {
            SwitchSettingRow(SettingKey.SUPPORT_BUILD_PLATE_ONLY, config.supportBuildPlateOnly, cb) { v ->
                cb.onUpdateConfig { it.copy(supportBuildPlateOnly = v) }
            }
        }
        MaybeDoubleRow(SettingKey.OVERHANG_THRESHOLD_DEG, config.overhangThresholdDeg, AdvSpecs.OVERHANG_DEG, cb) { v ->
            cb.onUpdateConfig { it.copy(overhangThresholdDeg = v) }
        }
        MaybeDoubleRow(SettingKey.SUPPORT_Z_DISTANCE_MM, config.supportZDistanceMm, AdvSpecs.SUPPORT_Z, cb) { v ->
            cb.onUpdateConfig { it.copy(supportZDistanceMm = v) }
        }
        MaybeDoubleRow(SettingKey.SUPPORT_XY_SEPARATION_MM, config.supportXySeparationMm, AdvSpecs.SUPPORT_XY, cb) { v ->
            cb.onUpdateConfig { it.copy(supportXySeparationMm = v) }
        }
        MaybeIntRow(SettingKey.SUPPORT_INTERFACE_LAYERS, config.supportInterfaceLayers, AdvSpecs.SUPPORT_INTERFACE, cb) { v ->
            cb.onUpdateConfig { it.copy(supportInterfaceLayers = v) }
        }
        if (cb.filter.matches(SettingKey.ADHESION_TYPE)) {
            EnumChipsRow(SettingKey.ADHESION_TYPE, AdhesionType.entries, config.adhesionType, { it.displayName }, cb) { v ->
                cb.onUpdateConfig { it.copy(adhesionType = v) }
            }
        }
        MaybeDoubleRow(SettingKey.BRIM_WIDTH_MM, config.brimWidthMm, AdvSpecs.BRIM_WIDTH, cb) { v ->
            cb.onUpdateConfig { it.copy(brimWidthMm = v) }
        }
        MaybeIntRow(SettingKey.SKIRT_LOOPS, config.skirtLoops, AdvSpecs.SKIRT_LOOPS, cb) { v ->
            cb.onUpdateConfig { it.copy(skirtLoops = v) }
        }
        MaybeDoubleRow(SettingKey.SKIRT_DISTANCE_MM, config.skirtDistanceMm, AdvSpecs.SKIRT_DIST, cb) { v ->
            cb.onUpdateConfig { it.copy(skirtDistanceMm = v) }
        }
    }
}

@Composable
private fun ThermalAccordion(expanded: Boolean, state: FoldSliceUiState, cb: AdvCallbacks, onToggle: () -> Unit) {
    val config = state.activeConfig
    val printer = state.activePrinter
    val nozzleSpec = IntSpec(0, printer.maxNozzleTempC, 5, "°C")
    val bedSpec = IntSpec(0, printer.maxBedTempC, 5, "°C")
    val chamberSpec = IntSpec(0, if (printer.hasActiveChamber) printer.maxChamberTempC else 0, 5, "°C")
    val keys =
        listOf(
            SettingKey.NOZZLE_IS_HARDENED,
            SettingKey.NOZZLE_TEMP_FIRST_LAYER_C,
            SettingKey.NOZZLE_TEMP_OTHER_LAYERS_C,
            SettingKey.BED_TEMP_FIRST_LAYER_C,
            SettingKey.BED_TEMP_OTHER_LAYERS_C,
            SettingKey.CHAMBER_TEMP_C,
            SettingKey.RETRACTION_LENGTH_MM,
            SettingKey.RETRACTION_SPEED_MM_PER_S,
            SettingKey.Z_HOP_MM,
            SettingKey.FAN_MIN_PERCENT,
            SettingKey.FAN_MAX_PERCENT,
            SettingKey.BRIDGE_FAN_PERCENT,
            SettingKey.AUX_FAN_PERCENT,
            SettingKey.EXHAUST_FAN_PERCENT,
            SettingKey.PRESSURE_ADVANCE_K,
        )
    if (!cb.filter.shouldShowSection(keys, "hardened steel abrasive bridge fan cooling chamber")) return
    AccordionCard(AdvancedSection.THERMAL.title, expanded, onToggle, keys.count { it in cb.filter.modifiedKeys }) {
        if (cb.filter.matches(SettingKey.NOZZLE_IS_HARDENED, "hardened steel abrasive cf")) {
            SwitchSettingRow(SettingKey.NOZZLE_IS_HARDENED, config.nozzleIsHardened, cb) { v ->
                cb.onUpdateConfig { it.copy(nozzleIsHardened = v) }
            }
        }
        MaybeIntRow(SettingKey.NOZZLE_TEMP_FIRST_LAYER_C, config.nozzleTempFirstLayerC, nozzleSpec, cb) { v ->
            cb.onUpdateConfig { it.copy(nozzleTempFirstLayerC = v) }
        }
        MaybeIntRow(SettingKey.NOZZLE_TEMP_OTHER_LAYERS_C, config.nozzleTempOtherLayersC, nozzleSpec, cb) { v ->
            cb.onUpdateConfig { it.copy(nozzleTempOtherLayersC = v) }
        }
        MaybeIntRow(SettingKey.BED_TEMP_FIRST_LAYER_C, config.bedTempFirstLayerC, bedSpec, cb) { v ->
            cb.onUpdateConfig { it.copy(bedTempFirstLayerC = v) }
        }
        MaybeIntRow(SettingKey.BED_TEMP_OTHER_LAYERS_C, config.bedTempOtherLayersC, bedSpec, cb) { v ->
            cb.onUpdateConfig { it.copy(bedTempOtherLayersC = v) }
        }
        if (cb.filter.matches(SettingKey.CHAMBER_TEMP_C)) {
            val helper =
                if (printer.hasActiveChamber) {
                    "Active heater cap: ${printer.maxChamberTempC}°C"
                } else {
                    "0°C — Passive chamber (disabled on ${printer.displayName})"
                }
            IntStepperRow(
                key = SettingKey.CHAMBER_TEMP_C,
                value = if (printer.hasActiveChamber) config.chamberTempC else 0,
                spec = chamberSpec,
                cb = cb,
                enabled = printer.hasActiveChamber,
                helperText = helper,
            ) { v -> cb.onUpdateConfig { it.copy(chamberTempC = v) } }
        }
        MaybeDoubleRow(SettingKey.RETRACTION_LENGTH_MM, config.retractionLengthMm, AdvSpecs.RETRACTION_LEN, cb) { v ->
            cb.onUpdateConfig { it.copy(retractionLengthMm = v) }
        }
        MaybeDoubleRow(SettingKey.RETRACTION_SPEED_MM_PER_S, config.retractionSpeedMmPerS, AdvSpecs.RETRACTION_SPEED, cb) { v ->
            cb.onUpdateConfig { it.copy(retractionSpeedMmPerS = v) }
        }
        MaybeDoubleRow(SettingKey.Z_HOP_MM, config.zHopMm, AdvSpecs.Z_HOP, cb) { v ->
            cb.onUpdateConfig { it.copy(zHopMm = v) }
        }
        MaybeIntRow(SettingKey.FAN_MIN_PERCENT, config.fanMinPercent, AdvSpecs.FAN_PERCENT, cb) { v ->
            cb.onUpdateConfig { it.copy(fanMinPercent = v) }
        }
        MaybeIntRow(SettingKey.FAN_MAX_PERCENT, config.fanMaxPercent, AdvSpecs.FAN_PERCENT, cb) { v ->
            cb.onUpdateConfig { it.copy(fanMaxPercent = v) }
        }
        MaybeIntRow(SettingKey.BRIDGE_FAN_PERCENT, config.bridgeFanPercent, AdvSpecs.FAN_PERCENT, cb) { v ->
            cb.onUpdateConfig { it.copy(bridgeFanPercent = v) }
        }
        MaybeIntRow(SettingKey.AUX_FAN_PERCENT, config.auxFanPercent, AdvSpecs.FAN_PERCENT, cb) { v ->
            cb.onUpdateConfig { it.copy(auxFanPercent = v) }
        }
        MaybeIntRow(SettingKey.EXHAUST_FAN_PERCENT, config.exhaustFanPercent, AdvSpecs.FAN_PERCENT, cb) { v ->
            cb.onUpdateConfig { it.copy(exhaustFanPercent = v) }
        }
        MaybeDoubleRow(SettingKey.PRESSURE_ADVANCE_K, config.pressureAdvanceK, AdvSpecs.PRESSURE_ADVANCE, cb) { v ->
            cb.onUpdateConfig { it.copy(pressureAdvanceK = v) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MultiMaterialAccordion(
    expanded: Boolean,
    state: FoldSliceUiState,
    callbacks: AdvCallbacks,
    onToggle: () -> Unit,
    onSelectHotendMode: (HotendMode) -> Unit,
    onUpdateAmsSlotUnitType: (Int, AmsUnitType) -> Unit,
    onUpdateAmsSlotHotend: (Int, Int) -> Unit,
    onAssignFilamentToSlot: (Int, String) -> Unit,
    onSetSlotPaOverride: (Int, Double?) -> Unit,
    onSyncAmsFromPrinter: () -> Unit,
) {
    val keys = listOf(SettingKey.PRIME_TOWER_ENABLED, SettingKey.PRIME_TOWER_WIDTH_MM, SettingKey.FLUSH_VOLUME_MULTIPLIER)
    if (!callbacks.filter.shouldShowSection(keys, "ams hotend vortek slot pressure advance pa")) return

    val config = state.activeConfig
    val printer = state.activePrinter
    val hasTelemetryTrays = !state.lastTelemetry?.amsTrays.isNullOrEmpty()
    AccordionCard(AdvancedSection.MULTI_MATERIAL.title, expanded, onToggle, keys.count { it in callbacks.filter.modifiedKeys }) {
        if (printer.isDualNozzle) {
            Text("Hotend Mode", style = MaterialTheme.typography.labelMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(HotendMode.LEFT, HotendMode.RIGHT, HotendMode.DUAL).forEach { mode ->
                    FilterChip(
                        selected = config.hotendMode == mode,
                        onClick = { onSelectHotendMode(mode) },
                        label = { Text(mode.displayName) },
                        modifier = Modifier.heightIn(min = MIN_TOUCH),
                    )
                }
            }
        }
        if (callbacks.filter.matches(SettingKey.PRIME_TOWER_ENABLED)) {
            SwitchSettingRow(SettingKey.PRIME_TOWER_ENABLED, config.primeTowerEnabled, callbacks) { v ->
                callbacks.onUpdateConfig { it.copy(primeTowerEnabled = v) }
            }
        }
        MaybeDoubleRow(SettingKey.PRIME_TOWER_WIDTH_MM, config.primeTowerWidthMm, AdvSpecs.PRIME_TOWER_WIDTH, callbacks) { v ->
            callbacks.onUpdateConfig { it.copy(primeTowerWidthMm = v) }
        }
        MaybeDoubleRow(SettingKey.FLUSH_VOLUME_MULTIPLIER, config.flushVolumeMultiplier, AdvSpecs.FLUSH_MULTIPLIER, callbacks) { v ->
            callbacks.onUpdateConfig { it.copy(flushVolumeMultiplier = v) }
        }

        if (!callbacks.filter.modifiedOnly) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            if (hasTelemetryTrays) {
                OutlinedButton(
                    onClick = onSyncAmsFromPrinter,
                    modifier = Modifier.fillMaxWidth().heightIn(min = MIN_TOUCH),
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Sync AMS from Printer")
                }
            }
            Text("AMS Slots, Hotend & Pressure Advance", style = MaterialTheme.typography.labelMedium)
            config.amsSlots.forEach { slot ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier =
                            Modifier
                                .size(12.dp)
                                .clip(CircleShape)
                                .background(com.foldslice.app.ui.theme.parseHexColor(slot.resolvedColorHex()))
                                .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
                        )
                        Text(
                            "Slot ${slot.slot1Based} • ${slot.resolvedFilament().displayName}",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        AmsUnitType.entries.forEach { unit ->
                            FilterChip(
                                selected = slot.unitType == unit,
                                onClick = { onUpdateAmsSlotUnitType(slot.slot1Based, unit) },
                                label = { Text(unit.displayName) },
                                modifier = Modifier.heightIn(min = MIN_TOUCH),
                            )
                        }
                        if (printer.isDualNozzle) {
                            FilterChip(
                                selected = slot.assignedHotendIndex == 0,
                                onClick = { onUpdateAmsSlotHotend(slot.slot1Based, 0) },
                                label = { Text("Left") },
                                modifier = Modifier.heightIn(min = MIN_TOUCH),
                            )
                            FilterChip(
                                selected = slot.assignedHotendIndex == 1,
                                onClick = { onUpdateAmsSlotHotend(slot.slot1Based, 1) },
                                label = { Text("Right") },
                                modifier = Modifier.heightIn(min = MIN_TOUCH),
                            )
                        }
                    }
                    SlotPressureAdvanceOverrideRow(
                        slot1Based = slot.slot1Based,
                        overrideK = slot.pressureAdvanceOverrideK,
                        onUpdateOverride = onSetSlotPaOverride,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        BuiltInFilaments.ALL.forEach { fil ->
                            FilterChip(
                                selected = slot.filamentPresetId == fil.id,
                                onClick = { onAssignFilamentToSlot(slot.slot1Based, fil.id) },
                                label = { Text(fil.materialFamily) },
                                leadingIcon = {
                                    Box(
                                        modifier =
                                        Modifier
                                            .size(10.dp)
                                            .clip(CircleShape)
                                            .background(com.foldslice.app.ui.theme.parseHexColor(fil.colorHex))
                                            .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
                                    )
                                },
                                modifier = Modifier.heightIn(min = MIN_TOUCH),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SlotPressureAdvanceOverrideRow(slot1Based: Int, overrideK: Double?, onUpdateOverride: (Int, Double?) -> Unit) {
    val focusManager = LocalFocusManager.current
    val formatted = overrideK?.let { String.format(Locale.US, "%.3f", it) }.orEmpty()
    var isFocused by remember { mutableStateOf(false) }
    var draft by remember(slot1Based) { mutableStateOf(formatted) }
    LaunchedEffect(formatted, isFocused) {
        if (!isFocused) {
            draft = formatted
        }
    }

    fun commitDraft() {
        val trimmed = draft.trim()
        if (trimmed.isEmpty()) {
            onUpdateOverride(slot1Based, null)
            return
        }
        val parsed = trimmed.toDoubleOrNull()?.takeIf { it.isFinite() }?.coerceIn(0.0, 0.5)
        if (parsed != null) {
            draft = String.format(Locale.US, "%.3f", parsed)
            onUpdateOverride(slot1Based, parsed)
        } else {
            draft = formatted
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "PA Override (K)",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            placeholder = { Text("Auto") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
            keyboardActions =
            KeyboardActions(
                onDone = {
                    commitDraft()
                    focusManager.clearFocus()
                },
            ),
            modifier =
            Modifier.width(INPUT_WIDTH).onFocusChanged { focusState ->
                if (isFocused && !focusState.isFocused) {
                    commitDraft()
                }
                isFocused = focusState.isFocused
            },
        )
        if (overrideK != null) {
            ResetIconButton("Slot $slot1Based PA override") {
                focusManager.clearFocus()
                onUpdateOverride(slot1Based, null)
            }
        }
    }
}

@Composable
private fun ProfilesAndGcodeAccordion(
    expanded: Boolean,
    state: FoldSliceUiState,
    callbacks: AdvCallbacks,
    onToggle: () -> Unit,
    onRequestImportOrcaJson: () -> Unit,
    onRequestExportOrcaJson: () -> Unit,
    onLoadSavedOrcaProfile: (SavedOrcaProfile) -> Unit,
    onDeleteSavedOrcaProfile: (String) -> Unit,
) {
    val keys = listOf(SettingKey.CUSTOM_START_GCODE, SettingKey.CUSTOM_END_GCODE)
    if (!callbacks.filter.shouldShowSection(keys, "orca bambu profile json gcode")) return

    AccordionCard(AdvancedSection.PROFILES_GCODE.title, expanded, onToggle, keys.count { it in callbacks.filter.modifiedKeys }) {
        if (!callbacks.filter.modifiedOnly) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onRequestImportOrcaJson, modifier = Modifier.weight(1f).heightIn(min = MIN_TOUCH)) {
                    Icon(Icons.Rounded.FileUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Import JSON")
                }
                OutlinedButton(onClick = onRequestExportOrcaJson, modifier = Modifier.weight(1f).heightIn(min = MIN_TOUCH)) {
                    Icon(Icons.Rounded.FileDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Export JSON")
                }
            }
            if (state.savedOrcaProfiles.isNotEmpty()) {
                Text("Saved Custom Profiles", style = MaterialTheme.typography.labelMedium)
                state.savedOrcaProfiles.forEach { profile ->
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(profile.name, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                profile.profileType,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(onClick = { onLoadSavedOrcaProfile(profile) }, modifier = Modifier.heightIn(min = MIN_TOUCH)) {
                            Text("Apply")
                        }
                        IconButton(
                            onClick = { onDeleteSavedOrcaProfile(profile.id) },
                            modifier = Modifier.size(MIN_TOUCH).semantics { contentDescription = "Delete profile ${profile.name}" },
                        ) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = null)
                        }
                    }
                }
            }
        }
        if (callbacks.filter.matches(SettingKey.CUSTOM_START_GCODE, "gcode start")) {
            GcodeEditorField(
                key = SettingKey.CUSTOM_START_GCODE,
                value = state.activeConfig.customStartGcode,
                errorMessage = state.gcodeValidation.startError,
                isModified = SettingKey.CUSTOM_START_GCODE in callbacks.filter.modifiedKeys,
                onValueChange = { text -> callbacks.onUpdateConfig { it.copy(customStartGcode = text) } },
                onReset = { callbacks.onResetSetting(SettingKey.CUSTOM_START_GCODE) },
            )
        }
        if (callbacks.filter.matches(SettingKey.CUSTOM_END_GCODE, "gcode end")) {
            GcodeEditorField(
                key = SettingKey.CUSTOM_END_GCODE,
                value = state.activeConfig.customEndGcode,
                errorMessage = state.gcodeValidation.endError,
                isModified = SettingKey.CUSTOM_END_GCODE in callbacks.filter.modifiedKeys,
                onValueChange = { text -> callbacks.onUpdateConfig { it.copy(customEndGcode = text) } },
                onReset = { callbacks.onResetSetting(SettingKey.CUSTOM_END_GCODE) },
            )
        }
    }
}

@Composable
private fun MaybeDoubleRow(key: SettingKey, value: Double, spec: DoubleSpec, cb: AdvCallbacks, onChange: (Double) -> Unit) {
    if (cb.filter.matches(key)) {
        DoubleStepperRow(key, value, spec, cb, onChange)
    }
}

@Composable
private fun MaybeIntRow(key: SettingKey, value: Int, spec: IntSpec, cb: AdvCallbacks, onChange: (Int) -> Unit) {
    if (cb.filter.matches(key)) {
        IntStepperRow(key, value, spec, cb, onChange = onChange)
    }
}

@Composable
private fun GcodeEditorField(
    key: SettingKey,
    value: String,
    errorMessage: String?,
    isModified: Boolean,
    onValueChange: (String) -> Unit,
    onReset: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            SettingLabel(key.displayName, isModified)
            if (isModified) ResetIconButton(key.displayName, onReset)
        }
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            isError = !errorMessage.isNullOrBlank(),
            supportingText = {
                Text(errorMessage?.takeIf { it.isNotBlank() } ?: "Validated live against printer temp & bounds limits.")
            },
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            minLines = 3,
            maxLines = 6,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun IntStepperRow(
    key: SettingKey,
    value: Int,
    spec: IntSpec,
    cb: AdvCallbacks,
    enabled: Boolean = true,
    helperText: String? = null,
    onChange: (Int) -> Unit,
) {
    val isModified = key in cb.filter.modifiedKeys
    val focusManager = LocalFocusManager.current
    var isFocused by remember { mutableStateOf(false) }
    var draft by remember(key) { mutableStateOf(value.toString()) }
    LaunchedEffect(value, isFocused) {
        if (!isFocused) {
            draft = value.toString()
        }
    }

    fun commitDraft() {
        val parsed = draft.trim().toIntOrNull()
        val resolved = parsed?.coerceIn(spec.min, spec.max) ?: value
        draft = resolved.toString()
        if (resolved != value) {
            onChange(resolved)
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            SettingLabel(key.displayName, isModified)
            if (!helperText.isNullOrBlank()) {
                Text(helperText, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (isModified) {
            ResetIconButton(key.displayName) {
                focusManager.clearFocus()
                cb.onResetSetting(key)
            }
        }
        IconButton(
            onClick = {
                val next = (value - spec.step).coerceIn(spec.min, spec.max)
                draft = next.toString()
                focusManager.clearFocus()
                onChange(next)
            },
            enabled = enabled && value > spec.min,
            modifier = Modifier.size(MIN_TOUCH).semantics { contentDescription = "Decrease ${key.displayName}" },
        ) { Icon(Icons.Rounded.Remove, contentDescription = null) }
        OutlinedTextField(
            value = draft,
            onValueChange = { text -> draft = text },
            enabled = enabled,
            singleLine = true,
            suffix = if (spec.unit.isNotEmpty()) ({ Text(spec.unit) }) else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            keyboardActions =
            KeyboardActions(
                onDone = {
                    commitDraft()
                    focusManager.clearFocus()
                },
            ),
            modifier =
            Modifier.width(INPUT_WIDTH).onFocusChanged { focusState ->
                if (isFocused && !focusState.isFocused) {
                    commitDraft()
                }
                isFocused = focusState.isFocused
            },
        )
        IconButton(
            onClick = {
                val next = (value + spec.step).coerceIn(spec.min, spec.max)
                draft = next.toString()
                focusManager.clearFocus()
                onChange(next)
            },
            enabled = enabled && value < spec.max,
            modifier = Modifier.size(MIN_TOUCH).semantics { contentDescription = "Increase ${key.displayName}" },
        ) { Icon(Icons.Rounded.Add, contentDescription = null) }
    }
}

@Composable
private fun DoubleStepperRow(key: SettingKey, value: Double, spec: DoubleSpec, cb: AdvCallbacks, onChange: (Double) -> Unit) {
    val isModified = key in cb.filter.modifiedKeys
    val focusManager = LocalFocusManager.current
    fun formatValue(v: Double): String = String.format(Locale.US, "%.${spec.decimals}f", v)
    val formatted = formatValue(value)
    var isFocused by remember { mutableStateOf(false) }
    var draft by remember(key) { mutableStateOf(formatted) }
    LaunchedEffect(formatted, isFocused) {
        if (!isFocused) {
            draft = formatted
        }
    }

    fun commitDraft() {
        val parsed = draft.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
        val resolved = parsed?.coerceIn(spec.min, spec.max) ?: value
        draft = formatValue(resolved)
        if (kotlin.math.abs(resolved - value) > FLOAT_EPSILON) {
            onChange(resolved)
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(modifier = Modifier.weight(1f)) { SettingLabel(key.displayName, isModified) }
        if (isModified) {
            ResetIconButton(key.displayName) {
                focusManager.clearFocus()
                cb.onResetSetting(key)
            }
        }
        IconButton(
            onClick = {
                val next = (value - spec.step).coerceIn(spec.min, spec.max)
                draft = formatValue(next)
                focusManager.clearFocus()
                onChange(next)
            },
            enabled = value > spec.min + FLOAT_EPSILON,
            modifier = Modifier.size(MIN_TOUCH).semantics { contentDescription = "Decrease ${key.displayName}" },
        ) { Icon(Icons.Rounded.Remove, contentDescription = null) }
        OutlinedTextField(
            value = draft,
            onValueChange = { text -> draft = text },
            singleLine = true,
            suffix = if (spec.unit.isNotEmpty()) ({ Text(spec.unit, style = MaterialTheme.typography.labelSmall) }) else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
            keyboardActions =
            KeyboardActions(
                onDone = {
                    commitDraft()
                    focusManager.clearFocus()
                },
            ),
            modifier =
            Modifier.width(INPUT_WIDTH).onFocusChanged { focusState ->
                if (isFocused && !focusState.isFocused) {
                    commitDraft()
                }
                isFocused = focusState.isFocused
            },
        )
        IconButton(
            onClick = {
                val next = (value + spec.step).coerceIn(spec.min, spec.max)
                draft = formatValue(next)
                focusManager.clearFocus()
                onChange(next)
            },
            enabled = value < spec.max - FLOAT_EPSILON,
            modifier = Modifier.size(MIN_TOUCH).semantics { contentDescription = "Increase ${key.displayName}" },
        ) { Icon(Icons.Rounded.Add, contentDescription = null) }
    }
}

@Composable
private fun SwitchSettingRow(key: SettingKey, checked: Boolean, cb: AdvCallbacks, onCheckedChange: (Boolean) -> Unit) {
    val isModified = key in cb.filter.modifiedKeys
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = MIN_TOUCH),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(modifier = Modifier.weight(1f)) { SettingLabel(key.displayName, isModified) }
        if (isModified) ResetIconButton(key.displayName) { cb.onResetSetting(key) }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> EnumChipsRow(
    key: SettingKey,
    entries: List<T>,
    selected: T,
    labelOf: (T) -> String,
    cb: AdvCallbacks,
    onSelect: (T) -> Unit,
) {
    val isModified = key in cb.filter.modifiedKeys
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            SettingLabel(key.displayName, isModified)
            if (isModified) ResetIconButton(key.displayName) { cb.onResetSetting(key) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            entries.forEach { entry ->
                FilterChip(
                    selected = entry == selected,
                    onClick = { onSelect(entry) },
                    label = { Text(labelOf(entry)) },
                    modifier = Modifier.heightIn(min = MIN_TOUCH),
                )
            }
        }
    }
}

@Composable
private fun SettingLabel(label: String, isModified: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (isModified) {
            Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
        }
        Text(label, style = MaterialTheme.typography.bodySmall, fontWeight = if (isModified) FontWeight.SemiBold else FontWeight.Normal)
    }
}

@Composable
private fun ResetIconButton(label: String, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.size(MIN_TOUCH).semantics { contentDescription = "Reset $label to preset" },
    ) {
        Icon(Icons.Rounded.RestartAlt, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
    }
}
