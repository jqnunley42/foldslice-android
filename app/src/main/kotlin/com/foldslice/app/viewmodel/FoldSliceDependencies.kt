package com.foldslice.app.viewmodel

import android.content.Context
import com.foldslice.app.data.AppThemeMode
import com.foldslice.app.data.FoldSlicePreferencesRepository
import com.foldslice.app.data.FoldSlicePreferencesState
import com.foldslice.app.data.RecentPlateSummary
import com.foldslice.app.data.SavedOrcaProfile
import com.foldslice.app.network.WifiNetworkSocketBinder
import com.foldslice.app.security.SavedPrinterProfile
import com.foldslice.app.security.TinkCredentialVault
import com.foldslice.app.widget.updateFoldSliceWidgets
import com.foldslice.bambu3mf.packager.Bambu3mfPackager
import com.foldslice.bambu3mf.profile.OrcaProfileManager
import com.foldslice.bambu3mf.profile.ProfileImportResult
import com.foldslice.bambulan.BambuLanProtocolConstants
import com.foldslice.bambulan.BambuLanService
import com.foldslice.bambulan.model.BambuPrinterConfig
import com.foldslice.bambulan.model.BambuPrinterTelemetry
import com.foldslice.bambulan.model.SendJobState
import com.foldslice.bambulan.model.ServerCertificateInfo
import com.foldslice.bambulan.tls.TofuTlsSocketConnector
import com.foldslice.slicercore.engine.FoldSliceEngine
import com.foldslice.slicercore.model.Mesh3D
import com.foldslice.slicercore.model.PlateObject
import com.foldslice.slicercore.model.SlicedPlate
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.SlicingEngine
import com.foldslice.slicercore.parser.MeshImportService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonObject
import java.io.InputStream

interface MeshImporterPort {
    fun parse(fileName: String, inputProvider: () -> InputStream, declaredSizeBytes: Long? = null): List<Mesh3D>
}

interface PlatePackagerPort {
    fun packageToBytes(slicedPlate: SlicedPlate, objects: List<PlateObject>): ByteArray
}

interface OrcaProfilePort {
    fun importProfileJson(jsonText: String, baseConfig: SlicerConfig, library: Map<String, JsonObject> = emptyMap()): ProfileImportResult

    fun exportProcessAndFilamentJson(config: SlicerConfig, profileName: String): String
}

interface BambuLanPort {
    suspend fun probePrinterCertificate(host: String, port: Int = BambuLanProtocolConstants.FTPS_IMPLICIT_TLS_PORT): ServerCertificateInfo

    suspend fun fetchTelemetrySnapshot(config: BambuPrinterConfig): BambuPrinterTelemetry

    fun sendJobToPrinter(
        config: BambuPrinterConfig,
        remoteFileName: String,
        totalBytes: Long,
        inputStreamProvider: () -> InputStream,
        subtaskName: String,
        useAms: Boolean,
        amsMapping: List<Int>,
        bedLeveling: Boolean,
        plateNumber: Int,
    ): Flow<SendJobState>
}

interface PrinterCredentialStore {
    fun loadPrinterProfile(): SavedPrinterProfile?

    fun savePrinterProfile(profile: SavedPrinterProfile)

    fun clearPrinterProfile()

    fun consumeVaultResetNotice(): String?
}

interface PreferencesStore {
    val preferencesState: Flow<FoldSlicePreferencesState>

    suspend fun setThemeMode(mode: AppThemeMode)

    suspend fun setAdvancedMode(enabled: Boolean)

    suspend fun saveActiveSlicerConfig(config: SlicerConfig)

    suspend fun saveOrcaProfile(profile: SavedOrcaProfile)

    suspend fun deleteOrcaProfile(profileId: String)

    suspend fun recordRecentPlate(plate: RecentPlateSummary)

    suspend fun savePrinterTelemetry(telemetry: com.foldslice.app.data.CachedPrinterTelemetry)
}

fun interface WidgetUpdater {
    suspend fun refresh()
}

data class DispatchersProvider(
    val main: CoroutineDispatcher = Dispatchers.Main,
    val default: CoroutineDispatcher = Dispatchers.Default,
    val io: CoroutineDispatcher = Dispatchers.IO,
)

enum class ExportTarget(val extension: String, val mimeType: String) {
    GCODE_3MF(
        extension = ".gcode.3mf",
        mimeType = "application/vnd.ms-package.3dmanufacturing-3dmodel",
    ),
    RAW_GCODE(
        extension = ".gcode",
        mimeType = "text/plain",
    ),
    ORCA_JSON(
        extension = ".json",
        mimeType = "application/json",
    ),
}

data class ExportedArtifact(
    val target: ExportTarget,
    val fileName: String,
    val mimeType: String,
    val bytes: ByteArray,
    val shareAfterSave: Boolean = false,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ExportedArtifact) return false
        return target == other.target &&
            fileName == other.fileName &&
            mimeType == other.mimeType &&
            bytes.contentEquals(other.bytes) &&
            shareAfterSave == other.shareAfterSave
    }

    override fun hashCode(): Int {
        var result = target.hashCode()
        result = 31 * result + fileName.hashCode()
        result = 31 * result + mimeType.hashCode()
        result = 31 * result + bytes.contentHashCode()
        result = 31 * result + shareAfterSave.hashCode()
        return result
    }
}

data class FoldSliceDependencies(
    val meshImporter: MeshImporterPort,
    val slicingEngine: SlicingEngine,
    val platePackager: PlatePackagerPort,
    val profileManager: OrcaProfilePort,
    val lanService: BambuLanPort,
    val credentialStore: PrinterCredentialStore,
    val preferencesStore: PreferencesStore,
    val widgetUpdater: WidgetUpdater,
    val wifiStatusProvider: () -> Boolean,
    val clockMs: () -> Long = { System.currentTimeMillis() },
    val dispatchers: DispatchersProvider = DispatchersProvider(),
) {
    companion object {
        fun createProduction(context: Context, socketBinder: WifiNetworkSocketBinder): FoldSliceDependencies {
            val appContext = context.applicationContext
            val repository = FoldSlicePreferencesRepository.create(appContext)
            val vault = TinkCredentialVault.create(appContext)
            val realLanService =
                BambuLanService(
                    tlsConnector = TofuTlsSocketConnector(socketFactoryProvider = socketBinder),
                )
            return FoldSliceDependencies(
                meshImporter = RealMeshImporterAdapter,
                slicingEngine = FoldSliceEngine(),
                platePackager = RealPlatePackagerAdapter,
                profileManager = RealOrcaProfileAdapter,
                lanService = RealBambuLanAdapter(realLanService),
                credentialStore = RealCredentialVaultAdapter(vault),
                preferencesStore = RealPreferencesStoreAdapter(repository),
                widgetUpdater = WidgetUpdater { updateFoldSliceWidgets(appContext) },
                wifiStatusProvider = { socketBinder.isWifiConnected() },
            )
        }
    }
}

private object RealMeshImporterAdapter : MeshImporterPort {
    override fun parse(fileName: String, inputProvider: () -> InputStream, declaredSizeBytes: Long?): List<Mesh3D> =
        MeshImportService.parse(
            fileName = fileName,
            inputProvider = inputProvider,
            declaredSizeBytes = declaredSizeBytes,
        )
}

private object RealPlatePackagerAdapter : PlatePackagerPort {
    override fun packageToBytes(slicedPlate: SlicedPlate, objects: List<PlateObject>): ByteArray =
        Bambu3mfPackager.packageToBytes(slicedPlate = slicedPlate, objects = objects)
}

private object RealOrcaProfileAdapter : OrcaProfilePort {
    override fun importProfileJson(jsonText: String, baseConfig: SlicerConfig, library: Map<String, JsonObject>): ProfileImportResult =
        OrcaProfileManager.importProfileJson(
            jsonText = jsonText,
            baseConfig = baseConfig,
            library = library,
        )

    override fun exportProcessAndFilamentJson(config: SlicerConfig, profileName: String): String =
        OrcaProfileManager.exportProcessAndFilamentJson(config = config, profileName = profileName)
}

private class RealBambuLanAdapter(private val service: BambuLanService) : BambuLanPort {
    override suspend fun probePrinterCertificate(host: String, port: Int): ServerCertificateInfo =
        service.probePrinterCertificate(host = host, port = port)

    override suspend fun fetchTelemetrySnapshot(config: BambuPrinterConfig): BambuPrinterTelemetry =
        service.fetchTelemetrySnapshot(config = config)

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
    ): Flow<SendJobState> = service.sendJobToPrinter(
        config = config,
        remoteFileName = remoteFileName,
        totalBytes = totalBytes,
        inputStreamProvider = inputStreamProvider,
        subtaskName = subtaskName,
        useAms = useAms,
        amsMapping = amsMapping,
        bedLeveling = bedLeveling,
        plateNumber = plateNumber,
    )
}

private class RealCredentialVaultAdapter(private val vault: TinkCredentialVault) : PrinterCredentialStore {
    override fun loadPrinterProfile(): SavedPrinterProfile? = vault.loadPrinterProfile()

    override fun savePrinterProfile(profile: SavedPrinterProfile) {
        vault.savePrinterProfile(profile)
    }

    override fun clearPrinterProfile() {
        vault.clearPrinterProfile()
    }

    override fun consumeVaultResetNotice(): String? = vault.consumeVaultResetNotice()
}

private class RealPreferencesStoreAdapter(private val repository: FoldSlicePreferencesRepository) : PreferencesStore {
    override val preferencesState: Flow<FoldSlicePreferencesState> = repository.preferencesState

    override suspend fun setThemeMode(mode: AppThemeMode) {
        repository.setThemeMode(mode)
    }

    override suspend fun setAdvancedMode(enabled: Boolean) {
        repository.setAdvancedMode(enabled)
    }

    override suspend fun saveActiveSlicerConfig(config: SlicerConfig) {
        repository.saveActiveSlicerConfig(config)
    }

    override suspend fun saveOrcaProfile(profile: SavedOrcaProfile) {
        repository.saveOrcaProfile(profile)
    }

    override suspend fun deleteOrcaProfile(profileId: String) {
        repository.deleteOrcaProfile(profileId)
    }

    override suspend fun recordRecentPlate(plate: RecentPlateSummary) {
        repository.recordRecentPlate(plate)
    }

    override suspend fun savePrinterTelemetry(telemetry: com.foldslice.app.data.CachedPrinterTelemetry) {
        repository.savePrinterTelemetry(telemetry)
    }
}
