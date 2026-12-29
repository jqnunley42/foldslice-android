package com.foldslice.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddBox
import androidx.compose.material.icons.rounded.BrightnessMedium
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.NightlightRound
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.Whatshot
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.foldslice.app.data.AppThemeMode
import com.foldslice.app.ui.theme.ToolpathColors
import com.foldslice.app.viewmodel.BuildPlateTab
import com.foldslice.app.viewmodel.FoldSliceUiState
import com.foldslice.app.widget.WidgetFormatters
import com.foldslice.bambulan.model.BambuHmsAlert
import com.foldslice.bambulan.model.HmsSeverity
import com.foldslice.slicercore.model.PrintSummary
import com.foldslice.slicercore.model.SlicerWarning
import com.foldslice.slicercore.model.SlicerWarningCode
import com.foldslice.viewport3d.gl.ToolpathColorMode
import java.util.Locale

private const val HUD_ALPHA = 0.90f
private val HUD_CORNER = 16.dp
private val MIN_TOUCH_TARGET = 48.dp
private val NARROW_COVER_BREAKPOINT = 420.dp
private val THERMAL_BAR_HEIGHT = 8.dp
private val THERMAL_BAR_WIDTH = 64.dp

private val ThermalBlue = Color(0xFF2196F3)
private val ThermalCyan = Color(0xFF00BCD4)
private val ThermalGreen = Color(0xFF4CAF50)
private val ThermalAmber = Color(0xFFFFC107)
private val ThermalRed = Color(0xFFF44336)

data class HudOverflowActions(
    val onOpenCadStudio: () -> Unit = {},
    val onOpenCalibration: () -> Unit = {},
    val onExportProject3mf: () -> Unit = {},
    val onImportProject3mf: () -> Unit = {},
)

@Composable
fun ViewportTopHudBar(
    state: FoldSliceUiState,
    onOpenImportPicker: () -> Unit,
    onToggleOverhangHeatTint: () -> Unit,
    onResetCamera: () -> Unit,
    onOpenPrinterDialog: () -> Unit,
    onSelectThemeMode: (AppThemeMode) -> Unit,
    modifier: Modifier = Modifier,
    overflowActions: HudOverflowActions = HudOverflowActions(),
) {
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val isNarrowCover = maxWidth < NARROW_COVER_BREAKPOINT
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PrinterStatusBadgePill(
                state = state,
                onClick = onOpenPrinterDialog,
                modifier = Modifier.weight(1f),
            )

            HudIconAction(
                onClick = onOpenImportPicker,
                contentDescription = "Import or load demo model",
                containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = HUD_ALPHA),
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ) {
                Icon(Icons.Rounded.AddBox, contentDescription = null)
            }

            if (!isNarrowCover) {
                HudIconAction(
                    onClick = onToggleOverhangHeatTint,
                    contentDescription = "Toggle overhang heat-tint",
                    containerColor =
                    if (state.showOverhangHeatTint) {
                        MaterialTheme.colorScheme.tertiaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = HUD_ALPHA)
                    },
                    contentColor =
                    if (state.showOverhangHeatTint) {
                        MaterialTheme.colorScheme.onTertiaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                ) {
                    Icon(Icons.Rounded.Whatshot, contentDescription = null)
                }

                HudIconAction(
                    onClick = onResetCamera,
                    contentDescription = "Reset 3D camera",
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = HUD_ALPHA),
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ) {
                    Icon(Icons.Rounded.CenterFocusStrong, contentDescription = null)
                }
            }

            HudIconAction(
                onClick = onOpenPrinterDialog,
                contentDescription = "Printer LAN settings",
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = HUD_ALPHA),
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                Icon(Icons.Rounded.Print, contentDescription = null)
            }

            if (!isNarrowCover) {
                ThemeModeMenuButton(
                    activeMode = state.themeMode,
                    onSelectThemeMode = onSelectThemeMode,
                )
            }

            HudOverflowMenuButton(
                includeCoverItems = isNarrowCover,
                showOverhangHeatTint = state.showOverhangHeatTint,
                activeThemeMode = state.themeMode,
                onToggleOverhangHeatTint = onToggleOverhangHeatTint,
                onResetCamera = onResetCamera,
                onSelectThemeMode = onSelectThemeMode,
                overflowActions = overflowActions,
            )
        }
    }
}

@Composable
private fun HudOverflowMenuButton(
    includeCoverItems: Boolean,
    showOverhangHeatTint: Boolean,
    activeThemeMode: AppThemeMode,
    onToggleOverhangHeatTint: () -> Unit,
    onResetCamera: () -> Unit,
    onSelectThemeMode: (AppThemeMode) -> Unit,
    overflowActions: HudOverflowActions,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        HudIconAction(
            onClick = { expanded = true },
            contentDescription = "More viewport tools and project actions",
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = HUD_ALPHA),
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Icon(Icons.Rounded.MoreVert, contentDescription = null)
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            if (includeCoverItems) {
                DropdownMenuItem(
                    text = { Text(if (showOverhangHeatTint) "Overhang Heat-Tint (On)" else "Overhang Heat-Tint") },
                    leadingIcon = { Icon(Icons.Rounded.Whatshot, contentDescription = null) },
                    onClick = {
                        expanded = false
                        onToggleOverhangHeatTint()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Reset Camera") },
                    leadingIcon = { Icon(Icons.Rounded.CenterFocusStrong, contentDescription = null) },
                    onClick = {
                        expanded = false
                        onResetCamera()
                    },
                )
                HorizontalDivider()
            }
            DropdownMenuItem(
                text = { Text("CAD Script Studio") },
                leadingIcon = { Icon(Icons.Rounded.Code, contentDescription = null) },
                onClick = {
                    expanded = false
                    overflowActions.onOpenCadStudio()
                },
            )
            DropdownMenuItem(
                text = { Text("Calibration Generator") },
                leadingIcon = { Icon(Icons.Rounded.Tune, contentDescription = null) },
                onClick = {
                    expanded = false
                    overflowActions.onOpenCalibration()
                },
            )
            DropdownMenuItem(
                text = { Text("Save Project .3mf") },
                leadingIcon = { Icon(Icons.Rounded.Save, contentDescription = null) },
                onClick = {
                    expanded = false
                    overflowActions.onExportProject3mf()
                },
            )
            DropdownMenuItem(
                text = { Text("Open Project .3mf") },
                leadingIcon = { Icon(Icons.Rounded.FolderOpen, contentDescription = null) },
                onClick = {
                    expanded = false
                    overflowActions.onImportProject3mf()
                },
            )
            if (includeCoverItems) {
                HorizontalDivider()
                AppThemeMode.entries.forEach { mode ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = mode.displayName,
                                fontWeight = if (mode == activeThemeMode) FontWeight.Bold else FontWeight.Normal,
                            )
                        },
                        leadingIcon = {
                            if (mode == activeThemeMode) {
                                Icon(Icons.Rounded.Check, contentDescription = null)
                            } else {
                                Spacer(modifier = Modifier.size(20.dp))
                            }
                        },
                        onClick = {
                            expanded = false
                            onSelectThemeMode(mode)
                        },
                    )
                }
            }
        }
    }
}

@Composable
fun PlateSwitcherBar(
    plates: List<BuildPlateTab>,
    activePlateIndex: Int,
    onSelectPlate: (Int) -> Unit,
    onAddPlate: () -> Unit,
    onDeletePlate: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(HUD_CORNER),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = HUD_ALPHA),
        tonalElevation = 2.dp,
    ) {
        Row(
            modifier =
            Modifier
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            plates.forEachIndexed { index, plate ->
                val countSuffix = if (plate.objects.isNotEmpty()) " (${plate.objects.size})" else ""
                FilterChip(
                    selected = index == activePlateIndex,
                    onClick = { onSelectPlate(index) },
                    label = { Text("${plate.name}$countSuffix", maxLines = 1) },
                    modifier = Modifier.heightIn(min = MIN_TOUCH_TARGET),
                )
            }
            IconButton(
                onClick = onAddPlate,
                modifier =
                Modifier
                    .size(MIN_TOUCH_TARGET)
                    .semantics { contentDescription = "Add build plate" },
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null)
            }
            if (plates.size > 1) {
                IconButton(
                    onClick = { onDeletePlate(activePlateIndex) },
                    modifier =
                    Modifier
                        .size(MIN_TOUCH_TARGET)
                        .semantics { contentDescription = "Delete active build plate" },
                ) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
fun SlicerWarningsBanner(warnings: List<SlicerWarning>, modifier: Modifier = Modifier) {
    if (warnings.isEmpty()) return
    val hasCritical = warnings.any { it.code == SlicerWarningCode.HARDENED_NOZZLE_REQUIRED }
    val bgColor =
        if (hasCritical) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.tertiaryContainer
        }
    val fgColor =
        if (hasCritical) {
            MaterialTheme.colorScheme.onErrorContainer
        } else {
            MaterialTheme.colorScheme.onTertiaryContainer
        }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = bgColor,
        tonalElevation = 2.dp,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            warnings.forEach { warning ->
                Row(
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Warning,
                        contentDescription = null,
                        tint = fgColor,
                        modifier = Modifier.size(16.dp).padding(top = 2.dp),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(
                            text = warningLabelFor(warning.code),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = fgColor,
                        )
                        Text(
                            text = warning.message,
                            style = MaterialTheme.typography.labelSmall,
                            color = fgColor,
                        )
                    }
                }
            }
        }
    }
}

private fun warningLabelFor(code: SlicerWarningCode): String = when (code) {
    SlicerWarningCode.HARDENED_NOZZLE_REQUIRED -> "Hardened Nozzle Required"
    SlicerWarningCode.PRIME_TOWER_OMITTED_COLLISION -> "Prime Tower Omitted"
    SlicerWarningCode.AMS_SLOT_MISMATCH -> "AMS Slot Mismatch"
}

@Composable
fun HmsAlertsBanner(alerts: List<BambuHmsAlert>, onInspectAlerts: () -> Unit, modifier: Modifier = Modifier) {
    val top = alerts.firstOrNull() ?: return
    val (bgColor, fgColor) = hmsColorsForSeverity(top.severity)
    val extraCount = (alerts.size - 1).coerceAtLeast(0)
    Surface(
        onClick = onInspectAlerts,
        modifier = modifier.fillMaxWidth().heightIn(min = MIN_TOUCH_TARGET),
        shape = RoundedCornerShape(12.dp),
        color = bgColor,
        tonalElevation = 2.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Rounded.Warning, contentDescription = null, tint = fgColor, modifier = Modifier.size(18.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                val extraSuffix = if (extraCount > 0) " • +$extraCount more" else ""
                Text(
                    text = "${top.severity.name}: ${top.title}$extraSuffix",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = fgColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (top.actionHint.isNotBlank()) {
                    Text(
                        text = top.actionHint,
                        style = MaterialTheme.typography.labelSmall,
                        color = fgColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
internal fun hmsColorsForSeverity(severity: HmsSeverity): Pair<Color, Color> = when (severity) {
    HmsSeverity.FATAL, HmsSeverity.SERIOUS ->
        MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
    HmsSeverity.WARNING ->
        MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
    HmsSeverity.INFO ->
        MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
}

@Composable
private fun PrinterStatusBadgePill(state: FoldSliceUiState, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(HUD_CORNER),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = HUD_ALPHA),
        tonalElevation = 3.dp,
        modifier = modifier.heightIn(min = MIN_TOUCH_TARGET),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val shortPrinter =
                state.activePrinter.displayName
                    .removePrefix("Bambu Lab ")
                    .trim()
            val statusColor =
                if (state.savedPrinterProfile != null) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.outline
                }
            Box(
                modifier =
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(statusColor),
            )
            Column(modifier = Modifier.weight(1f, fill = false)) {
                Text(
                    text = "$shortPrinter • ${WidgetFormatters.formatNozzleMm(state.activeConfig.nozzleDiameterMm)}",
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val modelLabel =
                    when (state.objects.size) {
                        0 -> "Empty plate"
                        1 -> "1 model"
                        else -> "${state.objects.size} models"
                    }
                val sliceLabel =
                    when {
                        state.isSlicing -> "Slicing ${(state.sliceProgressFraction * 100).toInt()}%"
                        state.slicedPlate != null -> "${state.layerCount} layers"
                        else -> "Ready"
                    }
                Text(
                    text = "$modelLabel • $sliceLabel",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ThemeModeMenuButton(activeMode: AppThemeMode, onSelectThemeMode: (AppThemeMode) -> Unit) {
    var showThemeMenu by remember { mutableStateOf(false) }
    Box {
        HudIconAction(
            onClick = { showThemeMenu = true },
            contentDescription = "Appearance and AMOLED mode",
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = HUD_ALPHA),
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            val icon =
                when (activeMode) {
                    AppThemeMode.SYSTEM -> Icons.Rounded.BrightnessMedium
                    AppThemeMode.LIGHT -> Icons.Rounded.LightMode
                    AppThemeMode.DARK -> Icons.Rounded.DarkMode
                    AppThemeMode.AMOLED_PURE_BLACK -> Icons.Rounded.NightlightRound
                }
            Icon(icon, contentDescription = null)
        }
        DropdownMenu(
            expanded = showThemeMenu,
            onDismissRequest = { showThemeMenu = false },
        ) {
            AppThemeMode.entries.forEach { mode ->
                DropdownMenuItem(
                    text = {
                        Text(
                            text = mode.displayName,
                            fontWeight = if (mode == activeMode) FontWeight.Bold else FontWeight.Normal,
                        )
                    },
                    onClick = {
                        onSelectThemeMode(mode)
                        showThemeMenu = false
                    },
                )
            }
        }
    }
}

@Composable
private fun HudIconAction(
    onClick: () -> Unit,
    contentDescription: String,
    containerColor: Color,
    contentColor: Color,
    content: @Composable () -> Unit,
) {
    IconButton(
        onClick = onClick,
        colors =
        IconButtonDefaults.iconButtonColors(
            containerColor = containerColor,
            contentColor = contentColor,
        ),
        modifier =
        Modifier
            .size(MIN_TOUCH_TARGET)
            .semantics { this.contentDescription = contentDescription },
    ) {
        Box(contentAlignment = Alignment.Center) {
            content()
        }
    }
}

@Composable
fun LayFlatPickBanner(onCancel: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(HUD_CORNER),
        color = MaterialTheme.colorScheme.tertiaryContainer,
        tonalElevation = 4.dp,
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Tap any face on the model to lay it flat on Z = 0",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.weight(1f, fill = false),
            )
            TextButton(
                onClick = onCancel,
                modifier = Modifier.heightIn(min = MIN_TOUCH_TARGET),
            ) {
                Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Cancel")
            }
        }
    }
}

@Composable
fun PrintSummaryHudCard(summary: PrintSummary, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(HUD_CORNER),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = HUD_ALPHA),
        tonalElevation = 3.dp,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val duration = WidgetFormatters.formatEstimatedDuration(summary.estimatedTimeSeconds)
            val grams = WidgetFormatters.formatGrams(summary.totalFilamentGrams)
            val meters = String.format(Locale.US, "%.2f m", summary.totalFilamentMeters)
            val cost = WidgetFormatters.formatCostUsd(summary.totalCostUsd)
            Text(
                text = "$duration • $grams ($meters) • $cost",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
            )
            val chamberLabel = if (summary.peakChamberTempC > 0) " • C ${summary.peakChamberTempC}°C" else ""
            Text(
                text = "Peak N ${summary.peakNozzleTempC}°C • B ${summary.peakBedTempC}°C$chamberLabel",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun ToolpathLegendStrip(
    showTravelMoves: Boolean,
    onToggleTravelMoves: () -> Unit,
    colorMode: ToolpathColorMode,
    onSelectColorMode: (ToolpathColorMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(HUD_CORNER),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = HUD_ALPHA),
        tonalElevation = 2.dp,
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)) {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ToolpathColorMode.entries.forEach { mode ->
                    FilterChip(
                        selected = colorMode == mode,
                        onClick = { onSelectColorMode(mode) },
                        label = { Text(mode.displayName) },
                        modifier = Modifier.heightIn(min = MIN_TOUCH_TARGET),
                    )
                }
                FilterChip(
                    selected = showTravelMoves,
                    onClick = onToggleTravelMoves,
                    label = { Text("Travel") },
                    leadingIcon = {
                        Box(
                            modifier =
                            Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(ToolpathColors.Travel),
                        )
                    },
                    modifier = Modifier.heightIn(min = MIN_TOUCH_TARGET),
                )
            }
            Row(
                modifier =
                Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (colorMode == ToolpathColorMode.FEATURE_TYPE) {
                    LegendSwatch(label = "Outer Wall", color = ToolpathColors.OuterWall)
                    LegendSwatch(label = "Inner Wall", color = ToolpathColors.InnerWall)
                    LegendSwatch(label = "Top/Bottom", color = ToolpathColors.TopBottomSkin)
                    LegendSwatch(label = "Sparse Infill", color = ToolpathColors.SparseInfill)
                    LegendSwatch(label = "Support", color = ToolpathColors.Support)
                    LegendSwatch(label = "Skirt/Brim", color = ToolpathColors.SkirtBrim)
                    LegendSwatch(label = "Prime Tower", color = ToolpathColors.PrimeTower)
                } else {
                    val lowLabel = if (colorMode == ToolpathColorMode.SPEED_MM_PER_S) "Slow" else "Low flow"
                    val highLabel = if (colorMode == ToolpathColorMode.SPEED_MM_PER_S) "Fast" else "High flow"
                    Text(text = lowLabel, style = MaterialTheme.typography.labelSmall)
                    Box(
                        modifier =
                        Modifier
                            .width(THERMAL_BAR_WIDTH)
                            .height(THERMAL_BAR_HEIGHT)
                            .clip(CircleShape)
                            .background(
                                Brush.horizontalGradient(
                                    listOf(ThermalBlue, ThermalCyan, ThermalGreen, ThermalAmber, ThermalRed),
                                ),
                            ),
                    )
                    Text(text = highLabel, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

@Composable
private fun LegendSwatch(label: String, color: Color) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier =
            Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(color),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
    }
}

@Composable
fun EmptyPlateOverlayPrompt(onOpenImportPicker: () -> Unit, onLoadCalibrationCube: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
        tonalElevation = 4.dp,
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "Load a 3D model to begin",
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = "Import .stl, .obj, or .3mf — or test with a built-in mesh.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(
                    onClick = onOpenImportPicker,
                    label = { Text("Import File") },
                    modifier = Modifier.heightIn(min = MIN_TOUCH_TARGET),
                )
                AssistChip(
                    onClick = onLoadCalibrationCube,
                    label = { Text("20mm Cube") },
                    modifier = Modifier.heightIn(min = MIN_TOUCH_TARGET),
                )
            }
        }
    }
}
