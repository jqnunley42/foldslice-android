package com.foldslice.bambu3mf.packager

import com.foldslice.bambu3mf.Bambu3mfFormatConstants
import com.foldslice.bambu3mf.thumbnail.PngTestDecoder
import com.foldslice.slicercore.engine.FoldSliceEngine
import com.foldslice.slicercore.model.BuiltInFilaments
import com.foldslice.slicercore.model.BuiltInPrinters
import com.foldslice.slicercore.model.DemoMeshes
import com.foldslice.slicercore.model.HotendMode
import com.foldslice.slicercore.model.PlateObject
import com.foldslice.slicercore.model.PrinterPreset
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.Transform3D
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

class GoldenAllPrinters3mfTest {
    private data class PrinterCase(val printer: PrinterPreset, val hotendMode: HotendMode, val dualObjects: Boolean = false)

    private val allPrinterCases: List<PrinterCase> =
        listOf(
            PrinterCase(BuiltInPrinters.H2C, HotendMode.LEFT),
            PrinterCase(BuiltInPrinters.H2C, HotendMode.RIGHT),
            PrinterCase(BuiltInPrinters.H2C, HotendMode.DUAL, dualObjects = true),
            PrinterCase(BuiltInPrinters.H2D, HotendMode.LEFT),
            PrinterCase(BuiltInPrinters.H2D, HotendMode.RIGHT),
            PrinterCase(BuiltInPrinters.H2D, HotendMode.DUAL, dualObjects = true),
            PrinterCase(BuiltInPrinters.H2S, HotendMode.SINGLE),
            PrinterCase(BuiltInPrinters.X1C, HotendMode.SINGLE),
            PrinterCase(BuiltInPrinters.P1S, HotendMode.SINGLE),
            PrinterCase(BuiltInPrinters.P1P, HotendMode.SINGLE),
            PrinterCase(BuiltInPrinters.A1, HotendMode.SINGLE),
            PrinterCase(BuiltInPrinters.A1_MINI, HotendMode.SINGLE),
        )

    @Test
    fun goldenGcode3mfSuitePassesAllEightPrintersAndModes() {
        val engine = FoldSliceEngine()
        val cubeMesh = DemoMeshes.calibrationCube20mm()
        val scaleDown =
            Transform3D(
                scaleXPercent = 50.0,
                scaleYPercent = 50.0,
                scaleZPercent = 15.0,
            )

        for (tc in allPrinterCases) {
            val label = "${tc.printer.id}_${tc.hotendMode.name}"
            val config =
                SlicerConfig
                    .fromPresets(
                        printer = tc.printer,
                        filament = BuiltInFilaments.ASA,
                        hotendMode = tc.hotendMode,
                        layerHeightMm = 0.28,
                    ).copy(
                        nozzleTempFirstLayerC = 370,
                        nozzleTempOtherLayersC = 370,
                        bedTempFirstLayerC = 135,
                        bedTempOtherLayersC = 135,
                        chamberTempC = 80,
                    )
            val objects =
                if (tc.dualObjects) {
                    listOf(
                        PlateObject(
                            id = "left-$label",
                            name = "Left Obj",
                            mesh = cubeMesh,
                            transform = scaleDown.copy(translationX = 110.0, translationY = 160.0),
                            amsSlot1Based = 1,
                            hotendIndex = 0,
                        ),
                        PlateObject(
                            id = "right-$label",
                            name = "Right Obj",
                            mesh = cubeMesh,
                            transform = scaleDown.copy(translationX = 210.0, translationY = 160.0),
                            amsSlot1Based = 3,
                            hotendIndex = 1,
                        ),
                    )
                } else {
                    val bounds = tc.printer.effectivePrintableBounds(tc.hotendMode)
                    listOf(
                        PlateObject(
                            id = "obj-$label",
                            name = "Cube $label",
                            mesh = cubeMesh,
                            transform = scaleDown.copy(translationX = bounds.center.x, translationY = bounds.center.y),
                            amsSlot1Based = 1,
                            hotendIndex = if (tc.hotendMode == HotendMode.RIGHT) 1 else 0,
                        ),
                    )
                }

            val sliced = engine.slice("Golden $label", objects, config)
            val out3mf = File.createTempFile("golden_${label}_", ".gcode.3mf")
            try {
                Bambu3mfPackager.packageGcode3mfToFile(sliced, objects, out3mf, thumbnailWidth = 128, thumbnailHeight = 128)
                verifyGoldenArchive(label, tc, out3mf, sliced.gcodeMd5Uppercase)
            } finally {
                sliced.deleteGcodeFile()
                out3mf.delete()
            }
        }
    }

    private fun verifyGoldenArchive(label: String, tc: PrinterCase, archiveFile: File, expectedMd5: String) {
        val entries = unzipAll(archiveFile.readBytes())
        val required =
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
        assertEquals("[$label] Missing required OPC entries", required, entries.keys)

        val gcodeBytes = entries.getValue(Bambu3mfFormatConstants.PLATE_1_GCODE_ENTRY_PATH)
        val md5Actual = Bambu3mfPackager.computeMd5HexUpper(gcodeBytes)
        val md5Entry = String(entries.getValue(Bambu3mfFormatConstants.PLATE_1_GCODE_MD5_ENTRY_PATH), Charsets.UTF_8)
        assertEquals("[$label] MD5 entry mismatch vs expected", expectedMd5, md5Entry)
        assertEquals("[$label] MD5 entry mismatch vs gcode bytes", md5Actual, md5Entry)

        val gcodeText = String(gcodeBytes, Charsets.UTF_8)
        verifyGcodeInvariants(label, tc, gcodeText)
        verifySliceInfo(label, tc, entries.getValue(Bambu3mfFormatConstants.SLICE_INFO_ENTRY_PATH))
        verifyProjectSettings(label, tc, entries.getValue(Bambu3mfFormatConstants.PROJECT_SETTINGS_ENTRY_PATH))

        val png = PngTestDecoder.decodeAndVerify(entries.getValue(Bambu3mfFormatConstants.PLATE_1_THUMBNAIL_ENTRY_PATH))
        assertEquals("[$label] PNG width", 128, png.width)
        assertEquals("[$label] PNG height", 128, png.height)
        assertTrue("[$label] PNG pixels must be non-uniform", png.rgbaPixels.toSet().size > 15)
    }

    private fun verifyGcodeInvariants(label: String, tc: PrinterCase, gcodeText: String) {
        val printer = tc.printer
        assertFalse("[$label] Must contain zero '; HOTEND_SELECT' comments", gcodeText.contains("; HOTEND_SELECT"))

        val m620HotendRegex = Regex("""^M620\s+S\d+A\s+H([01])\b""")
        val toolHotendRegex = Regex("""^T\d+\s+H([01])\b""")
        val moveCoordRegex = Regex("""([XYZE])(-?\d+(?:\.\d+)?)""")
        val heaterRegex = Regex("""^(M104|M109|M140|M190|M141|M191)\s+S(-?\d+(?:\.\d+)?)""")

        var activeHotend = if (tc.hotendMode == HotendMode.RIGHT) 1 else 0
        val seenM620Hotends = mutableSetOf<Int>()
        val seenToolHotends = mutableSetOf<Int>()
        var sawM141S0 = false
        val tol = 0.05

        for (rawLine in gcodeText.lineSequence()) {
            val line = rawLine.substringBefore(';').trim()
            if (line.isEmpty()) continue

            m620HotendRegex.find(line)?.let { seenM620Hotends += it.groupValues[1].toInt() }
            toolHotendRegex.find(line)?.let { match ->
                val h = match.groupValues[1].toInt()
                seenToolHotends += h
                activeHotend = h
            }

            heaterRegex.find(line)?.let { match ->
                val cmd = match.groupValues[1]
                val temp = match.groupValues[2].toDouble()
                when (cmd) {
                    "M104", "M109" ->
                        assertTrue("[$label] $cmd S$temp exceeds maxNozzle ${printer.maxNozzleTempC}", temp <= printer.maxNozzleTempC + tol)
                    "M140", "M190" ->
                        assertTrue("[$label] $cmd S$temp exceeds maxBed ${printer.maxBedTempC}", temp <= printer.maxBedTempC + tol)
                    "M141", "M191" -> {
                        if (!printer.hasActiveChamber) {
                            assertEquals("[$label] Passive printer must emit $cmd S0", 0.0, temp, 1e-6)
                            if (cmd == "M141") sawM141S0 = true
                        } else {
                            assertTrue(
                                "[$label] $cmd S$temp exceeds maxChamber ${printer.maxChamberTempC}",
                                temp <= printer.maxChamberTempC + tol,
                            )
                        }
                    }
                }
            }

            if (line.startsWith("G0 ") || line.startsWith("G1 ")) {
                val coords = moveCoordRegex.findAll(line).associate { it.groupValues[1] to it.groupValues[2].toDouble() }
                val hasExtrusion = (coords["E"] ?: 0.0) > 0.0
                if (hasExtrusion) {
                    val x = coords["X"]
                    val y = coords["Y"]
                    val z = coords["Z"]
                    if (x != null) {
                        val hotendBounds = printer.effectiveBoundsForHotendIndex(activeHotend, tc.hotendMode)
                        assertTrue("[$label] X=$x exceeds printableWidth ${printer.printableWidthMm}", x <= printer.printableWidthMm + tol)
                        assertTrue(
                            "[$label] X=$x outside hotend H$activeHotend bounds $hotendBounds",
                            x in (hotendBounds.min.x - tol)..(hotendBounds.max.x + tol),
                        )
                    }
                    if (y != null) {
                        assertTrue("[$label] Y=$y outside [0, ${printer.printableDepthMm}]", y in -tol..(printer.printableDepthMm + tol))
                    }
                    if (z != null) {
                        assertTrue("[$label] Z=$z outside [0, ${printer.printableHeightMm}]", z in -tol..(printer.printableHeightMm + tol))
                    }
                }
            }
        }

        if (!printer.hasActiveChamber) {
            assertTrue("[$label] Passive-chamber printer must explicitly emit M141 S0", sawM141S0)
        }
        if (tc.dualObjects) {
            assertEquals("[$label] Dual print must emit M620 S<n>A H<h> for both hotends", setOf(0, 1), seenM620Hotends)
            assertEquals("[$label] Dual print must emit T<n> H<h> for both hotends", setOf(0, 1), seenToolHotends)
        }
    }

    private fun verifySliceInfo(label: String, tc: PrinterCase, bytes: ByteArray) {
        val doc = parseXml(bytes)
        val meta = elementList(doc, "metadata").associate { it.getAttribute("key") to it.getAttribute("value") }
        assertEquals("[$label] printer_model_id", tc.printer.bambuModelId, meta["printer_model_id"])
        assertEquals("[$label] gcode_file", Bambu3mfFormatConstants.PLATE_1_GCODE_ENTRY_PATH, meta["gcode_file"])
        val filaments = elementList(doc, "filament")
        assertTrue("[$label] slice_info must list >= 1 filament", filaments.isNotEmpty())
        for (f in filaments) {
            val id = f.getAttribute("id").toInt()
            assertTrue("[$label] Filament id must be 1-based, got $id", id >= 1)
        }
    }

    private fun verifyProjectSettings(label: String, tc: PrinterCase, bytes: ByteArray) {
        val json = Json.parseToJsonElement(String(bytes, Charsets.UTF_8)).jsonObject
        assertEquals("[$label] printer_model_id", tc.printer.bambuModelId, json["printer_model_id"]?.jsonPrimitive?.content)
        val nozzleTemp = json["nozzle_temperature"]?.jsonArray?.get(0)?.jsonPrimitive?.content?.toInt() ?: -1
        val bedTemp = json["textured_plate_temp"]?.jsonArray?.get(0)?.jsonPrimitive?.content?.toInt() ?: -1
        val chamberTemp = json["chamber_temperature"]?.jsonArray?.get(0)?.jsonPrimitive?.content?.toInt() ?: -1
        assertTrue("[$label] nozzle_temperature=$nozzleTemp", nozzleTemp in 0..tc.printer.maxNozzleTempC)
        assertTrue("[$label] textured_plate_temp=$bedTemp", bedTemp in 0..tc.printer.maxBedTempC)
        val expectedMaxChamber = if (tc.printer.hasActiveChamber) tc.printer.maxChamberTempC else 0
        assertTrue("[$label] chamber_temperature=$chamberTemp", chamberTemp in 0..expectedMaxChamber)
    }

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
}
