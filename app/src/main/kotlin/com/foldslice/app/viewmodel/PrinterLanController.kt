package com.foldslice.app.viewmodel

import com.foldslice.app.data.CachedPrinterTelemetry
import com.foldslice.app.security.SavedPrinterProfile
import com.foldslice.bambulan.model.BambuLanException
import com.foldslice.bambulan.model.PrintControlCommand
import com.foldslice.bambulan.model.PrinterConnectionMode
import com.foldslice.bambulan.model.SendJobState
import com.foldslice.slicercore.model.PlateObject
import com.foldslice.slicercore.model.SlicedPlate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FileInputStream
import java.io.IOException

class PrinterLanController(
    private val uiState: MutableStateFlow<FoldSliceUiState>,
    private val scope: CoroutineScope,
    private val deps: FoldSliceDependencies,
) {
    private var lanJob: Job? = null
    private var discoveryJob: Job? = null

    fun savePrinterProfile(profile: SavedPrinterProfile, probeImmediately: Boolean = false) {
        val normalized =
            profile.copy(
                displayName = profile.displayName.trim().ifBlank { "Bambu Printer" },
                host = profile.host.trim(),
                serialNumber = profile.serialNumber.trim(),
                accessCode = profile.accessCode.trim(),
            )
        if (normalized.host.isBlank() || normalized.serialNumber.isBlank() || normalized.accessCode.isBlank()) {
            uiState.update { it.copy(snackbarMessage = "Host IP, Serial Number, and Access Code are required.") }
            return
        }
        val existing = uiState.value.savedPrinterProfile
        val endpointChanged =
            existing != null &&
                (!existing.host.trim().equals(normalized.host, ignoreCase = true) || existing.ftpsPort != normalized.ftpsPort)
        val pinSafeProfile = if (endpointChanged) normalized.copy(approvedCertSha256Pin = null) else normalized
        scope.launch {
            withContext(deps.dispatchers.io) { deps.credentialStore.savePrinterProfile(pinSafeProfile) }
            uiState.update {
                it.copy(
                    savedPrinterProfile = pinSafeProfile,
                    pendingDialog = PendingDialog.None,
                    snackbarMessage = "Saved printer '${pinSafeProfile.displayName}' securely.",
                )
            }
            if (probeImmediately) {
                probeCertificateFor(pinSafeProfile, PendingLanAction.SAVE_AND_PROBE)
            }
        }
    }

    fun forgetSavedPrinterPin() {
        val existing = uiState.value.savedPrinterProfile ?: return
        val clearedPin = existing.copy(approvedCertSha256Pin = null)
        scope.launch {
            withContext(deps.dispatchers.io) { deps.credentialStore.savePrinterProfile(clearedPin) }
            uiState.update {
                it.copy(
                    savedPrinterProfile = clearedPin,
                    snackbarMessage = "Cleared pinned TLS certificate. Next connection will ask to re-approve.",
                )
            }
        }
    }

    fun clearSavedPrinterProfile() {
        scope.launch {
            withContext(deps.dispatchers.io) { deps.credentialStore.clearPrinterProfile() }
            uiState.update {
                it.copy(
                    savedPrinterProfile = null,
                    pendingDialog = PendingDialog.None,
                    lanSendPhase = LanSendPhase.Idle,
                    snackbarMessage = "Cleared saved LAN printer credentials.",
                )
            }
        }
    }

    fun discoverPrintersOnWifi(timeoutMs: Long = DEFAULT_SSDP_DISCOVERY_TIMEOUT_MS) {
        discoveryJob?.cancel()
        uiState.update {
            it.copy(
                isWifiConnected = deps.wifiStatusProvider(),
                isDiscoveringPrinters = true,
                discoveredPrinters = emptyList(),
            )
        }
        discoveryJob =
            scope.launch {
                try {
                    val found = LinkedHashMap<String, com.foldslice.bambulan.model.DiscoveredBambuPrinter>()
                    deps.ssdpDiscoverer.observeDiscovery(timeoutMs).collect { printer ->
                        found[printer.serialNumber] = printer
                        uiState.update { it.copy(discoveredPrinters = found.values.toList()) }
                    }
                    uiState.update { state ->
                        state.copy(
                            isDiscoveringPrinters = false,
                            snackbarMessage =
                            if (found.isEmpty()) {
                                "No Bambu Lab printers discovered on local Wi-Fi."
                            } else {
                                "Found ${found.size} Bambu Lab printer${if (found.size == 1) "" else "s"} on Wi-Fi."
                            },
                        )
                    }
                } catch (cancelled: CancellationException) {
                    uiState.update { it.copy(isDiscoveringPrinters = false) }
                    throw cancelled
                } catch (error: IOException) {
                    uiState.update {
                        it.copy(
                            isDiscoveringPrinters = false,
                            snackbarMessage = "Printer discovery failed (${error.javaClass.simpleName}).",
                        )
                    }
                }
            }
    }

    fun cancelPrinterDiscovery() {
        discoveryJob?.cancel()
        discoveryJob = null
        uiState.update { it.copy(isDiscoveringPrinters = false) }
    }

    fun sendPrintControl(command: PrintControlCommand) {
        val profile = uiState.value.savedPrinterProfile
        if (profile == null) {
            uiState.update { it.copy(pendingDialog = PendingDialog.PrinterConfig, snackbarMessage = "Configure a printer first.") }
            return
        }
        if (profile.connectionMode != PrinterConnectionMode.LAN_DEVELOPER) {
            uiState.update {
                it.copy(
                    snackbarMessage =
                    "Cloud-Safe mode blocks remote print control (${command.mqttCommand}). " +
                        "Switch to LAN + Developer mode to pause, resume, or stop prints.",
                )
            }
            return
        }
        uiState.update { it.copy(isSendingPrinterControl = true) }
        scope.launch {
            try {
                deps.lanService.sendPrintControl(profile.toBambuPrinterConfig(), command)
                uiState.update {
                    it.copy(
                        isSendingPrinterControl = false,
                        snackbarMessage = "Sent '${command.mqttCommand}' command to ${profile.displayName}.",
                    )
                }
            } catch (cancelled: CancellationException) {
                uiState.update { it.copy(isSendingPrinterControl = false) }
                throw cancelled
            } catch (error: BambuLanException) {
                uiState.update {
                    it.copy(isSendingPrinterControl = false, snackbarMessage = FoldSliceDomainHelpers.userFacingLanError(error))
                }
            } catch (error: IOException) {
                uiState.update {
                    it.copy(
                        isSendingPrinterControl = false,
                        snackbarMessage = "Failed to send control command (${error.javaClass.simpleName}).",
                    )
                }
            }
        }
    }

    fun setChamberLight(enabled: Boolean) {
        val profile = uiState.value.savedPrinterProfile
        if (profile == null) {
            uiState.update { it.copy(pendingDialog = PendingDialog.PrinterConfig, snackbarMessage = "Configure a printer first.") }
            return
        }
        if (profile.connectionMode != PrinterConnectionMode.LAN_DEVELOPER) {
            uiState.update {
                it.copy(
                    snackbarMessage =
                    "Cloud-Safe mode blocks remote chamber light control. " +
                        "Switch to LAN + Developer mode to toggle the chamber light.",
                )
            }
            return
        }
        uiState.update { it.copy(isSendingPrinterControl = true) }
        scope.launch {
            try {
                deps.lanService.setChamberLight(profile.toBambuPrinterConfig(), enabled)
                uiState.update { state ->
                    val updatedTelemetry = state.lastTelemetry?.copy(chamberLightOn = enabled)
                    state.copy(
                        isSendingPrinterControl = false,
                        lastTelemetry = updatedTelemetry,
                        snackbarMessage = "Chamber light turned ${if (enabled) "on" else "off"}.",
                    )
                }
            } catch (cancelled: CancellationException) {
                uiState.update { it.copy(isSendingPrinterControl = false) }
                throw cancelled
            } catch (error: BambuLanException) {
                uiState.update {
                    it.copy(isSendingPrinterControl = false, snackbarMessage = FoldSliceDomainHelpers.userFacingLanError(error))
                }
            } catch (error: IOException) {
                uiState.update {
                    it.copy(
                        isSendingPrinterControl = false,
                        snackbarMessage = "Failed to toggle chamber light (${error.javaClass.simpleName}).",
                    )
                }
            }
        }
    }

    fun sendPlateToPrinter() {
        val current = uiState.value
        val profile = current.savedPrinterProfile
        if (profile == null) {
            uiState.update {
                it.copy(
                    isWifiConnected = deps.wifiStatusProvider(),
                    pendingDialog = PendingDialog.PrinterConfig,
                    snackbarMessage = "Configure your Bambu Lab printer LAN details first.",
                )
            }
            return
        }
        val plate = current.slicedPlate
        if (plate == null) {
            uiState.update { it.copy(snackbarMessage = "Slice the plate before sending to printer.") }
            return
        }
        uiState.update { it.copy(isWifiConnected = deps.wifiStatusProvider()) }
        executeSendPlate(profile, plate, current.objects)
    }

    fun refreshPrinterTelemetry() {
        val profile = uiState.value.savedPrinterProfile
        if (profile == null) {
            uiState.update { it.copy(isWifiConnected = deps.wifiStatusProvider(), pendingDialog = PendingDialog.PrinterConfig) }
            return
        }
        uiState.update { it.copy(isWifiConnected = deps.wifiStatusProvider(), isRefreshingTelemetry = true) }
        scope.launch {
            try {
                val telemetry = deps.lanService.fetchTelemetrySnapshot(profile.toBambuPrinterConfig())
                val cached = CachedPrinterTelemetry.fromTelemetry(profile.displayName, telemetry)
                deps.preferencesStore.savePrinterTelemetry(cached)
                runCatching { deps.widgetUpdater.refresh() }
                uiState.update {
                    it.copy(
                        isRefreshingTelemetry = false,
                        lastTelemetry = cached,
                        snackbarMessage = "Updated status: ${telemetry.gcodeState} (${telemetry.progressPercent}%).",
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: BambuLanException.TofuApprovalRequired) {
                uiState.update {
                    it.copy(
                        isRefreshingTelemetry = false,
                        pendingDialog = PendingDialog.TofuApproval(error.certificate, profile, PendingLanAction.REFRESH_TELEMETRY),
                    )
                }
            } catch (error: BambuLanException.CertificatePinMismatch) {
                uiState.update {
                    it.copy(
                        isRefreshingTelemetry = false,
                        pendingDialog =
                        PendingDialog.CertMismatchAlert(
                            error.expectedPin,
                            error.actualCertificate,
                            profile,
                            PendingLanAction.REFRESH_TELEMETRY,
                        ),
                    )
                }
            } catch (error: BambuLanException) {
                uiState.update {
                    it.copy(isRefreshingTelemetry = false, snackbarMessage = FoldSliceDomainHelpers.userFacingLanError(error))
                }
            } catch (error: IOException) {
                uiState.update {
                    it.copy(
                        isRefreshingTelemetry = false,
                        snackbarMessage = "Unable to reach printer on Wi-Fi (${error.javaClass.simpleName}).",
                    )
                }
            }
        }
    }

    fun approveTofuCertificate() {
        val dialog = uiState.value.pendingDialog as? PendingDialog.TofuApproval ?: return
        persistPinAndRetry(
            updatedProfile = dialog.pendingProfile.copy(approvedCertSha256Pin = dialog.certificate.sha256Fingerprint),
            retryAction = dialog.retryAction,
            successMessage = "Trusted and pinned printer TLS certificate.",
        )
    }

    fun trustNewCertificateAfterMismatch() {
        val dialog = uiState.value.pendingDialog as? PendingDialog.CertMismatchAlert ?: return
        persistPinAndRetry(
            updatedProfile = dialog.pendingProfile.copy(approvedCertSha256Pin = dialog.actualCertificate.sha256Fingerprint),
            retryAction = dialog.retryAction,
            successMessage = "Replaced old pin and trusted new printer TLS certificate.",
        )
    }

    fun rejectCertificateDialog() {
        uiState.update {
            it.copy(
                pendingDialog = PendingDialog.None,
                lanSendPhase = LanSendPhase.Idle,
                snackbarMessage = "Connection aborted; printer TLS certificate was not trusted.",
            )
        }
    }

    fun onBambuHandyUnavailable() {
        uiState.update {
            it.copy(snackbarMessage = "Bambu Handy is not installed. Start the uploaded file from the printer touchscreen USB/SD menu.")
        }
    }

    private fun probeCertificateFor(profile: SavedPrinterProfile, retryAction: PendingLanAction) {
        lanJob?.cancel()
        uiState.update { it.copy(lanSendPhase = LanSendPhase.Probing) }
        lanJob =
            scope.launch {
                try {
                    val cert = deps.lanService.probePrinterCertificate(profile.host, profile.ftpsPort)
                    val existingPin = profile.approvedCertSha256Pin
                    when {
                        existingPin.isNullOrBlank() ->
                            uiState.update {
                                it.copy(
                                    lanSendPhase = LanSendPhase.Idle,
                                    pendingDialog = PendingDialog.TofuApproval(cert, profile, retryAction),
                                )
                            }
                        !FoldSliceDomainHelpers.pinsEqual(existingPin, cert.sha256Fingerprint) ->
                            uiState.update {
                                it.copy(
                                    lanSendPhase = LanSendPhase.Idle,
                                    pendingDialog = PendingDialog.CertMismatchAlert(existingPin, cert, profile, retryAction),
                                )
                            }
                        else ->
                            uiState.update {
                                it.copy(
                                    lanSendPhase = LanSendPhase.Idle,
                                    snackbarMessage = "Printer TLS certificate matches pinned SHA-256 fingerprint.",
                                )
                            }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: BambuLanException) {
                    val msg = FoldSliceDomainHelpers.userFacingLanError(error)
                    uiState.update { it.copy(lanSendPhase = LanSendPhase.Failed(msg), snackbarMessage = msg) }
                } catch (error: IOException) {
                    uiState.update {
                        it.copy(
                            lanSendPhase = LanSendPhase.Failed("Unable to reach printer at ${profile.host}."),
                            snackbarMessage = "Unable to reach printer (${error.javaClass.simpleName}).",
                        )
                    }
                }
            }
    }

    private fun executeSendPlate(profile: SavedPrinterProfile, plate: SlicedPlate, objectsSnapshot: List<PlateObject>) {
        lanJob?.cancel()
        uiState.update { it.copy(lanSendPhase = LanSendPhase.Probing) }
        lanJob =
            scope.launch {
                val temp3mfFile = withContext(deps.dispatchers.io) { deps.tempExport3mfFileProvider() }
                try {
                    withContext(deps.dispatchers.default) {
                        deps.platePackager.packageGcode3mfToFile(plate, objectsSnapshot, temp3mfFile)
                    }
                    val totalBytes = temp3mfFile.length()
                    val remoteFileName = "${FoldSliceDomainHelpers.slugify(plate.plateName)}.gcode.3mf"
                    val amsMapping = FoldSliceDomainHelpers.buildAmsMapping(plate, objectsSnapshot)

                    deps.lanService
                        .sendJobToPrinter(
                            config = profile.toBambuPrinterConfig(),
                            remoteFileName = remoteFileName,
                            totalBytes = totalBytes,
                            inputStreamProvider = { FileInputStream(temp3mfFile) },
                            subtaskName = plate.plateName,
                            useAms = true,
                            amsMapping = amsMapping,
                            bedLeveling = true,
                            plateNumber = 1,
                        ).collect { jobState -> handleSendJobState(jobState, profile) }
                } catch (cancelled: CancellationException) {
                    uiState.update { it.copy(lanSendPhase = LanSendPhase.Idle) }
                    throw cancelled
                } catch (error: BambuLanException.TofuApprovalRequired) {
                    uiState.update {
                        it.copy(
                            lanSendPhase = LanSendPhase.Idle,
                            pendingDialog = PendingDialog.TofuApproval(error.certificate, profile, PendingLanAction.SEND_JOB),
                        )
                    }
                } catch (error: BambuLanException.CertificatePinMismatch) {
                    uiState.update {
                        it.copy(
                            lanSendPhase = LanSendPhase.Failed("TLS certificate mismatch detected — upload blocked."),
                            pendingDialog =
                            PendingDialog.CertMismatchAlert(
                                error.expectedPin,
                                error.actualCertificate,
                                profile,
                                PendingLanAction.SEND_JOB,
                            ),
                        )
                    }
                } catch (error: BambuLanException) {
                    val msg = FoldSliceDomainHelpers.userFacingLanError(error)
                    uiState.update { it.copy(lanSendPhase = LanSendPhase.Failed(msg), snackbarMessage = msg) }
                } catch (error: IOException) {
                    val msg = "Network error communicating with printer (${error.javaClass.simpleName})."
                    uiState.update { it.copy(lanSendPhase = LanSendPhase.Failed(msg), snackbarMessage = msg) }
                } finally {
                    withContext(deps.dispatchers.io) {
                        if (temp3mfFile.exists()) {
                            temp3mfFile.delete()
                        }
                    }
                }
            }
    }

    private fun handleSendJobState(jobState: SendJobState, profile: SavedPrinterProfile) {
        when (jobState) {
            is SendJobState.Uploading ->
                uiState.update { it.copy(lanSendPhase = LanSendPhase.Uploading(jobState.progress.fraction, jobState.progress.stage)) }
            is SendJobState.StartingPrint ->
                uiState.update { it.copy(lanSendPhase = LanSendPhase.StartingPrint(jobState.remotePath)) }
            is SendJobState.UploadedCloudSafe ->
                uiState.update {
                    it.copy(
                        lanSendPhase = LanSendPhase.CompletedCloudSafe(jobState.remotePath),
                        pendingDialog = PendingDialog.CloudSafeUploadComplete(jobState.remotePath, profile.displayName),
                    )
                }
            is SendJobState.UploadedAndStarted ->
                uiState.update {
                    it.copy(
                        lanSendPhase = LanSendPhase.CompletedStarted(jobState.remotePath),
                        pendingDialog = PendingDialog.LanDeveloperUploadComplete(jobState.remotePath, profile.displayName),
                    )
                }
        }
    }

    private fun persistPinAndRetry(updatedProfile: SavedPrinterProfile, retryAction: PendingLanAction, successMessage: String) {
        scope.launch {
            withContext(deps.dispatchers.io) { deps.credentialStore.savePrinterProfile(updatedProfile) }
            uiState.update {
                it.copy(
                    savedPrinterProfile = updatedProfile,
                    pendingDialog = PendingDialog.None,
                    snackbarMessage = successMessage,
                )
            }
            when (retryAction) {
                PendingLanAction.SEND_JOB -> {
                    val state = uiState.value
                    state.slicedPlate?.let { executeSendPlate(updatedProfile, it, state.objects) }
                }
                PendingLanAction.REFRESH_TELEMETRY -> refreshPrinterTelemetry()
                PendingLanAction.SAVE_AND_PROBE -> Unit
            }
        }
    }
}
