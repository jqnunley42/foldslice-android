package com.foldslice.bambulan.mqtt

import com.foldslice.bambulan.BambuLanProtocolConstants
import com.foldslice.bambulan.ftps.BambuFtpsClient
import com.foldslice.bambulan.hms.BambuHmsDecoder
import com.foldslice.bambulan.model.AmsTrayStatus
import com.foldslice.bambulan.model.BambuHmsAlert
import com.foldslice.bambulan.model.BambuLanException
import com.foldslice.bambulan.model.BambuPrinterConfig
import com.foldslice.bambulan.model.BambuPrinterTelemetry
import com.foldslice.bambulan.model.PrintControlCommand
import com.foldslice.bambulan.model.PrinterConnectionMode
import com.foldslice.bambulan.tls.CancellableSocketTracker
import com.foldslice.bambulan.tls.TofuTlsSocketConnector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.BufferedInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLSocket

/**
 * Pure-Kotlin MQTT 3.1.1 over TLS (port 8883) client for Bambu Lab printer telemetry and
 * developer-mode `project_file` job starts.
 */
class BambuMqttClient(
    private val tlsConnector: TofuTlsSocketConnector = TofuTlsSocketConnector(),
    private val connectTimeoutMs: Int = TofuTlsSocketConnector.DEFAULT_CONNECT_TIMEOUT_MS,
    private val ioTimeoutMs: Int = DEFAULT_IO_TIMEOUT_MS,
    private val keepAliveSeconds: Int = MqttPacket.DEFAULT_KEEP_ALIVE_SECONDS,
    private val pingIntervalMs: Long = DEFAULT_PING_INTERVAL_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val monotonicClockMs: () -> Long = { System.nanoTime() / NANOS_PER_MS },
) {
    private val sequenceCounter = AtomicInteger(1)
    private val secureRandom = SecureRandom()

    init {
        require(connectTimeoutMs > 0) { "connectTimeoutMs must be positive, got $connectTimeoutMs." }
        require(ioTimeoutMs > 0) { "ioTimeoutMs must be positive, got $ioTimeoutMs." }
        require(keepAliveSeconds in 0..MAX_KEEP_ALIVE_SECONDS) {
            "keepAliveSeconds must be in 0..$MAX_KEEP_ALIVE_SECONDS, got $keepAliveSeconds."
        }
        require(pingIntervalMs > 0L) { "pingIntervalMs must be positive, got $pingIntervalMs." }
    }

    /**
     * Subscribes to `device/{serial}/report`, issues a read-only `pushall` query, maintains
     * `PINGREQ`/`PINGRESP` keep-alive frames, and emits merged [BambuPrinterTelemetry] updates.
     */
    fun observeTelemetry(config: BambuPrinterConfig): Flow<BambuPrinterTelemetry> = flow {
        val serial = validateSerialNumber(config.serialNumber)
        val reportTopic = reportTopic(serial)
        val requestTopic = requestTopic(serial)
        val socketTracker = CancellableSocketTracker()
        val cancelHandle = socketTracker.attachTo(currentCoroutineContext())
        var sslSocket: SSLSocket? = null
        var primaryError: Throwable? = null
        try {
            val session = openAuthenticatedSession(config, connectTimeoutMs, socketTracker)
            sslSocket = session.socket
            val effectivePingIntervalMs =
                if (keepAliveSeconds > 0) {
                    minOf(pingIntervalMs, (keepAliveSeconds.toLong() * MS_PER_SECOND) / 2L)
                        .coerceAtLeast(MIN_SOCKET_TIMEOUT_MS.toLong())
                } else {
                    pingIntervalMs
                }
            val readTimeoutMs =
                minOf(ioTimeoutMs.toLong(), effectivePingIntervalMs)
                    .coerceAtLeast(MIN_SOCKET_TIMEOUT_MS.toLong())
                    .toInt()
            session.socket.soTimeout = readTimeoutMs

            subscribeAndRequestPushAll(session, reportTopic, requestTopic)
            var latest = BambuPrinterTelemetry.empty(updatedAtEpochMs = clockMs())
            var lastClientPacketMonoMs = monotonicClockMs()
            var awaitingPingResp = false

            while (currentCoroutineContext().isActive) {
                val preReadNow = monotonicClockMs()
                val preElapsed = preReadNow - lastClientPacketMonoMs
                if (awaitingPingResp && preElapsed >= ioTimeoutMs.toLong()) {
                    throw BambuLanException.TransportIoError(
                        "Timed out waiting for MQTT PINGRESP from ${config.host}:${config.mqttsPort}.",
                    )
                }
                if (!awaitingPingResp && preElapsed >= effectivePingIntervalMs) {
                    MqttCodec.writePacket(session.output, MqttPacket.PingReq)
                    lastClientPacketMonoMs = preReadNow
                    awaitingPingResp = true
                    session.socket.soTimeout = ioTimeoutMs.coerceAtLeast(MIN_SOCKET_TIMEOUT_MS)
                } else {
                    val targetInterval = if (awaitingPingResp) ioTimeoutMs.toLong() else effectivePingIntervalMs
                    val remaining =
                        (targetInterval - preElapsed)
                            .coerceAtLeast(MIN_SOCKET_TIMEOUT_MS.toLong())
                            .coerceAtMost(ioTimeoutMs.toLong())
                    session.socket.soTimeout = remaining.toInt()
                }

                val packet =
                    try {
                        MqttCodec.readPacket(session.input)
                    } catch (_: SocketTimeoutException) {
                        continue
                    }

                if (packet == null) {
                    throw BambuLanException.TransportIoError(
                        "Printer closed MQTTS connection on ${config.host}:${config.mqttsPort}.",
                    )
                }
                when (packet) {
                    MqttPacket.PingResp -> {
                        awaitingPingResp = false
                        session.socket.soTimeout = readTimeoutMs
                    }
                    is MqttPacket.Publish -> {
                        if (handleInboundPubAck(session.output, packet)) {
                            lastClientPacketMonoMs = monotonicClockMs()
                        }
                        if (packet.topic == reportTopic) {
                            val updated =
                                parseTelemetryUpdate(
                                    payloadUtf8 = String(packet.payload, StandardCharsets.UTF_8),
                                    previous = latest,
                                    nowEpochMs = clockMs(),
                                )
                            if (updated != null) {
                                latest = updated
                                emit(updated)
                            }
                        }
                    }
                    else -> {
                        // Ignore unrelated control frames while observing telemetry.
                    }
                }
            }
        } catch (cancel: CancellationException) {
            primaryError = cancel
            throw cancel
        } catch (lanError: BambuLanException) {
            primaryError = lanError
            throw lanError
        } catch (ioError: IOException) {
            val mapped = mapIoOrCancel(ioError, "MQTTS telemetry stream failed for ${config.host}:${config.mqttsPort}.")
            primaryError = mapped
            throw mapped
        } finally {
            cancelHandle?.dispose()
            closeSessionQuietly(sslSocket, primaryError)
            socketTracker.close()
        }
    }.flowOn(Dispatchers.IO)

    /**
     * Performs a one-shot read-only MQTTS telemetry query (`pushall`) and returns the merged
     * [BambuPrinterTelemetry] snapshot received within [timeoutMs].
     */
    suspend fun fetchTelemetrySnapshot(config: BambuPrinterConfig, timeoutMs: Long = DEFAULT_SNAPSHOT_TIMEOUT_MS): BambuPrinterTelemetry {
        require(timeoutMs > 0L) { "timeoutMs must be positive, got $timeoutMs." }
        val serial = validateSerialNumber(config.serialNumber)
        val reportTopic = reportTopic(serial)
        val requestTopic = requestTopic(serial)

        return withContext(Dispatchers.IO) {
            val socketTracker = CancellableSocketTracker()
            val cancelHandle = socketTracker.attachTo(currentCoroutineContext())
            var sslSocket: SSLSocket? = null
            var primaryError: Throwable? = null
            val deadlineMs = clockMs() + timeoutMs
            try {
                val connectTimeout =
                    minOf(connectTimeoutMs.toLong(), timeoutMs)
                        .coerceAtLeast(MIN_SOCKET_TIMEOUT_MS.toLong())
                        .toInt()
                val session = openAuthenticatedSession(config, connectTimeout, socketTracker)
                sslSocket = session.socket
                applyRemainingTimeout(session.socket, deadlineMs, timeoutMs)

                subscribeAndRequestPushAll(session, reportTopic, requestTopic)
                val initial = BambuPrinterTelemetry.empty(updatedAtEpochMs = clockMs())

                var snapshot: BambuPrinterTelemetry? = null
                while (snapshot == null) {
                    currentCoroutineContext().ensureActive()
                    applyRemainingTimeout(session.socket, deadlineMs, timeoutMs)
                    val packet =
                        MqttCodec.readPacket(session.input)
                            ?: throw BambuLanException.TransportIoError(
                                "Printer closed MQTTS connection before returning telemetry snapshot.",
                            )
                    if (packet is MqttPacket.Publish) {
                        handleInboundPubAck(session.output, packet)
                        if (packet.topic == reportTopic) {
                            snapshot =
                                parseTelemetryUpdate(
                                    payloadUtf8 = String(packet.payload, StandardCharsets.UTF_8),
                                    previous = initial,
                                    nowEpochMs = clockMs(),
                                )
                        }
                    }
                }
                return@withContext snapshot
            } catch (cancel: CancellationException) {
                primaryError = cancel
                throw cancel
            } catch (lanError: BambuLanException) {
                primaryError = lanError
                throw lanError
            } catch (timeout: SocketTimeoutException) {
                val mapped = mapIoOrCancel(timeout, "Timed out after ${timeoutMs}ms waiting for printer telemetry snapshot.")
                primaryError = mapped
                throw mapped
            } catch (ioError: IOException) {
                val mapped = mapIoOrCancel(ioError, "MQTTS snapshot query failed for ${config.host}:${config.mqttsPort}.")
                primaryError = mapped
                throw mapped
            } finally {
                cancelHandle?.dispose()
                closeSessionQuietly(sslSocket, primaryError)
                socketTracker.close()
            }
        }
    }

    /**
     * Publishes a Bambu `project_file` command to `device/{serial}/request` to start an uploaded job.
     *
     * Always rejected with [BambuLanException.CloudSafeModeBlocksAutoStart] when
     * `config.connectionMode` does not permit auto-start (`CLOUD_SAFE`).
     */
    suspend fun publishStartPrint(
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
                "CLOUD_SAFE mode blocks publishing MQTT project_file commands.",
            )
        }
        require(plateNumber >= 1) { "plateNumber must be >= 1, got $plateNumber." }
        val serial = validateSerialNumber(config.serialNumber)
        val normalizedRemotePath = normalizeRemotePath(config.uploadDirectory, remoteFilePath)
        val sanitizedSubtaskName = sanitizeSubtaskName(subtaskName, normalizedRemotePath)
        val payloadJson =
            buildStartPrintPayload(
                sequenceId = sequenceCounter.getAndIncrement().toString(),
                remoteFilePath = normalizedRemotePath,
                subtaskName = sanitizedSubtaskName,
                useAms = useAms,
                amsMapping = amsMapping,
                bedLeveling = bedLeveling,
                plateNumber = plateNumber,
            )

        publishCommandQos1(
            config = config,
            serial = serial,
            payloadJson = payloadJson,
            commandLabel = "project_file",
        )
    }

    /**
     * Publishes a `pause`, `resume`, or `stop` print control command to `device/{serial}/request`.
     *
     * Always rejected with [BambuLanException.CloudSafeModeBlocksControl] unless
     * `config.connectionMode == PrinterConnectionMode.LAN_DEVELOPER`.
     */
    suspend fun publishPrintControl(config: BambuPrinterConfig, command: PrintControlCommand) {
        if (config.connectionMode != PrinterConnectionMode.LAN_DEVELOPER) {
            throw BambuLanException.CloudSafeModeBlocksControl(
                "CLOUD_SAFE mode blocks publishing MQTT print control (${command.mqttCommand}) commands.",
            )
        }
        val serial = validateSerialNumber(config.serialNumber)
        val payloadJson =
            buildPrintControlPayload(
                sequenceId = sequenceCounter.getAndIncrement().toString(),
                command = command,
            )
        publishCommandQos1(
            config = config,
            serial = serial,
            payloadJson = payloadJson,
            commandLabel = command.mqttCommand,
        )
    }

    /**
     * Publishes a `system.ledctrl` command for `chamber_light` to `device/{serial}/request`.
     *
     * Always rejected with [BambuLanException.CloudSafeModeBlocksControl] unless
     * `config.connectionMode == PrinterConnectionMode.LAN_DEVELOPER`.
     */
    suspend fun publishChamberLight(config: BambuPrinterConfig, enabled: Boolean) {
        if (config.connectionMode != PrinterConnectionMode.LAN_DEVELOPER) {
            throw BambuLanException.CloudSafeModeBlocksControl(
                "CLOUD_SAFE mode blocks publishing MQTT chamber light control commands.",
            )
        }
        val serial = validateSerialNumber(config.serialNumber)
        val payloadJson =
            buildChamberLightPayload(
                sequenceId = sequenceCounter.getAndIncrement().toString(),
                enabled = enabled,
            )
        publishCommandQos1(
            config = config,
            serial = serial,
            payloadJson = payloadJson,
            commandLabel = "ledctrl",
        )
    }

    private suspend fun publishCommandQos1(config: BambuPrinterConfig, serial: String, payloadJson: String, commandLabel: String) {
        withContext(Dispatchers.IO) {
            val socketTracker = CancellableSocketTracker()
            val cancelHandle = socketTracker.attachTo(currentCoroutineContext())
            var sslSocket: SSLSocket? = null
            var primaryError: Throwable? = null
            val deadlineMs = clockMs() + ioTimeoutMs.toLong()
            try {
                val session = openAuthenticatedSession(config, connectTimeoutMs, socketTracker)
                sslSocket = session.socket
                applyRemainingTimeout(session.socket, deadlineMs, ioTimeoutMs.toLong())

                val packetId = INITIAL_PACKET_ID
                MqttCodec.writePacket(
                    session.output,
                    MqttPacket.Publish(
                        topic = requestTopic(serial),
                        payload = payloadJson.toByteArray(StandardCharsets.UTF_8),
                        qos = 1,
                        packetId = packetId,
                    ),
                )
                awaitPubAck(session, packetId, deadlineMs)
            } catch (cancel: CancellationException) {
                primaryError = cancel
                throw cancel
            } catch (lanError: BambuLanException) {
                primaryError = lanError
                throw lanError
            } catch (ioError: IOException) {
                val mapped = mapIoOrCancel(ioError, "Failed to publish MQTT $commandLabel command to ${config.host}:${config.mqttsPort}.")
                primaryError = mapped
                throw mapped
            } finally {
                cancelHandle?.dispose()
                closeSessionQuietly(sslSocket, primaryError)
                socketTracker.close()
            }
        }
    }

    /**
     * Merges a Bambu `device/{serial}/report` JSON payload into [previous], returning `null` if the
     * payload is not valid JSON or does not contain a `"print"` object.
     */
    internal fun parseTelemetryUpdate(payloadUtf8: String, previous: BambuPrinterTelemetry, nowEpochMs: Long): BambuPrinterTelemetry? {
        val root = runCatching { json.parseToJsonElement(payloadUtf8) }.getOrNull() as? JsonObject ?: return null
        val printObj = root["print"] as? JsonObject ?: return null

        val gcodeState = printObj.stringOrNull("gcode_state") ?: previous.gcodeState
        val progressPercent = printObj.intOrNull("mc_percent") ?: previous.progressPercent
        val currentLayer = printObj.intOrNull("layer_num") ?: previous.currentLayer
        val totalLayers = printObj.intOrNull("total_layer_num") ?: previous.totalLayers
        val remainingMinutes = printObj.intOrNull("mc_remaining_time") ?: previous.remainingTimeMinutes
        val nozzleTemp = printObj.doubleOrNull("nozzle_temper") ?: previous.nozzleTempC
        val nozzleTarget = printObj.doubleOrNull("nozzle_target_temper") ?: previous.nozzleTargetTempC
        val bedTemp = printObj.doubleOrNull("bed_temper") ?: previous.bedTempC
        val bedTarget = printObj.doubleOrNull("bed_target_temper") ?: previous.bedTargetTempC
        val chamberTemp = printObj.doubleOrNull("chamber_temper") ?: previous.chamberTempC
        val subtaskName = printObj.stringOrNull("subtask_name") ?: previous.subtaskName
        val wifiSignal = parseWifiSignalDbm(printObj["wifi_signal"]) ?: previous.wifiSignalDbm
        val amsTrays = parseAmsTrays(printObj["ams"]) ?: previous.amsTrays
        val hmsAlerts = parseHmsAlerts(printObj["hms"]) ?: previous.hmsAlerts
        val chamberLightOn = parseChamberLightOn(printObj["lights_report"]) ?: previous.chamberLightOn

        return BambuPrinterTelemetry(
            gcodeState = gcodeState,
            progressPercent = progressPercent,
            currentLayer = currentLayer,
            totalLayers = totalLayers,
            remainingTimeMinutes = remainingMinutes,
            nozzleTempC = nozzleTemp,
            nozzleTargetTempC = nozzleTarget,
            bedTempC = bedTemp,
            bedTargetTempC = bedTarget,
            chamberTempC = chamberTemp,
            amsTrays = amsTrays,
            subtaskName = subtaskName,
            wifiSignalDbm = wifiSignal,
            updatedAtEpochMs = nowEpochMs,
            hmsAlerts = hmsAlerts,
            chamberLightOn = chamberLightOn,
        )
    }

    private fun openAuthenticatedSession(
        config: BambuPrinterConfig,
        socketConnectTimeoutMs: Int,
        socketTracker: CancellableSocketTracker,
    ): MqttSession {
        val socket =
            tlsConnector.connectPinnedTlsSocket(
                host = config.host,
                port = config.mqttsPort,
                approvedSha256Pin = config.approvedCertSha256Pin,
                timeoutMs = socketConnectTimeoutMs,
                onSocketCreated = socketTracker::track,
            )
        socket.soTimeout = ioTimeoutMs
        val input = BufferedInputStream(socket.inputStream)
        val output = socket.outputStream
        val clientId = generateClientId()

        MqttCodec.writePacket(
            output,
            MqttPacket.Connect(
                clientId = clientId,
                username = BambuLanProtocolConstants.LAN_USERNAME,
                password = config.accessCode,
                keepAliveSeconds = keepAliveSeconds,
                cleanSession = true,
            ),
        )
        val response =
            MqttCodec.readPacket(input)
                ?: throw BambuLanException.ProtocolError("Printer closed MQTTS socket before sending CONNACK.")
        if (response !is MqttPacket.ConnAck) {
            throw BambuLanException.ProtocolError("Expected MQTT CONNACK, got $response.")
        }
        when (response.returnCode) {
            MqttCodec.CONNACK_ACCEPTED -> return MqttSession(socket, input, output)
            MqttCodec.CONNACK_BAD_USERNAME_OR_PASSWORD,
            MqttCodec.CONNACK_NOT_AUTHORIZED,
            -> throw BambuLanException.AuthenticationFailed(
                "Printer rejected MQTTS credentials (CONNACK 0x${response.returnCode.toString(HEX_RADIX)}).",
            )
            else -> throw BambuLanException.ProtocolError(
                "MQTT broker rejected connection (CONNACK 0x${response.returnCode.toString(HEX_RADIX)}).",
            )
        }
    }

    private fun subscribeAndRequestPushAll(session: MqttSession, reportTopic: String, requestTopic: String) {
        val subscribeId = INITIAL_PACKET_ID
        MqttCodec.writePacket(
            session.output,
            MqttPacket.Subscribe(
                packetId = subscribeId,
                topicFilter = reportTopic,
                qos = 0,
            ),
        )
        val subAck = readUntilSubAck(session, subscribeId)
        if (subAck.returnCodes.isEmpty() || subAck.returnCodes.any { it == MqttCodec.SUBACK_FAILURE }) {
            throw BambuLanException.ProtocolError("MQTT SUBSCRIBE rejected for $reportTopic: ${subAck.returnCodes}.")
        }
        MqttCodec.writePacket(
            session.output,
            MqttPacket.Publish(
                topic = requestTopic,
                payload = PUSH_ALL_PAYLOAD.toByteArray(StandardCharsets.UTF_8),
                qos = 0,
            ),
        )
    }

    private fun readUntilSubAck(session: MqttSession, expectedPacketId: Int): MqttPacket.SubAck {
        while (true) {
            val packet =
                MqttCodec.readPacket(session.input)
                    ?: throw BambuLanException.ProtocolError("Printer closed MQTTS connection before SUBACK.")
            when (packet) {
                is MqttPacket.SubAck -> {
                    if (packet.packetId != expectedPacketId) {
                        throw BambuLanException.ProtocolError(
                            "Unexpected SUBACK packetId: expected $expectedPacketId, got ${packet.packetId}.",
                        )
                    }
                    return packet
                }
                is MqttPacket.Publish -> handleInboundPubAck(session.output, packet)
                else -> {
                    // Continue waiting for SUBACK.
                }
            }
        }
    }

    private fun awaitPubAck(session: MqttSession, expectedPacketId: Int, deadlineMs: Long) {
        while (true) {
            applyRemainingTimeout(session.socket, deadlineMs, ioTimeoutMs.toLong())
            val packet =
                MqttCodec.readPacket(session.input)
                    ?: throw BambuLanException.ProtocolError("Printer closed MQTTS connection before PUBACK.")
            when (packet) {
                is MqttPacket.PubAck -> {
                    if (packet.packetId == expectedPacketId) {
                        return
                    }
                }
                is MqttPacket.Publish -> handleInboundPubAck(session.output, packet)
                else -> {
                    // Continue waiting for PUBACK.
                }
            }
        }
    }

    private fun handleInboundPubAck(output: OutputStream, packet: MqttPacket.Publish): Boolean {
        if (packet.qos == 1 && packet.packetId != null) {
            MqttCodec.writePacket(output, MqttPacket.PubAck(packet.packetId))
            return true
        }
        return false
    }

    private fun applyRemainingTimeout(socket: SSLSocket, deadlineMs: Long, totalTimeoutMs: Long) {
        val remainingMs = deadlineMs - clockMs()
        if (remainingMs <= 0L) {
            throw BambuLanException.TransportIoError("Timed out after ${totalTimeoutMs}ms waiting for MQTTS response.")
        }
        socket.soTimeout =
            remainingMs
                .coerceAtLeast(MIN_SOCKET_TIMEOUT_MS.toLong())
                .coerceAtMost(Int.MAX_VALUE.toLong())
                .toInt()
    }

    private suspend fun mapIoOrCancel(ioError: IOException, message: String): Exception = if (!currentCoroutineContext().isActive) {
        CancellationException("MQTTS operation cancelled.", ioError)
    } else {
        BambuLanException.TransportIoError(message, ioError)
    }

    private fun closeSessionQuietly(socket: SSLSocket?, priorError: Throwable?) {
        if (socket == null) {
            return
        }
        if (!socket.isClosed) {
            try {
                MqttCodec.writePacket(socket.outputStream, MqttPacket.Disconnect)
            } catch (disconnectError: IOException) {
                priorError?.addSuppressed(disconnectError)
            }
        }
        TofuTlsSocketConnector.closeQuietly(socket, priorError)
    }

    private fun generateClientId(): String {
        val bytes = ByteArray(CLIENT_ID_RANDOM_BYTES)
        secureRandom.nextBytes(bytes)
        val suffix =
            buildString(CLIENT_ID_RANDOM_BYTES * 2) {
                for (byte in bytes) {
                    val value = byte.toInt() and BYTE_MASK
                    append(HEX_DIGITS[value ushr HIGH_NIBBLE_SHIFT])
                    append(HEX_DIGITS[value and LOW_NIBBLE_MASK])
                }
            }
        return "$CLIENT_ID_PREFIX$suffix"
    }

    private data class MqttSession(val socket: SSLSocket, val input: BufferedInputStream, val output: OutputStream)

    companion object {
        const val DEFAULT_IO_TIMEOUT_MS: Int = 10_000
        const val DEFAULT_SNAPSHOT_TIMEOUT_MS: Long = 8_000L
        const val DEFAULT_PING_INTERVAL_MS: Long = 15_000L
        const val PUSH_ALL_PAYLOAD: String = """{"pushing":{"sequence_id":"1","command":"pushall"}}"""

        private const val CLIENT_ID_PREFIX = "foldslice-"
        private const val CLIENT_ID_RANDOM_BYTES = 4
        private const val INITIAL_PACKET_ID = 1
        private const val MIN_SOCKET_TIMEOUT_MS = 50
        private const val MS_PER_SECOND = 1_000L
        private const val NANOS_PER_MS = 1_000_000L
        private const val MAX_KEEP_ALIVE_SECONDS = 65_535
        private const val HEX_RADIX = 16
        private const val BYTE_MASK = 0xFF
        private const val HIGH_NIBBLE_SHIFT = 4
        private const val LOW_NIBBLE_MASK = 0x0F
        private const val HEX_DIGITS = "0123456789abcdef"
        private const val RGB_HEX_LENGTH = 6
        private const val RGBA_HEX_LENGTH = 8
        private const val CHAMBER_LIGHT_NODE = "chamber_light"
        private const val LED_MODE_ON = "on"
        private const val LED_MODE_OFF = "off"
        private const val DEFAULT_LED_ON_TIME_MS = 500
        private const val DEFAULT_LED_OFF_TIME_MS = 500

        private val WIFI_SIGNAL_REGEX = Regex("""-?\d+""")

        fun reportTopic(serialNumber: String): String = "device/${validateSerialNumber(serialNumber)}/report"

        fun requestTopic(serialNumber: String): String = "device/${validateSerialNumber(serialNumber)}/request"

        internal fun validateSerialNumber(serialNumber: String): String {
            val trimmed = serialNumber.trim()
            require(trimmed.isNotEmpty()) { "Printer serialNumber must not be blank." }
            require(
                trimmed.none { ch ->
                    ch == '/' ||
                        ch == '+' ||
                        ch == '#' ||
                        ch == '\r' ||
                        ch == '\n' ||
                        ch == '\u0000' ||
                        ch.isISOControl()
                },
            ) {
                "Printer serialNumber contains forbidden MQTT topic characters."
            }
            return trimmed
        }

        internal fun buildStartPrintPayload(
            sequenceId: String,
            remoteFilePath: String,
            subtaskName: String,
            useAms: Boolean,
            amsMapping: List<Int>,
            bedLeveling: Boolean,
            plateNumber: Int,
        ): String = buildJsonObject {
            putJsonObject("print") {
                put("sequence_id", sequenceId)
                put("command", "project_file")
                put("param", "Metadata/plate_$plateNumber.gcode")
                put("subtask_name", subtaskName)
                put("url", "ftp://$remoteFilePath")
                put("timelapse", false)
                put("bed_leveling", bedLeveling)
                put("flow_cali", false)
                put("vibration_cali", false)
                put("layer_inspect", false)
                put("use_ams", useAms)
                putJsonArray("ams_mapping") {
                    for (slot in amsMapping) {
                        add(JsonPrimitive(slot))
                    }
                }
            }
        }.toString()

        internal fun buildPrintControlPayload(sequenceId: String, command: PrintControlCommand): String = buildJsonObject {
            putJsonObject("print") {
                put("sequence_id", sequenceId)
                put("command", command.mqttCommand)
            }
        }.toString()

        internal fun buildChamberLightPayload(sequenceId: String, enabled: Boolean): String = buildJsonObject {
            putJsonObject("system") {
                put("sequence_id", sequenceId)
                put("command", "ledctrl")
                put("led_node", CHAMBER_LIGHT_NODE)
                put("led_mode", if (enabled) LED_MODE_ON else LED_MODE_OFF)
                put("led_on_time", DEFAULT_LED_ON_TIME_MS)
                put("led_off_time", DEFAULT_LED_OFF_TIME_MS)
                put("loop_times", 0)
                put("interval_time", 0)
            }
        }.toString()

        internal fun normalizeRemotePath(defaultUploadDirectory: String, remoteFilePath: String): String {
            val trimmed = remoteFilePath.trim().replace('\\', '/')
            val lastSlash = trimmed.lastIndexOf('/')
            val (dir, fileName) =
                if (lastSlash < 0) {
                    BambuFtpsClient.sanitizeUploadDirectory(defaultUploadDirectory) to
                        BambuFtpsClient.sanitizeRemoteFileName(trimmed)
                } else {
                    val rawDir = trimmed.substring(0, lastSlash).ifEmpty { "/" }
                    val rawFile = trimmed.substring(lastSlash + 1)
                    BambuFtpsClient.sanitizeUploadDirectory(rawDir) to
                        BambuFtpsClient.sanitizeRemoteFileName(rawFile)
                }
            return if (dir == "/") "/$fileName" else "$dir/$fileName"
        }

        private fun sanitizeSubtaskName(rawSubtaskName: String, normalizedRemotePath: String): String {
            val cleaned =
                buildString(rawSubtaskName.length) {
                    for (ch in rawSubtaskName) {
                        if (!isForbiddenControlChar(ch)) {
                            append(ch)
                        }
                    }
                }.trim()
            if (cleaned.isNotEmpty()) {
                return cleaned
            }
            return normalizedRemotePath
                .substringAfterLast('/')
                .removeSuffix(".gcode.3mf")
                .removeSuffix(".3mf")
        }

        private fun isForbiddenControlChar(ch: Char): Boolean = ch == '\r' || ch == '\n' || ch == '\u0000' || ch.isISOControl()

        private fun parseHmsAlerts(hmsElement: JsonElement?): List<BambuHmsAlert>? {
            val entries = hmsElement as? JsonArray ?: return null
            return entries.mapNotNull { entry ->
                val obj = entry as? JsonObject ?: return@mapNotNull null
                val attr = parseHmsLong(obj["attr"]) ?: return@mapNotNull null
                val code = parseHmsLong(obj["code"]) ?: return@mapNotNull null
                BambuHmsDecoder.decode(attr = attr, code = code)
            }
        }

        private fun parseHmsLong(element: JsonElement?): Long? {
            val primitive = element as? JsonPrimitive ?: return null
            if (!primitive.isString) {
                return primitive.longOrNull
            }
            return BambuHmsDecoder.parseNumericOrHex(primitive.content)
        }

        private fun parseChamberLightOn(lightsReportElement: JsonElement?): Boolean? {
            val entries = lightsReportElement as? JsonArray ?: return null
            for (entry in entries) {
                val obj = entry as? JsonObject ?: continue
                if (obj.stringOrNull("node") == CHAMBER_LIGHT_NODE) {
                    return when (obj.stringOrNull("mode")?.trim()?.lowercase()) {
                        LED_MODE_ON -> true
                        LED_MODE_OFF -> false
                        else -> null
                    }
                }
            }
            return null
        }

        private fun parseAmsTrays(amsElement: JsonElement?): List<AmsTrayStatus>? {
            val amsObject = amsElement as? JsonObject ?: return null
            val units = amsObject["ams"] as? JsonArray ?: return null
            return units.flatMap { unitElement -> parseAmsUnitTrays(unitElement as? JsonObject) }
        }

        private fun parseAmsUnitTrays(unit: JsonObject?): List<AmsTrayStatus> {
            val amsIndex = unit?.intOrNull("id") ?: return emptyList()
            val unitTrays = unit["tray"] as? JsonArray ?: return emptyList()
            return unitTrays.mapNotNull { trayElement -> parseSingleTray(amsIndex, trayElement as? JsonObject) }
        }

        private fun parseSingleTray(amsIndex: Int, tray: JsonObject?): AmsTrayStatus? {
            val trayIndex = tray?.intOrNull("id") ?: return null
            val filamentType = tray.stringOrNull("tray_type")?.trim().orEmpty()
            if (filamentType.isEmpty()) {
                return null
            }
            val rawRemain = tray.intOrNull("remain")
            val remainPercent = if (rawRemain != null && rawRemain >= 0) rawRemain else null
            return AmsTrayStatus(
                amsIndex = amsIndex,
                trayIndex = trayIndex,
                filamentType = filamentType,
                colorHex = normalizeTrayColorHex(tray.stringOrNull("tray_color")),
                remainPercent = remainPercent,
            )
        }

        private fun normalizeTrayColorHex(rawColor: String?): String {
            val stripped = rawColor?.trim()?.removePrefix("#").orEmpty()
            val rgb =
                when {
                    stripped.length == RGBA_HEX_LENGTH -> stripped.substring(0, RGB_HEX_LENGTH)
                    stripped.length == RGB_HEX_LENGTH -> stripped
                    else -> "CCCCCC"
                }
            return "#${rgb.uppercase()}"
        }

        private fun parseWifiSignalDbm(element: JsonElement?): Int? {
            val primitive = element as? JsonPrimitive ?: return null
            primitive.intOrNull?.let { return it }
            val match = WIFI_SIGNAL_REGEX.find(primitive.content) ?: return null
            return match.value.toIntOrNull()
        }

        private fun JsonObject.stringOrNull(key: String): String? {
            val primitive = this[key] as? JsonPrimitive ?: return null
            return if (primitive.isString) primitive.content else null
        }

        private fun JsonObject.intOrNull(key: String): Int? {
            val primitive = this[key] as? JsonPrimitive ?: return null
            return primitive.intOrNull ?: primitive.content.toIntOrNull()
        }

        private fun JsonObject.doubleOrNull(key: String): Double? {
            val primitive = this[key] as? JsonPrimitive ?: return null
            return primitive.doubleOrNull ?: primitive.content.toDoubleOrNull()
        }
    }
}
