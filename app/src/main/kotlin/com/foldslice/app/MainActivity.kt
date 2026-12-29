package com.foldslice.app

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.foldslice.app.network.WifiNetworkSocketBinder
import com.foldslice.app.ui.FoldSliceActions
import com.foldslice.app.ui.FoldSliceApp
import com.foldslice.app.ui.theme.FoldSliceTheme
import com.foldslice.app.viewmodel.ExportTarget
import com.foldslice.app.viewmodel.ExportedArtifact
import com.foldslice.app.viewmodel.FoldSliceDependencies
import com.foldslice.app.viewmodel.FoldSliceUiEvent
import com.foldslice.app.viewmodel.FoldSliceViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

private const val BAMBU_HANDY_PACKAGE = "bbl.intl.bambulab.com"
private const val EXPORTS_DIR_NAME = "exports"
private const val MAX_JSON_PROFILE_BYTES = 2 * 1024 * 1024
private const val JSON_READ_BUFFER_BYTES = 8192

class MainActivity : ComponentActivity() {
    private lateinit var socketBinder: WifiNetworkSocketBinder

    private val viewModel: FoldSliceViewModel by viewModels {
        object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                if (modelClass.isAssignableFrom(FoldSliceViewModel::class.java)) {
                    val deps = FoldSliceDependencies.createProduction(applicationContext, socketBinder)
                    val vm = FoldSliceViewModel(deps)
                    return modelClass.cast(vm) ?: error("Unable to cast FoldSliceViewModel.")
                }
                throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
            }
        }
    }

    private val openMeshLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                handleMeshDocumentPicked(uri)
            }
        }

    private val openOrcaJsonLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                handleOrcaJsonPicked(uri)
            }
        }

    private val create3mfLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument(ExportTarget.GCODE_3MF.mimeType)) { uri ->
            writePendingArtifactTo(uri)
        }

    private val createGcodeLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument(ExportTarget.RAW_GCODE.mimeType)) { uri ->
            writePendingArtifactTo(uri)
        }

    private val createJsonLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument(ExportTarget.ORCA_JSON.mimeType)) { uri ->
            writePendingArtifactTo(uri)
        }

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        socketBinder = WifiNetworkSocketBinder(applicationContext)
        socketBinder.startMonitoring()

        setContent {
            val state by viewModel.uiState.collectAsStateWithLifecycle()
            val windowSizeClass = calculateWindowSizeClass(this)
            val actions = remember(viewModel) { buildActions() }

            LaunchedEffect(viewModel) {
                lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    viewModel.events.collect { event ->
                        when (event) {
                            is FoldSliceUiEvent.LaunchCreateDocument -> launchCreateDocument(event.artifact)
                            is FoldSliceUiEvent.LaunchShareFile -> launchShareSheet(event.artifact)
                        }
                    }
                }
            }

            FoldSliceTheme(themeMode = state.themeMode) {
                FoldSliceApp(
                    state = state,
                    windowWidthSizeClass = windowSizeClass.widthSizeClass,
                    actions = actions,
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshWifiStatus()
    }

    override fun onDestroy() {
        if (::socketBinder.isInitialized) {
            socketBinder.close()
        }
        super.onDestroy()
    }

    private fun buildActions(): FoldSliceActions = FoldSliceActions(
        onOpenImportPicker = viewModel::openDemoAndImportPicker,
        onImportMeshFile = { openMeshLauncher.launch(arrayOf("*/*")) },
        onLoadDemoModel = viewModel::loadDemoModel,
        onSelectObject = viewModel::selectObject,
        onDeleteSelected = viewModel::deleteSelectedObject,
        onDuplicateSelected = viewModel::duplicateSelectedObject,
        onAssignObjectAmsSlot = viewModel::assignSelectedObjectAmsSlot,
        onAssignObjectHotend = viewModel::assignSelectedObjectHotend,
        onSelectTransformTool = viewModel::setActiveTransformTool,
        onSetMoveStepMm = viewModel::setMoveStepMm,
        onNudgeObject = viewModel::nudgeSelectedObject,
        onRotate90 = viewModel::rotateSelectedObject90,
        onScalePercent = viewModel::scaleSelectedObjectPercent,
        onAutoLayFlat = viewModel::autoLayFlatSelectedObject,
        onToggleLayFlatPickMode = { viewModel.toggleLayFlatPickMode() },
        onFacePickedForLayFlat = viewModel::onFacePickedForLayFlat,
        onCenterObject = viewModel::centerSelectedObjectOnPlate,
        onAutoArrange = viewModel::autoArrangePlate,
        onResetCamera = viewModel::resetCamera,
        onToggleOverhangHeatTint = viewModel::toggleOverhangHeatTint,
        onToggleToolpathPreview = { viewModel.toggleToolpathPreview() },
        onToggleTravelMoves = viewModel::toggleTravelMoves,
        onSelectLayer = viewModel::selectLayer,
        onSelectThemeMode = viewModel::setThemeMode,
        onSetAdvancedMode = viewModel::setAdvancedMode,
        onSelectPrinter = viewModel.configOps::selectPrinter,
        onSelectNozzle = viewModel.configOps::selectNozzle,
        onSelectHotendMode = viewModel.configOps::selectHotendMode,
        onSelectPlateType = viewModel.configOps::selectPlateType,
        onSelectAmsSlot = viewModel.configOps::selectActiveAmsSlot,
        onAssignFilamentToSlot = viewModel.configOps::assignFilamentToAmsSlot,
        onUpdateAmsSlotUnitType = viewModel.configOps::updateAmsSlotUnitType,
        onUpdateAmsSlotHotend = viewModel.configOps::updateAmsSlotHotend,
        onSelectStrengthPreset = viewModel.configOps::selectStrengthPreset,
        onUpdateConfig = viewModel.configOps::updateConfig,
        onResetSetting = viewModel.configOps::resetSetting,
        onResetAllModified = viewModel.configOps::resetAllModifiedSettings,
        onAdvancedSearchChange = viewModel.configOps::updateSearchQuery,
        onToggleModifiedOnly = viewModel.configOps::toggleModifiedOnly,
        onToggleSection = viewModel.configOps::toggleSectionExpanded,
        onRequestImportOrcaJson = { openOrcaJsonLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) },
        onRequestExportOrcaJson = { viewModel.configOps.exportOrcaProfileJson() },
        onLoadSavedOrcaProfile = viewModel.configOps::loadSavedOrcaProfile,
        onDeleteSavedOrcaProfile = viewModel.configOps::deleteSavedOrcaProfile,
        onSlicePlate = viewModel::slicePlate,
        onCancelSlice = viewModel::cancelSlice,
        onExport3mf = viewModel::exportGcode3mf,
        onExportRawGcode = viewModel::exportRawGcode,
        onOpenPrinterDialog = viewModel::openPrinterConfigDialog,
        onSavePrinterProfile = viewModel.lanOps::savePrinterProfile,
        onForgetPrinterPin = viewModel.lanOps::forgetSavedPrinterPin,
        onClearPrinterProfile = viewModel.lanOps::clearSavedPrinterProfile,
        onRefreshTelemetry = viewModel.lanOps::refreshPrinterTelemetry,
        onSendToPrinter = viewModel.lanOps::sendPlateToPrinter,
        onApproveTofu = viewModel.lanOps::approveTofuCertificate,
        onTrustNewCertAfterMismatch = viewModel.lanOps::trustNewCertificateAfterMismatch,
        onRejectCertificate = viewModel.lanOps::rejectCertificateDialog,
        onOpenBambuHandy = ::openBambuHandyApp,
        onDismissDialog = viewModel::dismissDialog,
        onDismissSnackbar = viewModel::dismissSnackbar,
        onDismissVaultNotice = viewModel::dismissVaultResetNotice,
    )

    private fun handleMeshDocumentPicked(uri: Uri) {
        lifecycleScope.launch {
            val (displayName, declaredSize) = withContext(Dispatchers.IO) { queryDisplayNameAndSize(uri) }
            val safeFileName = displayName ?: uri.lastPathSegment ?: "model.stl"
            viewModel.importMeshStream(
                fileName = safeFileName,
                declaredSizeBytes = declaredSize,
                inputProvider = {
                    contentResolver.openInputStream(uri)
                        ?: throw IOException("Unable to open selected document stream.")
                },
            )
        }
    }

    private fun handleOrcaJsonPicked(uri: Uri) {
        lifecycleScope.launch {
            try {
                val bytes =
                    withContext(Dispatchers.IO) {
                        contentResolver.openInputStream(uri)?.use { stream ->
                            readBoundedBytes(stream, MAX_JSON_PROFILE_BYTES + 1)
                        } ?: throw IOException("Unable to open selected JSON profile.")
                    }
                if (bytes.size > MAX_JSON_PROFILE_BYTES) {
                    viewModel.showMessage("Profile JSON exceeds the 2 MB size limit.")
                    return@launch
                }
                viewModel.configOps.importOrcaProfileJson(bytes.toString(Charsets.UTF_8))
            } catch (error: IOException) {
                viewModel.showMessage("Unable to read JSON profile (${error.javaClass.simpleName}).")
            } catch (error: SecurityException) {
                viewModel.showMessage("Permission denied reading JSON profile (${error.javaClass.simpleName}).")
            }
        }
    }

    private fun readBoundedBytes(stream: java.io.InputStream, limit: Int): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(JSON_READ_BUFFER_BYTES)
        var total = 0
        while (total < limit) {
            val toRead = minOf(buffer.size, limit - total)
            val read = stream.read(buffer, 0, toRead)
            if (read == -1) {
                break
            }
            output.write(buffer, 0, read)
            total += read
        }
        return output.toByteArray()
    }

    private fun launchCreateDocument(artifact: ExportedArtifact) {
        viewModel.setPendingExportArtifact(artifact)
        try {
            when (artifact.target) {
                ExportTarget.GCODE_3MF -> create3mfLauncher.launch(artifact.fileName)
                ExportTarget.RAW_GCODE -> createGcodeLauncher.launch(artifact.fileName)
                ExportTarget.ORCA_JSON -> createJsonLauncher.launch(artifact.fileName)
            }
        } catch (error: ActivityNotFoundException) {
            viewModel.consumePendingExportArtifact()
            viewModel.showMessage("No document picker available (${error.javaClass.simpleName}).")
        }
    }

    private fun writePendingArtifactTo(uri: Uri?) {
        val artifact = viewModel.consumePendingExportArtifact()
        if (uri == null || artifact == null) {
            return
        }
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(artifact.bytes)
                        out.flush()
                    } ?: throw IOException("Output stream unavailable.")
                }
                viewModel.showMessage("Saved ${artifact.fileName}.")
            } catch (error: IOException) {
                viewModel.showMessage("Failed to save ${artifact.fileName} (${error.javaClass.simpleName}).")
            } catch (error: SecurityException) {
                viewModel.showMessage("Write permission denied for ${artifact.fileName} (${error.javaClass.simpleName}).")
            }
        }
    }

    private fun launchShareSheet(artifact: ExportedArtifact) {
        lifecycleScope.launch {
            try {
                val shareFile =
                    withContext(Dispatchers.IO) {
                        val exportDir = File(cacheDir, EXPORTS_DIR_NAME).apply { mkdirs() }
                        val safeName = File(artifact.fileName).name
                        File(exportDir, safeName).also { file -> file.writeBytes(artifact.bytes) }
                    }
                val contentUri =
                    FileProvider.getUriForFile(
                        this@MainActivity,
                        "${BuildConfig.APPLICATION_ID}.fileprovider",
                        shareFile,
                    )
                val shareIntent =
                    Intent(Intent.ACTION_SEND).apply {
                        type = artifact.mimeType
                        putExtra(Intent.EXTRA_STREAM, contentUri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                startActivity(Intent.createChooser(shareIntent, "Share ${artifact.fileName}"))
            } catch (error: IOException) {
                viewModel.showMessage("Unable to prepare share file (${error.javaClass.simpleName}).")
            } catch (error: SecurityException) {
                viewModel.showMessage("Permission denied preparing share file (${error.javaClass.simpleName}).")
            } catch (error: IllegalArgumentException) {
                viewModel.showMessage("Invalid share target for ${artifact.fileName} (${error.javaClass.simpleName}).")
            } catch (error: ActivityNotFoundException) {
                viewModel.showMessage("No app available to share ${artifact.fileName} (${error.javaClass.simpleName}).")
            }
        }
    }

    private fun openBambuHandyApp() {
        val launchIntent = packageManager.getLaunchIntentForPackage(BAMBU_HANDY_PACKAGE)
        if (launchIntent == null) {
            viewModel.lanOps.onBambuHandyUnavailable()
            return
        }
        try {
            startActivity(launchIntent)
        } catch (_: ActivityNotFoundException) {
            viewModel.lanOps.onBambuHandyUnavailable()
        }
    }

    private fun queryDisplayNameAndSize(uri: Uri): Pair<String?, Long?> {
        return try {
            contentResolver
                .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { cursor ->
                    if (!cursor.moveToFirst()) return@use null to null
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    val name = if (nameIdx >= 0 && !cursor.isNull(nameIdx)) cursor.getString(nameIdx) else null
                    val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else null
                    name to size
                } ?: (null to null)
        } catch (_: SecurityException) {
            null to null
        } catch (_: IllegalArgumentException) {
            null to null
        }
    }
}
