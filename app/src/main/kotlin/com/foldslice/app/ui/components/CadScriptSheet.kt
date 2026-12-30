package com.foldslice.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddBox
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.foldslice.app.R
import com.foldslice.app.viewmodel.CadScriptStudioState
import com.foldslice.cadscript.CadCompileResult
import com.foldslice.cadscript.CadDiagnostic
import com.foldslice.cadscript.CadScriptLanguage
import com.foldslice.cadscript.CustomizerParamType
import com.foldslice.cadscript.CustomizerParameter
import java.util.Locale
import kotlin.math.roundToInt

private val MIN_TOUCH = 48.dp
private val APPROVAL_PREVIEW_MAX_HEIGHT = 220.dp
private val APPROVAL_PREVIEW_PADDING = 10.dp
internal const val FREECAD_APPROVAL_PREVIEW_MAX_CHARS = 4_000
private const val STARTER_OPENSCAD =
    "// Parametric Mounting Block\n" +
        "width = 30; // [10:80]\n" +
        "depth = 20; // [10:80]\n" +
        "height = 12; // [4:60]\n" +
        "cube([width, depth, height], center = true);\n"

data class CadScriptSheetActions(
    val onDismiss: () -> Unit,
    val onUpdateSource: (String) -> Unit,
    val onUpdateParam: (name: String, value: String) -> Unit,
    val onCompile: (userApprovedFreeCadExecution: Boolean) -> Unit,
    val onPlaceOnPlate: () -> Unit,
    val onCopyErrorForGemini: () -> Unit,
    val onSaveCompanionConfig: (url: String, token: String) -> Unit,
    val onClearCompanionConfig: () -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CadScriptSheet(studio: CadScriptStudioState, actions: CadScriptSheetActions) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showFreeCadApprovalDialog by remember { mutableStateOf(false) }
    var showCompanionSetup by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = actions.onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier =
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CadStudioHeader(studio = studio, onDismiss = actions.onDismiss)

            CadLanguageStatusRow(
                studio = studio,
                showStarterChip = studio.source.isBlank() && studio.language == CadScriptLanguage.OPENSCAD,
                onInsertStarter = { actions.onUpdateSource(STARTER_OPENSCAD) },
                onToggleCompanionSetup = { showCompanionSetup = !showCompanionSetup },
            )

            if (showCompanionSetup || (studio.language == CadScriptLanguage.FREECAD_PYTHON && studio.savedCompanionUrl.isNullOrBlank())) {
                InlineCompanionConfigCard(
                    savedUrl = studio.savedCompanionUrl,
                    hasToken = studio.hasCompanionToken,
                    onSave = { url, token ->
                        actions.onSaveCompanionConfig(url, token)
                        showCompanionSetup = false
                    },
                    onClear = actions.onClearCompanionConfig,
                )
            }

            OutlinedTextField(
                value = studio.source,
                onValueChange = actions.onUpdateSource,
                label = { Text("${studio.language.displayName} Source") },
                placeholder = { Text("Paste OpenSCAD or FreeCAD Python code...") },
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                minLines = 6,
                maxLines = 14,
                modifier = Modifier.fillMaxWidth(),
            )

            if (studio.language == CadScriptLanguage.OPENSCAD && studio.customizerParameters.isNotEmpty()) {
                CustomizerParametersSection(
                    parameters = studio.customizerParameters,
                    onUpdateParam = actions.onUpdateParam,
                )
            }

            CadCompileActionRow(
                studio = studio,
                onClickCompile = {
                    if (studio.language == CadScriptLanguage.FREECAD_PYTHON) {
                        showFreeCadApprovalDialog = true
                    } else {
                        actions.onCompile(false)
                    }
                },
            )

            if (!studio.errorMessage.isNullOrBlank() || studio.diagnostics.isNotEmpty()) {
                CadDiagnosticsSection(
                    errorMessage = studio.errorMessage,
                    diagnostics = studio.diagnostics,
                    onCopyErrorForGemini = actions.onCopyErrorForGemini,
                )
            }

            studio.compiledResult?.let { result ->
                CompiledResultCard(
                    result = result,
                    onPlaceOnPlate = actions.onPlaceOnPlate,
                )
            }
        }
    }

    if (showFreeCadApprovalDialog) {
        FreeCadExecutionApprovalDialog(
            companionUrl = studio.savedCompanionUrl,
            scriptSource = studio.source,
            onDismiss = { showFreeCadApprovalDialog = false },
            onApprove = {
                showFreeCadApprovalDialog = false
                actions.onCompile(true)
            },
        )
    }
}

@Composable
private fun CadStudioHeader(studio: CadScriptStudioState, onDismiss: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(Icons.Rounded.Code, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.cad_studio_title),
                style = MaterialTheme.typography.titleLarge,
            )
            if (studio.extractedFromMarkdown) {
                Text(
                    text = "Extracted from Gemini Markdown",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        IconButton(
            onClick = onDismiss,
            modifier =
            Modifier
                .size(MIN_TOUCH)
                .semantics { contentDescription = "Close CAD Script Studio" },
        ) {
            Icon(Icons.Rounded.Close, contentDescription = null)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CadLanguageStatusRow(
    studio: CadScriptStudioState,
    showStarterChip: Boolean,
    onInsertStarter: () -> Unit,
    onToggleCompanionSetup: () -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        FilterChip(
            selected = true,
            onClick = {},
            label = {
                val engineLabel =
                    if (studio.language == CadScriptLanguage.OPENSCAD) "Offline WASM" else "Remote Companion"
                Text("${studio.language.displayName} • $engineLabel")
            },
            modifier = Modifier.heightIn(min = MIN_TOUCH),
        )
        if (studio.language == CadScriptLanguage.FREECAD_PYTHON) {
            AssistChip(
                onClick = onToggleCompanionSetup,
                label = { Text(if (studio.hasCompanionToken) "Companion Ready" else "Configure Companion") },
                leadingIcon = { Icon(Icons.Rounded.Security, contentDescription = null, modifier = Modifier.size(18.dp)) },
                modifier = Modifier.heightIn(min = MIN_TOUCH),
            )
        }
        if (showStarterChip) {
            AssistChip(
                onClick = onInsertStarter,
                label = { Text("Load Example") },
                modifier = Modifier.heightIn(min = MIN_TOUCH),
            )
        }
    }
}

@Composable
private fun InlineCompanionConfigCard(savedUrl: String?, hasToken: Boolean, onSave: (String, String) -> Unit, onClear: () -> Unit) {
    var url by remember(savedUrl) { mutableStateOf(savedUrl.orEmpty()) }
    var token by remember { mutableStateOf("") }
    var showToken by remember { mutableStateOf(false) }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("FreeCAD Companion Server (HTTPS)", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            OutlinedTextField(
                value = url,
                onValueChange = { url = it },
                label = { Text("Server URL") },
                placeholder = { Text("https://cad.local:8443") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = token,
                onValueChange = { token = it },
                label = { Text(if (hasToken) "Bearer Token (saved — enter to replace)" else "Bearer Token") },
                singleLine = true,
                visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(
                        onClick = { showToken = !showToken },
                        modifier = Modifier.size(MIN_TOUCH).semantics { contentDescription = "Toggle companion token visibility" },
                    ) {
                        Icon(if (showToken) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, contentDescription = null)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onSave(url, token) }, modifier = Modifier.weight(1f).heightIn(min = MIN_TOUCH)) {
                    Text("Save Server")
                }
                if (hasToken || !savedUrl.isNullOrBlank()) {
                    TextButton(onClick = onClear, modifier = Modifier.heightIn(min = MIN_TOUCH)) {
                        Text("Clear", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

@Composable
private fun CustomizerParametersSection(parameters: List<CustomizerParameter>, onUpdateParam: (String, String) -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("OpenSCAD Customizer", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            val grouped = parameters.groupBy { it.group.ifBlank { "Parameters" } }
            grouped.forEach { (groupName, groupParams) ->
                if (grouped.size > 1 || groupName != "Parameters") {
                    Text(groupName, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
                groupParams.forEach { param ->
                    CustomizerParamControl(param = param, onUpdateParam = onUpdateParam)
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CustomizerParamControl(param: CustomizerParameter, onUpdateParam: (String, String) -> Unit) {
    when (param.type) {
        CustomizerParamType.BOOLEAN -> {
            val checked = param.currentValue.equals("true", ignoreCase = true)
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = MIN_TOUCH),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(param.label.ifBlank { param.name }, style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = checked,
                    onCheckedChange = { onUpdateParam(param.name, if (it) "true" else "false") },
                )
            }
        }
        CustomizerParamType.STRING_OPTION -> {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(param.label.ifBlank { param.name }, style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    param.options.forEach { opt ->
                        FilterChip(
                            selected = param.currentValue.trim('"') == opt,
                            onClick = { onUpdateParam(param.name, "\"$opt\"") },
                            label = { Text(opt) },
                            modifier = Modifier.heightIn(min = MIN_TOUCH),
                        )
                    }
                }
            }
        }
        CustomizerParamType.NUMBER -> {
            val currentVal = param.currentValue.toDoubleOrNull() ?: 0.0
            val min = param.min
            val max = param.max
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(param.label.ifBlank { param.name }, style = MaterialTheme.typography.labelMedium)
                    Text(param.currentValue, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                }
                if (min != null && max != null && max > min) {
                    val step = param.step?.takeIf { it > 0.0 }
                    Slider(
                        value = currentVal.toFloat().coerceIn(min.toFloat(), max.toFloat()),
                        onValueChange = { raw ->
                            val snapped =
                                if (step != null) {
                                    (min + ((raw - min) / step).roundToInt() * step).coerceIn(min, max)
                                } else {
                                    raw.toDouble()
                                }
                            onUpdateParam(param.name, formatCustomizerNumber(snapped, step))
                        },
                        valueRange = min.toFloat()..max.toFloat(),
                    )
                } else {
                    OutlinedTextField(
                        value = param.currentValue,
                        onValueChange = { onUpdateParam(param.name, it) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun CadCompileActionRow(studio: CadScriptStudioState, onClickCompile: () -> Unit) {
    Button(
        onClick = onClickCompile,
        enabled = !studio.isCompiling && studio.source.isNotBlank(),
        modifier =
        Modifier
            .fillMaxWidth()
            .heightIn(min = MIN_TOUCH),
    ) {
        if (studio.isCompiling) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.onPrimary,
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text("Compiling...")
        } else {
            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text(if (studio.language == CadScriptLanguage.FREECAD_PYTHON) "Review & Compile Remotely" else "Compile to STL")
        }
    }
}

@Composable
private fun CadDiagnosticsSection(errorMessage: String?, diagnostics: List<CadDiagnostic>, onCopyErrorForGemini: () -> Unit) {
    val hasErrors = diagnostics.any { it.isError } || !errorMessage.isNullOrBlank()
    val containerColor = if (hasErrors) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.tertiaryContainer
    val contentColor = if (hasErrors) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onTertiaryContainer

    Surface(
        color = containerColor,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (!errorMessage.isNullOrBlank()) {
                Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Rounded.Warning, contentDescription = null, tint = contentColor, modifier = Modifier.size(18.dp))
                    Text(errorMessage, style = MaterialTheme.typography.bodySmall, color = contentColor, fontWeight = FontWeight.SemiBold)
                }
            }
            diagnostics.forEach { diag ->
                val locPrefix =
                    when {
                        diag.line != null && diag.column != null -> "L${diag.line}:${diag.column} "
                        diag.line != null -> "L${diag.line} "
                        else -> ""
                    }
                val kind = if (diag.isError) "ERROR" else "WARN"
                Text(
                    text = "[$kind] $locPrefix${diag.message}",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = contentColor,
                )
            }
            if (hasErrors) {
                OutlinedButton(
                    onClick = onCopyErrorForGemini,
                    modifier = Modifier.fillMaxWidth().heightIn(min = MIN_TOUCH),
                ) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Copy Error for Gemini")
                }
            }
        }
    }
}

@Composable
private fun CompiledResultCard(result: CadCompileResult, onPlaceOnPlate: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text("Ready to Place", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            }
            Text(
                text =
                String.format(
                    Locale.US,
                    "%d triangles • %.1f × %.1f × %.1f mm",
                    result.triangleCount,
                    result.bounds.sizeX,
                    result.bounds.sizeY,
                    result.bounds.sizeZ,
                ),
                style = MaterialTheme.typography.bodySmall,
            )
            Button(
                onClick = onPlaceOnPlate,
                modifier = Modifier.fillMaxWidth().heightIn(min = MIN_TOUCH),
            ) {
                Icon(Icons.Rounded.AddBox, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Place on Build Plate")
            }
        }
    }
}

@Composable
private fun FreeCadExecutionApprovalDialog(companionUrl: String?, scriptSource: String, onDismiss: () -> Unit, onApprove: () -> Unit) {
    val preview = remember(scriptSource) { formatFreeCadApprovalPreview(scriptSource) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Security, contentDescription = null) },
        title = { Text("Approve Remote FreeCAD Execution?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text =
                    "This FreeCAD Python script will be sent over HTTPS to your companion server for execution. " +
                        "Only run trusted scripts inside a hardened Docker sandbox (--network=none, --read-only, non-root).",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    text = "Target: ${companionUrl?.ifBlank { null } ?: "Not configured yet"}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    fontWeight = FontWeight.Bold,
                )
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    shape = MaterialTheme.shapes.small,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = APPROVAL_PREVIEW_MAX_HEIGHT),
                ) {
                    Column(
                        modifier =
                        Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(APPROVAL_PREVIEW_PADDING),
                    ) {
                        Text(
                            text = preview.previewText,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        )
                    }
                }
                preview.truncationFooter?.let { footer ->
                    Text(
                        text = footer,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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
            Button(onClick = onApprove, modifier = Modifier.heightIn(min = MIN_TOUCH)) {
                Text("Approve & Execute")
            }
        },
    )
}

internal data class ScriptApprovalPreview(val previewText: String, val truncationFooter: String?)

internal fun formatFreeCadApprovalPreview(source: String, maxChars: Int = FREECAD_APPROVAL_PREVIEW_MAX_CHARS): ScriptApprovalPreview =
    if (source.length <= maxChars) {
        ScriptApprovalPreview(previewText = source, truncationFooter = null)
    } else {
        ScriptApprovalPreview(
            previewText = source.take(maxChars),
            truncationFooter = "Truncated preview — ${source.length} total chars",
        )
    }

private fun formatCustomizerNumber(value: Double, step: Double?): String {
    val isIntegerLike = (step == null || kotlin.math.abs(step - step.roundToInt()) < 1e-6) &&
        kotlin.math.abs(value - value.roundToInt()) < 1e-4
    return if (isIntegerLike) {
        value.roundToInt().toString()
    } else {
        String.format(Locale.US, "%.2f", value)
    }
}
