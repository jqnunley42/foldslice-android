package com.foldslice.bambu3mf.profile

import com.foldslice.slicercore.model.AdhesionType
import com.foldslice.slicercore.model.BuiltInFilaments
import com.foldslice.slicercore.model.BuiltInPrinters
import com.foldslice.slicercore.model.HotendMode
import com.foldslice.slicercore.model.InfillPattern
import com.foldslice.slicercore.model.PlateType
import com.foldslice.slicercore.model.SeamPosition
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.SupportMode
import com.foldslice.slicercore.model.WallOrder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OrcaProfileManagerTest {
    @Test
    fun resolvesMultiLevelInheritanceAndOverridesAndParsesFlexibleTypes() {
        val library =
            mapOf(
                "GrandParent" to
                    parseObj(
                        """
                        {
                          "name": "GrandParent",
                          "type": "process",
                          "inherits": "0.20mm Standard @BBL H2C",
                          "wall_loops": "3",
                          "sparse_infill_density": "18%",
                          "enable_support": false,
                          "custom_vendor_flag": "ignored_by_core"
                        }
                        """.trimIndent(),
                    ),
                "Parent" to
                    parseObj(
                        """
                        {
                          "name": "Parent",
                          "type": "process",
                          "inherits": "GrandParent",
                          "wall_loops": 5,
                          "sparse_infill_density": "25%",
                          "support_type": "tree(auto)",
                          "enable_support": ["1"]
                        }
                        """.trimIndent(),
                    ),
            )
        val childJson =
            """
            {
              "name": "Child Custom",
              "type": "process",
              "inherits": "Parent",
              "layer_height": "0.16",
              "nozzle_temperature": ["245"],
              "nozzle_temperature_initial_layer": ["250"],
              "sparse_infill_pattern": "cubic",
              "experimental_orca_knob": 42
            }
            """.trimIndent()

        val result = OrcaProfileManager.importProfileJson(childJson, SlicerConfig.fromPresets(BuiltInPrinters.H2C), library)

        assertEquals("Child Custom", result.profileName)
        assertEquals(OrcaProfileType.PROCESS, result.profileType)
        assertEquals(
            listOf("Child Custom", "Parent", "GrandParent", "0.20mm Standard @BBL H2C", "fdm_process_bbl_0.20", "fdm_process_common"),
            result.resolvedInheritanceChain,
        )
        assertEquals(0.16, result.config.layerHeightMm, 1e-6)
        assertEquals(5, result.config.wallLoops)
        assertEquals(25, result.config.infillDensityPercent)
        assertEquals(InfillPattern.CUBIC, result.config.infillPattern)
        assertEquals(SupportMode.TREE, result.config.supportMode)
        assertEquals(245, result.config.nozzleTempOtherLayersC)
        assertEquals(250, result.config.nozzleTempFirstLayerC)
        assertTrue("custom_vendor_flag" in result.unsupportedKeys)
        assertTrue("experimental_orca_knob" in result.unsupportedKeys)
        assertTrue("layer_height" in result.appliedKeys)
        assertTrue("wall_loops" in result.appliedKeys)
    }

    @Test
    fun detectsDirectSelfInheritanceCycle() {
        val json =
            """
            {
              "name": "LoopSelf",
              "type": "process",
              "inherits": "LoopSelf"
            }
            """.trimIndent()
        val ex =
            assertThrows(ProfileImportException.InheritanceCycle::class.java) {
                OrcaProfileManager.importProfileJson(json)
            }
        assertEquals(listOf("LoopSelf", "LoopSelf"), ex.chain)
    }

    @Test
    fun detectsThreeNodeInheritanceCycle() {
        val library =
            mapOf(
                "NodeA" to parseObj("""{"name":"NodeA","inherits":"NodeB"}"""),
                "NodeB" to parseObj("""{"name":"NodeB","inherits":"NodeC"}"""),
                "NodeC" to parseObj("""{"name":"NodeC","inherits":"NodeA"}"""),
            )
        val ex =
            assertThrows(ProfileImportException.InheritanceCycle::class.java) {
                OrcaProfileManager.importProfile(library.getValue("NodeA"), library = library)
            }
        assertEquals(listOf("NodeA", "NodeB", "NodeC", "NodeA"), ex.chain)
    }

    @Test
    fun allowsDepth16AndRejectsDepth17InheritanceChain() {
        val depth16Lib = LinkedHashMap<String, JsonObject>()
        for (i in 0..16) {
            val inheritsClause = if (i < 16) ""","inherits":"P${i + 1}"""" else ""
            depth16Lib["P$i"] = parseObj("""{"name":"P$i","type":"process"$inheritsClause,"wall_loops":"${i + 1}"}""")
        }
        val okResult = OrcaProfileManager.importProfile(depth16Lib.getValue("P0"), library = depth16Lib)
        assertEquals(17, okResult.resolvedInheritanceChain.size)
        assertEquals(1, okResult.config.wallLoops)

        val depth17Lib = LinkedHashMap<String, JsonObject>()
        for (i in 0..17) {
            val inheritsClause = if (i < 17) ""","inherits":"P${i + 1}"""" else ""
            depth17Lib["P$i"] = parseObj("""{"name":"P$i","type":"process"$inheritsClause}""")
        }
        val ex =
            assertThrows(ProfileImportException.MaxDepthExceeded::class.java) {
                OrcaProfileManager.importProfile(depth17Lib.getValue("P0"), library = depth17Lib)
            }
        assertEquals(17, ex.depth)
        assertEquals(OrcaProfileManager.MAX_INHERITANCE_DEPTH, ex.maxDepth)
    }

    @Test
    fun clampsThermalValuesToPrinterCapabilities() {
        val x1cProfile =
            """
            {
              "name": "Hot ASA @X1C",
              "type": "filament",
              "printer_model": "Bambu Lab X1 Carbon",
              "nozzle_temperature": ["340"],
              "nozzle_temperature_initial_layer": ["360"],
              "textured_plate_temp": ["125"],
              "chamber_temperature": ["60"]
            }
            """.trimIndent()
        val x1cResult = OrcaProfileManager.importProfileJson(x1cProfile, SlicerConfig.fromPresets(BuiltInPrinters.H2C))
        assertEquals(BuiltInPrinters.X1C.id, x1cResult.config.printerPresetId)
        assertEquals(HotendMode.SINGLE, x1cResult.config.hotendMode)
        assertEquals(300, x1cResult.config.nozzleTempOtherLayersC)
        assertEquals(300, x1cResult.config.nozzleTempFirstLayerC)
        assertEquals(110, x1cResult.config.bedTempOtherLayersC)
        assertEquals(0, x1cResult.config.chamberTempC)
        assertTrue("Expected thermal clamping warnings", x1cResult.warnings.size >= 4)

        val h2cProfile =
            """
            {
              "name": "Hot PC @H2C",
              "type": "filament",
              "inherits": "Bambu PC",
              "printer_model_id": "O1C",
              "chamber_temperature": ["80"]
            }
            """.trimIndent()
        val h2cResult = OrcaProfileManager.importProfileJson(h2cProfile, SlicerConfig.fromPresets(BuiltInPrinters.X1C))
        assertEquals(BuiltInPrinters.H2C.id, h2cResult.config.printerPresetId)
        assertEquals(65, h2cResult.config.chamberTempC)
        assertEquals(270, h2cResult.config.nozzleTempOtherLayersC)
    }

    @Test
    fun exportAndImportRoundTripsAllConfiguredSettingsWithoutWarnings() {
        val original =
            SlicerConfig
                .fromPresets(
                    printer = BuiltInPrinters.H2C,
                    filament = BuiltInFilaments.ASA,
                    nozzleDiameterMm = 0.6,
                    hotendMode = HotendMode.DUAL,
                    plateType = PlateType.ENGINEERING_PLATE,
                    supportMode = SupportMode.TREE,
                    adhesionType = AdhesionType.BRIM,
                    layerHeightMm = 0.24,
                ).copy(
                    firstLayerHeightMm = 0.28,
                    wallLoops = 4,
                    topShellLayers = 6,
                    bottomShellLayers = 5,
                    infillDensityPercent = 30,
                    infillPattern = InfillPattern.GRID,
                    seamPosition = SeamPosition.BACK,
                    wallOrder = WallOrder.OUTER_INNER,
                    elephantFootCompMm = 0.20,
                    outerWallSpeedMmPerS = 140.0,
                    innerWallSpeedMmPerS = 220.0,
                    sparseInfillSpeedMmPerS = 240.0,
                    topSurfaceSpeedMmPerS = 120.0,
                    supportSpeedMmPerS = 110.0,
                    travelSpeedMmPerS = 450.0,
                    firstLayerSpeedMmPerS = 40.0,
                    maxVolumetricFlowMm3PerS = 15.5,
                    defaultAccelerationMmPerS2 = 8500.0,
                    outerWallAccelerationMmPerS2 = 4000.0,
                    supportBuildPlateOnly = true,
                    overhangThresholdDeg = 50.0,
                    supportZDistanceMm = 0.24,
                    supportXySeparationMm = 0.40,
                    supportInterfaceLayers = 3,
                    brimWidthMm = 7.5,
                    skirtLoops = 2,
                    skirtDistanceMm = 3.0,
                    nozzleTempFirstLayerC = 265,
                    nozzleTempOtherLayersC = 260,
                    bedTempFirstLayerC = 100,
                    bedTempOtherLayersC = 95,
                    chamberTempC = 60,
                    retractionLengthMm = 0.9,
                    retractionSpeedMmPerS = 35.0,
                    zHopMm = 0.5,
                    fanMinPercent = 15,
                    fanMaxPercent = 35,
                    auxFanPercent = 5,
                    exhaustFanPercent = 10,
                    pressureAdvanceK = 0.0245,
                    primeTowerEnabled = true,
                    primeTowerWidthMm = 40.0,
                    flushVolumeMultiplier = 1.25,
                    customStartGcode = "; custom start",
                    customEndGcode = "; custom end",
                )

        val exportedJson = OrcaProfileManager.exportProcessAndFilamentJson(original, "H2C Structural ASA")
        val reimported = OrcaProfileManager.importProfileJson(exportedJson, SlicerConfig.fromPresets(BuiltInPrinters.A1_MINI))

        assertEquals("H2C Structural ASA", reimported.profileName)
        assertTrue("Round-trip should have no warnings: ${reimported.warnings}", reimported.warnings.isEmpty())
        assertTrue("Round-trip should have no unsupported keys: ${reimported.unsupportedKeys}", reimported.unsupportedKeys.isEmpty())
        val c = reimported.config
        assertEquals(original.printerPresetId, c.printerPresetId)
        assertEquals(original.nozzleDiameterMm, c.nozzleDiameterMm, 1e-6)
        assertEquals(original.plateType, c.plateType)
        assertEquals(original.layerHeightMm, c.layerHeightMm, 1e-6)
        assertEquals(original.firstLayerHeightMm, c.firstLayerHeightMm, 1e-6)
        assertEquals(original.wallLoops, c.wallLoops)
        assertEquals(original.topShellLayers, c.topShellLayers)
        assertEquals(original.bottomShellLayers, c.bottomShellLayers)
        assertEquals(original.infillDensityPercent, c.infillDensityPercent)
        assertEquals(original.infillPattern, c.infillPattern)
        assertEquals(original.seamPosition, c.seamPosition)
        assertEquals(original.wallOrder, c.wallOrder)
        assertEquals(original.elephantFootCompMm, c.elephantFootCompMm, 1e-6)
        assertEquals(original.outerWallSpeedMmPerS, c.outerWallSpeedMmPerS, 1e-6)
        assertEquals(original.innerWallSpeedMmPerS, c.innerWallSpeedMmPerS, 1e-6)
        assertEquals(original.sparseInfillSpeedMmPerS, c.sparseInfillSpeedMmPerS, 1e-6)
        assertEquals(original.topSurfaceSpeedMmPerS, c.topSurfaceSpeedMmPerS, 1e-6)
        assertEquals(original.supportSpeedMmPerS, c.supportSpeedMmPerS, 1e-6)
        assertEquals(original.travelSpeedMmPerS, c.travelSpeedMmPerS, 1e-6)
        assertEquals(original.firstLayerSpeedMmPerS, c.firstLayerSpeedMmPerS, 1e-6)
        assertEquals(original.maxVolumetricFlowMm3PerS, c.maxVolumetricFlowMm3PerS, 1e-6)
        assertEquals(original.defaultAccelerationMmPerS2, c.defaultAccelerationMmPerS2, 1e-6)
        assertEquals(original.outerWallAccelerationMmPerS2, c.outerWallAccelerationMmPerS2, 1e-6)
        assertEquals(original.supportMode, c.supportMode)
        assertEquals(original.supportBuildPlateOnly, c.supportBuildPlateOnly)
        assertEquals(original.overhangThresholdDeg, c.overhangThresholdDeg, 1e-6)
        assertEquals(original.supportZDistanceMm, c.supportZDistanceMm, 1e-6)
        assertEquals(original.supportXySeparationMm, c.supportXySeparationMm, 1e-6)
        assertEquals(original.supportInterfaceLayers, c.supportInterfaceLayers)
        assertEquals(original.adhesionType, c.adhesionType)
        assertEquals(original.brimWidthMm, c.brimWidthMm, 1e-6)
        assertEquals(original.skirtLoops, c.skirtLoops)
        assertEquals(original.skirtDistanceMm, c.skirtDistanceMm, 1e-6)
        assertEquals(original.nozzleTempFirstLayerC, c.nozzleTempFirstLayerC)
        assertEquals(original.nozzleTempOtherLayersC, c.nozzleTempOtherLayersC)
        assertEquals(original.bedTempFirstLayerC, c.bedTempFirstLayerC)
        assertEquals(original.bedTempOtherLayersC, c.bedTempOtherLayersC)
        assertEquals(original.chamberTempC, c.chamberTempC)
        assertEquals(original.retractionLengthMm, c.retractionLengthMm, 1e-6)
        assertEquals(original.retractionSpeedMmPerS, c.retractionSpeedMmPerS, 1e-6)
        assertEquals(original.zHopMm, c.zHopMm, 1e-6)
        assertEquals(original.fanMinPercent, c.fanMinPercent)
        assertEquals(original.fanMaxPercent, c.fanMaxPercent)
        assertEquals(original.auxFanPercent, c.auxFanPercent)
        assertEquals(original.exhaustFanPercent, c.exhaustFanPercent)
        assertEquals(original.pressureAdvanceK, c.pressureAdvanceK, 1e-6)
        assertEquals(original.primeTowerEnabled, c.primeTowerEnabled)
        assertEquals(original.primeTowerWidthMm, c.primeTowerWidthMm, 1e-6)
        assertEquals(original.flushVolumeMultiplier, c.flushVolumeMultiplier, 1e-6)
        assertEquals(original.customStartGcode, c.customStartGcode)
        assertEquals(original.customEndGcode, c.customEndGcode)
    }

    @Test
    fun rejectsMalformedJsonAndNonObjectRoot() {
        assertThrows(ProfileImportException.InvalidJson::class.java) {
            OrcaProfileManager.importProfileJson("{ not valid json")
        }
        assertThrows(ProfileImportException.InvalidJson::class.java) {
            OrcaProfileManager.importProfileJson("""["array-not-object"]""")
        }
    }

    @Test
    fun warnsOnUnresolvedParentAndStillAppliesLocalKeys() {
        val json =
            """
            {
              "name": "Standalone",
              "type": "process",
              "inherits": "NonExistent Vendor Preset",
              "wall_loops": "6"
            }
            """.trimIndent()
        val result = OrcaProfileManager.importProfileJson(json)
        assertEquals(6, result.config.wallLoops)
        assertTrue(result.warnings.any { it.contains("NonExistent Vendor Preset") })
    }

    @Test
    fun detectsCaseInsensitiveInheritanceCycleAndClampsExtremeLoopAndLayerCounts() {
        val library =
            mapOf(
                "NodeA" to parseObj("""{"name":"NodeA","inherits":"nodeB"}"""),
                "nodeB" to parseObj("""{"name":"nodeB","inherits":"NODEA"}"""),
            )
        val ex =
            assertThrows(ProfileImportException.InheritanceCycle::class.java) {
                OrcaProfileManager.importProfile(library.getValue("NodeA"), library = library)
            }
        assertEquals(listOf("NodeA", "nodeB", "NODEA"), ex.chain)

        val extremeJson =
            """
            {
              "name": "ExtremeValues",
              "type": "process",
              "wall_loops": 999999,
              "top_shell_layers": 50000,
              "bottom_shell_layers": 50000,
              "support_interface_top_layers": 1000,
              "skirt_loops": 5000
            }
            """.trimIndent()
        val result = OrcaProfileManager.importProfileJson(extremeJson)
        assertEquals(50, result.config.wallLoops)
        assertEquals(100, result.config.topShellLayers)
        assertEquals(100, result.config.bottomShellLayers)
        assertEquals(20, result.config.supportInterfaceLayers)
        assertEquals(20, result.config.skirtLoops)
    }

    @Test
    fun importsAndRoundTripsPhase3ProfileKeysAndAliases() {
        val base = SlicerConfig.fromPresets(printer = BuiltInPrinters.A1_MINI, filament = BuiltInFilaments.PLA)
        val aliasJson =
            """
            {
              "name": "Phase3 Alias Profile",
              "type": "process",
              "printer_model_id": "O1C",
              "nozzle_type": "hardened_steel",
              "seam_position": "aligned",
              "seam_slope_type": "contour",
              "wall_generator": "classic",
              "gap_fill_enabled": false,
              "bridge_flow": "0.82",
              "bridge_speed": "37.5",
              "slow_down_for_curled_perimeters": "0",
              "enable_pressure_advance": ["1"],
              "pressure_advance": ["0.0415"]
            }
            """.trimIndent()

        val imported = OrcaProfileManager.importProfileJson(aliasJson, baseConfig = base)
        assertTrue("Expected zero warnings: ${imported.warnings}", imported.warnings.isEmpty())
        assertTrue("Expected zero unsupported keys: ${imported.unsupportedKeys}", imported.unsupportedKeys.isEmpty())
        val c = imported.config
        assertEquals(true, c.nozzleIsHardened)
        assertEquals(SeamPosition.SCARF, c.seamPosition)
        assertEquals(false, c.arachneThinWallsEnabled)
        assertEquals(false, c.gapFillEnabled)
        assertEquals(0.82, c.bridgeFlowRatio, 1e-6)
        assertEquals(37.5, c.bridgeSpeedMmPerS, 1e-6)
        assertEquals(false, c.overhangSlowdownEnabled)
        assertEquals(0.0415, c.pressureAdvanceK, 1e-6)
        val activeSlot = c.amsSlots.first { it.slot1Based == c.activeAmsSlot1Based }
        assertEquals(0.0415, requireNotNull(activeSlot.pressureAdvanceOverrideK), 1e-6)

        val exported = OrcaProfileManager.exportProcessAndFilamentJson(c, "Phase3 Exported")
        val reimported = OrcaProfileManager.importProfileJson(exported, baseConfig = base)
        assertTrue("Round-trip warnings: ${reimported.warnings}", reimported.warnings.isEmpty())
        assertTrue("Round-trip unsupported keys: ${reimported.unsupportedKeys}", reimported.unsupportedKeys.isEmpty())
        val rc = reimported.config
        assertEquals(true, rc.nozzleIsHardened)
        assertEquals(SeamPosition.SCARF, rc.seamPosition)
        assertEquals(false, rc.arachneThinWallsEnabled)
        assertEquals(false, rc.gapFillEnabled)
        assertEquals(0.82, rc.bridgeFlowRatio, 1e-6)
        assertEquals(37.5, rc.bridgeSpeedMmPerS, 1e-6)
        assertEquals(false, rc.overhangSlowdownEnabled)
        assertEquals(0.0415, requireNotNull(rc.amsSlots.first { it.slot1Based == rc.activeAmsSlot1Based }.pressureAdvanceOverrideK), 1e-6)

        val brassJson =
            """
            {
              "name": "Brass Nozzle Check",
              "type": "machine",
              "nozzle_type": "brass",
              "wall_generator": "arachne",
              "enable_gap_fill": "1",
              "enable_overhang_speed": "1",
              "seam_position": "scarf",
              "enable_pressure_advance": ["0"],
              "pressure_advance": ["0.025"]
            }
            """.trimIndent()
        val brassResult = OrcaProfileManager.importProfileJson(brassJson, baseConfig = c)
        assertEquals(false, brassResult.config.nozzleIsHardened)
        assertEquals(true, brassResult.config.arachneThinWallsEnabled)
        assertEquals(true, brassResult.config.gapFillEnabled)
        assertEquals(true, brassResult.config.overhangSlowdownEnabled)
        assertEquals(SeamPosition.SCARF, brassResult.config.seamPosition)
        assertEquals(0.025, brassResult.config.pressureAdvanceK, 1e-6)
        assertEquals(null, brassResult.config.amsSlots.first().pressureAdvanceOverrideK)

        val stainlessJson = """{"name":"Stainless Check","nozzle_type":"stainless_steel"}"""
        assertEquals(false, OrcaProfileManager.importProfileJson(stainlessJson, baseConfig = c).config.nozzleIsHardened)
    }

    private fun parseObj(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject
}
