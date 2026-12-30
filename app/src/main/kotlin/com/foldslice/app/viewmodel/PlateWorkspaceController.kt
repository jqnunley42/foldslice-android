package com.foldslice.app.viewmodel

import com.foldslice.app.data.WorkspacePlateSnapshot
import com.foldslice.app.data.WorkspaceSnapshot
import com.foldslice.bambu3mf.packager.PackagedPlateInput
import com.foldslice.slicercore.calibration.CalibrationGenerators
import com.foldslice.slicercore.calibration.CalibrationTestType
import com.foldslice.slicercore.model.HotendMode
import com.foldslice.slicercore.model.PlateObject
import com.foldslice.slicercore.model.SlicedPlate
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.SlicerException
import com.foldslice.slicercore.transform.MeshTransformOps
import com.foldslice.slicercore.transform.RotationAxis
import com.foldslice.viewport3d.gl.ToolpathColorMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger

private const val MIN_SCALE_PERCENT = 10.0
private const val MAX_SCALE_PERCENT = 500.0
private const val DEFAULT_CAL_START_TEMP_C = 230
private const val DEFAULT_CAL_END_TEMP_C = 190
private val NUMERIC_SUFFIX_REGEX = Regex("""(\d+)$""")

private data class SavedPlateObjectsState(val id: String, val name: String, val objects: List<PlateObject>, val selectedObjectId: String?)

private data class WorkspaceUndoSnapshot(val activePlateIndex: Int, val plates: List<SavedPlateObjectsState>)

/**
 * Coordinates multi-plate tabs, undo/redo history, drag-move & non-uniform scale gestures,
 * calibration tower generation, multi-plate `.3mf` import/export, and debounced workspace persistence.
 */
class PlateWorkspaceController(
    private val uiState: MutableStateFlow<FoldSliceUiState>,
    private val scope: CoroutineScope,
    private val deps: FoldSliceDependencies,
    private val emitEvent: suspend (FoldSliceUiEvent) -> Unit,
    private val nextObjectId: AtomicInteger,
) {
    private val nextPlateId = AtomicInteger(2)
    private val undoStack = UndoRedoStack<WorkspaceUndoSnapshot>(UndoRedoStack.DEFAULT_MAX_ENTRIES)
    private var autoSaveJob: Job? = null
    private var activeDragBeforeSnapshot: WorkspaceUndoSnapshot? = null
    private var activeDragObjectId: String? = null

    fun setToolpathColorMode(mode: ToolpathColorMode) {
        uiState.update { it.copy(toolpathColorMode = mode) }
    }

    fun setDragMoveMode(enabled: Boolean) {
        if (!enabled) {
            activeDragBeforeSnapshot = null
            activeDragObjectId = null
        }
        uiState.update {
            it.copy(
                isDragMoveMode = enabled,
                isLayFlatPickMode = if (enabled) false else it.isLayFlatPickMode,
            )
        }
    }

    fun onObjectDraggedOnPlate(objectId: String, newX: Double, newY: Double) {
        if (!newX.isFinite() || !newY.isFinite()) {
            return
        }
        val current = uiState.value
        val target = current.objects.firstOrNull { it.id == objectId } ?: return
        if (activeDragObjectId != objectId || activeDragBeforeSnapshot == null) {
            activeDragBeforeSnapshot = captureUndoSnapshot(current)
            activeDragObjectId = objectId
        }
        val updatedObj =
            target.copy(
                transform =
                target.transform.copy(
                    translationX = newX,
                    translationY = newY,
                ),
            )
        val oldSlice = current.slicedPlate
        val updatedObjects = current.objects.map { if (it.id == objectId) updatedObj else it }
        uiState.update { state ->
            syncActivePlateInState(
                state = state,
                objects = updatedObjects,
                selectedObjectId = objectId,
                slicedPlate = null,
                selectedLayerIndex = 0,
                showToolpathPreview = false,
            )
        }
        if (oldSlice != null) {
            deleteUnreferencedGcodeFiles(listOf(oldSlice.gcodeFile))
        }
    }

    fun onObjectDragFinished(objectId: String) {
        val before = activeDragBeforeSnapshot
        val matches = activeDragObjectId == objectId
        activeDragBeforeSnapshot = null
        activeDragObjectId = null
        if (!matches || before == null) {
            return
        }
        val current = uiState.value
        val changed = before.plates != captureUndoSnapshot(current).plates
        if (changed) {
            undoStack.push(before)
            refreshUndoRedoFlags()
            scheduleAutoSave()
        }
    }

    fun setNonUniformScaleEnabled(enabled: Boolean) {
        uiState.update { it.copy(isNonUniformScaleEnabled = enabled) }
    }

    fun scaleSelectedObjectAxes(sxPercent: Double, syPercent: Double, szPercent: Double) {
        if (!sxPercent.isFinite() || !syPercent.isFinite() || !szPercent.isFinite()) {
            return
        }
        val current = uiState.value
        val targetId = current.selectedObjectId ?: return
        val sx = sxPercent.coerceIn(MIN_SCALE_PERCENT, MAX_SCALE_PERCENT)
        val sy = syPercent.coerceIn(MIN_SCALE_PERCENT, MAX_SCALE_PERCENT)
        val sz = szPercent.coerceIn(MIN_SCALE_PERCENT, MAX_SCALE_PERCENT)
        val oldSlice = current.slicedPlate
        recordUndoBeforeMutation()
        val updatedObjects =
            current.objects.map { obj ->
                if (obj.id == targetId) {
                    MeshTransformOps.dropToBed(MeshTransformOps.scalePercent(obj, sxPercent = sx, syPercent = sy, szPercent = sz))
                } else {
                    obj
                }
            }
        uiState.update { state ->
            syncActivePlateInState(
                state = state,
                objects = updatedObjects,
                selectedObjectId = targetId,
                slicedPlate = null,
                selectedLayerIndex = 0,
                showToolpathPreview = false,
            )
        }
        if (oldSlice != null) {
            deleteUnreferencedGcodeFiles(listOf(oldSlice.gcodeFile))
        }
        scheduleAutoSave()
    }

    fun setSelectedObjectRotationDeg(axis: RotationAxis, degrees: Double) {
        if (!degrees.isFinite()) {
            return
        }
        val current = uiState.value
        val targetId = current.selectedObjectId ?: return
        val oldSlice = current.slicedPlate
        recordUndoBeforeMutation()
        val updatedObjects =
            current.objects.map { obj ->
                if (obj.id == targetId) {
                    MeshTransformOps.dropToBed(MeshTransformOps.setAxisRotationDeg(obj, axis, degrees))
                } else {
                    obj
                }
            }
        uiState.update { state ->
            syncActivePlateInState(
                state = state,
                objects = updatedObjects,
                selectedObjectId = targetId,
                slicedPlate = null,
                selectedLayerIndex = 0,
                showToolpathPreview = false,
            )
        }
        if (oldSlice != null) {
            deleteUnreferencedGcodeFiles(listOf(oldSlice.gcodeFile))
        }
        scheduleAutoSave()
    }

    fun addPlate(customName: String? = null) {
        val number = nextPlateId.getAndIncrement()
        val newPlate =
            BuildPlateTab(
                id = "plate_$number",
                name = customName?.trim()?.ifBlank { "Plate $number" } ?: "Plate $number",
            )
        recordUndoBeforeMutation()
        uiState.update { state ->
            val updatedPlates = state.plates + newPlate
            val newIndex = updatedPlates.lastIndex
            state.copy(
                plates = updatedPlates,
                activePlateIndex = newIndex,
                objects = emptyList(),
                selectedObjectId = null,
                slicedPlate = null,
                selectedLayerIndex = 0,
                showToolpathPreview = false,
                isLayFlatPickMode = false,
                preSliceWarnings = FoldSliceDomainHelpers.computePreSliceWarnings(emptyList(), state.activeConfig),
                canUndo = undoStack.canUndo,
                canRedo = undoStack.canRedo,
            )
        }
        scheduleAutoSave()
    }

    fun selectPlate(index: Int) {
        val current = uiState.value
        if (index !in current.plates.indices || index == current.activePlateIndex) {
            return
        }
        val target = current.plates[index]
        uiState.update { state ->
            state.copy(
                activePlateIndex = index,
                objects = target.objects,
                selectedObjectId = target.selectedObjectId,
                slicedPlate = target.slicedPlate,
                selectedLayerIndex = target.selectedLayerIndex,
                showToolpathPreview = target.slicedPlate != null,
                isLayFlatPickMode = false,
                preSliceWarnings = FoldSliceDomainHelpers.computePreSliceWarnings(target.objects, state.activeConfig),
            )
        }
        scheduleAutoSave()
    }

    fun deletePlate(index: Int) {
        val current = uiState.value
        if (index !in current.plates.indices) {
            return
        }
        recordUndoBeforeMutation()
        val removed = current.plates[index]
        val obsoleteFiles = listOfNotNull(removed.slicedPlate?.gcodeFile)
        if (current.plates.size == 1) {
            val cleared = removed.copy(objects = emptyList(), selectedObjectId = null, slicedPlate = null, selectedLayerIndex = 0)
            uiState.update { state ->
                state.copy(
                    plates = listOf(cleared),
                    activePlateIndex = 0,
                    objects = emptyList(),
                    selectedObjectId = null,
                    slicedPlate = null,
                    selectedLayerIndex = 0,
                    showToolpathPreview = false,
                    isLayFlatPickMode = false,
                    preSliceWarnings = FoldSliceDomainHelpers.computePreSliceWarnings(emptyList(), state.activeConfig),
                    canUndo = undoStack.canUndo,
                    canRedo = undoStack.canRedo,
                    snackbarMessage = "Cleared ${removed.name}.",
                )
            }
        } else {
            val remaining = current.plates.toMutableList().apply { removeAt(index) }
            val nextIdx = current.activePlateIndex.coerceAtMost(remaining.lastIndex).let { cur ->
                if (index < current.activePlateIndex) (cur - 1).coerceAtLeast(0) else cur
            }
            val nextPlate = remaining[nextIdx]
            uiState.update { state ->
                state.copy(
                    plates = remaining,
                    activePlateIndex = nextIdx,
                    objects = nextPlate.objects,
                    selectedObjectId = nextPlate.selectedObjectId,
                    slicedPlate = nextPlate.slicedPlate,
                    selectedLayerIndex = nextPlate.selectedLayerIndex,
                    showToolpathPreview = nextPlate.slicedPlate != null,
                    isLayFlatPickMode = false,
                    preSliceWarnings = FoldSliceDomainHelpers.computePreSliceWarnings(nextPlate.objects, state.activeConfig),
                    canUndo = undoStack.canUndo,
                    canRedo = undoStack.canRedo,
                    snackbarMessage = "Deleted ${removed.name}.",
                )
            }
        }
        deleteUnreferencedGcodeFiles(obsoleteFiles)
        scheduleAutoSave()
    }

    fun undo() {
        val current = uiState.value
        val previous = undoStack.undo(captureUndoSnapshot(current)) ?: return
        applyUndoRedoSnapshot(previous)
    }

    fun redo() {
        val current = uiState.value
        val next = undoStack.redo(captureUndoSnapshot(current)) ?: return
        applyUndoRedoSnapshot(next)
    }

    fun openCalibrationDialog() {
        uiState.update { it.copy(pendingDialog = PendingDialog.CalibrationGenerator) }
    }

    fun generateCalibrationPlate(
        type: CalibrationTestType,
        startTempC: Int = DEFAULT_CAL_START_TEMP_C,
        endTempC: Int = DEFAULT_CAL_END_TEMP_C,
    ) {
        val current = uiState.value
        val baseConfig = current.activeConfig
        val artifact =
            when (type) {
                CalibrationTestType.PRESSURE_ADVANCE -> CalibrationGenerators.pressureAdvanceTower(baseConfig)
                CalibrationTestType.VOLUMETRIC_FLOW -> CalibrationGenerators.volumetricFlowTower(baseConfig)
                CalibrationTestType.TEMPERATURE_TOWER ->
                    CalibrationGenerators.temperatureTower(baseConfig, startTempC = startTempC, endTempC = endTempC)
            }
        val clampedConfig = FoldSliceDomainHelpers.clampConfigToPrinter(artifact.config)
        val printer = clampedConfig.resolvedPrinter()
        val hotendMode = clampedConfig.hotendMode
        val defaultHotend = if (printer.isDualNozzle && hotendMode == HotendMode.RIGHT) 1 else 0
        val obj =
            MeshTransformOps.centerOnPlate(
                MeshTransformOps.dropToBed(
                    PlateObject(
                        id = "obj_${nextObjectId.getAndIncrement()}",
                        name = artifact.name,
                        mesh = artifact.mesh,
                        transform = printer.defaultSpawnTransform(hotendMode),
                        amsSlot1Based = clampedConfig.activeAmsSlot1Based,
                        hotendIndex = defaultHotend,
                    ),
                ),
                printer,
                hotendMode,
            )
        val plateNumber = nextPlateId.getAndIncrement()
        val newPlate =
            BuildPlateTab(
                id = "plate_$plateNumber",
                name = artifact.name,
                objects = listOf(obj),
                selectedObjectId = obj.id,
                slicedPlate = null,
                selectedLayerIndex = 0,
            )
        recordUndoBeforeMutation()
        val validation = FoldSliceDomainHelpers.validateGcode(clampedConfig)
        uiState.update { state ->
            val updatedPlates = state.plates + newPlate
            state.copy(
                activeConfig = clampedConfig,
                baselineConfig = FoldSliceDomainHelpers.buildBaselineFor(clampedConfig),
                gcodeValidation = validation,
                plates = updatedPlates,
                activePlateIndex = updatedPlates.lastIndex,
                objects = newPlate.objects,
                selectedObjectId = obj.id,
                slicedPlate = null,
                selectedLayerIndex = 0,
                showToolpathPreview = false,
                isLayFlatPickMode = false,
                pendingDialog = PendingDialog.None,
                preSliceWarnings = FoldSliceDomainHelpers.computePreSliceWarnings(newPlate.objects, clampedConfig),
                canUndo = undoStack.canUndo,
                canRedo = undoStack.canRedo,
                snackbarMessage = "Generated ${artifact.name} on a new plate.",
            )
        }
        scope.launch { deps.preferencesStore.saveActiveSlicerConfig(clampedConfig) }
        scheduleAutoSave()
    }

    fun exportProject3mf(shareSheet: Boolean = false) {
        val current = uiState.value
        val nonEmpty = current.plates.any { it.objects.isNotEmpty() }
        if (!nonEmpty) {
            uiState.update { it.copy(snackbarMessage = "Add a model to at least one plate before exporting a project.") }
            return
        }
        val plateInputs =
            current.plates.mapIndexed { idx, tab ->
                PackagedPlateInput(
                    plateIndex1Based = idx + 1,
                    plateName = tab.name,
                    slicedPlate = tab.slicedPlate,
                    objects = tab.objects,
                )
            }
        val configSnapshot = current.activeConfig
        val fileBaseName = FoldSliceDomainHelpers.slugify(current.activePlate.name)
        uiState.update { it.copy(isBusyExporting = true) }
        scope.launch {
            val tempFile = withContext(deps.dispatchers.io) { deps.tempExport3mfFileProvider() }
            try {
                withContext(deps.dispatchers.default) {
                    deps.platePackager.packageProjectToFile(
                        plates = plateInputs,
                        baseConfig = configSnapshot,
                        destinationFile = tempFile,
                    )
                }
                val artifact =
                    ExportedArtifact(
                        target = ExportTarget.PROJECT_3MF,
                        fileName = "$fileBaseName.3mf",
                        mimeType = ExportTarget.PROJECT_3MF.mimeType,
                        sourceFile = tempFile,
                        deleteSourceAfterUse = true,
                        shareAfterSave = shareSheet,
                    )
                uiState.update { it.copy(isBusyExporting = false) }
                emitEvent(
                    if (shareSheet) FoldSliceUiEvent.LaunchShareFile(artifact) else FoldSliceUiEvent.LaunchCreateDocument(artifact),
                )
            } catch (cancelled: CancellationException) {
                deleteFileQuietly(tempFile)
                uiState.update { it.copy(isBusyExporting = false) }
                throw cancelled
            } catch (error: IOException) {
                deleteFileQuietly(tempFile)
                uiState.update {
                    it.copy(isBusyExporting = false, snackbarMessage = "Failed to export .3mf project (${error.javaClass.simpleName}).")
                }
            } catch (error: IllegalStateException) {
                deleteFileQuietly(tempFile)
                uiState.update {
                    it.copy(isBusyExporting = false, snackbarMessage = error.message ?: "Failed to export .3mf project.")
                }
            }
        }
    }

    fun importProject3mf(fileName: String = "project.3mf", inputProvider: () -> InputStream) {
        uiState.update { it.copy(isBusyImportingMesh = true, pendingDialog = PendingDialog.None) }
        scope.launch {
            try {
                val imported =
                    withContext(deps.dispatchers.io) {
                        inputProvider().use { stream -> deps.platePackager.readProject(stream) }
                    }
                if (imported.plates.isEmpty()) {
                    uiState.update {
                        it.copy(isBusyImportingMesh = false, snackbarMessage = "No plates found inside '$fileName'.")
                    }
                    return@launch
                }
                val oldFiles = uiState.value.plates.mapNotNull { it.slicedPlate?.gcodeFile }
                val restoredTabs =
                    imported.plates.map { impPlate ->
                        BuildPlateTab(
                            id = "plate_${impPlate.plateIndex1Based}",
                            name = impPlate.plateName.ifBlank { "Plate ${impPlate.plateIndex1Based}" },
                            objects = impPlate.objects,
                            selectedObjectId = impPlate.objects.lastOrNull()?.id,
                        )
                    }
                advanceIdCounters(restoredTabs)
                val clampedConfig = FoldSliceDomainHelpers.clampConfigToPrinter(imported.config)
                val validation = FoldSliceDomainHelpers.validateGcode(clampedConfig)
                val firstPlate = restoredTabs.first()
                recordUndoBeforeMutation()
                uiState.update { state ->
                    state.copy(
                        isBusyImportingMesh = false,
                        activeConfig = clampedConfig,
                        baselineConfig = FoldSliceDomainHelpers.buildBaselineFor(clampedConfig),
                        gcodeValidation = validation,
                        plates = restoredTabs,
                        activePlateIndex = 0,
                        objects = firstPlate.objects,
                        selectedObjectId = firstPlate.selectedObjectId,
                        slicedPlate = null,
                        selectedLayerIndex = 0,
                        showToolpathPreview = false,
                        isLayFlatPickMode = false,
                        preSliceWarnings = FoldSliceDomainHelpers.computePreSliceWarnings(firstPlate.objects, clampedConfig),
                        canUndo = undoStack.canUndo,
                        canRedo = undoStack.canRedo,
                        snackbarMessage =
                        buildString {
                            append("Imported ${restoredTabs.size} plate${if (restoredTabs.size == 1) "" else "s"} from $fileName.")
                            if (imported.warnings.isNotEmpty()) {
                                append(" (${imported.warnings.size} notice${if (imported.warnings.size == 1) "" else "s"}). ")
                            }
                        }.trim(),
                    )
                }
                deleteUnreferencedGcodeFiles(oldFiles)
                deps.preferencesStore.saveActiveSlicerConfig(clampedConfig)
                scheduleAutoSave()
            } catch (cancelled: CancellationException) {
                uiState.update { it.copy(isBusyImportingMesh = false) }
                throw cancelled
            } catch (error: SlicerException) {
                uiState.update {
                    it.copy(isBusyImportingMesh = false, snackbarMessage = error.message ?: "Failed to import '$fileName'.")
                }
            } catch (error: IOException) {
                uiState.update {
                    it.copy(
                        isBusyImportingMesh = false,
                        snackbarMessage = "Unable to read '$fileName' (${error.javaClass.simpleName}).",
                    )
                }
            }
        }
    }

    fun restoreWorkspaceIfPresent(): Boolean {
        val current = uiState.value
        if (current.plates.any { it.objects.isNotEmpty() }) {
            return false
        }
        scope.launch {
            val snapshot = withContext(deps.dispatchers.io) { deps.workspaceStore.loadWorkspace() } ?: return@launch
            if (snapshot.plates.isEmpty() || uiState.value.plates.any { it.objects.isNotEmpty() }) {
                return@launch
            }
            val tabs =
                snapshot.plates.map { plateSnap ->
                    BuildPlateTab(
                        id = plateSnap.id,
                        name = plateSnap.name,
                        objects = plateSnap.objects,
                        selectedObjectId = plateSnap.selectedObjectId ?: plateSnap.objects.lastOrNull()?.id,
                    )
                }
            advanceIdCounters(tabs)
            val clampedConfig = FoldSliceDomainHelpers.clampConfigToPrinter(snapshot.activeConfig)
            val activeIdx = snapshot.activePlateIndex.coerceIn(0, tabs.lastIndex)
            val activeTab = tabs[activeIdx]
            uiState.update { state ->
                state.copy(
                    plates = tabs,
                    activePlateIndex = activeIdx,
                    activeConfig = clampedConfig,
                    baselineConfig = FoldSliceDomainHelpers.buildBaselineFor(clampedConfig),
                    gcodeValidation = FoldSliceDomainHelpers.validateGcode(clampedConfig),
                    objects = activeTab.objects,
                    selectedObjectId = activeTab.selectedObjectId,
                    slicedPlate = null,
                    selectedLayerIndex = 0,
                    showToolpathPreview = false,
                    preSliceWarnings = FoldSliceDomainHelpers.computePreSliceWarnings(activeTab.objects, clampedConfig),
                )
            }
        }
        return true
    }

    internal fun recordUndoBeforeMutation() {
        undoStack.push(captureUndoSnapshot(uiState.value))
        refreshUndoRedoFlags()
    }

    internal fun invalidateActiveSliceInPlates() {
        val oldSlice = uiState.value.slicedPlate
        uiState.update { state ->
            val updatedPlates =
                state.plates.mapIndexed { idx, tab ->
                    if (idx == state.activePlateIndex) tab.copy(slicedPlate = null, selectedLayerIndex = 0) else tab
                }
            state.copy(plates = updatedPlates)
        }
        if (oldSlice != null) {
            deleteUnreferencedGcodeFiles(listOf(oldSlice.gcodeFile))
        }
    }

    internal fun syncActivePlateInState(
        state: FoldSliceUiState,
        objects: List<PlateObject> = state.objects,
        selectedObjectId: String? = state.selectedObjectId,
        slicedPlate: SlicedPlate? = state.slicedPlate,
        selectedLayerIndex: Int = state.selectedLayerIndex,
        showToolpathPreview: Boolean = state.showToolpathPreview,
        isLayFlatPickMode: Boolean = state.isLayFlatPickMode,
        snackbarMessage: String? = state.snackbarMessage,
        activeConfig: SlicerConfig = state.activeConfig,
    ): FoldSliceUiState {
        val safeIdx = state.activePlateIndex.coerceIn(0, state.plates.lastIndex)
        val updatedPlates =
            state.plates.mapIndexed { idx, tab ->
                if (idx == safeIdx) {
                    tab.copy(
                        objects = objects,
                        selectedObjectId = selectedObjectId,
                        slicedPlate = slicedPlate,
                        selectedLayerIndex = selectedLayerIndex,
                    )
                } else {
                    tab
                }
            }
        return state.copy(
            plates = updatedPlates,
            activePlateIndex = safeIdx,
            objects = objects,
            selectedObjectId = selectedObjectId,
            slicedPlate = slicedPlate,
            selectedLayerIndex = selectedLayerIndex,
            showToolpathPreview = showToolpathPreview,
            isLayFlatPickMode = isLayFlatPickMode,
            snackbarMessage = snackbarMessage,
            preSliceWarnings = FoldSliceDomainHelpers.computePreSliceWarnings(objects, activeConfig),
            canUndo = undoStack.canUndo,
            canRedo = undoStack.canRedo,
        )
    }

    internal fun scheduleAutoSave() {
        autoSaveJob?.cancel()
        val debounceMs = deps.autoSaveDebounceMs
        autoSaveJob =
            scope.launch {
                if (debounceMs > 0L) {
                    delay(debounceMs)
                }
                val state = uiState.value
                val snapshot =
                    WorkspaceSnapshot(
                        activePlateIndex = state.activePlateIndex,
                        plates =
                        state.plates.map { tab ->
                            WorkspacePlateSnapshot(
                                id = tab.id,
                                name = tab.name,
                                objects = tab.objects,
                                selectedObjectId = tab.selectedObjectId,
                            )
                        },
                        activeConfig = state.activeConfig,
                    )
                withContext(deps.dispatchers.io) {
                    deps.workspaceStore.saveWorkspace(snapshot)
                }
            }
    }

    internal fun deleteUnreferencedGcodeFiles(candidates: List<File>) {
        if (candidates.isEmpty()) {
            return
        }
        val referenced = uiState.value.plates.mapNotNull { it.slicedPlate?.gcodeFile }.toSet()
        val toDelete = candidates.filter { it !in referenced }.distinct()
        if (toDelete.isEmpty()) {
            return
        }
        scope.launch {
            withContext(deps.dispatchers.io) {
                for (file in toDelete) {
                    deleteFileQuietly(file)
                }
            }
        }
    }

    private fun applyUndoRedoSnapshot(snapshot: WorkspaceUndoSnapshot) {
        val current = uiState.value
        val oldFiles = current.plates.mapNotNull { it.slicedPlate?.gcodeFile }
        val restoredPlates =
            snapshot.plates.map { saved ->
                BuildPlateTab(
                    id = saved.id,
                    name = saved.name,
                    objects = saved.objects,
                    selectedObjectId = saved.selectedObjectId,
                    slicedPlate = null,
                    selectedLayerIndex = 0,
                )
            }
        val safeIdx = snapshot.activePlateIndex.coerceIn(0, restoredPlates.lastIndex)
        val active = restoredPlates[safeIdx]
        uiState.update { state ->
            state.copy(
                plates = restoredPlates,
                activePlateIndex = safeIdx,
                objects = active.objects,
                selectedObjectId = active.selectedObjectId,
                slicedPlate = null,
                selectedLayerIndex = 0,
                showToolpathPreview = false,
                isLayFlatPickMode = false,
                preSliceWarnings = FoldSliceDomainHelpers.computePreSliceWarnings(active.objects, state.activeConfig),
                canUndo = undoStack.canUndo,
                canRedo = undoStack.canRedo,
            )
        }
        deleteUnreferencedGcodeFiles(oldFiles)
        scheduleAutoSave()
    }

    private fun captureUndoSnapshot(state: FoldSliceUiState): WorkspaceUndoSnapshot = WorkspaceUndoSnapshot(
        activePlateIndex = state.activePlateIndex,
        plates =
        state.plates.map { tab ->
            SavedPlateObjectsState(
                id = tab.id,
                name = tab.name,
                objects = tab.objects,
                selectedObjectId = tab.selectedObjectId,
            )
        },
    )

    private fun refreshUndoRedoFlags() {
        uiState.update { it.copy(canUndo = undoStack.canUndo, canRedo = undoStack.canRedo) }
    }

    private fun advanceIdCounters(plates: List<BuildPlateTab>) {
        var maxPlate = nextPlateId.get()
        var maxObj = nextObjectId.get()
        for (plate in plates) {
            NUMERIC_SUFFIX_REGEX.find(plate.id)?.groupValues?.get(1)?.toIntOrNull()?.let { n ->
                if (n + 1 > maxPlate) maxPlate = n + 1
            }
            for (obj in plate.objects) {
                NUMERIC_SUFFIX_REGEX.find(obj.id)?.groupValues?.get(1)?.toIntOrNull()?.let { n ->
                    if (n + 1 > maxObj) maxObj = n + 1
                }
            }
        }
        nextPlateId.set(maxPlate)
        nextObjectId.set(maxObj)
    }

    private fun deleteFileQuietly(file: File) {
        if (file.exists()) {
            file.delete()
        }
    }
}
