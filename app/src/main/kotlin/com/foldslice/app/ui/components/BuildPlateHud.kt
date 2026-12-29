package com.foldslice.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddBox
import androidx.compose.material.icons.rounded.BrightnessMedium
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.NightlightRound
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Whatshot
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.foldslice.app.data.AppThemeMode
import com.foldslice.app.ui.theme.ToolpathColors
import com.foldslice.app.viewmodel.FoldSliceUiState
import com.foldslice.app.widget.WidgetFormatters
import com.foldslice.slicercore.model.PrintSummary
import java.util.Locale

private const val HUD_ALPHA = 0.88f
private val HUD_CORNER = 16.dp
private val MIN_TOUCH_TARGET = 48.dp

@Composable
fun ViewportTopHudBar(
    state: FoldSliceUiState,
    onOpenImportPicker: () -> Unit,
    onToggleOverhangHeatTint: () -> Unit,
    onResetCamera: () -> Unit,
    onOpenPrinterDialog: () -> Unit,
    onSelectThemeMode: (AppThemeMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PrinterStatusBadgePill(
            state = state,
            onClick = onOpenPrinterDialog,
            modifier = Modifier.weight(1f, fill = false),
        )

        Spacer(modifier = Modifier.weight(1f))

        HudIconAction(
            onClick = onOpenImportPicker,
            contentDescription = "Import or load demo model",
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = HUD_ALPHA),
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ) {
            Icon(Icons.Rounded.AddBox, contentDescription = null)
        }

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

        HudIconAction(
            onClick = onOpenPrinterDialog,
            contentDescription = "Printer LAN settings",
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = HUD_ALPHA),
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Icon(Icons.Rounded.Print, contentDescription = null)
        }

        ThemeModeMenuButton(
            activeMode = state.themeMode,
            onSelectThemeMode = onSelectThemeMode,
        )
    }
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
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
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
            Column {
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
fun ToolpathLegendStrip(showTravelMoves: Boolean, onToggleTravelMoves: () -> Unit, modifier: Modifier = Modifier) {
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
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            LegendSwatch(label = "Outer Wall", color = ToolpathColors.OuterWall)
            LegendSwatch(label = "Inner Wall", color = ToolpathColors.InnerWall)
            LegendSwatch(label = "Top/Bottom", color = ToolpathColors.TopBottomSkin)
            LegendSwatch(label = "Sparse Infill", color = ToolpathColors.SparseInfill)
            LegendSwatch(label = "Support", color = ToolpathColors.Support)
            LegendSwatch(label = "Skirt/Brim", color = ToolpathColors.SkirtBrim)
            LegendSwatch(label = "Prime Tower", color = ToolpathColors.PrimeTower)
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
