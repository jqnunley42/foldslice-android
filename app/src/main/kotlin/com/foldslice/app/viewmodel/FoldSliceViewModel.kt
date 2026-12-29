package com.foldslice.app.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.foldslice.app.data.AppThemeMode
import com.foldslice.app.data.RecentPlateSummary
import com.foldslice.slicercore.model.HotendMode
import com.foldslice.slicercore.model.Mesh3D
import com.foldslice.slicercore.model.PlateObject
import com.foldslice.slicercore.model.SlicerException
import com.foldslice.slicercore.transform.AutoArranger
import com.foldslice.slicercore.transform.MeshTransformOps
import com.foldslice.slicercore.transform.RotationAxis
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

private const val DUPLICATE_OFFSET_MM = 12.0
private const val AUTO_ARRANGE_SPACING_MM = 4.0
private const val MIN_SCALE_PERCENT = 10.0
private const val MAX_SCALE_PERCENT = 500.0

class FoldSliceViewModel(private val deps: FoldSliceDependencies) : ViewModel() {
    private val _uiState = MutableStateFlow(FoldSliceUiState(isWifiConnected = deps.wifiStatusProvider()))
    val uiState: StateFlow<FoldSliceUiState> = _uiState.asStateFlow()

    private val _events = Channel<FoldSliceUiEvent>(capacity = Channel.BUFFERED)
    val events: Flow<FoldSliceUiEvent> = _events.receiveAsFlow()

    val configOps: FoldSliceConfigController =
        FoldSliceConfigController(
            uiState = _uiState,
            scope = viewModelScope,
            deps = deps,
            emitEvent = { event -> _events.send(event) },
        )

    val lanOps: PrinterLanController =
        PrinterLanController(
            uiState = _uiState,
            scope = viewModelScope,
            deps = deps,
        )

    private val nextObjectId = AtomicInteger(1)
    private var activeSliceCancelFlag: AtomicBoolean? = null
    private var sliceJob: Job? = null
    private var pendingExportArtifact: ExportedArtifact? = null
    private var didBootstrapPreferences = false

    fun setPendingExportArtifact(artifact: ExportedArtifact?) {
        pendingExportArtifact = artifact
    }

    fun consumePendingExportArtifact(): ExportedArtifact? {
        val artifact = pendingExportArtifact
        pendingExportArtifact = null
        return artifact
    }

    init {
        loadInitialState()
    }

    private fun loadInitialState() {
        viewModelScope.launch {
            val savedPrinter =
                withContext(deps.dispatchers.io) { runCatching { deps.credentialStore.loadPrinterProfile() }.getOrNull() }
            val resetNotice =
                withContext(deps.dispatchers.io) { runCatching { deps.credentialStore.consumeVaultResetNotice() }.getOrNull() }
            val initialPrefs = runCatching { deps.preferencesStore.preferencesState.first() }.getOrNull()

            if (initialPrefs != null && !didBootstrapPreferences) {
                didBootstrapPreferences = true
                val clampedConfig = FoldSliceDomainHelpers.clampConfigToPrinter(initialPrefs.activeSlicerConfig)
                val baseline = FoldSliceDomainHelpers.buildBaselineFor(clampedConfig)
                val validation = FoldSliceDomainHelpers.validateGcode(clampedConfig)
                _uiState.update { current ->
                    current.copy(
                        themeMode = initialPrefs.themeMode,
                        isAdvancedMode = initialPrefs.isAdvancedMode,
                        activeConfig = clampedConfig,
                        baselineConfig = baseline,
                        savedOrcaProfiles = initialPrefs.savedOrcaProfiles,
                        recentPlates = initialPrefs.recentPlates,
                        lastTelemetry = initialPrefs.lastPrinterTelemetry,
                        savedPrinterProfile = savedPrinter,
                        vaultResetNotice = resetNotice,
                        gcodeValidation = validation,
                        isWifiConnected = deps.wifiStatusProvider(),
                    )
                }
            } else {
                _uiState.update { current ->
                    current.copy(
                        savedPrinterProfile = savedPrinter,
                        vaultResetNotice = resetNotice,
                        isWifiConnected = deps.wifiStatusProvider(),
                    )
                }
            }

            deps.preferencesStore.preferencesState.collect { prefs ->
                _uiState.update { current ->
                    current.copy(
                        savedOrcaProfiles = prefs.savedOrcaProfiles,
                        recentPlates = prefs.recentPlates,
                        lastTelemetry = prefs.lastPrinterTelemetry ?: current.lastTelemetry,
                    )
                }
            }
        }
    }

    fun refreshWifiStatus() {
        _uiState.update { it.copy(isWifiConnected = deps.wifiStatusProvider()) }
    }

    fun dismissSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    fun dismissVaultResetNotice() {
        _uiState.update { it.copy(vaultResetNotice = null) }
    }

    fun showMessage(message: String) {
        _uiState.update { it.copy(snackbarMessage = message) }
    }

    fun openDemoAndImportPicker() {
        _uiState.update { it.copy(pendingDialog = PendingDialog.DemoAndImportPicker) }
    }

    fun openPrinterConfigDialog() {
        refreshWifiStatus()
        _uiState.update { it.copy(pendingDialog = PendingDialog.PrinterConfig) }
    }

    fun dismissDialog() {
        _uiState.update { it.copy(pendingDialog = PendingDialog.None) }
    }

    fun setThemeMode(mode: AppThemeMode) {
        _uiState.update { it.copy(themeMode = mode) }
        viewModelScope.launch { deps.preferencesStore.setThemeMode(mode) }
    }

    fun setAdvancedMode(enabled: Boolean) {
        _uiState.update { it.copy(isAdvancedMode = enabled) }
        viewModelScope.launch { deps.preferencesStore.setAdvancedMode(enabled) }
    }

    fun loadDemoModel(type: DemoModelType) {
        addMeshesToPlate(listOf(type.createMesh()), sourceLabel = type.displayName)
        dismissDialog()
    }

    fun importMeshStream(fileName: String, declaredSizeBytes: Long?, inputProvider: () -> InputStream) {
        _uiState.update { it.copy(isBusyImportingMesh = true, pendingDialog = PendingDialog.None) }
        viewModelScope.launch {
            try {
                val meshes =
                    withContext(deps.dispatchers.io) {
                        deps.meshImporter.parse(fileName = fileName, inputProvider = inputProvider, declaredSizeBytes = declaredSizeBytes)
                    }
                if (meshes.isEmpty()) {
                    _uiState.update {
                        it.copy(isBusyImportingMesh = false, snackbarMessage = "No valid 3D mesh geometry found in '$fileName'.")
                    }
                    return@launch
                }
                addMeshesToPlate(meshes, sourceLabel = fileName)
                _uiState.update { it.copy(isBusyImportingMesh = false) }
            } catch (error: SlicerException) {
                _uiState.update {
                    it.copy(isBusyImportingMesh = false, snackbarMessage = error.message ?: "Failed to import '$fileName'.")
                }
            } catch (error: IOException) {
                _uiState.update {
                    it.copy(
                        isBusyImportingMesh = false,
                        snackbarMessage = "Unable to read '$fileName' (${error.javaClass.simpleName}).",
                    )
                }
            } catch (error: SecurityException) {
                _uiState.update {
                    it.copy(
                        isBusyImportingMesh = false,
                        snackbarMessage = "Permission denied reading '$fileName' (${error.javaClass.simpleName}).",
                    )
                }
            } catch (error: IllegalArgumentException) {
                _uiState.update {
                    it.copy(
                        isBusyImportingMesh = false,
                        snackbarMessage = "Malformed format or metadata in '$fileName' (${error.javaClass.simpleName}).",
                    )
                }
            }
        }
    }

    fun selectObject(objectId: String?) {
        _uiState.update { it.copy(selectedObjectId = objectId) }
    }

    fun deleteSelectedObject() {
        _uiState.update { current ->
            val targetId = current.selectedObjectId ?: return@update current
            val remaining = current.objects.filterNot { it.id == targetId }
            current.copy(
                objects = remaining,
                selectedObjectId = remaining.lastOrNull()?.id,
                slicedPlate = null,
                showToolpathPreview = false,
                selectedLayerIndex = 0,
                isLayFlatPickMode = false,
            )
        }
    }

    fun duplicateSelectedObject() {
        val current = _uiState.value
        val target = current.selectedObject ?: return
        val copyObj =
            MeshTransformOps.translate(
                target.copy(id = "obj_${nextObjectId.getAndIncrement()}", name = "${target.name} Copy"),
                dx = DUPLICATE_OFFSET_MM,
                dy = DUPLICATE_OFFSET_MM,
                dz = 0.0,
            )
        val combined = current.objects + copyObj
        val printer = current.activePrinter
        val hotendMode = current.activeConfig.hotendMode
        viewModelScope.launch {
            val arranged =
                withContext(deps.dispatchers.default) {
                    runCatching {
                        AutoArranger.arrange(combined, printer, hotendMode, AUTO_ARRANGE_SPACING_MM)
                    }.getOrDefault(combined)
                }
            _uiState.update { state ->
                state.copy(
                    objects = arranged,
                    selectedObjectId = copyObj.id,
                    slicedPlate = null,
                    showToolpathPreview = false,
                    selectedLayerIndex = 0,
                )
            }
        }
    }

    fun assignSelectedObjectAmsSlot(slot1Based: Int) {
        updateSelectedObject { obj ->
            val hotendForSlot =
                if (_uiState.value.activePrinter.isDualNozzle) {
                    _uiState.value.activeConfig.amsSlots
                        .firstOrNull { it.slot1Based == slot1Based }
                        ?.assignedHotendIndex
                        ?: obj.hotendIndex
                } else {
                    0
                }
            obj.copy(amsSlot1Based = slot1Based, hotendIndex = hotendForSlot)
        }
    }

    fun assignSelectedObjectHotend(hotendIndex: Int) {
        val clamped = if (_uiState.value.activePrinter.isDualNozzle) hotendIndex.coerceIn(0, 1) else 0
        updateSelectedObject { obj -> obj.copy(hotendIndex = clamped) }
    }

    fun setActiveTransformTool(tool: TransformTool) {
        _uiState.update { current ->
            current.copy(
                activeTransformTool = tool,
                isLayFlatPickMode = if (tool != TransformTool.LAY_FLAT) false else current.isLayFlatPickMode,
            )
        }
    }

    fun setMoveStepMm(stepMm: Double) {
        if (stepMm > 0.0 && stepMm.isFinite()) {
            _uiState.update { it.copy(moveStepMm = stepMm) }
        }
    }

    fun nudgeSelectedObject(dx: Double = 0.0, dy: Double = 0.0, dz: Double = 0.0) {
        updateSelectedObjectWithTransform { obj -> MeshTransformOps.translate(obj, dx = dx, dy = dy, dz = dz) }
    }

    fun rotateSelectedObject90(axis: RotationAxis, clockwise: Boolean = false) {
        updateSelectedObjectWithTransform { obj -> MeshTransformOps.dropToBed(MeshTransformOps.rotate90(obj, axis, clockwise)) }
    }

    fun scaleSelectedObjectPercent(percent: Double) {
        val clamped = percent.coerceIn(MIN_SCALE_PERCENT, MAX_SCALE_PERCENT)
        updateSelectedObjectWithTransform { obj -> MeshTransformOps.dropToBed(MeshTransformOps.scalePercent(obj, sxPercent = clamped)) }
    }

    fun autoLayFlatSelectedObject() {
        _uiState.update { it.copy(isLayFlatPickMode = false) }
        updateSelectedObjectWithTransform { obj -> MeshTransformOps.autoLayFlat(obj) }
    }

    fun toggleLayFlatPickMode(enabled: Boolean = !_uiState.value.isLayFlatPickMode) {
        if (_uiState.value.objects.isEmpty()) {
            showMessage("Load a model before picking a face to lay flat.")
            return
        }
        _uiState.update {
            it.copy(
                isLayFlatPickMode = enabled,
                activeTransformTool = if (enabled) TransformTool.LAY_FLAT else it.activeTransformTool,
                showToolpathPreview = if (enabled) false else it.showToolpathPreview,
            )
        }
    }

    fun onFacePickedForLayFlat(objectId: String, triangleIndex: Int) {
        val target = _uiState.value.objects.firstOrNull { it.id == objectId } ?: return
        try {
            val flattened = MeshTransformOps.layFlatOnFace(target, triangleIndex)
            _uiState.update { state ->
                state.copy(
                    objects = state.objects.map { if (it.id == objectId) flattened else it },
                    selectedObjectId = objectId,
                    isLayFlatPickMode = false,
                    slicedPlate = null,
                    showToolpathPreview = false,
                    selectedLayerIndex = 0,
                    snackbarMessage = "Laid '${target.name}' flat on selected face.",
                )
            }
        } catch (error: SlicerException) {
            _uiState.update {
                it.copy(isLayFlatPickMode = false, snackbarMessage = error.message ?: "Unable to lay flat on that face.")
            }
        }
    }

    fun centerSelectedObjectOnPlate() {
        val printer = _uiState.value.activePrinter
        val hotendMode = _uiState.value.activeConfig.hotendMode
        updateSelectedObjectWithTransform { obj ->
            MeshTransformOps.dropToBed(MeshTransformOps.centerOnPlate(obj, printer, hotendMode))
        }
    }

    fun autoArrangePlate() {
        val current = _uiState.value
        if (current.objects.isEmpty()) return
        val objectsSnapshot = current.objects
        val printer = current.activePrinter
        val hotendMode = current.activeConfig.hotendMode
        viewModelScope.launch {
            try {
                val arranged =
                    withContext(deps.dispatchers.default) {
                        AutoArranger.arrange(objectsSnapshot, printer, hotendMode, AUTO_ARRANGE_SPACING_MM)
                    }
                _uiState.update {
                    it.copy(
                        objects = arranged,
                        slicedPlate = null,
                        showToolpathPreview = false,
                        selectedLayerIndex = 0,
                        snackbarMessage = "Auto-arranged ${arranged.size} object${if (arranged.size == 1) "" else "s"}.",
                    )
                }
            } catch (error: SlicerException.OutOfPrintableBounds) {
                _uiState.update { it.copy(snackbarMessage = error.message ?: "Objects exceed printable build plate bounds.") }
            } catch (error: SlicerException.InvalidGeometry) {
                _uiState.update { it.copy(snackbarMessage = error.message ?: "Unable to arrange objects.") }
            }
        }
    }

    fun resetCamera() {
        _uiState.update { it.copy(resetCameraTrigger = it.resetCameraTrigger + 1) }
    }

    fun toggleOverhangHeatTint() {
        _uiState.update { it.copy(showOverhangHeatTint = !it.showOverhangHeatTint) }
    }

    fun toggleToolpathPreview(show: Boolean = !_uiState.value.showToolpathPreview) {
        if (_uiState.value.slicedPlate == null) return
        _uiState.update { it.copy(showToolpathPreview = show, isLayFlatPickMode = if (show) false else it.isLayFlatPickMode) }
    }

    fun toggleTravelMoves() {
        _uiState.update { it.copy(showTravelMoves = !it.showTravelMoves) }
    }

    fun selectLayer(layerIndex: Int) {
        _uiState.update { current ->
            current.copy(selectedLayerIndex = layerIndex.coerceIn(0, (current.layerCount - 1).coerceAtLeast(0)))
        }
    }

    fun slicePlate() {
        val current = _uiState.value
        if (current.isSlicing) return
        if (current.objects.isEmpty()) {
            showMessage("Add or import a 3D model before slicing.")
            return
        }
        if (current.gcodeValidation.hasErrors) {
            showMessage("Fix custom G-code validation errors before slicing.")
            return
        }
        val jobCancelFlag = AtomicBoolean(false)
        activeSliceCancelFlag = jobCancelFlag
        val plateName = current.currentPlateName
        val objectsSnapshot = current.objects
        val configSnapshot = current.activeConfig
        _uiState.update {
            it.copy(isSlicing = true, sliceProgressFraction = 0f, sliceProgressStage = "Preparing plate...", isLayFlatPickMode = false)
        }
        sliceJob =
            viewModelScope.launch {
                try {
                    val slicedPlate =
                        withContext(deps.dispatchers.default) {
                            deps.slicingEngine.slice(
                                plateName = plateName,
                                objects = objectsSnapshot,
                                config = configSnapshot,
                                isCancelled = { jobCancelFlag.get() },
                                onProgress = { fraction, stage ->
                                    if (!jobCancelFlag.get()) {
                                        _uiState.update { state ->
                                            state.copy(sliceProgressFraction = fraction.coerceIn(0f, 1f), sliceProgressStage = stage)
                                        }
                                    }
                                },
                            )
                        }
                    if (activeSliceCancelFlag !== jobCancelFlag || jobCancelFlag.get()) {
                        return@launch
                    }
                    activeSliceCancelFlag = null
                    _uiState.update { state ->
                        state.copy(
                            isSlicing = false,
                            sliceProgressFraction = 1f,
                            sliceProgressStage = "Complete",
                            slicedPlate = slicedPlate,
                            selectedLayerIndex = (slicedPlate.layers.size - 1).coerceAtLeast(0),
                            showToolpathPreview = true,
                        )
                    }
                    val summary =
                        RecentPlateSummary.fromPrintSummary(
                            plateName = slicedPlate.plateName,
                            printerName = slicedPlate.printerPreset.displayName,
                            printerModelId = slicedPlate.printerPreset.bambuModelId,
                            nozzleMm = slicedPlate.config.nozzleDiameterMm,
                            summary = slicedPlate.summary,
                            slicedAtEpochMs = deps.clockMs(),
                        )
                    deps.preferencesStore.recordRecentPlate(summary)
                    runCatching { deps.widgetUpdater.refresh() }
                } catch (_: SlicerException.Cancelled) {
                    if (activeSliceCancelFlag === jobCancelFlag) {
                        activeSliceCancelFlag = null
                        _uiState.update {
                            it.copy(
                                isSlicing = false,
                                sliceProgressFraction = 0f,
                                sliceProgressStage = "",
                                snackbarMessage = "Slicing cancelled.",
                            )
                        }
                    }
                } catch (cancelled: CancellationException) {
                    if (activeSliceCancelFlag === jobCancelFlag) {
                        activeSliceCancelFlag = null
                        _uiState.update { it.copy(isSlicing = false, sliceProgressFraction = 0f, sliceProgressStage = "") }
                    }
                    throw cancelled
                } catch (error: SlicerException) {
                    if (activeSliceCancelFlag === jobCancelFlag) {
                        activeSliceCancelFlag = null
                        _uiState.update {
                            it.copy(
                                isSlicing = false,
                                sliceProgressFraction = 0f,
                                sliceProgressStage = "",
                                snackbarMessage = error.message ?: "Slicing failed.",
                            )
                        }
                    }
                }
            }
    }

    fun cancelSlice() {
        activeSliceCancelFlag?.set(true)
        activeSliceCancelFlag = null
        sliceJob?.cancel()
        sliceJob = null
        _uiState.update {
            it.copy(isSlicing = false, sliceProgressFraction = 0f, sliceProgressStage = "", snackbarMessage = "Slicing cancelled.")
        }
    }

    fun exportGcode3mf(shareSheet: Boolean = false) {
        val plate = _uiState.value.slicedPlate ?: return showMessage("Slice the plate before exporting.")
        val objectsSnapshot = _uiState.value.objects
        _uiState.update { it.copy(isBusyExporting = true) }
        viewModelScope.launch {
            try {
                val bytes = withContext(deps.dispatchers.default) { deps.platePackager.packageToBytes(plate, objectsSnapshot) }
                val artifact =
                    ExportedArtifact(
                        target = ExportTarget.GCODE_3MF,
                        fileName = "${FoldSliceDomainHelpers.slugify(plate.plateName)}.gcode.3mf",
                        mimeType = ExportTarget.GCODE_3MF.mimeType,
                        bytes = bytes,
                        shareAfterSave = shareSheet,
                    )
                _uiState.update { it.copy(isBusyExporting = false) }
                _events.send(
                    if (shareSheet) FoldSliceUiEvent.LaunchShareFile(artifact) else FoldSliceUiEvent.LaunchCreateDocument(artifact),
                )
            } catch (error: IOException) {
                _uiState.update {
                    it.copy(isBusyExporting = false, snackbarMessage = "Failed to package .gcode.3mf (${error.javaClass.simpleName}).")
                }
            } catch (error: IllegalStateException) {
                _uiState.update {
                    it.copy(isBusyExporting = false, snackbarMessage = error.message ?: "Failed to package .gcode.3mf.")
                }
            }
        }
    }

    fun exportRawGcode(shareSheet: Boolean = false) {
        val plate = _uiState.value.slicedPlate ?: return showMessage("Slice the plate before exporting G-code.")
        val artifact =
            ExportedArtifact(
                target = ExportTarget.RAW_GCODE,
                fileName = "${FoldSliceDomainHelpers.slugify(plate.plateName)}.gcode",
                mimeType = ExportTarget.RAW_GCODE.mimeType,
                bytes = plate.gcode.toByteArray(Charsets.UTF_8),
                shareAfterSave = shareSheet,
            )
        viewModelScope.launch {
            _events.send(if (shareSheet) FoldSliceUiEvent.LaunchShareFile(artifact) else FoldSliceUiEvent.LaunchCreateDocument(artifact))
        }
    }

    private fun addMeshesToPlate(meshes: List<Mesh3D>, sourceLabel: String) {
        val current = _uiState.value
        val printer = current.activePrinter
        val hotendMode = current.activeConfig.hotendMode
        val defaultSlot = current.activeConfig.activeAmsSlot1Based
        val defaultHotend = if (printer.isDualNozzle && hotendMode == HotendMode.RIGHT) 1 else 0
        val existingObjects = current.objects
        viewModelScope.launch {
            val (added, arranged) =
                withContext(deps.dispatchers.default) {
                    val created =
                        meshes.mapIndexed { idx, mesh ->
                            val rawObj =
                                PlateObject(
                                    id = "obj_${nextObjectId.getAndIncrement()}",
                                    name = mesh.name.ifBlank { "$sourceLabel ${idx + 1}" },
                                    mesh = mesh,
                                    transform = printer.defaultSpawnTransform(hotendMode),
                                    amsSlot1Based = defaultSlot,
                                    hotendIndex = defaultHotend,
                                )
                            MeshTransformOps.centerOnPlate(MeshTransformOps.dropToBed(rawObj), printer, hotendMode)
                        }
                    val updatedList = existingObjects + created
                    val packed =
                        if (updatedList.size > 1) {
                            runCatching {
                                AutoArranger.arrange(
                                    updatedList,
                                    printer,
                                    hotendMode,
                                    AUTO_ARRANGE_SPACING_MM,
                                )
                            }.getOrDefault(updatedList)
                        } else {
                            updatedList
                        }
                    created to packed
                }
            _uiState.update { state ->
                state.copy(
                    objects = arranged,
                    selectedObjectId = added.lastOrNull()?.id ?: state.selectedObjectId,
                    slicedPlate = null,
                    showToolpathPreview = false,
                    selectedLayerIndex = 0,
                    isLayFlatPickMode = false,
                    snackbarMessage = "Loaded ${added.size} object${if (added.size == 1) "" else "s"} from $sourceLabel.",
                )
            }
        }
    }

    private fun updateSelectedObject(transform: (PlateObject) -> PlateObject) {
        _uiState.update { current ->
            val targetId = current.selectedObjectId ?: return@update current
            current.copy(objects = current.objects.map { obj -> if (obj.id == targetId) transform(obj) else obj })
        }
    }

    private fun updateSelectedObjectWithTransform(transform: (PlateObject) -> PlateObject) {
        _uiState.update { current ->
            val targetId = current.selectedObjectId ?: return@update current
            current.copy(
                objects = current.objects.map { obj -> if (obj.id == targetId) transform(obj) else obj },
                slicedPlate = null,
                showToolpathPreview = false,
                selectedLayerIndex = 0,
            )
        }
    }
}
