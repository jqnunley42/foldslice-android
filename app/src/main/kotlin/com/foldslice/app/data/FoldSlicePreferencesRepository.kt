package com.foldslice.app.data

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.foldslice.bambu3mf.profile.OrcaProfileType
import com.foldslice.bambulan.model.AmsTrayStatus
import com.foldslice.bambulan.model.BambuHmsAlert
import com.foldslice.bambulan.model.BambuPrinterTelemetry
import com.foldslice.slicercore.model.PrintSummary
import com.foldslice.slicercore.model.SlicerConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException

private val Context.foldSlicePreferencesDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "foldslice_preferences",
)

/**
 * Application appearance modes persisted in Jetpack DataStore.
 */
@Serializable
enum class AppThemeMode(val displayName: String) {
    SYSTEM("System"),
    LIGHT("Light"),
    DARK("Dark"),
    AMOLED_PURE_BLACK("AMOLED Black"),
}

/**
 * Saved custom OrcaSlicer / Bambu Studio JSON profile entry.
 */
@Serializable
data class SavedOrcaProfile(
    val id: String,
    val name: String,
    val profileType: String = OrcaProfileType.UNKNOWN.name,
    val rawJson: String,
    val importedAtEpochMs: Long,
) {
    fun resolvedType(): OrcaProfileType = OrcaProfileType.entries.firstOrNull { it.name.equals(profileType, ignoreCase = true) }
        ?: OrcaProfileType.UNKNOWN
}

/**
 * Lightweight summary of a recent sliced plate persisted for the app and Glance home widget.
 */
@Serializable
data class RecentPlateSummary(
    val plateName: String,
    val printerName: String,
    val printerModelId: String,
    val nozzleMm: Double,
    val estimatedTimeSeconds: Int,
    val totalFilamentGrams: Double,
    val totalCostUsd: Double,
    val layerCount: Int,
    val slicedAtEpochMs: Long,
) {
    companion object {
        fun fromPrintSummary(
            plateName: String,
            printerName: String,
            printerModelId: String,
            nozzleMm: Double,
            summary: PrintSummary,
            slicedAtEpochMs: Long = System.currentTimeMillis(),
        ): RecentPlateSummary = RecentPlateSummary(
            plateName = plateName,
            printerName = printerName,
            printerModelId = printerModelId,
            nozzleMm = nozzleMm,
            estimatedTimeSeconds = summary.estimatedTimeSeconds,
            totalFilamentGrams = summary.totalFilamentGrams,
            totalCostUsd = summary.totalCostUsd,
            layerCount = summary.layerCount,
            slicedAtEpochMs = slicedAtEpochMs,
        )
    }
}

/**
 * Snapshot of the most recent Bambu Lab LAN printer telemetry refresh (or error notice).
 */
@Serializable
data class CachedPrinterTelemetry(
    val gcodeState: String,
    val progressPercent: Int,
    val currentLayer: Int,
    val totalLayers: Int,
    val remainingTimeMinutes: Int,
    val nozzleTempC: Double,
    val bedTempC: Double,
    val chamberTempC: Double?,
    val printerName: String,
    val updatedAtEpochMs: Long,
    val lastErrorMessage: String? = null,
    val hmsAlerts: List<BambuHmsAlert> = emptyList(),
    val chamberLightOn: Boolean? = null,
    val amsTrays: List<AmsTrayStatus> = emptyList(),
) {
    companion object {
        fun fromTelemetry(printerName: String, telemetry: BambuPrinterTelemetry): CachedPrinterTelemetry = CachedPrinterTelemetry(
            gcodeState = telemetry.gcodeState,
            progressPercent = telemetry.progressPercent,
            currentLayer = telemetry.currentLayer,
            totalLayers = telemetry.totalLayers,
            remainingTimeMinutes = telemetry.remainingTimeMinutes,
            nozzleTempC = telemetry.nozzleTempC,
            bedTempC = telemetry.bedTempC,
            chamberTempC = telemetry.chamberTempC,
            printerName = printerName,
            updatedAtEpochMs = telemetry.updatedAtEpochMs,
            lastErrorMessage = null,
            hmsAlerts = telemetry.hmsAlerts,
            chamberLightOn = telemetry.chamberLightOn,
            amsTrays = telemetry.amsTrays,
        )

        fun errorSnapshot(
            printerName: String,
            errorMessage: String,
            updatedAtEpochMs: Long = System.currentTimeMillis(),
            previous: CachedPrinterTelemetry? = null,
        ): CachedPrinterTelemetry = CachedPrinterTelemetry(
            gcodeState = previous?.gcodeState ?: "UNREACHABLE",
            progressPercent = previous?.progressPercent ?: 0,
            currentLayer = previous?.currentLayer ?: 0,
            totalLayers = previous?.totalLayers ?: 0,
            remainingTimeMinutes = previous?.remainingTimeMinutes ?: 0,
            nozzleTempC = previous?.nozzleTempC ?: 0.0,
            bedTempC = previous?.bedTempC ?: 0.0,
            chamberTempC = previous?.chamberTempC,
            printerName = printerName,
            updatedAtEpochMs = updatedAtEpochMs,
            lastErrorMessage = errorMessage,
            hmsAlerts = previous?.hmsAlerts ?: emptyList(),
            chamberLightOn = previous?.chamberLightOn,
            amsTrays = previous?.amsTrays ?: emptyList(),
        )
    }
}

/**
 * Aggregated snapshot of persisted FoldSlice preferences.
 */
data class FoldSlicePreferencesState(
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    val isAdvancedMode: Boolean = false,
    val activeSlicerConfig: SlicerConfig = SlicerConfig(),
    val savedOrcaProfiles: List<SavedOrcaProfile> = emptyList(),
    val recentPlates: List<RecentPlateSummary> = emptyList(),
    val lastPrinterTelemetry: CachedPrinterTelemetry? = null,
)

/**
 * Fault-tolerant JSON encoding/decoding helper for DataStore preference payloads.
 */
internal object FoldSlicePreferencesCodec {
    val json: Json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    fun decodeThemeMode(raw: String?): AppThemeMode = raw?.let { value ->
        AppThemeMode.entries.firstOrNull { it.name == value }
    } ?: AppThemeMode.SYSTEM

    fun decodeSlicerConfig(raw: String?, onCorrupt: (String) -> Unit): SlicerConfig {
        if (raw.isNullOrBlank()) {
            return SlicerConfig()
        }
        return try {
            json.decodeFromString<SlicerConfig>(raw)
        } catch (error: SerializationException) {
            onCorrupt("Corrupt active SlicerConfig JSON (${error.javaClass.simpleName}); using defaults.")
            SlicerConfig()
        } catch (error: IllegalArgumentException) {
            onCorrupt("Invalid active SlicerConfig payload (${error.javaClass.simpleName}); using defaults.")
            SlicerConfig()
        }
    }

    fun decodeOrcaProfiles(raw: String?, onCorrupt: (String) -> Unit): List<SavedOrcaProfile> {
        if (raw.isNullOrBlank()) {
            return emptyList()
        }
        return try {
            json.decodeFromString<List<SavedOrcaProfile>>(raw)
        } catch (error: SerializationException) {
            onCorrupt("Corrupt Orca profiles JSON (${error.javaClass.simpleName}); using empty list.")
            emptyList()
        } catch (error: IllegalArgumentException) {
            onCorrupt("Invalid Orca profiles payload (${error.javaClass.simpleName}); using empty list.")
            emptyList()
        }
    }

    fun decodeRecentPlates(raw: String?, maxCount: Int, onCorrupt: (String) -> Unit): List<RecentPlateSummary> {
        if (raw.isNullOrBlank()) {
            return emptyList()
        }
        return try {
            json.decodeFromString<List<RecentPlateSummary>>(raw).take(maxCount)
        } catch (error: SerializationException) {
            onCorrupt("Corrupt recent plates JSON (${error.javaClass.simpleName}); using empty list.")
            emptyList()
        } catch (error: IllegalArgumentException) {
            onCorrupt("Invalid recent plates payload (${error.javaClass.simpleName}); using empty list.")
            emptyList()
        }
    }

    fun decodeTelemetry(raw: String?, onCorrupt: (String) -> Unit): CachedPrinterTelemetry? {
        if (raw.isNullOrBlank()) {
            return null
        }
        return try {
            json.decodeFromString<CachedPrinterTelemetry>(raw)
        } catch (error: SerializationException) {
            onCorrupt("Corrupt cached telemetry JSON (${error.javaClass.simpleName}); clearing snapshot.")
            null
        } catch (error: IllegalArgumentException) {
            onCorrupt("Invalid cached telemetry payload (${error.javaClass.simpleName}); clearing snapshot.")
            null
        }
    }

    fun prependRecentPlate(existing: List<RecentPlateSummary>, plate: RecentPlateSummary, maxCount: Int): List<RecentPlateSummary> =
        (listOf(plate) + existing).take(maxCount)
}

/**
 * Jetpack DataStore repository persisting theme, mode, active [SlicerConfig], saved OrcaSlicer/
 * Bambu Studio JSON profiles, recent sliced plate summaries (capped at [MAX_RECENT_PLATES]), and
 * the last LAN printer telemetry snapshot.
 *
 * Corrupt JSON entries fall back cleanly to safe defaults without crashing.
 */
class FoldSlicePreferencesRepository(
    private val dataStore: DataStore<Preferences>,
    private val logger: (String) -> Unit = { message -> Log.w(LOG_TAG, message) },
) {
    private val safePreferences: Flow<Preferences> =
        dataStore.data.catch { error ->
            if (error is IOException) {
                logger("Error reading FoldSlice preferences (${error.javaClass.simpleName}); emitting defaults.")
                emit(emptyPreferences())
            } else {
                throw error
            }
        }

    val preferencesState: Flow<FoldSlicePreferencesState> =
        safePreferences.map { prefs ->
            FoldSlicePreferencesState(
                themeMode = FoldSlicePreferencesCodec.decodeThemeMode(prefs[KEY_THEME_MODE]),
                isAdvancedMode = prefs[KEY_ADVANCED_MODE] ?: false,
                activeSlicerConfig =
                FoldSlicePreferencesCodec.decodeSlicerConfig(prefs[KEY_ACTIVE_SLICER_CONFIG], logger),
                savedOrcaProfiles =
                FoldSlicePreferencesCodec.decodeOrcaProfiles(prefs[KEY_SAVED_ORCA_PROFILES], logger),
                recentPlates =
                FoldSlicePreferencesCodec.decodeRecentPlates(prefs[KEY_RECENT_PLATES], MAX_RECENT_PLATES, logger),
                lastPrinterTelemetry =
                FoldSlicePreferencesCodec.decodeTelemetry(prefs[KEY_LAST_TELEMETRY], logger),
            )
        }

    val themeMode: Flow<AppThemeMode> =
        safePreferences.map { prefs ->
            FoldSlicePreferencesCodec.decodeThemeMode(prefs[KEY_THEME_MODE])
        }

    val isAdvancedMode: Flow<Boolean> =
        safePreferences.map { prefs ->
            prefs[KEY_ADVANCED_MODE] ?: false
        }

    val activeSlicerConfig: Flow<SlicerConfig> =
        safePreferences.map { prefs ->
            FoldSlicePreferencesCodec.decodeSlicerConfig(prefs[KEY_ACTIVE_SLICER_CONFIG], logger)
        }

    val savedOrcaProfiles: Flow<List<SavedOrcaProfile>> =
        safePreferences.map { prefs ->
            FoldSlicePreferencesCodec.decodeOrcaProfiles(prefs[KEY_SAVED_ORCA_PROFILES], logger)
        }

    val recentPlates: Flow<List<RecentPlateSummary>> =
        safePreferences.map { prefs ->
            FoldSlicePreferencesCodec.decodeRecentPlates(prefs[KEY_RECENT_PLATES], MAX_RECENT_PLATES, logger)
        }

    val lastPrinterTelemetry: Flow<CachedPrinterTelemetry?> =
        safePreferences.map { prefs ->
            FoldSlicePreferencesCodec.decodeTelemetry(prefs[KEY_LAST_TELEMETRY], logger)
        }

    suspend fun setThemeMode(mode: AppThemeMode) {
        dataStore.edit { prefs ->
            prefs[KEY_THEME_MODE] = mode.name
        }
    }

    suspend fun setAdvancedMode(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_ADVANCED_MODE] = enabled
        }
    }

    suspend fun saveActiveSlicerConfig(config: SlicerConfig) {
        val encoded = FoldSlicePreferencesCodec.json.encodeToString(config)
        dataStore.edit { prefs ->
            prefs[KEY_ACTIVE_SLICER_CONFIG] = encoded
        }
    }

    suspend fun saveOrcaProfile(profile: SavedOrcaProfile) {
        dataStore.edit { prefs ->
            val current = FoldSlicePreferencesCodec.decodeOrcaProfiles(prefs[KEY_SAVED_ORCA_PROFILES], logger)
            val updated = listOf(profile) + current.filterNot { it.id == profile.id }
            prefs[KEY_SAVED_ORCA_PROFILES] = FoldSlicePreferencesCodec.json.encodeToString(updated)
        }
    }

    suspend fun deleteOrcaProfile(profileId: String) {
        dataStore.edit { prefs ->
            val current = FoldSlicePreferencesCodec.decodeOrcaProfiles(prefs[KEY_SAVED_ORCA_PROFILES], logger)
            val updated = current.filterNot { it.id == profileId }
            prefs[KEY_SAVED_ORCA_PROFILES] = FoldSlicePreferencesCodec.json.encodeToString(updated)
        }
    }

    suspend fun recordRecentPlate(plate: RecentPlateSummary) {
        dataStore.edit { prefs ->
            val current =
                FoldSlicePreferencesCodec.decodeRecentPlates(
                    raw = prefs[KEY_RECENT_PLATES],
                    maxCount = MAX_RECENT_PLATES,
                    onCorrupt = logger,
                )
            val updated = FoldSlicePreferencesCodec.prependRecentPlate(current, plate, MAX_RECENT_PLATES)
            prefs[KEY_RECENT_PLATES] = FoldSlicePreferencesCodec.json.encodeToString(updated)
        }
    }

    suspend fun clearRecentPlates() {
        dataStore.edit { prefs ->
            prefs.remove(KEY_RECENT_PLATES)
        }
    }

    suspend fun savePrinterTelemetry(telemetry: CachedPrinterTelemetry) {
        val encoded = FoldSlicePreferencesCodec.json.encodeToString(telemetry)
        dataStore.edit { prefs ->
            prefs[KEY_LAST_TELEMETRY] = encoded
        }
    }

    suspend fun savePrinterTelemetryError(printerName: String, errorMessage: String, updatedAtEpochMs: Long = System.currentTimeMillis()) {
        dataStore.edit { prefs ->
            val previous = FoldSlicePreferencesCodec.decodeTelemetry(prefs[KEY_LAST_TELEMETRY], logger)
            val snapshot =
                CachedPrinterTelemetry.errorSnapshot(
                    printerName = printerName,
                    errorMessage = errorMessage,
                    updatedAtEpochMs = updatedAtEpochMs,
                    previous = previous,
                )
            prefs[KEY_LAST_TELEMETRY] = FoldSlicePreferencesCodec.json.encodeToString(snapshot)
        }
    }

    suspend fun clearPrinterTelemetry() {
        dataStore.edit { prefs ->
            prefs.remove(KEY_LAST_TELEMETRY)
        }
    }

    companion object {
        const val MAX_RECENT_PLATES: Int = 5
        private const val LOG_TAG: String = "FoldSlicePrefsRepo"

        private val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
        private val KEY_ADVANCED_MODE = booleanPreferencesKey("advanced_mode")
        private val KEY_ACTIVE_SLICER_CONFIG = stringPreferencesKey("active_slicer_config_json")
        private val KEY_SAVED_ORCA_PROFILES = stringPreferencesKey("saved_orca_profiles_json")
        private val KEY_RECENT_PLATES = stringPreferencesKey("recent_plates_json")
        private val KEY_LAST_TELEMETRY = stringPreferencesKey("last_printer_telemetry_json")

        fun create(context: Context): FoldSlicePreferencesRepository =
            FoldSlicePreferencesRepository(context.applicationContext.foldSlicePreferencesDataStore)
    }
}
