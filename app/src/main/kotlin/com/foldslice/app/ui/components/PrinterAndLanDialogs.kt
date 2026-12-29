package com.foldslice.app.ui.components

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
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.WifiFind
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.foldslice.app.data.CachedPrinterTelemetry
import com.foldslice.app.security.SavedPrinterProfile
import com.foldslice.app.viewmodel.DemoModelType
import com.foldslice.app.viewmodel.FoldSliceUiState
import com.foldslice.app.viewmodel.PendingDialog
import com.foldslice.app.widget.WidgetFormatters
import com.foldslice.bambulan.model.DiscoveredBambuPrinter
import com.foldslice.bambulan.model.PrintControlCommand
import com.foldslice.bambulan.model.PrinterConnectionMode
import com.foldslice.bambulan.model.ServerCertificateInfo
import com.foldslice.slicercore.calibration.CalibrationTestType
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val MIN_TOUCH = 48.dp
private const val MAX_DISPLAYED_APPLIED_KEYS = 18

data class PrinterDialogActions(
    val onDismissDialog: () -> Unit,
    val onImportMeshFile: () -> Unit,
    val onLoadDemoModel: (DemoModelType) -> Unit,
    val onSavePrinterProfile: (SavedPrinterProfile, probeImmediately: Boolean) -> Unit,
    val onForgetPrinterPin: () -> Unit,
    val onClearPrinterProfile: () -> Unit,
    val onRefreshTelemetry: () -> Unit,
    val onApproveTofu: () -> Unit,
    val onTrustNewCertAfterMismatch: () -> Unit,
    val onRejectCertificate: () -> Unit,
    val onOpenBambuHandy: () -> Unit,
    val onDiscoverPrinters: () -> Unit = {},
    val onCancelPrinterDiscovery: () -> Unit = {},
    val onSendPrintControl: (PrintControlCommand) -> Unit = {},
    val onSetChamberLight: (Boolean) -> Unit = {},
    val onSaveCompanionConfig: (url: String, token: String) -> Unit = { _, _ -> },
    val onClearCompanionConfig: () -> Unit = {},
    val onGenerateCalibrationPlate: (CalibrationTestType, startTempC: Int, endTempC: Int) -> Unit = { _, _, _ -> },
)

@Composable
fun FoldSliceDialogHost(state: FoldSliceUiState, actions: PrinterDialogActions) {
    when (val dialog = state.pendingDialog) {
        PendingDialog.None -> Unit
        PendingDialog.CalibrationGenerator -> {
            CalibrationGeneratorDialog(
                maxNozzleTempC = state.activePrinter.maxNozzleTempC,
                onDismiss = actions.onDismissDialog,
                onGenerate = actions.onGenerateCalibrationPlate,
            )
        }
        PendingDialog.DemoAndImportPicker -> {
            DemoAndImportDialog(
                onDismiss = actions.onDismissDialog,
                onImportMeshFile = actions.onImportMeshFile,
                onLoadDemoModel = actions.onLoadDemoModel,
            )
        }
        PendingDialog.PrinterConfig -> {
            PrinterConfigDialog(
                state = state,
                actions = actions,
            )
        }
        is PendingDialog.TofuApproval -> {
            TofuApprovalDialog(
                certificate = dialog.certificate,
                printerName = dialog.pendingProfile.displayName,
                onApprove = actions.onApproveTofu,
                onReject = actions.onRejectCertificate,
            )
        }
        is PendingDialog.CertMismatchAlert -> {
            CertMismatchAlertDialog(
                expectedPin = dialog.expectedPin,
                actualCertificate = dialog.actualCertificate,
                printerName = dialog.pendingProfile.displayName,
                onAbort = actions.onRejectCertificate,
                onTrustNew = actions.onTrustNewCertAfterMismatch,
            )
        }
        is PendingDialog.OrcaImportResult -> {
            OrcaImportResultDialog(
                result = dialog.result,
                onDismiss = actions.onDismissDialog,
            )
        }
        is PendingDialog.CloudSafeUploadComplete -> {
            CloudSafeCompleteDialog(
                remotePath = dialog.remotePath,
                printerName = dialog.printerName,
                onOpenBambuHandy = actions.onOpenBambuHandy,
                onDismiss = actions.onDismissDialog,
            )
        }
        is PendingDialog.LanDeveloperUploadComplete -> {
            LanDeveloperCompleteDialog(
                remotePath = dialog.remotePath,
                printerName = dialog.printerName,
                onDismiss = actions.onDismissDialog,
            )
        }
    }
}

@Composable
private fun DemoAndImportDialog(onDismiss: () -> Unit, onImportMeshFile: () -> Unit, onLoadDemoModel: (DemoModelType) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add 3D Model") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = onImportMeshFile,
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = MIN_TOUCH),
                ) {
                    Icon(Icons.Rounded.FileUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Import .stl, .obj, or .3mf")
                }
                Text(
                    text = "Or load a built-in test mesh:",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                DemoModelType.entries.forEach { demo ->
                    Card(
                        onClick = { onLoadDemoModel(demo) },
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                        modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = MIN_TOUCH),
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(demo.displayName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                demo.subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = MIN_TOUCH)) {
                Text("Close")
            }
        },
    )
}

@Composable
private fun PrinterConfigDialog(state: FoldSliceUiState, actions: PrinterDialogActions) {
    val existing = state.savedPrinterProfile
    var displayName by remember(existing) { mutableStateOf(existing?.displayName ?: "Bambu Lab H2C") }
    var host by remember(existing) { mutableStateOf(existing?.host.orEmpty()) }
    var serial by remember(existing) { mutableStateOf(existing?.serialNumber.orEmpty()) }
    var accessCode by remember(existing) { mutableStateOf(existing?.accessCode.orEmpty()) }
    var connectionMode by remember(existing) {
        mutableStateOf(existing?.connectionMode ?: PrinterConnectionMode.CLOUD_SAFE)
    }
    val hostChanged = existing != null && !existing.host.trim().equals(host.trim(), ignoreCase = true)
    val currentProfile =
        existing?.copy(
            displayName = displayName,
            host = host,
            serialNumber = serial,
            accessCode = accessCode,
            approvedCertSha256Pin = if (hostChanged) null else existing.approvedCertSha256Pin,
            connectionMode = connectionMode,
        ) ?: SavedPrinterProfile(
            displayName = displayName,
            host = host,
            serialNumber = serial,
            accessCode = accessCode,
            approvedCertSha256Pin = null,
            connectionMode = connectionMode,
        )

    AlertDialog(
        onDismissRequest = actions.onDismissDialog,
        title = { Text("Bambu Lab LAN & Companion") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                WifiStatusBanner(isWifiConnected = state.isWifiConnected)
                SsdpDiscoverySection(
                    isDiscovering = state.isDiscoveringPrinters,
                    discovered = state.discoveredPrinters,
                    onDiscover = actions.onDiscoverPrinters,
                    onCancel = actions.onCancelPrinterDiscovery,
                    onSelectDiscovered = { printer ->
                        displayName = printer.displayName
                        host = printer.host
                        serial = printer.serialNumber
                    },
                )
                PrinterCredentialsFields(
                    displayName = displayName,
                    host = host,
                    serial = serial,
                    accessCode = accessCode,
                    onDisplayNameChange = { displayName = it },
                    onHostChange = { host = it },
                    onSerialChange = { serial = it },
                    onAccessCodeChange = { accessCode = it },
                )
                ConnectionModeSelector(
                    selectedMode = connectionMode,
                    onSelectMode = { connectionMode = it },
                )
                val pin = existing?.approvedCertSha256Pin
                if (!pin.isNullOrBlank()) {
                    PinnedCertCard(pin = pin, onForgetPin = actions.onForgetPrinterPin)
                }
                if (state.lastTelemetry != null) {
                    TelemetryPreviewCard(telemetry = state.lastTelemetry)
                }
                if (existing != null) {
                    PrinterRemoteControlsCard(
                        isLanDeveloper = existing.connectionMode == PrinterConnectionMode.LAN_DEVELOPER,
                        isBusy = state.isSendingPrinterControl,
                        chamberLightOn = state.lastTelemetry?.chamberLightOn == true,
                        onSendControl = actions.onSendPrintControl,
                        onSetChamberLight = actions.onSetChamberLight,
                    )
                    SavedPrinterActionsRow(
                        isRefreshingTelemetry = state.isRefreshingTelemetry,
                        onRefreshTelemetry = actions.onRefreshTelemetry,
                        onClearCredentials = actions.onClearPrinterProfile,
                    )
                }
                OutlinedButton(
                    onClick = { actions.onSavePrinterProfile(currentProfile, true) },
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = MIN_TOUCH),
                ) {
                    Icon(Icons.Rounded.Security, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Save & Verify TLS Certificate")
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                CompanionServerSettingsCard(
                    savedUrl = state.cadStudio.savedCompanionUrl,
                    hasToken = state.cadStudio.hasCompanionToken,
                    onSave = actions.onSaveCompanionConfig,
                    onClear = actions.onClearCompanionConfig,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = actions.onDismissDialog, modifier = Modifier.heightIn(min = MIN_TOUCH)) {
                Text("Cancel")
            }
        },
        confirmButton = {
            Button(
                onClick = { actions.onSavePrinterProfile(currentProfile, false) },
                modifier = Modifier.heightIn(min = MIN_TOUCH),
            ) {
                Text("Save")
            }
        },
    )
}

@Composable
private fun SsdpDiscoverySection(
    isDiscovering: Boolean,
    discovered: List<DiscoveredBambuPrinter>,
    onDiscover: () -> Unit,
    onCancel: () -> Unit,
    onSelectDiscovered: (DiscoveredBambuPrinter) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(
            onClick = if (isDiscovering) onCancel else onDiscover,
            modifier = Modifier.fillMaxWidth().heightIn(min = MIN_TOUCH),
        ) {
            Icon(Icons.Rounded.WifiFind, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(if (isDiscovering) "Stop Wi-Fi Scan" else "Discover on Wi-Fi")
        }
        if (isDiscovering) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        discovered.forEach { printer ->
            Card(
                onClick = { onSelectDiscovered(printer) },
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                modifier = Modifier.fillMaxWidth().heightIn(min = MIN_TOUCH),
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Text(printer.displayName, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                    val modelSuffix = printer.modelId?.let { " • $it" }.orEmpty()
                    Text(
                        text = "${printer.host} • ${printer.serialNumber}$modelSuffix",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun PrinterRemoteControlsCard(
    isLanDeveloper: Boolean,
    isBusy: Boolean,
    chamberLightOn: Boolean,
    onSendControl: (PrintControlCommand) -> Unit,
    onSetChamberLight: (Boolean) -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Remote Printer Controls", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            if (!isLanDeveloper) {
                Text(
                    text =
                    "Disabled in Cloud-Safe mode. Switch to LAN + Developer mode (and save) " +
                        "to enable Pause, Resume, Stop, and Chamber Light.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(
                    onClick = { onSendControl(PrintControlCommand.PAUSE) },
                    enabled = isLanDeveloper && !isBusy,
                    modifier = Modifier.weight(1f).heightIn(min = MIN_TOUCH),
                ) {
                    Icon(Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(2.dp))
                    Text("Pause")
                }
                OutlinedButton(
                    onClick = { onSendControl(PrintControlCommand.RESUME) },
                    enabled = isLanDeveloper && !isBusy,
                    modifier = Modifier.weight(1f).heightIn(min = MIN_TOUCH),
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(2.dp))
                    Text("Resume")
                }
                OutlinedButton(
                    onClick = { onSendControl(PrintControlCommand.STOP) },
                    enabled = isLanDeveloper && !isBusy,
                    modifier = Modifier.weight(1f).heightIn(min = MIN_TOUCH),
                ) {
                    Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(2.dp))
                    Text("Stop")
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = MIN_TOUCH),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Chamber Light", style = MaterialTheme.typography.bodySmall)
                Switch(
                    checked = chamberLightOn,
                    onCheckedChange = onSetChamberLight,
                    enabled = isLanDeveloper && !isBusy,
                )
            }
        }
    }
}

@Composable
private fun CompanionServerSettingsCard(savedUrl: String?, hasToken: Boolean, onSave: (String, String) -> Unit, onClear: () -> Unit) {
    var url by remember(savedUrl) { mutableStateOf(savedUrl.orEmpty()) }
    var token by remember { mutableStateOf("") }
    var showToken by remember { mutableStateOf(false) }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("FreeCAD Companion Server (Optional)", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            Text(
                text = "HTTPS only (cleartext http:// is blocked). Bearer token is encrypted in TinkCredentialVault.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = url,
                onValueChange = { url = it },
                label = { Text("Companion HTTPS URL") },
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
                        modifier = Modifier.size(MIN_TOUCH).semantics { contentDescription = "Toggle companion bearer token visibility" },
                    ) {
                        Icon(if (showToken) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, contentDescription = null)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(
                    onClick = { onSave(url, token) },
                    modifier = Modifier.weight(1f).heightIn(min = MIN_TOUCH),
                ) {
                    Text("Save Companion")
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
private fun WifiStatusBanner(isWifiConnected: Boolean) {
    Surface(
        color =
        if (isWifiConnected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.errorContainer
        },
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text =
            if (isWifiConnected) {
                "Wi-Fi active — LAN sockets bind directly to Wi-Fi."
            } else {
                "No active Wi-Fi detected — connect to your printer's local network."
            },
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(10.dp),
        )
    }
}

@Composable
private fun PrinterCredentialsFields(
    displayName: String,
    host: String,
    serial: String,
    accessCode: String,
    onDisplayNameChange: (String) -> Unit,
    onHostChange: (String) -> Unit,
    onSerialChange: (String) -> Unit,
    onAccessCodeChange: (String) -> Unit,
) {
    var showAccessCode by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = displayName,
        onValueChange = onDisplayNameChange,
        label = { Text("Printer Name") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = host,
        onValueChange = onHostChange,
        label = { Text("Printer IP / Host") },
        placeholder = { Text("192.168.1.50") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = serial,
        onValueChange = onSerialChange,
        label = { Text("Serial Number") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = accessCode,
        onValueChange = onAccessCodeChange,
        label = { Text("LAN Access Code") },
        singleLine = true,
        visualTransformation = if (showAccessCode) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = {
            IconButton(
                onClick = { showAccessCode = !showAccessCode },
                modifier =
                Modifier
                    .size(MIN_TOUCH)
                    .semantics { contentDescription = "Toggle access code visibility" },
            ) {
                Icon(
                    imageVector = if (showAccessCode) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                    contentDescription = null,
                )
            }
        },
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun ConnectionModeSelector(selectedMode: PrinterConnectionMode, onSelectMode: (PrinterConnectionMode) -> Unit) {
    Text("Connection Mode", style = MaterialTheme.typography.labelLarge)
    ModeOptionCard(
        selected = selectedMode == PrinterConnectionMode.CLOUD_SAFE,
        title = "Cloud-Safe Mode (Recommended Default)",
        description =
        "Upload Only + Read-Only Status. Keeps Bambu Handy cloud connected; " +
            "start the print from the printer touchscreen USB/SD menu.",
        onClick = { onSelectMode(PrinterConnectionMode.CLOUD_SAFE) },
    )
    ModeOptionCard(
        selected = selectedMode == PrinterConnectionMode.LAN_DEVELOPER,
        title = "LAN + Developer Mode (Upload & Auto-Start)",
        description =
        "Uploads via FTPS and publishes MQTT project_file to start printing immediately. " +
            "Requires LAN Only + Developer Mode enabled on printer.",
        onClick = { onSelectMode(PrinterConnectionMode.LAN_DEVELOPER) },
    )
}

@Composable
private fun PinnedCertCard(pin: String, onForgetPin: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text("Pinned TLS SHA-256", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
            SelectionContainer {
                Text(
                    text = pin,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                )
            }
            TextButton(
                onClick = onForgetPin,
                modifier = Modifier.heightIn(min = MIN_TOUCH),
            ) {
                Text("Forget Pinned Certificate")
            }
        }
    }
}

@Composable
private fun TelemetryPreviewCard(telemetry: CachedPrinterTelemetry) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "${telemetry.printerName} • ${telemetry.gcodeState}",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                "N ${WidgetFormatters.formatTemperature(telemetry.nozzleTempC)} • " +
                    "B ${WidgetFormatters.formatTemperature(telemetry.bedTempC)} • " +
                    WidgetFormatters.formatLayerProgress(
                        telemetry.currentLayer,
                        telemetry.totalLayers,
                        telemetry.progressPercent,
                    ),
                style = MaterialTheme.typography.bodySmall,
            )
            if (telemetry.hmsAlerts.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                telemetry.hmsAlerts.forEach { alert ->
                    val (bg, fg) = hmsColorsForSeverity(alert.severity)
                    Surface(color = bg, shape = MaterialTheme.shapes.extraSmall, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(6.dp)) {
                            Text(
                                text = "${alert.severity.name}: ${alert.title} (${alert.attrHex}-${alert.codeHex})",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = fg,
                            )
                            if (alert.actionHint.isNotBlank()) {
                                Text(alert.actionHint, style = MaterialTheme.typography.labelSmall, color = fg)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SavedPrinterActionsRow(isRefreshingTelemetry: Boolean, onRefreshTelemetry: () -> Unit, onClearCredentials: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedButton(
            onClick = onRefreshTelemetry,
            enabled = !isRefreshingTelemetry,
            modifier =
            Modifier
                .weight(1f)
                .heightIn(min = MIN_TOUCH),
        ) {
            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text("Status")
        }
        TextButton(
            onClick = onClearCredentials,
            modifier = Modifier.heightIn(min = MIN_TOUCH),
        ) {
            Text("Clear", color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun ModeOptionCard(selected: Boolean, title: String, description: String, onClick: () -> Unit) {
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
private fun TofuApprovalDialog(certificate: ServerCertificateInfo, printerName: String, onApprove: () -> Unit, onReject: () -> Unit) {
    AlertDialog(
        onDismissRequest = onReject,
        icon = { Icon(Icons.Rounded.Security, contentDescription = null) },
        title = { Text("Trust Printer TLS Certificate?") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "First-time encrypted connection to $printerName. Review and pin this SHA-256 fingerprint " +
                        "so future connections detect unexpected certificates.",
                    style = MaterialTheme.typography.bodySmall,
                )
                CertificateDetailBox(label = "SHA-256 Fingerprint", value = certificate.sha256Fingerprint)
                CertificateDetailBox(label = "Subject", value = certificate.subjectDn)
                CertificateDetailBox(label = "Issuer", value = certificate.issuerDn)
                val formatter = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US) }
                Text(
                    text =
                    "Valid: ${formatter.format(Date(certificate.notBeforeEpochMs))} → " +
                        formatter.format(Date(certificate.notAfterEpochMs)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onReject, modifier = Modifier.heightIn(min = MIN_TOUCH)) {
                Text("Cancel")
            }
        },
        confirmButton = {
            Button(onClick = onApprove, modifier = Modifier.heightIn(min = MIN_TOUCH)) {
                Text("Approve & Pin")
            }
        },
    )
}

@Composable
private fun CertMismatchAlertDialog(
    expectedPin: String,
    actualCertificate: ServerCertificateInfo,
    printerName: String,
    onAbort: () -> Unit,
    onTrustNew: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onAbort,
        icon = {
            Icon(
                Icons.Rounded.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
            )
        },
        title = {
            Text(
                "TLS Certificate Pin Mismatch!",
                color = MaterialTheme.colorScheme.error,
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "The certificate presented by $printerName does not match the pinned fingerprint. " +
                        "This could indicate a printer reset or a man-in-the-middle (MITM) attack. Connection refused.",
                    style = MaterialTheme.typography.bodySmall,
                )
                CertificateDetailBox(label = "Expected (Pinned) SHA-256", value = expectedPin)
                CertificateDetailBox(label = "Actual (Presented) SHA-256", value = actualCertificate.sha256Fingerprint)
                CertificateDetailBox(label = "Presented Subject", value = actualCertificate.subjectDn)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onTrustNew,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.heightIn(min = MIN_TOUCH),
            ) {
                Text("Forget Pin & Trust New")
            }
        },
        confirmButton = {
            Button(onClick = onAbort, modifier = Modifier.heightIn(min = MIN_TOUCH)) {
                Text("Abort Connection")
            }
        },
    )
}

@Composable
private fun CertificateDetailBox(label: String, value: String) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
            SelectionContainer {
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OrcaImportResultDialog(result: com.foldslice.bambu3mf.profile.ProfileImportResult, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Imported Profile: ${result.profileName}") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Detected Type: ${result.profileType.name}", style = MaterialTheme.typography.labelLarge)
                if (result.resolvedInheritanceChain.isNotEmpty()) {
                    Text(
                        text = "Inheritance Chain: ${result.resolvedInheritanceChain.joinToString(" → ")}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Text(
                    text = "Applied Keys (${result.appliedKeys.size})",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                )
                if (result.appliedKeys.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        result.appliedKeys.take(MAX_DISPLAYED_APPLIED_KEYS).forEach { key ->
                            AssistChip(onClick = {}, label = { Text(key) })
                        }
                    }
                }
                if (result.unsupportedKeys.isNotEmpty()) {
                    Text(
                        text = "Unsupported Keys Safely Ignored (${result.unsupportedKeys.size})",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.tertiary,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = result.unsupportedKeys.joinToString(", "),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (result.warnings.isNotEmpty()) {
                    Text(
                        text = "Warnings",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.Bold,
                    )
                    result.warnings.forEach { warning ->
                        Text("• $warning", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss, modifier = Modifier.heightIn(min = MIN_TOUCH)) {
                Text("Done")
            }
        },
    )
}

@Composable
private fun CloudSafeCompleteDialog(remotePath: String, printerName: String, onOpenBambuHandy: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text("Uploaded (Cloud-Safe Mode)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Sent to $printerName at $remotePath without interrupting Bambu Handy cloud access.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "To start printing, select the file on the printer's touchscreen USB/SD menu or check status in Bambu Handy.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FilledTonalButton(
                    onClick = onOpenBambuHandy,
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = MIN_TOUCH),
                ) {
                    Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Open Bambu Handy")
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss, modifier = Modifier.heightIn(min = MIN_TOUCH)) {
                Text("Done")
            }
        },
    )
}

@Composable
private fun LanDeveloperCompleteDialog(remotePath: String, printerName: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text("Upload & Auto-Start Sent") },
        text = {
            Text(
                "Uploaded $remotePath to $printerName and published MQTT project_file to start printing.",
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        confirmButton = {
            Button(onClick = onDismiss, modifier = Modifier.heightIn(min = MIN_TOUCH)) {
                Text("Done")
            }
        },
    )
}

@Composable
fun VaultResetNoticeBanner(notice: String, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.errorContainer,
        shape = MaterialTheme.shapes.small,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Rounded.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
            Text(
                text = notice,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = MIN_TOUCH)) {
                Text("Dismiss")
            }
        }
    }
}
