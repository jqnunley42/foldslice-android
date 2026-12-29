package com.foldslice.app.ui.components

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.foldslice.app.ui.theme.parseHexColor
import com.foldslice.app.viewmodel.FoldSliceUiState
import com.foldslice.slicercore.model.AdhesionType
import com.foldslice.slicercore.model.BuiltInFilaments
import com.foldslice.slicercore.model.BuiltInPrinters
import com.foldslice.slicercore.model.HotendMode
import com.foldslice.slicercore.model.InfillPattern
import com.foldslice.slicercore.model.PlateType
import com.foldslice.slicercore.model.SeamPosition
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.StrengthPreset
import com.foldslice.slicercore.model.SupportMode
import java.util.Locale
import kotlin.math.roundToInt

private val MIN_TOUCH = 48.dp
private const val INFILL_STEPS = 19

@Composable
fun SimpleSettingsPane(
    state: FoldSliceUiState,
    onSelectPrinter: (String) -> Unit,
    onSelectNozzle: (Double) -> Unit,
    onSelectHotendMode: (HotendMode) -> Unit,
    onSelectAmsSlot: (Int) -> Unit,
    onAssignFilamentToSlot: (slot1Based: Int, filamentId: String) -> Unit,
    onSelectStrengthPreset: (StrengthPreset) -> Unit,
    onSelectPlateType: (PlateType) -> Unit,
    onUpdateConfig: ((SlicerConfig) -> SlicerConfig) -> Unit,
    modifier: Modifier = Modifier,
    onSetNozzleIsHardened: (Boolean) -> Unit = {},
    onSyncAmsFromPrinter: () -> Unit = {},
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (state.preSliceWarnings.isNotEmpty()) {
            SlicerWarningsBanner(warnings = state.preSliceWarnings)
        }

        PrinterAndNozzleCard(
            state = state,
            onSelectPrinter = onSelectPrinter,
            onSelectNozzle = onSelectNozzle,
            onSetNozzleIsHardened = onSetNozzleIsHardened,
            onSelectHotendMode = onSelectHotendMode,
        )

        FilamentAmsCard(
            state = state,
            onSelectAmsSlot = onSelectAmsSlot,
            onAssignFilamentToSlot = onAssignFilamentToSlot,
            onSyncAmsFromPrinter = onSyncAmsFromPrinter,
        )

        QualityLayerCard(
            state = state,
            onUpdateConfig = onUpdateConfig,
        )

        StrengthCard(
            state = state,
            onSelectStrengthPreset = onSelectStrengthPreset,
        )

        InfillCard(
            state = state,
            onUpdateConfig = onUpdateConfig,
        )

        SupportsCard(
            state = state,
            onUpdateConfig = onUpdateConfig,
        )

        AdhesionAndPlateCard(
            state = state,
            onSelectPlateType = onSelectPlateType,
            onUpdateConfig = onUpdateConfig,
        )
    }
}

@Composable
private fun SectionCard(title: String, subtitle: String? = null, content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            content()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PrinterAndNozzleCard(
    state: FoldSliceUiState,
    onSelectPrinter: (String) -> Unit,
    onSelectNozzle: (Double) -> Unit,
    onSetNozzleIsHardened: (Boolean) -> Unit,
    onSelectHotendMode: (HotendMode) -> Unit,
) {
    val activePrinter = state.activePrinter
    val capabilities =
        buildString {
            append("${activePrinter.printableWidthMm.toInt()}×${activePrinter.printableDepthMm.toInt()}×")
            append("${activePrinter.printableHeightMm.toInt()} mm")
            if (activePrinter.isDualNozzle) {
                append(" • Dual (${activePrinter.dualOverlapWidthMm.toInt()} mm overlap)")
            }
            if (activePrinter.supportsVortek) {
                append(" • Vortek")
            }
            if (activePrinter.hasActiveChamber) {
                append(" • ${activePrinter.maxChamberTempC}°C Chamber")
            }
        }

    SectionCard(title = "1. Printer & Nozzle", subtitle = capabilities) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            BuiltInPrinters.ALL.forEach { printer ->
                val shortLabel = printer.displayName.removePrefix("Bambu Lab ").trim()
                val label = if (printer.id == BuiltInPrinters.H2C.id) "H2C ★" else shortLabel
                FilterChip(
                    selected = printer.id == activePrinter.id,
                    onClick = { onSelectPrinter(printer.id) },
                    label = { Text(label) },
                    modifier = Modifier.heightIn(min = MIN_TOUCH),
                )
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            activePrinter.supportedNozzlesMm.forEach { nozzle ->
                FilterChip(
                    selected = state.activeConfig.nozzleDiameterMm == nozzle,
                    onClick = { onSelectNozzle(nozzle) },
                    label = { Text(String.format(Locale.US, "%.1f mm", nozzle)) },
                    modifier = Modifier.heightIn(min = MIN_TOUCH),
                )
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FilterChip(
                selected = state.activeConfig.nozzleIsHardened,
                onClick = { onSetNozzleIsHardened(true) },
                label = { Text("Hardened Steel") },
                modifier = Modifier.heightIn(min = MIN_TOUCH),
            )
            FilterChip(
                selected = !state.activeConfig.nozzleIsHardened,
                onClick = { onSetNozzleIsHardened(false) },
                label = { Text("Stainless") },
                modifier = Modifier.heightIn(min = MIN_TOUCH),
            )
        }

        if (activePrinter.isDualNozzle) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                listOf(HotendMode.LEFT, HotendMode.RIGHT, HotendMode.DUAL).forEach { mode ->
                    FilterChip(
                        selected = state.activeConfig.hotendMode == mode,
                        onClick = { onSelectHotendMode(mode) },
                        label = { Text(mode.displayName) },
                        modifier = Modifier.heightIn(min = MIN_TOUCH),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilamentAmsCard(
    state: FoldSliceUiState,
    onSelectAmsSlot: (Int) -> Unit,
    onAssignFilamentToSlot: (Int, String) -> Unit,
    onSyncAmsFromPrinter: () -> Unit,
) {
    val activeSlot = state.activeConfig.activeAmsSlot1Based
    val activeFilament = state.activeFilament
    val hasTelemetryTrays = !state.lastTelemetry?.amsTrays.isNullOrEmpty()

    SectionCard(
        title = "2. Filament & AMS Slots",
        subtitle = "Slot $activeSlot • ${activeFilament.displayName}",
    ) {
        if (hasTelemetryTrays) {
            OutlinedButton(
                onClick = onSyncAmsFromPrinter,
                modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = MIN_TOUCH),
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Sync AMS from Printer")
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            state.activeConfig.amsSlots.forEach { slot ->
                val isSelected = slot.slot1Based == activeSlot
                val filament = slot.resolvedFilament()
                val swatchColor = parseHexColor(slot.resolvedColorHex())
                Column(
                    modifier =
                    Modifier
                        .weight(1f)
                        .heightIn(min = MIN_TOUCH)
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            if (isSelected) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                        ).border(
                            width = if (isSelected) 2.dp else 1.dp,
                            color =
                            if (isSelected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outlineVariant
                            },
                            shape = RoundedCornerShape(12.dp),
                        ).clickable { onSelectAmsSlot(slot.slot1Based) }
                        .padding(vertical = 8.dp, horizontal = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(
                        modifier =
                        Modifier
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(swatchColor)
                            .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
                    )
                    Text(
                        text = "A${slot.slot1Based}",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = filament.materialFamily,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                    )
                }
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            BuiltInFilaments.ALL.forEach { filament ->
                FilterChip(
                    selected = filament.id == activeFilament.id,
                    onClick = { onAssignFilamentToSlot(activeSlot, filament.id) },
                    label = { Text(filament.materialFamily) },
                    leadingIcon = {
                        Box(
                            modifier =
                            Modifier
                                .size(12.dp)
                                .clip(CircleShape)
                                .background(parseHexColor(filament.colorHex))
                                .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
                        )
                    },
                    modifier = Modifier.heightIn(min = MIN_TOUCH),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QualityLayerCard(state: FoldSliceUiState, onUpdateConfig: ((SlicerConfig) -> SlicerConfig) -> Unit) {
    val heights = state.supportedLayerHeightsMm
    val seamSubtitle =
        if (state.activeConfig.seamPosition == SeamPosition.SCARF) {
            "Scaled for ${String.format(Locale.US, "%.1f mm", state.activeConfig.nozzleDiameterMm)} nozzle • Scarf joint softens Z-seam"
        } else {
            "Scaled for ${String.format(Locale.US, "%.1f mm", state.activeConfig.nozzleDiameterMm)} nozzle"
        }
    SectionCard(
        title = "3. Quality / Layer Height",
        subtitle = seamSubtitle,
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            heights.forEach { height ->
                FilterChip(
                    selected = kotlin.math.abs(state.activeConfig.layerHeightMm - height) < 1e-4,
                    onClick = { onUpdateConfig { it.copy(layerHeightMm = height) } },
                    label = { Text(String.format(Locale.US, "%.2f mm", height)) },
                    modifier = Modifier.heightIn(min = MIN_TOUCH),
                )
            }
        }
        Text(
            text = "Seam",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SeamPosition.entries.forEach { seam ->
                FilterChip(
                    selected = state.activeConfig.seamPosition == seam,
                    onClick = { onUpdateConfig { it.copy(seamPosition = seam) } },
                    label = { Text(seam.displayName) },
                    modifier = Modifier.heightIn(min = MIN_TOUCH),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StrengthCard(state: FoldSliceUiState, onSelectStrengthPreset: (StrengthPreset) -> Unit) {
    val cfg = state.activeConfig
    SectionCard(
        title = "4. Strength",
        subtitle = "${cfg.wallLoops} walls • ${cfg.topShellLayers}T/${cfg.bottomShellLayers}B shells",
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            StrengthPreset.entries.forEach { preset ->
                FilterChip(
                    selected = state.activeConfig.strengthPreset == preset,
                    onClick = { onSelectStrengthPreset(preset) },
                    label = { Text(preset.displayName) },
                    modifier = Modifier.heightIn(min = MIN_TOUCH),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InfillCard(state: FoldSliceUiState, onUpdateConfig: ((SlicerConfig) -> SlicerConfig) -> Unit) {
    val cfg = state.activeConfig
    SectionCard(
        title = "5. Infill Density & Pattern",
        subtitle = "${cfg.infillDensityPercent}% ${cfg.infillPattern.displayName}",
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Infill Density", style = MaterialTheme.typography.labelMedium)
                Text(
                    text = "${state.activeConfig.infillDensityPercent}%",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                )
            }
            Slider(
                value = state.activeConfig.infillDensityPercent.toFloat(),
                onValueChange = { value ->
                    val stepped = (value / 5f).roundToInt() * 5
                    onUpdateConfig { it.copy(infillDensityPercent = stepped.coerceIn(0, 100)) }
                },
                valueRange = 0f..100f,
                steps = INFILL_STEPS,
            )
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            InfillPattern.entries.forEach { pattern ->
                FilterChip(
                    selected = state.activeConfig.infillPattern == pattern,
                    onClick = { onUpdateConfig { it.copy(infillPattern = pattern) } },
                    label = { Text(pattern.displayName) },
                    modifier = Modifier.heightIn(min = MIN_TOUCH),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SupportsCard(state: FoldSliceUiState, onUpdateConfig: ((SlicerConfig) -> SlicerConfig) -> Unit) {
    SectionCard(title = "6. Supports") {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SupportMode.entries.forEach { mode ->
                val label = if (mode == SupportMode.TREE) "Tree-Style" else mode.displayName
                FilterChip(
                    selected = state.activeConfig.supportMode == mode,
                    onClick = { onUpdateConfig { it.copy(supportMode = mode) } },
                    label = { Text(label) },
                    modifier = Modifier.heightIn(min = MIN_TOUCH),
                )
            }
        }
        Row(
            modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = MIN_TOUCH),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Build Plate Only",
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(modifier = Modifier.width(8.dp))
            Switch(
                checked = state.activeConfig.supportBuildPlateOnly,
                onCheckedChange = { checked ->
                    onUpdateConfig { it.copy(supportBuildPlateOnly = checked) }
                },
                enabled = state.activeConfig.supportMode != SupportMode.OFF,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AdhesionAndPlateCard(
    state: FoldSliceUiState,
    onSelectPlateType: (PlateType) -> Unit,
    onUpdateConfig: ((SlicerConfig) -> SlicerConfig) -> Unit,
) {
    SectionCard(title = "7. Bed Adhesion & Plate Type") {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AdhesionType.entries.forEach { type ->
                FilterChip(
                    selected = state.activeConfig.adhesionType == type,
                    onClick = { onUpdateConfig { it.copy(adhesionType = type) } },
                    label = { Text(type.displayName) },
                    modifier = Modifier.heightIn(min = MIN_TOUCH),
                )
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PlateType.entries.forEach { plate ->
                FilterChip(
                    selected = state.activeConfig.plateType == plate,
                    onClick = { onSelectPlateType(plate) },
                    label = { Text(plate.displayName.removeSuffix(" Plate")) },
                    modifier = Modifier.heightIn(min = MIN_TOUCH),
                )
            }
        }
    }
}
