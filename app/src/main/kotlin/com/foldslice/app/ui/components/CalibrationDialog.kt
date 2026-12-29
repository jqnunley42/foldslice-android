package com.foldslice.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.foldslice.app.R
import com.foldslice.slicercore.calibration.CalibrationTestType

private val MIN_TOUCH = 48.dp
private const val MIN_TEMP_C = 170
private const val TEMP_STEP_C = 5
private const val DEFAULT_START_TEMP_C = 230
private const val DEFAULT_END_TEMP_C = 190

@Composable
fun CalibrationGeneratorDialog(
    maxNozzleTempC: Int,
    onDismiss: () -> Unit,
    onGenerate: (type: CalibrationTestType, startTempC: Int, endTempC: Int) -> Unit,
) {
    val safeMaxTemp = maxNozzleTempC.coerceAtLeast(MIN_TEMP_C + TEMP_STEP_C)
    var selectedType by remember { mutableStateOf(CalibrationTestType.PRESSURE_ADVANCE) }
    var startTempC by remember { mutableIntStateOf(DEFAULT_START_TEMP_C.coerceIn(MIN_TEMP_C, safeMaxTemp)) }
    var endTempC by remember { mutableIntStateOf(DEFAULT_END_TEMP_C.coerceIn(MIN_TEMP_C, safeMaxTemp)) }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Tune, contentDescription = null) },
        title = { Text(stringResource(R.string.calibration_dialog_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Generate a watertight parametric test tower on a new build plate with per-layer overrides.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                CalibrationOptionCard(
                    selected = selectedType == CalibrationTestType.PRESSURE_ADVANCE,
                    title = "Pressure Advance Chevron Tower",
                    description = "Sweeps K-factor from 0.000 to 0.080 in 0.005 steps to dial crisp corners.",
                    onClick = { selectedType = CalibrationTestType.PRESSURE_ADVANCE },
                )
                CalibrationOptionCard(
                    selected = selectedType == CalibrationTestType.VOLUMETRIC_FLOW,
                    title = "Volumetric Flow Tower",
                    description = "Stadium test tower stepping flow rate across Z bands to find hotend melt limits.",
                    onClick = { selectedType = CalibrationTestType.VOLUMETRIC_FLOW },
                )
                CalibrationOptionCard(
                    selected = selectedType == CalibrationTestType.TEMPERATURE_TOWER,
                    title = "Temperature Tower",
                    description = "Steps nozzle temperature across 5 mm overhang & bridge bands.",
                    onClick = { selectedType = CalibrationTestType.TEMPERATURE_TOWER },
                )
                if (selectedType == CalibrationTestType.TEMPERATURE_TOWER) {
                    TempStepperControl(
                        label = "Start Temp (Bottom)",
                        valueC = startTempC,
                        minC = MIN_TEMP_C,
                        maxC = safeMaxTemp,
                        onValueChange = { startTempC = it },
                    )
                    TempStepperControl(
                        label = "End Temp (Top)",
                        valueC = endTempC,
                        minC = MIN_TEMP_C,
                        maxC = safeMaxTemp,
                        onValueChange = { endTempC = it },
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = MIN_TOUCH)) {
                Text("Cancel")
            }
        },
        confirmButton = {
            Button(
                onClick = { onGenerate(selectedType, startTempC, endTempC) },
                modifier = Modifier.heightIn(min = MIN_TOUCH),
            ) {
                Text("Generate Plate")
            }
        },
    )
}

@Composable
private fun CalibrationOptionCard(selected: Boolean, title: String, description: String, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        colors =
        CardDefaults.cardColors(
            containerColor =
            if (selected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            },
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier =
            Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RadioButton(selected = selected, onClick = onClick)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                Text(description, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun TempStepperControl(label: String, valueC: Int, minC: Int, maxC: Int, onValueChange: (Int) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.weight(1f),
        )
        IconButton(
            onClick = { onValueChange((valueC - TEMP_STEP_C).coerceIn(minC, maxC)) },
            enabled = valueC > minC,
            modifier = Modifier.size(MIN_TOUCH).semantics { contentDescription = "Decrease $label" },
        ) {
            Icon(Icons.Rounded.Remove, contentDescription = null)
        }
        Text(
            text = "$valueC°C",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
        )
        IconButton(
            onClick = { onValueChange((valueC + TEMP_STEP_C).coerceIn(minC, maxC)) },
            enabled = valueC < maxC,
            modifier = Modifier.size(MIN_TOUCH).semantics { contentDescription = "Increase $label" },
        ) {
            Icon(Icons.Rounded.Add, contentDescription = null)
        }
    }
}
