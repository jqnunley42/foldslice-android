package com.foldslice.slicercore.model

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.round

private const val REFERENCE_NOZZLE_MM: Double = 0.4
private const val BASE_FIRST_LAYER_HEIGHT_04_MM: Double = 0.20
private const val BASE_OUTER_LINE_WIDTH_04_MM: Double = 0.42
private const val BASE_INNER_LINE_WIDTH_04_MM: Double = 0.45
private const val BASE_SUPPORT_Z_DIST_04_MM: Double = 0.20
private const val HUNDREDTHS_SCALE: Double = 100.0
private const val DOUBLE_DIFF_EPSILON: Double = 1e-6

private val BASE_LAYER_HEIGHTS_04_MM: List<Double> = listOf(0.08, 0.12, 0.16, 0.20, 0.28)

@Serializable
enum class StrengthPreset(
    val displayName: String,
    val defaultWallLoops: Int,
    val defaultTopShellLayers: Int,
    val defaultBottomShellLayers: Int,
    val defaultInfillDensityPercent: Int,
    val defaultInfillPattern: InfillPattern,
) {
    DRAFT(
        displayName = "Draft",
        defaultWallLoops = 2,
        defaultTopShellLayers = 3,
        defaultBottomShellLayers = 3,
        defaultInfillDensityPercent = 10,
        defaultInfillPattern = InfillPattern.GRID,
    ),
    STANDARD(
        displayName = "Standard",
        defaultWallLoops = 2,
        defaultTopShellLayers = 5,
        defaultBottomShellLayers = 4,
        defaultInfillDensityPercent = 15,
        defaultInfillPattern = InfillPattern.GYROID,
    ),
    STRONG(
        displayName = "Strong",
        defaultWallLoops = 4,
        defaultTopShellLayers = 6,
        defaultBottomShellLayers = 5,
        defaultInfillDensityPercent = 25,
        defaultInfillPattern = InfillPattern.GYROID,
    ),
    STRUCTURAL(
        displayName = "Structural",
        defaultWallLoops = 6,
        defaultTopShellLayers = 7,
        defaultBottomShellLayers = 6,
        defaultInfillDensityPercent = 40,
        defaultInfillPattern = InfillPattern.GYROID,
    ),
}

@Serializable
enum class InfillPattern(val displayName: String) {
    GYROID("Gyroid"),
    GRID("Grid"),
    CUBIC("Cubic"),
    RECTILINEAR("Rectilinear"),
}

@Serializable
enum class SupportMode(val displayName: String) {
    OFF("Off"),
    NORMAL("Normal"),
    TREE("Tree"),
}

@Serializable
enum class AdhesionType(val displayName: String) {
    AUTO("Auto"),
    NONE("None"),
    SKIRT("Skirt"),
    BRIM("Brim"),
}

@Serializable
enum class SeamPosition(val displayName: String) {
    ALIGNED("Aligned"),
    BACK("Back"),
    RANDOM("Random"),
    NEAREST("Nearest"),
    SCARF("Scarf Joint"),
}

@Serializable
enum class WallOrder(val displayName: String) {
    INNER_OUTER("Inner / Outer"),
    OUTER_INNER("Outer / Inner"),
}

@Serializable
enum class SettingKey(val displayName: String) {
    // Quality & Line Widths
    LAYER_HEIGHT_MM("Layer Height"),
    FIRST_LAYER_HEIGHT_MM("First Layer Height"),
    DEFAULT_LINE_WIDTH_MM("Default Line Width"),
    OUTER_WALL_LINE_WIDTH_MM("Outer Wall Line Width"),
    INNER_WALL_LINE_WIDTH_MM("Inner Wall Line Width"),
    TOP_SURFACE_LINE_WIDTH_MM("Top Surface Line Width"),
    SPARSE_INFILL_LINE_WIDTH_MM("Sparse Infill Line Width"),
    SEAM_POSITION("Seam Position"),
    SCARF_SEAM_LENGTH_MM("Scarf Seam Length"),
    ELEPHANT_FOOT_COMP_MM("Elephant Foot Compensation"),
    GAP_FILL_ENABLED("Gap Fill"),
    ARACHNE_THIN_WALLS_ENABLED("Arachne Thin Walls"),

    // Strength & Shells
    WALL_LOOPS("Wall Loops"),
    TOP_SHELL_LAYERS("Top Shell Layers"),
    BOTTOM_SHELL_LAYERS("Bottom Shell Layers"),
    INFILL_DENSITY_PERCENT("Sparse Infill Density"),
    INFILL_PATTERN("Sparse Infill Pattern"),
    WALL_ORDER("Wall Printing Order"),

    // Speed & Acceleration
    OUTER_WALL_SPEED_MM_PER_S("Outer Wall Speed"),
    INNER_WALL_SPEED_MM_PER_S("Inner Wall Speed"),
    SPARSE_INFILL_SPEED_MM_PER_S("Sparse Infill Speed"),
    TOP_SURFACE_SPEED_MM_PER_S("Top Surface Speed"),
    BRIDGE_FLOW_RATIO("Bridge Flow Ratio"),
    BRIDGE_SPEED_MM_PER_S("Bridge Speed"),
    SUPPORT_SPEED_MM_PER_S("Support Speed"),
    TRAVEL_SPEED_MM_PER_S("Travel Speed"),
    FIRST_LAYER_SPEED_MM_PER_S("First Layer Speed"),
    OVERHANG_SLOWDOWN_ENABLED("Slow Down for Overhangs"),
    MAX_VOLUMETRIC_FLOW_MM3_PER_S("Max Volumetric Flow"),
    DEFAULT_ACCELERATION_MM_PER_S2("Default Acceleration"),
    OUTER_WALL_ACCELERATION_MM_PER_S2("Outer Wall Acceleration"),

    // Supports & Build Plate Adhesion
    SUPPORT_MODE("Support Mode"),
    SUPPORT_BUILD_PLATE_ONLY("Support on Build Plate Only"),
    OVERHANG_THRESHOLD_DEG("Overhang Threshold Angle"),
    SUPPORT_Z_DISTANCE_MM("Support Top/Bottom Z Distance"),
    SUPPORT_XY_SEPARATION_MM("Support Object XY Distance"),
    SUPPORT_INTERFACE_LAYERS("Support Interface Layers"),
    ADHESION_TYPE("Bed Adhesion Type"),
    BRIM_WIDTH_MM("Brim Width"),
    SKIRT_LOOPS("Skirt Loops"),
    SKIRT_DISTANCE_MM("Skirt Distance"),

    // Filament Thermal, Cooling & Retraction
    NOZZLE_IS_HARDENED("Hardened Nozzle"),
    NOZZLE_TEMP_FIRST_LAYER_C("Nozzle Temp (First Layer)"),
    NOZZLE_TEMP_OTHER_LAYERS_C("Nozzle Temp (Other Layers)"),
    BED_TEMP_FIRST_LAYER_C("Bed Temp (First Layer)"),
    BED_TEMP_OTHER_LAYERS_C("Bed Temp (Other Layers)"),
    CHAMBER_TEMP_C("Active Chamber Temp"),
    RETRACTION_LENGTH_MM("Retraction Length"),
    RETRACTION_SPEED_MM_PER_S("Retraction Speed"),
    Z_HOP_MM("Z-Hop When Retracted"),
    FAN_MIN_PERCENT("Part Cooling Fan Min"),
    FAN_MAX_PERCENT("Part Cooling Fan Max"),
    BRIDGE_FAN_PERCENT("Bridge Fan Speed"),
    AUX_FAN_PERCENT("Auxiliary Part Fan"),
    EXHAUST_FAN_PERCENT("Chamber Exhaust Fan"),
    PRESSURE_ADVANCE_K("Pressure Advance (K)"),

    // Multi-Material & Custom G-code
    PRIME_TOWER_ENABLED("Enable Prime Tower"),
    PRIME_TOWER_WIDTH_MM("Prime Tower Width"),
    FLUSH_VOLUME_MULTIPLIER("Flush Volume Multiplier"),
    CUSTOM_START_GCODE("Custom Start G-code"),
    CUSTOM_END_GCODE("Custom End G-code"),

    // Per-Layer Calibration Overrides
    LAYER_TEMP_OVERRIDES_C("Layer Temperature Overrides"),
    LAYER_PA_OVERRIDES_K("Layer Pressure Advance Overrides"),
    LAYER_MAX_VOLUMETRIC_OVERRIDES_MM3_PER_S("Layer Volumetric Flow Overrides"),
}

@Serializable
data class SlicerConfig(
    val printerPresetId: String = BuiltInPrinters.DEFAULT.id,
    val nozzleDiameterMm: Double = BuiltInPrinters.DEFAULT.defaultNozzleMm,
    val nozzleIsHardened: Boolean = BuiltInPrinters.DEFAULT.defaultHardenedNozzle,
    val hotendMode: HotendMode = HotendMode.LEFT,
    val plateType: PlateType = PlateType.TEXTURED_PEI,
    val activeAmsSlot1Based: Int = 1,
    val amsSlots: List<AmsSlotConfig> = BuiltInFilaments.defaultAmsSlots(),
    val layerHeightMm: Double = 0.20,
    val firstLayerHeightMm: Double = 0.20,
    val defaultLineWidthMm: Double = 0.42,
    val outerWallLineWidthMm: Double = 0.42,
    val innerWallLineWidthMm: Double = 0.45,
    val topSurfaceLineWidthMm: Double = 0.42,
    val sparseInfillLineWidthMm: Double = 0.45,
    val seamPosition: SeamPosition = SeamPosition.ALIGNED,
    val scarfSeamLengthMm: Double = 15.0,
    val elephantFootCompMm: Double = 0.15,
    val gapFillEnabled: Boolean = true,
    val arachneThinWallsEnabled: Boolean = true,
    val strengthPreset: StrengthPreset = StrengthPreset.STANDARD,
    val wallLoops: Int = StrengthPreset.STANDARD.defaultWallLoops,
    val topShellLayers: Int = StrengthPreset.STANDARD.defaultTopShellLayers,
    val bottomShellLayers: Int = StrengthPreset.STANDARD.defaultBottomShellLayers,
    val infillDensityPercent: Int = StrengthPreset.STANDARD.defaultInfillDensityPercent,
    val infillPattern: InfillPattern = StrengthPreset.STANDARD.defaultInfillPattern,
    val wallOrder: WallOrder = WallOrder.INNER_OUTER,
    val outerWallSpeedMmPerS: Double = 200.0,
    val innerWallSpeedMmPerS: Double = 300.0,
    val sparseInfillSpeedMmPerS: Double = 270.0,
    val topSurfaceSpeedMmPerS: Double = 200.0,
    val overhangSlowdownEnabled: Boolean = true,
    val bridgeFlowRatio: Double = 0.95,
    val bridgeSpeedMmPerS: Double = 50.0,
    val bridgeFanPercent: Int = 100,
    val supportSpeedMmPerS: Double = 150.0,
    val travelSpeedMmPerS: Double = 500.0,
    val firstLayerSpeedMmPerS: Double = 50.0,
    val maxVolumetricFlowMm3PerS: Double = BuiltInFilaments.DEFAULT.maxVolumetricFlowMm3PerS,
    val defaultAccelerationMmPerS2: Double = 10_000.0,
    val outerWallAccelerationMmPerS2: Double = 5_000.0,
    val supportMode: SupportMode = SupportMode.OFF,
    val supportBuildPlateOnly: Boolean = false,
    val overhangThresholdDeg: Double = 45.0,
    val supportZDistanceMm: Double = 0.20,
    val supportXySeparationMm: Double = 0.35,
    val supportInterfaceLayers: Int = 2,
    val adhesionType: AdhesionType = AdhesionType.AUTO,
    val brimWidthMm: Double = 5.0,
    val skirtLoops: Int = 1,
    val skirtDistanceMm: Double = 2.0,
    val nozzleTempFirstLayerC: Int = BuiltInFilaments.DEFAULT.nozzleTempFirstLayerC,
    val nozzleTempOtherLayersC: Int = BuiltInFilaments.DEFAULT.nozzleTempOtherLayersC,
    val bedTempFirstLayerC: Int = BuiltInFilaments.DEFAULT.bedTempForPlate(PlateType.TEXTURED_PEI),
    val bedTempOtherLayersC: Int = BuiltInFilaments.DEFAULT.bedTempForPlate(PlateType.TEXTURED_PEI),
    val chamberTempC: Int = BuiltInFilaments.DEFAULT.targetChamberTempC,
    val retractionLengthMm: Double = BuiltInFilaments.DEFAULT.retractionLengthMm,
    val retractionSpeedMmPerS: Double = BuiltInFilaments.DEFAULT.retractionSpeedMmPerS,
    val zHopMm: Double = BuiltInFilaments.DEFAULT.zHopMm,
    val fanMinPercent: Int = BuiltInFilaments.DEFAULT.fanMinPercent,
    val fanMaxPercent: Int = BuiltInFilaments.DEFAULT.fanMaxPercent,
    val auxFanPercent: Int = BuiltInFilaments.DEFAULT.auxFanPercent,
    val exhaustFanPercent: Int = BuiltInFilaments.DEFAULT.exhaustFanPercent,
    val pressureAdvanceK: Double = BuiltInFilaments.DEFAULT.pressureAdvanceK,
    val primeTowerEnabled: Boolean = true,
    val primeTowerWidthMm: Double = 35.0,
    val flushVolumeMultiplier: Double = 1.0,
    val customStartGcode: String = "",
    val customEndGcode: String = "",
    val layerTempOverridesC: Map<Int, Int> = emptyMap(),
    val layerPaOverridesK: Map<Int, Double> = emptyMap(),
    val layerMaxVolumetricOverridesMm3PerS: Map<Int, Double> = emptyMap(),
) {
    fun resolvedPrinter(): PrinterPreset = BuiltInPrinters.byId(printerPresetId) ?: BuiltInPrinters.DEFAULT

    fun activeFilament(): FilamentPreset {
        val activeSlot =
            amsSlots.firstOrNull { it.slot1Based == activeAmsSlot1Based }
                ?: amsSlots.firstOrNull()
        return activeSlot?.resolvedFilament() ?: BuiltInFilaments.DEFAULT
    }

    fun modifiedKeys(baseline: SlicerConfig): Set<SettingKey> = SettingKey.entries.filterTo(linkedSetOf()) { key ->
        !valuesMatch(settingValue(key), baseline.settingValue(key))
    }

    fun resetSetting(key: SettingKey, baseline: SlicerConfig): SlicerConfig = when (key) {
        SettingKey.LAYER_HEIGHT_MM,
        SettingKey.FIRST_LAYER_HEIGHT_MM,
        SettingKey.DEFAULT_LINE_WIDTH_MM,
        SettingKey.OUTER_WALL_LINE_WIDTH_MM,
        SettingKey.INNER_WALL_LINE_WIDTH_MM,
        SettingKey.TOP_SURFACE_LINE_WIDTH_MM,
        SettingKey.SPARSE_INFILL_LINE_WIDTH_MM,
        SettingKey.SEAM_POSITION,
        SettingKey.SCARF_SEAM_LENGTH_MM,
        SettingKey.ELEPHANT_FOOT_COMP_MM,
        SettingKey.GAP_FILL_ENABLED,
        SettingKey.ARACHNE_THIN_WALLS_ENABLED,
        -> resetQualitySetting(key, baseline)

        SettingKey.WALL_LOOPS,
        SettingKey.TOP_SHELL_LAYERS,
        SettingKey.BOTTOM_SHELL_LAYERS,
        SettingKey.INFILL_DENSITY_PERCENT,
        SettingKey.INFILL_PATTERN,
        SettingKey.WALL_ORDER,
        -> resetStrengthSetting(key, baseline)

        SettingKey.OUTER_WALL_SPEED_MM_PER_S,
        SettingKey.INNER_WALL_SPEED_MM_PER_S,
        SettingKey.SPARSE_INFILL_SPEED_MM_PER_S,
        SettingKey.TOP_SURFACE_SPEED_MM_PER_S,
        SettingKey.BRIDGE_FLOW_RATIO,
        SettingKey.BRIDGE_SPEED_MM_PER_S,
        SettingKey.SUPPORT_SPEED_MM_PER_S,
        SettingKey.TRAVEL_SPEED_MM_PER_S,
        SettingKey.FIRST_LAYER_SPEED_MM_PER_S,
        SettingKey.OVERHANG_SLOWDOWN_ENABLED,
        SettingKey.MAX_VOLUMETRIC_FLOW_MM3_PER_S,
        SettingKey.DEFAULT_ACCELERATION_MM_PER_S2,
        SettingKey.OUTER_WALL_ACCELERATION_MM_PER_S2,
        -> resetSpeedSetting(key, baseline)

        SettingKey.SUPPORT_MODE,
        SettingKey.SUPPORT_BUILD_PLATE_ONLY,
        SettingKey.OVERHANG_THRESHOLD_DEG,
        SettingKey.SUPPORT_Z_DISTANCE_MM,
        SettingKey.SUPPORT_XY_SEPARATION_MM,
        SettingKey.SUPPORT_INTERFACE_LAYERS,
        SettingKey.ADHESION_TYPE,
        SettingKey.BRIM_WIDTH_MM,
        SettingKey.SKIRT_LOOPS,
        SettingKey.SKIRT_DISTANCE_MM,
        -> resetSupportSetting(key, baseline)

        SettingKey.NOZZLE_IS_HARDENED,
        SettingKey.NOZZLE_TEMP_FIRST_LAYER_C,
        SettingKey.NOZZLE_TEMP_OTHER_LAYERS_C,
        SettingKey.BED_TEMP_FIRST_LAYER_C,
        SettingKey.BED_TEMP_OTHER_LAYERS_C,
        SettingKey.CHAMBER_TEMP_C,
        SettingKey.RETRACTION_LENGTH_MM,
        SettingKey.RETRACTION_SPEED_MM_PER_S,
        SettingKey.Z_HOP_MM,
        SettingKey.FAN_MIN_PERCENT,
        SettingKey.FAN_MAX_PERCENT,
        SettingKey.BRIDGE_FAN_PERCENT,
        SettingKey.AUX_FAN_PERCENT,
        SettingKey.EXHAUST_FAN_PERCENT,
        SettingKey.PRESSURE_ADVANCE_K,
        -> resetThermalSetting(key, baseline)

        SettingKey.PRIME_TOWER_ENABLED,
        SettingKey.PRIME_TOWER_WIDTH_MM,
        SettingKey.FLUSH_VOLUME_MULTIPLIER,
        SettingKey.CUSTOM_START_GCODE,
        SettingKey.CUSTOM_END_GCODE,
        SettingKey.LAYER_TEMP_OVERRIDES_C,
        SettingKey.LAYER_PA_OVERRIDES_K,
        SettingKey.LAYER_MAX_VOLUMETRIC_OVERRIDES_MM3_PER_S,
        -> resetMultiMaterialSetting(key, baseline)
    }

    private fun settingValue(key: SettingKey): Any = when (key) {
        SettingKey.LAYER_HEIGHT_MM,
        SettingKey.FIRST_LAYER_HEIGHT_MM,
        SettingKey.DEFAULT_LINE_WIDTH_MM,
        SettingKey.OUTER_WALL_LINE_WIDTH_MM,
        SettingKey.INNER_WALL_LINE_WIDTH_MM,
        SettingKey.TOP_SURFACE_LINE_WIDTH_MM,
        SettingKey.SPARSE_INFILL_LINE_WIDTH_MM,
        SettingKey.SEAM_POSITION,
        SettingKey.SCARF_SEAM_LENGTH_MM,
        SettingKey.ELEPHANT_FOOT_COMP_MM,
        SettingKey.GAP_FILL_ENABLED,
        SettingKey.ARACHNE_THIN_WALLS_ENABLED,
        -> qualitySettingValue(key)

        SettingKey.WALL_LOOPS,
        SettingKey.TOP_SHELL_LAYERS,
        SettingKey.BOTTOM_SHELL_LAYERS,
        SettingKey.INFILL_DENSITY_PERCENT,
        SettingKey.INFILL_PATTERN,
        SettingKey.WALL_ORDER,
        -> strengthSettingValue(key)

        SettingKey.OUTER_WALL_SPEED_MM_PER_S,
        SettingKey.INNER_WALL_SPEED_MM_PER_S,
        SettingKey.SPARSE_INFILL_SPEED_MM_PER_S,
        SettingKey.TOP_SURFACE_SPEED_MM_PER_S,
        SettingKey.BRIDGE_FLOW_RATIO,
        SettingKey.BRIDGE_SPEED_MM_PER_S,
        SettingKey.SUPPORT_SPEED_MM_PER_S,
        SettingKey.TRAVEL_SPEED_MM_PER_S,
        SettingKey.FIRST_LAYER_SPEED_MM_PER_S,
        SettingKey.OVERHANG_SLOWDOWN_ENABLED,
        SettingKey.MAX_VOLUMETRIC_FLOW_MM3_PER_S,
        SettingKey.DEFAULT_ACCELERATION_MM_PER_S2,
        SettingKey.OUTER_WALL_ACCELERATION_MM_PER_S2,
        -> speedSettingValue(key)

        SettingKey.SUPPORT_MODE,
        SettingKey.SUPPORT_BUILD_PLATE_ONLY,
        SettingKey.OVERHANG_THRESHOLD_DEG,
        SettingKey.SUPPORT_Z_DISTANCE_MM,
        SettingKey.SUPPORT_XY_SEPARATION_MM,
        SettingKey.SUPPORT_INTERFACE_LAYERS,
        SettingKey.ADHESION_TYPE,
        SettingKey.BRIM_WIDTH_MM,
        SettingKey.SKIRT_LOOPS,
        SettingKey.SKIRT_DISTANCE_MM,
        -> supportSettingValue(key)

        SettingKey.NOZZLE_IS_HARDENED,
        SettingKey.NOZZLE_TEMP_FIRST_LAYER_C,
        SettingKey.NOZZLE_TEMP_OTHER_LAYERS_C,
        SettingKey.BED_TEMP_FIRST_LAYER_C,
        SettingKey.BED_TEMP_OTHER_LAYERS_C,
        SettingKey.CHAMBER_TEMP_C,
        SettingKey.RETRACTION_LENGTH_MM,
        SettingKey.RETRACTION_SPEED_MM_PER_S,
        SettingKey.Z_HOP_MM,
        SettingKey.FAN_MIN_PERCENT,
        SettingKey.FAN_MAX_PERCENT,
        SettingKey.BRIDGE_FAN_PERCENT,
        SettingKey.AUX_FAN_PERCENT,
        SettingKey.EXHAUST_FAN_PERCENT,
        SettingKey.PRESSURE_ADVANCE_K,
        -> thermalSettingValue(key)

        SettingKey.PRIME_TOWER_ENABLED,
        SettingKey.PRIME_TOWER_WIDTH_MM,
        SettingKey.FLUSH_VOLUME_MULTIPLIER,
        SettingKey.CUSTOM_START_GCODE,
        SettingKey.CUSTOM_END_GCODE,
        SettingKey.LAYER_TEMP_OVERRIDES_C,
        SettingKey.LAYER_PA_OVERRIDES_K,
        SettingKey.LAYER_MAX_VOLUMETRIC_OVERRIDES_MM3_PER_S,
        -> multiMaterialSettingValue(key)
    }

    private fun qualitySettingValue(key: SettingKey): Any = when (key) {
        SettingKey.LAYER_HEIGHT_MM -> layerHeightMm
        SettingKey.FIRST_LAYER_HEIGHT_MM -> firstLayerHeightMm
        SettingKey.DEFAULT_LINE_WIDTH_MM -> defaultLineWidthMm
        SettingKey.OUTER_WALL_LINE_WIDTH_MM -> outerWallLineWidthMm
        SettingKey.INNER_WALL_LINE_WIDTH_MM -> innerWallLineWidthMm
        SettingKey.TOP_SURFACE_LINE_WIDTH_MM -> topSurfaceLineWidthMm
        SettingKey.SPARSE_INFILL_LINE_WIDTH_MM -> sparseInfillLineWidthMm
        SettingKey.SEAM_POSITION -> seamPosition
        SettingKey.SCARF_SEAM_LENGTH_MM -> scarfSeamLengthMm
        SettingKey.ELEPHANT_FOOT_COMP_MM -> elephantFootCompMm
        SettingKey.GAP_FILL_ENABLED -> gapFillEnabled
        SettingKey.ARACHNE_THIN_WALLS_ENABLED -> arachneThinWallsEnabled
        else -> error("Unexpected quality key: $key")
    }

    private fun strengthSettingValue(key: SettingKey): Any = when (key) {
        SettingKey.WALL_LOOPS -> wallLoops
        SettingKey.TOP_SHELL_LAYERS -> topShellLayers
        SettingKey.BOTTOM_SHELL_LAYERS -> bottomShellLayers
        SettingKey.INFILL_DENSITY_PERCENT -> infillDensityPercent
        SettingKey.INFILL_PATTERN -> infillPattern
        SettingKey.WALL_ORDER -> wallOrder
        else -> error("Unexpected strength key: $key")
    }

    private fun speedSettingValue(key: SettingKey): Any = when (key) {
        SettingKey.OUTER_WALL_SPEED_MM_PER_S -> outerWallSpeedMmPerS
        SettingKey.INNER_WALL_SPEED_MM_PER_S -> innerWallSpeedMmPerS
        SettingKey.SPARSE_INFILL_SPEED_MM_PER_S -> sparseInfillSpeedMmPerS
        SettingKey.TOP_SURFACE_SPEED_MM_PER_S -> topSurfaceSpeedMmPerS
        SettingKey.BRIDGE_FLOW_RATIO -> bridgeFlowRatio
        SettingKey.BRIDGE_SPEED_MM_PER_S -> bridgeSpeedMmPerS
        SettingKey.SUPPORT_SPEED_MM_PER_S -> supportSpeedMmPerS
        SettingKey.TRAVEL_SPEED_MM_PER_S -> travelSpeedMmPerS
        SettingKey.FIRST_LAYER_SPEED_MM_PER_S -> firstLayerSpeedMmPerS
        SettingKey.OVERHANG_SLOWDOWN_ENABLED -> overhangSlowdownEnabled
        SettingKey.MAX_VOLUMETRIC_FLOW_MM3_PER_S -> maxVolumetricFlowMm3PerS
        SettingKey.DEFAULT_ACCELERATION_MM_PER_S2 -> defaultAccelerationMmPerS2
        SettingKey.OUTER_WALL_ACCELERATION_MM_PER_S2 -> outerWallAccelerationMmPerS2
        else -> error("Unexpected speed key: $key")
    }

    private fun supportSettingValue(key: SettingKey): Any = when (key) {
        SettingKey.SUPPORT_MODE -> supportMode
        SettingKey.SUPPORT_BUILD_PLATE_ONLY -> supportBuildPlateOnly
        SettingKey.OVERHANG_THRESHOLD_DEG -> overhangThresholdDeg
        SettingKey.SUPPORT_Z_DISTANCE_MM -> supportZDistanceMm
        SettingKey.SUPPORT_XY_SEPARATION_MM -> supportXySeparationMm
        SettingKey.SUPPORT_INTERFACE_LAYERS -> supportInterfaceLayers
        SettingKey.ADHESION_TYPE -> adhesionType
        SettingKey.BRIM_WIDTH_MM -> brimWidthMm
        SettingKey.SKIRT_LOOPS -> skirtLoops
        SettingKey.SKIRT_DISTANCE_MM -> skirtDistanceMm
        else -> error("Unexpected support key: $key")
    }

    private fun thermalSettingValue(key: SettingKey): Any = when (key) {
        SettingKey.NOZZLE_IS_HARDENED -> nozzleIsHardened
        SettingKey.NOZZLE_TEMP_FIRST_LAYER_C -> nozzleTempFirstLayerC
        SettingKey.NOZZLE_TEMP_OTHER_LAYERS_C -> nozzleTempOtherLayersC
        SettingKey.BED_TEMP_FIRST_LAYER_C -> bedTempFirstLayerC
        SettingKey.BED_TEMP_OTHER_LAYERS_C -> bedTempOtherLayersC
        SettingKey.CHAMBER_TEMP_C -> chamberTempC
        SettingKey.RETRACTION_LENGTH_MM -> retractionLengthMm
        SettingKey.RETRACTION_SPEED_MM_PER_S -> retractionSpeedMmPerS
        SettingKey.Z_HOP_MM -> zHopMm
        SettingKey.FAN_MIN_PERCENT -> fanMinPercent
        SettingKey.FAN_MAX_PERCENT -> fanMaxPercent
        SettingKey.BRIDGE_FAN_PERCENT -> bridgeFanPercent
        SettingKey.AUX_FAN_PERCENT -> auxFanPercent
        SettingKey.EXHAUST_FAN_PERCENT -> exhaustFanPercent
        SettingKey.PRESSURE_ADVANCE_K -> pressureAdvanceK
        else -> error("Unexpected thermal key: $key")
    }

    private fun multiMaterialSettingValue(key: SettingKey): Any = when (key) {
        SettingKey.PRIME_TOWER_ENABLED -> primeTowerEnabled
        SettingKey.PRIME_TOWER_WIDTH_MM -> primeTowerWidthMm
        SettingKey.FLUSH_VOLUME_MULTIPLIER -> flushVolumeMultiplier
        SettingKey.CUSTOM_START_GCODE -> customStartGcode
        SettingKey.CUSTOM_END_GCODE -> customEndGcode
        SettingKey.LAYER_TEMP_OVERRIDES_C -> layerTempOverridesC
        SettingKey.LAYER_PA_OVERRIDES_K -> layerPaOverridesK
        SettingKey.LAYER_MAX_VOLUMETRIC_OVERRIDES_MM3_PER_S -> layerMaxVolumetricOverridesMm3PerS
        else -> error("Unexpected multi-material key: $key")
    }

    private fun resetQualitySetting(key: SettingKey, baseline: SlicerConfig): SlicerConfig = when (key) {
        SettingKey.LAYER_HEIGHT_MM -> copy(layerHeightMm = baseline.layerHeightMm)
        SettingKey.FIRST_LAYER_HEIGHT_MM -> copy(firstLayerHeightMm = baseline.firstLayerHeightMm)
        SettingKey.DEFAULT_LINE_WIDTH_MM -> copy(defaultLineWidthMm = baseline.defaultLineWidthMm)
        SettingKey.OUTER_WALL_LINE_WIDTH_MM -> copy(outerWallLineWidthMm = baseline.outerWallLineWidthMm)
        SettingKey.INNER_WALL_LINE_WIDTH_MM -> copy(innerWallLineWidthMm = baseline.innerWallLineWidthMm)
        SettingKey.TOP_SURFACE_LINE_WIDTH_MM -> copy(topSurfaceLineWidthMm = baseline.topSurfaceLineWidthMm)
        SettingKey.SPARSE_INFILL_LINE_WIDTH_MM -> copy(sparseInfillLineWidthMm = baseline.sparseInfillLineWidthMm)
        SettingKey.SEAM_POSITION -> copy(seamPosition = baseline.seamPosition)
        SettingKey.SCARF_SEAM_LENGTH_MM -> copy(scarfSeamLengthMm = baseline.scarfSeamLengthMm)
        SettingKey.ELEPHANT_FOOT_COMP_MM -> copy(elephantFootCompMm = baseline.elephantFootCompMm)
        SettingKey.GAP_FILL_ENABLED -> copy(gapFillEnabled = baseline.gapFillEnabled)
        SettingKey.ARACHNE_THIN_WALLS_ENABLED -> copy(arachneThinWallsEnabled = baseline.arachneThinWallsEnabled)
        else -> this
    }

    private fun resetStrengthSetting(key: SettingKey, baseline: SlicerConfig): SlicerConfig = when (key) {
        SettingKey.WALL_LOOPS -> copy(wallLoops = baseline.wallLoops)
        SettingKey.TOP_SHELL_LAYERS -> copy(topShellLayers = baseline.topShellLayers)
        SettingKey.BOTTOM_SHELL_LAYERS -> copy(bottomShellLayers = baseline.bottomShellLayers)
        SettingKey.INFILL_DENSITY_PERCENT -> copy(infillDensityPercent = baseline.infillDensityPercent)
        SettingKey.INFILL_PATTERN -> copy(infillPattern = baseline.infillPattern)
        SettingKey.WALL_ORDER -> copy(wallOrder = baseline.wallOrder)
        else -> this
    }

    private fun resetSpeedSetting(key: SettingKey, baseline: SlicerConfig): SlicerConfig = when (key) {
        SettingKey.OUTER_WALL_SPEED_MM_PER_S -> copy(outerWallSpeedMmPerS = baseline.outerWallSpeedMmPerS)
        SettingKey.INNER_WALL_SPEED_MM_PER_S -> copy(innerWallSpeedMmPerS = baseline.innerWallSpeedMmPerS)
        SettingKey.SPARSE_INFILL_SPEED_MM_PER_S -> copy(sparseInfillSpeedMmPerS = baseline.sparseInfillSpeedMmPerS)
        SettingKey.TOP_SURFACE_SPEED_MM_PER_S -> copy(topSurfaceSpeedMmPerS = baseline.topSurfaceSpeedMmPerS)
        SettingKey.BRIDGE_FLOW_RATIO -> copy(bridgeFlowRatio = baseline.bridgeFlowRatio)
        SettingKey.BRIDGE_SPEED_MM_PER_S -> copy(bridgeSpeedMmPerS = baseline.bridgeSpeedMmPerS)
        SettingKey.SUPPORT_SPEED_MM_PER_S -> copy(supportSpeedMmPerS = baseline.supportSpeedMmPerS)
        SettingKey.TRAVEL_SPEED_MM_PER_S -> copy(travelSpeedMmPerS = baseline.travelSpeedMmPerS)
        SettingKey.FIRST_LAYER_SPEED_MM_PER_S -> copy(firstLayerSpeedMmPerS = baseline.firstLayerSpeedMmPerS)
        SettingKey.OVERHANG_SLOWDOWN_ENABLED -> copy(overhangSlowdownEnabled = baseline.overhangSlowdownEnabled)
        SettingKey.MAX_VOLUMETRIC_FLOW_MM3_PER_S -> copy(maxVolumetricFlowMm3PerS = baseline.maxVolumetricFlowMm3PerS)
        SettingKey.DEFAULT_ACCELERATION_MM_PER_S2 -> copy(defaultAccelerationMmPerS2 = baseline.defaultAccelerationMmPerS2)
        SettingKey.OUTER_WALL_ACCELERATION_MM_PER_S2 -> copy(outerWallAccelerationMmPerS2 = baseline.outerWallAccelerationMmPerS2)
        else -> this
    }

    private fun resetSupportSetting(key: SettingKey, baseline: SlicerConfig): SlicerConfig = when (key) {
        SettingKey.SUPPORT_MODE -> copy(supportMode = baseline.supportMode)
        SettingKey.SUPPORT_BUILD_PLATE_ONLY -> copy(supportBuildPlateOnly = baseline.supportBuildPlateOnly)
        SettingKey.OVERHANG_THRESHOLD_DEG -> copy(overhangThresholdDeg = baseline.overhangThresholdDeg)
        SettingKey.SUPPORT_Z_DISTANCE_MM -> copy(supportZDistanceMm = baseline.supportZDistanceMm)
        SettingKey.SUPPORT_XY_SEPARATION_MM -> copy(supportXySeparationMm = baseline.supportXySeparationMm)
        SettingKey.SUPPORT_INTERFACE_LAYERS -> copy(supportInterfaceLayers = baseline.supportInterfaceLayers)
        SettingKey.ADHESION_TYPE -> copy(adhesionType = baseline.adhesionType)
        SettingKey.BRIM_WIDTH_MM -> copy(brimWidthMm = baseline.brimWidthMm)
        SettingKey.SKIRT_LOOPS -> copy(skirtLoops = baseline.skirtLoops)
        SettingKey.SKIRT_DISTANCE_MM -> copy(skirtDistanceMm = baseline.skirtDistanceMm)
        else -> this
    }

    private fun resetThermalSetting(key: SettingKey, baseline: SlicerConfig): SlicerConfig = when (key) {
        SettingKey.NOZZLE_IS_HARDENED -> copy(nozzleIsHardened = baseline.nozzleIsHardened)
        SettingKey.NOZZLE_TEMP_FIRST_LAYER_C -> copy(nozzleTempFirstLayerC = baseline.nozzleTempFirstLayerC)
        SettingKey.NOZZLE_TEMP_OTHER_LAYERS_C -> copy(nozzleTempOtherLayersC = baseline.nozzleTempOtherLayersC)
        SettingKey.BED_TEMP_FIRST_LAYER_C -> copy(bedTempFirstLayerC = baseline.bedTempFirstLayerC)
        SettingKey.BED_TEMP_OTHER_LAYERS_C -> copy(bedTempOtherLayersC = baseline.bedTempOtherLayersC)
        SettingKey.CHAMBER_TEMP_C -> copy(chamberTempC = baseline.chamberTempC)
        SettingKey.RETRACTION_LENGTH_MM -> copy(retractionLengthMm = baseline.retractionLengthMm)
        SettingKey.RETRACTION_SPEED_MM_PER_S -> copy(retractionSpeedMmPerS = baseline.retractionSpeedMmPerS)
        SettingKey.Z_HOP_MM -> copy(zHopMm = baseline.zHopMm)
        SettingKey.FAN_MIN_PERCENT -> copy(fanMinPercent = baseline.fanMinPercent)
        SettingKey.FAN_MAX_PERCENT -> copy(fanMaxPercent = baseline.fanMaxPercent)
        SettingKey.BRIDGE_FAN_PERCENT -> copy(bridgeFanPercent = baseline.bridgeFanPercent)
        SettingKey.AUX_FAN_PERCENT -> copy(auxFanPercent = baseline.auxFanPercent)
        SettingKey.EXHAUST_FAN_PERCENT -> copy(exhaustFanPercent = baseline.exhaustFanPercent)
        SettingKey.PRESSURE_ADVANCE_K -> copy(pressureAdvanceK = baseline.pressureAdvanceK)
        else -> this
    }

    private fun resetMultiMaterialSetting(key: SettingKey, baseline: SlicerConfig): SlicerConfig = when (key) {
        SettingKey.PRIME_TOWER_ENABLED -> copy(primeTowerEnabled = baseline.primeTowerEnabled)
        SettingKey.PRIME_TOWER_WIDTH_MM -> copy(primeTowerWidthMm = baseline.primeTowerWidthMm)
        SettingKey.FLUSH_VOLUME_MULTIPLIER -> copy(flushVolumeMultiplier = baseline.flushVolumeMultiplier)
        SettingKey.CUSTOM_START_GCODE -> copy(customStartGcode = baseline.customStartGcode)
        SettingKey.CUSTOM_END_GCODE -> copy(customEndGcode = baseline.customEndGcode)
        SettingKey.LAYER_TEMP_OVERRIDES_C -> copy(layerTempOverridesC = baseline.layerTempOverridesC)
        SettingKey.LAYER_PA_OVERRIDES_K -> copy(layerPaOverridesK = baseline.layerPaOverridesK)
        SettingKey.LAYER_MAX_VOLUMETRIC_OVERRIDES_MM3_PER_S ->
            copy(layerMaxVolumetricOverridesMm3PerS = baseline.layerMaxVolumetricOverridesMm3PerS)
        else -> this
    }

    companion object {
        fun supportedLayerHeightsMm(nozzleDiameterMm: Double): List<Double> {
            val scale = nozzleDiameterMm / REFERENCE_NOZZLE_MM
            return BASE_LAYER_HEIGHTS_04_MM.map { base -> roundHundredths(base * scale) }
        }

        fun fromPresets(
            printer: PrinterPreset = BuiltInPrinters.DEFAULT,
            filament: FilamentPreset = BuiltInFilaments.DEFAULT,
            nozzleDiameterMm: Double = printer.defaultNozzleMm,
            hotendMode: HotendMode = if (printer.isDualNozzle) HotendMode.LEFT else HotendMode.SINGLE,
            plateType: PlateType = PlateType.TEXTURED_PEI,
            strengthPreset: StrengthPreset = StrengthPreset.STANDARD,
            supportMode: SupportMode = SupportMode.OFF,
            adhesionType: AdhesionType = AdhesionType.AUTO,
            layerHeightMm: Double? = null,
            activeAmsSlot1Based: Int = 1,
            amsSlots: List<AmsSlotConfig> = BuiltInFilaments.defaultAmsSlots(primaryFilamentId = filament.id),
        ): SlicerConfig {
            val resolvedNozzle =
                if (nozzleDiameterMm in printer.supportedNozzlesMm) {
                    nozzleDiameterMm
                } else {
                    printer.defaultNozzleMm
                }
            val resolvedHotendMode = if (!printer.isDualNozzle) HotendMode.SINGLE else hotendMode
            val scale = resolvedNozzle / REFERENCE_NOZZLE_MM
            val layerPresets = supportedLayerHeightsMm(resolvedNozzle)
            val defaultStandardLayerHeight = layerPresets[3]
            val resolvedLayerHeight =
                layerHeightMm?.coerceIn(layerPresets.first(), layerPresets.last())
                    ?: if (strengthPreset == StrengthPreset.DRAFT) layerPresets.last() else defaultStandardLayerHeight

            val clampedNozzleFirst = filament.nozzleTempFirstLayerC.coerceIn(0, printer.maxNozzleTempC)
            val clampedNozzleOther = filament.nozzleTempOtherLayersC.coerceIn(0, printer.maxNozzleTempC)
            val clampedBedTemp = filament.bedTempForPlate(plateType).coerceIn(0, printer.maxBedTempC)
            val clampedChamberTemp =
                if (printer.hasActiveChamber) {
                    filament.targetChamberTempC.coerceIn(0, printer.maxChamberTempC)
                } else {
                    0
                }

            return SlicerConfig(
                printerPresetId = printer.id,
                nozzleDiameterMm = resolvedNozzle,
                nozzleIsHardened = printer.defaultHardenedNozzle,
                hotendMode = resolvedHotendMode,
                plateType = plateType,
                activeAmsSlot1Based = activeAmsSlot1Based,
                amsSlots = amsSlots,
                layerHeightMm = resolvedLayerHeight,
                firstLayerHeightMm = roundHundredths(BASE_FIRST_LAYER_HEIGHT_04_MM * scale),
                defaultLineWidthMm = roundHundredths(BASE_OUTER_LINE_WIDTH_04_MM * scale),
                outerWallLineWidthMm = roundHundredths(BASE_OUTER_LINE_WIDTH_04_MM * scale),
                innerWallLineWidthMm = roundHundredths(BASE_INNER_LINE_WIDTH_04_MM * scale),
                topSurfaceLineWidthMm = roundHundredths(BASE_OUTER_LINE_WIDTH_04_MM * scale),
                sparseInfillLineWidthMm = roundHundredths(BASE_INNER_LINE_WIDTH_04_MM * scale),
                strengthPreset = strengthPreset,
                wallLoops = strengthPreset.defaultWallLoops,
                topShellLayers = strengthPreset.defaultTopShellLayers,
                bottomShellLayers = strengthPreset.defaultBottomShellLayers,
                infillDensityPercent = strengthPreset.defaultInfillDensityPercent,
                infillPattern = strengthPreset.defaultInfillPattern,
                maxVolumetricFlowMm3PerS = filament.maxVolumetricFlowMm3PerS,
                supportMode = supportMode,
                supportZDistanceMm = roundHundredths(BASE_SUPPORT_Z_DIST_04_MM * scale),
                adhesionType = adhesionType,
                nozzleTempFirstLayerC = clampedNozzleFirst,
                nozzleTempOtherLayersC = clampedNozzleOther,
                bedTempFirstLayerC = clampedBedTemp,
                bedTempOtherLayersC = clampedBedTemp,
                chamberTempC = clampedChamberTemp,
                retractionLengthMm = filament.retractionLengthMm,
                retractionSpeedMmPerS = filament.retractionSpeedMmPerS,
                zHopMm = filament.zHopMm,
                fanMinPercent = filament.fanMinPercent,
                fanMaxPercent = filament.fanMaxPercent,
                auxFanPercent = filament.auxFanPercent,
                exhaustFanPercent = filament.exhaustFanPercent,
                pressureAdvanceK = filament.pressureAdvanceK,
                primeTowerEnabled = resolvedHotendMode == HotendMode.DUAL || amsSlots.size > 1,
            )
        }

        private fun roundHundredths(value: Double): Double = round(value * HUNDREDTHS_SCALE) / HUNDREDTHS_SCALE

        private fun valuesMatch(a: Any, b: Any): Boolean = if (a is Double && b is Double) {
            abs(a - b) <= DOUBLE_DIFF_EPSILON
        } else {
            a == b
        }
    }
}
