package com.foldslice.slicercore.engine

import com.foldslice.slicercore.calibration.CalibrationGenerators
import com.foldslice.slicercore.calibration.CalibrationTestType
import com.foldslice.slicercore.model.BuiltInFilaments
import com.foldslice.slicercore.model.BuiltInPrinters
import com.foldslice.slicercore.model.DemoMeshes
import com.foldslice.slicercore.model.HotendMode
import com.foldslice.slicercore.model.InfillPattern
import com.foldslice.slicercore.model.Mesh3D
import com.foldslice.slicercore.model.MoveType
import com.foldslice.slicercore.model.PlateObject
import com.foldslice.slicercore.model.SeamPosition
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.SlicerException
import com.foldslice.slicercore.model.SlicerWarningCode
import com.foldslice.slicercore.model.Transform3D
import com.foldslice.slicercore.model.Triangle
import com.foldslice.slicercore.model.Vec3
import com.foldslice.slicercore.slice.PolygonRegion2D
import com.foldslice.slicercore.slice.ThinWallGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.roundToLong

class FoldSliceV2FeaturesTest {
    private val engine = FoldSliceEngine()

    @Test
    fun `rejects hotendIndex 1 object outside RIGHT nozzle bounds in DUAL mode while allowing hotendIndex 0`() {
        val printer = BuiltInPrinters.H2C
        val cube = DemoMeshes.calibrationCube20mm()
        val config =
            SlicerConfig.fromPresets(
                printer = printer,
                filament = BuiltInFilaments.PLA,
                hotendMode = HotendMode.DUAL,
                layerHeightMm = 0.28,
            )

        // Cube centered at X=15 spans [5..25], violating RIGHT nozzle minX=25!
        val rightInvalid =
            PlateObject("r1", "BadRight", cube, Transform3D(translationX = 15.0, translationY = 160.0), hotendIndex = 1)
        try {
            engine.slice("DualReject", listOf(rightInvalid), config)
            fail("Expected OutOfPrintableBounds for hotendIndex=1 at X=5..25 on H2C DUAL mode")
        } catch (ex: SlicerException.OutOfPrintableBounds) {
            assertEquals("BadRight", ex.objectName)
        }

        // Same placement with hotendIndex=0 (LEFT nozzle [0..325]) succeeds cleanly!
        val leftValid =
            PlateObject("l1", "GoodLeft", cube, Transform3D(translationX = 15.0, translationY = 160.0), hotendIndex = 0)
        val plate =
            engine.slice(
                "DualLeftValid",
                listOf(leftValid),
                config.copy(adhesionType = com.foldslice.slicercore.model.AdhesionType.NONE),
            )
        try {
            assertTrue(plate.toolpathBuffer.segmentCount > 0)
        } finally {
            plate.deleteGcodeFile()
        }
    }

    @Test
    fun `single-nozzle X1C preserves classic M620 T M621 sequence and emits per-slot PA override`() {
        val printer = BuiltInPrinters.X1C
        val cube = DemoMeshes.calibrationCube20mm()
        val slots =
            BuiltInFilaments.defaultAmsSlots().map { slot ->
                when (slot.slot1Based) {
                    1 -> slot.copy(filamentPresetId = BuiltInFilaments.PLA.id, pressureAdvanceOverrideK = 0.041)
                    2 -> slot.copy(filamentPresetId = BuiltInFilaments.PETG.id, pressureAdvanceOverrideK = 0.058)
                    else -> slot
                }
            }
        val config =
            SlicerConfig.fromPresets(
                printer = printer,
                filament = BuiltInFilaments.PLA,
                layerHeightMm = 0.28,
                amsSlots = slots,
            )
        val obj1 = PlateObject("a", "Slot1", cube, Transform3D(translationX = 90.0, translationY = 128.0), amsSlot1Based = 1)
        val obj2 = PlateObject("b", "Slot2", cube, Transform3D(translationX = 160.0, translationY = 128.0), amsSlot1Based = 2)
        val plate = engine.slice("X1CMulti", listOf(obj1, obj2), config)
        try {
            val gcode = plate.readGcodeUtf8()
            assertTrue("Expected start PA override M900 K0.041", gcode.contains("M900 K0.041"))
            assertTrue("Expected slot 2 PA override M900 K0.058", gcode.contains("M900 K0.058"))
            assertTrue("Expected single-nozzle toolchange M620 S1A / T1 / M621 S1A", gcode.contains("M620 S1A\nT1\nM621 S1A\n"))
            assertFalse("Single-nozzle X1C must not emit H<idx> on M620", gcode.contains("M620 S1A H"))
            assertFalse(gcode.contains("; HOTEND_SELECT"))
        } finally {
            plate.deleteGcodeFile()
        }
    }

    @Test
    fun `dual-nozzle H2C shared 250C PETG emits M104 and M109 S250 on first H1 activation`() {
        val printer = BuiltInPrinters.H2C
        val cube = DemoMeshes.calibrationCube20mm()
        val petgSlots =
            BuiltInFilaments.defaultAmsSlots().map { slot ->
                when (slot.slot1Based) {
                    1 -> slot.copy(filamentPresetId = BuiltInFilaments.PETG.id, assignedHotendIndex = 0)
                    3 -> slot.copy(filamentPresetId = BuiltInFilaments.PETG.id, assignedHotendIndex = 1)
                    else -> slot
                }
            }
        val leftObj =
            PlateObject(
                id = "left_petg",
                name = "LeftPetg",
                mesh = cube,
                transform = Transform3D(translationX = 110.0, translationY = 160.0),
                amsSlot1Based = 1,
                hotendIndex = 0,
            )
        val rightObj =
            PlateObject(
                id = "right_petg",
                name = "RightPetg",
                mesh = cube,
                transform = Transform3D(translationX = 200.0, translationY = 160.0),
                amsSlot1Based = 3,
                hotendIndex = 1,
            )
        val shared250Overrides = (0..100).associateWith { 250 }
        val config250 =
            SlicerConfig
                .fromPresets(
                    printer = printer,
                    filament = BuiltInFilaments.PETG,
                    hotendMode = HotendMode.DUAL,
                    layerHeightMm = 0.28,
                    activeAmsSlot1Based = 1,
                    amsSlots = petgSlots,
                ).copy(
                    nozzleTempFirstLayerC = 250,
                    nozzleTempOtherLayersC = 250,
                    layerTempOverridesC = shared250Overrides,
                )

        val plate250 = engine.slice("DualShared250Petg", listOf(leftObj, rightObj), config250)
        try {
            val gcode = plate250.readGcodeUtf8()
            val firstH1SwitchIdx = gcode.indexOf("T2 H1\n")
            assertTrue("Expected T2 H1 toolchange in dual-nozzle G-code", firstH1SwitchIdx >= 0)
            val afterFirstH1 = gcode.substring(firstH1SwitchIdx)
            assertTrue(
                "Newly activated cold hotend H1 sharing 250C target must emit M104 S250 + M109 S250 right after T2 H1",
                afterFirstH1.startsWith("T2 H1\nM104 S250\nM109 S250\n"),
            )
        } finally {
            plate250.deleteGcodeFile()
        }

        // Also verify stock PETG preset (235C first layer, 240C subsequent layers) across both hotends without overrides.
        val stockPetgConfig =
            SlicerConfig.fromPresets(
                printer = printer,
                filament = BuiltInFilaments.PETG,
                hotendMode = HotendMode.DUAL,
                layerHeightMm = 0.28,
                activeAmsSlot1Based = 1,
                amsSlots = petgSlots,
            )
        val stockPlate = engine.slice("DualStockPetg", listOf(leftObj, rightObj), stockPetgConfig)
        try {
            val gcode = stockPlate.readGcodeUtf8()
            assertTrue(
                "Layer 0 H1 activation must heat cold H1 to PETG first-layer 235C",
                gcode.contains("T2 H1\nM104 S235\nM109 S235\n"),
            )
            assertTrue(
                "Layer 1 start must step currently active H1 up to PETG other-layer 240C",
                gcode.contains("M140 S70\nM104 S240\n"),
            )
            assertTrue(
                "Layer 1 switch back to H0 (still at 235C) must step H0 up to PETG other-layer 240C",
                gcode.contains("T0 H0\nM104 S240\nM109 S240\n"),
            )
        } finally {
            stockPlate.deleteGcodeFile()
        }
    }

    @Test
    fun `prime tower stays in DUAL overlap zone and emits warning when all candidate positions collide`() {
        val printer = BuiltInPrinters.H2C
        val cube = DemoMeshes.calibrationCube20mm()
        val obj1 =
            PlateObject("o1", "C1", cube, Transform3D(translationX = 100.0, translationY = 160.0), amsSlot1Based = 1, hotendIndex = 0)
        val obj2 =
            PlateObject("o2", "C2", cube, Transform3D(translationX = 200.0, translationY = 160.0), amsSlot1Based = 2, hotendIndex = 1)
        val config =
            SlicerConfig
                .fromPresets(printer = printer, hotendMode = HotendMode.DUAL, layerHeightMm = 0.28)
                .copy(primeTowerEnabled = true)

        val plate = engine.slice("PrimeOverlap", listOf(obj1, obj2), config)
        try {
            val buf = plate.toolpathBuffer
            var sawTower = false
            for (i in 0 until buf.segmentCount) {
                if (buf.moveTypeAt(i) == MoveType.PRIME_TOWER) {
                    sawTower = true
                    val sx = buf.endpointsMm[i * 6]
                    val ex = buf.endpointsMm[i * 6 + 3]
                    assertTrue("Prime tower X=$sx must stay in DUAL overlap [25..325]", sx >= 25.0f && sx <= 325.0f)
                    assertTrue("Prime tower X=$ex must stay in DUAL overlap [25..325]", ex >= 25.0f && ex <= 325.0f)
                }
            }
            assertTrue("Expected prime tower segments", sawTower)
            assertTrue(plate.warnings.none { it.code == SlicerWarningCode.PRIME_TOWER_OMITTED_COLLISION })
        } finally {
            plate.deleteGcodeFile()
        }

        // Fill the entire H2C DUAL overlap bed with a large flat block so every candidate collides
        val bigBlock = buildBoxMesh("FullPlateBlock", 290.0, 310.0, 5.0)
        val b1 = PlateObject("b1", "Full", bigBlock, Transform3D(translationX = 175.0, translationY = 160.0), amsSlot1Based = 1)
        val b2 = PlateObject("b2", "TinyTop", cube, Transform3D(translationX = 175.0, translationY = 160.0), amsSlot1Based = 2)
        val crowdedPlate =
            engine.slice(
                "CrowdedPlate",
                listOf(b1, b2),
                config.copy(adhesionType = com.foldslice.slicercore.model.AdhesionType.NONE, primeTowerWidthMm = 40.0),
            )
        try {
            assertTrue(
                "Expected PRIME_TOWER_OMITTED_COLLISION warning",
                crowdedPlate.warnings.any { it.code == SlicerWarningCode.PRIME_TOWER_OMITTED_COLLISION },
            )
        } finally {
            crowdedPlate.deleteGcodeFile()
        }
    }

    @Test
    fun `emits HARDENED_NOZZLE_REQUIRED warning when abrasive filament runs on non-hardened nozzle`() {
        val p1s = BuiltInPrinters.P1S
        assertFalse(p1s.defaultHardenedNozzle)
        val cfg = SlicerConfig.fromPresets(printer = p1s, filament = BuiltInFilaments.PETG_CF, layerHeightMm = 0.28)
        val obj = PlateObject("cf", "CarbonPart", DemoMeshes.calibrationCube20mm(), p1s.defaultSpawnTransform())
        val warnPlate = engine.slice("CfWarn", listOf(obj), cfg)
        try {
            assertTrue(
                "Expected HARDENED_NOZZLE_REQUIRED warning on P1S with PETG-CF",
                warnPlate.warnings.any { it.code == SlicerWarningCode.HARDENED_NOZZLE_REQUIRED },
            )
        } finally {
            warnPlate.deleteGcodeFile()
        }

        val hardenedPlate = engine.slice("CfOk", listOf(obj), cfg.copy(nozzleIsHardened = true))
        try {
            assertTrue(hardenedPlate.warnings.none { it.code == SlicerWarningCode.HARDENED_NOZZLE_REQUIRED })
        } finally {
            hardenedPlate.deleteGcodeFile()
        }
    }

    @Test
    fun `overhang slowdown bridge flow and warp-prone fan cap apply on overhangTestArch`() {
        val printer = BuiltInPrinters.H2C
        val arch = PlateObject("arch", "Arch", DemoMeshes.overhangTestArch(), Transform3D(translationX = 160.0, translationY = 160.0))

        val plaCfg =
            SlicerConfig
                .fromPresets(printer = printer, filament = BuiltInFilaments.PLA, layerHeightMm = 0.28)
                .copy(
                    overhangSlowdownEnabled = true,
                    outerWallSpeedMmPerS = 200.0,
                    bridgeSpeedMmPerS = 40.0,
                    bridgeFlowRatio = 0.90,
                    bridgeFanPercent = 100,
                )
        val plaPlate = engine.slice("ArchPla", listOf(arch), plaCfg)
        try {
            val buf = plaPlate.toolpathBuffer
            var slowOuterWallFound = false
            var bridgeSkinFound = false
            for (i in 0 until buf.segmentCount) {
                if (buf.moveTypeAt(i) == MoveType.OUTER_WALL && buf.feedratesMmPerS[i] < 120.0f && buf.endpointsMm[i * 6 + 2] > 1.0f) {
                    slowOuterWallFound = true
                }
                if (buf.moveTypeAt(i) == MoveType.TOP_BOTTOM_SKIN &&
                    buf.feedratesMmPerS[i] <= 41.0f &&
                    buf.endpointsMm[i * 6 + 2] > 20.0f
                ) {
                    bridgeSkinFound = true
                }
            }
            assertTrue("Expected overhang slowdown on outer wall segments", slowOuterWallFound)
            assertTrue("Expected bridge speed stepping on central arch ceiling", bridgeSkinFound)
        } finally {
            plaPlate.deleteGcodeFile()
        }

        // ASA (warp-prone) must cap overhang/bridge M106 P1 fan to <= 50% (PWM <= 128)
        val asaCfg =
            SlicerConfig
                .fromPresets(printer = printer, filament = BuiltInFilaments.ASA, layerHeightMm = 0.28)
                .copy(bridgeFanPercent = 100)
        val asaPlate = engine.slice("ArchAsa", listOf(arch), asaCfg)
        try {
            val fanRegex = Regex("^M106 P1 S(\\d+)$")
            val maxPwm =
                asaPlate
                    .readGcodeUtf8()
                    .lineSequence()
                    .mapNotNull { fanRegex.matchEntire(it.trim())?.groupValues?.get(1)?.toInt() }
                    .maxOrNull() ?: 0
            assertTrue("Warp-prone ASA part cooling fan PWM ($maxPwm) must stay capped <= 128", maxPwm <= 128)
        } finally {
            asaPlate.deleteGcodeFile()
        }
    }

    @Test
    fun `per-island Gyroid produces crisp gyroid segments on two far-apart islands`() {
        val printer = BuiltInPrinters.H2C
        val cube = DemoMeshes.calibrationCube20mm()
        val objLeft = PlateObject("l", "Left", cube, Transform3D(translationX = 40.0, translationY = 160.0))
        val objRight = PlateObject("r", "Right", cube, Transform3D(translationX = 280.0, translationY = 160.0))
        val cfg =
            SlicerConfig
                .fromPresets(printer = printer, filament = BuiltInFilaments.PLA, layerHeightMm = 0.28)
                .copy(infillPattern = InfillPattern.GYROID, infillDensityPercent = 20)
        val plate = engine.slice("TwoIslandsGyroid", listOf(objLeft, objRight), cfg)
        try {
            val buf = plate.toolpathBuffer
            var leftSegs = 0
            var rightSegs = 0
            for (i in 0 until buf.segmentCount) {
                if (buf.moveTypeAt(i) == MoveType.SPARSE_INFILL) {
                    val mx = 0.5f * (buf.endpointsMm[i * 6] + buf.endpointsMm[i * 6 + 3])
                    if (mx < 60.0f) leftSegs += 1
                    if (mx > 260.0f) rightSegs += 1
                }
            }
            assertTrue("Expected crisp gyroid segments in left island (got $leftSegs)", leftSegs > 50)
            assertTrue("Expected crisp gyroid segments in right island (got $rightSegs)", rightSegs > 50)
        } finally {
            plate.deleteGcodeFile()
        }
    }

    @Test
    fun `SCARF seam ramps Z and volumetric flow along outer wall loop`() {
        val printer = BuiltInPrinters.H2C
        val cube = PlateObject("cube", "ScarfCube", DemoMeshes.calibrationCube20mm(), printer.defaultSpawnTransform())
        val cfg =
            SlicerConfig
                .fromPresets(printer = printer, filament = BuiltInFilaments.PETG, layerHeightMm = 0.28)
                .copy(seamPosition = SeamPosition.SCARF, scarfSeamLengthMm = 15.0)
        val plate = engine.slice("ScarfTest", listOf(cube), cfg)
        try {
            val buf = plate.toolpathBuffer
            val layerIdx = 5
            var sawZRamp = false
            var sawFlowRamp = false
            val nominalFlow = cfg.outerWallLineWidthMm * 0.28 * cfg.outerWallSpeedMmPerS
            for (i in buf.startSegmentForLayer(layerIdx) until buf.endSegmentForLayer(layerIdx)) {
                if (buf.moveTypeAt(i) == MoveType.OUTER_WALL) {
                    val base = i * 6
                    if (abs(buf.endpointsMm[base + 5] - buf.endpointsMm[base + 2]) > 0.01f) {
                        sawZRamp = true
                    }
                    if (buf.volumetricFlowsMm3PerS[i] > 0f && buf.volumetricFlowsMm3PerS[i] < nominalFlow * 0.7) {
                        sawFlowRamp = true
                    }
                }
            }
            assertTrue("Expected Z ramp on SCARF seam outer wall", sawZRamp)
            assertTrue("Expected flow ramp on SCARF seam outer wall", sawFlowRamp)
        } finally {
            plate.deleteGcodeFile()
        }
    }

    @Test
    fun `Arachne thin wall keeps 1_2mm rib on 0_8mm nozzle and Gap Fill fills narrow inter-wall sliver`() {
        val printer = BuiltInPrinters.H2C
        // 1.2mm rib width with 0.8mm nozzle (outerWallLineWidthMm=0.84mm -> 2*0.84=1.68mm > 1.2mm!)
        val ribMesh = buildBoxMesh("ThinRib", 1.2, 24.0, 4.0)
        val ribObj = PlateObject("rib", "ThinRib", ribMesh, printer.defaultSpawnTransform())
        val cfg08 =
            SlicerConfig
                .fromPresets(printer = printer, filament = BuiltInFilaments.PLA, nozzleDiameterMm = 0.8, layerHeightMm = 0.40)
                .copy(arachneThinWallsEnabled = true)
        val plate = engine.slice("ArachneRib", listOf(ribObj), cfg08)
        try {
            val buf = plate.toolpathBuffer
            var outerSegs = 0
            var totalLen = 0.0
            for (i in buf.startSegmentForLayer(1) until buf.endSegmentForLayer(1)) {
                if (buf.moveTypeAt(i) == MoveType.OUTER_WALL) {
                    outerSegs += 1
                    val b = i * 6
                    val dx = (buf.endpointsMm[b + 3] - buf.endpointsMm[b]).toDouble()
                    val dy = (buf.endpointsMm[b + 4] - buf.endpointsMm[b + 1]).toDouble()
                    totalLen += kotlin.math.hypot(dx, dy)
                }
            }
            assertTrue("Expected Arachne centerline strokes for 1.2mm rib on 0.8mm nozzle (got $outerSegs)", outerSegs >= 1)
            assertTrue("Expected rib stroke covering most of 24mm length (got $totalLen)", totalLen >= 20.0)
        } finally {
            plate.deleteGcodeFile()
        }

        // Gap fill on narrow 0.35mm core sliver
        val cfg04 =
            SlicerConfig
                .fromPresets(printer = printer, filament = BuiltInFilaments.PLA, nozzleDiameterMm = 0.4)
                .copy(gapFillEnabled = true)
        val narrowSliver =
            PolygonRegion2D(
                outer =
                listOf(
                    com.foldslice.slicercore.model.Vec2(0.0, 0.0),
                    com.foldslice.slicercore.model.Vec2(0.35, 0.0),
                    com.foldslice.slicercore.model.Vec2(0.35, 20.0),
                    com.foldslice.slicercore.model.Vec2(0.0, 20.0),
                ),
            )
        val gapStrokes = ThinWallGenerator.generateGapFill(listOf(narrowSliver), cfg04)
        assertTrue("Expected gap fill strokes on 0.35mm sliver", gapStrokes.isNotEmpty())
        assertTrue("Expected gap fill stroke length >= 15mm", gapStrokes.sumOf { it.totalLengthMm } >= 15.0)
    }

    @Test
    fun `streaming G-code MD5 matches disk bytes and cleans up temp file on cancel`() {
        val printer = BuiltInPrinters.H2C
        val obj = PlateObject("c", "Cube", DemoMeshes.calibrationCube20mm(), printer.defaultSpawnTransform())
        val cfg = SlicerConfig.fromPresets(printer = printer, layerHeightMm = 0.28)
        val explicitOut = File.createTempFile("foldslice_explicit_", ".gcode")
        val plate = engine.slice("Md5Test", listOf(obj), cfg, outputGcodeFile = explicitOut)
        try {
            assertEquals(explicitOut, plate.gcodeFile)
            val actualMd5 =
                MessageDigest
                    .getInstance("MD5")
                    .digest(explicitOut.readBytes())
                    .joinToString("") { "%02X".format(it) }
            assertEquals(32, plate.gcodeMd5Uppercase.length)
            assertEquals(actualMd5, plate.gcodeMd5Uppercase)
            assertTrue(plate.gcodeMd5Uppercase == plate.gcodeMd5Uppercase.uppercase())
        } finally {
            plate.deleteGcodeFile()
        }

        val cancelTarget = File.createTempFile("foldslice_cancel_", ".gcode")
        var count = 0
        try {
            engine.slice(
                "CancelCleanup",
                listOf(obj),
                cfg,
                isCancelled = {
                    count += 1
                    count >= 12
                },
                outputGcodeFile = cancelTarget,
            )
            fail("Expected cancellation")
        } catch (_: SlicerException.Cancelled) {
            assertFalse("Target G-code file must be deleted on cancellation", cancelTarget.exists())
        }
    }

    @Test
    fun `all three CalibrationGenerators produce watertight closed manifolds with clamped overrides`() {
        val x1cBase = SlicerConfig.fromPresets(printer = BuiltInPrinters.X1C, filament = BuiltInFilaments.PLA, layerHeightMm = 0.20)

        val pa = CalibrationGenerators.pressureAdvanceTower(x1cBase, startK = 0.0, endK = 0.06, stepK = 0.01)
        assertEquals(CalibrationTestType.PRESSURE_ADVANCE, pa.testType)
        assertWatertightClosedManifold(pa.mesh)
        assertTrue(pa.config.layerPaOverridesK.isNotEmpty())
        assertTrue(pa.config.layerPaOverridesK.values.all { it in 0.0..0.06 })

        val flow = CalibrationGenerators.volumetricFlowTower(x1cBase, startFlowMm3PerS = 6.0, endFlowMm3PerS = 24.0, stepMm3PerS = 3.0)
        assertEquals(CalibrationTestType.VOLUMETRIC_FLOW, flow.testType)
        assertWatertightClosedManifold(flow.mesh)
        assertTrue(flow.config.layerMaxVolumetricOverridesMm3PerS.isNotEmpty())

        // Request out-of-range temperatures [140..360] on X1C (max 300) -> must clamp strictly to [170..300]!
        val temp = CalibrationGenerators.temperatureTower(x1cBase, startTempC = 360, endTempC = 140, stepC = 5)
        assertEquals(CalibrationTestType.TEMPERATURE_TOWER, temp.testType)
        assertWatertightClosedManifold(temp.mesh)
        assertTrue(temp.config.layerTempOverridesC.isNotEmpty())
        assertTrue(temp.config.layerTempOverridesC.values.all { it in 170..BuiltInPrinters.X1C.maxNozzleTempC })
        assertEquals(300, temp.config.layerTempOverridesC.values.max())
        assertEquals(170, temp.config.layerTempOverridesC.values.min())

        // Slice PA tower and confirm stepped M900 K commands appear in emitted G-code
        val paPlate =
            engine.slice(
                "PATower",
                listOf(PlateObject("pa", pa.name, pa.mesh, BuiltInPrinters.X1C.defaultSpawnTransform())),
                pa.config,
            )
        try {
            val gcode = paPlate.readGcodeUtf8()
            assertTrue(gcode.contains("M900 K0.000"))
            assertTrue(gcode.contains("M900 K0.060"))
        } finally {
            paPlate.deleteGcodeFile()
        }
    }

    private fun buildBoxMesh(name: String, widthX: Double, depthY: Double, heightZ: Double): Mesh3D {
        val hx = widthX * 0.5
        val hy = depthY * 0.5
        val v0 = Vec3(-hx, -hy, 0.0)
        val v1 = Vec3(hx, -hy, 0.0)
        val v2 = Vec3(hx, hy, 0.0)
        val v3 = Vec3(-hx, hy, 0.0)
        val v4 = Vec3(-hx, -hy, heightZ)
        val v5 = Vec3(hx, -hy, heightZ)
        val v6 = Vec3(hx, hy, heightZ)
        val v7 = Vec3(-hx, hy, heightZ)
        return Mesh3D(
            name = name,
            triangles =
            listOf(
                Triangle(v0, v3, v2),
                Triangle(v0, v2, v1),
                Triangle(v4, v5, v6),
                Triangle(v4, v6, v7),
                Triangle(v0, v1, v5),
                Triangle(v0, v5, v4),
                Triangle(v2, v3, v7),
                Triangle(v2, v7, v6),
                Triangle(v3, v0, v4),
                Triangle(v3, v4, v7),
                Triangle(v1, v2, v6),
                Triangle(v1, v6, v5),
            ),
        )
    }

    private data class QuantizedVertex(val qx: Long, val qy: Long, val qz: Long) {
        constructor(v: Vec3) : this(
            qx = (v.x * 1_000_000.0).roundToLong(),
            qy = (v.y * 1_000_000.0).roundToLong(),
            qz = (v.z * 1_000_000.0).roundToLong(),
        )
    }

    private fun assertWatertightClosedManifold(mesh: Mesh3D) {
        val directedEdges = mutableMapOf<Pair<QuantizedVertex, QuantizedVertex>, Int>()
        var signedVolumeTimesSix = 0.0
        for (tri in mesh.triangles) {
            assertTrue("Non-positive triangle area in ${mesh.name}", tri.area > 1e-8)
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
            assertEquals("Unmatched edge $edge in ${mesh.name}", count, directedEdges[reverse] ?: 0)
        }
        assertTrue("Expected positive outward volume for ${mesh.name}", signedVolumeTimesSix > 0.0)
    }
}
