package com.foldslice.slicercore.engine

import com.foldslice.slicercore.gcode.CustomGcodeValidator
import com.foldslice.slicercore.model.BuiltInFilaments
import com.foldslice.slicercore.model.BuiltInPrinters
import com.foldslice.slicercore.model.DemoMeshes
import com.foldslice.slicercore.model.HotendMode
import com.foldslice.slicercore.model.InfillPattern
import com.foldslice.slicercore.model.MoveType
import com.foldslice.slicercore.model.PlateObject
import com.foldslice.slicercore.model.SlicedPlate
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.SlicerException
import com.foldslice.slicercore.model.SupportMode
import com.foldslice.slicercore.model.Transform3D
import com.foldslice.slicercore.model.WallOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.math.hypot

class FoldSliceEngineTest {
    private val engine = FoldSliceEngine()

    @Test
    fun `slices calibrationCube20mm across all four infill patterns with valid Bambu G-code and bounds`() {
        val printer = BuiltInPrinters.H2C
        val cubeObj =
            PlateObject(
                id = "cube",
                name = "Calib\r\nCube",
                mesh = DemoMeshes.calibrationCube20mm(),
                transform = printer.defaultSpawnTransform(HotendMode.LEFT),
            )

        for (pattern in InfillPattern.entries) {
            val config =
                SlicerConfig
                    .fromPresets(
                        printer = printer,
                        filament = BuiltInFilaments.PLA,
                        layerHeightMm = 0.28,
                    ).copy(infillPattern = pattern, infillDensityPercent = 20)

            val plate = engine.slice("Test\nPlate", listOf(cubeObj), config)
            try {
                assertTrue("Expected layers for $pattern", plate.toolpathBuffer.layerCount > 50)
                assertEquals(plate.toolpathBuffer.layerCount, plate.layerHeightsMm.size)
                assertTrue("Expected positive print time", plate.summary.estimatedTimeSeconds > 60)
                assertTrue("Expected positive grams", plate.summary.totalFilamentGrams > 0.5)
                assertTrue("Expected positive meters", plate.summary.totalFilamentMeters > 0.1)
                assertTrue("Expected positive cost", plate.summary.totalCostUsd > 0.0)
                assertFalse(plate.hasSupports)

                val types = collectMoveTypes(plate)
                assertTrue("Missing OUTER_WALL for $pattern", MoveType.OUTER_WALL in types)
                assertTrue("Missing INNER_WALL for $pattern", MoveType.INNER_WALL in types)
                assertTrue("Missing TOP_BOTTOM_SKIN for $pattern", MoveType.TOP_BOTTOM_SKIN in types)
                assertTrue("Missing SPARSE_INFILL for $pattern", MoveType.SPARSE_INFILL in types)

                val gcode = plate.readGcodeUtf8()
                assertTrue(gcode.contains("; HEADER_BLOCK_START"))
                assertTrue(gcode.contains("; plate_name = Test Plate"))
                assertFalse("CR must be stripped from G-code", gcode.contains('\r'))
                assertFalse("HOTEND_SELECT comment must not be emitted", gcode.contains("; HOTEND_SELECT"))
                assertTrue(gcode.contains("G90"))
                assertTrue(gcode.contains("M83"))
                assertTrue(gcode.contains("M900 K"))
                assertTrue(gcode.contains("M620 S0A H0"))
                assertTrue(gcode.contains("T0 H0"))
                assertTrue(gcode.contains("; CHANGE_LAYER"))
                assertTrue(gcode.contains("; Z_HEIGHT:"))
                assertTrue(gcode.contains("; LAYER_HEIGHT:"))
                assertTrue(gcode.contains("M106 P1 S"))
                assertTrue(gcode.contains("M106 P2 S"))
                assertTrue(gcode.contains("M106 P3 S"))
                assertTrue(gcode.contains("M104 S0"))
                assertTrue(gcode.contains("M140 S0"))
                assertTrue(gcode.contains("M141 S0"))
                assertTrue(gcode.contains("M84"))

                assertAllGcodeMovesInBounds(gcode, printer, HotendMode.LEFT)
            } finally {
                plate.deleteGcodeFile()
            }
        }
    }

    @Test
    fun `hollowCylinder has zero infill or skin segments crossing inside the inner bore`() {
        val printer = BuiltInPrinters.H2C
        val cx = 160.0
        val cy = 160.0
        val cylObj =
            PlateObject(
                id = "cyl",
                name = "Hollow Cylinder",
                mesh = DemoMeshes.hollowCylinder(),
                transform = Transform3D(translationX = cx, translationY = cy, translationZ = 0.0),
            )

        for (pattern in InfillPattern.entries) {
            val config =
                SlicerConfig
                    .fromPresets(
                        printer = printer,
                        filament = BuiltInFilaments.PLA,
                        layerHeightMm = 0.28,
                    ).copy(
                        infillPattern = pattern,
                        infillDensityPercent = 25,
                        wallLoops = 2,
                        adhesionType = com.foldslice.slicercore.model.AdhesionType.NONE,
                    )
            val plate = engine.slice("Cyl-$pattern", listOf(cylObj), config)
            try {
                val buf = plate.toolpathBuffer
                for (layerIdx in 0 until buf.layerCount) {
                    assertHollowCylinderLayerInBounds(buf, layerIdx, pattern, cx, cy)
                }
            } finally {
                plate.deleteGcodeFile()
            }
        }
    }

    private fun assertHollowCylinderLayerInBounds(
        buf: com.foldslice.slicercore.model.ToolpathBuffer,
        layerIdx: Int,
        pattern: InfillPattern,
        cx: Double,
        cy: Double,
    ) {
        val start = buf.startSegmentForLayer(layerIdx)
        val end = buf.endSegmentForLayer(layerIdx)
        for (segIdx in start until end) {
            val moveType = buf.moveTypeAt(segIdx)
            if (moveType != MoveType.SPARSE_INFILL && moveType != MoveType.TOP_BOTTOM_SKIN) {
                continue
            }
            val base = segIdx * 6
            val sx = buf.endpointsMm[base].toDouble()
            val sy = buf.endpointsMm[base + 1].toDouble()
            val ex = buf.endpointsMm[base + 3].toDouble()
            val ey = buf.endpointsMm[base + 4].toDouble()
            for (s in 0..10) {
                val t = s.toDouble() / 10.0
                val r = hypot(sx + (ex - sx) * t - cx, sy + (ey - sy) * t - cy)
                assertTrue("Pattern $pattern crossed inner bore (r=$r) on layer $layerIdx", r >= 10.0)
                assertTrue("Pattern $pattern crossed outer wall (r=$r) on layer $layerIdx", r <= 15.0)
            }
        }
    }

    @Test
    fun `overhangTestArch generates NORMAL and TREE supports respecting Z gap and XY clearance`() {
        val printer = BuiltInPrinters.H2C
        val cx = 160.0
        val cy = 160.0
        val archObj =
            PlateObject(
                id = "arch",
                name = "Overhang Arch",
                mesh = DemoMeshes.overhangTestArch(),
                transform = Transform3D(translationX = cx, translationY = cy, translationZ = 0.0),
            )

        for (mode in listOf(SupportMode.NORMAL, SupportMode.TREE)) {
            val config =
                SlicerConfig
                    .fromPresets(
                        printer = printer,
                        filament = BuiltInFilaments.PLA,
                        layerHeightMm = 0.28,
                        supportMode = mode,
                    ).copy(
                        overhangThresholdDeg = 45.0,
                        supportZDistanceMm = 0.28,
                        supportXySeparationMm = 0.4,
                        supportInterfaceLayers = 2,
                    )
            val plate = engine.slice("Arch-$mode", listOf(archObj), config)
            try {
                assertTrue("Expected hasSupports=true for $mode", plate.hasSupports)
                val buf = plate.toolpathBuffer
                var supportCount = 0
                var maxSupportZ = 0.0f
                for (i in 0 until buf.segmentCount) {
                    if (buf.moveTypeAt(i) == MoveType.SUPPORT) {
                        supportCount += 1
                        val base = i * 6
                        maxSupportZ = maxOf(maxSupportZ, buf.endpointsMm[base + 2], buf.endpointsMm[base + 5])
                    }
                }
                assertTrue("Expected support segments for $mode", supportCount > 0)
                // Overhang bridge ceiling is at ~22.5 mm; with Z gap 0.28 mm, supports must stop strictly below ceiling.
                assertTrue("Supports too close to bridge ceiling: maxSupportZ=$maxSupportZ", maxSupportZ <= 22.35f)
                // Verify supports actually stand on build plate layer 0
                val layer0HasSupport =
                    (buf.startSegmentForLayer(0) until buf.endSegmentForLayer(0)).any { buf.moveTypeAt(it) == MoveType.SUPPORT }
                assertTrue("Expected build-plate support base for $mode", layer0HasSupport)
                assertAllGcodeMovesInBounds(plate.readGcodeUtf8(), printer, HotendMode.LEFT)
            } finally {
                plate.deleteGcodeFile()
            }
        }
    }

    @Test
    fun `clamps thermal commands per printer capability and validates custom G-code`() {
        val cube = DemoMeshes.calibrationCube20mm()
        val x1cConfig =
            SlicerConfig
                .fromPresets(
                    printer = BuiltInPrinters.X1C,
                    filament = BuiltInFilaments.ASA,
                    layerHeightMm = 0.28,
                ).copy(chamberTempC = 60, nozzleTempFirstLayerC = 360, bedTempFirstLayerC = 150)

        val x1cPlate =
            engine.slice(
                "ASA-X1C",
                listOf(PlateObject("c", "Cube", cube, BuiltInPrinters.X1C.defaultSpawnTransform())),
                x1cConfig,
            )
        try {
            assertEquals(0, x1cPlate.summary.peakChamberTempC)
            assertEquals(300, x1cPlate.summary.peakNozzleTempC)
            assertEquals(110, x1cPlate.summary.peakBedTempC)
            assertTrue(x1cPlate.readGcodeUtf8().contains("M141 S0"))
        } finally {
            x1cPlate.deleteGcodeFile()
        }

        val a1MiniPlate =
            engine.slice(
                "ASA-A1Mini",
                listOf(PlateObject("c", "Cube", cube, BuiltInPrinters.A1_MINI.defaultSpawnTransform())),
                SlicerConfig.fromPresets(BuiltInPrinters.A1_MINI, BuiltInFilaments.ASA, layerHeightMm = 0.28).copy(chamberTempC = 60),
            )
        try {
            assertEquals(0, a1MiniPlate.summary.peakChamberTempC)
            assertTrue(a1MiniPlate.readGcodeUtf8().contains("M141 S0"))
            assertEquals(80, a1MiniPlate.summary.peakBedTempC)
        } finally {
            a1MiniPlate.deleteGcodeFile()
        }

        val h2cPlate =
            engine.slice(
                "ASA-H2C",
                listOf(PlateObject("c", "Cube", cube, BuiltInPrinters.H2C.defaultSpawnTransform(HotendMode.LEFT))),
                SlicerConfig.fromPresets(BuiltInPrinters.H2C, BuiltInFilaments.ASA, layerHeightMm = 0.28),
            )
        try {
            assertEquals(60, h2cPlate.summary.peakChamberTempC)
            assertTrue(h2cPlate.readGcodeUtf8().contains("M141 S60"))
        } finally {
            h2cPlate.deleteGcodeFile()
        }

        // CustomGcodeValidator rejects unsafe nozzle/bed/chamber temps and out-of-bounds moves
        assertThrows<SlicerException.MalformedFormat> {
            CustomGcodeValidator.validate("M109 S320", BuiltInPrinters.X1C, HotendMode.SINGLE, "Start")
        }
        assertThrows<SlicerException.MalformedFormat> {
            CustomGcodeValidator.validate("M140 S120", BuiltInPrinters.A1_MINI, HotendMode.SINGLE, "Start")
        }
        assertThrows<SlicerException.MalformedFormat> {
            CustomGcodeValidator.validate("M141 S45", BuiltInPrinters.X1C, HotendMode.SINGLE, "Start")
        }
        assertThrows<SlicerException.OutOfPrintableBounds> {
            CustomGcodeValidator.validate("G1 X400 Y100 F3000", BuiltInPrinters.H2C, HotendMode.DUAL, "Start")
        }
        assertThrows<SlicerException.OutOfPrintableBounds> {
            CustomGcodeValidator.validate("G0 X10 Y100 F3000", BuiltInPrinters.H2C, HotendMode.DUAL, "Start")
        }
        // Comments are ignored by validator; G91 relative mode is rejected
        val safe =
            CustomGcodeValidator.validate(
                "; M109 S999 comment only\nG90\nG1 X10 Y10 Z2 F600",
                BuiltInPrinters.X1C,
                HotendMode.SINGLE,
                "End",
            )
        assertEquals(3, safe.size)
        assertThrows<SlicerException.MalformedFormat> {
            CustomGcodeValidator.validate("G91\nG1 Z2 F600", BuiltInPrinters.X1C, HotendMode.SINGLE, "End")
        }
    }

    @Test
    fun `slices calibrationCube20mm with 0_08mm layers and 0_20mm first layer without dropping upper walls`() {
        val printer = BuiltInPrinters.H2C
        val cubeObj =
            PlateObject(
                id = "cube-fine",
                name = "FineCube",
                mesh = DemoMeshes.calibrationCube20mm(),
                transform = printer.defaultSpawnTransform(HotendMode.LEFT),
            )
        val config =
            SlicerConfig
                .fromPresets(
                    printer = printer,
                    filament = BuiltInFilaments.PLA,
                    layerHeightMm = 0.08,
                ).copy(firstLayerHeightMm = 0.20)

        val plate = engine.slice("FineCubePlate", listOf(cubeObj), config)
        try {
            val buf = plate.toolpathBuffer
            // 0.20mm first layer (zPlane=0.10) + 247 layers of 0.08mm (k=1..247, max zPlane=19.92 < 20.0) = 248 layers
            assertEquals(248, buf.layerCount)
            for (layerIdx in 0 until buf.layerCount) {
                val outerWallCount =
                    (buf.startSegmentForLayer(layerIdx) until buf.endSegmentForLayer(layerIdx)).count {
                        buf.moveTypeAt(it) == MoveType.OUTER_WALL
                    }
                assertTrue("Expected full perimeter outer walls on layer $layerIdx", outerWallCount >= 4)
            }
        } finally {
            plate.deleteGcodeFile()
        }
    }

    @Test
    fun `CustomGcodeValidator rejects compact tokens scientific notation G91 G2 G3 duplicate params and strips ISO controls`() {
        val printer = BuiltInPrinters.X1C
        assertThrows<SlicerException.MalformedFormat> {
            CustomGcodeValidator.validate("M104S999", printer, HotendMode.SINGLE, "Start")
        }
        assertThrows<SlicerException.MalformedFormat> {
            CustomGcodeValidator.validate("M0109S350", printer, HotendMode.SINGLE, "Start")
        }
        assertThrows<SlicerException.OutOfPrintableBounds> {
            CustomGcodeValidator.validate("G1X9999", printer, HotendMode.SINGLE, "Start")
        }
        assertThrows<SlicerException.OutOfPrintableBounds> {
            CustomGcodeValidator.validate("G01X10Y400", printer, HotendMode.SINGLE, "Start")
        }
        assertThrows<SlicerException.OutOfPrintableBounds> {
            CustomGcodeValidator.validate("N10 G0 X300", printer, HotendMode.SINGLE, "Start")
        }
        assertThrows<SlicerException.MalformedFormat> {
            CustomGcodeValidator.validate("M104 S1e5", printer, HotendMode.SINGLE, "Start")
        }
        assertThrows<SlicerException.MalformedFormat> {
            CustomGcodeValidator.validate("G1 X1.5E3", printer, HotendMode.SINGLE, "Start")
        }
        assertThrows<SlicerException.MalformedFormat> {
            CustomGcodeValidator.validate("M104 S200 S999", printer, HotendMode.SINGLE, "Start")
        }
        assertThrows<SlicerException.MalformedFormat> {
            CustomGcodeValidator.validate("G91", printer, HotendMode.SINGLE, "End")
        }
        assertThrows<SlicerException.MalformedFormat> {
            CustomGcodeValidator.validate("G091", printer, HotendMode.SINGLE, "End")
        }
        for (arcCmd in listOf("G2 X10 Y10 I5 J0", "G3 X10 Y10 R5", "G02 X10 Y10 I5", "G03 X10 Y10 J5")) {
            assertThrows<SlicerException.MalformedFormat> {
                CustomGcodeValidator.validate(arcCmd, printer, HotendMode.SINGLE, "Start")
            }
        }
        // C1 ISO control characters (e.g. U+009B CSI) are stripped from validated output
        val cleaned = CustomGcodeValidator.validate("G90\u009B ; ok\u0085", printer, HotendMode.SINGLE, "Start")
        assertEquals(listOf("G90 ; ok"), cleaned)
        // Normal spaced extrusion move remains accepted
        val validMove = CustomGcodeValidator.validate("G1 X10 Y10 E1.5 F1800", printer, HotendMode.SINGLE, "Start")
        assertEquals(1, validMove.size)
    }

    @Test
    fun `emits clamped M104 and M109 nozzle temperature change on multi-material AMS slot switch`() {
        val printer = BuiltInPrinters.H2C
        val cube = DemoMeshes.calibrationCube20mm()
        val slots =
            BuiltInFilaments.defaultAmsSlots().map { slot ->
                when (slot.slot1Based) {
                    1 -> slot.copy(filamentPresetId = BuiltInFilaments.PLA.id)
                    2 -> slot.copy(filamentPresetId = BuiltInFilaments.PETG.id)
                    else -> slot
                }
            }
        val obj1 = PlateObject("o1", "PlaCube", cube, Transform3D(translationX = 120.0, translationY = 160.0), amsSlot1Based = 1)
        val obj2 = PlateObject("o2", "PetgCube", cube, Transform3D(translationX = 190.0, translationY = 160.0), amsSlot1Based = 2)
        val config =
            SlicerConfig
                .fromPresets(
                    printer = printer,
                    filament = BuiltInFilaments.PLA,
                    layerHeightMm = 0.28,
                    activeAmsSlot1Based = 1,
                    amsSlots = slots,
                )
        val plate = engine.slice("MultiMatTemp", listOf(obj1, obj2), config)
        try {
            val gcode = plate.readGcodeUtf8()
            val petgTemp = BuiltInFilaments.PETG.nozzleTempOtherLayersC
            val plaTemp = BuiltInFilaments.PLA.nozzleTempOtherLayersC
            assertTrue(
                "Expected dual-nozzle H0 toolchange with M104/M109 S$petgTemp on PETG switch",
                gcode.contains(
                    "M620 S1A H0\nM1002 gcode_claim_action : 4\nT1 H0\nM104 S$petgTemp\nM109 S$petgTemp\n",
                ),
            )
            assertTrue(
                "Expected dual-nozzle H0 toolchange with M104/M109 S$plaTemp when returning to PLA",
                gcode.contains(
                    "M620 S0A H0\nM1002 gcode_claim_action : 4\nT0 H0\nM104 S$plaTemp\nM109 S$plaTemp\n",
                ),
            )
            assertTrue("Expected M620.6 sync after toolchange", gcode.contains("M620.6 I1 H0 W1\nM1002 gcode_claim_action : 0\n"))
            assertFalse("Must never emit HOTEND_SELECT comment", gcode.contains("; HOTEND_SELECT"))
            assertTrue("Summary peak nozzle temp should reflect PETG", plate.summary.peakNozzleTempC >= petgTemp)
        } finally {
            plate.deleteGcodeFile()
        }
    }

    @Test
    fun `emits multi-slot toolchanges prime tower respects wall order and handles cancellation`() {
        val printer = BuiltInPrinters.H2C
        val cube = DemoMeshes.calibrationCube20mm()
        val obj1 =
            PlateObject("o1", "LeftCube", cube, Transform3D(translationX = 120.0, translationY = 160.0), amsSlot1Based = 1, hotendIndex = 0)
        val obj2 =
            PlateObject(
                "o2",
                "RightCube",
                cube,
                Transform3D(translationX = 190.0, translationY = 160.0),
                amsSlot1Based = 2,
                hotendIndex = 1,
            )
        val config =
            SlicerConfig
                .fromPresets(
                    printer = printer,
                    filament = BuiltInFilaments.PLA,
                    hotendMode = HotendMode.DUAL,
                    layerHeightMm = 0.28,
                ).copy(wallOrder = WallOrder.OUTER_INNER, primeTowerEnabled = true)

        val progressEvents = mutableListOf<Float>()
        val plate = engine.slice("DualPlate", listOf(obj1, obj2), config, onProgress = { f, _ -> progressEvents += f })
        try {
            val gcode = plate.readGcodeUtf8()
            assertTrue(gcode.contains("M620 S1A H1"))
            assertTrue(gcode.contains("T1 H1"))
            assertTrue(gcode.contains("M621 S1A"))
            assertTrue(gcode.contains("M620.6 I1 H1 W1"))
            assertFalse(gcode.contains("; HOTEND_SELECT"))
            val buf = plate.toolpathBuffer
            assertTrue(
                (buf.startSegmentForLayer(0) until buf.endSegmentForLayer(0)).any { buf.moveTypeAt(it) == MoveType.PRIME_TOWER },
            )
            assertEquals(2, plate.summary.slotUsages.size)
            assertEquals(1.0f, progressEvents.last(), 1e-6f)
            for (i in 1 until progressEvents.size) {
                assertTrue("Progress must be monotonic", progressEvents[i] >= progressEvents[i - 1])
            }

            // First wall segment in OUTER_INNER mode is OUTER_WALL
            val firstObjWallType =
                (buf.startSegmentForLayer(2) until buf.endSegmentForLayer(2))
                    .map { buf.moveTypeAt(it) }
                    .first { it == MoveType.OUTER_WALL || it == MoveType.INNER_WALL }
            assertEquals(MoveType.OUTER_WALL, firstObjWallType)
        } finally {
            plate.deleteGcodeFile()
        }

        // Cancellation
        var calls = 0
        assertThrows<SlicerException.Cancelled> {
            engine.slice(
                plateName = "CancelTest",
                objects = listOf(obj1),
                config = config,
                isCancelled = {
                    calls += 1
                    calls >= 5
                },
            )
        }
    }

    private fun collectMoveTypes(plate: SlicedPlate): Set<MoveType> {
        val buf = plate.toolpathBuffer
        val set = mutableSetOf<MoveType>()
        for (i in 0 until buf.segmentCount) {
            set += buf.moveTypeAt(i)
        }
        return set
    }

    private fun assertAllGcodeMovesInBounds(gcode: String, printer: com.foldslice.slicercore.model.PrinterPreset, hotendMode: HotendMode) {
        val bounds = printer.effectivePrintableBounds(hotendMode)
        val xRegex = Regex("X(-?\\d+(?:\\.\\d+)?)")
        val yRegex = Regex("Y(-?\\d+(?:\\.\\d+)?)")
        val zRegex = Regex("Z(-?\\d+(?:\\.\\d+)?)")
        for (rawLine in gcode.lineSequence()) {
            val line = rawLine.substringBefore(';').trim()
            if (!line.startsWith("G0 ") && !line.startsWith("G1 ")) {
                continue
            }
            xRegex.find(line)?.groupValues?.get(1)?.toDouble()?.let { x ->
                assertTrue("X=$x out of bounds $bounds on line '$line'", x in (bounds.min.x - 0.1)..(bounds.max.x + 0.1))
            }
            yRegex.find(line)?.groupValues?.get(1)?.toDouble()?.let { y ->
                assertTrue("Y=$y out of bounds $bounds on line '$line'", y in (bounds.min.y - 0.1)..(bounds.max.y + 0.1))
            }
            zRegex.find(line)?.groupValues?.get(1)?.toDouble()?.let { z ->
                assertTrue("Z=$z out of bounds $bounds on line '$line'", z in (bounds.min.z - 0.1)..(bounds.max.z + 0.1))
            }
        }
    }

    private inline fun <reified T : Throwable> assertThrows(block: () -> Unit) {
        try {
            block()
            fail("Expected ${T::class.java.simpleName} to be thrown")
        } catch (ex: Throwable) {
            assertTrue("Expected ${T::class.java.simpleName}, got ${ex::class.java.name}: ${ex.message}", ex is T)
        }
    }
}
