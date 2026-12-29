package com.foldslice.app.viewmodel

import com.foldslice.app.data.AppThemeMode
import com.foldslice.app.data.CachedPrinterTelemetry
import com.foldslice.app.data.RecentPlateSummary
import com.foldslice.app.data.SavedOrcaProfile
import com.foldslice.app.security.SavedPrinterProfile
import com.foldslice.bambu3mf.profile.ProfileImportResult
import com.foldslice.bambulan.model.DiscoveredBambuPrinter
import com.foldslice.bambulan.model.ServerCertificateInfo
import com.foldslice.cadscript.CadCompileResult
import com.foldslice.cadscript.CadDiagnostic
import com.foldslice.cadscript.CadScriptLanguage
import com.foldslice.cadscript.CustomizerParameter
import com.foldslice.slicercore.model.DemoMeshes
import com.foldslice.slicercore.model.FilamentPreset
import com.foldslice.slicercore.model.Mesh3D
import com.foldslice.slicercore.model.PlateObject
import com.foldslice.slicercore.model.PrinterPreset
import com.foldslice.slicercore.model.SettingKey
import com.foldslice.slicercore.model.SlicedPlate
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.SlicerWarning
import com.foldslice.viewport3d.gl.ToolpathColorMode

enum class DemoModelType(val displayName: String, val subtitle: String) {
    CALIBRATION_CUBE_20MM(
        displayName = "20mm Calibration Cube",
        subtitle = "12 tris • 20 × 20 × 20 mm",
    ),
    OVERHANG_TEST_ARCH(
        displayName = "Overhang Test Arch",
        subtitle = "30°–65° slopes + bridge",
    ),
    HOLLOW_CYLINDER(
        displayName = "Hollow Cylinder",
        subtitle = "30 × 20 × 30 mm bore",
    ),
    ;

    fun createMesh(): Mesh3D = when (this) {
        CALIBRATION_CUBE_20MM -> DemoMeshes.calibrationCube20mm()
        OVERHANG_TEST_ARCH -> DemoMeshes.overhangTestArch()
        HOLLOW_CYLINDER -> DemoMeshes.hollowCylinder()
    }
}

enum class TransformTool(val label: String) {
    MOVE("Move"),
    ROTATE("Rotate 90°"),
    LAY_FLAT("Lay Flat"),
    SCALE("Scale %"),
}

enum class AdvancedSection(val title: String) {
    QUALITY("Quality & Line Widths"),
    STRENGTH("Strength & Shells"),
    SPEED_FLOW("Speed & Flow"),
    SUPPORT("Support & Adhesion"),
    THERMAL("Filament & Thermal"),
    MULTI_MATERIAL("Multi-Material & H2C"),
    PROFILES_GCODE("Profiles & Custom G-code"),
}

enum class PendingLanAction {
    SEND_JOB,
    SAVE_AND_PROBE,
    REFRESH_TELEMETRY,
}

sealed interface PendingDialog {
    data object None : PendingDialog

    data object DemoAndImportPicker : PendingDialog

    data object PrinterConfig : PendingDialog

    data object CalibrationGenerator : PendingDialog

    data class TofuApproval(
        val certificate: ServerCertificateInfo,
        val pendingProfile: SavedPrinterProfile,
        val retryAction: PendingLanAction,
    ) : PendingDialog

    data class CertMismatchAlert(
        val expectedPin: String,
        val actualCertificate: ServerCertificateInfo,
        val pendingProfile: SavedPrinterProfile,
        val retryAction: PendingLanAction,
    ) : PendingDialog

    data class OrcaImportResult(val result: ProfileImportResult) : PendingDialog

    data class CloudSafeUploadComplete(val remotePath: String, val printerName: String) : PendingDialog

    data class LanDeveloperUploadComplete(val remotePath: String, val printerName: String) : PendingDialog
}

sealed interface LanSendPhase {
    data object Idle : LanSendPhase

    data object Probing : LanSendPhase

    data class Uploading(val fraction: Float, val stage: String) : LanSendPhase

    data class StartingPrint(val remotePath: String) : LanSendPhase

    data class CompletedCloudSafe(val remotePath: String) : LanSendPhase

    data class CompletedStarted(val remotePath: String) : LanSendPhase

    data class Failed(val message: String) : LanSendPhase
}

data class GcodeValidationState(val startError: String? = null, val endError: String? = null) {
    val hasErrors: Boolean
        get() = !startError.isNullOrBlank() || !endError.isNullOrBlank()
}

data class BuildPlateTab(
    val id: String,
    val name: String,
    val objects: List<PlateObject> = emptyList(),
    val selectedObjectId: String? = null,
    val slicedPlate: SlicedPlate? = null,
    val selectedLayerIndex: Int = 0,
)

/**
 * UI state for the Gemini Script-to-STL Studio sheet. Never holds raw companion bearer tokens.
 */
data class CadScriptStudioState(
    val isOpen: Boolean = false,
    val language: CadScriptLanguage = CadScriptLanguage.OPENSCAD,
    val source: String = "",
    val originalSource: String = "",
    val customizerParameters: List<CustomizerParameter> = emptyList(),
    val parameterOverrides: Map<String, String> = emptyMap(),
    val isCompiling: Boolean = false,
    val diagnostics: List<CadDiagnostic> = emptyList(),
    val compiledResult: CadCompileResult? = null,
    val needsFreeCadApproval: Boolean = false,
    val errorMessage: String? = null,
    val savedCompanionUrl: String? = null,
    val hasCompanionToken: Boolean = false,
    val extractedFromMarkdown: Boolean = false,
)

data class FoldSliceUiState(
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    val isAdvancedMode: Boolean = false,
    val activeConfig: SlicerConfig = SlicerConfig.fromPresets(),
    val baselineConfig: SlicerConfig = SlicerConfig.fromPresets(),
    val plates: List<BuildPlateTab> = listOf(BuildPlateTab(id = DEFAULT_PLATE_ID, name = DEFAULT_PLATE_NAME)),
    val activePlateIndex: Int = 0,
    val objects: List<PlateObject> = emptyList(),
    val selectedObjectId: String? = null,
    val activeTransformTool: TransformTool = TransformTool.MOVE,
    val isLayFlatPickMode: Boolean = false,
    val isDragMoveMode: Boolean = false,
    val isNonUniformScaleEnabled: Boolean = false,
    val moveStepMm: Double = 1.0,
    val resetCameraTrigger: Int = 0,
    val slicedPlate: SlicedPlate? = null,
    val isSlicing: Boolean = false,
    val sliceProgressFraction: Float = 0f,
    val sliceProgressStage: String = "",
    val selectedLayerIndex: Int = 0,
    val showToolpathPreview: Boolean = false,
    val toolpathColorMode: ToolpathColorMode = ToolpathColorMode.FEATURE_TYPE,
    val showTravelMoves: Boolean = false,
    val showOverhangHeatTint: Boolean = false,
    val preSliceWarnings: List<SlicerWarning> = emptyList(),
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val advancedSearchQuery: String = "",
    val showModifiedOnly: Boolean = false,
    val expandedSections: Set<AdvancedSection> = setOf(AdvancedSection.QUALITY),
    val savedOrcaProfiles: List<SavedOrcaProfile> = emptyList(),
    val recentPlates: List<RecentPlateSummary> = emptyList(),
    val savedPrinterProfile: SavedPrinterProfile? = null,
    val lastTelemetry: CachedPrinterTelemetry? = null,
    val discoveredPrinters: List<DiscoveredBambuPrinter> = emptyList(),
    val isDiscoveringPrinters: Boolean = false,
    val isSendingPrinterControl: Boolean = false,
    val isWifiConnected: Boolean = false,
    val isRefreshingTelemetry: Boolean = false,
    val lanSendPhase: LanSendPhase = LanSendPhase.Idle,
    val gcodeValidation: GcodeValidationState = GcodeValidationState(),
    val cadStudio: CadScriptStudioState = CadScriptStudioState(),
    val pendingDialog: PendingDialog = PendingDialog.None,
    val isBusyImportingMesh: Boolean = false,
    val isBusyExporting: Boolean = false,
    val snackbarMessage: String? = null,
    val vaultResetNotice: String? = null,
) {
    val activePrinter: PrinterPreset
        get() = activeConfig.resolvedPrinter()

    val activeFilament: FilamentPreset
        get() = activeConfig.activeFilament()

    val activePlate: BuildPlateTab
        get() = plates.getOrNull(activePlateIndex) ?: plates.first()

    val selectedObject: PlateObject?
        get() = objects.firstOrNull { it.id == selectedObjectId }

    val modifiedKeys: Set<SettingKey>
        get() = activeConfig.modifiedKeys(baselineConfig)

    val layerCount: Int
        get() = slicedPlate?.toolpathBuffer?.layerCount ?: 0

    val activePlateWarnings: List<SlicerWarning>
        get() = slicedPlate?.warnings ?: emptyList()

    val selectedLayerZHeightMm: Double
        get() = slicedPlate?.layerHeightsMm?.getOrNull(selectedLayerIndex)?.toDouble() ?: 0.0

    val supportedLayerHeightsMm: List<Double>
        get() = SlicerConfig.supportedLayerHeightsMm(activeConfig.nozzleDiameterMm)

    val slotColorsHex: Map<Int, String>
        get() = activeConfig.amsSlots.associate { slot -> slot.slot1Based to slot.resolvedColorHex() }

    val currentPlateName: String
        get() =
            when {
                objects.isEmpty() -> activePlate.name
                objects.size == 1 -> objects.first().name
                else -> "${objects.first().name} + ${objects.size - 1}"
            }

    val isLanBusy: Boolean
        get() =
            lanSendPhase is LanSendPhase.Probing ||
                lanSendPhase is LanSendPhase.Uploading ||
                lanSendPhase is LanSendPhase.StartingPrint

    companion object {
        const val DEFAULT_PLATE_ID: String = "plate_1"
        const val DEFAULT_PLATE_NAME: String = "Plate 1"
    }
}

sealed interface FoldSliceUiEvent {
    data class LaunchCreateDocument(val artifact: ExportedArtifact) : FoldSliceUiEvent

    data class LaunchShareFile(val artifact: ExportedArtifact) : FoldSliceUiEvent

    data class CopyToClipboard(val label: String, val text: String) : FoldSliceUiEvent
}
