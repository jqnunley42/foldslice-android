package com.foldslice.app.widget

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.foldslice.app.data.CachedPrinterTelemetry
import com.foldslice.app.data.FoldSlicePreferencesRepository
import com.foldslice.app.network.WifiNetworkSocketBinder
import com.foldslice.app.security.TinkCredentialVault
import com.foldslice.bambulan.BambuLanService
import com.foldslice.bambulan.model.BambuLanException
import com.foldslice.bambulan.tls.TofuTlsSocketConnector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException

/**
 * On-demand WorkManager worker that fetches a single read-only Bambu Lab LAN telemetry snapshot
 * and refreshes [FoldSliceGlanceWidget].
 *
 * Intentionally never calls `setForeground` or starts any foreground service so widget taps stay
 * completely safe under Android 14-16 background execution restrictions.
 */
class PrinterStatusRefreshWorker(appContext: Context, workerParams: WorkerParameters) : CoroutineWorker(appContext, workerParams) {
    override suspend fun doWork(): Result {
        val repository = FoldSlicePreferencesRepository.create(applicationContext)
        val vault = TinkCredentialVault.create(applicationContext)
        var printerLabel = DEFAULT_PRINTER_LABEL

        try {
            withTimeout(WORKER_TIMEOUT_MS) {
                val profile = withContext(Dispatchers.IO) { vault.loadPrinterProfile() }
                if (profile == null) {
                    val message = vault.consumeVaultResetNotice() ?: NO_PRINTER_CONFIGURED_MESSAGE
                    repository.savePrinterTelemetryError(printerName = printerLabel, errorMessage = message)
                    return@withTimeout
                }
                printerLabel = profile.displayName.ifBlank { DEFAULT_PRINTER_LABEL }

                if (profile.approvedCertSha256Pin.isNullOrBlank()) {
                    repository.savePrinterTelemetryError(
                        printerName = printerLabel,
                        errorMessage = CERT_APPROVAL_REQUIRED_MESSAGE,
                    )
                    return@withTimeout
                }

                WifiNetworkSocketBinder(applicationContext).use { socketBinder ->
                    val lanService =
                        BambuLanService(
                            tlsConnector = TofuTlsSocketConnector(socketFactoryProvider = socketBinder),
                        )
                    val telemetry =
                        lanService.fetchTelemetrySnapshot(
                            config = profile.toBambuPrinterConfig(),
                            timeoutMs = TELEMETRY_TIMEOUT_MS,
                        )
                    repository.savePrinterTelemetry(
                        CachedPrinterTelemetry.fromTelemetry(
                            printerName = printerLabel,
                            telemetry = telemetry,
                        ),
                    )
                }
            }
        } catch (timeout: TimeoutCancellationException) {
            Log.w(LOG_TAG, "Widget LAN telemetry refresh timed out (${timeout.javaClass.simpleName}).")
            repository.savePrinterTelemetryError(
                printerName = printerLabel,
                errorMessage = "Printer LAN refresh timed out.",
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (lanError: BambuLanException) {
            Log.w(LOG_TAG, "Widget LAN telemetry refresh failed (${lanError.javaClass.simpleName}).")
            repository.savePrinterTelemetryError(
                printerName = printerLabel,
                errorMessage = userFacingLanError(lanError),
            )
        } catch (ioError: IOException) {
            Log.w(LOG_TAG, "Widget LAN telemetry I/O error (${ioError.javaClass.simpleName}).")
            repository.savePrinterTelemetryError(
                printerName = printerLabel,
                errorMessage = "Unable to reach printer on local Wi-Fi.",
            )
        } catch (argError: IllegalArgumentException) {
            Log.w(LOG_TAG, "Widget LAN telemetry invalid configuration (${argError.javaClass.simpleName}).")
            repository.savePrinterTelemetryError(
                printerName = printerLabel,
                errorMessage = "Printer LAN settings are incomplete.",
            )
        } catch (stateError: IllegalStateException) {
            Log.w(LOG_TAG, "Widget LAN telemetry vault error (${stateError.javaClass.simpleName}).")
            repository.savePrinterTelemetryError(
                printerName = printerLabel,
                errorMessage = "Unable to read saved printer credentials.",
            )
        }

        updateFoldSliceWidgets(applicationContext)
        return Result.success()
    }

    private fun userFacingLanError(error: BambuLanException): String = when (error) {
        is BambuLanException.TofuApprovalRequired -> CERT_APPROVAL_REQUIRED_MESSAGE
        is BambuLanException.CertificatePinMismatch -> "Printer TLS certificate changed; re-verify in app."
        is BambuLanException.AuthenticationFailed -> "Printer rejected LAN access code."
        is BambuLanException.CloudSafeModeBlocksAutoStart -> "Cloud-Safe mode is active."
        is BambuLanException.CloudSafeModeBlocksControl -> "Cloud-Safe mode blocks remote controls."
        is BambuLanException.ProtocolError -> "Unexpected response from printer."
        is BambuLanException.TransportIoError -> "Printer unreachable on local Wi-Fi."
    }

    companion object {
        const val UNIQUE_WORK_NAME: String = "foldslice_printer_status_refresh"
        const val WORKER_TIMEOUT_MS: Long = 12_000L
        const val TELEMETRY_TIMEOUT_MS: Long = 8_000L

        private const val LOG_TAG: String = "PrinterRefreshWorker"
        private const val DEFAULT_PRINTER_LABEL: String = "LAN Printer"
        private const val NO_PRINTER_CONFIGURED_MESSAGE: String = "No LAN printer configured."
        private const val CERT_APPROVAL_REQUIRED_MESSAGE: String = "Approve printer TLS certificate in app."

        /**
         * Enqueues a single non-foreground [PrinterStatusRefreshWorker] run, replacing any
         * previously queued refresh so repeated widget taps coalesce cleanly.
         */
        fun enqueueOneShot(context: Context) {
            val request = OneTimeWorkRequestBuilder<PrinterStatusRefreshWorker>().build()
            WorkManager
                .getInstance(context.applicationContext)
                .enqueueUniqueWork(
                    UNIQUE_WORK_NAME,
                    ExistingWorkPolicy.REPLACE,
                    request,
                )
        }
    }
}
