package com.foldslice.bambulan

import com.foldslice.bambulan.ftps.BambuFtpsClient
import com.foldslice.bambulan.model.BambuLanException
import com.foldslice.bambulan.model.BambuPrinterConfig
import com.foldslice.bambulan.model.BambuPrinterTelemetry
import com.foldslice.bambulan.model.PrintControlCommand
import com.foldslice.bambulan.model.PrinterConnectionMode
import com.foldslice.bambulan.model.SendJobState
import com.foldslice.bambulan.model.ServerCertificateInfo
import com.foldslice.bambulan.mqtt.BambuMqttClient
import com.foldslice.bambulan.tls.TofuTlsSocketConnector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.InputStream

/**
 * Facade coordinating strict TOFU certificate probing, Implicit FTPS uploads (port 990), and
 * MQTTS 3.1.1 telemetry / print-start commands (port 8883).
 *
 * Enforces the Cloud-Safe boundary: in `CLOUD_SAFE` mode jobs are uploaded over FTPS without
 * sending MQTT `project_file`, direct calls to [startUploadedPrint] are rejected with
 * [BambuLanException.CloudSafeModeBlocksAutoStart], and remote controls ([sendPrintControl],
 * [setChamberLight]) are rejected with [BambuLanException.CloudSafeModeBlocksControl].
 */
class BambuLanService(
    private val tlsConnector: TofuTlsSocketConnector = TofuTlsSocketConnector(),
    private val ftpsClient: BambuFtpsClient = BambuFtpsClient(tlsConnector = tlsConnector),
    private val mqttClient: BambuMqttClient = BambuMqttClient(tlsConnector = tlsConnector),
) {
    /**
     * Connects to [host]:[port], captures the leaf X.509 certificate metadata and SHA-256
     * fingerprint for user TOFU approval, and closes immediately without sending credentials.
     */
    suspend fun probePrinterCertificate(
        host: String,
        port: Int = BambuLanProtocolConstants.FTPS_IMPLICIT_TLS_PORT,
        timeoutMs: Int = TofuTlsSocketConnector.DEFAULT_PROBE_TIMEOUT_MS,
    ): ServerCertificateInfo = withContext(Dispatchers.IO) {
        tlsConnector.probeCertificate(host = host, port = port, timeoutMs = timeoutMs)
    }

    /**
     * Streams live read-only printer telemetry snapshots from `device/{serial}/report`.
     */
    fun observeTelemetry(config: BambuPrinterConfig): Flow<BambuPrinterTelemetry> = mqttClient.observeTelemetry(config)

    /**
     * Issues a one-shot read-only `pushall` query and returns the printer's current telemetry.
     */
    suspend fun fetchTelemetrySnapshot(
        config: BambuPrinterConfig,
        timeoutMs: Long = BambuMqttClient.DEFAULT_SNAPSHOT_TIMEOUT_MS,
    ): BambuPrinterTelemetry = mqttClient.fetchTelemetrySnapshot(config = config, timeoutMs = timeoutMs)

    /**
     * Uploads a `.gcode.3mf` job over Implicit FTPS and emits [SendJobState] progress updates.
     *
     * In `CLOUD_SAFE` mode, completes with [SendJobState.UploadedCloudSafe] and never publishes
     * `project_file`. In `LAN_DEVELOPER` mode, follows the upload by publishing `project_file`
     * and completing with [SendJobState.UploadedAndStarted].
     */
    fun sendJobToPrinter(
        config: BambuPrinterConfig,
        remoteFileName: String,
        totalBytes: Long,
        inputStreamProvider: () -> InputStream,
        subtaskName: String = remoteFileName,
        useAms: Boolean = true,
        amsMapping: List<Int> = listOf(0),
        bedLeveling: Boolean = true,
        plateNumber: Int = 1,
    ): Flow<SendJobState> = flow {
        val remotePath =
            ftpsClient.uploadFileInCurrentContext(
                config = config,
                remoteFileName = remoteFileName,
                totalBytes = totalBytes,
                inputStreamProvider = inputStreamProvider,
                onProgress = { progress -> emit(SendJobState.Uploading(progress)) },
            )
        if (config.connectionMode.allowsAutoStartPrint) {
            emit(SendJobState.StartingPrint(remotePath))
            mqttClient.publishStartPrint(
                config = config,
                remoteFilePath = remotePath,
                subtaskName = subtaskName,
                useAms = useAms,
                amsMapping = amsMapping,
                bedLeveling = bedLeveling,
                plateNumber = plateNumber,
            )
            emit(SendJobState.UploadedAndStarted(remotePath))
        } else {
            emit(SendJobState.UploadedCloudSafe(remotePath))
        }
    }.flowOn(Dispatchers.IO)

    /**
     * Starts a previously uploaded file on the printer via MQTT `project_file`.
     *
     * Immediately throws [BambuLanException.CloudSafeModeBlocksAutoStart] when called with a
     * `CLOUD_SAFE` printer configuration.
     */
    suspend fun startUploadedPrint(
        config: BambuPrinterConfig,
        remoteFilePath: String,
        subtaskName: String,
        useAms: Boolean = true,
        amsMapping: List<Int> = listOf(0),
        bedLeveling: Boolean = true,
        plateNumber: Int = 1,
    ) {
        if (!config.connectionMode.allowsAutoStartPrint) {
            throw BambuLanException.CloudSafeModeBlocksAutoStart(
                "Cloud-Safe mode blocks auto-starting prints via MQTT project_file. " +
                    "Enable LAN + Developer mode to start prints remotely.",
            )
        }
        mqttClient.publishStartPrint(
            config = config,
            remoteFilePath = remoteFilePath,
            subtaskName = subtaskName,
            useAms = useAms,
            amsMapping = amsMapping,
            bedLeveling = bedLeveling,
            plateNumber = plateNumber,
        )
    }

    /**
     * Sends a `pause`, `resume`, or `stop` print control command via MQTT `device/{serial}/request`.
     *
     * Immediately throws [BambuLanException.CloudSafeModeBlocksControl] unless
     * `config.connectionMode == PrinterConnectionMode.LAN_DEVELOPER`.
     */
    suspend fun sendPrintControl(config: BambuPrinterConfig, command: PrintControlCommand) {
        if (config.connectionMode != PrinterConnectionMode.LAN_DEVELOPER) {
            throw BambuLanException.CloudSafeModeBlocksControl(
                "Cloud-Safe mode blocks remote print control (${command.mqttCommand}). " +
                    "Enable LAN + Developer mode to pause, resume, or stop prints remotely.",
            )
        }
        mqttClient.publishPrintControl(config = config, command = command)
    }

    /**
     * Toggles the printer chamber light via MQTT `system.ledctrl`.
     *
     * Immediately throws [BambuLanException.CloudSafeModeBlocksControl] unless
     * `config.connectionMode == PrinterConnectionMode.LAN_DEVELOPER`.
     */
    suspend fun setChamberLight(config: BambuPrinterConfig, enabled: Boolean) {
        if (config.connectionMode != PrinterConnectionMode.LAN_DEVELOPER) {
            throw BambuLanException.CloudSafeModeBlocksControl(
                "Cloud-Safe mode blocks remote chamber light control. " +
                    "Enable LAN + Developer mode to toggle the chamber light remotely.",
            )
        }
        mqttClient.publishChamberLight(config = config, enabled = enabled)
    }
}
