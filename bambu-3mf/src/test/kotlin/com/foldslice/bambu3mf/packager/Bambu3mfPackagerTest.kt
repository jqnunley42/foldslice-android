package com.foldslice.bambu3mf.packager

import com.foldslice.bambu3mf.Bambu3mfFormatConstants
import com.foldslice.bambu3mf.thumbnail.PngTestDecoder
import com.foldslice.slicercore.model.BuiltInFilaments
import com.foldslice.slicercore.model.BuiltInPrinters
import com.foldslice.slicercore.model.DemoMeshes
import com.foldslice.slicercore.model.FilamentSlotUsage
import com.foldslice.slicercore.model.HotendMode
import com.foldslice.slicercore.model.MoveType
import com.foldslice.slicercore.model.PlateObject
import com.foldslice.slicercore.model.PrintSummary
import com.foldslice.slicercore.model.SlicedPlate
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.SupportMode
import com.foldslice.slicercore.model.ToolpathBufferAccumulator
import com.foldslice.slicercore.model.Transform3D
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

class Bambu3mfPackagerTest {
    @Test
    fun packagesSpecCompliantBambuGcode3mfArchive() {
        val printer = BuiltInPrinters.H2C
        val config =
            SlicerConfig
                .fromPresets(
                    printer = printer,
                    filament = BuiltInFilaments.PLA,
                    hotendMode = HotendMode.DUAL,
                    supportMode = SupportMode.TREE,
                    layerHeightMm = 0.20,
                ).copy(
                    wallLoops = 4,
                    infillDensityPercent = 25,
                    chamberTempC = 45,
                )
        val cube =
            PlateObject(
                id = "obj-1",
                name = "Calibration Cube",
                mesh = DemoMeshes.calibrationCube20mm(),
                transform = Transform3D(translationX = 160.0, translationY = 160.0, translationZ = 0.0),
                amsSlot1Based = 1,
                hotendIndex = 0,
            )
        val gcode = "; FoldSlice test G-code\nG28\nG1 X160 Y160 Z0.2 E1.5 F1200\nM400\n"
        val summary =
            PrintSummary(
                estimatedTimeSeconds = 1845,
                totalFilamentGrams = 12.34,
                totalFilamentMeters = 4.12,
                totalCostUsd = 0.25,
                peakNozzleTempC = 220,
                peakBedTempC = 55,
                peakChamberTempC = 45,
                slotUsages =
                listOf(
                    FilamentSlotUsage(1, "PLA", "#00AE42", 3.10, 9.25, 0.18),
                    FilamentSlotUsage(2, "PETG", "#1E88E5", 1.02, 3.09, 0.07),
                ),
                layerCount = 2,
            )
        val acc = ToolpathBufferAccumulator()
        acc.addSegment(150f, 150f, 0.2f, 170f, 150f, 0.2f, MoveType.OUTER_WALL, 200f, 1.0f, 1)
        acc.addSegment(170f, 150f, 0.2f, 170f, 170f, 0.2f, MoveType.OUTER_WALL, 200f, 1.0f, 1)
        acc.finishLayer()
        acc.addSegment(150f, 170f, 0.4f, 170f, 170f, 0.4f, MoveType.SUPPORT, 150f, 0.8f, 2)
        acc.finishLayer()

        val gcodeFile = writeTempGcode(gcode)
        val outFile = File.createTempFile("foldslice_test_", ".gcode.3mf")
        try {
            val plate =
                SlicedPlate(
                    plateName = "H2C Dual Test",
                    printerPreset = printer,
                    config = config,
                    toolpathBuffer = acc.build(),
                    layerHeightsMm = floatArrayOf(0.2f, 0.2f),
                    hasSupports = true,
                    gcodeFile = gcodeFile,
                    gcodeMd5Uppercase = Bambu3mfPackager.computeMd5HexUpper(gcode.toByteArray(Charsets.UTF_8)),
                    summary = summary,
                )

            Bambu3mfPackager.packageGcode3mfToFile(plate, listOf(cube), outFile)
            val entries = unzipAll(outFile.readBytes())

            verifyRequiredEntriesAndRels(entries)
            verifyModelXml(entries.getValue(Bambu3mfFormatConstants.MODEL_ENTRY_PATH))
            verifyGcodeAndMd5(entries, gcode)
            verifySliceInfoXml(entries.getValue(Bambu3mfFormatConstants.SLICE_INFO_ENTRY_PATH))
            verifyModelSettingsXml(entries.getValue(Bambu3mfFormatConstants.MODEL_SETTINGS_ENTRY_PATH))
            verifyProjectSettingsJson(entries.getValue(Bambu3mfFormatConstants.PROJECT_SETTINGS_ENTRY_PATH))
            verifyThumbnailPng(entries.getValue(Bambu3mfFormatConstants.PLATE_1_THUMBNAIL_ENTRY_PATH))
        } finally {
            gcodeFile.delete()
            outFile.delete()
        }
    }

    @Test
    fun failsFastAndDeletesPartialFileWhenGcodeMd5Mismatches() {
        val printer = BuiltInPrinters.X1C
        val gcodeFile = writeTempGcode("; original\nG28\n")
        val outFile = File.createTempFile("foldslice_md5_fail_", ".gcode.3mf")
        try {
            val expectedMd5 = Bambu3mfPackager.computeMd5HexUpper(gcodeFile.readBytes())
            gcodeFile.writeText("; tampered externally\nG28\n", Charsets.UTF_8)
            val plate =
                SlicedPlate(
                    plateName = "Tampered",
                    printerPreset = printer,
                    config = SlicerConfig.fromPresets(printer = printer),
                    toolpathBuffer = ToolpathBufferAccumulator().build(),
                    layerHeightsMm = FloatArray(0),
                    hasSupports = false,
                    gcodeFile = gcodeFile,
                    gcodeMd5Uppercase = expectedMd5,
                    summary = PrintSummary(10, 1.0, 0.3, 0.02, 220, 55, 0, emptyList(), 0),
                )

            assertThrows(IllegalStateException::class.java) {
                Bambu3mfPackager.packageGcode3mfToFile(plate, emptyList(), outFile, thumbnailWidth = 64, thumbnailHeight = 64)
            }
            assertFalse("Partial .gcode.3mf must be deleted on MD5 mismatch", outFile.exists())
        } finally {
            gcodeFile.delete()
            outFile.delete()
        }
    }

    @Test
    fun escapesXmlAndStripsControlCharactersInUntrustedMetadata() {
        val nastyName = "Bracket <A&B> \"quoted\" 'apos'\r\n\u0000\u0007\u001F"
        val printer = BuiltInPrinters.X1C
        val obj =
            PlateObject(
                id = "bad-name",
                name = nastyName,
                mesh = DemoMeshes.calibrationCube20mm(),
                transform = printer.defaultSpawnTransform(),
            )
        val gcode = "; safe\n"
        val gcodeFile = writeTempGcode(gcode)
        try {
            val plate =
                SlicedPlate(
                    plateName = "Plate <1> & \"Test\"\u0001\nEnd",
                    printerPreset = printer,
                    config = SlicerConfig.fromPresets(printer = printer),
                    toolpathBuffer = ToolpathBufferAccumulator().build(),
                    layerHeightsMm = FloatArray(0),
                    hasSupports = false,
                    gcodeFile = gcodeFile,
                    gcodeMd5Uppercase = Bambu3mfPackager.computeMd5HexUpper(gcode.toByteArray(Charsets.UTF_8)),
                    summary = PrintSummary(10, 1.0, 0.3, 0.02, 220, 55, 0, emptyList(), 0),
                )

            val entries = unzipAll(Bambu3mfPackager.packageToBytes(plate, listOf(obj), thumbnailWidth = 64, thumbnailHeight = 64))
            val modelDoc = parseXml(entries.getValue(Bambu3mfFormatConstants.MODEL_ENTRY_PATH))
            val modelSettingsDoc = parseXml(entries.getValue(Bambu3mfFormatConstants.MODEL_SETTINGS_ENTRY_PATH))
            val sliceInfoDoc = parseXml(entries.getValue(Bambu3mfFormatConstants.SLICE_INFO_ENTRY_PATH))

            val parsedObjName = elementList(modelDoc, "object").single().getAttribute("name")
            assertEquals("Bracket <A&B> \"quoted\" 'apos'", parsedObjName)
            assertFalse(parsedObjName.any { it.code < 0x20 })

            val parsedMeta = metadataMap(modelSettingsDoc)
            assertEquals("Plate <1> & \"Test\"End", parsedMeta["plater_name"])
            assertNotNull(elementList(sliceInfoDoc, "filament").firstOrNull())
        } finally {
            gcodeFile.delete()
        }
    }

    @Test
    fun formatsDecimalsWithDotUnderCommaLocale() {
        val originalLocale = Locale.getDefault()
        val gcode = "G28\n"
        val gcodeFile = writeTempGcode(gcode)
        try {
            Locale.setDefault(Locale.GERMANY)
            val printer = BuiltInPrinters.X1C
            val plate =
                SlicedPlate(
                    plateName = "Locale Check",
                    printerPreset = printer,
                    config = SlicerConfig.fromPresets(printer = printer),
                    toolpathBuffer = ToolpathBufferAccumulator().build(),
                    layerHeightsMm = FloatArray(0),
                    hasSupports = false,
                    gcodeFile = gcodeFile,
                    gcodeMd5Uppercase = Bambu3mfPackager.computeMd5HexUpper(gcode.toByteArray(Charsets.UTF_8)),
                    summary =
                    PrintSummary(
                        estimatedTimeSeconds = 123,
                        totalFilamentGrams = 9.87,
                        totalFilamentMeters = 3.21,
                        totalCostUsd = 0.19,
                        peakNozzleTempC = 220,
                        peakBedTempC = 55,
                        peakChamberTempC = 0,
                        slotUsages = listOf(FilamentSlotUsage(1, "PLA", "#00AE42", 3.21, 9.87, 0.19)),
                        layerCount = 0,
                    ),
                )
            val entries = unzipAll(Bambu3mfPackager.packageToBytes(plate, emptyList(), thumbnailWidth = 64, thumbnailHeight = 64))
            val sliceInfo = String(entries.getValue(Bambu3mfFormatConstants.SLICE_INFO_ENTRY_PATH), Charsets.UTF_8)
            assertTrue("weight must use dot decimal", sliceInfo.contains("""key="weight" value="9.87""""))
            assertTrue("used_m must use dot decimal", sliceInfo.contains("""used_m="3.21""""))
            assertFalse("comma decimals must not appear", sliceInfo.contains("""key="weight" value="9,87""""))
        } finally {
            Locale.setDefault(originalLocale)
            gcodeFile.delete()
        }
    }

    private fun writeTempGcode(content: String): File = File.createTempFile("foldslice_unit_", ".gcode").apply {
        writeText(content, Charsets.UTF_8)
    }

    private fun verifyRequiredEntriesAndRels(entries: Map<String, ByteArray>) {
        val requiredPaths =
            setOf(
                Bambu3mfFormatConstants.CONTENT_TYPES_ENTRY_PATH,
                Bambu3mfFormatConstants.ROOT_RELS_ENTRY_PATH,
                Bambu3mfFormatConstants.MODEL_ENTRY_PATH,
                Bambu3mfFormatConstants.PLATE_1_GCODE_ENTRY_PATH,
                Bambu3mfFormatConstants.PLATE_1_GCODE_MD5_ENTRY_PATH,
                Bambu3mfFormatConstants.SLICE_INFO_ENTRY_PATH,
                Bambu3mfFormatConstants.MODEL_SETTINGS_ENTRY_PATH,
                Bambu3mfFormatConstants.PROJECT_SETTINGS_ENTRY_PATH,
                Bambu3mfFormatConstants.PLATE_1_THUMBNAIL_ENTRY_PATH,
            )
        assertEquals("All 9 required OPC entries must exist", requiredPaths, entries.keys)

        val contentTypesDoc = parseXml(entries.getValue(Bambu3mfFormatConstants.CONTENT_TYPES_ENTRY_PATH))
        val extensions =
            elementList(contentTypesDoc, "Default")
                .map { it.getAttribute("Extension") }
                .toSet()
        assertEquals(setOf("rels", "model", "gcode", "png", "config", "md5"), extensions)

        val relsDoc = parseXml(entries.getValue(Bambu3mfFormatConstants.ROOT_RELS_ENTRY_PATH))
        val targets = elementList(relsDoc, "Relationship").map { it.getAttribute("Target") }.toSet()
        assertTrue("/3D/3dmodel.model" in targets)
        assertTrue("/Metadata/plate_1.png" in targets)
    }

    private fun verifyModelXml(modelBytes: ByteArray) {
        val modelDoc = parseXml(modelBytes)
        assertEquals("millimeter", modelDoc.documentElement.getAttribute("unit"))
        assertEquals(8, elementList(modelDoc, "vertex").size)
        assertEquals(12, elementList(modelDoc, "triangle").size)
        val buildItem = elementList(modelDoc, "item").single()
        assertEquals("1", buildItem.getAttribute("objectid"))
        assertEquals("1 0 0 0 1 0 0 0 1 160 160 0", buildItem.getAttribute("transform"))
    }

    private fun verifyGcodeAndMd5(entries: Map<String, ByteArray>, expectedGcode: String) {
        val gcodeBytes = entries.getValue(Bambu3mfFormatConstants.PLATE_1_GCODE_ENTRY_PATH)
        assertEquals(expectedGcode, String(gcodeBytes, Charsets.UTF_8))
        val md5Text = String(entries.getValue(Bambu3mfFormatConstants.PLATE_1_GCODE_MD5_ENTRY_PATH), Charsets.UTF_8)
        val expectedMd5 =
            MessageDigest
                .getInstance("MD5")
                .digest(gcodeBytes)
                .joinToString("") { "%02X".format(Locale.US, it) }
        assertEquals(32, md5Text.length)
        assertEquals(expectedMd5, md5Text)
        assertTrue("MD5 must be uppercase hex", md5Text.all { it in '0'..'9' || it in 'A'..'F' })
    }

    private fun verifySliceInfoXml(sliceInfoBytes: ByteArray) {
        val sliceInfoDoc = parseXml(sliceInfoBytes)
        val sliceMeta = metadataMap(sliceInfoDoc)
        assertEquals("1", sliceMeta["index"])
        assertEquals("O1C", sliceMeta["printer_model_id"])
        assertEquals("0.4,0.4", sliceMeta["nozzle_diameters"])
        assertEquals("1845", sliceMeta["prediction"])
        assertEquals("12.34", sliceMeta["weight"])
        assertEquals("true", sliceMeta["support_used"])
        assertEquals("Metadata/plate_1.gcode", sliceMeta["gcode_file"])

        val filaments = elementList(sliceInfoDoc, "filament")
        assertEquals(2, filaments.size)
        assertEquals("1", filaments[0].getAttribute("id"))
        assertEquals("PLA", filaments[0].getAttribute("type"))
        assertEquals("#00AE42", filaments[0].getAttribute("color"))
        assertEquals("3.10", filaments[0].getAttribute("used_m"))
        assertEquals("9.25", filaments[0].getAttribute("used_g"))
        assertEquals("2", filaments[1].getAttribute("id"))
        assertEquals("PETG", filaments[1].getAttribute("type"))
    }

    private fun verifyModelSettingsXml(modelSettingsBytes: ByteArray) {
        val modelSettingsDoc = parseXml(modelSettingsBytes)
        val objElem = elementList(modelSettingsDoc, "object").single()
        assertEquals("1", objElem.getAttribute("id"))
        assertEquals("Calibration Cube", objElem.getAttribute("name"))
        val modelMeta = metadataMap(modelSettingsDoc)
        assertEquals("1", modelMeta["extruder"])
        assertEquals("1", modelMeta["plater_id"])
        assertEquals("H2C Dual Test", modelMeta["plater_name"])
        assertEquals("Metadata/plate_1.gcode", modelMeta["gcode_file"])
        assertEquals("Metadata/plate_1.png", modelMeta["thumbnail_file"])
    }

    private fun verifyProjectSettingsJson(projectSettingsBytes: ByteArray) {
        val projectJsonStr = String(projectSettingsBytes, Charsets.UTF_8)
        assertTrue("project_settings.config must be pretty-printed", projectJsonStr.contains("\n"))
        val projectJson = Json.parseToJsonElement(projectJsonStr).jsonObject
        assertEquals("Bambu Lab H2C", projectJson["printer_model"]?.jsonPrimitive?.content)
        assertEquals("0.20", projectJson["layer_height"]?.jsonPrimitive?.content)
        assertEquals("0.20", projectJson["initial_layer_print_height"]?.jsonPrimitive?.content)
        assertEquals("4", projectJson["wall_loops"]?.jsonPrimitive?.content)
        assertEquals("25%", projectJson["sparse_infill_density"]?.jsonPrimitive?.content)
        assertEquals("gyroid", projectJson["sparse_infill_pattern"]?.jsonPrimitive?.content)
        assertEquals("1", projectJson["enable_support"]?.jsonPrimitive?.content)
        assertEquals("tree(auto)", projectJson["support_type"]?.jsonPrimitive?.content)
        assertEquals("auto_brim", projectJson["brim_type"]?.jsonPrimitive?.content)
        assertEquals(4, projectJson["filament_colour"]?.jsonArray?.size)
        assertEquals("PLA", firstArrayText(projectJson, "filament_type"))
        assertEquals("1.24", firstArrayText(projectJson, "filament_density"))
        assertEquals(2, projectJson["nozzle_diameter"]?.jsonArray?.size)
        assertEquals("220", firstArrayText(projectJson, "nozzle_temperature"))
        assertEquals("220", firstArrayText(projectJson, "nozzle_temperature_initial_layer"))
        assertEquals("45", firstArrayText(projectJson, "chamber_temperature"))
        assertEquals(4, projectJson["exhaust_fan_speed"]?.jsonArray?.size)
        assertEquals(4, projectJson[Bambu3mfPackager.FILAMENT_PA_OVERRIDE_KEY]?.jsonArray?.size)
        assertNotNull(projectJson[Bambu3mfPackager.FOLDSLICE_CONFIG_JSON_KEY])
    }

    private fun verifyThumbnailPng(pngBytes: ByteArray) {
        val decoded = PngTestDecoder.decodeAndVerify(pngBytes)
        assertEquals(512, decoded.width)
        assertEquals(512, decoded.height)
        assertEquals(8, decoded.bitDepth)
        assertEquals(6, decoded.colorType)
        assertTrue("Thumbnail pixels must be non-uniform", decoded.rgbaPixels.toSet().size > 20)
    }

    private fun firstArrayText(obj: kotlinx.serialization.json.JsonObject, key: String): String? = obj[key]
        ?.jsonArray
        ?.get(0)
        ?.jsonPrimitive
        ?.content

    private fun unzipAll(bytes: ByteArray): Map<String, ByteArray> {
        val map = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                map[entry.name] = zis.readBytes()
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return map
    }

    private fun parseXml(bytes: ByteArray): Document {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = false
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        return factory.newDocumentBuilder().parse(ByteArrayInputStream(bytes))
    }

    private fun elementList(doc: Document, tagName: String): List<Element> {
        val nodes = doc.getElementsByTagName(tagName)
        return List(nodes.length) { nodes.item(it) as Element }
    }

    private fun metadataMap(doc: Document): Map<String, String> =
        elementList(doc, "metadata").associate { it.getAttribute("key") to it.getAttribute("value") }
}
