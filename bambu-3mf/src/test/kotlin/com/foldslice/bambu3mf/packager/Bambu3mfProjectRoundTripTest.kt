package com.foldslice.bambu3mf.packager

import com.foldslice.bambu3mf.Bambu3mfFormatConstants
import com.foldslice.bambu3mf.thumbnail.PngTestDecoder
import com.foldslice.slicercore.engine.FoldSliceEngine
import com.foldslice.slicercore.model.AmsSlotConfig
import com.foldslice.slicercore.model.BuiltInFilaments
import com.foldslice.slicercore.model.BuiltInPrinters
import com.foldslice.slicercore.model.DemoMeshes
import com.foldslice.slicercore.model.HotendMode
import com.foldslice.slicercore.model.PlateObject
import com.foldslice.slicercore.model.SeamPosition
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.SlicerException
import com.foldslice.slicercore.model.Transform3D
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory

class Bambu3mfProjectRoundTripTest {
    @Test
    fun roundTripsTwoPlateProjectPreservingGeometryTransformsSlotsHotendsAndConfig() {
        val config = buildRoundTripConfig()
        val sharedCube =
            PlateObject(
                id = "cube-shared",
                name = "Shared Cube",
                mesh = DemoMeshes.calibrationCube20mm(),
                transform = Transform3D(110.0, 140.0, 0.0, 0.0, 0.0, 30.0, 60.0, 60.0, 40.0),
                amsSlot1Based = 1,
                hotendIndex = 0,
            )
        val rightObj =
            PlateObject(
                id = "cyl-right",
                name = "Right Nozzle Cylinder",
                mesh = DemoMeshes.hollowCylinder(),
                transform = Transform3D(210.0, 160.0, 0.0, 0.0, 0.0, 15.0, 50.0, 50.0, 25.0),
                amsSlot1Based = 2,
                hotendIndex = 1,
            )
        val plate2Obj = sharedCube.copy(transform = Transform3D(160.0, 180.0, 0.0, 0.0, 0.0, 45.0, 100.0, 100.0, 100.0))
        val plate2Extra =
            PlateObject(
                id = "arch-p2",
                name = "Unsliced Arch",
                mesh = DemoMeshes.overhangTestArch(),
                transform = Transform3D(translationX = 220.0, translationY = 120.0, translationZ = 0.0),
                amsSlot1Based = 3,
                hotendIndex = 1,
            )

        val slicedPlate1 = FoldSliceEngine().slice("Plate One", listOf(sharedCube, rightObj), config)
        val projectFile = File.createTempFile("foldslice_project_", ".gcode.3mf")
        try {
            val plates =
                listOf(
                    PackagedPlateInput(1, "Plate One", slicedPlate1, listOf(sharedCube, rightObj)),
                    PackagedPlateInput(2, "Plate Two (Unsliced)", null, listOf(plate2Obj, plate2Extra)),
                )
            Bambu3mfPackager.packageProjectToFile(plates, config, projectFile, thumbnailWidth = 128, thumbnailHeight = 128)
            verifyTwoPlateArchiveLayout(projectFile)

            val reopened = FileInputStream(projectFile).use { Bambu3mfProjectReader.readProject(it) }
            assertTrue("Expected zero reopen warnings: ${reopened.warnings}", reopened.warnings.isEmpty())
            assertEquals(2, reopened.plates.size)

            assertEquals(1, reopened.plates[0].plateIndex1Based)
            assertEquals("Plate One", reopened.plates[0].plateName)
            assertEquals(2, reopened.plates[0].objects.size)
            assertObjectMatches(sharedCube, reopened.plates[0].objects[0])
            assertObjectMatches(rightObj, reopened.plates[0].objects[1])

            assertEquals(2, reopened.plates[1].plateIndex1Based)
            assertEquals("Plate Two (Unsliced)", reopened.plates[1].plateName)
            assertEquals(2, reopened.plates[1].objects.size)
            assertObjectMatches(plate2Obj, reopened.plates[1].objects[0])
            assertObjectMatches(plate2Extra, reopened.plates[1].objects[1])

            assertRoundTripConfigMatches(config, reopened.config)
        } finally {
            slicedPlate1.deleteGcodeFile()
            projectFile.delete()
        }
    }

    private fun buildRoundTripConfig(): SlicerConfig {
        val amsSlots =
            listOf(
                AmsSlotConfig(1, filamentPresetId = BuiltInFilaments.PLA.id, assignedHotendIndex = 0, pressureAdvanceOverrideK = 0.0315),
                AmsSlotConfig(2, filamentPresetId = BuiltInFilaments.PETG.id, assignedHotendIndex = 1, pressureAdvanceOverrideK = 0.048),
                AmsSlotConfig(3, filamentPresetId = BuiltInFilaments.ASA.id, assignedHotendIndex = 1, pressureAdvanceOverrideK = null),
            )
        return SlicerConfig
            .fromPresets(
                printer = BuiltInPrinters.H2C,
                filament = BuiltInFilaments.PLA,
                hotendMode = HotendMode.DUAL,
                layerHeightMm = 0.28,
                activeAmsSlot1Based = 1,
                amsSlots = amsSlots,
            ).copy(
                nozzleIsHardened = true,
                seamPosition = SeamPosition.SCARF,
                scarfSeamLengthMm = 18.0,
                arachneThinWallsEnabled = false,
                gapFillEnabled = false,
                bridgeFlowRatio = 0.84,
                bridgeSpeedMmPerS = 42.0,
                bridgeFanPercent = 85,
                overhangSlowdownEnabled = false,
                layerTempOverridesC = mapOf(2 to 215, 5 to 210),
                layerPaOverridesK = mapOf(2 to 0.025, 5 to 0.045),
                layerMaxVolumetricOverridesMm3PerS = mapOf(2 to 10.0, 5 to 18.0),
                primeTowerEnabled = false,
            )
    }

    private fun verifyTwoPlateArchiveLayout(projectFile: File) {
        val entries = unzipAll(projectFile.readBytes())
        assertTrue(Bambu3mfFormatConstants.plateGcodeEntryPath(1) in entries)
        assertTrue(Bambu3mfFormatConstants.plateGcodeMd5EntryPath(1) in entries)
        assertTrue(Bambu3mfFormatConstants.plateThumbnailEntryPath(1) in entries)
        assertFalse(Bambu3mfFormatConstants.plateGcodeEntryPath(2) in entries)
        assertFalse(Bambu3mfFormatConstants.plateGcodeMd5EntryPath(2) in entries)
        assertTrue(Bambu3mfFormatConstants.plateThumbnailEntryPath(2) in entries)

        val thumb2 = PngTestDecoder.decodeAndVerify(entries.getValue(Bambu3mfFormatConstants.plateThumbnailEntryPath(2)))
        assertEquals(128, thumb2.width)
        assertEquals(128, thumb2.height)
        assertTrue(thumb2.rgbaPixels.toSet().size > 20)

        val modelDoc = parseXml(entries.getValue(Bambu3mfFormatConstants.MODEL_ENTRY_PATH))
        assertEquals(3, elementList(modelDoc, "object").size)
        assertEquals(4, elementList(modelDoc, "item").size)

        val sliceInfoDoc = parseXml(entries.getValue(Bambu3mfFormatConstants.SLICE_INFO_ENTRY_PATH))
        assertEquals(1, elementList(sliceInfoDoc, "plate").size)
    }

    private fun assertRoundTripConfigMatches(expected: SlicerConfig, actual: SlicerConfig) {
        assertEquals(true, actual.nozzleIsHardened)
        assertEquals(SeamPosition.SCARF, actual.seamPosition)
        assertEquals(18.0, actual.scarfSeamLengthMm, 1e-6)
        assertEquals(false, actual.arachneThinWallsEnabled)
        assertEquals(false, actual.gapFillEnabled)
        assertEquals(0.84, actual.bridgeFlowRatio, 1e-6)
        assertEquals(42.0, actual.bridgeSpeedMmPerS, 1e-6)
        assertEquals(85, actual.bridgeFanPercent)
        assertEquals(false, actual.overhangSlowdownEnabled)
        assertEquals(0.0315, requireNotNull(actual.amsSlots[0].pressureAdvanceOverrideK), 1e-6)
        assertEquals(0.048, requireNotNull(actual.amsSlots[1].pressureAdvanceOverrideK), 1e-6)
        assertEquals(null, actual.amsSlots[2].pressureAdvanceOverrideK)
        assertEquals(expected.layerTempOverridesC, actual.layerTempOverridesC)
        assertEquals(expected.layerPaOverridesK, actual.layerPaOverridesK)
        assertEquals(expected.layerMaxVolumetricOverridesMm3PerS, actual.layerMaxVolumetricOverridesMm3PerS)
    }

    @Test
    fun fallsBackToOrcaKeysAndPaOverridesWhenFoldSliceSnapshotMissing() {
        val printer = BuiltInPrinters.H2C
        val config =
            SlicerConfig
                .fromPresets(
                    printer = printer,
                    filament = BuiltInFilaments.PLA,
                    amsSlots =
                    listOf(
                        AmsSlotConfig(1, filamentPresetId = BuiltInFilaments.PLA.id, pressureAdvanceOverrideK = 0.0375),
                        AmsSlotConfig(2, filamentPresetId = BuiltInFilaments.PETG.id, pressureAdvanceOverrideK = null),
                    ),
                ).copy(
                    seamPosition = SeamPosition.SCARF,
                    arachneThinWallsEnabled = false,
                    bridgeFlowRatio = 0.88,
                )
        val cube = PlateObject("c1", "Cube", DemoMeshes.calibrationCube20mm(), printer.defaultSpawnTransform())
        val rawOut = ByteArrayOutputStream()
        Bambu3mfPackager.packageProject(
            plates = listOf(PackagedPlateInput(1, "Fallback", null, listOf(cube))),
            baseConfig = config,
            outputStream = rawOut,
            thumbnailWidth = 64,
            thumbnailHeight = 64,
        )
        // Strip foldslice_config_json to exercise Orca fallback decoding
        val strippedZip = ByteArrayOutputStream()
        val entries = unzipAll(rawOut.toByteArray())
        ZipOutputStream(strippedZip).use { zos ->
            for ((path, data) in entries) {
                val payload =
                    if (path == Bambu3mfFormatConstants.PROJECT_SETTINGS_ENTRY_PATH) {
                        val obj = Json.parseToJsonElement(String(data, Charsets.UTF_8)).jsonObject
                        JsonObject(obj - Bambu3mfPackager.FOLDSLICE_CONFIG_JSON_KEY).toString().toByteArray(Charsets.UTF_8)
                    } else {
                        data
                    }
                zos.putNextEntry(ZipEntry(path))
                zos.write(payload)
                zos.closeEntry()
            }
        }
        val reopened = Bambu3mfProjectReader.readProject(ByteArrayInputStream(strippedZip.toByteArray()))
        assertTrue("Expected zero warnings on Orca fallback: ${reopened.warnings}", reopened.warnings.isEmpty())
        assertEquals(SeamPosition.SCARF, reopened.config.seamPosition)
        assertEquals(false, reopened.config.arachneThinWallsEnabled)
        assertEquals(0.88, reopened.config.bridgeFlowRatio, 1e-6)
        assertEquals(0.0375, requireNotNull(reopened.config.amsSlots[0].pressureAdvanceOverrideK), 1e-6)
    }

    @Test
    fun rejectsZipSlipXxeZipBombAndCorruptArchives() {
        val zipSlipBytes = zipOf("../evil.model" to "<model/>".toByteArray(Charsets.UTF_8))
        assertThrows(SlicerException.ZipPathTraversal::class.java) {
            Bambu3mfProjectReader.readProject(ByteArrayInputStream(zipSlipBytes))
        }

        val xxeModelBytes =
            zipOf(
                Bambu3mfFormatConstants.MODEL_ENTRY_PATH to
                    """<?xml version="1.0"?><!DOCTYPE foo [<!ENTITY xxe SYSTEM "file:///etc/passwd">]><model>&xxe;</model>"""
                        .toByteArray(Charsets.UTF_8),
            )
        assertThrows(SlicerException.MalformedFormat::class.java) {
            Bambu3mfProjectReader.readProject(ByteArrayInputStream(xxeModelBytes))
        }

        val xxeSettingsBytes =
            zipOf(
                Bambu3mfFormatConstants.MODEL_ENTRY_PATH to
                    """<?xml version="1.0"?><model unit="millimeter"><resources/><build/></model>""".toByteArray(Charsets.UTF_8),
                Bambu3mfFormatConstants.MODEL_SETTINGS_ENTRY_PATH to
                    """<?xml version="1.0"?><!DOCTYPE cfg [<!ENTITY e "boom">]><config/>""".toByteArray(Charsets.UTF_8),
            )
        assertThrows(SlicerException.MalformedFormat::class.java) {
            Bambu3mfProjectReader.readProject(ByteArrayInputStream(xxeSettingsBytes))
        }

        val bombPayload = ByteArray(4 * 1024 * 1024)
        val bombBytes = zipOf(Bambu3mfFormatConstants.MODEL_ENTRY_PATH to bombPayload)
        assertThrows(SlicerException.ZipBombDetected::class.java) {
            Bambu3mfProjectReader.readProject(ByteArrayInputStream(bombBytes))
        }

        assertThrows(SlicerException.MalformedFormat::class.java) {
            Bambu3mfProjectReader.readProject(ByteArrayInputStream("not a zip archive".toByteArray(Charsets.UTF_8)))
        }
    }

    private fun assertObjectMatches(expected: PlateObject, actual: PlateObject) {
        assertEquals(expected.id, actual.id)
        assertEquals(expected.name, actual.name)
        assertEquals(expected.amsSlot1Based, actual.amsSlot1Based)
        assertEquals(expected.hotendIndex, actual.hotendIndex)
        assertEquals(expected.mesh.triangleCount, actual.mesh.triangleCount)
        assertEquals(expected.mesh.bounds.min.x, actual.mesh.bounds.min.x, 1e-4)
        assertEquals(expected.mesh.bounds.min.y, actual.mesh.bounds.min.y, 1e-4)
        assertEquals(expected.mesh.bounds.min.z, actual.mesh.bounds.min.z, 1e-4)
        assertEquals(expected.mesh.bounds.max.x, actual.mesh.bounds.max.x, 1e-4)
        assertEquals(expected.mesh.bounds.max.y, actual.mesh.bounds.max.y, 1e-4)
        assertEquals(expected.mesh.bounds.max.z, actual.mesh.bounds.max.z, 1e-4)
        assertEquals(expected.transform.translationX, actual.transform.translationX, 1e-4)
        assertEquals(expected.transform.translationY, actual.transform.translationY, 1e-4)
        assertEquals(expected.transform.translationZ, actual.transform.translationZ, 1e-4)
        assertEquals(expected.transform.rotationXDeg, actual.transform.rotationXDeg, 1e-3)
        assertEquals(expected.transform.rotationYDeg, actual.transform.rotationYDeg, 1e-3)
        assertEquals(expected.transform.rotationZDeg, actual.transform.rotationZDeg, 1e-3)
        assertEquals(expected.transform.scaleXPercent, actual.transform.scaleXPercent, 1e-3)
        assertEquals(expected.transform.scaleYPercent, actual.transform.scaleYPercent, 1e-3)
        assertEquals(expected.transform.scaleZPercent, actual.transform.scaleZPercent, 1e-3)
    }

    private fun zipOf(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            for ((path, payload) in entries) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(payload)
                zos.closeEntry()
            }
        }
        return out.toByteArray()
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
