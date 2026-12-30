package com.foldslice.app

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale

private const val BAMBU_HANDY_PACKAGE = "bbl.intl.bambulab.com"
private const val EXPORTS_DIR_NAME = "exports"
private const val MAX_JSON_PROFILE_BYTES = 2 * 1024 * 1024
private const val MAX_SCRIPT_BYTES = 2 * 1024 * 1024
private const val STREAM_BUFFER_BYTES = 16 * 1024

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

    private val openProject3mfLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                handleProject3mfPicked(uri)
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

        if (savedInstanceState == null) {
            handleIncomingIntent(intent)
        }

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
                            is FoldSliceUiEvent.CopyToClipboard -> copyTextToClipboard(event.label, event.text)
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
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

    private fun handleIncomingIntent(incomingIntent: Intent?) {
        if (incomingIntent == null) return
        when (incomingIntent.action) {
            Intent.ACTION_SEND -> handleActionSendIntent(incomingIntent)
            Intent.ACTION_VIEW -> incomingIntent.data?.let { uri -> handleActionViewUri(uri) }
        }
    }

    private fun handleActionSendIntent(incomingIntent: Intent) {
        val sharedText = incomingIntent.getStringExtra(Intent.EXTRA_TEXT)
        if (!sharedText.isNullOrBlank()) {
            viewModel.cadOps.handleIncomingSharedText(sharedText)
            return
        }
        val streamUri = readStreamUriExtra(incomingIntent) ?: return
        handleActionViewUri(streamUri)
    }

    private fun handleActionViewUri(uri: Uri) {
        lifecycleScope.launch {
            val (displayName, declaredSize) = withContext(Dispatchers.IO) { queryDisplayNameAndSize(uri) }
            val safeName = displayName ?: uri.lastPathSegment ?: "shared_file"
            val lower = safeName.lowercase(Locale.ROOT)
            when {
                lower.endsWith(".scad") || lower.endsWith(".py") || lower.endsWith(".fcmacro") ->
                    readAndOpenScriptUri(uri, safeName)
                lower.endsWith(".3mf") ->
                    viewModel.workspaceOps.importProject3mf(
                        fileName = safeName,
                        inputProvider = {
                            contentResolver.openInputStream(uri)
                                ?: throw IOException("Unable to open selected 3MF stream.")
                        },
                    )
                lower.endsWith(".stl") || lower.endsWith(".obj") ->
                    viewModel.importMeshStream(
                        fileName = safeName,
                        declaredSizeBytes = declaredSize,
                        inputProvider = {
                            contentResolver.openInputStream(uri)
                                ?: throw IOException("Unable to open selected mesh stream.")
                        },
                    )
                else -> readAndOpenScriptUri(uri, safeName)
            }
        }
    }

    private suspend fun readAndOpenScriptUri(uri: Uri, safeName: String) {
        try {
            val bytes =
                withContext(Dispatchers.IO) {
                    contentResolver.openInputStream(uri)?.use { stream ->
                        readBoundedBytes(stream, MAX_SCRIPT_BYTES + 1)
                    } ?: throw IOException("Unable to open shared script stream.")
                }
            if (bytes.size > MAX_SCRIPT_BYTES) {
                viewModel.showMessage("Shared script exceeds the 2 MB size limit.")
                return
            }
            val text = bytes.toString(Charsets.UTF_8)
            val lower = safeName.lowercase(Locale.ROOT)
            if (lower.endsWith(".scad") || lower.endsWith(".py") || lower.endsWith(".fcmacro")) {
                viewModel.cadOps.handleIncomingScriptFile(safeName, text)
            } else {
                viewModel.cadOps.handleIncomingSharedText(text)
            }
        } catch (error: IOException) {
            viewModel.showMessage("Unable to read shared file (${error.javaClass.simpleName}).")
        } catch (error: SecurityException) {
            viewModel.showMessage("Permission denied reading shared file (${error.javaClass.simpleName}).")
        }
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
        onAddPlate = { viewModel.workspaceOps.addPlate() },
        onSelectPlate = viewModel.workspaceOps::selectPlate,
        onDeletePlate = viewModel.workspaceOps::deletePlate,
        onUndo = viewModel.workspaceOps::undo,
        onRedo = viewModel.workspaceOps::redo,
        onSetToolpathColorMode = viewModel.workspaceOps::setToolpathColorMode,
        onSetDragMoveMode = viewModel.workspaceOps::setDragMoveMode,
        onObjectDraggedOnPlate = viewModel.workspaceOps::onObjectDraggedOnPlate,
        onObjectDragFinished = viewModel.workspaceOps::onObjectDragFinished,
        onSetNonUniformScaleEnabled = viewModel.workspaceOps::setNonUniformScaleEnabled,
        onScaleAxes = viewModel.workspaceOps::scaleSelectedObjectAxes,
        onSetRotationDeg = viewModel.workspaceOps::setSelectedObjectRotationDeg,
        onSetNozzleIsHardened = viewModel.configOps::setNozzleIsHardened,
        onSetSlotPaOverride = viewModel.configOps::setSlotPressureAdvanceOverride,
        onSyncAmsFromPrinter = viewModel.configOps::syncAmsFromPrinter,
        onOpenCalibrationDialog = viewModel.workspaceOps::openCalibrationDialog,
        onGenerateCalibrationPlate = viewModel.workspaceOps::generateCalibrationPlate,
        onOpenCadStudio = viewModel.cadOps::openCadStudio,
        onCloseCadStudio = viewModel.cadOps::closeCadStudio,
        onUpdateCadSource = viewModel.cadOps::updateCadScriptSource,
        onUpdateCadCustomizerParam = viewModel.cadOps::updateCadCustomizerParam,
        onCompileCadScript = viewModel.cadOps::compileCadScript,
        onPlaceCompiledCad = viewModel.cadOps::placeCompiledCadOnPlate,
        onCopyCadErrorForGemini = viewModel.cadOps::copyCadErrorPromptForGemini,
        onSaveCompanionConfig = viewModel.cadOps::saveCompanionConfig,
        onClearCompanionConfig = viewModel.cadOps::clearCompanionConfig,
        onDiscoverPrinters = { viewModel.lanOps.discoverPrintersOnWifi() },
        onCancelPrinterDiscovery = viewModel.lanOps::cancelPrinterDiscovery,
        onSendPrintControl = viewModel.lanOps::sendPrintControl,
        onSetChamberLight = viewModel.lanOps::setChamberLight,
        onRequestExportProject3mf = viewModel.workspaceOps::exportProject3mf,
        onRequestImportProject3mf = { openProject3mfLauncher.launch(arrayOf("*/*")) },
    )

    private fun handleProject3mfPicked(uri: Uri) {
        lifecycleScope.launch {
            val (displayName, _) = withContext(Dispatchers.IO) { queryDisplayNameAndSize(uri) }
            val safeFileName = displayName ?: uri.lastPathSegment ?: "project.3mf"
            viewModel.workspaceOps.importProject3mf(
                fileName = safeFileName,
                inputProvider = {
                    contentResolver.openInputStream(uri)
                        ?: throw IOException("Unable to open selected 3MF project stream.")
                },
            )
        }
    }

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

    private fun readBoundedBytes(stream: InputStream, limit: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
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
                ExportTarget.GCODE_3MF, ExportTarget.PROJECT_3MF -> create3mfLauncher.launch(artifact.fileName)
                ExportTarget.RAW_GCODE -> createGcodeLauncher.launch(artifact.fileName)
                ExportTarget.ORCA_JSON -> createJsonLauncher.launch(artifact.fileName)
            }
        } catch (error: ActivityNotFoundException) {
            viewModel.consumePendingExportArtifact()?.let { cleanupArtifactSource(it) }
            viewModel.showMessage("No document picker available (${error.javaClass.simpleName}).")
        }
    }

    private fun writePendingArtifactTo(uri: Uri?) {
        val artifact = viewModel.consumePendingExportArtifact() ?: return
        if (uri == null) {
            cleanupArtifactSource(artifact)
            return
        }
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    contentResolver.openOutputStream(uri)?.use { out ->
                        val sourceFile = artifact.sourceFile
                        if (sourceFile != null) {
                            FileInputStream(sourceFile).use { input ->
                                input.copyTo(out, STREAM_BUFFER_BYTES)
                            }
                        } else {
                            out.write(artifact.bytes)
                        }
                        out.flush()
                    } ?: throw IOException("Output stream unavailable.")
                }
                viewModel.showMessage("Saved ${artifact.fileName}.")
            } catch (error: IOException) {
                viewModel.showMessage("Failed to save ${artifact.fileName} (${error.javaClass.simpleName}).")
            } catch (error: SecurityException) {
                viewModel.showMessage("Write permission denied for ${artifact.fileName} (${error.javaClass.simpleName}).")
            } finally {
                withContext(Dispatchers.IO) { cleanupArtifactSource(artifact) }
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
                        val destFile = File(exportDir, safeName)
                        val sourceFile = artifact.sourceFile
                        if (sourceFile != null) {
                            FileInputStream(sourceFile).use { input ->
                                FileOutputStream(destFile).use { out ->
                                    input.copyTo(out, STREAM_BUFFER_BYTES)
                                    out.flush()
                                }
                            }
                        } else {
                            destFile.writeBytes(artifact.bytes)
                        }
                        destFile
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
            } finally {
                withContext(Dispatchers.IO) { cleanupArtifactSource(artifact) }
            }
        }
    }

    private fun cleanupArtifactSource(artifact: ExportedArtifact) {
        val file = artifact.sourceFile
        if (artifact.deleteSourceAfterUse && file != null && file.exists()) {
            file.delete()
        }
    }

    private fun copyTextToClipboard(label: String, text: String) {
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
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

    private fun queryDisplayNameAndSize(uri: Uri): Pair<String?, Long?> = try {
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

private fun readStreamUriExtra(intent: Intent): Uri? = androidx.core.content.IntentCompat.getParcelableExtra(
    intent,
    Intent.EXTRA_STREAM,
    Uri::class.java,
)
