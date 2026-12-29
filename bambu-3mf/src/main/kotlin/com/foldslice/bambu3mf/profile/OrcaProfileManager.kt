package com.foldslice.bambu3mf.profile

import com.foldslice.bambu3mf.packager.XmlSanitizer
import com.foldslice.slicercore.model.AdhesionType
import com.foldslice.slicercore.model.AmsSlotConfig
import com.foldslice.slicercore.model.BuiltInFilaments
import com.foldslice.slicercore.model.BuiltInPrinters
import com.foldslice.slicercore.model.HotendMode
import com.foldslice.slicercore.model.InfillPattern
import com.foldslice.slicercore.model.PlateType
import com.foldslice.slicercore.model.PrinterPreset
import com.foldslice.slicercore.model.SeamPosition
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.SupportMode
import com.foldslice.slicercore.model.WallOrder
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.util.Locale
import kotlin.math.roundToInt

enum class OrcaProfileType {
    MACHINE,
    PROCESS,
    FILAMENT,
    UNKNOWN,
}

sealed class ProfileImportException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause) {
    class InvalidJson(
        message: String,
        cause: Throwable? = null,
    ) : ProfileImportException(message, cause)

    class InheritanceCycle(
        val chain: List<String>,
        message: String = "Profile inheritance cycle detected: ${chain.joinToString(" -> ")}",
    ) : ProfileImportException(message)

    class MaxDepthExceeded(
        val depth: Int,
        val maxDepth: Int = OrcaProfileManager.MAX_INHERITANCE_DEPTH,
        message: String = "Profile inheritance depth ($depth) exceeds maximum allowed depth ($maxDepth).",
    ) : ProfileImportException(message)
}

data class ProfileImportResult(
    val config: SlicerConfig,
    val profileName: String,
    val profileType: OrcaProfileType,
    val resolvedInheritanceChain: List<String>,
    val appliedKeys: Set<String>,
    val unsupportedKeys: Set<String>,
    val warnings: List<String>,
)

/**
 * OrcaSlicer / Bambu Studio `machine`, `process`, and `filament` JSON profile importer & exporter.
 *
 * Supports multi-level `"inherits"` chain resolution with cycle detection and depth capping,
 * flexible value parsing (numeric strings, percent strings, single-element arrays, booleans,
 * numbers), strict per-printer thermal capability clamping, and lossless export/import round-trips.
 */
object OrcaProfileManager {
    const val MAX_INHERITANCE_DEPTH: Int = 16

    private const val MIN_LAYER_HEIGHT_MM: Double = 0.02
    private const val MAX_LAYER_HEIGHT_MM: Double = 1.2
    private const val MAX_PERCENT: Int = 100
    private const val MAX_OVERHANG_DEG: Double = 90.0
    private const val MIN_SPEED_MM_PER_S: Double = 1.0
    private const val MIN_ACCEL_MM_PER_S2: Double = 10.0
    private const val NOZZLE_MATCH_EPSILON: Double = 1e-4

    private val prettyJson: Json =
        Json {
            prettyPrint = true
        }

    private val ENVELOPE_KEYS: Set<String> =
        setOf(
            "name",
            "type",
            "inherits",
            "from",
            "instantiation",
            "version",
            "setting_id",
            "description",
            "compatible_printers",
            "compatible_printers_condition",
            "compatible_prints",
            "compatible_prints_condition",
            "filament_id",
            "print_settings_id",
            "printer_settings_id",
            "filament_settings_id",
        )

    private val MACHINE_HINT_KEYS: Set<String> =
        setOf("printer_model", "printer_model_id", "printable_area", "nozzle_diameter", "curr_bed_type")

    private val PROCESS_HINT_KEYS: Set<String> =
        setOf("layer_height", "initial_layer_print_height", "wall_loops", "sparse_infill_density", "sparse_infill_pattern")

    private val FILAMENT_HINT_KEYS: Set<String> =
        setOf("filament_type", "nozzle_temperature", "nozzle_temperature_initial_layer", "textured_plate_temp", "chamber_temperature")

    private val SUPPORTED_SETTING_KEYS: Set<String> =
        setOf(
            "printer_model",
            "printer_model_id",
            "nozzle_diameter",
            "curr_bed_type",
            "layer_height",
            "initial_layer_print_height",
            "line_width",
            "outer_wall_line_width",
            "inner_wall_line_width",
            "top_surface_line_width",
            "sparse_infill_line_width",
            "seam_position",
            "elefant_foot_compensation",
            "elephant_foot_compensation",
            "wall_loops",
            "top_shell_layers",
            "bottom_shell_layers",
            "sparse_infill_density",
            "sparse_infill_pattern",
            "wall_sequence",
            "outer_wall_speed",
            "inner_wall_speed",
            "sparse_infill_speed",
            "top_surface_speed",
            "support_speed",
            "travel_speed",
            "initial_layer_speed",
            "filament_max_volumetric_speed",
            "default_acceleration",
            "outer_wall_acceleration",
            "enable_support",
            "support_type",
            "support_on_build_plate_only",
            "support_threshold_angle",
            "support_top_z_distance",
            "support_bottom_z_distance",
            "support_object_xy_distance",
            "support_interface_top_layers",
            "brim_type",
            "brim_width",
            "skirt_loops",
            "skirt_distance",
            "nozzle_temperature_initial_layer",
            "nozzle_temperature",
            "textured_plate_temp_initial_layer",
            "hot_plate_temp_initial_layer",
            "eng_plate_temp_initial_layer",
            "textured_plate_temp",
            "hot_plate_temp",
            "eng_plate_temp",
            "chamber_temperature",
            "chamber_temperatures",
            "retraction_length",
            "retraction_speed",
            "z_hop",
            "fan_min_speed",
            "fan_max_speed",
            "additional_cooling_fan_speed",
            "exhaust_fan_speed",
            "pressure_advance",
            "enable_prime_tower",
            "prime_tower_width",
            "flush_multiplier",
            "machine_start_gcode",
            "machine_end_gcode",
            "filament_type",
            "filament_colour",
            "filament_density",
        )

    /**
     * Parses [jsonText], resolves any `"inherits"` parent chain across [library] and built-in
     * canonical Bambu/Orca base profiles, and applies supported settings onto [baseConfig].
     */
    fun importProfileJson(
        jsonText: String,
        baseConfig: SlicerConfig = SlicerConfig.fromPresets(),
        library: Map<String, JsonObject> = emptyMap(),
    ): ProfileImportResult {
        val element =
            try {
                Json.parseToJsonElement(jsonText)
            } catch (e: SerializationException) {
                throw ProfileImportException.InvalidJson("Malformed JSON profile: ${e.message}", e)
            } catch (e: IllegalArgumentException) {
                throw ProfileImportException.InvalidJson("Invalid JSON profile syntax: ${e.message}", e)
            }
        val obj =
            element as? JsonObject
                ?: throw ProfileImportException.InvalidJson("Expected a JSON object at profile root.")
        return importProfile(obj, baseConfig, library)
    }

    /**
     * Resolves inheritance for [profileJson] and applies supported settings onto [baseConfig].
     *
     * `resolvedInheritanceChain` is ordered from imported child profile to oldest resolved ancestor.
     */
    fun importProfile(
        profileJson: JsonObject,
        baseConfig: SlicerConfig = SlicerConfig.fromPresets(),
        library: Map<String, JsonObject> = emptyMap(),
    ): ProfileImportResult {
        val warnings = mutableListOf<String>()
        val profileName = profileJson.readString("name")?.takeIf { it.isNotBlank() } ?: "Imported Profile"
        val (chainNames, ancestorToChildObjects) = resolveInheritance(profileName, profileJson, library, warnings)

        val merged = LinkedHashMap<String, JsonElement>()
        for (layer in ancestorToChildObjects) {
            for ((key, value) in layer) {
                merged[key] = value
            }
        }

        val profileType = detectProfileType(merged)
        val appliedKeys = LinkedHashSet<String>()
        val unsupportedKeys = LinkedHashSet<String>()
        for (key in merged.keys) {
            if (key !in ENVELOPE_KEYS && key !in SUPPORTED_SETTING_KEYS) {
                unsupportedKeys += key
            }
        }

        val updatedConfig = applyMergedSettings(baseConfig, merged, appliedKeys, warnings)
        return ProfileImportResult(
            config = updatedConfig,
            profileName = profileName,
            profileType = profileType,
            resolvedInheritanceChain = chainNames,
            appliedKeys = appliedKeys,
            unsupportedKeys = unsupportedKeys,
            warnings = warnings,
        )
    }

    /**
     * Exports the active process and active-filament parameters of [config] as pretty-printed
     * OrcaSlicer / Bambu Studio JSON that round-trips cleanly back through [importProfileJson].
     */
    fun exportProcessAndFilamentJson(
        config: SlicerConfig,
        profileName: String,
    ): String {
        val printer = config.resolvedPrinter()
        val activeFilament = config.activeFilament()
        val activeSlot = config.amsSlots.firstOrNull { it.slot1Based == config.activeAmsSlot1Based }
        val activeColor = XmlSanitizer.normalizeColorHexRgb(activeSlot?.resolvedColorHex() ?: activeFilament.colorHex)
        val nozzleCount = if (printer.isDualNozzle) 2 else 1
        val nozzleText = XmlSanitizer.formatCompactDecimal(config.nozzleDiameterMm, 2)
        val sanitizedName = XmlSanitizer.stripControlCharacters(profileName).ifBlank { "FoldSlice Profile" }
        val clampedChamber = if (printer.hasActiveChamber) config.chamberTempC.coerceIn(0, printer.maxChamberTempC) else 0
        val skirtLoopsForExport =
            when (config.adhesionType) {
                AdhesionType.NONE -> 0
                AdhesionType.SKIRT -> config.skirtLoops.coerceAtLeast(1)
                AdhesionType.AUTO, AdhesionType.BRIM -> config.skirtLoops.coerceAtLeast(0)
            }

        val entries = LinkedHashMap<String, JsonElement>()
        entries["name"] = JsonPrimitive(sanitizedName)
        entries["type"] = JsonPrimitive("process")
        entries["from"] = JsonPrimitive("User")
        entries["version"] = JsonPrimitive("1.0.0")
        entries["printer_model"] = JsonPrimitive(printer.displayName)
        entries["printer_model_id"] = JsonPrimitive(printer.bambuModelId)
        entries["nozzle_diameter"] = JsonArray(List(nozzleCount) { JsonPrimitive(nozzleText) })
        entries["curr_bed_type"] = JsonPrimitive(config.plateType.displayName)
        putExportQualityAndStrength(entries, config)
        putExportSpeedSupportAdhesion(entries, config, skirtLoopsForExport)
        putExportFilamentSettings(
            entries,
            config,
            activeFilament.materialFamily,
            activeColor,
            activeFilament.densityGPerCm3,
            clampedChamber,
        )
        entries["enable_prime_tower"] = JsonPrimitive(if (config.primeTowerEnabled) "1" else "0")
        entries["prime_tower_width"] = JsonPrimitive(XmlSanitizer.formatCompactDecimal(config.primeTowerWidthMm, 1))
        entries["flush_multiplier"] = JsonPrimitive(XmlSanitizer.formatCompactDecimal(config.flushVolumeMultiplier, 2))
        entries["machine_start_gcode"] = JsonPrimitive(config.customStartGcode)
        entries["machine_end_gcode"] = JsonPrimitive(config.customEndGcode)

        return prettyJson.encodeToString(JsonObject.serializer(), JsonObject(entries))
    }

    private fun putExportQualityAndStrength(
        entries: MutableMap<String, JsonElement>,
        config: SlicerConfig,
    ) {
        entries["layer_height"] = JsonPrimitive(XmlSanitizer.formatDecimal(config.layerHeightMm, 2))
        entries["initial_layer_print_height"] = JsonPrimitive(XmlSanitizer.formatDecimal(config.firstLayerHeightMm, 2))
        entries["line_width"] = JsonPrimitive(XmlSanitizer.formatDecimal(config.defaultLineWidthMm, 2))
        entries["outer_wall_line_width"] = JsonPrimitive(XmlSanitizer.formatDecimal(config.outerWallLineWidthMm, 2))
        entries["inner_wall_line_width"] = JsonPrimitive(XmlSanitizer.formatDecimal(config.innerWallLineWidthMm, 2))
        entries["top_surface_line_width"] = JsonPrimitive(XmlSanitizer.formatDecimal(config.topSurfaceLineWidthMm, 2))
        entries["sparse_infill_line_width"] = JsonPrimitive(XmlSanitizer.formatDecimal(config.sparseInfillLineWidthMm, 2))
        entries["seam_position"] = JsonPrimitive(config.seamPosition.name.lowercase(Locale.US))
        entries["elefant_foot_compensation"] = JsonPrimitive(XmlSanitizer.formatDecimal(config.elephantFootCompMm, 2))
        entries["wall_loops"] = JsonPrimitive(config.wallLoops.toString())
        entries["top_shell_layers"] = JsonPrimitive(config.topShellLayers.toString())
        entries["bottom_shell_layers"] = JsonPrimitive(config.bottomShellLayers.toString())
        entries["sparse_infill_density"] = JsonPrimitive("${config.infillDensityPercent}%")
        entries["sparse_infill_pattern"] = JsonPrimitive(config.infillPattern.name.lowercase(Locale.US))
        entries["wall_sequence"] =
            JsonPrimitive(
                when (config.wallOrder) {
                    WallOrder.INNER_OUTER -> "inner wall/outer wall"
                    WallOrder.OUTER_INNER -> "outer wall/inner wall"
                },
            )
    }

    private fun putExportSpeedSupportAdhesion(
        entries: MutableMap<String, JsonElement>,
        config: SlicerConfig,
        skirtLoopsForExport: Int,
    ) {
        entries["outer_wall_speed"] = JsonPrimitive(XmlSanitizer.formatCompactDecimal(config.outerWallSpeedMmPerS, 1))
        entries["inner_wall_speed"] = JsonPrimitive(XmlSanitizer.formatCompactDecimal(config.innerWallSpeedMmPerS, 1))
        entries["sparse_infill_speed"] = JsonPrimitive(XmlSanitizer.formatCompactDecimal(config.sparseInfillSpeedMmPerS, 1))
        entries["top_surface_speed"] = JsonPrimitive(XmlSanitizer.formatCompactDecimal(config.topSurfaceSpeedMmPerS, 1))
        entries["support_speed"] = JsonPrimitive(XmlSanitizer.formatCompactDecimal(config.supportSpeedMmPerS, 1))
        entries["travel_speed"] = JsonPrimitive(XmlSanitizer.formatCompactDecimal(config.travelSpeedMmPerS, 1))
        entries["initial_layer_speed"] = JsonPrimitive(XmlSanitizer.formatCompactDecimal(config.firstLayerSpeedMmPerS, 1))
        entries["default_acceleration"] = JsonPrimitive(XmlSanitizer.formatCompactDecimal(config.defaultAccelerationMmPerS2, 0))
        entries["outer_wall_acceleration"] = JsonPrimitive(XmlSanitizer.formatCompactDecimal(config.outerWallAccelerationMmPerS2, 0))
        entries["enable_support"] = JsonPrimitive(if (config.supportMode != SupportMode.OFF) "1" else "0")
        entries["support_type"] =
            JsonPrimitive(
                when (config.supportMode) {
                    SupportMode.TREE -> "tree(auto)"
                    SupportMode.NORMAL, SupportMode.OFF -> "normal(auto)"
                },
            )
        entries["support_on_build_plate_only"] = JsonPrimitive(if (config.supportBuildPlateOnly) "1" else "0")
        entries["support_threshold_angle"] = JsonPrimitive(XmlSanitizer.formatCompactDecimal(config.overhangThresholdDeg, 1))
        entries["support_top_z_distance"] = JsonPrimitive(XmlSanitizer.formatDecimal(config.supportZDistanceMm, 2))
        entries["support_bottom_z_distance"] = JsonPrimitive(XmlSanitizer.formatDecimal(config.supportZDistanceMm, 2))
        entries["support_object_xy_distance"] = JsonPrimitive(XmlSanitizer.formatDecimal(config.supportXySeparationMm, 2))
        entries["support_interface_top_layers"] = JsonPrimitive(config.supportInterfaceLayers.toString())
        entries["brim_type"] =
            JsonPrimitive(
                when (config.adhesionType) {
                    AdhesionType.AUTO -> "auto_brim"
                    AdhesionType.NONE, AdhesionType.SKIRT -> "no_brim"
                    AdhesionType.BRIM -> "outer_only"
                },
            )
        entries["brim_width"] = JsonPrimitive(XmlSanitizer.formatCompactDecimal(config.brimWidthMm, 2))
        entries["skirt_loops"] = JsonPrimitive(skirtLoopsForExport.toString())
        entries["skirt_distance"] = JsonPrimitive(XmlSanitizer.formatCompactDecimal(config.skirtDistanceMm, 2))
    }

    private fun putExportFilamentSettings(
        entries: MutableMap<String, JsonElement>,
        config: SlicerConfig,
        materialFamily: String,
        colorHex: String,
        density: Double,
        clampedChamber: Int,
    ) {
        entries["filament_type"] = JsonArray(listOf(JsonPrimitive(materialFamily)))
        entries["filament_colour"] = JsonArray(listOf(JsonPrimitive(colorHex)))
        entries["filament_density"] = JsonArray(listOf(JsonPrimitive(XmlSanitizer.formatDecimal(density, 2))))
        entries["filament_max_volumetric_speed"] =
            JsonArray(listOf(JsonPrimitive(XmlSanitizer.formatCompactDecimal(config.maxVolumetricFlowMm3PerS, 2))))
        entries["nozzle_temperature_initial_layer"] = JsonArray(listOf(JsonPrimitive(config.nozzleTempFirstLayerC.toString())))
        entries["nozzle_temperature"] = JsonArray(listOf(JsonPrimitive(config.nozzleTempOtherLayersC.toString())))
        entries["textured_plate_temp_initial_layer"] = JsonArray(listOf(JsonPrimitive(config.bedTempFirstLayerC.toString())))
        entries["textured_plate_temp"] = JsonArray(listOf(JsonPrimitive(config.bedTempOtherLayersC.toString())))
        entries["chamber_temperature"] = JsonArray(listOf(JsonPrimitive(clampedChamber.toString())))
        entries["retraction_length"] = JsonArray(listOf(JsonPrimitive(XmlSanitizer.formatCompactDecimal(config.retractionLengthMm, 2))))
        entries["retraction_speed"] = JsonArray(listOf(JsonPrimitive(XmlSanitizer.formatCompactDecimal(config.retractionSpeedMmPerS, 1))))
        entries["z_hop"] = JsonArray(listOf(JsonPrimitive(XmlSanitizer.formatCompactDecimal(config.zHopMm, 2))))
        entries["fan_min_speed"] = JsonArray(listOf(JsonPrimitive(config.fanMinPercent.toString())))
        entries["fan_max_speed"] = JsonArray(listOf(JsonPrimitive(config.fanMaxPercent.toString())))
        entries["additional_cooling_fan_speed"] = JsonArray(listOf(JsonPrimitive(config.auxFanPercent.toString())))
        entries["exhaust_fan_speed"] = JsonArray(listOf(JsonPrimitive(config.exhaustFanPercent.toString())))
        entries["pressure_advance"] = JsonArray(listOf(JsonPrimitive(XmlSanitizer.formatCompactDecimal(config.pressureAdvanceK, 4))))
    }

    private fun resolveInheritance(
        rootName: String,
        rootObject: JsonObject,
        library: Map<String, JsonObject>,
        warnings: MutableList<String>,
    ): Pair<List<String>, List<JsonObject>> {
        val lowercaseLibrary = library.entries.associate { (k, v) -> k.trim().lowercase(Locale.US) to v }
        val lowercaseBuiltIns = BuiltInOrcaProfiles.all.entries.associate { (k, v) -> k.trim().lowercase(Locale.US) to v }

        val visiting = LinkedHashSet<String>()
        val chainNames = mutableListOf<String>()
        val childToRootObjects = mutableListOf<JsonObject>()

        var currentName = rootName
        var currentObj = rootObject
        var depth = 0

        var done = false
        while (!done) {
            visiting += currentName
            chainNames += currentName
            childToRootObjects += currentObj

            val parentName = currentObj.readString("inherits")?.trim()?.takeIf { it.isNotEmpty() }
            if (parentName == null) {
                done = true
            } else {
                if (parentName in visiting) {
                    throw ProfileImportException.InheritanceCycle(chainNames + parentName)
                }
                val nextDepth = depth + 1
                if (nextDepth > MAX_INHERITANCE_DEPTH) {
                    throw ProfileImportException.MaxDepthExceeded(depth = nextDepth, maxDepth = MAX_INHERITANCE_DEPTH)
                }

                val parentKeyLower = parentName.lowercase(Locale.US)
                val parentObj =
                    library[parentName]
                        ?: lowercaseLibrary[parentKeyLower]
                        ?: BuiltInOrcaProfiles.all[parentName]
                        ?: lowercaseBuiltIns[parentKeyLower]
                if (parentObj == null) {
                    warnings += "Unresolved parent profile '$parentName'; continuing with available keys."
                    done = true
                } else {
                    currentName = parentName
                    currentObj = parentObj
                    depth = nextDepth
                }
            }
        }

        return chainNames to childToRootObjects.asReversed()
    }

    private fun detectProfileType(merged: Map<String, JsonElement>): OrcaProfileType =
        when (merged["type"]?.asUnwrappedString()?.trim()?.lowercase(Locale.US)) {
            "machine" -> OrcaProfileType.MACHINE
            "process" -> OrcaProfileType.PROCESS
            "filament" -> OrcaProfileType.FILAMENT
            else ->
                when {
                    merged.keys.any { it in MACHINE_HINT_KEYS } -> OrcaProfileType.MACHINE
                    merged.keys.any { it in PROCESS_HINT_KEYS } -> OrcaProfileType.PROCESS
                    merged.keys.any { it in FILAMENT_HINT_KEYS } -> OrcaProfileType.FILAMENT
                    else -> OrcaProfileType.UNKNOWN
                }
        }

    private fun applyMergedSettings(
        baseConfig: SlicerConfig,
        merged: Map<String, JsonElement>,
        appliedKeys: MutableSet<String>,
        warnings: MutableList<String>,
    ): SlicerConfig {
        val state = MutableConfigState(baseConfig)
        applyPrinterAndMachineKeys(state, merged, appliedKeys, warnings)
        applyQualityAndStrengthKeys(state, merged, appliedKeys, warnings)
        applySpeedAndAccelKeys(state, merged, appliedKeys, warnings)
        applySupportAndAdhesionKeys(state, merged, appliedKeys, warnings)
        applyThermalCoolingAndFlowKeys(state, merged, appliedKeys, warnings)
        applyMultiMaterialAndFilamentMetaKeys(state, merged, appliedKeys, warnings)
        return state.toClampedConfig(warnings)
    }

    private fun applyPrinterAndMachineKeys(
        state: MutableConfigState,
        merged: Map<String, JsonElement>,
        appliedKeys: MutableSet<String>,
        warnings: MutableList<String>,
    ) {
        val modelIdRaw = merged["printer_model_id"]?.asUnwrappedString()
        val modelNameRaw = merged["printer_model"]?.asUnwrappedString()
        if (modelIdRaw != null) {
            val matched = resolvePrinterPreset(modelIdRaw)
            if (matched != null) {
                state.printer = matched
                state.printerPresetId = matched.id
                state.hotendMode = if (!matched.isDualNozzle) HotendMode.SINGLE else state.hotendMode
                appliedKeys += "printer_model_id"
            } else {
                warnings += "Unknown printer_model_id '$modelIdRaw'; keeping '${state.printer.displayName}'."
            }
        }
        if (modelNameRaw != null) {
            val matched = resolvePrinterPreset(modelNameRaw)
            if (matched != null) {
                state.printer = matched
                state.printerPresetId = matched.id
                state.hotendMode = if (!matched.isDualNozzle) HotendMode.SINGLE else state.hotendMode
                appliedKeys += "printer_model"
            } else {
                warnings += "Unknown printer_model '$modelNameRaw'; keeping '${state.printer.displayName}'."
            }
        }
        merged.readDouble("nozzle_diameter", warnings)?.let { nozzle ->
            if (state.printer.supportedNozzlesMm.any { kotlin.math.abs(it - nozzle) < NOZZLE_MATCH_EPSILON }) {
                state.nozzleDiameterMm = state.printer.supportedNozzlesMm.minBy { kotlin.math.abs(it - nozzle) }
                appliedKeys += "nozzle_diameter"
            } else {
                state.nozzleDiameterMm = state.printer.defaultNozzleMm
                appliedKeys += "nozzle_diameter"
                warnings +=
                    "Nozzle ${nozzle}mm is not supported by ${state.printer.displayName}; " +
                    "using ${state.printer.defaultNozzleMm}mm."
            }
        }
        merged["curr_bed_type"]?.asUnwrappedString()?.let { bedTypeRaw ->
            val mapped = parsePlateType(bedTypeRaw)
            if (mapped != null) {
                state.plateType = mapped
                appliedKeys += "curr_bed_type"
            } else {
                warnings += "Unrecognized curr_bed_type '$bedTypeRaw'; keeping '${state.plateType.displayName}'."
            }
        }
    }

    private fun applyQualityAndStrengthKeys(
        state: MutableConfigState,
        merged: Map<String, JsonElement>,
        appliedKeys: MutableSet<String>,
        warnings: MutableList<String>,
    ) {
        merged.applyDouble("layer_height", appliedKeys, warnings) {
            state.layerHeightMm = it.coerceIn(MIN_LAYER_HEIGHT_MM, MAX_LAYER_HEIGHT_MM)
        }
        merged.applyDouble("initial_layer_print_height", appliedKeys, warnings) {
            state.firstLayerHeightMm = it.coerceIn(MIN_LAYER_HEIGHT_MM, MAX_LAYER_HEIGHT_MM)
        }
        merged.applyDouble("line_width", appliedKeys, warnings) { state.defaultLineWidthMm = it.coerceAtLeast(MIN_LAYER_HEIGHT_MM) }
        merged.applyDouble("outer_wall_line_width", appliedKeys, warnings) {
            state.outerWallLineWidthMm = it.coerceAtLeast(MIN_LAYER_HEIGHT_MM)
        }
        merged.applyDouble("inner_wall_line_width", appliedKeys, warnings) {
            state.innerWallLineWidthMm = it.coerceAtLeast(MIN_LAYER_HEIGHT_MM)
        }
        merged.applyDouble("top_surface_line_width", appliedKeys, warnings) {
            state.topSurfaceLineWidthMm = it.coerceAtLeast(MIN_LAYER_HEIGHT_MM)
        }
        merged.applyDouble("sparse_infill_line_width", appliedKeys, warnings) {
            state.sparseInfillLineWidthMm = it.coerceAtLeast(MIN_LAYER_HEIGHT_MM)
        }
        merged["seam_position"]?.asUnwrappedString()?.let { raw ->
            val seam = SeamPosition.entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
            if (seam != null) {
                state.seamPosition = seam
                appliedKeys += "seam_position"
            } else {
                warnings += "Unsupported seam_position '$raw'; keeping '${state.seamPosition.name}'."
            }
        }
        val elephantKey =
            when {
                "elefant_foot_compensation" in merged -> "elefant_foot_compensation"
                "elephant_foot_compensation" in merged -> "elephant_foot_compensation"
                else -> null
            }
        if (elephantKey != null) {
            merged.applyDouble(elephantKey, appliedKeys, warnings) { state.elephantFootCompMm = it.coerceAtLeast(0.0) }
        }
        if ("elefant_foot_compensation" in merged && "elephant_foot_compensation" in merged) {
            merged.applyDouble("elephant_foot_compensation", appliedKeys, warnings) { state.elephantFootCompMm = it.coerceAtLeast(0.0) }
        }
        merged.applyInt("wall_loops", appliedKeys, warnings) { state.wallLoops = it.coerceAtLeast(1) }
        merged.applyInt("top_shell_layers", appliedKeys, warnings) { state.topShellLayers = it.coerceAtLeast(0) }
        merged.applyInt("bottom_shell_layers", appliedKeys, warnings) { state.bottomShellLayers = it.coerceAtLeast(0) }
        merged.readDouble("sparse_infill_density", warnings)?.let { density ->
            state.infillDensityPercent = density.roundToInt().coerceIn(0, MAX_PERCENT)
            appliedKeys += "sparse_infill_density"
        }
        merged["sparse_infill_pattern"]?.asUnwrappedString()?.let { raw ->
            val pattern = parseInfillPattern(raw)
            if (pattern != null) {
                state.infillPattern = pattern
                appliedKeys += "sparse_infill_pattern"
            } else {
                warnings += "Unsupported sparse_infill_pattern '$raw'; keeping '${state.infillPattern.name}'."
            }
        }
        merged["wall_sequence"]?.asUnwrappedString()?.let { raw ->
            val order = parseWallOrder(raw)
            if (order != null) {
                state.wallOrder = order
                appliedKeys += "wall_sequence"
            } else {
                warnings += "Unsupported wall_sequence '$raw'; keeping '${state.wallOrder.name}'."
            }
        }
    }

    private fun applySpeedAndAccelKeys(
        state: MutableConfigState,
        merged: Map<String, JsonElement>,
        appliedKeys: MutableSet<String>,
        warnings: MutableList<String>,
    ) {
        merged.applyDouble("outer_wall_speed", appliedKeys, warnings) { state.outerWallSpeedMmPerS = it.coerceAtLeast(MIN_SPEED_MM_PER_S) }
        merged.applyDouble("inner_wall_speed", appliedKeys, warnings) { state.innerWallSpeedMmPerS = it.coerceAtLeast(MIN_SPEED_MM_PER_S) }
        merged.applyDouble("sparse_infill_speed", appliedKeys, warnings) {
            state.sparseInfillSpeedMmPerS = it.coerceAtLeast(MIN_SPEED_MM_PER_S)
        }
        merged.applyDouble(
            "top_surface_speed",
            appliedKeys,
            warnings,
        ) { state.topSurfaceSpeedMmPerS = it.coerceAtLeast(MIN_SPEED_MM_PER_S) }
        merged.applyDouble("support_speed", appliedKeys, warnings) { state.supportSpeedMmPerS = it.coerceAtLeast(MIN_SPEED_MM_PER_S) }
        merged.applyDouble("travel_speed", appliedKeys, warnings) { state.travelSpeedMmPerS = it.coerceAtLeast(MIN_SPEED_MM_PER_S) }
        merged.applyDouble("initial_layer_speed", appliedKeys, warnings) {
            state.firstLayerSpeedMmPerS = it.coerceAtLeast(MIN_SPEED_MM_PER_S)
        }
        merged.applyDouble("filament_max_volumetric_speed", appliedKeys, warnings) {
            state.maxVolumetricFlowMm3PerS = it.coerceAtLeast(0.5)
        }
        merged.applyDouble("default_acceleration", appliedKeys, warnings) {
            state.defaultAccelerationMmPerS2 = it.coerceAtLeast(MIN_ACCEL_MM_PER_S2)
        }
        merged.applyDouble("outer_wall_acceleration", appliedKeys, warnings) {
            state.outerWallAccelerationMmPerS2 = it.coerceAtLeast(MIN_ACCEL_MM_PER_S2)
        }
    }

    private fun applySupportAndAdhesionKeys(
        state: MutableConfigState,
        merged: Map<String, JsonElement>,
        appliedKeys: MutableSet<String>,
        warnings: MutableList<String>,
    ) {
        val enableSupport = merged.readBoolean("enable_support", warnings)
        if (enableSupport != null) {
            appliedKeys += "enable_support"
        }
        val supportTypeRaw = merged["support_type"]?.asUnwrappedString()
        val parsedSupportType =
            supportTypeRaw?.let { raw ->
                val normalized = raw.trim().lowercase(Locale.US)
                when {
                    normalized.contains("tree") -> SupportMode.TREE
                    normalized.contains("normal") -> SupportMode.NORMAL
                    normalized == "none" || normalized == "off" -> SupportMode.OFF
                    else -> {
                        warnings += "Unsupported support_type '$raw'; keeping current support mode."
                        null
                    }
                }
            }
        if (parsedSupportType != null) {
            appliedKeys += "support_type"
        }
        state.supportMode = resolveSupportMode(state.supportMode, enableSupport, parsedSupportType)

        merged.readBoolean("support_on_build_plate_only", warnings)?.let {
            state.supportBuildPlateOnly = it
            appliedKeys += "support_on_build_plate_only"
        }
        merged.applyDouble("support_threshold_angle", appliedKeys, warnings) {
            state.overhangThresholdDeg = it.coerceIn(0.0, MAX_OVERHANG_DEG)
        }
        if ("support_bottom_z_distance" in merged) {
            merged.applyDouble("support_bottom_z_distance", appliedKeys, warnings) { state.supportZDistanceMm = it.coerceAtLeast(0.0) }
        }
        if ("support_top_z_distance" in merged) {
            merged.applyDouble("support_top_z_distance", appliedKeys, warnings) { state.supportZDistanceMm = it.coerceAtLeast(0.0) }
        }
        merged.applyDouble("support_object_xy_distance", appliedKeys, warnings) { state.supportXySeparationMm = it.coerceAtLeast(0.0) }
        merged.applyInt("support_interface_top_layers", appliedKeys, warnings) { state.supportInterfaceLayers = it.coerceAtLeast(0) }

        merged.applyInt("skirt_loops", appliedKeys, warnings) { state.skirtLoops = it.coerceAtLeast(0) }
        merged.applyDouble("skirt_distance", appliedKeys, warnings) { state.skirtDistanceMm = it.coerceAtLeast(0.0) }
        merged.applyDouble("brim_width", appliedKeys, warnings) { state.brimWidthMm = it.coerceAtLeast(0.0) }
        merged["brim_type"]?.asUnwrappedString()?.let { raw ->
            val adhesion = parseAdhesionType(raw, state.skirtLoops)
            if (adhesion != null) {
                state.adhesionType = adhesion
                appliedKeys += "brim_type"
            } else {
                warnings += "Unsupported brim_type '$raw'; keeping '${state.adhesionType.name}'."
            }
        }
    }

    private fun applyThermalCoolingAndFlowKeys(
        state: MutableConfigState,
        merged: Map<String, JsonElement>,
        appliedKeys: MutableSet<String>,
        warnings: MutableList<String>,
    ) {
        merged.applyInt("nozzle_temperature_initial_layer", appliedKeys, warnings) { state.nozzleTempFirstLayerC = it }
        merged.applyInt("nozzle_temperature", appliedKeys, warnings) { state.nozzleTempOtherLayersC = it }

        applyFirstPresentInt(
            merged,
            listOf("textured_plate_temp_initial_layer", "hot_plate_temp_initial_layer", "eng_plate_temp_initial_layer"),
            appliedKeys,
            warnings,
        ) { state.bedTempFirstLayerC = it }
        applyFirstPresentInt(
            merged,
            listOf("textured_plate_temp", "hot_plate_temp", "eng_plate_temp"),
            appliedKeys,
            warnings,
        ) { state.bedTempOtherLayersC = it }
        applyFirstPresentInt(
            merged,
            listOf("chamber_temperature", "chamber_temperatures"),
            appliedKeys,
            warnings,
        ) { state.chamberTempC = it }

        merged.applyDouble("retraction_length", appliedKeys, warnings) { state.retractionLengthMm = it.coerceAtLeast(0.0) }
        merged.applyDouble("retraction_speed", appliedKeys, warnings) { state.retractionSpeedMmPerS = it.coerceAtLeast(MIN_SPEED_MM_PER_S) }
        merged.applyDouble("z_hop", appliedKeys, warnings) { state.zHopMm = it.coerceAtLeast(0.0) }
        merged.applyInt("fan_min_speed", appliedKeys, warnings) { state.fanMinPercent = it.coerceIn(0, MAX_PERCENT) }
        merged.applyInt("fan_max_speed", appliedKeys, warnings) { state.fanMaxPercent = it.coerceIn(0, MAX_PERCENT) }
        merged.applyInt("additional_cooling_fan_speed", appliedKeys, warnings) { state.auxFanPercent = it.coerceIn(0, MAX_PERCENT) }
        merged.applyInt("exhaust_fan_speed", appliedKeys, warnings) { state.exhaustFanPercent = it.coerceIn(0, MAX_PERCENT) }
        merged.applyDouble("pressure_advance", appliedKeys, warnings) { state.pressureAdvanceK = it.coerceAtLeast(0.0) }
    }

    private fun applyMultiMaterialAndFilamentMetaKeys(
        state: MutableConfigState,
        merged: Map<String, JsonElement>,
        appliedKeys: MutableSet<String>,
        warnings: MutableList<String>,
    ) {
        merged.readBoolean("enable_prime_tower", warnings)?.let {
            state.primeTowerEnabled = it
            appliedKeys += "enable_prime_tower"
        }
        merged.applyDouble("prime_tower_width", appliedKeys, warnings) { state.primeTowerWidthMm = it.coerceAtLeast(1.0) }
        merged.applyDouble("flush_multiplier", appliedKeys, warnings) { state.flushVolumeMultiplier = it.coerceAtLeast(0.0) }
        merged["machine_start_gcode"]?.asUnwrappedString()?.let {
            state.customStartGcode = it
            appliedKeys += "machine_start_gcode"
        }
        merged["machine_end_gcode"]?.asUnwrappedString()?.let {
            state.customEndGcode = it
            appliedKeys += "machine_end_gcode"
        }
        merged["filament_type"]?.asUnwrappedString()?.let { rawType ->
            val matched = BuiltInFilaments.ALL.firstOrNull { it.materialFamily.equals(rawType.trim(), ignoreCase = true) }
            if (matched != null) {
                state.updateActiveSlot { it.copy(filamentPresetId = matched.id) }
            }
            appliedKeys += "filament_type"
        }
        merged["filament_colour"]?.asUnwrappedString()?.let { rawColor ->
            val normalized = XmlSanitizer.normalizeColorHexRgb(rawColor, fallback = "")
            if (normalized.isNotEmpty()) {
                state.updateActiveSlot { it.copy(customColorHex = normalized) }
                appliedKeys += "filament_colour"
            } else {
                warnings += "Invalid filament_colour '$rawColor'; keeping existing color."
            }
        }
        merged.readDouble("filament_density", warnings)?.let {
            if (it > 0.0) {
                appliedKeys += "filament_density"
            }
        }
    }

    private fun applyFirstPresentInt(
        merged: Map<String, JsonElement>,
        keys: List<String>,
        appliedKeys: MutableSet<String>,
        warnings: MutableList<String>,
        onValue: (Int) -> Unit,
    ) {
        for (key in keys) {
            if (key in merged) {
                merged.applyInt(key, appliedKeys, warnings, onValue)
                return
            }
        }
    }

    private fun resolveSupportMode(
        current: SupportMode,
        enableSupport: Boolean?,
        parsedSupportType: SupportMode?,
    ): SupportMode =
        when (enableSupport) {
            false -> SupportMode.OFF
            true -> parsedSupportType?.takeIf { it != SupportMode.OFF } ?: current.takeIf { it != SupportMode.OFF } ?: SupportMode.NORMAL
            null -> parsedSupportType ?: current
        }

    private fun resolvePrinterPreset(identifier: String): PrinterPreset? {
        val trimmed = identifier.trim()
        BuiltInPrinters.byId(trimmed)?.let { return it }
        BuiltInPrinters.byBambuModelId(trimmed)?.let { return it }
        BuiltInPrinters.ALL.firstOrNull { it.displayName.equals(trimmed, ignoreCase = true) }?.let { return it }
        val upper = trimmed.uppercase(Locale.US)
        return when {
            upper.contains("H2C") -> BuiltInPrinters.H2C
            upper.contains("H2D") -> BuiltInPrinters.H2D
            upper.contains("H2S") -> BuiltInPrinters.H2S
            upper.contains("X1C") || upper.contains("X1 CARBON") -> BuiltInPrinters.X1C
            upper.contains("P1S") -> BuiltInPrinters.P1S
            upper.contains("P1P") -> BuiltInPrinters.P1P
            upper.contains("A1 MINI") || upper.contains("A1M") -> BuiltInPrinters.A1_MINI
            upper.contains("A1") -> BuiltInPrinters.A1
            else -> null
        }
    }

    private fun parsePlateType(raw: String): PlateType? {
        val lower = raw.trim().lowercase(Locale.US)
        return when {
            lower.contains("textured") -> PlateType.TEXTURED_PEI
            lower.contains("smooth") || lower.contains("hot plate") || lower.contains("high temp") -> PlateType.SMOOTH_PEI
            lower.contains("engineering") || lower.contains("cool plate") -> PlateType.ENGINEERING_PLATE
            else -> null
        }
    }

    private fun parseInfillPattern(raw: String): InfillPattern? =
        when (raw.trim().lowercase(Locale.US)) {
            "gyroid" -> InfillPattern.GYROID
            "grid" -> InfillPattern.GRID
            "cubic", "adaptivecubic" -> InfillPattern.CUBIC
            "rectilinear", "alignedrectilinear", "line", "monotonic" -> InfillPattern.RECTILINEAR
            else -> null
        }

    private fun parseWallOrder(raw: String): WallOrder? {
        val normalized = raw.trim().lowercase(Locale.US)
        return when {
            normalized.startsWith("outer") -> WallOrder.OUTER_INNER
            normalized.startsWith("inner") -> WallOrder.INNER_OUTER
            else -> null
        }
    }

    private fun parseAdhesionType(
        raw: String,
        skirtLoops: Int,
    ): AdhesionType? =
        when (raw.trim().lowercase(Locale.US)) {
            "auto_brim", "auto" -> AdhesionType.AUTO
            "no_brim", "none" -> if (skirtLoops > 0) AdhesionType.SKIRT else AdhesionType.NONE
            "skirt" -> AdhesionType.SKIRT
            "outer_only", "inner_only", "outer_and_inner", "brim" -> AdhesionType.BRIM
            else -> null
        }

    private fun Map<String, JsonElement>.applyDouble(
        key: String,
        appliedKeys: MutableSet<String>,
        warnings: MutableList<String>,
        onValue: (Double) -> Unit,
    ) {
        readDouble(key, warnings)?.let { value ->
            onValue(value)
            appliedKeys += key
        }
    }

    private fun Map<String, JsonElement>.applyInt(
        key: String,
        appliedKeys: MutableSet<String>,
        warnings: MutableList<String>,
        onValue: (Int) -> Unit,
    ) {
        readDouble(key, warnings)?.let { value ->
            onValue(value.roundToInt())
            appliedKeys += key
        }
    }

    private fun Map<String, JsonElement>.readDouble(
        key: String,
        warnings: MutableList<String>,
    ): Double? {
        val element = this[key] ?: return null
        val text =
            element
                .asUnwrappedString()
                ?.trim()
                ?.removeSuffix("%")
                ?.trim()
        if (text.isNullOrEmpty()) {
            warnings += "Could not parse numeric value for '$key'; ignoring."
            return null
        }
        val parsed = text.toDoubleOrNull()
        if (parsed == null || !parsed.isFinite()) {
            warnings += "Invalid numeric value '$text' for '$key'; ignoring."
            return null
        }
        return parsed
    }

    private fun Map<String, JsonElement>.readBoolean(
        key: String,
        warnings: MutableList<String>,
    ): Boolean? {
        val element = this[key] ?: return null
        val unwrapped = element.unwrapSingleElement()
        val prim = unwrapped as? JsonPrimitive
        if (prim != null) {
            prim.booleanOrNull?.let { return it }
            val text = prim.content.trim().lowercase(Locale.US)
            return when (text) {
                "1", "true", "yes" -> true
                "0", "false", "no" -> false
                else -> {
                    warnings += "Invalid boolean value '${prim.content}' for '$key'; ignoring."
                    null
                }
            }
        }
        warnings += "Could not parse boolean value for '$key'; ignoring."
        return null
    }

    private fun JsonObject.readString(key: String): String? = this[key]?.asUnwrappedString()

    private fun JsonElement.unwrapSingleElement(): JsonElement =
        if (this is JsonArray && this.isNotEmpty()) {
            this[0]
        } else {
            this
        }

    private fun JsonElement.asUnwrappedString(): String? {
        val unwrapped = unwrapSingleElement()
        if (unwrapped is JsonNull) {
            return null
        }
        return (unwrapped as? JsonPrimitive)?.content
    }

    private class MutableConfigState(
        base: SlicerConfig,
    ) {
        var printer: PrinterPreset = base.resolvedPrinter()
        var printerPresetId: String = base.printerPresetId
        var nozzleDiameterMm: Double = base.nozzleDiameterMm
        var hotendMode: HotendMode = base.hotendMode
        var plateType: PlateType = base.plateType
        var activeAmsSlot1Based: Int = base.activeAmsSlot1Based
        var amsSlots: MutableList<AmsSlotConfig> = base.amsSlots.toMutableList()
        var layerHeightMm: Double = base.layerHeightMm
        var firstLayerHeightMm: Double = base.firstLayerHeightMm
        var defaultLineWidthMm: Double = base.defaultLineWidthMm
        var outerWallLineWidthMm: Double = base.outerWallLineWidthMm
        var innerWallLineWidthMm: Double = base.innerWallLineWidthMm
        var topSurfaceLineWidthMm: Double = base.topSurfaceLineWidthMm
        var sparseInfillLineWidthMm: Double = base.sparseInfillLineWidthMm
        var seamPosition: SeamPosition = base.seamPosition
        var elephantFootCompMm: Double = base.elephantFootCompMm
        var strengthPreset = base.strengthPreset
        var wallLoops: Int = base.wallLoops
        var topShellLayers: Int = base.topShellLayers
        var bottomShellLayers: Int = base.bottomShellLayers
        var infillDensityPercent: Int = base.infillDensityPercent
        var infillPattern: InfillPattern = base.infillPattern
        var wallOrder: WallOrder = base.wallOrder
        var outerWallSpeedMmPerS: Double = base.outerWallSpeedMmPerS
        var innerWallSpeedMmPerS: Double = base.innerWallSpeedMmPerS
        var sparseInfillSpeedMmPerS: Double = base.sparseInfillSpeedMmPerS
        var topSurfaceSpeedMmPerS: Double = base.topSurfaceSpeedMmPerS
        var supportSpeedMmPerS: Double = base.supportSpeedMmPerS
        var travelSpeedMmPerS: Double = base.travelSpeedMmPerS
        var firstLayerSpeedMmPerS: Double = base.firstLayerSpeedMmPerS
        var maxVolumetricFlowMm3PerS: Double = base.maxVolumetricFlowMm3PerS
        var defaultAccelerationMmPerS2: Double = base.defaultAccelerationMmPerS2
        var outerWallAccelerationMmPerS2: Double = base.outerWallAccelerationMmPerS2
        var supportMode: SupportMode = base.supportMode
        var supportBuildPlateOnly: Boolean = base.supportBuildPlateOnly
        var overhangThresholdDeg: Double = base.overhangThresholdDeg
        var supportZDistanceMm: Double = base.supportZDistanceMm
        var supportXySeparationMm: Double = base.supportXySeparationMm
        var supportInterfaceLayers: Int = base.supportInterfaceLayers
        var adhesionType: AdhesionType = base.adhesionType
        var brimWidthMm: Double = base.brimWidthMm
        var skirtLoops: Int = base.skirtLoops
        var skirtDistanceMm: Double = base.skirtDistanceMm
        var nozzleTempFirstLayerC: Int = base.nozzleTempFirstLayerC
        var nozzleTempOtherLayersC: Int = base.nozzleTempOtherLayersC
        var bedTempFirstLayerC: Int = base.bedTempFirstLayerC
        var bedTempOtherLayersC: Int = base.bedTempOtherLayersC
        var chamberTempC: Int = base.chamberTempC
        var retractionLengthMm: Double = base.retractionLengthMm
        var retractionSpeedMmPerS: Double = base.retractionSpeedMmPerS
        var zHopMm: Double = base.zHopMm
        var fanMinPercent: Int = base.fanMinPercent
        var fanMaxPercent: Int = base.fanMaxPercent
        var auxFanPercent: Int = base.auxFanPercent
        var exhaustFanPercent: Int = base.exhaustFanPercent
        var pressureAdvanceK: Double = base.pressureAdvanceK
        var primeTowerEnabled: Boolean = base.primeTowerEnabled
        var primeTowerWidthMm: Double = base.primeTowerWidthMm
        var flushVolumeMultiplier: Double = base.flushVolumeMultiplier
        var customStartGcode: String = base.customStartGcode
        var customEndGcode: String = base.customEndGcode

        fun updateActiveSlot(transform: (AmsSlotConfig) -> AmsSlotConfig) {
            val idx = amsSlots.indexOfFirst { it.slot1Based == activeAmsSlot1Based }
            if (idx >= 0) {
                amsSlots[idx] = transform(amsSlots[idx])
            } else if (amsSlots.isNotEmpty()) {
                amsSlots[0] = transform(amsSlots[0])
            }
        }

        fun toClampedConfig(warnings: MutableList<String>): SlicerConfig {
            val clampedNozzleFirst = clampTemp(nozzleTempFirstLayerC, printer.maxNozzleTempC, "nozzle_temperature_initial_layer", warnings)
            val clampedNozzleOther = clampTemp(nozzleTempOtherLayersC, printer.maxNozzleTempC, "nozzle_temperature", warnings)
            val clampedBedFirst = clampTemp(bedTempFirstLayerC, printer.maxBedTempC, "bed_temp_initial_layer", warnings)
            val clampedBedOther = clampTemp(bedTempOtherLayersC, printer.maxBedTempC, "bed_temp", warnings)
            val clampedChamber =
                if (!printer.hasActiveChamber) {
                    if (chamberTempC > 0) {
                        warnings +=
                            "Active chamber temperature ${chamberTempC}C clamped to 0C: " +
                            "${printer.displayName} has no active chamber heater."
                    }
                    0
                } else {
                    clampTemp(chamberTempC, printer.maxChamberTempC, "chamber_temperature", warnings)
                }

            val resolvedFanMax = maxOf(fanMinPercent, fanMaxPercent)
            val resolvedFanMin = minOf(fanMinPercent, fanMaxPercent)

            return SlicerConfig(
                printerPresetId = printerPresetId,
                nozzleDiameterMm = nozzleDiameterMm,
                hotendMode = if (!printer.isDualNozzle) HotendMode.SINGLE else hotendMode,
                plateType = plateType,
                activeAmsSlot1Based = activeAmsSlot1Based,
                amsSlots = amsSlots.toList(),
                layerHeightMm = layerHeightMm,
                firstLayerHeightMm = firstLayerHeightMm,
                defaultLineWidthMm = defaultLineWidthMm,
                outerWallLineWidthMm = outerWallLineWidthMm,
                innerWallLineWidthMm = innerWallLineWidthMm,
                topSurfaceLineWidthMm = topSurfaceLineWidthMm,
                sparseInfillLineWidthMm = sparseInfillLineWidthMm,
                seamPosition = seamPosition,
                elephantFootCompMm = elephantFootCompMm,
                strengthPreset = strengthPreset,
                wallLoops = wallLoops,
                topShellLayers = topShellLayers,
                bottomShellLayers = bottomShellLayers,
                infillDensityPercent = infillDensityPercent,
                infillPattern = infillPattern,
                wallOrder = wallOrder,
                outerWallSpeedMmPerS = outerWallSpeedMmPerS,
                innerWallSpeedMmPerS = innerWallSpeedMmPerS,
                sparseInfillSpeedMmPerS = sparseInfillSpeedMmPerS,
                topSurfaceSpeedMmPerS = topSurfaceSpeedMmPerS,
                supportSpeedMmPerS = supportSpeedMmPerS,
                travelSpeedMmPerS = travelSpeedMmPerS,
                firstLayerSpeedMmPerS = firstLayerSpeedMmPerS,
                maxVolumetricFlowMm3PerS = maxVolumetricFlowMm3PerS,
                defaultAccelerationMmPerS2 = defaultAccelerationMmPerS2,
                outerWallAccelerationMmPerS2 = outerWallAccelerationMmPerS2,
                supportMode = supportMode,
                supportBuildPlateOnly = supportBuildPlateOnly,
                overhangThresholdDeg = overhangThresholdDeg,
                supportZDistanceMm = supportZDistanceMm,
                supportXySeparationMm = supportXySeparationMm,
                supportInterfaceLayers = supportInterfaceLayers,
                adhesionType = adhesionType,
                brimWidthMm = brimWidthMm,
                skirtLoops = skirtLoops,
                skirtDistanceMm = skirtDistanceMm,
                nozzleTempFirstLayerC = clampedNozzleFirst,
                nozzleTempOtherLayersC = clampedNozzleOther,
                bedTempFirstLayerC = clampedBedFirst,
                bedTempOtherLayersC = clampedBedOther,
                chamberTempC = clampedChamber,
                retractionLengthMm = retractionLengthMm,
                retractionSpeedMmPerS = retractionSpeedMmPerS,
                zHopMm = zHopMm,
                fanMinPercent = resolvedFanMin,
                fanMaxPercent = resolvedFanMax,
                auxFanPercent = auxFanPercent,
                exhaustFanPercent = exhaustFanPercent,
                pressureAdvanceK = pressureAdvanceK,
                primeTowerEnabled = primeTowerEnabled,
                primeTowerWidthMm = primeTowerWidthMm,
                flushVolumeMultiplier = flushVolumeMultiplier,
                customStartGcode = customStartGcode,
                customEndGcode = customEndGcode,
            )
        }

        private fun clampTemp(
            value: Int,
            maxAllowed: Int,
            label: String,
            warnings: MutableList<String>,
        ): Int {
            val clamped = value.coerceIn(0, maxAllowed)
            if (clamped != value) {
                warnings += "$label ${value}C clamped to ${clamped}C for ${printer.displayName}."
            }
            return clamped
        }
    }
}
