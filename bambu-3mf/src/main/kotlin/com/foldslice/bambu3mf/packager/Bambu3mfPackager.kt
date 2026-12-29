package com.foldslice.bambu3mf.packager

import com.foldslice.bambu3mf.Bambu3mfFormatConstants
import com.foldslice.bambu3mf.thumbnail.PlateThumbnailRenderer
import com.foldslice.slicercore.model.AdhesionType
import com.foldslice.slicercore.model.AmsSlotConfig
import com.foldslice.slicercore.model.BuiltInFilaments
import com.foldslice.slicercore.model.FilamentSlotUsage
import com.foldslice.slicercore.model.MoveType
import com.foldslice.slicercore.model.PlateObject
import com.foldslice.slicercore.model.PlateType
import com.foldslice.slicercore.model.PrinterPreset
import com.foldslice.slicercore.model.SlicedPlate
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.SupportMode
import com.foldslice.slicercore.model.Vec3
import com.foldslice.slicercore.model.WallOrder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.round

/**
 * Spec-compliant Bambu Lab `.gcode.3mf` Open Packaging Conventions (OPC) ZIP packager.
 *
 * Emits all 9 required OPC entries with deterministic timestamps, strict XML 1.0 escaping
 * (control characters stripped), exact 32-character uppercase MD5 digest of
 * `Metadata/plate_1.gcode`, 1-based filament IDs in `slice_info.config`, 0-based filament
 * arrays in `project_settings.config`, and a pure-Kotlin rendered `Metadata/plate_1.png`.
 */
object Bambu3mfPackager {
    private const val CLIENT_VERSION: String = "01.00.00.00"
    private const val VERTEX_QUANT_SCALE: Double = 1_000_000.0
    private const val DETERMINISTIC_ZIP_TIME_MS: Long = 0L
    private const val THUMBNAIL_WIDTH: Int = PlateThumbnailRenderer.DEFAULT_WIDTH
    private const val THUMBNAIL_HEIGHT: Int = PlateThumbnailRenderer.DEFAULT_HEIGHT
    private const val MODEL_COORD_DECIMALS: Int = 6
    private const val MATRIX_DECIMALS: Int = 6
    private const val HEX_BYTE_MASK: Int = 0xFF
    private const val HEX_SHIFT_HIGH: Int = 4
    private const val HEX_MASK_LOW: Int = 0x0F
    private val HEX_UPPER: CharArray = "0123456789ABCDEF".toCharArray()

    private val prettyJson: Json =
        Json {
            prettyPrint = true
        }

    fun packageToBytes(
        slicedPlate: SlicedPlate,
        objects: List<PlateObject>,
        thumbnailWidth: Int = THUMBNAIL_WIDTH,
        thumbnailHeight: Int = THUMBNAIL_HEIGHT,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.use { stream ->
            packageGcode3mf(slicedPlate, objects, stream, thumbnailWidth, thumbnailHeight)
        }
        return out.toByteArray()
    }

    /**
     * Writes a complete `.gcode.3mf` archive to [outputStream].
     *
     * Finalizes the ZIP central directory via `finish()` and flushes without closing the caller's stream.
     */
    fun packageGcode3mf(
        slicedPlate: SlicedPlate,
        objects: List<PlateObject>,
        outputStream: OutputStream,
        thumbnailWidth: Int = THUMBNAIL_WIDTH,
        thumbnailHeight: Int = THUMBNAIL_HEIGHT,
    ) {
        val gcodeBytes = slicedPlate.gcode.toByteArray(Charsets.UTF_8)
        val gcodeMd5Upper = computeMd5HexUpper(gcodeBytes)
        val contentTypesXml = buildContentTypesXml()
        val rootRelsXml = buildRootRelsXml()
        val modelXml = buildThreeMfModelXml(slicedPlate.plateName, objects)
        val sliceInfoXml = buildSliceInfoXml(slicedPlate)
        val modelSettingsXml = buildModelSettingsXml(slicedPlate.plateName, objects)
        val projectSettingsJson = buildProjectSettingsJson(slicedPlate)
        val thumbnailPng =
            PlateThumbnailRenderer.renderPlateThumbnail(
                slicedPlate = slicedPlate,
                objects = objects,
                width = thumbnailWidth,
                height = thumbnailHeight,
            )

        val zip = ZipOutputStream(outputStream)
        writeEntry(zip, Bambu3mfFormatConstants.CONTENT_TYPES_ENTRY_PATH, contentTypesXml.toByteArray(Charsets.UTF_8))
        writeEntry(zip, Bambu3mfFormatConstants.ROOT_RELS_ENTRY_PATH, rootRelsXml.toByteArray(Charsets.UTF_8))
        writeEntry(zip, Bambu3mfFormatConstants.MODEL_ENTRY_PATH, modelXml.toByteArray(Charsets.UTF_8))
        writeEntry(zip, Bambu3mfFormatConstants.PLATE_1_GCODE_ENTRY_PATH, gcodeBytes)
        writeEntry(zip, Bambu3mfFormatConstants.PLATE_1_GCODE_MD5_ENTRY_PATH, gcodeMd5Upper.toByteArray(Charsets.UTF_8))
        writeEntry(zip, Bambu3mfFormatConstants.SLICE_INFO_ENTRY_PATH, sliceInfoXml.toByteArray(Charsets.UTF_8))
        writeEntry(zip, Bambu3mfFormatConstants.MODEL_SETTINGS_ENTRY_PATH, modelSettingsXml.toByteArray(Charsets.UTF_8))
        writeEntry(zip, Bambu3mfFormatConstants.PROJECT_SETTINGS_ENTRY_PATH, projectSettingsJson.toByteArray(Charsets.UTF_8))
        writeEntry(zip, Bambu3mfFormatConstants.PLATE_1_THUMBNAIL_ENTRY_PATH, thumbnailPng)
        zip.finish()
        zip.flush()
    }

    internal fun computeMd5HexUpper(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("MD5").digest(bytes)
        val chars = CharArray(digest.size * 2)
        for (i in digest.indices) {
            val value = digest[i].toInt() and HEX_BYTE_MASK
            chars[i * 2] = HEX_UPPER[value ushr HEX_SHIFT_HIGH]
            chars[i * 2 + 1] = HEX_UPPER[value and HEX_MASK_LOW]
        }
        return String(chars)
    }

    private fun writeEntry(
        zip: ZipOutputStream,
        entryPath: String,
        payload: ByteArray,
    ) {
        val entry = ZipEntry(entryPath)
        entry.time = DETERMINISTIC_ZIP_TIME_MS
        zip.putNextEntry(entry)
        zip.write(payload)
        zip.closeEntry()
    }

    private fun buildContentTypesXml(): String =
        buildString {
            appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
            appendLine("""<Types xmlns="${Bambu3mfFormatConstants.NAMESPACE_OPC_CONTENT_TYPES}">""")
            appendLine("""  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>""")
            appendLine("""  <Default Extension="model" ContentType="application/vnd.ms-package.3dmanufacturing-3dmodel+xml"/>""")
            appendLine("""  <Default Extension="gcode" ContentType="text/x.gcode"/>""")
            appendLine("""  <Default Extension="png" ContentType="image/png"/>""")
            appendLine("""  <Default Extension="config" ContentType="application/octet-stream"/>""")
            appendLine("""  <Default Extension="md5" ContentType="text/plain"/>""")
            appendLine("</Types>")
        }

    private fun buildRootRelsXml(): String =
        buildString {
            appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
            appendLine("""<Relationships xmlns="${Bambu3mfFormatConstants.NAMESPACE_OPC_RELATIONSHIPS}">""")
            append("  <Relationship Target=\"/${Bambu3mfFormatConstants.MODEL_ENTRY_PATH}\"")
            appendLine(""" Id="rel-1" Type="${Bambu3mfFormatConstants.REL_TYPE_3D_MODEL}"/>""")
            append("  <Relationship Target=\"/${Bambu3mfFormatConstants.PLATE_1_THUMBNAIL_ENTRY_PATH}\"")
            appendLine(""" Id="rel-2" Type="${Bambu3mfFormatConstants.REL_TYPE_THUMBNAIL}"/>""")
            appendLine("</Relationships>")
        }

    private fun buildThreeMfModelXml(
        plateName: String,
        objects: List<PlateObject>,
    ): String =
        buildString {
            appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
            append("""<model unit="millimeter" xml:lang="en-US"""")
            append(""" xmlns="${Bambu3mfFormatConstants.NAMESPACE_3MF_CORE}"""")
            appendLine(""" xmlns:BambuStudio="${Bambu3mfFormatConstants.NAMESPACE_BAMBU_STUDIO}">""")
            appendLine("""  <metadata name="Application">FoldSlice</metadata>""")
            appendLine("""  <metadata name="BambuStudio:3mfVersion">1</metadata>""")
            appendLine("""  <metadata name="Title">${XmlSanitizer.escapeXml(plateName)}</metadata>""")
            appendLine("  <resources>")
            for ((index, obj) in objects.withIndex()) {
                appendObjectMeshResource(this, objectId = index + 1, obj = obj)
            }
            appendLine("  </resources>")
            appendLine("  <build>")
            for ((index, obj) in objects.withIndex()) {
                val transformStr = formatThreeMfTransform(obj)
                appendLine("""    <item objectid="${index + 1}" transform="$transformStr" printable="1"/>""")
            }
            appendLine("  </build>")
            appendLine("</model>")
        }

    private fun appendObjectMeshResource(
        sb: StringBuilder,
        objectId: Int,
        obj: PlateObject,
    ) {
        val vertices = ArrayList<Vec3>()
        val vertexMap = HashMap<QuantizedVertex, Int>()
        val triangles = ArrayList<IndexedTriangle>(obj.mesh.triangles.size)

        fun internVertex(v: Vec3): Int {
            require(v.isFinite) { "Cannot package non-finite vertex $v in object '${obj.name}'." }
            val key =
                QuantizedVertex(
                    x = round(v.x * VERTEX_QUANT_SCALE).toLong(),
                    y = round(v.y * VERTEX_QUANT_SCALE).toLong(),
                    z = round(v.z * VERTEX_QUANT_SCALE).toLong(),
                )
            val existing = vertexMap[key]
            if (existing != null) {
                return existing
            }
            val newIndex = vertices.size
            vertexMap[key] = newIndex
            vertices += v
            return newIndex
        }

        for (tri in obj.mesh.triangles) {
            val i0 = internVertex(tri.v0)
            val i1 = internVertex(tri.v1)
            val i2 = internVertex(tri.v2)
            if (i0 != i1 && i1 != i2 && i0 != i2) {
                triangles += IndexedTriangle(i0, i1, i2)
            }
        }

        val escapedName = XmlSanitizer.escapeXml(obj.name)
        sb.appendLine("""    <object id="$objectId" type="model" name="$escapedName">""")
        sb.appendLine("      <mesh>")
        sb.appendLine("        <vertices>")
        for (v in vertices) {
            val x = XmlSanitizer.formatCompactDecimal(v.x, MODEL_COORD_DECIMALS)
            val y = XmlSanitizer.formatCompactDecimal(v.y, MODEL_COORD_DECIMALS)
            val z = XmlSanitizer.formatCompactDecimal(v.z, MODEL_COORD_DECIMALS)
            sb.appendLine("""          <vertex x="$x" y="$y" z="$z"/>""")
        }
        sb.appendLine("        </vertices>")
        sb.appendLine("        <triangles>")
        for (tri in triangles) {
            sb.appendLine("""          <triangle v1="${tri.v1}" v2="${tri.v2}" v3="${tri.v3}"/>""")
        }
        sb.appendLine("        </triangles>")
        sb.appendLine("      </mesh>")
        sb.appendLine("    </object>")
    }

    /**
     * Converts row-major 4x4 affine matrix `M` (`p' = M * p`) into 3MF Core spec's
     * row-vector 3x4 attribute order: `m00 m10 m20 m01 m11 m21 m02 m12 m22 tx ty tz`.
     */
    private fun formatThreeMfTransform(obj: PlateObject): String {
        val m = obj.transform.toMatrix4x4()
        val values =
            doubleArrayOf(
                m[0],
                m[4],
                m[8],
                m[1],
                m[5],
                m[9],
                m[2],
                m[6],
                m[10],
                m[3],
                m[7],
                m[11],
            )
        return values.joinToString(" ") { XmlSanitizer.formatCompactDecimal(it, MATRIX_DECIMALS) }
    }

    private fun buildSliceInfoXml(slicedPlate: SlicedPlate): String {
        val printer = slicedPlate.printerPreset
        val config = slicedPlate.config
        val summary = slicedPlate.summary
        val nozzleText = formatNozzleDiameters(printer, config.nozzleDiameterMm)
        val supportUsed =
            config.supportMode != SupportMode.OFF ||
                slicedPlate.layers.any { layer -> layer.segments.any { it.moveType == MoveType.SUPPORT } }
        val filaments = resolvedFilamentUsages(summary.slotUsages, config)

        return buildString {
            appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
            appendLine("<config>")
            appendLine("  <header>")
            appendLine("""    <header_item key="X-BBL-Client-Type" value="slicer"/>""")
            appendLine("""    <header_item key="X-BBL-Client-Version" value="$CLIENT_VERSION"/>""")
            appendLine("  </header>")
            appendLine("  <plate>")
            appendLine("""    <metadata key="index" value="1"/>""")
            appendLine("""    <metadata key="printer_model_id" value="${XmlSanitizer.escapeXml(printer.bambuModelId)}"/>""")
            appendLine("""    <metadata key="nozzle_diameters" value="${XmlSanitizer.escapeXml(nozzleText)}"/>""")
            appendLine("""    <metadata key="timelapse_type" value="0"/>""")
            appendLine("""    <metadata key="prediction" value="${summary.estimatedTimeSeconds.coerceAtLeast(0)}"/>""")
            appendLine("""    <metadata key="weight" value="${XmlSanitizer.formatDecimal(summary.totalFilamentGrams, 2)}"/>""")
            appendLine("""    <metadata key="outside" value="false"/>""")
            appendLine("""    <metadata key="support_used" value="$supportUsed"/>""")
            appendLine("""    <metadata key="label_object_enabled" value="false"/>""")
            appendLine("""    <metadata key="gcode_file" value="${Bambu3mfFormatConstants.PLATE_1_GCODE_ENTRY_PATH}"/>""")
            for (usage in filaments) {
                val id = usage.slot1Based.coerceAtLeast(1)
                val type = XmlSanitizer.escapeXml(usage.filamentType)
                val color = XmlSanitizer.escapeXml(XmlSanitizer.normalizeColorHexRgb(usage.colorHex))
                val usedM = XmlSanitizer.formatDecimal(usage.usedMeters, 2)
                val usedG = XmlSanitizer.formatDecimal(usage.usedGrams, 2)
                appendLine("""    <filament id="$id" type="$type" color="$color" used_m="$usedM" used_g="$usedG"/>""")
            }
            appendLine("  </plate>")
            appendLine("</config>")
        }
    }

    private fun resolvedFilamentUsages(
        slotUsages: List<FilamentSlotUsage>,
        config: SlicerConfig,
    ): List<FilamentSlotUsage> {
        if (slotUsages.isNotEmpty()) {
            return slotUsages.sortedBy { it.slot1Based }
        }
        val activeFilament = config.activeFilament()
        val activeSlot = config.amsSlots.firstOrNull { it.slot1Based == config.activeAmsSlot1Based }
        val colorHex = activeSlot?.resolvedColorHex() ?: activeFilament.colorHex
        return listOf(
            FilamentSlotUsage(
                slot1Based = config.activeAmsSlot1Based.coerceAtLeast(1),
                filamentType = activeFilament.materialFamily,
                colorHex = colorHex,
                usedMeters = 0.0,
                usedGrams = 0.0,
                estimatedCostUsd = 0.0,
            ),
        )
    }

    private fun buildModelSettingsXml(
        plateName: String,
        objects: List<PlateObject>,
    ): String =
        buildString {
            appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
            appendLine("<config>")
            for ((index, obj) in objects.withIndex()) {
                val objectId = index + 1
                val escapedName = XmlSanitizer.escapeXml(obj.name)
                val extruder = obj.amsSlot1Based.coerceAtLeast(1)
                appendLine("""  <object id="$objectId" name="$escapedName">""")
                appendLine("""    <metadata key="name" value="$escapedName"/>""")
                appendLine("""    <metadata key="extruder" value="$extruder"/>""")
                appendLine("  </object>")
            }
            appendLine("  <plate>")
            appendLine("""    <metadata key="plater_id" value="1"/>""")
            appendLine("""    <metadata key="plater_name" value="${XmlSanitizer.escapeXml(plateName)}"/>""")
            appendLine("""    <metadata key="locked" value="false"/>""")
            appendLine("""    <metadata key="gcode_file" value="${Bambu3mfFormatConstants.PLATE_1_GCODE_ENTRY_PATH}"/>""")
            appendLine("""    <metadata key="thumbnail_file" value="${Bambu3mfFormatConstants.PLATE_1_THUMBNAIL_ENTRY_PATH}"/>""")
            appendLine("""    <metadata key="top_file" value="${Bambu3mfFormatConstants.PLATE_1_THUMBNAIL_ENTRY_PATH}"/>""")
            appendLine("""    <metadata key="pick_file" value="${Bambu3mfFormatConstants.PLATE_1_THUMBNAIL_ENTRY_PATH}"/>""")
            for (index in objects.indices) {
                val objectId = index + 1
                appendLine("    <model_instance>")
                appendLine("""      <metadata key="object_id" value="$objectId"/>""")
                appendLine("""      <metadata key="instance_id" value="0"/>""")
                appendLine("""      <metadata key="identify_id" value="$objectId"/>""")
                appendLine("    </model_instance>")
            }
            appendLine("  </plate>")
            appendLine("</config>")
        }

    private fun buildProjectSettingsJson(slicedPlate: SlicedPlate): String {
        val printer = slicedPlate.printerPreset
        val config = slicedPlate.config
        val orderedSlots = resolvedOrderedSlots(config)
        val nozzleCount = if (printer.isDualNozzle) 2 else 1
        val nozzleFormatted = XmlSanitizer.formatCompactDecimal(config.nozzleDiameterMm, 2)

        val entries = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>()
        putFilamentArrays(entries, orderedSlots, config, printer)
        entries["nozzle_diameter"] = JsonArray(List(nozzleCount) { JsonPrimitive(nozzleFormatted) })
        entries["printer_model"] = JsonPrimitive(printer.displayName)
        entries["printer_settings_id"] = JsonPrimitive(printer.displayName)
        entries["printer_model_id"] = JsonPrimitive(printer.bambuModelId)
        entries["curr_bed_type"] = JsonPrimitive(formatBedType(config.plateType))
        putProcessSettings(entries, config)
        entries["machine_start_gcode"] = JsonPrimitive(config.customStartGcode)
        entries["machine_end_gcode"] = JsonPrimitive(config.customEndGcode)

        return prettyJson.encodeToString(JsonObject.serializer(), JsonObject(entries))
    }

    private fun putFilamentArrays(
        entries: MutableMap<String, kotlinx.serialization.json.JsonElement>,
        orderedSlots: List<AmsSlotConfig>,
        config: SlicerConfig,
        printer: PrinterPreset,
    ) {
        val colours = ArrayList<JsonPrimitive>(orderedSlots.size)
        val types = ArrayList<JsonPrimitive>(orderedSlots.size)
        val densities = ArrayList<JsonPrimitive>(orderedSlots.size)
        val settingsIds = ArrayList<JsonPrimitive>(orderedSlots.size)
        val nozzleTemps = ArrayList<JsonPrimitive>(orderedSlots.size)
        val nozzleFirstTemps = ArrayList<JsonPrimitive>(orderedSlots.size)
        val bedTemps = ArrayList<JsonPrimitive>(orderedSlots.size)
        val bedFirstTemps = ArrayList<JsonPrimitive>(orderedSlots.size)
        val chamberTemps = ArrayList<JsonPrimitive>(orderedSlots.size)
        val maxFlows = ArrayList<JsonPrimitive>(orderedSlots.size)
        val retractionLengths = ArrayList<JsonPrimitive>(orderedSlots.size)
        val retractionSpeeds = ArrayList<JsonPrimitive>(orderedSlots.size)
        val zHops = ArrayList<JsonPrimitive>(orderedSlots.size)
        val fanMins = ArrayList<JsonPrimitive>(orderedSlots.size)
        val fanMaxs = ArrayList<JsonPrimitive>(orderedSlots.size)
        val auxFans = ArrayList<JsonPrimitive>(orderedSlots.size)
        val pressureAdvances = ArrayList<JsonPrimitive>(orderedSlots.size)

        for (slot in orderedSlots) {
            val preset = slot.resolvedFilament()
            val isActive = slot.slot1Based == config.activeAmsSlot1Based
            val nOther =
                (if (isActive) config.nozzleTempOtherLayersC else preset.nozzleTempOtherLayersC)
                    .coerceIn(0, printer.maxNozzleTempC)
            val nFirst =
                (if (isActive) config.nozzleTempFirstLayerC else preset.nozzleTempFirstLayerC)
                    .coerceIn(0, printer.maxNozzleTempC)
            val bOther =
                (if (isActive) config.bedTempOtherLayersC else preset.bedTempForPlate(config.plateType))
                    .coerceIn(0, printer.maxBedTempC)
            val bFirst =
                (if (isActive) config.bedTempFirstLayerC else preset.bedTempForPlate(config.plateType))
                    .coerceIn(0, printer.maxBedTempC)
            val rawChamber = if (isActive) config.chamberTempC else preset.targetChamberTempC
            val chamber = if (printer.hasActiveChamber) rawChamber.coerceIn(0, printer.maxChamberTempC) else 0

            colours += JsonPrimitive(XmlSanitizer.normalizeColorHexRgb(slot.resolvedColorHex()))
            types += JsonPrimitive(preset.materialFamily)
            densities += JsonPrimitive(XmlSanitizer.formatDecimal(preset.densityGPerCm3, 2))
            settingsIds += JsonPrimitive(preset.displayName)
            nozzleTemps += JsonPrimitive(nOther.toString())
            nozzleFirstTemps += JsonPrimitive(nFirst.toString())
            bedTemps += JsonPrimitive(bOther.toString())
            bedFirstTemps += JsonPrimitive(bFirst.toString())
            chamberTemps += JsonPrimitive(chamber.toString())
            val maxFlow = if (isActive) config.maxVolumetricFlowMm3PerS else preset.maxVolumetricFlowMm3PerS
            val retractionLen = if (isActive) config.retractionLengthMm else preset.retractionLengthMm
            val retractionSpd = if (isActive) config.retractionSpeedMmPerS else preset.retractionSpeedMmPerS
            val zHop = if (isActive) config.zHopMm else preset.zHopMm
            val paK = if (isActive) config.pressureAdvanceK else preset.pressureAdvanceK
            maxFlows += JsonPrimitive(XmlSanitizer.formatCompactDecimal(maxFlow, 2))
            retractionLengths += JsonPrimitive(XmlSanitizer.formatCompactDecimal(retractionLen, 2))
            retractionSpeeds += JsonPrimitive(XmlSanitizer.formatCompactDecimal(retractionSpd, 1))
            zHops += JsonPrimitive(XmlSanitizer.formatCompactDecimal(zHop, 2))
            fanMins += JsonPrimitive((if (isActive) config.fanMinPercent else preset.fanMinPercent).toString())
            fanMaxs += JsonPrimitive((if (isActive) config.fanMaxPercent else preset.fanMaxPercent).toString())
            auxFans += JsonPrimitive((if (isActive) config.auxFanPercent else preset.auxFanPercent).toString())
            pressureAdvances += JsonPrimitive(XmlSanitizer.formatCompactDecimal(paK, 4))
        }

        entries["filament_colour"] = JsonArray(colours)
        entries["filament_type"] = JsonArray(types)
        entries["filament_density"] = JsonArray(densities)
        entries["filament_settings_id"] = JsonArray(settingsIds)
        entries["nozzle_temperature"] = JsonArray(nozzleTemps)
        entries["nozzle_temperature_initial_layer"] = JsonArray(nozzleFirstTemps)
        entries["textured_plate_temp"] = JsonArray(bedTemps)
        entries["textured_plate_temp_initial_layer"] = JsonArray(bedFirstTemps)
        entries["chamber_temperature"] = JsonArray(chamberTemps)
        entries["filament_max_volumetric_speed"] = JsonArray(maxFlows)
        entries["retraction_length"] = JsonArray(retractionLengths)
        entries["retraction_speed"] = JsonArray(retractionSpeeds)
        entries["z_hop"] = JsonArray(zHops)
        entries["fan_min_speed"] = JsonArray(fanMins)
        entries["fan_max_speed"] = JsonArray(fanMaxs)
        entries["additional_cooling_fan_speed"] = JsonArray(auxFans)
        entries["pressure_advance"] = JsonArray(pressureAdvances)
    }

    private fun putProcessSettings(
        entries: MutableMap<String, kotlinx.serialization.json.JsonElement>,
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
        entries["support_threshold_angle"] = JsonPrimitive(XmlSanitizer.formatCompactDecimal(config.overhangThresholdDeg, 0))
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
        entries["skirt_loops"] = JsonPrimitive(config.skirtLoops.toString())
        entries["skirt_distance"] = JsonPrimitive(XmlSanitizer.formatCompactDecimal(config.skirtDistanceMm, 2))
        entries["enable_prime_tower"] = JsonPrimitive(if (config.primeTowerEnabled) "1" else "0")
        entries["prime_tower_width"] = JsonPrimitive(XmlSanitizer.formatCompactDecimal(config.primeTowerWidthMm, 1))
        entries["flush_multiplier"] = JsonPrimitive(XmlSanitizer.formatCompactDecimal(config.flushVolumeMultiplier, 2))
    }

    private fun resolvedOrderedSlots(config: SlicerConfig): List<AmsSlotConfig> {
        if (config.amsSlots.isNotEmpty()) {
            return config.amsSlots.sortedBy { it.slot1Based }
        }
        return listOf(
            AmsSlotConfig(
                slot1Based = config.activeAmsSlot1Based.coerceAtLeast(1),
                filamentPresetId = BuiltInFilaments.DEFAULT.id,
            ),
        )
    }

    private fun formatNozzleDiameters(
        printer: PrinterPreset,
        nozzleDiameterMm: Double,
    ): String {
        val single = XmlSanitizer.formatCompactDecimal(nozzleDiameterMm, 2)
        return if (printer.isDualNozzle) "$single,$single" else single
    }

    private fun formatBedType(plateType: PlateType): String = plateType.displayName

    private data class QuantizedVertex(
        val x: Long,
        val y: Long,
        val z: Long,
    )

    private data class IndexedTriangle(
        val v1: Int,
        val v2: Int,
        val v3: Int,
    )
}
