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
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FilterCenterFocus
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.OpenWith
import androidx.compose.material.icons.rounded.Rotate90DegreesCw
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.ZoomOutMap
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.foldslice.app.ui.theme.parseHexColor
import com.foldslice.app.viewmodel.FoldSliceUiState
import com.foldslice.app.viewmodel.TransformTool
import com.foldslice.slicercore.transform.RotationAxis
import kotlin.math.roundToInt

private const val DOCK_ALPHA = 0.90f
private val MIN_TOUCH = 48.dp
private val SCALE_PRESETS = listOf(50, 100, 125, 150, 200)
private val MOVE_STEPS_MM = listOf(1.0, 10.0)
private const val MIN_SLIDER_SCALE = 25f
private const val MAX_SLIDER_SCALE = 300f

/**
 * Full tactile floating Touch Transform Dock for the expanded unfolded 2-pane studio.
 *
 * Exposes large >= 48dp touch targets for Move, Rotate 90°, Lay Flat (auto + face-pick),
 * Scale %, Center, Auto-Arrange, Duplicate, Delete, and per-object AMS / H2C Hotend assignment.
 */
@Composable
fun TouchTransformDock(
    state: FoldSliceUiState,
    onSelectObject: (String?) -> Unit,
    onSelectTool: (TransformTool) -> Unit,
    onSetMoveStep: (Double) -> Unit,
    onNudge: (dx: Double, dy: Double, dz: Double) -> Unit,
    onRotate90: (RotationAxis) -> Unit,
    onScalePercent: (Double) -> Unit,
    onAutoLayFlat: () -> Unit,
    onToggleLayFlatPickMode: () -> Unit,
    onCenter: () -> Unit,
    onAutoArrange: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
    onAssignAmsSlot: (Int) -> Unit,
    onAssignHotend: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val selected = state.selectedObject ?: return
    var selectedAxis by remember { mutableStateOf(RotationAxis.X) }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DOCK_ALPHA),
        tonalElevation = 5.dp,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (state.objects.size > 1) {
                ObjectSelectorRow(state = state, selectedId = selected.id, onSelectObject = onSelectObject)
            }

            TransformToolBar(
                activeTool = state.activeTransformTool,
                onSelectTool = onSelectTool,
                onCenter = onCenter,
                onAutoArrange = onAutoArrange,
                onDuplicate = onDuplicate,
                onDelete = onDelete,
            )

            when (state.activeTransformTool) {
                TransformTool.MOVE -> {
                    MoveToolControls(
                        selectedAxis = selectedAxis,
                        onSelectAxis = { selectedAxis = it },
                        moveStepMm = state.moveStepMm,
                        onSetMoveStep = onSetMoveStep,
                        positionValueMm =
                        when (selectedAxis) {
                            RotationAxis.X -> selected.transform.translationX
                            RotationAxis.Y -> selected.transform.translationY
                            RotationAxis.Z -> selected.transform.translationZ
                        },
                        onNudge = onNudge,
                    )
                }
                TransformTool.ROTATE -> RotateToolControls(onRotate90 = onRotate90)
                TransformTool.LAY_FLAT -> {
                    LayFlatToolControls(
                        isPickMode = state.isLayFlatPickMode,
                        onAutoLayFlat = onAutoLayFlat,
                        onToggleLayFlatPickMode = onToggleLayFlatPickMode,
                    )
                }
                TransformTool.SCALE -> {
                    ScaleToolControls(
                        scalePercent = selected.transform.scaleXPercent,
                        onScalePercent = onScalePercent,
                    )
                }
            }

            ObjectFilamentHotendStrip(
                state = state,
                assignedSlot = selected.amsSlot1Based,
                assignedHotend = selected.hotendIndex,
                onAssignAmsSlot = onAssignAmsSlot,
                onAssignHotend = onAssignHotend,
            )
        }
    }
}

@Composable
private fun ObjectSelectorRow(state: FoldSliceUiState, selectedId: String, onSelectObject: (String?) -> Unit) {
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        state.objects.forEach { obj ->
            FilterChip(
                selected = obj.id == selectedId,
                onClick = { onSelectObject(obj.id) },
                label = { Text(obj.name, maxLines = 1) },
                modifier = Modifier.heightIn(min = MIN_TOUCH),
            )
        }
    }
}

@Composable
private fun TransformToolBar(
    activeTool: TransformTool,
    onSelectTool: (TransformTool) -> Unit,
    onCenter: () -> Unit,
    onAutoArrange: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TransformTool.entries.forEach { tool ->
            val icon =
                when (tool) {
                    TransformTool.MOVE -> Icons.Rounded.OpenWith
                    TransformTool.ROTATE -> Icons.Rounded.Rotate90DegreesCw
                    TransformTool.LAY_FLAT -> Icons.Rounded.AutoFixHigh
                    TransformTool.SCALE -> Icons.Rounded.ZoomOutMap
                }
            FilterChip(
                selected = activeTool == tool,
                onClick = { onSelectTool(tool) },
                label = { Text(tool.label) },
                leadingIcon = { Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp)) },
                modifier = Modifier.heightIn(min = MIN_TOUCH),
            )
        }

        AssistChip(
            onClick = onCenter,
            label = { Text("Center") },
            leadingIcon = { Icon(Icons.Rounded.FilterCenterFocus, contentDescription = null, modifier = Modifier.size(18.dp)) },
            modifier = Modifier.heightIn(min = MIN_TOUCH),
        )
        AssistChip(
            onClick = onAutoArrange,
            label = { Text("Arrange") },
            leadingIcon = { Icon(Icons.Rounded.GridView, contentDescription = null, modifier = Modifier.size(18.dp)) },
            modifier = Modifier.heightIn(min = MIN_TOUCH),
        )
        IconButton(
            onClick = onDuplicate,
            modifier =
            Modifier
                .size(MIN_TOUCH)
                .semantics { contentDescription = "Duplicate selected object" },
        ) {
            Icon(Icons.Rounded.ContentCopy, contentDescription = null)
        }
        IconButton(
            onClick = onDelete,
            modifier =
            Modifier
                .size(MIN_TOUCH)
                .semantics { contentDescription = "Delete selected object" },
        ) {
            Icon(Icons.Rounded.DeleteOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun RotateToolControls(onRotate90: (RotationAxis) -> Unit) {
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RotationAxis.entries.forEach { axis ->
            FilledTonalButton(
                onClick = { onRotate90(axis) },
                modifier = Modifier.heightIn(min = MIN_TOUCH),
            ) {
                Text("${axis.name} +90°")
            }
        }
    }
}

@Composable
private fun LayFlatToolControls(isPickMode: Boolean, onAutoLayFlat: () -> Unit, onToggleLayFlatPickMode: () -> Unit) {
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilledTonalButton(
            onClick = onAutoLayFlat,
            modifier = Modifier.heightIn(min = MIN_TOUCH),
        ) {
            Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("Auto Lay Flat")
        }
        if (isPickMode) {
            FilledTonalButton(
                onClick = onToggleLayFlatPickMode,
                modifier = Modifier.heightIn(min = MIN_TOUCH),
            ) {
                Icon(Icons.Rounded.TouchApp, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Picking Face...")
            }
        } else {
            OutlinedButton(
                onClick = onToggleLayFlatPickMode,
                modifier = Modifier.heightIn(min = MIN_TOUCH),
            ) {
                Icon(Icons.Rounded.TouchApp, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Tap Face to Lay Flat")
            }
        }
    }
}

@Composable
private fun ScaleToolControls(scalePercent: Double, onScalePercent: (Double) -> Unit) {
    val scalePct = scalePercent.toFloat().coerceIn(MIN_SLIDER_SCALE, MAX_SLIDER_SCALE)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "${scalePct.roundToInt()}%",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
            )
            Slider(
                value = scalePct,
                onValueChange = { onScalePercent(it.roundToInt().toDouble()) },
                valueRange = MIN_SLIDER_SCALE..MAX_SLIDER_SCALE,
                modifier = Modifier.weight(1f),
            )
        }
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SCALE_PRESETS.forEach { preset ->
                FilterChip(
                    selected = scalePercent.roundToInt() == preset,
                    onClick = { onScalePercent(preset.toDouble()) },
                    label = { Text("$preset%") },
                    modifier = Modifier.heightIn(min = MIN_TOUCH),
                )
            }
        }
    }
}

@Composable
private fun MoveToolControls(
    selectedAxis: RotationAxis,
    onSelectAxis: (RotationAxis) -> Unit,
    moveStepMm: Double,
    onSetMoveStep: (Double) -> Unit,
    positionValueMm: Double,
    onNudge: (dx: Double, dy: Double, dz: Double) -> Unit,
) {
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RotationAxis.entries.forEach { axis ->
            FilterChip(
                selected = axis == selectedAxis,
                onClick = { onSelectAxis(axis) },
                label = { Text(axis.name) },
                modifier = Modifier.heightIn(min = MIN_TOUCH),
            )
        }
        MOVE_STEPS_MM.forEach { step ->
            FilterChip(
                selected = step == moveStepMm,
                onClick = { onSetMoveStep(step) },
                label = { Text("${step.roundToInt()}mm") },
                modifier = Modifier.heightIn(min = MIN_TOUCH),
            )
        }
        OutlinedButton(
            onClick = {
                val delta = -moveStepMm
                onNudge(
                    if (selectedAxis == RotationAxis.X) delta else 0.0,
                    if (selectedAxis == RotationAxis.Y) delta else 0.0,
                    if (selectedAxis == RotationAxis.Z) delta else 0.0,
                )
            },
            modifier = Modifier.heightIn(min = MIN_TOUCH),
        ) {
            Text("−${moveStepMm.roundToInt()}")
        }
        Text(
            text = "${positionValueMm.roundToInt()}mm",
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        FilledTonalButton(
            onClick = {
                onNudge(
                    if (selectedAxis == RotationAxis.X) moveStepMm else 0.0,
                    if (selectedAxis == RotationAxis.Y) moveStepMm else 0.0,
                    if (selectedAxis == RotationAxis.Z) moveStepMm else 0.0,
                )
            },
            modifier = Modifier.heightIn(min = MIN_TOUCH),
        ) {
            Text("+${moveStepMm.roundToInt()}")
        }
    }
}

@Composable
private fun ObjectFilamentHotendStrip(
    state: FoldSliceUiState,
    assignedSlot: Int,
    assignedHotend: Int,
    onAssignAmsSlot: (Int) -> Unit,
    onAssignHotend: (Int) -> Unit,
) {
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "Slot:",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        state.activeConfig.amsSlots.forEach { slot ->
            FilterChip(
                selected = assignedSlot == slot.slot1Based,
                onClick = { onAssignAmsSlot(slot.slot1Based) },
                label = { Text("${slot.slot1Based}") },
                leadingIcon = {
                    Box(
                        modifier =
                        Modifier
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(parseHexColor(slot.resolvedColorHex())),
                    )
                },
                modifier = Modifier.heightIn(min = MIN_TOUCH),
            )
        }
        if (state.activePrinter.isDualNozzle) {
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "Hotend:",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FilterChip(
                selected = assignedHotend == 0,
                onClick = { onAssignHotend(0) },
                label = { Text("L") },
                modifier = Modifier.heightIn(min = MIN_TOUCH),
            )
            FilterChip(
                selected = assignedHotend == 1,
                onClick = { onAssignHotend(1) },
                label = { Text("R") },
                modifier = Modifier.heightIn(min = MIN_TOUCH),
            )
        }
    }
}

/**
 * Compact floating quick transform bar tailored for the Pixel 11 Pro Fold Cover Screen.
 */
@Composable
fun CompactTransformQuickBar(
    hasSelection: Boolean,
    isLayFlatPickMode: Boolean,
    onNudgeX: (Double) -> Unit,
    onRotateZ90: () -> Unit,
    onAutoLayFlat: () -> Unit,
    onToggleLayFlatPickMode: () -> Unit,
    onCenter: () -> Unit,
    onAutoArrange: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!hasSelection) return
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DOCK_ALPHA),
        tonalElevation = 4.dp,
    ) {
        Row(
            modifier =
            Modifier
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AssistChip(
                onClick = { onNudgeX(10.0) },
                label = { Text("Move +10") },
                modifier = Modifier.heightIn(min = MIN_TOUCH),
            )
            AssistChip(
                onClick = onRotateZ90,
                label = { Text("Rotate 90°") },
                modifier = Modifier.heightIn(min = MIN_TOUCH),
            )
            AssistChip(
                onClick = onAutoLayFlat,
                label = { Text("Lay Flat") },
                modifier = Modifier.heightIn(min = MIN_TOUCH),
            )
            FilterChip(
                selected = isLayFlatPickMode,
                onClick = onToggleLayFlatPickMode,
                label = { Text("Pick Face") },
                modifier = Modifier.heightIn(min = MIN_TOUCH),
            )
            AssistChip(
                onClick = onCenter,
                label = { Text("Center") },
                modifier = Modifier.heightIn(min = MIN_TOUCH),
            )
            AssistChip(
                onClick = onAutoArrange,
                label = { Text("Arrange") },
                modifier = Modifier.heightIn(min = MIN_TOUCH),
            )
            IconButton(
                onClick = onDelete,
                modifier =
                Modifier
                    .size(MIN_TOUCH)
                    .semantics { contentDescription = "Delete selected object" },
            ) {
                Icon(Icons.Rounded.DeleteOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error)
            }
        }
    }
}
