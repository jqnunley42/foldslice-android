package com.foldslice.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FilterCenterFocus
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.OpenWith
import androidx.compose.material.icons.rounded.PanTool
import androidx.compose.material.icons.rounded.Rotate90DegreesCw
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.ZoomOutMap
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.foldslice.app.ui.theme.parseHexColor
import com.foldslice.app.viewmodel.FoldSliceUiState
import com.foldslice.app.viewmodel.TransformTool
import com.foldslice.slicercore.model.PlateObject
import com.foldslice.slicercore.transform.RotationAxis
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

private const val DOCK_ALPHA = 0.90f
private val MIN_TOUCH = 48.dp
private val EDGE_FADE_WIDTH = 24.dp
private val SCALE_PRESETS = listOf(50, 100, 125, 150, 200)
private val MOVE_STEPS_MM = listOf(0.1, 1.0, 10.0)
private const val MIN_SLIDER_SCALE = 10f
private const val MAX_SLIDER_SCALE = 500f
private const val PERCENT_SCALE_FACTOR = 100.0
private const val MIN_MM_VALUE = -500.0
private const val MAX_MM_VALUE = 500.0
private const val MIN_ROTATION_DEG = -360.0
private const val MAX_ROTATION_DEG = 360.0
private const val MIN_BASE_DIMENSION_EPS_MM = 1e-6
private const val MIN_EDITABLE_DIMENSION_MM = 0.1
private const val TENTHS_FACTOR = 10.0

private data class DecimalEditRequest(
    val title: String,
    val unit: String,
    val initialValue: Double,
    val minValue: Double,
    val maxValue: Double,
    val onConfirm: (Double) -> Unit,
)

data class TransformDockActions(
    val onSelectObject: (String?) -> Unit,
    val onSelectTool: (TransformTool) -> Unit,
    val onSetMoveStep: (Double) -> Unit,
    val onNudge: (dx: Double, dy: Double, dz: Double) -> Unit,
    val onRotate90: (RotationAxis, clockwise: Boolean) -> Unit,
    val onSetRotationDeg: (RotationAxis, Double) -> Unit = { _, _ -> },
    val onScalePercent: (Double) -> Unit,
    val onScaleAxes: (sxPercent: Double, syPercent: Double, szPercent: Double) -> Unit,
    val onSetDragMoveMode: (Boolean) -> Unit,
    val onSetNonUniformScaleEnabled: (Boolean) -> Unit,
    val onUndo: () -> Unit,
    val onRedo: () -> Unit,
    val onAutoLayFlat: () -> Unit,
    val onToggleLayFlatPickMode: () -> Unit,
    val onCenter: () -> Unit,
    val onAutoArrange: () -> Unit,
    val onDuplicate: () -> Unit,
    val onDelete: () -> Unit,
    val onAssignAmsSlot: (Int) -> Unit,
    val onAssignHotend: (Int) -> Unit,
)

/**
 * Full tactile floating Touch Transform Dock for the expanded unfolded 2-pane studio.
 *
 * Exposes >= 48dp touch targets for Undo/Redo, Drag-on-Plate, decimal Move/Rotate/Scale/Dimension editors,
 * non-uniform X/Y/Z scale, Rotate ±90° X/Y/Z, Lay Flat, Center, Arrange, and AMS/Hotend assignment.
 */
@Composable
fun TouchTransformDock(state: FoldSliceUiState, actions: TransformDockActions, modifier: Modifier = Modifier) {
    val selected = state.selectedObject ?: return
    var selectedAxis by remember { mutableStateOf(RotationAxis.X) }
    var decimalEdit by remember { mutableStateOf<DecimalEditRequest?>(null) }
    val fadeColor = MaterialTheme.colorScheme.surfaceContainerHigh

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(20.dp),
        color = fadeColor.copy(alpha = DOCK_ALPHA),
        tonalElevation = 5.dp,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (state.objects.size > 1) {
                ObjectSelectorRow(state = state, selectedId = selected.id, fadeColor = fadeColor, onSelectObject = actions.onSelectObject)
            }

            TransformToolBar(
                state = state,
                fadeColor = fadeColor,
                actions = actions,
            )

            when (state.activeTransformTool) {
                TransformTool.MOVE -> {
                    MoveToolControls(
                        selectedAxis = selectedAxis,
                        onSelectAxis = { selectedAxis = it },
                        moveStepMm = state.moveStepMm,
                        onSetMoveStep = actions.onSetMoveStep,
                        selected = selected,
                        fadeColor = fadeColor,
                        onNudge = actions.onNudge,
                        onOpenDecimalEdit = { decimalEdit = it },
                    )
                }
                TransformTool.ROTATE -> {
                    RotateToolControls(
                        selected = selected,
                        fadeColor = fadeColor,
                        onRotate90 = actions.onRotate90,
                        onSetRotationDeg = actions.onSetRotationDeg,
                        onOpenDecimalEdit = { decimalEdit = it },
                    )
                }
                TransformTool.LAY_FLAT -> {
                    LayFlatToolControls(
                        isPickMode = state.isLayFlatPickMode,
                        onAutoLayFlat = actions.onAutoLayFlat,
                        onToggleLayFlatPickMode = actions.onToggleLayFlatPickMode,
                    )
                }
                TransformTool.SCALE -> {
                    ScaleToolControls(
                        selected = selected,
                        isNonUniform = state.isNonUniformScaleEnabled,
                        onToggleNonUniform = actions.onSetNonUniformScaleEnabled,
                        onScaleUniform = actions.onScalePercent,
                        onScaleAxes = actions.onScaleAxes,
                        fadeColor = fadeColor,
                        onOpenDecimalEdit = { decimalEdit = it },
                    )
                }
            }

            ObjectFilamentHotendStrip(
                state = state,
                assignedSlot = selected.amsSlot1Based,
                assignedHotend = selected.hotendIndex,
                fadeColor = fadeColor,
                onAssignAmsSlot = actions.onAssignAmsSlot,
                onAssignHotend = actions.onAssignHotend,
            )
        }
    }

    decimalEdit?.let { request ->
        DecimalValueInputDialog(
            request = request,
            onDismiss = { decimalEdit = null },
        )
    }
}

@Composable
private fun HorizontalEdgeFadeRow(
    fadeColor: Color,
    modifier: Modifier = Modifier,
    scrollState: ScrollState = rememberScrollState(),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(6.dp),
    content: @Composable RowScope.() -> Unit,
) {
    Box(modifier = modifier) {
        Row(
            modifier =
            Modifier
                .fillMaxWidth()
                .horizontalScroll(scrollState),
            horizontalArrangement = horizontalArrangement,
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
        if (scrollState.canScrollBackward) {
            Box(
                modifier =
                Modifier
                    .align(Alignment.CenterStart)
                    .width(EDGE_FADE_WIDTH)
                    .heightIn(min = MIN_TOUCH)
                    .background(Brush.horizontalGradient(listOf(fadeColor, Color.Transparent))),
            )
        }
        if (scrollState.canScrollForward) {
            Box(
                modifier =
                Modifier
                    .align(Alignment.CenterEnd)
                    .width(EDGE_FADE_WIDTH)
                    .heightIn(min = MIN_TOUCH)
                    .background(Brush.horizontalGradient(listOf(Color.Transparent, fadeColor))),
            )
        }
    }
}

@Composable
private fun ObjectSelectorRow(state: FoldSliceUiState, selectedId: String, fadeColor: Color, onSelectObject: (String?) -> Unit) {
    HorizontalEdgeFadeRow(fadeColor = fadeColor) {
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
private fun TransformToolBar(state: FoldSliceUiState, fadeColor: Color, actions: TransformDockActions) {
    HorizontalEdgeFadeRow(fadeColor = fadeColor) {
        IconButton(
            onClick = actions.onUndo,
            enabled = state.canUndo,
            modifier =
            Modifier
                .size(MIN_TOUCH)
                .semantics { contentDescription = "Undo" },
        ) {
            Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = null)
        }
        IconButton(
            onClick = actions.onRedo,
            enabled = state.canRedo,
            modifier =
            Modifier
                .size(MIN_TOUCH)
                .semantics { contentDescription = "Redo" },
        ) {
            Icon(Icons.AutoMirrored.Rounded.Redo, contentDescription = null)
        }
        FilterChip(
            selected = state.isDragMoveMode,
            onClick = { actions.onSetDragMoveMode(!state.isDragMoveMode) },
            label = { Text("Drag") },
            leadingIcon = { Icon(Icons.Rounded.PanTool, contentDescription = null, modifier = Modifier.size(18.dp)) },
            modifier = Modifier.heightIn(min = MIN_TOUCH),
        )
        TransformTool.entries.forEach { tool ->
            val icon =
                when (tool) {
                    TransformTool.MOVE -> Icons.Rounded.OpenWith
                    TransformTool.ROTATE -> Icons.Rounded.Rotate90DegreesCw
                    TransformTool.LAY_FLAT -> Icons.Rounded.AutoFixHigh
                    TransformTool.SCALE -> Icons.Rounded.ZoomOutMap
                }
            FilterChip(
                selected = state.activeTransformTool == tool,
                onClick = { actions.onSelectTool(tool) },
                label = { Text(tool.label) },
                leadingIcon = { Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp)) },
                modifier = Modifier.heightIn(min = MIN_TOUCH),
            )
        }
        AssistChip(
            onClick = actions.onCenter,
            label = { Text("Center") },
            leadingIcon = { Icon(Icons.Rounded.FilterCenterFocus, contentDescription = null, modifier = Modifier.size(18.dp)) },
            modifier = Modifier.heightIn(min = MIN_TOUCH),
        )
        AssistChip(
            onClick = actions.onAutoArrange,
            label = { Text("Arrange") },
            leadingIcon = { Icon(Icons.Rounded.GridView, contentDescription = null, modifier = Modifier.size(18.dp)) },
            modifier = Modifier.heightIn(min = MIN_TOUCH),
        )
        IconButton(
            onClick = actions.onDuplicate,
            modifier =
            Modifier
                .size(MIN_TOUCH)
                .semantics { contentDescription = "Duplicate selected object" },
        ) {
            Icon(Icons.Rounded.ContentCopy, contentDescription = null)
        }
        IconButton(
            onClick = actions.onDelete,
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
private fun RotateToolControls(
    selected: PlateObject,
    fadeColor: Color,
    onRotate90: (RotationAxis, clockwise: Boolean) -> Unit,
    onSetRotationDeg: (RotationAxis, Double) -> Unit,
    onOpenDecimalEdit: (DecimalEditRequest) -> Unit,
) {
    HorizontalEdgeFadeRow(fadeColor = fadeColor, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        RotationAxis.entries.forEach { axis ->
            val deg =
                when (axis) {
                    RotationAxis.X -> selected.transform.rotationXDeg
                    RotationAxis.Y -> selected.transform.rotationYDeg
                    RotationAxis.Z -> selected.transform.rotationZDeg
                }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedButton(
                    onClick = { onRotate90(axis, true) },
                    modifier = Modifier.heightIn(min = MIN_TOUCH),
                ) {
                    Text("${axis.name} −90°")
                }
                DecimalReadoutPill(
                    text = String.format(Locale.US, "%.1f°", deg),
                    contentDescription = "Edit ${axis.name} rotation in degrees",
                    onClick = {
                        onOpenDecimalEdit(
                            DecimalEditRequest(
                                title = "Rotation ${axis.name} (°)",
                                unit = "°",
                                initialValue = deg,
                                minValue = MIN_ROTATION_DEG,
                                maxValue = MAX_ROTATION_DEG,
                                onConfirm = { targetDeg -> onSetRotationDeg(axis, targetDeg) },
                            ),
                        )
                    },
                )
                FilledTonalButton(
                    onClick = { onRotate90(axis, false) },
                    modifier = Modifier.heightIn(min = MIN_TOUCH),
                ) {
                    Text("${axis.name} +90°")
                }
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
private fun ScaleToolControls(
    selected: PlateObject,
    isNonUniform: Boolean,
    onToggleNonUniform: (Boolean) -> Unit,
    onScaleUniform: (Double) -> Unit,
    onScaleAxes: (Double, Double, Double) -> Unit,
    fadeColor: Color,
    onOpenDecimalEdit: (DecimalEditRequest) -> Unit,
) {
    val sx = selected.transform.scaleXPercent
    val sy = selected.transform.scaleYPercent
    val sz = selected.transform.scaleZPercent
    val baseSizeX = selected.mesh.bounds.sizeX
    val baseSizeY = selected.mesh.bounds.sizeY
    val baseSizeZ = selected.mesh.bounds.sizeZ
    val dimX = baseSizeX * (sx / PERCENT_SCALE_FACTOR)
    val dimY = baseSizeY * (sy / PERCENT_SCALE_FACTOR)
    val dimZ = baseSizeZ * (sz / PERCENT_SCALE_FACTOR)

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        HorizontalEdgeFadeRow(fadeColor = fadeColor) {
            FilterChip(
                selected = isNonUniform,
                onClick = { onToggleNonUniform(!isNonUniform) },
                label = { Text(if (isNonUniform) "Non-Uniform XYZ" else "Uniform Scale") },
                modifier = Modifier.heightIn(min = MIN_TOUCH),
            )
            DimensionMmReadoutPills(
                baseSizeX = baseSizeX,
                baseSizeY = baseSizeY,
                baseSizeZ = baseSizeZ,
                dimX = dimX,
                dimY = dimY,
                dimZ = dimZ,
                onEditAxisPercent = { axis, targetPercent ->
                    if (isNonUniform) {
                        when (axis) {
                            RotationAxis.X -> onScaleAxes(targetPercent, sy, sz)
                            RotationAxis.Y -> onScaleAxes(sx, targetPercent, sz)
                            RotationAxis.Z -> onScaleAxes(sx, sy, targetPercent)
                        }
                    } else {
                        onScaleUniform(targetPercent)
                    }
                },
                onOpenDecimalEdit = onOpenDecimalEdit,
            )
        }

        if (!isNonUniform) {
            AxisScaleSliderRow(
                label = "XYZ",
                percentValue = sx,
                onValueChange = { onScaleUniform(roundToTenth(it)) },
                onTapPill = {
                    onOpenDecimalEdit(
                        DecimalEditRequest(
                            title = "Scale Uniform (%)",
                            unit = "%",
                            initialValue = sx,
                            minValue = MIN_SLIDER_SCALE.toDouble(),
                            maxValue = MAX_SLIDER_SCALE.toDouble(),
                            onConfirm = onScaleUniform,
                        ),
                    )
                },
            )
            HorizontalEdgeFadeRow(fadeColor = fadeColor) {
                SCALE_PRESETS.forEach { preset ->
                    FilterChip(
                        selected = kotlin.math.abs(sx - preset) < 0.05,
                        onClick = { onScaleUniform(preset.toDouble()) },
                        label = { Text("$preset%") },
                        modifier = Modifier.heightIn(min = MIN_TOUCH),
                    )
                }
            }
        } else {
            AxisScaleSliderRow(
                label = "X",
                percentValue = sx,
                onValueChange = { onScaleAxes(roundToTenth(it), sy, sz) },
                onTapPill = {
                    onOpenDecimalEdit(
                        DecimalEditRequest("Scale X (%)", "%", sx, MIN_SLIDER_SCALE.toDouble(), MAX_SLIDER_SCALE.toDouble()) {
                            onScaleAxes(it, sy, sz)
                        },
                    )
                },
            )
            AxisScaleSliderRow(
                label = "Y",
                percentValue = sy,
                onValueChange = { onScaleAxes(sx, roundToTenth(it), sz) },
                onTapPill = {
                    onOpenDecimalEdit(
                        DecimalEditRequest("Scale Y (%)", "%", sy, MIN_SLIDER_SCALE.toDouble(), MAX_SLIDER_SCALE.toDouble()) {
                            onScaleAxes(sx, it, sz)
                        },
                    )
                },
            )
            AxisScaleSliderRow(
                label = "Z",
                percentValue = sz,
                onValueChange = { onScaleAxes(sx, sy, roundToTenth(it)) },
                onTapPill = {
                    onOpenDecimalEdit(
                        DecimalEditRequest("Scale Z (%)", "%", sz, MIN_SLIDER_SCALE.toDouble(), MAX_SLIDER_SCALE.toDouble()) {
                            onScaleAxes(sx, sy, it)
                        },
                    )
                },
            )
        }
    }
}

@Composable
private fun AxisScaleSliderRow(label: String, percentValue: Double, onValueChange: (Double) -> Unit, onTapPill: () -> Unit) {
    val clamped = percentValue.toFloat().coerceIn(MIN_SLIDER_SCALE, MAX_SLIDER_SCALE)
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.width(32.dp),
        )
        DecimalReadoutPill(
            text = String.format(Locale.US, "%.1f%%", percentValue),
            contentDescription = "Edit $label scale percentage",
            onClick = onTapPill,
        )
        Slider(
            value = clamped,
            onValueChange = { onValueChange(it.toDouble()) },
            valueRange = MIN_SLIDER_SCALE..MAX_SLIDER_SCALE,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun MoveToolControls(
    selectedAxis: RotationAxis,
    onSelectAxis: (RotationAxis) -> Unit,
    moveStepMm: Double,
    onSetMoveStep: (Double) -> Unit,
    selected: PlateObject,
    fadeColor: Color,
    onNudge: (dx: Double, dy: Double, dz: Double) -> Unit,
    onOpenDecimalEdit: (DecimalEditRequest) -> Unit,
) {
    val positionValueMm =
        when (selectedAxis) {
            RotationAxis.X -> selected.transform.translationX
            RotationAxis.Y -> selected.transform.translationY
            RotationAxis.Z -> selected.transform.translationZ
        }
    val stepLabel = formatStepMm(moveStepMm)

    HorizontalEdgeFadeRow(fadeColor = fadeColor) {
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
                selected = kotlin.math.abs(step - moveStepMm) < 1e-4,
                onClick = { onSetMoveStep(step) },
                label = { Text("${formatStepMm(step)}mm") },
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
            Text("−$stepLabel")
        }
        DecimalReadoutPill(
            text = String.format(Locale.US, "%.1f mm", positionValueMm),
            contentDescription = "Edit ${selectedAxis.name} position in millimeters",
            onClick = {
                onOpenDecimalEdit(
                    DecimalEditRequest(
                        title = "Position ${selectedAxis.name} (mm)",
                        unit = "mm",
                        initialValue = positionValueMm,
                        minValue = MIN_MM_VALUE,
                        maxValue = MAX_MM_VALUE,
                        onConfirm = { target ->
                            val delta = target - positionValueMm
                            onNudge(
                                if (selectedAxis == RotationAxis.X) delta else 0.0,
                                if (selectedAxis == RotationAxis.Y) delta else 0.0,
                                if (selectedAxis == RotationAxis.Z) delta else 0.0,
                            )
                        },
                    ),
                )
            },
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
            Text("+$stepLabel")
        }
    }
}

@Composable
private fun DecimalReadoutPill(text: String, contentDescription: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier =
        Modifier
            .heightIn(min = MIN_TOUCH)
            .semantics { this.contentDescription = contentDescription },
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
private fun DecimalValueInputDialog(request: DecimalEditRequest, onDismiss: () -> Unit) {
    var draft by remember(request) { mutableStateOf(String.format(Locale.US, "%.1f", request.initialValue)) }
    val parsed = draft.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
    val isValid = parsed != null && parsed in request.minValue..request.maxValue

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(request.title) },
        text = {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                singleLine = true,
                suffix = { Text(request.unit) },
                isError = !isValid,
                supportingText = {
                    val range =
                        String.format(
                            Locale.US,
                            "Range: %.1f – %.1f %s",
                            request.minValue,
                            request.maxValue,
                            request.unit,
                        )
                    Text(if (isValid) range else "Enter a valid number ($range)")
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = MIN_TOUCH)) {
                Text("Cancel")
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (parsed != null) {
                        request.onConfirm(parsed.coerceIn(request.minValue, request.maxValue))
                        onDismiss()
                    }
                },
                enabled = isValid,
                modifier = Modifier.heightIn(min = MIN_TOUCH),
            ) {
                Text("Apply")
            }
        },
    )
}

@Composable
private fun ObjectFilamentHotendStrip(
    state: FoldSliceUiState,
    assignedSlot: Int,
    assignedHotend: Int,
    fadeColor: Color,
    onAssignAmsSlot: (Int) -> Unit,
    onAssignHotend: (Int) -> Unit,
) {
    HorizontalEdgeFadeRow(fadeColor = fadeColor) {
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
                            .background(parseHexColor(slot.resolvedColorHex()))
                            .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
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
fun CompactTransformQuickBar(state: FoldSliceUiState, actions: TransformDockActions, modifier: Modifier = Modifier) {
    val selected = state.selectedObject
    if (selected == null && !state.canUndo && !state.canRedo) return
    val fadeColor = MaterialTheme.colorScheme.surfaceContainerHigh
    var decimalEdit by remember { mutableStateOf<DecimalEditRequest?>(null) }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = fadeColor.copy(alpha = DOCK_ALPHA),
        tonalElevation = 4.dp,
    ) {
        HorizontalEdgeFadeRow(
            fadeColor = fadeColor,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        ) {
            IconButton(
                onClick = actions.onUndo,
                enabled = state.canUndo,
                modifier = Modifier.size(MIN_TOUCH).semantics { contentDescription = "Undo" },
            ) {
                Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = null)
            }
            IconButton(
                onClick = actions.onRedo,
                enabled = state.canRedo,
                modifier = Modifier.size(MIN_TOUCH).semantics { contentDescription = "Redo" },
            ) {
                Icon(Icons.AutoMirrored.Rounded.Redo, contentDescription = null)
            }
            if (selected != null) {
                FilterChip(
                    selected = state.isDragMoveMode,
                    onClick = { actions.onSetDragMoveMode(!state.isDragMoveMode) },
                    label = { Text("Drag") },
                    modifier = Modifier.heightIn(min = MIN_TOUCH),
                )
                DecimalReadoutPill(
                    text = String.format(Locale.US, "X %.1f", selected.transform.translationX),
                    contentDescription = "Edit X position in millimeters",
                    onClick = {
                        decimalEdit =
                            DecimalEditRequest(
                                title = "Position X (mm)",
                                unit = "mm",
                                initialValue = selected.transform.translationX,
                                minValue = MIN_MM_VALUE,
                                maxValue = MAX_MM_VALUE,
                                onConfirm = { target -> actions.onNudge(target - selected.transform.translationX, 0.0, 0.0) },
                            )
                    },
                )
                AssistChip(
                    onClick = { actions.onRotate90(RotationAxis.X, false) },
                    label = { Text("Rot X") },
                    modifier = Modifier.heightIn(min = MIN_TOUCH),
                )
                AssistChip(
                    onClick = { actions.onRotate90(RotationAxis.Y, false) },
                    label = { Text("Rot Y") },
                    modifier = Modifier.heightIn(min = MIN_TOUCH),
                )
                AssistChip(
                    onClick = { actions.onRotate90(RotationAxis.Z, false) },
                    label = { Text("Rot Z") },
                    modifier = Modifier.heightIn(min = MIN_TOUCH),
                )
                AssistChip(
                    onClick = {
                        decimalEdit =
                            DecimalEditRequest(
                                title = "Scale Uniform (%)",
                                unit = "%",
                                initialValue = selected.transform.scaleXPercent,
                                minValue = MIN_SLIDER_SCALE.toDouble(),
                                maxValue = MAX_SLIDER_SCALE.toDouble(),
                                onConfirm = actions.onScalePercent,
                            )
                    },
                    label = { Text(String.format(Locale.US, "%.1f%%", selected.transform.scaleXPercent)) },
                    modifier = Modifier.heightIn(min = MIN_TOUCH),
                )
                AssistChip(
                    onClick = actions.onAutoLayFlat,
                    label = { Text("Lay Flat") },
                    modifier = Modifier.heightIn(min = MIN_TOUCH),
                )
                FilterChip(
                    selected = state.isLayFlatPickMode,
                    onClick = actions.onToggleLayFlatPickMode,
                    label = { Text("Pick Face") },
                    modifier = Modifier.heightIn(min = MIN_TOUCH),
                )
                AssistChip(
                    onClick = actions.onCenter,
                    label = { Text("Center") },
                    modifier = Modifier.heightIn(min = MIN_TOUCH),
                )
                AssistChip(
                    onClick = actions.onAutoArrange,
                    label = { Text("Arrange") },
                    modifier = Modifier.heightIn(min = MIN_TOUCH),
                )
                IconButton(
                    onClick = actions.onDelete,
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

    decimalEdit?.let { request ->
        DecimalValueInputDialog(
            request = request,
            onDismiss = { decimalEdit = null },
        )
    }
}

@Composable
private fun DimensionMmReadoutPills(
    baseSizeX: Double,
    baseSizeY: Double,
    baseSizeZ: Double,
    dimX: Double,
    dimY: Double,
    dimZ: Double,
    onEditAxisPercent: (RotationAxis, Double) -> Unit,
    onOpenDecimalEdit: (DecimalEditRequest) -> Unit,
) {
    val axes =
        listOf(
            Triple(RotationAxis.X, baseSizeX, dimX),
            Triple(RotationAxis.Y, baseSizeY, dimY),
            Triple(RotationAxis.Z, baseSizeZ, dimZ),
        )
    axes.forEachIndexed { index, (axis, baseMm, currentMm) ->
        DecimalReadoutPill(
            text = String.format(Locale.US, "%s %.1f mm", axis.name, currentMm),
            contentDescription = "Edit ${axis.name} dimension in millimeters",
            onClick = {
                if (baseMm > MIN_BASE_DIMENSION_EPS_MM) {
                    onOpenDecimalEdit(
                        buildDimensionEditRequest(
                            axisLabel = axis.name,
                            baseDimensionMm = baseMm,
                            currentDimensionMm = currentMm,
                            onScaleResolved = { pct -> onEditAxisPercent(axis, pct) },
                        ),
                    )
                }
            },
        )
        if (index < axes.lastIndex) {
            Text(
                text = "×",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun buildDimensionEditRequest(
    axisLabel: String,
    baseDimensionMm: Double,
    currentDimensionMm: Double,
    onScaleResolved: (Double) -> Unit,
): DecimalEditRequest {
    val minMm =
        (floor(baseDimensionMm * (MIN_SLIDER_SCALE.toDouble() / PERCENT_SCALE_FACTOR) * TENTHS_FACTOR) / TENTHS_FACTOR)
            .coerceAtLeast(MIN_EDITABLE_DIMENSION_MM)
    val maxMm =
        (ceil(baseDimensionMm * (MAX_SLIDER_SCALE.toDouble() / PERCENT_SCALE_FACTOR) * TENTHS_FACTOR) / TENTHS_FACTOR)
            .coerceAtLeast(minMm)
    return DecimalEditRequest(
        title = "Size $axisLabel (mm)",
        unit = "mm",
        initialValue = currentDimensionMm.coerceIn(minMm, maxMm),
        minValue = minMm,
        maxValue = maxMm,
        onConfirm = { targetMm ->
            onScaleResolved(scalePercentForTargetDimensionMm(baseDimensionMm, targetMm))
        },
    )
}

internal fun scalePercentForTargetDimensionMm(baseDimensionMm: Double, targetDimensionMm: Double): Double {
    if (!baseDimensionMm.isFinite() || baseDimensionMm <= MIN_BASE_DIMENSION_EPS_MM || !targetDimensionMm.isFinite()) {
        return PERCENT_SCALE_FACTOR
    }
    return ((targetDimensionMm / baseDimensionMm) * PERCENT_SCALE_FACTOR).coerceIn(
        MIN_SLIDER_SCALE.toDouble(),
        MAX_SLIDER_SCALE.toDouble(),
    )
}

private const val STEP_EPSILON = 1e-4

private fun formatStepMm(stepMm: Double): String = if (kotlin.math.abs(stepMm - stepMm.roundToInt()) < STEP_EPSILON) {
    stepMm.roundToInt().toString()
} else {
    String.format(Locale.US, "%.1f", stepMm)
}

private fun roundToTenth(value: Double): Double = (value * TENTHS_FACTOR).roundToInt() / TENTHS_FACTOR
