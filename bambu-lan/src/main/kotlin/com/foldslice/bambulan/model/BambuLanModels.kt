package com.foldslice.bambulan.model

import com.foldslice.bambulan.BambuLanProtocolConstants
import kotlinx.serialization.Serializable

private const val SHA256_BYTE_LENGTH = 32
private const val SHA256_HEX_CHAR_LENGTH = 64
private const val HEX_RADIX = 16
private const val HIGH_NIBBLE_SHIFT = 4
private const val LOW_NIBBLE_MASK = 0x0F
private const val BYTE_MASK = 0xFF
private const val HEX_UPPER_DIGITS = "0123456789ABCDEF"

/**
 * Controls how FoldSlice interacts with a Bambu Lab printer on the local network.
 */
@Serializable
enum class PrinterConnectionMode(val allowsAutoStartPrint: Boolean) {
    /**
     * Cloud-Safe Mode: Upload Only + Read-Only Status (Default).
     *
     * Uploads `.gcode.3mf` via Implicit FTPS (port 990) and monitors read-only MQTTS (port 8883)
     * `device/{serial}/report` without ever publishing MQTT `project_file` print-start commands,
     * allowing Bambu Handy cloud features to remain connected simultaneously.
     */
    CLOUD_SAFE(allowsAutoStartPrint = false),

    /**
     * LAN + Developer Mode: Upload & Auto-Start.
     *
     * Uploads `.gcode.3mf` via Implicit FTPS (port 990) and publishes an MQTT `project_file`
     * command to `device/{serial}/request` to automatically initiate printing.
     */
    LAN_DEVELOPER(allowsAutoStartPrint = true),
}

/**
 * Connection configuration and TOFU certificate pin for a Bambu Lab printer on the LAN.
 */
@Serializable
data class BambuPrinterConfig(
    val host: String,
    val serialNumber: String,
    val accessCode: String,
    val approvedCertSha256Pin: String? = null,
    val connectionMode: PrinterConnectionMode = PrinterConnectionMode.CLOUD_SAFE,
    val ftpsPort: Int = BambuLanProtocolConstants.FTPS_IMPLICIT_TLS_PORT,
    val mqttsPort: Int = BambuLanProtocolConstants.MQTTS_TLS_PORT,
    val uploadDirectory: String = "/cache",
) {
    override fun toString(): String = "BambuPrinterConfig(host=$host, serialNumber=$serialNumber, accessCode=<redacted>, " +
        "approvedCertSha256Pin=$approvedCertSha256Pin, connectionMode=$connectionMode, " +
        "ftpsPort=$ftpsPort, mqttsPort=$mqttsPort, uploadDirectory=$uploadDirectory)"
}

/**
 * Metadata and canonical SHA-256 fingerprint of a printer's leaf X.509 TLS certificate.
 */
@Serializable
data class ServerCertificateInfo(
    val sha256Fingerprint: String,
    val subjectDn: String,
    val issuerDn: String,
    val notBeforeEpochMs: Long,
    val notAfterEpochMs: Long,
) {
    companion object {
        fun normalizePin(pin: String): ByteArray = com.foldslice.bambulan.model
            .normalizePin(pin)

        fun formatSha256Fingerprint(bytes: ByteArray): String {
            require(bytes.size == SHA256_BYTE_LENGTH) {
                "Expected $SHA256_BYTE_LENGTH-byte SHA-256 digest, got ${bytes.size} bytes."
            }
            val builder = StringBuilder(bytes.size * 3 - 1)
            for (index in bytes.indices) {
                if (index > 0) {
                    builder.append(':')
                }
                val unsigned = bytes[index].toInt() and BYTE_MASK
                builder.append(HEX_UPPER_DIGITS[unsigned ushr HIGH_NIBBLE_SHIFT])
                builder.append(HEX_UPPER_DIGITS[unsigned and LOW_NIBBLE_MASK])
            }
            return builder.toString()
        }
    }
}

/**
 * Normalizes a SHA-256 certificate pin (accepting uppercase/lowercase hex with optional `:`, `-`,
 * whitespace, or `SHA-256:`/`SHA256:` prefix) into a 32-byte digest array.
 */
fun normalizePin(pin: String): ByteArray {
    val trimmed =
        pin
            .trim()
            .removePrefix("SHA-256:")
            .removePrefix("sha-256:")
            .removePrefix("SHA256:")
            .removePrefix("sha256:")
    val compactHex =
        buildString(trimmed.length) {
            for (ch in trimmed) {
                if (ch != ':' && ch != '-' && !ch.isWhitespace()) {
                    append(ch)
                }
            }
        }
    require(compactHex.length == SHA256_HEX_CHAR_LENGTH) {
        "Invalid SHA-256 pin length: expected $SHA256_HEX_CHAR_LENGTH hex characters, got ${compactHex.length}."
    }
    val result = ByteArray(SHA256_BYTE_LENGTH)
    for (byteIndex in 0 until SHA256_BYTE_LENGTH) {
        val high = Character.digit(compactHex[byteIndex * 2], HEX_RADIX)
        val low = Character.digit(compactHex[byteIndex * 2 + 1], HEX_RADIX)
        require(high >= 0 && low >= 0) {
            "Invalid hex character in SHA-256 certificate pin at byte offset $byteIndex."
        }
        result[byteIndex] = ((high shl HIGH_NIBBLE_SHIFT) or low).toByte()
    }
    return result
}

/**
 * Streaming progress snapshot emitted while uploading a `.gcode.3mf` package over Implicit FTPS.
 */
data class UploadProgress(val bytesTransferred: Long, val totalBytes: Long, val stage: String) {
    val fraction: Float
        get() =
            when {
                bytesTransferred < 0L -> 0.0f
                totalBytes <= 0L -> if (bytesTransferred > 0L) 1.0f else 0.0f
                else -> (bytesTransferred.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0.0f, 1.0f)
            }
}

/**
 * High-level state emitted by `BambuLanService.sendJobToPrinter`.
 */
sealed class SendJobState {
    data class Uploading(val progress: UploadProgress) : SendJobState()

    data class StartingPrint(val remotePath: String) : SendJobState()

    data class UploadedCloudSafe(val remotePath: String) : SendJobState()

    data class UploadedAndStarted(val remotePath: String) : SendJobState()
}

/**
 * Printer discovered on the local network via SSDP `M-SEARCH` or `NOTIFY` announcements.
 */
@Serializable
data class DiscoveredBambuPrinter(
    val host: String,
    val serialNumber: String,
    val displayName: String,
    val modelId: String?,
    val rawLocation: String? = null,
)

/**
 * Severity levels reported by Bambu Lab Health Management System (HMS) alerts.
 */
@Serializable
enum class HmsSeverity {
    INFO,
    WARNING,
    SERIOUS,
    FATAL,
}

/**
 * Decoded Bambu Lab Health Management System (HMS) alert entry.
 */
@Serializable
data class BambuHmsAlert(val attrHex: String, val codeHex: String, val severity: HmsSeverity, val title: String, val actionHint: String)

/**
 * Remote print control commands permitted only in [PrinterConnectionMode.LAN_DEVELOPER] mode.
 */
enum class PrintControlCommand(val mqttCommand: String) {
    PAUSE("pause"),
    RESUME("resume"),
    STOP("stop"),
}

/**
 * Status of an individual AMS spool slot reported over Bambu LAN telemetry.
 */
@Serializable
data class AmsTrayStatus(val amsIndex: Int, val trayIndex: Int, val filamentType: String, val colorHex: String, val remainPercent: Int?)

/**
 * Live printer telemetry snapshot parsed from `device/{serial}/report` MQTTS JSON payloads.
 */
@Serializable
data class BambuPrinterTelemetry(
    val gcodeState: String,
    val progressPercent: Int,
    val currentLayer: Int,
    val totalLayers: Int,
    val remainingTimeMinutes: Int,
    val nozzleTempC: Double,
    val nozzleTargetTempC: Double,
    val bedTempC: Double,
    val bedTargetTempC: Double,
    val chamberTempC: Double?,
    val amsTrays: List<AmsTrayStatus>,
    val subtaskName: String?,
    val wifiSignalDbm: Int?,
    val updatedAtEpochMs: Long,
    val hmsAlerts: List<BambuHmsAlert> = emptyList(),
    val chamberLightOn: Boolean? = null,
) {
    companion object {
        fun empty(updatedAtEpochMs: Long = 0L): BambuPrinterTelemetry = BambuPrinterTelemetry(
            gcodeState = "UNKNOWN",
            progressPercent = 0,
            currentLayer = 0,
            totalLayers = 0,
            remainingTimeMinutes = 0,
            nozzleTempC = 0.0,
            nozzleTargetTempC = 0.0,
            bedTempC = 0.0,
            bedTargetTempC = 0.0,
            chamberTempC = null,
            amsTrays = emptyList(),
            subtaskName = null,
            wifiSignalDbm = null,
            updatedAtEpochMs = updatedAtEpochMs,
            hmsAlerts = emptyList(),
            chamberLightOn = null,
        )
    }
}

/**
 * Domain error hierarchy for Bambu Lab LAN TLS, Implicit FTPS, and MQTTS operations.
 */
sealed class BambuLanException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class TofuApprovalRequired(val certificate: ServerCertificateInfo, cause: Throwable? = null) :
        BambuLanException(
            message = "First-use TLS certificate approval required (SHA-256: ${certificate.sha256Fingerprint}).",
            cause = cause,
        )

    class CertificatePinMismatch(val expectedPin: String, val actualCertificate: ServerCertificateInfo, cause: Throwable? = null) :
        BambuLanException(
            message =
            "Certificate SHA-256 pin mismatch: expected $expectedPin, " +
                "got ${actualCertificate.sha256Fingerprint}.",
            cause = cause,
        )

    class CloudSafeModeBlocksAutoStart(message: String, cause: Throwable? = null) : BambuLanException(message, cause)

    class CloudSafeModeBlocksControl(message: String, cause: Throwable? = null) : BambuLanException(message, cause)

    class AuthenticationFailed(message: String, cause: Throwable? = null) : BambuLanException(message, cause)

    class ProtocolError(message: String, cause: Throwable? = null) : BambuLanException(message, cause)

    class TransportIoError(message: String, cause: Throwable? = null) : BambuLanException(message, cause)
}
