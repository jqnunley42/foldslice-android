package com.foldslice.bambu3mf.profile

import com.foldslice.bambu3mf.packager.XmlSanitizer
import com.foldslice.slicercore.model.BuiltInFilaments
import com.foldslice.slicercore.model.BuiltInPrinters
import com.foldslice.slicercore.model.FilamentPreset
import com.foldslice.slicercore.model.PlateType
import com.foldslice.slicercore.model.PrinterPreset
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Locale

/**
 * Canonical built-in Bambu Studio / OrcaSlicer base profiles used as fallback parents
 * when resolving `"inherits"` chains on imported machine, process, and filament JSON files.
 */
internal object BuiltInOrcaProfiles {
    private val STANDARD_LAYER_PROFILES: List<Pair<Double, String>> =
        listOf(
            0.08 to "Extra Fine",
            0.12 to "Fine",
            0.16 to "Optimal",
            0.20 to "Standard",
            0.28 to "Extra Draft",
        )

    private val PRINTER_TAGS: List<Pair<PrinterPreset, String>> =
        listOf(
            BuiltInPrinters.H2C to "BBL H2C",
            BuiltInPrinters.H2D to "BBL H2D",
            BuiltInPrinters.H2S to "BBL H2S",
            BuiltInPrinters.X1C to "BBL X1C",
            BuiltInPrinters.P1S to "BBL P1S",
            BuiltInPrinters.P1P to "BBL P1P",
            BuiltInPrinters.A1 to "BBL A1",
            BuiltInPrinters.A1_MINI to "BBL A1M",
        )

    val all: Map<String, JsonObject> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val map = LinkedHashMap<String, JsonObject>()
        putCommonProfiles(map)
        putMachineProfiles(map)
        putProcessProfiles(map)
        putFilamentProfiles(map)
        map
    }

    private fun putCommonProfiles(target: MutableMap<String, JsonObject>) {
        val machineCommon =
            profileOf(
                "name" to JsonPrimitive("fdm_machine_common"),
                "type" to JsonPrimitive("machine"),
                "nozzle_diameter" to JsonArray(listOf(JsonPrimitive("0.4"))),
                "curr_bed_type" to JsonPrimitive("Textured PEI Plate"),
            )
        target["fdm_machine_common"] = machineCommon
        target["fdm_bbl_3dp_001_common"] =
            profileOf(
                "name" to JsonPrimitive("fdm_bbl_3dp_001_common"),
                "type" to JsonPrimitive("machine"),
                "inherits" to JsonPrimitive("fdm_machine_common"),
                "nozzle_diameter" to JsonArray(listOf(JsonPrimitive("0.4"))),
                "curr_bed_type" to JsonPrimitive("Textured PEI Plate"),
            )

        target["fdm_process_common"] =
            profileOf(
                "name" to JsonPrimitive("fdm_process_common"),
                "type" to JsonPrimitive("process"),
                "layer_height" to JsonPrimitive("0.20"),
                "initial_layer_print_height" to JsonPrimitive("0.20"),
                "line_width" to JsonPrimitive("0.42"),
                "outer_wall_line_width" to JsonPrimitive("0.42"),
                "inner_wall_line_width" to JsonPrimitive("0.45"),
                "top_surface_line_width" to JsonPrimitive("0.42"),
                "sparse_infill_line_width" to JsonPrimitive("0.45"),
                "seam_position" to JsonPrimitive("aligned"),
                "seam_slope_type" to JsonPrimitive("none"),
                "wall_generator" to JsonPrimitive("arachne"),
                "enable_gap_fill" to JsonPrimitive("1"),
                "bridge_flow" to JsonPrimitive("0.95"),
                "bridge_speed" to JsonPrimitive("50"),
                "enable_overhang_speed" to JsonPrimitive("1"),
                "slow_down_for_curled_perimeters" to JsonPrimitive("1"),
                "elefant_foot_compensation" to JsonPrimitive("0.15"),
                "wall_loops" to JsonPrimitive("2"),
                "top_shell_layers" to JsonPrimitive("5"),
                "bottom_shell_layers" to JsonPrimitive("4"),
                "sparse_infill_density" to JsonPrimitive("15%"),
                "sparse_infill_pattern" to JsonPrimitive("gyroid"),
                "wall_sequence" to JsonPrimitive("inner wall/outer wall"),
                "outer_wall_speed" to JsonPrimitive("200"),
                "inner_wall_speed" to JsonPrimitive("300"),
                "sparse_infill_speed" to JsonPrimitive("270"),
                "top_surface_speed" to JsonPrimitive("200"),
                "support_speed" to JsonPrimitive("150"),
                "travel_speed" to JsonPrimitive("500"),
                "initial_layer_speed" to JsonPrimitive("50"),
                "default_acceleration" to JsonPrimitive("10000"),
                "outer_wall_acceleration" to JsonPrimitive("5000"),
                "enable_support" to JsonPrimitive("0"),
                "support_type" to JsonPrimitive("normal(auto)"),
                "support_threshold_angle" to JsonPrimitive("45"),
                "support_top_z_distance" to JsonPrimitive("0.20"),
                "support_bottom_z_distance" to JsonPrimitive("0.20"),
                "support_object_xy_distance" to JsonPrimitive("0.35"),
                "support_interface_top_layers" to JsonPrimitive("2"),
                "brim_type" to JsonPrimitive("auto_brim"),
                "brim_width" to JsonPrimitive("5"),
                "skirt_loops" to JsonPrimitive("1"),
                "skirt_distance" to JsonPrimitive("2"),
            )

        target["fdm_process_bbl_0.20"] =
            profileOf(
                "name" to JsonPrimitive("fdm_process_bbl_0.20"),
                "type" to JsonPrimitive("process"),
                "inherits" to JsonPrimitive("fdm_process_common"),
                "layer_height" to JsonPrimitive("0.20"),
                "initial_layer_print_height" to JsonPrimitive("0.20"),
            )

        target["fdm_filament_common"] =
            profileOf(
                "name" to JsonPrimitive("fdm_filament_common"),
                "type" to JsonPrimitive("filament"),
                "nozzle_temperature_initial_layer" to JsonArray(listOf(JsonPrimitive("220"))),
                "nozzle_temperature" to JsonArray(listOf(JsonPrimitive("220"))),
                "textured_plate_temp_initial_layer" to JsonArray(listOf(JsonPrimitive("55"))),
                "textured_plate_temp" to JsonArray(listOf(JsonPrimitive("55"))),
                "chamber_temperature" to JsonArray(listOf(JsonPrimitive("0"))),
                "retraction_length" to JsonArray(listOf(JsonPrimitive("0.8"))),
                "retraction_speed" to JsonArray(listOf(JsonPrimitive("30"))),
                "z_hop" to JsonArray(listOf(JsonPrimitive("0.4"))),
                "fan_min_speed" to JsonArray(listOf(JsonPrimitive("100"))),
                "fan_max_speed" to JsonArray(listOf(JsonPrimitive("100"))),
                "additional_cooling_fan_speed" to JsonArray(listOf(JsonPrimitive("70"))),
                "exhaust_fan_speed" to JsonArray(listOf(JsonPrimitive("70"))),
                "filament_max_volumetric_speed" to JsonArray(listOf(JsonPrimitive("21"))),
                "enable_pressure_advance" to JsonArray(listOf(JsonPrimitive("0"))),
                "pressure_advance" to JsonArray(listOf(JsonPrimitive("0.02"))),
            )
    }

    private fun putMachineProfiles(target: MutableMap<String, JsonObject>) {
        for (printer in BuiltInPrinters.ALL) {
            val nozzleType = if (printer.defaultHardenedNozzle) "hardened_steel" else "stainless_steel"
            for (nozzle in printer.supportedNozzlesMm) {
                val nozzleStr = XmlSanitizer.formatCompactDecimal(nozzle, 2)
                val profileName = "${printer.displayName} $nozzleStr nozzle"
                val nozzleList =
                    if (printer.isDualNozzle) {
                        JsonArray(listOf(JsonPrimitive(nozzleStr), JsonPrimitive(nozzleStr)))
                    } else {
                        JsonArray(listOf(JsonPrimitive(nozzleStr)))
                    }
                target[profileName] =
                    profileOf(
                        "name" to JsonPrimitive(profileName),
                        "type" to JsonPrimitive("machine"),
                        "inherits" to JsonPrimitive("fdm_bbl_3dp_001_common"),
                        "printer_model" to JsonPrimitive(printer.displayName),
                        "printer_model_id" to JsonPrimitive(printer.bambuModelId),
                        "nozzle_diameter" to nozzleList,
                        "nozzle_type" to JsonPrimitive(nozzleType),
                    )
            }
            target[printer.displayName] =
                profileOf(
                    "name" to JsonPrimitive(printer.displayName),
                    "type" to JsonPrimitive("machine"),
                    "inherits" to JsonPrimitive("${printer.displayName} 0.4 nozzle"),
                    "printer_model" to JsonPrimitive(printer.displayName),
                    "printer_model_id" to JsonPrimitive(printer.bambuModelId),
                )
        }
    }

    private fun putProcessProfiles(target: MutableMap<String, JsonObject>) {
        for ((layerHeight, label) in STANDARD_LAYER_PROFILES) {
            val lhText = String.format(Locale.US, "%.2f", layerHeight)
            val baseKey = "fdm_process_bbl_$lhText"
            target[baseKey] =
                profileOf(
                    "name" to JsonPrimitive(baseKey),
                    "type" to JsonPrimitive("process"),
                    "inherits" to JsonPrimitive("fdm_process_common"),
                    "layer_height" to JsonPrimitive(lhText),
                    "initial_layer_print_height" to JsonPrimitive("0.20"),
                )
            for ((printer, tag) in PRINTER_TAGS) {
                val name = "${lhText}mm $label @$tag"
                target[name] =
                    profileOf(
                        "name" to JsonPrimitive(name),
                        "type" to JsonPrimitive("process"),
                        "inherits" to JsonPrimitive(baseKey),
                        "printer_model" to JsonPrimitive(printer.displayName),
                        "printer_model_id" to JsonPrimitive(printer.bambuModelId),
                        "layer_height" to JsonPrimitive(lhText),
                    )
            }
        }
    }

    private fun putFilamentProfiles(target: MutableMap<String, JsonObject>) {
        for (filament in BuiltInFilaments.ALL) {
            val baseProfile = buildFilamentJson(filament.displayName, filament)
            target[filament.displayName] = baseProfile
            val genericName = "Generic ${filament.materialFamily}"
            if (genericName !in target) {
                target[genericName] = buildFilamentJson(genericName, filament)
            }
            for ((_, tag) in PRINTER_TAGS) {
                val bambuVariant = "${filament.displayName} @$tag"
                target[bambuVariant] =
                    profileOf(
                        "name" to JsonPrimitive(bambuVariant),
                        "type" to JsonPrimitive("filament"),
                        "inherits" to JsonPrimitive(filament.displayName),
                    )
                val genericVariant = "$genericName @$tag"
                target[genericVariant] =
                    profileOf(
                        "name" to JsonPrimitive(genericVariant),
                        "type" to JsonPrimitive("filament"),
                        "inherits" to JsonPrimitive(genericName),
                    )
            }
        }
    }

    private fun buildFilamentJson(name: String, filament: FilamentPreset): JsonObject {
        val bedTemp = filament.bedTempForPlate(PlateType.TEXTURED_PEI)
        return profileOf(
            "name" to JsonPrimitive(name),
            "type" to JsonPrimitive("filament"),
            "inherits" to JsonPrimitive("fdm_filament_common"),
            "filament_type" to JsonArray(listOf(JsonPrimitive(filament.materialFamily))),
            "filament_colour" to JsonArray(listOf(JsonPrimitive(filament.colorHex))),
            "filament_density" to JsonArray(listOf(JsonPrimitive(XmlSanitizer.formatDecimal(filament.densityGPerCm3, 2)))),
            "nozzle_temperature_initial_layer" to JsonArray(listOf(JsonPrimitive(filament.nozzleTempFirstLayerC.toString()))),
            "nozzle_temperature" to JsonArray(listOf(JsonPrimitive(filament.nozzleTempOtherLayersC.toString()))),
            "textured_plate_temp_initial_layer" to JsonArray(listOf(JsonPrimitive(bedTemp.toString()))),
            "textured_plate_temp" to JsonArray(listOf(JsonPrimitive(bedTemp.toString()))),
            "chamber_temperature" to JsonArray(listOf(JsonPrimitive(filament.targetChamberTempC.toString()))),
            "retraction_length" to JsonArray(listOf(JsonPrimitive(XmlSanitizer.formatCompactDecimal(filament.retractionLengthMm, 2)))),
            "retraction_speed" to JsonArray(listOf(JsonPrimitive(XmlSanitizer.formatCompactDecimal(filament.retractionSpeedMmPerS, 1)))),
            "z_hop" to JsonArray(listOf(JsonPrimitive(XmlSanitizer.formatCompactDecimal(filament.zHopMm, 2)))),
            "fan_min_speed" to JsonArray(listOf(JsonPrimitive(filament.fanMinPercent.toString()))),
            "fan_max_speed" to JsonArray(listOf(JsonPrimitive(filament.fanMaxPercent.toString()))),
            "additional_cooling_fan_speed" to JsonArray(listOf(JsonPrimitive(filament.auxFanPercent.toString()))),
            "exhaust_fan_speed" to JsonArray(listOf(JsonPrimitive(filament.exhaustFanPercent.toString()))),
            "filament_max_volumetric_speed" to
                JsonArray(listOf(JsonPrimitive(XmlSanitizer.formatCompactDecimal(filament.maxVolumetricFlowMm3PerS, 2)))),
            "pressure_advance" to JsonArray(listOf(JsonPrimitive(XmlSanitizer.formatCompactDecimal(filament.pressureAdvanceK, 4)))),
        )
    }

    private fun profileOf(vararg pairs: Pair<String, JsonElement>): JsonObject = JsonObject(linkedMapOf(*pairs))
}
