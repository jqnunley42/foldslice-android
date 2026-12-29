package com.foldslice.app.ui.components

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.foldslice.app.viewmodel.FoldSliceUiState
import com.foldslice.app.viewmodel.LanSendPhase

private val MIN_CTA_HEIGHT = 48.dp

@Composable
fun StickyActionBar(
    state: FoldSliceUiState,
    onSlicePlate: () -> Unit,
    onCancelSlice: () -> Unit,
    onToggleToolpathPreview: () -> Unit,
    onExport3mf: (share: Boolean) -> Unit,
    onExportRawGcode: (share: Boolean) -> Unit,
    onSendToPrinter: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showExportMenu by remember { mutableStateOf(false) }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 4.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Column(
                modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when {
                    state.isSlicing -> {
                        SlicingProgressRow(
                            fraction = state.sliceProgressFraction,
                            stage = state.sliceProgressStage,
                            onCancel = onCancelSlice,
                        )
                    }
                    state.lanSendPhase is LanSendPhase.Uploading -> {
                        val phase = state.lanSendPhase
                        LanTransferBanner(
                            label = "${phase.stage} (${(phase.fraction * 100).toInt()}%)",
                            fraction = phase.fraction,
                        )
                    }
                    state.lanSendPhase is LanSendPhase.Probing -> {
                        LanTransferBanner(label = "Connecting over TLS...", fraction = null)
                    }
                    state.lanSendPhase is LanSendPhase.StartingPrint -> {
                        LanTransferBanner(label = "Starting print on printer...", fraction = null)
                    }
                    state.slicedPlate == null -> {
                        if (state.gcodeValidation.hasErrors) {
                            Text(
                                text = "Custom G-code has safety validation errors.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        Button(
                            onClick = onSlicePlate,
                            enabled = state.objects.isNotEmpty() && !state.gcodeValidation.hasErrors,
                            modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = MIN_CTA_HEIGHT),
                        ) {
                            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Slice Plate")
                        }
                    }
                    else -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FilledTonalButton(
                                onClick = onToggleToolpathPreview,
                                modifier = Modifier.heightIn(min = MIN_CTA_HEIGHT),
                            ) {
                                Icon(Icons.Rounded.Layers, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(if (state.showToolpathPreview) "3D Model" else "Preview Layers")
                            }

                            Box {
                                OutlinedButton(
                                    onClick = { showExportMenu = true },
                                    enabled = !state.isBusyExporting,
                                    modifier = Modifier.heightIn(min = MIN_CTA_HEIGHT),
                                ) {
                                    Icon(Icons.Rounded.FileDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Export")
                                }
                                DropdownMenu(
                                    expanded = showExportMenu,
                                    onDismissRequest = { showExportMenu = false },
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("Save .gcode.3mf") },
                                        leadingIcon = { Icon(Icons.Rounded.FileDownload, contentDescription = null) },
                                        onClick = {
                                            showExportMenu = false
                                            onExport3mf(false)
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Share .gcode.3mf") },
                                        leadingIcon = { Icon(Icons.Rounded.Share, contentDescription = null) },
                                        onClick = {
                                            showExportMenu = false
                                            onExport3mf(true)
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Save raw .gcode") },
                                        leadingIcon = { Icon(Icons.Rounded.FileDownload, contentDescription = null) },
                                        onClick = {
                                            showExportMenu = false
                                            onExportRawGcode(false)
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Share raw .gcode") },
                                        leadingIcon = { Icon(Icons.Rounded.Share, contentDescription = null) },
                                        onClick = {
                                            showExportMenu = false
                                            onExportRawGcode(true)
                                        },
                                    )
                                }
                            }

                            Button(
                                onClick = onSendToPrinter,
                                enabled = !state.isLanBusy && !state.isBusyExporting,
                                modifier =
                                Modifier
                                    .weight(1f)
                                    .heightIn(min = MIN_CTA_HEIGHT),
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Send", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SlicingProgressRow(fraction: Float, stage: String, onCancel: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "${stage.ifBlank { "Slicing..." }} (${(fraction * 100).toInt()}%)",
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            LinearProgressIndicator(
                progress = { fraction.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        TextButton(
            onClick = onCancel,
            modifier = Modifier.heightIn(min = MIN_CTA_HEIGHT),
        ) {
            Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text("Cancel")
        }
    }
}

@Composable
private fun LanTransferBanner(label: String, fraction: Float?) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (fraction != null) {
            LinearProgressIndicator(
                progress = { fraction.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
    }
}
