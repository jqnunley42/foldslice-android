package com.foldslice.app.viewmodel

import com.foldslice.app.data.AppThemeMode
import com.foldslice.app.data.FoldSlicePreferencesState
import com.foldslice.app.data.RecentPlateSummary
import com.foldslice.app.data.SavedOrcaProfile
import com.foldslice.app.security.SavedPrinterProfile
import com.foldslice.bambu3mf.profile.OrcaProfileType
import com.foldslice.bambu3mf.profile.ProfileImportResult
import com.foldslice.bambulan.model.BambuLanException
import com.foldslice.bambulan.model.BambuPrinterConfig
import com.foldslice.bambulan.model.BambuPrinterTelemetry
import com.foldslice.bambulan.model.PrinterConnectionMode
import com.foldslice.bambulan.model.SendJobState
import com.foldslice.bambulan.model.ServerCertificateInfo
import com.foldslice.bambulan.model.UploadProgress
import com.foldslice.slicercore.model.BuiltInFilaments
import com.foldslice.slicercore.model.BuiltInPrinters
import com.foldslice.slicercore.model.FilamentSlotUsage
import com.foldslice.slicercore.model.HotendMode
import com.foldslice.slicercore.model.Mesh3D
import com.foldslice.slicercore.model.MoveType
import com.foldslice.slicercore.model.PlateObject
import com.foldslice.slicercore.model.PrintSummary
import com.foldslice.slicercore.model.SettingKey
import com.foldslice.slicercore.model.SlicedLayer
import com.foldslice.slicercore.model.SlicedPlate
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.SlicerException
import com.foldslice.slicercore.model.SlicingEngine
import com.foldslice.slicercore.model.StrengthPreset
import com.foldslice.slicercore.model.ToolpathSegment
import com.foldslice.slicercore.transform.RotationAxis
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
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
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream

@OptIn(ExperimentalCoroutinesApi::class)
class FoldSliceViewModelTest {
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
        assertEquals(
            initialX + 10.0,
            vm.uiState.value.selectedObject!!
                .transform.translationX,
            1e-4,
        )

        vm.rotateSelectedObject90(RotationAxis.X)
        assertEquals(
            0.0,
            vm.uiState.value.selectedObject!!
                .worldBounds()
                .min.z,
            1e-4,
        )

        vm.scaleSelectedObjectPercent(150.0)
        assertEquals(
            30.0,
            vm.uiState.value.selectedObject!!
                .worldBounds()
                .sizeX,
            1e-3,
        )

        vm.toggleLayFlatPickMode(true)
        assertTrue(vm.uiState.value.isLayFlatPickMode)
        vm.onFacePickedForLayFlat(firstObj.id, 4)
        assertFalse(vm.uiState.value.isLayFlatPickMode)
        assertEquals(
            0.0,
            vm.uiState.value.selectedObject!!
                .worldBounds()
                .min.z,
            1e-4,
        )

        vm.duplicateSelectedObject()
        advanceUntilIdle()
        assertEquals(2, vm.uiState.value.objects.size)
        vm.autoArrangePlate()
        advanceUntilIdle()
        val boundsList =
            vm.uiState.value.objects
                .map { it.worldBounds() }
        assertTrue(boundsList.all { it.isWithin(BuiltInPrinters.H2C, HotendMode.LEFT) })

        vm.assignSelectedObjectAmsSlot(3)
        assertEquals(
            3,
            vm.uiState.value.selectedObject!!
                .amsSlot1Based,
        )
        assertEquals(
            1,
            vm.uiState.value.selectedObject!!
                .hotendIndex,
        )
    }

    @Test
    fun autoArrangeOutOfBoundsShowsMessageWithoutDroppingObjects() = runTest(testDispatcher) {
        val harness = createHarness()
        val vm = harness.viewModel
        advanceUntilIdle()

        vm.configOps.selectPrinter(BuiltInPrinters.A1_MINI.id)
        vm.loadDemoModel(DemoModelType.CALIBRATION_CUBE_20MM)
        advanceUntilIdle()
        vm.scaleSelectedObjectPercent(500.0) // 100mm cube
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
    fun simpleAdvancedModifiedOnlyResetAndThermalClamping() = runTest(testDispatcher) {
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
        assertTrue(
            vm.uiState.value.modifiedKeys
                .isEmpty(),
        )

        // Switching from H2C (active 65C chamber, dual nozzle) -> X1C (passive chamber, single nozzle) clamps cleanly.
        vm.configOps.selectPrinter(BuiltInPrinters.X1C.id)
        assertEquals(0, vm.uiState.value.activeConfig.chamberTempC)
        assertEquals(HotendMode.SINGLE, vm.uiState.value.activeConfig.hotendMode)
        assertFalse(vm.uiState.value.activePrinter.hasActiveChamber)

        // Custom G-code exceeding X1C chamber limit triggers live validation error.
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
        assertEquals(
            "Custom ASA Strong",
            harness.prefs.savedProfiles
                .first()
                .name,
        )
    }

    @Test
    fun sliceUpdatesPreviewRecordsPlateAndRefreshesWidget() = runTest(testDispatcher) {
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
        assertEquals(plate!!.layers.lastIndex, vm.uiState.value.selectedLayerIndex)
        assertEquals(1, harness.prefs.recentPlates.size)
        assertEquals(1, harness.widgetRefreshCount)

        vm.exportGcode3mf(shareSheet = false)
        advanceUntilIdle()
        val createEvent = vm.events.first() as FoldSliceUiEvent.LaunchCreateDocument
        assertTrue(createEvent.artifact.fileName.endsWith(".gcode.3mf"))
        assertTrue(createEvent.artifact.bytes.isNotEmpty())
    }

    @Test
    fun cancelSliceStopsMidSliceCleanly() = runTest(testDispatcher) {
        val sliceGate = CompletableDeferred<Unit>()
        val slicingEngine =
            object : SlicingEngine {
                override fun slice(
                    plateName: String,
                    objects: List<PlateObject>,
                    config: SlicerConfig,
                    isCancelled: () -> Boolean,
                    onProgress: (Float, String) -> Unit,
                ): SlicedPlate {
                    onProgress(0.45f, "Planning layer 5 / 10")
                    if (isCancelled()) {
                        throw SlicerException.Cancelled()
                    }
                    while (!sliceGate.isCompleted) {
                        if (isCancelled()) {
                            throw SlicerException.Cancelled()
                        }
                        Thread.sleep(5)
                    }
                    return buildFakeSlicedPlate(plateName, config)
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
    fun cloudSafeUploadPromptsTofuApprovalPinsAndCompletesWithoutAutoStart() = runTest(testDispatcher) {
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

        assertEquals(cert.sha256Fingerprint, harness.vault.stored?.approvedCertSha256Pin)
        assertEquals(PrinterConnectionMode.CLOUD_SAFE, harness.lan.lastSentConfig?.connectionMode)
        assertFalse(
            harness.lan.lastSentConfig!!
                .connectionMode.allowsAutoStartPrint,
        )
        val complete = vm.uiState.value.pendingDialog as PendingDialog.CloudSafeUploadComplete
        assertEquals("/cache/plate.gcode.3mf", complete.remotePath)
        assertTrue(vm.uiState.value.lanSendPhase is LanSendPhase.CompletedCloudSafe)

        vm.lanOps.onBambuHandyUnavailable()
        assertTrue(
            vm.uiState.value.snackbarMessage!!
                .contains("Bambu Handy"),
        )
    }

    @Test
    fun certificateMismatchAlertAndLanDeveloperAutoStart() = runTest(testDispatcher) {
        val expectedPin = "11:11:11:11:11:11:11:11:11:11:11:11:11:11:11:11:11:11:11:11:11:11:11:11:11:11:11:11:11:11:11:11"
        val newCert =
            ServerCertificateInfo(
                sha256Fingerprint = "22:22:22:22:22:22:22:22:22:22:22:22:22:22:22:22:22:22:22:22:22:22:22:22:22:22:22:22:22:22:22:22",
                subjectDn = "CN=New Cert",
                issuerDn = "CN=New Cert",
                notBeforeEpochMs = 1_700_000_000_000L,
                notAfterEpochMs = 1_900_000_000_000L,
            )
        val harness = createHarness()
        val vm = harness.viewModel
        advanceUntilIdle()

        vm.lanOps.savePrinterProfile(
            SavedPrinterProfile(
                displayName = "Lab H2C",
                host = "192.168.1.99",
                serialNumber = "01P00A000000002",
                accessCode = "87654321",
                approvedCertSha256Pin = expectedPin,
                connectionMode = PrinterConnectionMode.LAN_DEVELOPER,
            ),
        )
        vm.loadDemoModel(DemoModelType.CALIBRATION_CUBE_20MM)
        advanceUntilIdle()
        vm.slicePlate()
        advanceUntilIdle()

        harness.lan.nextBehavior = FakeLanService.Behavior.Mismatch(expectedPin, newCert)
        vm.lanOps.sendPlateToPrinter()
        advanceUntilIdle()

        val mismatch = vm.uiState.value.pendingDialog as PendingDialog.CertMismatchAlert
        assertEquals(expectedPin, mismatch.expectedPin)
        assertEquals(newCert.sha256Fingerprint, mismatch.actualCertificate.sha256Fingerprint)

        // Reject keeps old pin intact.
        vm.lanOps.rejectCertificateDialog()
        assertEquals(expectedPin, harness.vault.stored?.approvedCertSha256Pin)
        assertEquals(PendingDialog.None, vm.uiState.value.pendingDialog)

        // Re-trigger and explicitly trust new pin -> proceeds in LAN_DEVELOPER and auto-starts!
        harness.lan.nextBehavior = FakeLanService.Behavior.Mismatch(expectedPin, newCert)
        vm.lanOps.sendPlateToPrinter()
        advanceUntilIdle()

        harness.lan.nextBehavior = FakeLanService.Behavior.UploadAndStart("/cache/plate.gcode.3mf")
        vm.lanOps.trustNewCertificateAfterMismatch()
        advanceUntilIdle()

        assertEquals(newCert.sha256Fingerprint, harness.vault.stored?.approvedCertSha256Pin)
        assertTrue(
            harness.lan.lastSentConfig!!
                .connectionMode.allowsAutoStartPrint,
        )
        assertTrue(vm.uiState.value.pendingDialog is PendingDialog.LanDeveloperUploadComplete)
        assertTrue(vm.uiState.value.lanSendPhase is LanSendPhase.CompletedStarted)
    }

    @Test
    fun vaultResetNoticeAndMeshImportErrorAreSurfaced() = runTest(testDispatcher) {
        val harness = createHarness(initialVaultNotice = "Vault reset due to Keystore invalidation.")
        harness.importer.errorToThrow = SlicerException.FileTooLarge(actualBytes = 150_000_000L)
        val vm = harness.viewModel
        advanceUntilIdle()

        assertEquals("Vault reset due to Keystore invalidation.", vm.uiState.value.vaultResetNotice)
        vm.dismissVaultResetNotice()
        assertNull(vm.uiState.value.vaultResetNotice)

        vm.importMeshStream(
            fileName = "huge.stl",
            declaredSizeBytes = 150_000_000L,
            inputProvider = { ByteArrayInputStream(ByteArray(0)) },
        )
        advanceUntilIdle()
        assertFalse(vm.uiState.value.isBusyImportingMesh)
        assertTrue(
            vm.uiState.value.snackbarMessage!!
                .contains("exceeds limit"),
        )

        harness.importer.errorToThrow = IllegalArgumentException("MALFORMED UTF-8")
        vm.importMeshStream(
            fileName = "bad.3mf",
            declaredSizeBytes = 10L,
            inputProvider = { ByteArrayInputStream(ByteArray(0)) },
        )
        advanceUntilIdle()
        assertFalse(vm.uiState.value.isBusyImportingMesh)
        assertTrue(vm.uiState.value.snackbarMessage!!.contains("Malformed format"))
    }

    @Test
    fun amsMappingPinsEqualEndpointPinClearTelemetryPersistenceAndPendingExport() = runTest(testDispatcher) {
        // pinsEqual rejects malformed identical strings and accepts equivalent canonical formats
        val validPin = "AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99"
        val compactPin = "sha256:" + validPin.replace(":", "").lowercase()
        assertTrue(FoldSliceDomainHelpers.pinsEqual(validPin, compactPin))
        assertFalse(FoldSliceDomainHelpers.pinsEqual("not-a-pin", "not-a-pin"))
        assertFalse(FoldSliceDomainHelpers.pinsEqual("", ""))

        // Positional ams_mapping for slot-3-only and slots-1-and-3 prints
        val baseConfig = SlicerConfig.fromPresets(BuiltInPrinters.H2C)
        val slot3Plate =
            buildFakeSlicedPlate("Slot3Only", baseConfig).let { plate ->
                plate.copy(
                    summary = plate.summary.copy(
                        slotUsages = listOf(FilamentSlotUsage(3, "PLA", "#FFFFFF", 1.0, 3.0, 0.1)),
                    ),
                )
            }
        assertEquals(listOf(-1, -1, 2), FoldSliceDomainHelpers.buildAmsMapping(slot3Plate, emptyList()))

        val slot1And3Plate =
            slot3Plate.copy(
                summary = slot3Plate.summary.copy(
                    slotUsages =
                    listOf(
                        FilamentSlotUsage(1, "PLA", "#00AE42", 1.0, 3.0, 0.1),
                        FilamentSlotUsage(3, "PETG", "#1E88E5", 1.0, 3.0, 0.1),
                    ),
                ),
            )
        assertEquals(listOf(0, -1, 2), FoldSliceDomainHelpers.buildAmsMapping(slot1And3Plate, emptyList()))

        val harness = createHarness()
        val vm = harness.viewModel
        advanceUntilIdle()

        // Pending export artifact survives in ViewModel and is cleared on consume
        val artifact = ExportedArtifact(ExportTarget.RAW_GCODE, "plate.gcode", "text/plain", "G28\n".toByteArray())
        vm.setPendingExportArtifact(artifact)
        assertEquals(artifact, vm.consumePendingExportArtifact())
        assertNull(vm.consumePendingExportArtifact())

        // Changing host or ftpsPort clears stale approvedCertSha256Pin
        val initialProfile =
            SavedPrinterProfile(
                displayName = "H2C",
                host = "192.168.1.50",
                serialNumber = "01P00A000000001",
                accessCode = "12345678",
                approvedCertSha256Pin = validPin,
            )
        vm.lanOps.savePrinterProfile(initialProfile)
        advanceUntilIdle()
        assertEquals(validPin, harness.vault.stored?.approvedCertSha256Pin)

        // refreshPrinterTelemetry persists telemetry and refreshes Glance widget
        vm.lanOps.refreshPrinterTelemetry()
        advanceUntilIdle()
        assertNotNull(harness.prefs.lastTelemetry)
        assertEquals("IDLE", harness.prefs.lastTelemetry?.gcodeState)
        assertEquals(1, harness.widgetRefreshCount)

        // Host change clears stale pin
        vm.lanOps.savePrinterProfile(initialProfile.copy(host = "192.168.1.51"))
        advanceUntilIdle()
        assertNull(harness.vault.stored?.approvedCertSha256Pin)

        // Port change clears stale pin
        vm.lanOps.savePrinterProfile(initialProfile.copy(host = "192.168.1.51", approvedCertSha256Pin = validPin))
        advanceUntilIdle()
        assertEquals(validPin, harness.vault.stored?.approvedCertSha256Pin)
        vm.lanOps.savePrinterProfile(initialProfile.copy(host = "192.168.1.51", ftpsPort = 1990, approvedCertSha256Pin = validPin))
        advanceUntilIdle()
        assertNull(harness.vault.stored?.approvedCertSha256Pin)
    }

    @Test
    fun rapidCancelAndResliceUsesIndependentPerJobCancellationFlags() = runTest(testDispatcher) {
        val jobStarts = java.util.concurrent.atomic.AtomicInteger(0)
        val firstJobGate = CompletableDeferred<Unit>()
        val firstJobSawCancel = java.util.concurrent.atomic.AtomicBoolean(false)
        val secondJobSawCancel = java.util.concurrent.atomic.AtomicBoolean(false)
        val engine =
            object : SlicingEngine {
                override fun slice(
                    plateName: String,
                    objects: List<PlateObject>,
                    config: SlicerConfig,
                    isCancelled: () -> Boolean,
                    onProgress: (Float, String) -> Unit,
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
                    return buildFakeSlicedPlate(plateName, config)
                }
            }
        val harness = createHarness(slicingEngine = engine, useUnconfinedDefault = false)
        val vm = harness.viewModel
        advanceUntilIdle()

        vm.loadDemoModel(DemoModelType.CALIBRATION_CUBE_20MM)
        awaitPlateObjects(vm)
        vm.slicePlate()
        // Wait for run #1 to enter engine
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

    private fun kotlinx.coroutines.test.TestScope.awaitPlateObjects(vm: FoldSliceViewModel) {
        val deadline = System.currentTimeMillis() + 2_000L
        while (vm.uiState.value.objects.isEmpty() && System.currentTimeMillis() < deadline) {
            advanceUntilIdle()
            Thread.sleep(5)
        }
        assertTrue("Expected demo model to finish loading onto plate", vm.uiState.value.objects.isNotEmpty())
    }

    private fun createHarness(
        slicingEngine: SlicingEngine = FakeSlicingEngine(),
        initialVaultNotice: String? = null,
        useUnconfinedDefault: Boolean = true,
    ): TestHarness {
        val importer = FakeMeshImporter()
        val packager = FakePlatePackager()
        val profileManager = FakeOrcaProfileManager()
        val lan = FakeLanService()
        val vault = FakeCredentialStore(resetNotice = initialVaultNotice)
        val prefs = FakePreferencesStore()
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
                clockMs = { 1_750_000_000_000L },
                dispatchers =
                DispatchersProvider(
                    main = testDispatcher,
                    default = defaultDispatcher,
                    io = testDispatcher,
                ),
            )
        return TestHarness(
            viewModel = FoldSliceViewModel(deps),
            importer = importer,
            profileManager = profileManager,
            lan = lan,
            vault = vault,
            prefs = prefs,
            refreshCountProvider = { refreshCount },
        )
    }

    private class TestHarness(
        val viewModel: FoldSliceViewModel,
        val importer: FakeMeshImporter,
        val profileManager: FakeOrcaProfileManager,
        val lan: FakeLanService,
        val vault: FakeCredentialStore,
        val prefs: FakePreferencesStore,
        private val refreshCountProvider: () -> Int,
    ) {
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

    private class FakeSlicingEngine : SlicingEngine {
        override fun slice(
            plateName: String,
            objects: List<PlateObject>,
            config: SlicerConfig,
            isCancelled: () -> Boolean,
            onProgress: (Float, String) -> Unit,
        ): SlicedPlate {
            onProgress(0.5f, "Planning layers")
            onProgress(1.0f, "Complete")
            return buildFakeSlicedPlate(plateName, config)
        }
    }

    private class FakePlatePackager : PlatePackagerPort {
        override fun packageToBytes(slicedPlate: SlicedPlate, objects: List<PlateObject>): ByteArray =
            "PK-FAKE-3MF".toByteArray(Charsets.UTF_8)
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

    private class FakeLanService : BambuLanPort {
        sealed interface Behavior {
            data class RequireTofu(val cert: ServerCertificateInfo) : Behavior

            data class Mismatch(val expected: String, val actual: ServerCertificateInfo) : Behavior

            data class UploadCloudSafe(val path: String) : Behavior

            data class UploadAndStart(val path: String) : Behavior
        }

        var nextBehavior: Behavior = Behavior.UploadCloudSafe("/cache/plate.gcode.3mf")
        var lastSentConfig: BambuPrinterConfig? = null

        override suspend fun probePrinterCertificate(host: String, port: Int): ServerCertificateInfo = ServerCertificateInfo(
            sha256Fingerprint = "AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99",
            subjectDn = "CN=Printer",
            issuerDn = "CN=Printer",
            notBeforeEpochMs = 1_700_000_000_000L,
            notAfterEpochMs = 1_900_000_000_000L,
        )

        override suspend fun fetchTelemetrySnapshot(config: BambuPrinterConfig): BambuPrinterTelemetry =
            BambuPrinterTelemetry.empty(updatedAtEpochMs = 1_750_000_000_000L).copy(gcodeState = "IDLE")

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
    }

    private class FakeCredentialStore(var stored: SavedPrinterProfile? = null, private var resetNotice: String? = null) :
        PrinterCredentialStore {
        override fun loadPrinterProfile(): SavedPrinterProfile? = stored

        override fun savePrinterProfile(profile: SavedPrinterProfile) {
            stored = profile
        }

        override fun clearPrinterProfile() {
            stored = null
        }

        override fun consumeVaultResetNotice(): String? {
            val out = resetNotice
            resetNotice = null
            return out
        }
    }

    private class FakePreferencesStore : PreferencesStore {
        private val flowState = MutableStateFlow(FoldSlicePreferencesState(activeSlicerConfig = SlicerConfig.fromPresets()))
        val savedProfiles = mutableListOf<SavedOrcaProfile>()
        val recentPlates = mutableListOf<RecentPlateSummary>()
        var lastTelemetry: com.foldslice.app.data.CachedPrinterTelemetry? = null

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

        override suspend fun savePrinterTelemetry(telemetry: com.foldslice.app.data.CachedPrinterTelemetry) {
            lastTelemetry = telemetry
            flowState.value = flowState.value.copy(lastPrinterTelemetry = telemetry)
        }
    }
}

private fun buildFakeSlicedPlate(plateName: String, config: SlicerConfig): SlicedPlate {
    val seg =
        ToolpathSegment(
            startX = 0f,
            startY = 0f,
            startZ = 0.2f,
            endX = 20f,
            endY = 0f,
            endZ = 0.2f,
            moveType = MoveType.OUTER_WALL,
            extrudedMm3 = 1.2,
            feedrateMmPerS = 120.0,
        )
    val layers =
        listOf(
            SlicedLayer(index = 0, zHeightMm = 0.2, layerHeightMm = 0.2, segments = listOf(seg)),
            SlicedLayer(index = 1, zHeightMm = 0.4, layerHeightMm = 0.2, segments = listOf(seg)),
        )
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
            layerCount = layers.size,
        )
    return SlicedPlate(
        plateName = plateName,
        printerPreset = config.resolvedPrinter(),
        config = config,
        layers = layers,
        gcode = "G28\nG1 X10 Y10 Z0.2 F1200\n",
        summary = summary,
    )
}
