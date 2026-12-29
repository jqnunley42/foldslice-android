package com.foldslice.slicercore.model

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.roundToLong

class ModelPresetsTest {
    @Test
    fun `all 8 built-in Bambu Lab printers are registered with accurate H2C specifications`() {
        assertEquals(8, BuiltInPrinters.ALL.size)
        assertEquals(
            8,
            BuiltInPrinters.ALL
                .map { it.id }
                .toSet()
                .size,
        )
        assertEquals(
            8,
            BuiltInPrinters.ALL
                .map { it.bambuModelId }
                .toSet()
                .size,
        )

        val h2c = BuiltInPrinters.H2C
        assertEquals(h2c, BuiltInPrinters.DEFAULT)
        assertEquals("bambu_h2c", h2c.id)
        assertEquals("O1C", h2c.bambuModelId)
        assertEquals(325.0, h2c.printableWidthMm, 1e-6)
        assertEquals(320.0, h2c.printableDepthMm, 1e-6)
        assertEquals(325.0, h2c.printableHeightMm, 1e-6)
        assertEquals(305.0, h2c.rightNozzleWidthMm, 1e-6)
        assertEquals(300.0, h2c.dualOverlapWidthMm, 1e-6)
        assertEquals(25.0, h2c.dualOverlapOffsetXMm, 1e-6)
        assertEquals(listOf(0.2, 0.4, 0.6, 0.8), h2c.supportedNozzlesMm)
        assertEquals(350, h2c.maxNozzleTempC)
        assertEquals(120, h2c.maxBedTempC)
        assertEquals(65, h2c.maxChamberTempC)
        assertTrue(h2c.hasActiveChamber)
        assertTrue(h2c.isDualNozzle)
        assertTrue(h2c.supportsVortek)

        val leftBounds = h2c.effectivePrintableBounds(HotendMode.LEFT)
        assertEquals(325.0, leftBounds.sizeX, 1e-6)
        assertEquals(0.0, leftBounds.min.x, 1e-6)

        val rightBounds = h2c.effectivePrintableBounds(HotendMode.RIGHT)
        assertEquals(300.0, rightBounds.sizeX, 1e-6)
        assertEquals(25.0, rightBounds.min.x, 1e-6)
        assertEquals(325.0, rightBounds.max.x, 1e-6)
        assertTrue(rightBounds.max.x <= h2c.printableWidthMm)

        val dualBounds = h2c.effectivePrintableBounds(HotendMode.DUAL)
        assertEquals(300.0, dualBounds.sizeX, 1e-6)
        assertEquals(25.0, dualBounds.min.x, 1e-6)
        assertEquals(325.0, dualBounds.max.x, 1e-6)

        val h2d = BuiltInPrinters.H2D
        val h2dRight = h2d.effectivePrintableBounds(HotendMode.RIGHT)
        assertEquals(25.0, h2dRight.min.x, 1e-6)
        assertEquals(325.0, h2dRight.max.x, 1e-6)
        assertEquals(300.0, h2dRight.sizeX, 1e-6)

        assertEquals(leftBounds, h2c.effectiveBoundsForHotendIndex(0, HotendMode.DUAL))
        assertEquals(rightBounds, h2c.effectiveBoundsForHotendIndex(1, HotendMode.DUAL))
        assertEquals(rightBounds, h2c.effectiveBoundsForHotendIndex(0, HotendMode.RIGHT))
        assertEquals(leftBounds, h2c.effectiveBoundsForHotendIndex(1, HotendMode.LEFT))
        assertEquals(
            BuiltInPrinters.X1C.effectivePrintableBounds(HotendMode.SINGLE),
            BuiltInPrinters.X1C.effectiveBoundsForHotendIndex(1, HotendMode.DUAL),
        )

        assertTrue(BuiltInPrinters.H2C.defaultHardenedNozzle)
        assertTrue(BuiltInPrinters.H2D.defaultHardenedNozzle)
        assertTrue(BuiltInPrinters.H2S.defaultHardenedNozzle)
        assertTrue(BuiltInPrinters.X1C.defaultHardenedNozzle)
        assertFalse(BuiltInPrinters.P1S.defaultHardenedNozzle)
        assertFalse(BuiltInPrinters.P1P.defaultHardenedNozzle)
        assertFalse(BuiltInPrinters.A1.defaultHardenedNozzle)
        assertFalse(BuiltInPrinters.A1_MINI.defaultHardenedNozzle)

        assertNotNull(BuiltInPrinters.byBambuModelId("O1D"))
        assertNotNull(BuiltInPrinters.byBambuModelId("O1S"))
        assertNotNull(BuiltInPrinters.byBambuModelId("BL-P001"))
        assertNotNull(BuiltInPrinters.byBambuModelId("C12"))
        assertNotNull(BuiltInPrinters.byBambuModelId("C11"))
        assertNotNull(BuiltInPrinters.byBambuModelId("N2S"))
        assertNotNull(BuiltInPrinters.byBambuModelId("N1"))
    }

    @Test
    fun `all 8 built-in filaments have valid physical and thermal parameters`() {
        assertEquals(8, BuiltInFilaments.ALL.size)
        assertEquals(
            8,
            BuiltInFilaments.ALL
                .map { it.id }
                .toSet()
                .size,
        )

        val hexRegex = Regex("^#[0-9A-Fa-f]{6}$")
        for (filament in BuiltInFilaments.ALL) {
            assertTrue("Invalid color hex for ${filament.id}", hexRegex.matches(filament.colorHex))
            assertTrue(filament.densityGPerCm3 in 0.9..1.6)
            assertTrue(filament.costPerKgUsd > 0.0)
            assertTrue(filament.nozzleTempFirstLayerC in 180..350)
            assertTrue(filament.nozzleTempOtherLayersC in 180..350)
            assertTrue(filament.maxVolumetricFlowMm3PerS in 2.0..40.0)
            assertEquals(PlateType.entries.size, filament.bedTempByPlateC.size)
        }

        assertTrue(BuiltInFilaments.PETG_CF.requiresHardenedNozzle)
        assertTrue(BuiltInFilaments.PA6_CF.requiresHardenedNozzle)
        assertFalse(BuiltInFilaments.PLA.requiresHardenedNozzle)
        assertFalse(BuiltInFilaments.TPU_FOR_AMS.requiresHardenedNozzle)
    }

    @Test
    fun `layer heights and line widths scale proportionally across 0_2 0_4 0_6 and 0_8mm nozzles`() {
        assertEquals(listOf(0.04, 0.06, 0.08, 0.10, 0.14), SlicerConfig.supportedLayerHeightsMm(0.2))
        assertEquals(listOf(0.08, 0.12, 0.16, 0.20, 0.28), SlicerConfig.supportedLayerHeightsMm(0.4))
        assertEquals(listOf(0.12, 0.18, 0.24, 0.30, 0.42), SlicerConfig.supportedLayerHeightsMm(0.6))
        assertEquals(listOf(0.16, 0.24, 0.32, 0.40, 0.56), SlicerConfig.supportedLayerHeightsMm(0.8))

        val cfg02 = SlicerConfig.fromPresets(nozzleDiameterMm = 0.2)
        val cfg04 = SlicerConfig.fromPresets(nozzleDiameterMm = 0.4)
        val cfg06 = SlicerConfig.fromPresets(nozzleDiameterMm = 0.6)
        val cfg08 = SlicerConfig.fromPresets(nozzleDiameterMm = 0.8)

        assertEquals(0.10, cfg02.layerHeightMm, 1e-6)
        assertEquals(0.20, cfg04.layerHeightMm, 1e-6)
        assertEquals(0.30, cfg06.layerHeightMm, 1e-6)
        assertEquals(0.40, cfg08.layerHeightMm, 1e-6)

        assertEquals(0.21, cfg02.defaultLineWidthMm, 1e-6)
        assertEquals(0.42, cfg04.defaultLineWidthMm, 1e-6)
        assertEquals(0.63, cfg06.defaultLineWidthMm, 1e-6)
        assertEquals(0.84, cfg08.defaultLineWidthMm, 1e-6)
    }

    @Test
    fun `chamber and bed temperatures clamp strictly to printer hardware capabilities`() {
        val passivePrinters =
            listOf(
                BuiltInPrinters.X1C,
                BuiltInPrinters.P1S,
                BuiltInPrinters.P1P,
                BuiltInPrinters.A1,
                BuiltInPrinters.A1_MINI,
            )
        for (printer in passivePrinters) {
            val pcConfig = SlicerConfig.fromPresets(printer = printer, filament = BuiltInFilaments.PC)
            assertEquals("Passive chamber printer ${printer.id} must force chamberTempC=0", 0, pcConfig.chamberTempC)
            assertEquals(HotendMode.SINGLE, pcConfig.hotendMode)
        }

        val a1MiniPc =
            SlicerConfig.fromPresets(
                printer = BuiltInPrinters.A1_MINI,
                filament = BuiltInFilaments.PC,
                plateType = PlateType.ENGINEERING_PLATE,
            )
        assertEquals(80, a1MiniPc.bedTempFirstLayerC)
        assertEquals(80, a1MiniPc.bedTempOtherLayersC)

        val h2cPc = SlicerConfig.fromPresets(printer = BuiltInPrinters.H2C, filament = BuiltInFilaments.PC)
        assertEquals(65, h2cPc.chamberTempC)

        val extremeFilament =
            BuiltInFilaments.PC.copy(
                nozzleTempFirstLayerC = 400,
                nozzleTempOtherLayersC = 390,
                targetChamberTempC = 90,
            )
        val clampedH2c = SlicerConfig.fromPresets(printer = BuiltInPrinters.H2C, filament = extremeFilament)
        assertEquals(350, clampedH2c.nozzleTempFirstLayerC)
        assertEquals(350, clampedH2c.nozzleTempOtherLayersC)
        assertEquals(65, clampedH2c.chamberTempC)
    }

    @Test
    fun `modifiedKeys and resetSetting track and restore advanced overrides accurately`() {
        val baseline =
            SlicerConfig.fromPresets(
                printer = BuiltInPrinters.H2C,
                filament = BuiltInFilaments.ASA,
            )
        assertTrue(baseline.modifiedKeys(baseline).isEmpty())

        val customized =
            baseline.copy(
                layerHeightMm = 0.16,
                wallLoops = 5,
                outerWallSpeedMmPerS = 140.0,
                supportMode = SupportMode.TREE,
                chamberTempC = 55,
                customStartGcode = "M117 FoldSlice",
            )

        val expectedModified =
            setOf(
                SettingKey.LAYER_HEIGHT_MM,
                SettingKey.WALL_LOOPS,
                SettingKey.OUTER_WALL_SPEED_MM_PER_S,
                SettingKey.SUPPORT_MODE,
                SettingKey.CHAMBER_TEMP_C,
                SettingKey.CUSTOM_START_GCODE,
            )
        assertEquals(expectedModified, customized.modifiedKeys(baseline))

        var restored = customized
        for (key in expectedModified) {
            restored = restored.resetSetting(key, baseline)
        }
        assertTrue(restored.modifiedKeys(baseline).isEmpty())
        assertEquals(baseline, restored)

        val jsonRoundTrip = Json.decodeFromString<SlicerConfig>(Json.encodeToString(customized))
        assertEquals(customized, jsonRoundTrip)
    }

    @Test
    fun `DemoMeshes are watertight closed manifolds with accurate bounds and overhang slopes`() {
        val cube = DemoMeshes.calibrationCube20mm()
        assertEquals(12, cube.triangleCount)
        assertEquals(20.0, cube.bounds.sizeX, 1e-6)
        assertEquals(20.0, cube.bounds.sizeY, 1e-6)
        assertEquals(20.0, cube.bounds.sizeZ, 1e-6)
        assertEquals(0.0, cube.bounds.min.z, 1e-6)
        assertEquals(20.0, cube.bounds.max.z, 1e-6)
        assertWatertightClosedManifold(cube, expectedMinVolumeMm3 = 7_999.0)

        val arch = DemoMeshes.overhangTestArch()
        assertTrue(arch.triangleCount >= 100)
        assertEquals(0.0, arch.bounds.min.z, 1e-6)
        assertEquals(30.0, arch.bounds.max.z, 1e-6)
        assertWatertightClosedManifold(arch, expectedMinVolumeMm3 = 5_000.0)

        // Verify downward-facing overhang normals exist between 30 deg and 65 deg from vertical
        val overhangAnglesFromVerticalDeg =
            arch.triangles
                .filter { it.unitNormal.z < -1e-3 && it.unitNormal.z > -0.999 }
                .map { tri ->
                    // For a face inclined by alpha from vertical, |n.z| = sin(alpha) -> alpha = 90 - acos(|n.z|)
                    val angleFromDownDeg = acos((-tri.unitNormal.z).coerceIn(0.0, 1.0)) * 180.0 / PI
                    90.0 - angleFromDownDeg
                }
        assertTrue(overhangAnglesFromVerticalDeg.any { it in 29.5..30.5 })
        assertTrue(overhangAnglesFromVerticalDeg.any { it in 44.5..45.5 })
        assertTrue(overhangAnglesFromVerticalDeg.any { it in 64.5..65.5 })

        val cylinder = DemoMeshes.hollowCylinder()
        assertEquals(256, cylinder.triangleCount)
        assertEquals(0.0, cylinder.bounds.min.z, 1e-6)
        assertEquals(30.0, cylinder.bounds.max.z, 1e-6)
        assertEquals(30.0, cylinder.bounds.sizeX, 1e-3)
        assertEquals(30.0, cylinder.bounds.sizeY, 1e-3)
        assertWatertightClosedManifold(cylinder, expectedMinVolumeMm3 = 10_000.0)

        val placed =
            PlateObject(
                id = "obj-1",
                name = "Placed Cube",
                mesh = cube,
                transform = BuiltInPrinters.H2C.defaultSpawnTransform(HotendMode.DUAL),
            )
        assertTrue(placed.worldBounds().isWithin(BuiltInPrinters.H2C, HotendMode.DUAL))
    }

    private data class QuantizedVertex(val qx: Long, val qy: Long, val qz: Long) {
        constructor(v: Vec3) : this(
            qx = (v.x * 1_000_000.0).roundToLong(),
            qy = (v.y * 1_000_000.0).roundToLong(),
            qz = (v.z * 1_000_000.0).roundToLong(),
        )
    }

    private fun assertWatertightClosedManifold(mesh: Mesh3D, expectedMinVolumeMm3: Double) {
        val directedEdges = mutableMapOf<Pair<QuantizedVertex, QuantizedVertex>, Int>()
        var signedVolumeTimesSix = 0.0

        for (tri in mesh.triangles) {
            assertTrue("Non-positive triangle area in ${mesh.name}", tri.area > 1e-8)
            assertEquals(1.0, tri.unitNormal.length, 1e-6)

            val q0 = QuantizedVertex(tri.v0)
            val q1 = QuantizedVertex(tri.v1)
            val q2 = QuantizedVertex(tri.v2)
            for (edge in listOf(q0 to q1, q1 to q2, q2 to q0)) {
                directedEdges[edge] = (directedEdges[edge] ?: 0) + 1
            }

            signedVolumeTimesSix += tri.v0.dot(tri.v1.cross(tri.v2))
        }

        for ((edge, count) in directedEdges) {
            val reverse = edge.second to edge.first
            assertEquals(
                "Unmatched or non-manifold edge $edge in ${mesh.name}",
                count,
                directedEdges[reverse] ?: 0,
            )
        }

        val signedVolume = signedVolumeTimesSix / 6.0
        assertTrue(
            "Expected positive outward-oriented volume >= $expectedMinVolumeMm3 for ${mesh.name}, got $signedVolume",
            signedVolume >= expectedMinVolumeMm3,
        )
    }
}
