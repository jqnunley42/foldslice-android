package com.foldslice.app.viewmodel

import com.foldslice.app.data.AppThemeMode
import com.foldslice.app.data.CachedPrinterTelemetry
import com.foldslice.app.data.FoldSlicePreferencesState
import com.foldslice.app.data.RecentPlateSummary
import com.foldslice.app.data.SavedOrcaProfile
import com.foldslice.app.data.WorkspaceSnapshot
import com.foldslice.app.data.WorkspaceStore
import com.foldslice.app.security.SavedCompanionConfig
import com.foldslice.app.security.SavedPrinterProfile
import com.foldslice.bambu3mf.packager.ImportedBambuProject
import com.foldslice.bambu3mf.packager.ImportedPlate
import com.foldslice.bambu3mf.packager.PackagedPlateInput
import com.foldslice.bambu3mf.profile.OrcaProfileType
import com.foldslice.bambu3mf.profile.ProfileImportResult
import com.foldslice.bambulan.model.AmsTrayStatus
import com.foldslice.bambulan.model.BambuLanException
import com.foldslice.bambulan.model.BambuPrinterConfig
import com.foldslice.bambulan.model.BambuPrinterTelemetry
import com.foldslice.bambulan.model.DiscoveredBambuPrinter
import com.foldslice.bambulan.model.PrintControlCommand
import com.foldslice.bambulan.model.PrinterConnectionMode
import com.foldslice.bambulan.model.SendJobState
import com.foldslice.bambulan.model.ServerCertificateInfo
import com.foldslice.bambulan.model.UploadProgress
import com.foldslice.cadscript.CadCompileResult
import com.foldslice.cadscript.CadDiagnostic
import com.foldslice.cadscript.CadScriptCompiler
import com.foldslice.cadscript.CadScriptException
import com.foldslice.cadscript.CadScriptLanguage
import com.foldslice.slicercore.calibration.CalibrationTestType
import com.foldslice.slicercore.model.BuiltInFilaments
import com.foldslice.slicercore.model.BuiltInPrinters
import com.foldslice.slicercore.model.DemoMeshes
import com.foldslice.slicercore.model.FilamentSlotUsage
import com.foldslice.slicercore.model.HotendMode
import com.foldslice.slicercore.model.Mesh3D
import com.foldslice.slicercore.model.MoveType
import com.foldslice.slicercore.model.PlateObject
import com.foldslice.slicercore.model.PrintSummary
import com.foldslice.slicercore.model.SettingKey
import com.foldslice.slicercore.model.SlicedPlate
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.SlicerException
import com.foldslice.slicercore.model.SlicerWarningCode
import com.foldslice.slicercore.model.SlicingEngine
import com.foldslice.slicercore.model.StrengthPreset
import com.foldslice.slicercore.model.ToolpathBufferAccumulator
import com.foldslice.slicercore.transform.RotationAxis
import com.foldslice.viewport3d.gl.ToolpathColorMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class FoldSliceViewModelTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun demoLoadTransformLayFlatAndAutoArrange() = runTest(testDispatcher) {
        val harness = createHarness()
        val vm = harness.viewModel
        advanceUntilIdle()

        vm.loadDemoModel(DemoModelType.CALIBRATION_CUBE_20MM)
        advanceUntilIdle()
        val firstObj = vm.uiState.value.selectedObject
        assertNotNull(firstObj)
        assertEquals("Calibration Cube 20mm", firstObj!!.name)
        assertEquals(0.0, firstObj.worldBounds().min.z, 1e-4)

        val initialX = firstObj.transform.translationX
        vm.nudgeSelectedObject(dx = 10.0)
        assertEquals(initialX + 10.0, vm.uiState.value.selectedObject!!.transform.translationX, 1e-4)

        vm.rotateSelectedObject90(RotationAxis.X)
        assertEquals(0.0, vm.uiState.value.selectedObject!!.worldBounds().min.z, 1e-4)

        vm.scaleSelectedObjectPercent(150.0)
        assertEquals(30.0, vm.uiState.value.selectedObject!!.worldBounds().sizeX, 1e-3)

        vm.toggleLayFlatPickMode(true)
        assertTrue(vm.uiState.value.isLayFlatPickMode)
        vm.onFacePickedForLayFlat(firstObj.id, 4)
        assertFalse(vm.uiState.value.isLayFlatPickMode)
        assertEquals(0.0, vm.uiState.value.selectedObject!!.worldBounds().min.z, 1e-4)

        vm.duplicateSelectedObject()
        advanceUntilIdle()
        assertEquals(2, vm.uiState.value.objects.size)
        vm.autoArrangePlate()
        advanceUntilIdle()
        val boundsList = vm.uiState.value.objects.map { it.worldBounds() }
        assertTrue(boundsList.all { it.isWithin(BuiltInPrinters.H2C, HotendMode.LEFT) })

        vm.assignSelectedObjectAmsSlot(3)
        assertEquals(3, vm.uiState.value.selectedObject!!.amsSlot1Based)
        assertEquals(1, vm.uiState.value.selectedObject!!.hotendIndex)
    }

    @Test
    fun autoArrangeOutOfBoundsShowsMessageWithoutDroppingObjects() = runTest(testDispatcher) {
        val harness = createHarness()
        val vm = harness.viewModel
        advanceUntilIdle()

        vm.configOps.selectPrinter(BuiltInPrinters.A1_MINI.id)
        vm.loadDemoModel(DemoModelType.CALIBRATION_CUBE_20MM)
        advanceUntilIdle()
        vm.scaleSelectedObjectPercent(500.0)
        vm.duplicateSelectedObject()
        advanceUntilIdle()
        vm.duplicateSelectedObject()
        advanceUntilIdle()
        vm.duplicateSelectedObject()
        advanceUntilIdle()
        vm.autoArrangePlate()
        advanceUntilIdle()

        assertEquals(4, vm.uiState.value.objects.size)
        assertNotNull(vm.uiState.value.snackbarMessage)
    }

    @Test
    fun simpleAdvancedModifiedOnlyResetThermalClampingAndHardenedNozzleWarning() = runTest(testDispatcher) {
        val harness = createHarness()
        val vm = harness.viewModel
        advanceUntilIdle()

        assertEquals(BuiltInPrinters.H2C.id, vm.uiState.value.activePrinter.id)
        vm.configOps.assignFilamentToAmsSlot(1, BuiltInFilaments.ASA.id)
        assertEquals(60, vm.uiState.value.activeConfig.chamberTempC)

        vm.configOps.updateConfig { it.copy(wallLoops = 5, infillDensityPercent = 35) }
        assertTrue(SettingKey.WALL_LOOPS in vm.uiState.value.modifiedKeys)
        assertTrue(SettingKey.INFILL_DENSITY_PERCENT in vm.uiState.value.modifiedKeys)

        vm.configOps.resetSetting(SettingKey.WALL_LOOPS)
        assertFalse(SettingKey.WALL_LOOPS in vm.uiState.value.modifiedKeys)
        assertTrue(SettingKey.INFILL_DENSITY_PERCENT in vm.uiState.value.modifiedKeys)

        vm.configOps.selectStrengthPreset(StrengthPreset.STRONG)
        assertTrue(vm.uiState.value.modifiedKeys.isEmpty())

        // Phase 3 setters update config cleanly.
        vm.configOps.setOverhangSlowdownEnabled(false)
        vm.configOps.setBridgeFlowRatio(0.88)
        vm.configOps.setBridgeSpeedMmPerS(35.0)
        vm.configOps.setBridgeFanPercent(85)
        vm.configOps.setScarfSeamLengthMm(14.0)
        vm.configOps.setGapFillEnabled(false)
        vm.configOps.setArachneThinWallsEnabled(false)
        vm.configOps.setSlotPressureAdvanceOverride(1, 0.042)
        assertFalse(vm.uiState.value.activeConfig.overhangSlowdownEnabled)
        assertEquals(0.88, vm.uiState.value.activeConfig.bridgeFlowRatio, 1e-6)
        assertEquals(35.0, vm.uiState.value.activeConfig.bridgeSpeedMmPerS, 1e-6)
        assertEquals(85, vm.uiState.value.activeConfig.bridgeFanPercent)
        assertEquals(14.0, vm.uiState.value.activeConfig.scarfSeamLengthMm, 1e-6)
        assertFalse(vm.uiState.value.activeConfig.gapFillEnabled)
        assertFalse(vm.uiState.value.activeConfig.arachneThinWallsEnabled)
        assertEquals(0.042, vm.uiState.value.activeConfig.amsSlots.first().pressureAdvanceOverrideK!!, 1e-6)

        // Switching to A1_MINI (non-hardened default) with PETG-CF raises HARDENED_NOZZLE_REQUIRED.
        vm.configOps.assignFilamentToAmsSlot(1, BuiltInFilaments.PETG_CF.id)
        vm.configOps.selectPrinter(BuiltInPrinters.A1_MINI.id)
        assertFalse(vm.uiState.value.activeConfig.nozzleIsHardened)
        assertTrue(vm.uiState.value.preSliceWarnings.any { it.code == SlicerWarningCode.HARDENED_NOZZLE_REQUIRED })
        vm.configOps.setNozzleIsHardened(true)
        assertTrue(vm.uiState.value.preSliceWarnings.none { it.code == SlicerWarningCode.HARDENED_NOZZLE_REQUIRED })

        vm.configOps.selectPrinter(BuiltInPrinters.X1C.id)
        assertEquals(0, vm.uiState.value.activeConfig.chamberTempC)
        assertEquals(HotendMode.SINGLE, vm.uiState.value.activeConfig.hotendMode)
        vm.configOps.updateConfig { it.copy(customStartGcode = "M141 S60") }
        assertTrue(vm.uiState.value.gcodeValidation.hasErrors)
        vm.configOps.resetAllModifiedSettings()
        assertFalse(vm.uiState.value.gcodeValidation.hasErrors)
    }

    @Test
    fun orcaProfileImportSurfacesChainUnsupportedKeysAndPersists() = runTest(testDispatcher) {
        val harness = createHarness()
        harness.profileManager.nextImportResult =
            ProfileImportResult(
                config = SlicerConfig.fromPresets(printer = BuiltInPrinters.H2C).copy(layerHeightMm = 0.16),
                profileName = "Custom ASA Strong",
                profileType = OrcaProfileType.PROCESS,
                resolvedInheritanceChain = listOf("Custom ASA Strong", "0.16mm Optimal @BBL H2C", "fdm_process_common"),
                appliedKeys = setOf("layer_height", "wall_loops"),
                unsupportedKeys = setOf("fuzzy_skin_custom_flag"),
                warnings = listOf("Clamped chamber temp to printer limit."),
            )
        val vm = harness.viewModel
        advanceUntilIdle()

        vm.configOps.importOrcaProfileJson("""{"name":"Custom ASA Strong"}""")
        advanceUntilIdle()

        val dialog = vm.uiState.value.pendingDialog as PendingDialog.OrcaImportResult
        assertEquals(3, dialog.result.resolvedInheritanceChain.size)
        assertEquals(setOf("fuzzy_skin_custom_flag"), dialog.result.unsupportedKeys)
        assertEquals(listOf("Clamped chamber temp to printer limit."), dialog.result.warnings)
        assertEquals(0.16, vm.uiState.value.activeConfig.layerHeightMm, 1e-6)
        assertEquals(1, harness.prefs.savedProfiles.size)
    }

    @Test
    fun sliceUpdatesPreviewRecordsPlateRefreshesWidgetAndExportsFromFile() = runTest(testDispatcher) {
        val harness = createHarness()
        val vm = harness.viewModel
        advanceUntilIdle()

        vm.loadDemoModel(DemoModelType.CALIBRATION_CUBE_20MM)
        advanceUntilIdle()
        vm.slicePlate()
        advanceUntilIdle()

        val plate = vm.uiState.value.slicedPlate
        assertNotNull(plate)
        assertTrue(vm.uiState.value.showToolpathPreview)
        assertEquals(plate!!.toolpathBuffer.layerCount - 1, vm.uiState.value.selectedLayerIndex)
        assertEquals(0.4, vm.uiState.value.selectedLayerZHeightMm, 1e-4)
        assertEquals(1, harness.prefs.recentPlates.size)
        assertEquals(1, harness.widgetRefreshCount)

        vm.exportGcode3mf(shareSheet = false)
        advanceUntilIdle()
        val createEvent = vm.events.first() as FoldSliceUiEvent.LaunchCreateDocument
        assertTrue(createEvent.artifact.fileName.endsWith(".gcode.3mf"))
        assertNotNull(createEvent.artifact.sourceFile)
        assertTrue(createEvent.artifact.sourceFile!!.exists())
        assertTrue(createEvent.artifact.deleteSourceAfterUse)

        vm.exportRawGcode(shareSheet = false)
        advanceUntilIdle()
        val rawEvent = vm.events.first() as FoldSliceUiEvent.LaunchCreateDocument
        assertEquals(plate.gcodeFile, rawEvent.artifact.sourceFile)
        assertFalse(rawEvent.artifact.deleteSourceAfterUse)
    }

    @Test
    fun cancelSliceStopsMidSliceAndCleansUpCacheFile() = runTest(testDispatcher) {
        val sliceGate = CompletableDeferred<Unit>()
        val slicingEngine =
            object : SlicingEngine {
                override fun slice(
                    plateName: String,
                    objects: List<PlateObject>,
                    config: SlicerConfig,
                    isCancelled: () -> Boolean,
                    onProgress: (Float, String) -> Unit,
                    outputGcodeFile: File?,
                ): SlicedPlate {
                    onProgress(0.45f, "Planning layer 5 / 10")
                    if (isCancelled()) throw SlicerException.Cancelled()
                    while (!sliceGate.isCompleted) {
                        if (isCancelled()) throw SlicerException.Cancelled()
                        Thread.sleep(5)
                    }
                    return buildFakeSlicedPlate(plateName, config, outputGcodeFile ?: tempFolder.newFile())
                }
            }
        val harness = createHarness(slicingEngine = slicingEngine, useUnconfinedDefault = false)
        val vm = harness.viewModel
        advanceUntilIdle()

        vm.loadDemoModel(DemoModelType.CALIBRATION_CUBE_20MM)
        awaitPlateObjects(vm)
        vm.slicePlate()
        vm.cancelSlice()
        sliceGate.complete(Unit)
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isSlicing)
        assertNull(vm.uiState.value.slicedPlate)
        assertEquals("Slicing cancelled.", vm.uiState.value.snackbarMessage)
    }

    @Test
    fun cloudSafeUploadStreamsFromDiskFileDeletesTempAndPromptsTofu() = runTest(testDispatcher) {
        val harness = createHarness()
        val vm = harness.viewModel
        advanceUntilIdle()

        val profile =
            SavedPrinterProfile(
                displayName = "Workshop H2C",
                host = "192.168.1.50",
                serialNumber = "01P00A000000001",
                accessCode = "12345678",
                connectionMode = PrinterConnectionMode.CLOUD_SAFE,
            )
        vm.lanOps.savePrinterProfile(profile)
        vm.loadDemoModel(DemoModelType.CALIBRATION_CUBE_20MM)
        advanceUntilIdle()
        vm.slicePlate()
        advanceUntilIdle()

        val cert =
            ServerCertificateInfo(
                sha256Fingerprint = "AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99",
                subjectDn = "CN=Bambu H2C",
                issuerDn = "CN=Bambu H2C",
                notBeforeEpochMs = 1_700_000_000_000L,
                notAfterEpochMs = 1_900_000_000_000L,
            )
        harness.lan.nextBehavior = FakeLanService.Behavior.RequireTofu(cert)
        vm.lanOps.sendPlateToPrinter()
        advanceUntilIdle()

        val tofuDialog = vm.uiState.value.pendingDialog as PendingDialog.TofuApproval
        assertEquals(cert.sha256Fingerprint, tofuDialog.certificate.sha256Fingerprint)

        harness.lan.nextBehavior = FakeLanService.Behavior.UploadCloudSafe("/cache/plate.gcode.3mf")
        vm.lanOps.approveTofuCertificate()
        advanceUntilIdle()

        assertTrue("Expected file-based streaming upload", harness.packager.usedPackageToFile)
        assertTrue("Expected FileInputStream rather than ByteArrayInputStream", harness.lan.observedFileInputStream)
        val tempFile = requireNotNull(harness.packager.lastOutputFile)
        assertFalse("Temp upload 3MF must be deleted in finally", tempFile.exists())
        assertEquals(cert.sha256Fingerprint, harness.vault.stored?.approvedCertSha256Pin)
        assertEquals(PrinterConnectionMode.CLOUD_SAFE, harness.lan.lastSentConfig?.connectionMode)
        assertTrue(vm.uiState.value.lanSendPhase is LanSendPhase.CompletedCloudSafe)
    }

    @Test
    fun printControlAndLightAreBlockedInCloudSafeAndAllowedInLanDeveloper() = runTest(testDispatcher) {
        val harness = createHarness()
        val vm = harness.viewModel
        advanceUntilIdle()

        val cloudSafe =
            SavedPrinterProfile(
                displayName = "H2C Safe",
                host = "192.168.1.50",
                serialNumber = "01P00A000000001",
                accessCode = "12345678",
                connectionMode = PrinterConnectionMode.CLOUD_SAFE,
            )
        vm.lanOps.savePrinterProfile(cloudSafe)
        advanceUntilIdle()

        vm.lanOps.sendPrintControl(PrintControlCommand.PAUSE)
        advanceUntilIdle()
        assertTrue(harness.lan.sentControls.isEmpty())
        assertTrue(vm.uiState.value.snackbarMessage!!.contains("Cloud-Safe"))

        vm.lanOps.setChamberLight(true)
        advanceUntilIdle()
        assertTrue(harness.lan.sentLightStates.isEmpty())
        assertTrue(vm.uiState.value.snackbarMessage!!.contains("Cloud-Safe"))

        vm.lanOps.savePrinterProfile(cloudSafe.copy(connectionMode = PrinterConnectionMode.LAN_DEVELOPER))
        advanceUntilIdle()
        vm.lanOps.refreshPrinterTelemetry()
        advanceUntilIdle()
        vm.lanOps.sendPrintControl(PrintControlCommand.PAUSE)
        vm.lanOps.setChamberLight(true)
        advanceUntilIdle()

        assertEquals(listOf(PrintControlCommand.PAUSE), harness.lan.sentControls)
        assertEquals(listOf(true), harness.lan.sentLightStates)
        assertEquals(true, vm.uiState.value.lastTelemetry?.chamberLightOn)
    }

    @Test
    fun ssdpDiscoveryAndAmsSyncWorkCleanly() = runTest(testDispatcher) {
        val harness = createHarness()
        harness.ssdp.printers =
            listOf(
                DiscoveredBambuPrinter("192.168.1.60", "SN-01", "Workshop H2C", "H2C"),
                DiscoveredBambuPrinter("192.168.1.61", "SN-02", "Lab X1C", "X1C"),
            )
        harness.lan.nextTelemetry =
            BambuPrinterTelemetry.empty(1_750_000_000_000L).copy(
                gcodeState = "IDLE",
                amsTrays =
                listOf(
                    AmsTrayStatus(0, 0, "PETG", "1E88E5FF", 80),
                    AmsTrayStatus(0, 1, "EXOTIC_UNSUPPORTED", "FFFFFF00", 50),
                ),
            )
        val vm = harness.viewModel
        advanceUntilIdle()

        vm.lanOps.discoverPrintersOnWifi()
        advanceUntilIdle()
        assertEquals(2, vm.uiState.value.discoveredPrinters.size)
        assertFalse(vm.uiState.value.isDiscoveringPrinters)

        vm.lanOps.savePrinterProfile(
            SavedPrinterProfile("H2C", "192.168.1.60", "SN-01", "12345678"),
        )
        advanceUntilIdle()
        vm.lanOps.refreshPrinterTelemetry()
        advanceUntilIdle()
        vm.configOps.syncAmsFromPrinter()

        val slot1 = vm.uiState.value.activeConfig.amsSlots.first { it.slot1Based == 1 }
        assertEquals(BuiltInFilaments.PETG.id, slot1.filamentPresetId)
        assertEquals("#1E88E5", slot1.customColorHex)
        assertTrue(vm.uiState.value.snackbarMessage!!.contains("Unmatched"))
    }

    @Test
    fun undoRedoMultiPlateDragColorModeScaleAndProjectRoundTrip() = runTest(testDispatcher) {
        val harness = createHarness()
        val vm = harness.viewModel
        advanceUntilIdle()

        vm.workspaceOps.setToolpathColorMode(ToolpathColorMode.VOLUMETRIC_FLOW_MM3_PER_S)
        assertEquals(ToolpathColorMode.VOLUMETRIC_FLOW_MM3_PER_S, vm.uiState.value.toolpathColorMode)

        vm.loadDemoModel(DemoModelType.CALIBRATION_CUBE_20MM)
        advanceUntilIdle()
        val obj = vm.uiState.value.selectedObject!!
        val startX = obj.transform.translationX

        vm.workspaceOps.setDragMoveMode(true)
        vm.workspaceOps.onObjectDraggedOnPlate(obj.id, startX + 5.0, obj.transform.translationY)
        vm.workspaceOps.onObjectDraggedOnPlate(obj.id, startX + 15.0, obj.transform.translationY)
        vm.workspaceOps.onObjectDragFinished(obj.id)
        assertEquals(startX + 15.0, vm.uiState.value.selectedObject!!.transform.translationX, 1e-4)

        vm.workspaceOps.undo()
        assertEquals(startX, vm.uiState.value.selectedObject!!.transform.translationX, 1e-4)
        vm.workspaceOps.redo()
        assertEquals(startX + 15.0, vm.uiState.value.selectedObject!!.transform.translationX, 1e-4)

        vm.workspaceOps.setNonUniformScaleEnabled(true)
        vm.workspaceOps.scaleSelectedObjectAxes(120.0, 80.0, 150.0)
        val scaled = vm.uiState.value.selectedObject!!.transform
        assertEquals(120.0, scaled.scaleXPercent, 1e-4)
        assertEquals(80.0, scaled.scaleYPercent, 1e-4)
        assertEquals(150.0, scaled.scaleZPercent, 1e-4)

        vm.workspaceOps.setSelectedObjectRotationDeg(RotationAxis.Y, 22.5)
        assertEquals(22.5, vm.uiState.value.selectedObject!!.transform.rotationYDeg, 1e-4)
        assertEquals(0.0, vm.uiState.value.selectedObject!!.worldBounds().min.z, 1e-4)
        vm.workspaceOps.undo()
        assertEquals(0.0, vm.uiState.value.selectedObject!!.transform.rotationYDeg, 1e-4)
        vm.workspaceOps.redo()
        assertEquals(22.5, vm.uiState.value.selectedObject!!.transform.rotationYDeg, 1e-4)

        vm.workspaceOps.addPlate("Top Lid")
        assertEquals(2, vm.uiState.value.plates.size)
        assertEquals(1, vm.uiState.value.activePlateIndex)
        vm.workspaceOps.selectPlate(0)
        assertEquals(1, vm.uiState.value.objects.size)
        vm.workspaceOps.deletePlate(1)
        assertEquals(1, vm.uiState.value.plates.size)

        vm.workspaceOps.exportProject3mf(shareSheet = false)
        advanceUntilIdle()
        val exportEvent = vm.events.first() as FoldSliceUiEvent.LaunchCreateDocument
        assertEquals(ExportTarget.PROJECT_3MF, exportEvent.artifact.target)
        assertTrue(exportEvent.artifact.sourceFile!!.exists())

        harness.packager.nextImportedProject =
            ImportedBambuProject(
                plates =
                listOf(
                    ImportedPlate(
                        plateIndex1Based = 1,
                        plateName = "Imported A",
                        objects = listOf(PlateObject("imp_1", "Cube", DemoMeshes.calibrationCube20mm())),
                    ),
                    ImportedPlate(
                        plateIndex1Based = 2,
                        plateName = "Imported B",
                        objects = listOf(PlateObject("imp_2", "Arch", DemoMeshes.overhangTestArch())),
                    ),
                ),
                config = SlicerConfig.fromPresets(BuiltInPrinters.X1C),
                warnings = listOf("Imported notice"),
            )
        vm.workspaceOps.importProject3mf("sample.3mf") { ByteArrayInputStream(ByteArray(0)) }
        advanceUntilIdle()
        assertEquals(2, vm.uiState.value.plates.size)
        assertEquals("Imported A", vm.uiState.value.plates.first().name)
        assertEquals(BuiltInPrinters.X1C.id, vm.uiState.value.activePrinter.id)
    }

    @Test
    fun calibrationGeneratorsCreateDedicatedPlatesAndClampedOverrides() = runTest(testDispatcher) {
        val harness = createHarness()
        val vm = harness.viewModel
        advanceUntilIdle()

        vm.workspaceOps.generateCalibrationPlate(CalibrationTestType.PRESSURE_ADVANCE)
        assertTrue(vm.uiState.value.activeConfig.layerPaOverridesK.isNotEmpty())
        assertEquals(1, vm.uiState.value.objects.size)

        vm.workspaceOps.generateCalibrationPlate(CalibrationTestType.VOLUMETRIC_FLOW)
        assertTrue(vm.uiState.value.activeConfig.layerMaxVolumetricOverridesMm3PerS.isNotEmpty())

        vm.workspaceOps.generateCalibrationPlate(CalibrationTestType.TEMPERATURE_TOWER, startTempC = 230, endTempC = 190)
        assertTrue(vm.uiState.value.activeConfig.layerTempOverridesC.isNotEmpty())
        assertEquals(4, vm.uiState.value.plates.size)
    }

    @Test
    fun cadScriptStudioExtractsMarkdownEnforcesFreeCadApprovalAndRestoresWorkspace() = runTest(testDispatcher) {
        val harness = createHarness()
        val vm = harness.viewModel
        advanceUntilIdle()

        val geminiReply =
            """
            Here is your bracket:
            ```openscad
            // [Dimensions]
            width = 25; // [10:1:50]
            cube([width, 20, 10]);
            ```
            """.trimIndent()
        vm.cadOps.handleIncomingSharedText(geminiReply)
        assertTrue(vm.uiState.value.cadStudio.isOpen)
        assertEquals(CadScriptLanguage.OPENSCAD, vm.uiState.value.cadStudio.language)
        assertTrue(vm.uiState.value.cadStudio.extractedFromMarkdown)
        assertEquals(1, vm.uiState.value.cadStudio.customizerParameters.size)

        vm.cadOps.updateCadCustomizerParam("width", "35")
        assertTrue(vm.uiState.value.cadStudio.source.contains("width = 35;"))

        vm.cadOps.compileCadScript()
        advanceUntilIdle()
        assertNotNull(vm.uiState.value.cadStudio.compiledResult)
        vm.cadOps.placeCompiledCadOnPlate()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.cadStudio.isOpen)
        assertEquals(1, vm.uiState.value.objects.size)

        // FreeCAD Python requires explicit approval before calling companion client.
        vm.cadOps.handleIncomingScriptFile("part.py", "import FreeCAD\nimport Part\n")
        assertTrue(vm.uiState.value.cadStudio.needsFreeCadApproval)
        vm.cadOps.compileCadScript(userApprovedFreeCadExecution = false)
        advanceUntilIdle()
        assertEquals(0, harness.companionCompileCalls.get())
        assertTrue(vm.uiState.value.cadStudio.needsFreeCadApproval)

        // Save companion config and confirm bearer token never leaks into UiState.
        val secretToken = "tok-never-in-uistate-999"
        vm.cadOps.saveCompanionConfig("https://cad.home.arpa:8443", secretToken)
        advanceUntilIdle()
        assertFalse(vm.uiState.value.cadStudio.toString().contains(secretToken))
        assertTrue(vm.uiState.value.cadStudio.hasCompanionToken)

        vm.cadOps.compileCadScript(userApprovedFreeCadExecution = true)
        advanceUntilIdle()
        assertEquals(1, harness.companionCompileCalls.get())
        assertNotNull(vm.uiState.value.cadStudio.compiledResult)

        // Verify Gemini error repair prompt emits clipboard event.
        harness.companionShouldFail = true
        vm.cadOps.compileCadScript(userApprovedFreeCadExecution = true)
        advanceUntilIdle()
        vm.cadOps.copyCadErrorPromptForGemini()
        advanceUntilIdle()
        val clipEvent = vm.events.first() as FoldSliceUiEvent.CopyToClipboard
        assertTrue(clipEvent.text.contains("FreeCAD Python"))

        // Auto-save wrote workspace snapshot.
        assertTrue(harness.workspace.sweepCount >= 1)
        assertNotNull(harness.workspace.savedSnapshot)
    }

    @Test
    fun rapidCancelAndResliceUsesIndependentPerJobCancellationFlags() = runTest(testDispatcher) {
        val jobStarts = AtomicInteger(0)
        val firstJobGate = CompletableDeferred<Unit>()
        val firstJobSawCancel = AtomicBoolean(false)
        val secondJobSawCancel = AtomicBoolean(false)
        val engine =
            object : SlicingEngine {
                override fun slice(
                    plateName: String,
                    objects: List<PlateObject>,
                    config: SlicerConfig,
                    isCancelled: () -> Boolean,
                    onProgress: (Float, String) -> Unit,
                    outputGcodeFile: File?,
                ): SlicedPlate {
                    val runNumber = jobStarts.incrementAndGet()
                    if (runNumber == 1) {
                        while (!firstJobGate.isCompleted) {
                            Thread.sleep(5)
                        }
                        firstJobSawCancel.set(isCancelled())
                        if (isCancelled()) throw SlicerException.Cancelled()
                    } else {
                        secondJobSawCancel.set(isCancelled())
                    }
                    return buildFakeSlicedPlate(plateName, config, outputGcodeFile ?: tempFolder.newFile())
                }
            }
        val harness = createHarness(slicingEngine = engine, useUnconfinedDefault = false)
        val vm = harness.viewModel
        advanceUntilIdle()

        vm.loadDemoModel(DemoModelType.CALIBRATION_CUBE_20MM)
        awaitPlateObjects(vm)
        vm.slicePlate()
        val waitDeadline = System.currentTimeMillis() + 2_000L
        while (jobStarts.get() < 1 && System.currentTimeMillis() < waitDeadline) {
            advanceUntilIdle()
            Thread.sleep(5)
        }
        vm.cancelSlice()
        vm.slicePlate()
        firstJobGate.complete(Unit)
        val finishDeadline = System.currentTimeMillis() + 2_000L
        while ((vm.uiState.value.isSlicing || jobStarts.get() < 2) && System.currentTimeMillis() < finishDeadline) {
            advanceUntilIdle()
            Thread.sleep(10)
        }
        advanceUntilIdle()

        assertTrue("First cancelled job must observe cancellation", firstJobSawCancel.get())
        assertFalse("Second job must not inherit first job cancellation", secondJobSawCancel.get())
        assertNotNull("Second job result should be stored", vm.uiState.value.slicedPlate)
    }

    @Test
    fun amsMappingPinsEqualEndpointPinClearAndVaultResetNotice() = runTest(testDispatcher) {
        val validPin = "AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99"
        val compactPin = "sha256:" + validPin.replace(":", "").lowercase()
        assertTrue(FoldSliceDomainHelpers.pinsEqual(validPin, compactPin))
        assertFalse(FoldSliceDomainHelpers.pinsEqual("not-a-pin", "not-a-pin"))

        val baseConfig = SlicerConfig.fromPresets(BuiltInPrinters.H2C)
        val slot3Plate =
            buildFakeSlicedPlate("Slot3Only", baseConfig, tempFolder.newFile()).let { plate ->
                plate.copy(
                    summary = plate.summary.copy(
                        slotUsages = listOf(FilamentSlotUsage(3, "PLA", "#FFFFFF", 1.0, 3.0, 0.1)),
                    ),
                )
            }
        assertEquals(listOf(-1, -1, 2), FoldSliceDomainHelpers.buildAmsMapping(slot3Plate, emptyList()))

        val harness = createHarness(initialVaultNotice = "Vault reset due to Keystore invalidation.")
        harness.importer.errorToThrow = SlicerException.FileTooLarge(actualBytes = 150_000_000L)
        val vm = harness.viewModel
        advanceUntilIdle()
        assertEquals("Vault reset due to Keystore invalidation.", vm.uiState.value.vaultResetNotice)
        vm.dismissVaultResetNotice()
        assertNull(vm.uiState.value.vaultResetNotice)

        vm.importMeshStream("huge.stl", 150_000_000L) { ByteArrayInputStream(ByteArray(0)) }
        advanceUntilIdle()
        assertTrue(vm.uiState.value.snackbarMessage!!.contains("exceeds limit"))
    }

    private fun TestScope.awaitPlateObjects(vm: FoldSliceViewModel) {
        val deadline = System.currentTimeMillis() + 2_000L
        while (vm.uiState.value.objects.isEmpty() && System.currentTimeMillis() < deadline) {
            advanceUntilIdle()
            Thread.sleep(5)
        }
        assertTrue("Expected demo model to finish loading onto plate", vm.uiState.value.objects.isNotEmpty())
    }

    private fun createHarness(
        slicingEngine: SlicingEngine = FakeSlicingEngine(tempFolder),
        initialVaultNotice: String? = null,
        useUnconfinedDefault: Boolean = true,
    ): TestHarness {
        val importer = FakeMeshImporter()
        val packager = FakePlatePackager()
        val profileManager = FakeOrcaProfileManager()
        val lan = FakeLanService()
        val ssdp = FakeSsdpDiscoverer()
        val vault = FakeCredentialStore(resetNotice = initialVaultNotice)
        val prefs = FakePreferencesStore()
        val workspace = FakeWorkspaceStore()
        val companionCalls = AtomicInteger(0)
        val harnessRef = arrayOfNulls<TestHarness>(1)
        var refreshCount = 0
        val defaultDispatcher = if (useUnconfinedDefault) testDispatcher else Dispatchers.Default
        val deps =
            FoldSliceDependencies(
                meshImporter = importer,
                slicingEngine = slicingEngine,
                platePackager = packager,
                profileManager = profileManager,
                lanService = lan,
                credentialStore = vault,
                preferencesStore = prefs,
                widgetUpdater = WidgetUpdater { refreshCount += 1 },
                wifiStatusProvider = { true },
                openScadCompiler = FakeCadCompiler(tempFolder),
                companionClientFactory = {
                    object : CadScriptCompiler {
                        override suspend fun compile(
                            source: String,
                            language: CadScriptLanguage,
                            outputStlFile: File,
                            userApprovedExecution: Boolean,
                        ): CadCompileResult {
                            companionCalls.incrementAndGet()
                            if (harnessRef[0]?.companionShouldFail == true) {
                                throw CadScriptException.CompileFailed(
                                    diagnostics = listOf(CadDiagnostic(1, null, true, "Syntax error")),
                                    message = "FreeCAD failed",
                                )
                            }
                            return fakeCadResult(outputStlFile)
                        }
                    }
                },
                ssdpDiscoverer = ssdp,
                workspaceStore = workspace,
                sliceCacheFileProvider = { File(tempFolder.root, "foldslice_plate_${System.nanoTime()}.gcode") },
                tempExport3mfFileProvider = { File(tempFolder.root, "foldslice_export_${System.nanoTime()}.3mf") },
                cadOutputFileProvider = { label -> File(tempFolder.root, "foldslice_cad_${label}_${System.nanoTime()}.stl") },
                autoSaveDebounceMs = 0L,
                clockMs = { 1_750_000_000_000L },
                dispatchers = DispatchersProvider(main = testDispatcher, default = defaultDispatcher, io = testDispatcher),
            )
        val harness =
            TestHarness(
                viewModel = FoldSliceViewModel(deps),
                importer = importer,
                packager = packager,
                profileManager = profileManager,
                lan = lan,
                ssdp = ssdp,
                vault = vault,
                prefs = prefs,
                workspace = workspace,
                companionCompileCalls = companionCalls,
                refreshCountProvider = { refreshCount },
            )
        harnessRef[0] = harness
        return harness
    }

    private class TestHarness(
        val viewModel: FoldSliceViewModel,
        val importer: FakeMeshImporter,
        val packager: FakePlatePackager,
        val profileManager: FakeOrcaProfileManager,
        val lan: FakeLanService,
        val ssdp: FakeSsdpDiscoverer,
        val vault: FakeCredentialStore,
        val prefs: FakePreferencesStore,
        val workspace: FakeWorkspaceStore,
        val companionCompileCalls: AtomicInteger,
        private val refreshCountProvider: () -> Int,
    ) {
        var companionShouldFail: Boolean = false
        val widgetRefreshCount: Int
            get() = refreshCountProvider()
    }

    private class FakeMeshImporter : MeshImporterPort {
        var errorToThrow: RuntimeException? = null

        override fun parse(fileName: String, inputProvider: () -> InputStream, declaredSizeBytes: Long?): List<Mesh3D> {
            errorToThrow?.let { throw it }
            return emptyList()
        }
    }

    private class FakeSlicingEngine(private val tempFolder: TemporaryFolder) : SlicingEngine {
        override fun slice(
            plateName: String,
            objects: List<PlateObject>,
            config: SlicerConfig,
            isCancelled: () -> Boolean,
            onProgress: (Float, String) -> Unit,
            outputGcodeFile: File?,
        ): SlicedPlate {
            onProgress(0.5f, "Planning layers")
            onProgress(1.0f, "Complete")
            return buildFakeSlicedPlate(plateName, config, outputGcodeFile ?: tempFolder.newFile())
        }
    }

    private class FakePlatePackager : PlatePackagerPort {
        var usedPackageToFile: Boolean = false
        var lastOutputFile: File? = null
        var nextImportedProject: ImportedBambuProject? = null

        override fun packageToBytes(slicedPlate: SlicedPlate, objects: List<PlateObject>): ByteArray =
            "PK-FAKE-3MF".toByteArray(Charsets.UTF_8)

        override fun packageGcode3mfToFile(slicedPlate: SlicedPlate, objects: List<PlateObject>, destinationFile: File) {
            usedPackageToFile = true
            lastOutputFile = destinationFile
            destinationFile.writeBytes("PK-FAKE-STREAM-3MF".toByteArray(Charsets.UTF_8))
        }

        override fun packageProjectToFile(plates: List<PackagedPlateInput>, baseConfig: SlicerConfig, destinationFile: File) {
            lastOutputFile = destinationFile
            destinationFile.writeBytes("PK-FAKE-PROJECT-3MF".toByteArray(Charsets.UTF_8))
        }

        override fun readProject(inputStream: InputStream): ImportedBambuProject =
            requireNotNull(nextImportedProject) { "No fake project configured." }
    }

    private class FakeOrcaProfileManager : OrcaProfilePort {
        var nextImportResult: ProfileImportResult? = null

        override fun importProfileJson(jsonText: String, baseConfig: SlicerConfig, library: Map<String, JsonObject>): ProfileImportResult =
            nextImportResult ?: ProfileImportResult(
                config = baseConfig,
                profileName = "Default",
                profileType = OrcaProfileType.PROCESS,
                resolvedInheritanceChain = listOf("Default"),
                appliedKeys = emptySet(),
                unsupportedKeys = emptySet(),
                warnings = emptyList(),
            )

        override fun exportProcessAndFilamentJson(config: SlicerConfig, profileName: String): String =
            """{"name":"$profileName","layer_height":"${config.layerHeightMm}"}"""
    }

    private class FakeSsdpDiscoverer : SsdpDiscoveryPort {
        var printers: List<DiscoveredBambuPrinter> = emptyList()

        override fun observeDiscovery(timeoutMs: Long): Flow<DiscoveredBambuPrinter> = flow {
            for (printer in printers) {
                emit(printer)
            }
        }
    }

    private class FakeLanService : BambuLanPort {
        sealed interface Behavior {
            data class RequireTofu(val cert: ServerCertificateInfo) : Behavior

            data class Mismatch(val expected: String, val actual: ServerCertificateInfo) : Behavior

            data class UploadCloudSafe(val path: String) : Behavior

            data class UploadAndStart(val path: String) : Behavior
        }

        var nextBehavior: Behavior = Behavior.UploadCloudSafe("/cache/plate.gcode.3mf")
        var nextTelemetry: BambuPrinterTelemetry =
            BambuPrinterTelemetry.empty(updatedAtEpochMs = 1_750_000_000_000L).copy(gcodeState = "IDLE")
        var lastSentConfig: BambuPrinterConfig? = null
        var observedFileInputStream: Boolean = false
        val sentControls = mutableListOf<PrintControlCommand>()
        val sentLightStates = mutableListOf<Boolean>()

        override suspend fun probePrinterCertificate(host: String, port: Int): ServerCertificateInfo = ServerCertificateInfo(
            sha256Fingerprint = "AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99",
            subjectDn = "CN=Printer",
            issuerDn = "CN=Printer",
            notBeforeEpochMs = 1_700_000_000_000L,
            notAfterEpochMs = 1_900_000_000_000L,
        )

        override suspend fun fetchTelemetrySnapshot(config: BambuPrinterConfig): BambuPrinterTelemetry = nextTelemetry

        override fun sendJobToPrinter(
            config: BambuPrinterConfig,
            remoteFileName: String,
            totalBytes: Long,
            inputStreamProvider: () -> InputStream,
            subtaskName: String,
            useAms: Boolean,
            amsMapping: List<Int>,
            bedLeveling: Boolean,
            plateNumber: Int,
        ): Flow<SendJobState> = flow {
            lastSentConfig = config
            inputStreamProvider().use { stream ->
                observedFileInputStream = stream is FileInputStream
                stream.readBytes()
            }
            when (val behavior = nextBehavior) {
                is Behavior.RequireTofu -> throw BambuLanException.TofuApprovalRequired(behavior.cert)
                is Behavior.Mismatch -> throw BambuLanException.CertificatePinMismatch(behavior.expected, behavior.actual)
                is Behavior.UploadCloudSafe -> {
                    emit(SendJobState.Uploading(UploadProgress(totalBytes, totalBytes, "Uploading")))
                    emit(SendJobState.UploadedCloudSafe(behavior.path))
                }
                is Behavior.UploadAndStart -> {
                    emit(SendJobState.Uploading(UploadProgress(totalBytes, totalBytes, "Uploading")))
                    emit(SendJobState.StartingPrint(behavior.path))
                    emit(SendJobState.UploadedAndStarted(behavior.path))
                }
            }
        }

        override suspend fun sendPrintControl(config: BambuPrinterConfig, command: PrintControlCommand) {
            if (config.connectionMode != PrinterConnectionMode.LAN_DEVELOPER) {
                throw BambuLanException.CloudSafeModeBlocksControl("Blocked")
            }
            sentControls += command
        }

        override suspend fun setChamberLight(config: BambuPrinterConfig, enabled: Boolean) {
            if (config.connectionMode != PrinterConnectionMode.LAN_DEVELOPER) {
                throw BambuLanException.CloudSafeModeBlocksControl("Blocked")
            }
            sentLightStates += enabled
        }
    }

    private class FakeCredentialStore(
        var stored: SavedPrinterProfile? = null,
        var storedCompanion: SavedCompanionConfig? = null,
        private var resetNotice: String? = null,
    ) : PrinterCredentialStore {
        override fun loadPrinterProfile(): SavedPrinterProfile? = stored

        override fun savePrinterProfile(profile: SavedPrinterProfile) {
            stored = profile
        }

        override fun clearPrinterProfile() {
            stored = null
        }

        override fun loadCompanionConfig(): SavedCompanionConfig? = storedCompanion

        override fun saveCompanionConfig(config: SavedCompanionConfig) {
            storedCompanion = config
        }

        override fun clearCompanionConfig() {
            storedCompanion = null
        }

        override fun consumeVaultResetNotice(): String? {
            val out = resetNotice
            resetNotice = null
            return out
        }
    }

    private class FakeWorkspaceStore : WorkspaceStore {
        var savedSnapshot: WorkspaceSnapshot? = null
        var sweepCount: Int = 0

        override fun saveWorkspace(snapshot: WorkspaceSnapshot) {
            savedSnapshot = snapshot
        }

        override fun loadWorkspace(): WorkspaceSnapshot? = savedSnapshot

        override fun clearWorkspace() {
            savedSnapshot = null
        }

        override fun sweepStaleGcodeCache() {
            sweepCount += 1
        }
    }

    private class FakeCadCompiler(private val tempFolder: TemporaryFolder) : CadScriptCompiler {
        override suspend fun compile(
            source: String,
            language: CadScriptLanguage,
            outputStlFile: File,
            userApprovedExecution: Boolean,
        ): CadCompileResult = fakeCadResult(outputStlFile.takeIf { it.parentFile != null } ?: tempFolder.newFile())
    }

    private class FakePreferencesStore : PreferencesStore {
        private val flowState = MutableStateFlow(FoldSlicePreferencesState(activeSlicerConfig = SlicerConfig.fromPresets()))
        val savedProfiles = mutableListOf<SavedOrcaProfile>()
        val recentPlates = mutableListOf<RecentPlateSummary>()
        var lastTelemetry: CachedPrinterTelemetry? = null

        override val preferencesState: Flow<FoldSlicePreferencesState> = flowState

        override suspend fun setThemeMode(mode: AppThemeMode) {
            flowState.value = flowState.value.copy(themeMode = mode)
        }

        override suspend fun setAdvancedMode(enabled: Boolean) {
            flowState.value = flowState.value.copy(isAdvancedMode = enabled)
        }

        override suspend fun saveActiveSlicerConfig(config: SlicerConfig) {
            flowState.value = flowState.value.copy(activeSlicerConfig = config)
        }

        override suspend fun saveOrcaProfile(profile: SavedOrcaProfile) {
            savedProfiles.add(0, profile)
            flowState.value = flowState.value.copy(savedOrcaProfiles = savedProfiles.toList())
        }

        override suspend fun deleteOrcaProfile(profileId: String) {
            savedProfiles.removeAll { it.id == profileId }
            flowState.value = flowState.value.copy(savedOrcaProfiles = savedProfiles.toList())
        }

        override suspend fun recordRecentPlate(plate: RecentPlateSummary) {
            recentPlates.add(0, plate)
            flowState.value = flowState.value.copy(recentPlates = recentPlates.toList())
        }

        override suspend fun savePrinterTelemetry(telemetry: CachedPrinterTelemetry) {
            lastTelemetry = telemetry
            flowState.value = flowState.value.copy(lastPrinterTelemetry = telemetry)
        }
    }
}

private fun fakeCadResult(outputFile: File): CadCompileResult {
    val mesh = DemoMeshes.calibrationCube20mm()
    outputFile.writeBytes("FAKE-STL".toByteArray(Charsets.UTF_8))
    return CadCompileResult(
        stlFile = outputFile,
        meshes = listOf(mesh),
        triangleCount = mesh.triangles.size,
        bounds = mesh.bounds,
        warnings = emptyList(),
        sourceHash = "0".repeat(64),
    )
}

private fun buildFakeSlicedPlate(plateName: String, config: SlicerConfig, gcodeFile: File): SlicedPlate {
    gcodeFile.writeText("G28\nG1 X10 Y10 Z0.2 F1200\n", Charsets.UTF_8)
    val accum = ToolpathBufferAccumulator(initialSegmentCapacity = 4, initialLayerCapacity = 2)
    accum.addSegment(0f, 0f, 0.2f, 20f, 0f, 0.2f, MoveType.OUTER_WALL, 120f, 10f, 1)
    accum.finishLayer()
    accum.addSegment(0f, 0f, 0.4f, 20f, 0f, 0.4f, MoveType.OUTER_WALL, 120f, 10f, 1)
    accum.finishLayer()
    val buffer = accum.build()
    val heights = floatArrayOf(0.2f, 0.4f)
    val summary =
        PrintSummary(
            estimatedTimeSeconds = 1200,
            totalFilamentGrams = 12.5,
            totalFilamentMeters = 4.1,
            totalCostUsd = 0.25,
            peakNozzleTempC = config.nozzleTempFirstLayerC,
            peakBedTempC = config.bedTempFirstLayerC,
            peakChamberTempC = config.chamberTempC,
            slotUsages =
            listOf(
                FilamentSlotUsage(
                    slot1Based = 1,
                    filamentType = config.activeFilament().materialFamily,
                    colorHex = config.activeFilament().colorHex,
                    usedMeters = 4.1,
                    usedGrams = 12.5,
                    estimatedCostUsd = 0.25,
                ),
            ),
            layerCount = heights.size,
        )
    return SlicedPlate(
        plateName = plateName,
        printerPreset = config.resolvedPrinter(),
        config = config,
        toolpathBuffer = buffer,
        layerHeightsMm = heights,
        hasSupports = false,
        gcodeFile = gcodeFile,
        gcodeMd5Uppercase = "D41D8CD98F00B204E9800998ECF8427E",
        summary = summary,
    )
}
