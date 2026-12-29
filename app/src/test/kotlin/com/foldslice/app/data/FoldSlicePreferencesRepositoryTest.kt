package com.foldslice.app.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.foldslice.bambu3mf.profile.OrcaProfileType
import com.foldslice.bambulan.model.AmsTrayStatus
import com.foldslice.bambulan.model.BambuHmsAlert
import com.foldslice.bambulan.model.BambuPrinterTelemetry
import com.foldslice.bambulan.model.HmsSeverity
import com.foldslice.slicercore.model.PrintSummary
import com.foldslice.slicercore.model.SlicerConfig
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class FoldSlicePreferencesRepositoryTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun persistsThemeModeAdvancedModeAndActiveSlicerConfig() = runTest {
        val repo = createRepository(this)

        assertEquals(AppThemeMode.SYSTEM, repo.themeMode.first())
        assertFalse(repo.isAdvancedMode.first())
        assertEquals(SlicerConfig(), repo.activeSlicerConfig.first())

        val customConfig =
            SlicerConfig(
                printerPresetId = "bambu_h2c",
                nozzleDiameterMm = 0.6,
                layerHeightMm = 0.24,
                infillDensityPercent = 30,
            )
        repo.setThemeMode(AppThemeMode.AMOLED_PURE_BLACK)
        repo.setAdvancedMode(true)
        repo.saveActiveSlicerConfig(customConfig)

        val state = repo.preferencesState.first()
        assertEquals(AppThemeMode.AMOLED_PURE_BLACK, state.themeMode)
        assertTrue(state.isAdvancedMode)
        assertEquals(customConfig, state.activeSlicerConfig)
    }

    @Test
    fun capsRecentPlatesAtFiveNewestFirst() = runTest {
        val repo = createRepository(this)

        for (index in 1..7) {
            repo.recordRecentPlate(
                RecentPlateSummary.fromPrintSummary(
                    plateName = "Plate $index",
                    printerName = "Bambu Lab H2C",
                    printerModelId = "H2C",
                    nozzleMm = 0.4,
                    summary =
                    PrintSummary(
                        estimatedTimeSeconds = index * 600,
                        totalFilamentGrams = index * 12.5,
                        totalFilamentMeters = index * 4.0,
                        totalCostUsd = index * 0.45,
                        peakNozzleTempC = 220,
                        peakBedTempC = 60,
                        peakChamberTempC = 0,
                        slotUsages = emptyList(),
                        layerCount = index * 20,
                    ),
                    slicedAtEpochMs = 1_700_000_000_000L + index,
                ),
            )
        }

        val plates = repo.recentPlates.first()
        assertEquals(FoldSlicePreferencesRepository.MAX_RECENT_PLATES, plates.size)
        assertEquals(
            listOf("Plate 7", "Plate 6", "Plate 5", "Plate 4", "Plate 3"),
            plates.map { it.plateName },
        )
    }

    @Test
    fun savesReplacesAndDeletesCustomOrcaProfiles() = runTest {
        val repo = createRepository(this)
        val profileA =
            SavedOrcaProfile(
                id = "prof-a",
                name = "PLA Fast",
                profileType = OrcaProfileType.PROCESS.name,
                rawJson = """{"type":"process","layer_height":"0.2"}""",
                importedAtEpochMs = 1_000L,
            )
        val profileB =
            SavedOrcaProfile(
                id = "prof-b",
                name = "PETG Strong",
                profileType = "UNKNOWN_FUTURE_TYPE",
                rawJson = """{"name":"PETG Strong"}""",
                importedAtEpochMs = 2_000L,
            )
        val updatedA = profileA.copy(name = "PLA Fast v2", importedAtEpochMs = 3_000L)

        repo.saveOrcaProfile(profileA)
        repo.saveOrcaProfile(profileB)
        repo.saveOrcaProfile(updatedA)

        val saved = repo.savedOrcaProfiles.first()
        assertEquals(listOf("prof-a", "prof-b"), saved.map { it.id })
        assertEquals("PLA Fast v2", saved.first().name)
        assertEquals(OrcaProfileType.PROCESS, saved.first().resolvedType())
        assertEquals(OrcaProfileType.UNKNOWN, saved.last().resolvedType())

        repo.deleteOrcaProfile("prof-a")
        assertEquals(listOf("prof-b"), repo.savedOrcaProfiles.first().map { it.id })
    }

    @Test
    fun savesTelemetryAndPreservesPreviousValuesOnErrorSnapshot() = runTest {
        val repo = createRepository(this)
        assertNull(repo.lastPrinterTelemetry.first())

        val telemetry =
            CachedPrinterTelemetry.fromTelemetry(
                printerName = "H2C Studio",
                telemetry =
                BambuPrinterTelemetry(
                    gcodeState = "RUNNING",
                    progressPercent = 42,
                    currentLayer = 84,
                    totalLayers = 200,
                    remainingTimeMinutes = 55,
                    nozzleTempC = 220.4,
                    nozzleTargetTempC = 220.0,
                    bedTempC = 60.1,
                    bedTargetTempC = 60.0,
                    chamberTempC = 44.5,
                    amsTrays = emptyList(),
                    subtaskName = "Bracket.gcode.3mf",
                    wifiSignalDbm = -52,
                    updatedAtEpochMs = 5_000L,
                ),
            )
        repo.savePrinterTelemetry(telemetry)
        assertEquals(telemetry, repo.lastPrinterTelemetry.first())

        repo.savePrinterTelemetryError(
            printerName = "H2C Studio",
            errorMessage = "Printer unreachable on local Wi-Fi.",
            updatedAtEpochMs = 6_000L,
        )
        val errored = requireNotNull(repo.lastPrinterTelemetry.first())
        assertEquals("RUNNING", errored.gcodeState)
        assertEquals(42, errored.progressPercent)
        assertEquals(220.4, errored.nozzleTempC, 0.01)
        assertEquals("Printer unreachable on local Wi-Fi.", errored.lastErrorMessage)
        assertEquals(6_000L, errored.updatedAtEpochMs)
    }

    @Test
    fun corruptJsonAndUnknownEnumFallBackSafelyWithoutCrashing() = runTest {
        val warnings = mutableListOf<String>()
        val dataStore =
            PreferenceDataStoreFactory.create(
                scope = TestScope(UnconfinedTestDispatcher(testScheduler)),
                produceFile = { tempFolder.newFile("corrupt.preferences_pb") },
            )
        dataStore.edit { prefs ->
            prefs[stringPreferencesKey("theme_mode")] = "NON_EXISTENT_THEME"
            prefs[stringPreferencesKey("active_slicer_config_json")] = "{corrupt"
            prefs[stringPreferencesKey("saved_orca_profiles_json")] = "not-a-json-array"
            prefs[stringPreferencesKey("recent_plates_json")] = """[{"broken":true}]"""
            prefs[stringPreferencesKey("last_printer_telemetry_json")] = "42"
        }

        val repo = FoldSlicePreferencesRepository(dataStore = dataStore, logger = { warnings.add(it) })
        val state = repo.preferencesState.first()

        assertEquals(AppThemeMode.SYSTEM, state.themeMode)
        assertEquals(SlicerConfig(), state.activeSlicerConfig)
        assertTrue(state.savedOrcaProfiles.isEmpty())
        assertTrue(state.recentPlates.isEmpty())
        assertNull(state.lastPrinterTelemetry)
        assertNotNull(warnings.firstOrNull())
        assertEquals(4, warnings.size)
    }

    @Test
    fun persistsHmsAlertsChamberLightAndReadsLegacyTelemetryJson() = runTest {
        val alert =
            BambuHmsAlert(
                attrHex = "0300-1000",
                codeHex = "0001-0002",
                severity = HmsSeverity.WARNING,
                title = "Extruder warning",
                actionHint = "Check filament path.",
            )
        val tray = AmsTrayStatus(amsIndex = 0, trayIndex = 0, filamentType = "PETG", colorHex = "#1E88E5FF", remainPercent = 75)
        val repo = createRepository(this)
        val cached =
            CachedPrinterTelemetry.fromTelemetry(
                printerName = "H2C",
                telemetry =
                BambuPrinterTelemetry(
                    gcodeState = "RUNNING",
                    progressPercent = 12,
                    currentLayer = 4,
                    totalLayers = 100,
                    remainingTimeMinutes = 30,
                    nozzleTempC = 240.0,
                    nozzleTargetTempC = 240.0,
                    bedTempC = 70.0,
                    bedTargetTempC = 70.0,
                    chamberTempC = 35.0,
                    amsTrays = listOf(tray),
                    subtaskName = "Part.gcode.3mf",
                    wifiSignalDbm = -50,
                    updatedAtEpochMs = 1_000L,
                    hmsAlerts = listOf(alert),
                    chamberLightOn = true,
                ),
            )
        repo.savePrinterTelemetry(cached)
        assertEquals(listOf(alert), repo.lastPrinterTelemetry.first()?.hmsAlerts)
        assertEquals(true, repo.lastPrinterTelemetry.first()?.chamberLightOn)
        assertEquals(listOf(tray), repo.lastPrinterTelemetry.first()?.amsTrays)

        repo.savePrinterTelemetryError("H2C", "Offline", updatedAtEpochMs = 2_000L)
        val afterErr = requireNotNull(repo.lastPrinterTelemetry.first())
        assertEquals(listOf(alert), afterErr.hmsAlerts)
        assertEquals(true, afterErr.chamberLightOn)
        assertEquals(listOf(tray), afterErr.amsTrays)

        val legacyJson =
            """{"gcodeState":"IDLE","progressPercent":0,"currentLayer":0,"totalLayers":0,""" +
                """"remainingTimeMinutes":0,"nozzleTempC":25.0,"bedTempC":25.0,"chamberTempC":null,""" +
                """"printerName":"X1C","updatedAtEpochMs":500}"""
        val decoded = FoldSlicePreferencesCodec.decodeTelemetry(legacyJson) { error("Unexpected warning: $it") }
        assertNotNull(decoded)
        assertTrue(decoded!!.hmsAlerts.isEmpty())
        assertNull(decoded.chamberLightOn)
        assertTrue(decoded.amsTrays.isEmpty())
    }

    private fun createRepository(scope: TestScope): FoldSlicePreferencesRepository {
        val dataStore =
            PreferenceDataStoreFactory.create(
                scope = TestScope(UnconfinedTestDispatcher(scope.testScheduler)),
                produceFile = { tempFolder.newFile("prefs_${System.nanoTime()}.preferences_pb") },
            )
        return FoldSlicePreferencesRepository(dataStore = dataStore, logger = {})
    }
}
