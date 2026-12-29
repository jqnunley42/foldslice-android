package com.foldslice.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberBottomSheetScaffoldState
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.foldslice.app.R
import com.foldslice.app.data.AppThemeMode
import com.foldslice.app.data.SavedOrcaProfile
import com.foldslice.app.security.SavedPrinterProfile
import com.foldslice.app.ui.components.AdvancedSettingsPane
import com.foldslice.app.ui.components.CompactTransformQuickBar
import com.foldslice.app.ui.components.EmptyPlateOverlayPrompt
import com.foldslice.app.ui.components.FoldSliceDialogHost
import com.foldslice.app.ui.components.HorizontalLayerScrubberBar
import com.foldslice.app.ui.components.LayFlatPickBanner
import com.foldslice.app.ui.components.PrintSummaryHudCard
import com.foldslice.app.ui.components.SimpleSettingsPane
import com.foldslice.app.ui.components.StickyActionBar
import com.foldslice.app.ui.components.ToolpathLegendStrip
import com.foldslice.app.ui.components.TouchTransformDock
import com.foldslice.app.ui.components.VaultResetNoticeBanner
import com.foldslice.app.ui.components.VerticalLayerScrubberBar
import com.foldslice.app.ui.components.ViewportTopHudBar
import com.foldslice.app.ui.theme.LocalViewportThemeMode
import com.foldslice.app.viewmodel.AdvancedSection
import com.foldslice.app.viewmodel.DemoModelType
import com.foldslice.app.viewmodel.FoldSliceUiState
import com.foldslice.app.viewmodel.TransformTool
import com.foldslice.slicercore.model.AmsUnitType
import com.foldslice.slicercore.model.HotendMode
import com.foldslice.slicercore.model.PlateType
import com.foldslice.slicercore.model.SettingKey
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.StrengthPreset
import com.foldslice.slicercore.transform.RotationAxis
import com.foldslice.viewport3d.ui.BuildPlateViewport

private const val COMPACT_VIEWPORT_FRACTION = 0.55f
private const val COMPACT_SHEET_FRACTION = 0.45f
private const val EXPANDED_VIEWPORT_WEIGHT = 0.62f
private const val EXPANDED_SETTINGS_WEIGHT = 0.38f
private val EXPANDED_SETTINGS_MAX_WIDTH = 460.dp
private val MIN_TOUCH = 48.dp
private val OVERLAY_PADDING = 10.dp

data class FoldSliceActions(
    val onOpenImportPicker: () -> Unit,
    val onImportMeshFile: () -> Unit,
    val onLoadDemoModel: (DemoModelType) -> Unit,
    val onSelectObject: (String?) -> Unit,
    val onDeleteSelected: () -> Unit,
    val onDuplicateSelected: () -> Unit,
    val onAssignObjectAmsSlot: (Int) -> Unit,
    val onAssignObjectHotend: (Int) -> Unit,
    val onSelectTransformTool: (TransformTool) -> Unit,
    val onSetMoveStepMm: (Double) -> Unit,
    val onNudgeObject: (dx: Double, dy: Double, dz: Double) -> Unit,
    val onRotate90: (RotationAxis) -> Unit,
    val onScalePercent: (Double) -> Unit,
    val onAutoLayFlat: () -> Unit,
    val onToggleLayFlatPickMode: () -> Unit,
    val onFacePickedForLayFlat: (objectId: String, triangleIndex: Int) -> Unit,
    val onCenterObject: () -> Unit,
    val onAutoArrange: () -> Unit,
    val onResetCamera: () -> Unit,
    val onToggleOverhangHeatTint: () -> Unit,
    val onToggleToolpathPreview: () -> Unit,
    val onToggleTravelMoves: () -> Unit,
    val onSelectLayer: (Int) -> Unit,
    val onSelectThemeMode: (AppThemeMode) -> Unit,
    val onSetAdvancedMode: (Boolean) -> Unit,
    val onSelectPrinter: (String) -> Unit,
    val onSelectNozzle: (Double) -> Unit,
    val onSelectHotendMode: (HotendMode) -> Unit,
    val onSelectPlateType: (PlateType) -> Unit,
    val onSelectAmsSlot: (Int) -> Unit,
    val onAssignFilamentToSlot: (Int, String) -> Unit,
    val onUpdateAmsSlotUnitType: (Int, AmsUnitType) -> Unit,
    val onUpdateAmsSlotHotend: (Int, Int) -> Unit,
    val onSelectStrengthPreset: (StrengthPreset) -> Unit,
    val onUpdateConfig: ((SlicerConfig) -> SlicerConfig) -> Unit,
    val onResetSetting: (SettingKey) -> Unit,
    val onResetAllModified: () -> Unit,
    val onAdvancedSearchChange: (String) -> Unit,
    val onToggleModifiedOnly: () -> Unit,
    val onToggleSection: (AdvancedSection) -> Unit,
    val onRequestImportOrcaJson: () -> Unit,
    val onRequestExportOrcaJson: () -> Unit,
    val onLoadSavedOrcaProfile: (SavedOrcaProfile) -> Unit,
    val onDeleteSavedOrcaProfile: (String) -> Unit,
    val onSlicePlate: () -> Unit,
    val onCancelSlice: () -> Unit,
    val onExport3mf: (share: Boolean) -> Unit,
    val onExportRawGcode: (share: Boolean) -> Unit,
    val onOpenPrinterDialog: () -> Unit,
    val onSavePrinterProfile: (SavedPrinterProfile, probeImmediately: Boolean) -> Unit,
    val onForgetPrinterPin: () -> Unit,
    val onClearPrinterProfile: () -> Unit,
    val onRefreshTelemetry: () -> Unit,
    val onSendToPrinter: () -> Unit,
    val onApproveTofu: () -> Unit,
    val onTrustNewCertAfterMismatch: () -> Unit,
    val onRejectCertificate: () -> Unit,
    val onOpenBambuHandy: () -> Unit,
    val onDismissDialog: () -> Unit,
    val onDismissSnackbar: () -> Unit,
    val onDismissVaultNotice: () -> Unit,
)

@Composable
fun FoldSliceApp(
    state: FoldSliceUiState,
    windowWidthSizeClass: WindowWidthSizeClass,
    actions: FoldSliceActions,
    modifier: Modifier = Modifier,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(state.snackbarMessage) {
        val message = state.snackbarMessage
        if (!message.isNullOrBlank()) {
            snackbarHostState.showSnackbar(message)
            actions.onDismissSnackbar()
        }
    }

    Surface(
        modifier =
        modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .imePadding(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            if (windowWidthSizeClass == WindowWidthSizeClass.Compact) {
                CompactCoverStudioLayout(
                    state = state,
                    actions = actions,
                )
            } else {
                ExpandedFoldStudioLayout(
                    state = state,
                    actions = actions,
                )
            }

            SnackbarHost(
                hostState = snackbarHostState,
                modifier =
                Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = if (state.isLayFlatPickMode) 136.dp else 68.dp, start = 16.dp, end = 16.dp),
            )
        }
    }

    FoldSliceDialogHost(
        state = state,
        onDismissDialog = actions.onDismissDialog,
        onImportMeshFile = actions.onImportMeshFile,
        onLoadDemoModel = actions.onLoadDemoModel,
        onSavePrinterProfile = actions.onSavePrinterProfile,
        onForgetPrinterPin = actions.onForgetPrinterPin,
        onClearPrinterProfile = actions.onClearPrinterProfile,
        onRefreshTelemetry = actions.onRefreshTelemetry,
        onApproveTofu = actions.onApproveTofu,
        onTrustNewCertAfterMismatch = actions.onTrustNewCertAfterMismatch,
        onRejectCertificate = actions.onRejectCertificate,
        onOpenBambuHandy = actions.onOpenBambuHandy,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CompactCoverStudioLayout(state: FoldSliceUiState, actions: FoldSliceActions) {
    val scaffoldState = rememberBottomSheetScaffoldState()

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val totalHeight = maxHeight
        val viewportHeight = totalHeight * COMPACT_VIEWPORT_FRACTION
        val sheetPeekHeight = totalHeight * COMPACT_SHEET_FRACTION

        BottomSheetScaffold(
            scaffoldState = scaffoldState,
            sheetPeekHeight = sheetPeekHeight,
            sheetContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            sheetContent = {
                Column(
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = totalHeight * 0.88f),
                ) {
                    SettingsPanelContent(
                        state = state,
                        actions = actions,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
        ) { _ ->
            Column(modifier = Modifier.fillMaxSize()) {
                val resetNotice = state.vaultResetNotice
                if (!resetNotice.isNullOrBlank()) {
                    VaultResetNoticeBanner(
                        notice = resetNotice,
                        onDismiss = actions.onDismissVaultNotice,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                Box(
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(viewportHeight),
                ) {
                    ViewportCanvas(
                        state = state,
                        actions = actions,
                        modifier = Modifier.fillMaxSize(),
                    )

                    ViewportTopHudBar(
                        state = state,
                        onOpenImportPicker = actions.onOpenImportPicker,
                        onToggleOverhangHeatTint = actions.onToggleOverhangHeatTint,
                        onResetCamera = actions.onResetCamera,
                        onOpenPrinterDialog = actions.onOpenPrinterDialog,
                        onSelectThemeMode = actions.onSelectThemeMode,
                        modifier =
                        Modifier
                            .align(Alignment.TopCenter)
                            .padding(OVERLAY_PADDING),
                    )

                    if (state.isLayFlatPickMode) {
                        LayFlatPickBanner(
                            onCancel = actions.onToggleLayFlatPickMode,
                            modifier =
                            Modifier
                                .align(Alignment.TopCenter)
                                .padding(top = 68.dp, start = OVERLAY_PADDING, end = OVERLAY_PADDING),
                        )
                    } else if (state.objects.isEmpty()) {
                        EmptyPlateOverlayPrompt(
                            onOpenImportPicker = actions.onOpenImportPicker,
                            onLoadCalibrationCube = { actions.onLoadDemoModel(DemoModelType.CALIBRATION_CUBE_20MM) },
                            modifier =
                            Modifier
                                .align(Alignment.Center)
                                .padding(OVERLAY_PADDING),
                        )
                    }

                    Column(
                        modifier =
                        Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .padding(OVERLAY_PADDING),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val plate = state.slicedPlate
                        if (plate != null && state.showToolpathPreview) {
                            val currentZ =
                                plate.layers
                                    .getOrNull(state.selectedLayerIndex)
                                    ?.zHeightMm
                                    ?: 0.0
                            PrintSummaryHudCard(summary = plate.summary)
                            HorizontalLayerScrubberBar(
                                selectedLayerIndex = state.selectedLayerIndex,
                                layerCount = state.layerCount,
                                currentZHeightMm = currentZ,
                                onLayerSelected = actions.onSelectLayer,
                            )
                            ToolpathLegendStrip(
                                showTravelMoves = state.showTravelMoves,
                                onToggleTravelMoves = actions.onToggleTravelMoves,
                            )
                        } else {
                            CompactTransformQuickBar(
                                hasSelection = state.selectedObject != null,
                                isLayFlatPickMode = state.isLayFlatPickMode,
                                onNudgeX = { dx -> actions.onNudgeObject(dx, 0.0, 0.0) },
                                onRotateZ90 = { actions.onRotate90(RotationAxis.Z) },
                                onAutoLayFlat = actions.onAutoLayFlat,
                                onToggleLayFlatPickMode = actions.onToggleLayFlatPickMode,
                                onCenter = actions.onCenterObject,
                                onAutoArrange = actions.onAutoArrange,
                                onDelete = actions.onDeleteSelected,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ExpandedFoldStudioLayout(state: FoldSliceUiState, actions: FoldSliceActions) {
    Column(modifier = Modifier.fillMaxSize()) {
        val resetNotice = state.vaultResetNotice
        if (!resetNotice.isNullOrBlank()) {
            VaultResetNoticeBanner(
                notice = resetNotice,
                onDismiss = actions.onDismissVaultNotice,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
        Row(
            modifier =
            Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            Box(
                modifier =
                Modifier
                    .weight(EXPANDED_VIEWPORT_WEIGHT)
                    .fillMaxHeight(),
            ) {
                ViewportCanvas(
                    state = state,
                    actions = actions,
                    modifier = Modifier.fillMaxSize(),
                )

                ViewportTopHudBar(
                    state = state,
                    onOpenImportPicker = actions.onOpenImportPicker,
                    onToggleOverhangHeatTint = actions.onToggleOverhangHeatTint,
                    onResetCamera = actions.onResetCamera,
                    onOpenPrinterDialog = actions.onOpenPrinterDialog,
                    onSelectThemeMode = actions.onSelectThemeMode,
                    modifier =
                    Modifier
                        .align(Alignment.TopCenter)
                        .padding(12.dp),
                )

                if (state.isLayFlatPickMode) {
                    LayFlatPickBanner(
                        onCancel = actions.onToggleLayFlatPickMode,
                        modifier =
                        Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 74.dp, start = 12.dp, end = 12.dp),
                    )
                } else if (state.objects.isEmpty()) {
                    EmptyPlateOverlayPrompt(
                        onOpenImportPicker = actions.onOpenImportPicker,
                        onLoadCalibrationCube = { actions.onLoadDemoModel(DemoModelType.CALIBRATION_CUBE_20MM) },
                        modifier =
                        Modifier
                            .align(Alignment.Center)
                            .padding(16.dp),
                    )
                }

                val plate = state.slicedPlate
                if (plate != null && state.showToolpathPreview) {
                    val currentZ =
                        plate.layers
                            .getOrNull(state.selectedLayerIndex)
                            ?.zHeightMm
                            ?: 0.0
                    VerticalLayerScrubberBar(
                        selectedLayerIndex = state.selectedLayerIndex,
                        layerCount = state.layerCount,
                        currentZHeightMm = currentZ,
                        onLayerSelected = actions.onSelectLayer,
                        modifier =
                        Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = 12.dp),
                    )

                    Column(
                        modifier =
                        Modifier
                            .align(Alignment.BottomStart)
                            .padding(12.dp)
                            .padding(end = 80.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PrintSummaryHudCard(summary = plate.summary)
                        ToolpathLegendStrip(
                            showTravelMoves = state.showTravelMoves,
                            onToggleTravelMoves = actions.onToggleTravelMoves,
                        )
                    }
                } else if (state.selectedObject != null) {
                    TouchTransformDock(
                        state = state,
                        onSelectObject = actions.onSelectObject,
                        onSelectTool = actions.onSelectTransformTool,
                        onSetMoveStep = actions.onSetMoveStepMm,
                        onNudge = actions.onNudgeObject,
                        onRotate90 = actions.onRotate90,
                        onScalePercent = actions.onScalePercent,
                        onAutoLayFlat = actions.onAutoLayFlat,
                        onToggleLayFlatPickMode = actions.onToggleLayFlatPickMode,
                        onCenter = actions.onCenterObject,
                        onAutoArrange = actions.onAutoArrange,
                        onDuplicate = actions.onDuplicateSelected,
                        onDelete = actions.onDeleteSelected,
                        onAssignAmsSlot = actions.onAssignObjectAmsSlot,
                        onAssignHotend = actions.onAssignObjectHotend,
                        modifier =
                        Modifier
                            .align(Alignment.BottomStart)
                            .padding(12.dp)
                            .widthIn(max = 560.dp),
                    )
                }
            }

            VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier =
                Modifier
                    .weight(EXPANDED_SETTINGS_WEIGHT)
                    .widthIn(max = EXPANDED_SETTINGS_MAX_WIDTH)
                    .fillMaxHeight(),
            ) {
                SettingsPanelContent(
                    state = state,
                    actions = actions,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

@Composable
private fun ViewportCanvas(state: FoldSliceUiState, actions: FoldSliceActions, modifier: Modifier = Modifier) {
    BuildPlateViewport(
        printer = state.activePrinter,
        objects = state.objects,
        selectedObjectId = state.selectedObjectId,
        hotendMode = state.activeConfig.hotendMode,
        themeMode = LocalViewportThemeMode.current,
        slicedPlate = state.slicedPlate,
        selectedLayerIndex = state.selectedLayerIndex,
        showToolpathPreview = state.showToolpathPreview,
        showTravelMoves = state.showTravelMoves,
        showOverhangHeatTint = state.showOverhangHeatTint,
        overhangThresholdDeg = state.activeConfig.overhangThresholdDeg,
        isLayFlatPickMode = state.isLayFlatPickMode,
        onObjectSelected = actions.onSelectObject,
        onFacePickedForLayFlat = actions.onFacePickedForLayFlat,
        slotColorsHex = state.slotColorsHex,
        resetCameraTrigger = state.resetCameraTrigger,
        contentDescription = stringResource(R.string.viewport_content_description),
        modifier = modifier,
    )
}

@Composable
private fun SettingsPanelContent(state: FoldSliceUiState, actions: FoldSliceActions, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        SingleChoiceSegmentedButtonRow(
            modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            SegmentedButton(
                selected = !state.isAdvancedMode,
                onClick = { actions.onSetAdvancedMode(false) },
                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                modifier = Modifier.heightIn(min = MIN_TOUCH),
            ) {
                Text("Simple")
            }
            SegmentedButton(
                selected = state.isAdvancedMode,
                onClick = { actions.onSetAdvancedMode(true) },
                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                modifier = Modifier.heightIn(min = MIN_TOUCH),
            ) {
                Text("Advanced")
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        Column(
            modifier =
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(PaddingValues(horizontal = 12.dp, vertical = 12.dp)),
        ) {
            if (state.isAdvancedMode) {
                AdvancedSettingsPane(
                    state = state,
                    onSearchQueryChange = actions.onAdvancedSearchChange,
                    onToggleModifiedOnly = actions.onToggleModifiedOnly,
                    onToggleSection = actions.onToggleSection,
                    onUpdateConfig = actions.onUpdateConfig,
                    onResetSetting = actions.onResetSetting,
                    onResetAllModified = actions.onResetAllModified,
                    onSelectHotendMode = actions.onSelectHotendMode,
                    onUpdateAmsSlotUnitType = actions.onUpdateAmsSlotUnitType,
                    onUpdateAmsSlotHotend = actions.onUpdateAmsSlotHotend,
                    onAssignFilamentToSlot = actions.onAssignFilamentToSlot,
                    onRequestImportOrcaJson = actions.onRequestImportOrcaJson,
                    onRequestExportOrcaJson = actions.onRequestExportOrcaJson,
                    onLoadSavedOrcaProfile = actions.onLoadSavedOrcaProfile,
                    onDeleteSavedOrcaProfile = actions.onDeleteSavedOrcaProfile,
                )
            } else {
                SimpleSettingsPane(
                    state = state,
                    onSelectPrinter = actions.onSelectPrinter,
                    onSelectNozzle = actions.onSelectNozzle,
                    onSelectHotendMode = actions.onSelectHotendMode,
                    onSelectAmsSlot = actions.onSelectAmsSlot,
                    onAssignFilamentToSlot = actions.onAssignFilamentToSlot,
                    onSelectStrengthPreset = actions.onSelectStrengthPreset,
                    onSelectPlateType = actions.onSelectPlateType,
                    onUpdateConfig = actions.onUpdateConfig,
                )
            }
        }

        StickyActionBar(
            state = state,
            onSlicePlate = actions.onSlicePlate,
            onCancelSlice = actions.onCancelSlice,
            onToggleToolpathPreview = actions.onToggleToolpathPreview,
            onExport3mf = actions.onExport3mf,
            onExportRawGcode = actions.onExportRawGcode,
            onSendToPrinter = actions.onSendToPrinter,
        )
    }
}
