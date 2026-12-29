package com.foldslice.bambulan

import com.foldslice.bambulan.ftps.BambuFtpsClient
import com.foldslice.bambulan.model.BambuLanException
import com.foldslice.bambulan.model.BambuPrinterConfig
import com.foldslice.bambulan.model.PrinterConnectionMode
import com.foldslice.bambulan.model.SendJobState
import com.foldslice.bambulan.model.ServerCertificateInfo
import com.foldslice.bambulan.model.UploadProgress
import com.foldslice.bambulan.mqtt.BambuMqttClient
import com.foldslice.bambulan.mqtt.MqttCodec
import com.foldslice.bambulan.mqtt.MqttPacket
import com.foldslice.bambulan.tls.TofuTlsSocketConnector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import kotlin.random.Random

class BambuLanTransportTest {
    private val printerIdentity = TestTlsCertificates.generatePrinterIdentity("BambuLab-H2C-Primary")
    private val rotatedIdentity = TestTlsCertificates.generatePrinterIdentity("BambuLab-MITM-Rotated")

    @Test
    fun tofuUnpinnedAbortsBeforeSendingFtpsOrMqttCredentials() = runBlocking {
        MockFtpsServer(printerIdentity, acceptMultipleConnections = false).use { ftpsServer ->
            val service = BambuLanService()
            val probed = service.probePrinterCertificate(host = "127.0.0.1", port = ftpsServer.port)
            assertEquals(printerIdentity.info.sha256Fingerprint, probed.sha256Fingerprint)
            assertTrue(probed.subjectDn.contains("BambuLab-H2C-Primary"))
        }

        MockFtpsServer(printerIdentity).use { ftpsServer ->
            val config = testConfig(ftpsPort = ftpsServer.port, mqttsPort = 1, pin = null)
            val ftpsClient = BambuFtpsClient()
            val payload = "cube-data".toByteArray(StandardCharsets.UTF_8)
            val error =
                assertThrowsLan<BambuLanException.TofuApprovalRequired> {
                    ftpsClient
                        .uploadFile(config, "cube.gcode.3mf", payload.size.toLong()) {
                            ByteArrayInputStream(payload)
                        }.toList()
                }
            assertEquals(printerIdentity.info.sha256Fingerprint, error.certificate.sha256Fingerprint)
            assertTrue("Expected zero FTPS commands before TOFU approval", ftpsServer.commandsReceived.isEmpty())
        }

        MockMqttsBroker(printerIdentity).use { broker ->
            val config = testConfig(ftpsPort = 1, mqttsPort = broker.port, pin = null)
            val mqttClient = BambuMqttClient()
            val snapshotError =
                assertThrowsLan<BambuLanException.TofuApprovalRequired> {
                    mqttClient.fetchTelemetrySnapshot(config, timeoutMs = 3_000L)
                }
            assertEquals(printerIdentity.info.sha256Fingerprint, snapshotError.certificate.sha256Fingerprint)
            assertTrue("Expected zero MQTT packets before TOFU approval", broker.receivedPackets.isEmpty())
        }

        MockMqttsBroker(printerIdentity).use { broker ->
            val config = testConfig(ftpsPort = 1, mqttsPort = broker.port, pin = null)
            val mqttClient = BambuMqttClient()
            val streamError =
                assertThrowsLan<BambuLanException.TofuApprovalRequired> {
                    mqttClient.observeTelemetry(config).first()
                }
            assertEquals(printerIdentity.info.sha256Fingerprint, streamError.certificate.sha256Fingerprint)
            assertTrue("Expected zero MQTT packets before TOFU approval", broker.receivedPackets.isEmpty())
        }
    }

    @Test
    fun matchingPinSucceedsAndRotatedMitmCertThrowsMismatchOnControlAndData() = runBlocking {
        val payload = Random(42).nextBytes(20 * 1024)
        val normalizedColonlessPin =
            "sha256:" +
                printerIdentity.info.sha256Fingerprint
                    .replace(":", "")
                    .lowercase()

        MockFtpsServer(printerIdentity).use { ftpsServer ->
            val config = testConfig(ftpsPort = ftpsServer.port, mqttsPort = 1, pin = normalizedColonlessPin)
            val path =
                BambuFtpsClient().uploadFileWithResult(
                    config = config,
                    remoteFileName = "pin_ok.gcode.3mf",
                    totalBytes = payload.size.toLong(),
                    inputStreamProvider = { ByteArrayInputStream(payload) },
                )
            assertEquals("/cache/pin_ok.gcode.3mf", path)
            assertArrayEquals(payload, ftpsServer.uploadedBytes.get())
        }

        MockFtpsServer(rotatedIdentity).use { mitmFtps ->
            val config = testConfig(ftpsPort = mitmFtps.port, mqttsPort = 1, pin = printerIdentity.info.sha256Fingerprint)
            val error =
                assertThrowsLan<BambuLanException.CertificatePinMismatch> {
                    BambuFtpsClient().uploadFileWithResult(
                        config = config,
                        remoteFileName = "mitm.gcode.3mf",
                        totalBytes = payload.size.toLong(),
                        inputStreamProvider = { ByteArrayInputStream(payload) },
                    )
                }
            assertEquals(printerIdentity.info.sha256Fingerprint, error.expectedPin)
            assertEquals(rotatedIdentity.info.sha256Fingerprint, error.actualCertificate.sha256Fingerprint)
            assertTrue("No FTPS commands may be sent to MITM server", mitmFtps.commandsReceived.isEmpty())
        }

        MockFtpsServer(serverIdentity = printerIdentity, dataIdentity = rotatedIdentity).use { swappedDataFtps ->
            val config = testConfig(ftpsPort = swappedDataFtps.port, mqttsPort = 1, pin = printerIdentity.info.sha256Fingerprint)
            val error =
                assertThrowsLan<BambuLanException.CertificatePinMismatch> {
                    BambuFtpsClient().uploadFileWithResult(
                        config = config,
                        remoteFileName = "data_mitm.gcode.3mf",
                        totalBytes = payload.size.toLong(),
                        inputStreamProvider = { ByteArrayInputStream(payload) },
                    )
                }
            assertEquals(rotatedIdentity.info.sha256Fingerprint, error.actualCertificate.sha256Fingerprint)
        }

        MockMqttsBroker(rotatedIdentity).use { mitmBroker ->
            val config = testConfig(ftpsPort = 1, mqttsPort = mitmBroker.port, pin = printerIdentity.info.sha256Fingerprint)
            val error =
                assertThrowsLan<BambuLanException.CertificatePinMismatch> {
                    BambuMqttClient().fetchTelemetrySnapshot(config, timeoutMs = 3_000L)
                }
            assertEquals(printerIdentity.info.sha256Fingerprint, error.expectedPin)
            assertEquals(rotatedIdentity.info.sha256Fingerprint, error.actualCertificate.sha256Fingerprint)
            assertTrue("No MQTT CONNECT packet may be sent to MITM broker", mitmBroker.receivedPackets.isEmpty())
        }
    }

    @Test
    fun implicitFtpsUploadHandlesPasvZeroIpMultiLine220AuthFailureAndSanitization() = runBlocking {
        val payload = Random(7).nextBytes(64 * 1024 + 513)

        MockFtpsServer(
            serverIdentity = printerIdentity,
            expectedPassword = "secret-code",
            useMultiLineWelcome = true,
            supportEpsv = false,
            pasvAdvertisedIp = "0,0,0,0",
        ).use { server ->
            val config =
                testConfig(
                    ftpsPort = server.port,
                    mqttsPort = 1,
                    pin = printerIdentity.info.sha256Fingerprint,
                    accessCode = "secret-code",
                )
            val updates = mutableListOf<UploadProgress>()
            val remotePath =
                BambuFtpsClient().uploadFileWithResult(
                    config = config,
                    remoteFileName = "../../bad\r\nDELE foo.gcode.3mf",
                    totalBytes = payload.size.toLong(),
                    inputStreamProvider = { ByteArrayInputStream(payload) },
                    onProgress = { updates.add(it) },
                )

            val expectedSanitized = BambuFtpsClient.sanitizeRemoteFileName("../../bad\r\nDELE foo.gcode.3mf")
            assertEquals("badDELE foo.gcode.3mf", expectedSanitized)
            assertEquals("/cache/$expectedSanitized", remotePath)
            assertEquals(expectedSanitized, server.uploadedFileName.get())
            assertArrayEquals(payload, server.uploadedBytes.get())
            assertTrue(server.commandsReceived.contains("PBSZ 0"))
            assertTrue(server.commandsReceived.contains("PROT P"))
            assertTrue(server.commandsReceived.contains("USER bblp"))
            assertTrue(server.commandsReceived.contains("TYPE I"))
            assertTrue(server.commandsReceived.contains("EPSV"))
            assertTrue(server.commandsReceived.contains("PASV"))
            assertTrue(server.commandsReceived.contains("QUIT"))
            assertTrue("Progress must reach 1.0f", updates.last().fraction == 1.0f)
            assertEquals(payload.size.toLong(), updates.last().bytesTransferred)
            assertTrue("Expected multi-chunk progress updates", updates.size >= 5)
        }

        MockFtpsServer(
            serverIdentity = printerIdentity,
            supportEpsv = true,
            rejectCacheDirectory = true,
        ).use { epsvFallbackServer ->
            val config = testConfig(ftpsPort = epsvFallbackServer.port, mqttsPort = 1, pin = printerIdentity.info.sha256Fingerprint)
            val remotePath =
                BambuFtpsClient().uploadFileWithResult(
                    config = config,
                    remoteFileName = "...hidden_model.gcode.3mf",
                    totalBytes = payload.size.toLong(),
                    inputStreamProvider = { ByteArrayInputStream(payload) },
                )
            assertEquals("/hidden_model.gcode.3mf", remotePath)
            assertFalse(epsvFallbackServer.commandsReceived.contains("PASV"))
            assertArrayEquals(payload, epsvFallbackServer.uploadedBytes.get())
        }

        MockFtpsServer(serverIdentity = printerIdentity, expectedPassword = "correct").use { server ->
            val config =
                testConfig(
                    ftpsPort = server.port,
                    mqttsPort = 1,
                    pin = printerIdentity.info.sha256Fingerprint,
                    accessCode = "wrong",
                )
            assertThrowsLan<BambuLanException.AuthenticationFailed> {
                BambuFtpsClient().uploadFileWithResult(
                    config = config,
                    remoteFileName = "auth.gcode.3mf",
                    totalBytes = 4L,
                    inputStreamProvider = { ByteArrayInputStream(byteArrayOf(1, 2, 3, 4)) },
                )
            }
        }

        assertEquals("plate.gcode.3mf", BambuFtpsClient.sanitizeRemoteFileName("..../\\..plate\u0000\r\n.gcode.3mf"))
        assertThrowsIllegalArgument { BambuFtpsClient.sanitizeRemoteFileName("   ") }
        assertThrowsIllegalArgument { BambuFtpsClient.sanitizeRemoteFileName("../..") }
        assertThrowsIllegalArgument { BambuFtpsClient.sanitizeRemoteFileName(".\r\n\t.") }
        assertThrowsIllegalArgument { BambuFtpsClient.sanitizeUploadDirectory("/cache/../secret") }
        assertThrowsIllegalArgument { BambuFtpsClient.sanitizeUploadDirectory("/cache\r\n") }
        assertEquals(32_769, BambuFtpsClient.parsePasvPort("227 Entering Passive Mode (0,0,0,0,128,1)"))
        assertEquals(50_012, BambuFtpsClient.parseEpsvPort("229 Entering Extended Passive Mode (|||50012|)"))
    }

    @Test
    fun mqttsFramingTelemetryParsingAndKeepAlive() = runBlocking {
        val delta1 =
            """
                {
                  "print": {
                    "gcode_state": "RUNNING",
                    "mc_percent": 42,
                    "layer_num": 58,
                    "total_layer_num": 140,
                    "mc_remaining_time": 37,
                    "nozzle_temper": 220.5,
                    "nozzle_target_temper": 220.0,
                    "bed_temper": 59.8,
                    "bed_target_temper": 60.0,
                    "chamber_temper": 38.2,
                    "subtask_name": "calibration_cube",
                    "wifi_signal": "-52dBm",
                    "ams": {
                      "ams": [
                        {
                          "id": "0",
                          "tray": [
                            {"id": "0", "tray_type": "PLA", "tray_color": "00AE42FF", "remain": 78},
                            {"id": "1", "tray_type": "PETG", "tray_color": "112233", "remain": -1},
                            {"id": "2", "tray_type": ""}
                          ]
                        }
                      ]
                    }
                  }
                }
            """.trimIndent()
        val delta2 = """{"print":{"layer_num":59,"nozzle_temper":221.0}}"""

        MockMqttsBroker(
            identity = printerIdentity,
            expectedPassword = "mqtt-secret",
            reportPayloadsOnPushAll = listOf(delta1, delta2),
            reportQos = 1,
            respondToPing = true,
        ).use { broker ->
            val config =
                testConfig(
                    ftpsPort = 1,
                    mqttsPort = broker.port,
                    pin = printerIdentity.info.sha256Fingerprint,
                    accessCode = "mqtt-secret",
                )
            val mqttClient =
                BambuMqttClient(
                    ioTimeoutMs = 1_500,
                    pingIntervalMs = 200L,
                )

            val emissions = mqttClient.observeTelemetry(config).take(2).toList()
            val first = emissions[0]
            assertEquals("RUNNING", first.gcodeState)
            assertEquals(42, first.progressPercent)
            assertEquals(58, first.currentLayer)
            assertEquals(140, first.totalLayers)
            assertEquals(37, first.remainingTimeMinutes)
            assertEquals(220.5, first.nozzleTempC, 0.001)
            assertEquals(220.0, first.nozzleTargetTempC, 0.001)
            assertEquals(59.8, first.bedTempC, 0.001)
            assertEquals(60.0, first.bedTargetTempC, 0.001)
            assertEquals(38.2, first.chamberTempC!!, 0.001)
            assertEquals("calibration_cube", first.subtaskName)
            assertEquals(-52, first.wifiSignalDbm)
            assertEquals(2, first.amsTrays.size)
            assertEquals("#00AE42", first.amsTrays[0].colorHex)
            assertEquals(78, first.amsTrays[0].remainPercent)
            assertEquals("PETG", first.amsTrays[1].filamentType)
            assertEquals("#112233", first.amsTrays[1].colorHex)
            assertEquals(null, first.amsTrays[1].remainPercent)

            val second = emissions[1]
            assertEquals(59, second.currentLayer)
            assertEquals(221.0, second.nozzleTempC, 0.001)
            assertEquals("RUNNING", second.gcodeState)
            assertEquals(2, second.amsTrays.size)

            val connect = broker.receivedConnect.get()
            assertNotNull(connect)
            assertTrue(connect!!.clientId.startsWith("foldslice-"))
            assertEquals("bblp", connect.username)
            assertEquals("mqtt-secret", connect.password)
            assertTrue(connect.cleanSession)
            assertEquals(30, connect.keepAliveSeconds)
            assertTrue(broker.publishedMessages.contains("device/01P00A000000001/request" to BambuMqttClient.PUSH_ALL_PAYLOAD))
            assertTrue("Expected QoS 1 PUBACK acknowledgements", broker.pubAckCount.get() >= 2)
            assertTrue("Expected clean DISCONNECT", broker.disconnectReceived.get())
        }

        MockMqttsBroker(
            identity = printerIdentity,
            reportPayloadsOnPushAll = emptyList(),
            respondToPing = true,
        ).use { pingBroker ->
            val config = testConfig(ftpsPort = 1, mqttsPort = pingBroker.port, pin = printerIdentity.info.sha256Fingerprint)
            val mqttClient = BambuMqttClient(ioTimeoutMs = 2_000, pingIntervalMs = 100L)
            val job =
                launch(Dispatchers.IO) {
                    mqttClient.observeTelemetry(config).collect { }
                }
            val deadline = System.currentTimeMillis() + 2_000L
            while (pingBroker.pingReqCount.get() == 0 && System.currentTimeMillis() < deadline) {
                delay(25L)
            }
            job.cancelAndJoin()
            assertTrue("Expected at least one PINGREQ during idle stream", pingBroker.pingReqCount.get() >= 1)
        }
    }

    @Test
    fun mqttsAuthRejectionAndCodecBounds() = runBlocking {
        for (badCode in listOf(MqttCodec.CONNACK_BAD_USERNAME_OR_PASSWORD, MqttCodec.CONNACK_NOT_AUTHORIZED)) {
            MockMqttsBroker(
                identity = printerIdentity,
                expectedPassword = "valid",
                authFailureReturnCode = badCode,
            ).use { broker ->
                val config =
                    testConfig(
                        ftpsPort = 1,
                        mqttsPort = broker.port,
                        pin = printerIdentity.info.sha256Fingerprint,
                        accessCode = "bad",
                    )
                assertThrowsLan<BambuLanException.AuthenticationFailed> {
                    BambuMqttClient().fetchTelemetrySnapshot(config, timeoutMs = 3_000L)
                }
            }
        }

        for (length in listOf(0, 127, 128, 16_383, 16_384, MqttCodec.MAX_REMAINING_LENGTH)) {
            val encoded = MqttCodec.encodeRemainingLength(length)
            val decoded = MqttCodec.readRemainingLength(ByteArrayInputStream(encoded))
            assertEquals(length, decoded)
        }
        assertThrowsLan<BambuLanException.ProtocolError> {
            MqttCodec.encodeRemainingLength(MqttCodec.MAX_REMAINING_LENGTH + 1)
        }
        assertThrowsLan<BambuLanException.ProtocolError> {
            MqttCodec.readRemainingLength(
                ByteArrayInputStream(byteArrayOf(0x80.toByte(), 0x80.toByte(), 0x80.toByte(), 0x80.toByte(), 0x01)),
            )
        }
        assertThrowsLan<BambuLanException.ProtocolError> {
            MqttCodec.readRemainingLength(ByteArrayInputStream(byteArrayOf(0x81.toByte(), 0x80.toByte(), 0x80.toByte(), 0x01)))
        }
        val roundTrip =
            MqttPacket.Publish(
                topic = "device/abc/report",
                payload = """{"print":{"mc_percent":10}}""".toByteArray(StandardCharsets.UTF_8),
                qos = 1,
                packetId = 77,
                retain = true,
            )
        assertEquals(roundTrip, MqttCodec.readPacket(ByteArrayInputStream(MqttCodec.encodePacket(roundTrip))))
    }

    @Test
    fun cloudSafeBlocksProjectFileAndLanDeveloperPublishesIt() = runBlocking {
        val payload = "gcode-3mf-payload".toByteArray(StandardCharsets.UTF_8)
        val service = BambuLanService()

        MockFtpsServer(printerIdentity).use { ftpsServer ->
            MockMqttsBroker(printerIdentity).use { broker ->
                val cloudSafeConfig =
                    testConfig(
                        ftpsPort = ftpsServer.port,
                        mqttsPort = broker.port,
                        pin = printerIdentity.info.sha256Fingerprint,
                        mode = PrinterConnectionMode.CLOUD_SAFE,
                    )
                val states =
                    service
                        .sendJobToPrinter(
                            config = cloudSafeConfig,
                            remoteFileName = "arch.gcode.3mf",
                            totalBytes = payload.size.toLong(),
                            inputStreamProvider = { ByteArrayInputStream(payload) },
                        ).toList()

                assertEquals(SendJobState.UploadedCloudSafe("/cache/arch.gcode.3mf"), states.last())
                assertArrayEquals(payload, ftpsServer.uploadedBytes.get())
                assertTrue("CLOUD_SAFE must never connect to MQTT for job start", broker.receivedPackets.isEmpty())

                assertThrowsLan<BambuLanException.CloudSafeModeBlocksAutoStart> {
                    service.startUploadedPrint(
                        config = cloudSafeConfig,
                        remoteFilePath = "/cache/arch.gcode.3mf",
                        subtaskName = "arch",
                    )
                }
                assertThrowsLan<BambuLanException.CloudSafeModeBlocksAutoStart> {
                    BambuMqttClient().publishStartPrint(
                        config = cloudSafeConfig,
                        remoteFilePath = "/cache/arch.gcode.3mf",
                        subtaskName = "arch",
                    )
                }
            }
        }

        MockFtpsServer(printerIdentity).use { ftpsServer ->
            MockMqttsBroker(printerIdentity).use { broker ->
                val lanDevConfig =
                    testConfig(
                        ftpsPort = ftpsServer.port,
                        mqttsPort = broker.port,
                        pin = printerIdentity.info.sha256Fingerprint,
                        mode = PrinterConnectionMode.LAN_DEVELOPER,
                    )
                val states =
                    service
                        .sendJobToPrinter(
                            config = lanDevConfig,
                            remoteFileName = "arch.gcode.3mf",
                            totalBytes = payload.size.toLong(),
                            inputStreamProvider = { ByteArrayInputStream(payload) },
                            subtaskName = "Arch\r\nPlate",
                            useAms = true,
                            amsMapping = listOf(0, 2),
                            bedLeveling = true,
                        ).toList()

                assertTrue(states.any { it == SendJobState.StartingPrint("/cache/arch.gcode.3mf") })
                assertEquals(SendJobState.UploadedAndStarted("/cache/arch.gcode.3mf"), states.last())
                assertEquals(1, broker.publishedMessages.size)
                val (topic, jsonText) = broker.publishedMessages.single()
                assertEquals("device/01P00A000000001/request", topic)
                val printObj = Json.parseToJsonElement(jsonText).jsonObject["print"]!!.jsonObject
                assertEquals("project_file", printObj["command"]!!.jsonPrimitive.content)
                assertEquals("Metadata/plate_1.gcode", printObj["param"]!!.jsonPrimitive.content)
                assertEquals("ftp:///cache/arch.gcode.3mf", printObj["url"]!!.jsonPrimitive.content)
                assertEquals("ArchPlate", printObj["subtask_name"]!!.jsonPrimitive.content)
                assertTrue(printObj["use_ams"]!!.jsonPrimitive.boolean)
                assertTrue(printObj["bed_leveling"]!!.jsonPrimitive.boolean)
                assertEquals(listOf(0, 2), printObj["ams_mapping"]!!.jsonArray.map { it.jsonPrimitive.int })
            }
        }
    }

    @Test
    fun socketTimeoutAndMidUploadCancellationRecoverCleanlyWithoutHungThreads() = runBlocking {
        MockFtpsServer(serverIdentity = printerIdentity, stallWelcomeMs = 1_500L).use { slowFtps ->
            val client =
                BambuFtpsClient(
                    tlsConnector = TofuTlsSocketConnector(),
                    connectTimeoutMs = 2_000,
                    ioTimeoutMs = 250,
                )
            val config = testConfig(ftpsPort = slowFtps.port, mqttsPort = 1, pin = printerIdentity.info.sha256Fingerprint)
            assertThrowsLan<BambuLanException.TransportIoError> {
                client.uploadFileWithResult(
                    config = config,
                    remoteFileName = "timeout.gcode.3mf",
                    totalBytes = 10L,
                    inputStreamProvider = { ByteArrayInputStream(ByteArray(10)) },
                )
            }
        }

        MockMqttsBroker(identity = printerIdentity, stallAfterPushAll = true).use { silentBroker ->
            val config = testConfig(ftpsPort = 1, mqttsPort = silentBroker.port, pin = printerIdentity.info.sha256Fingerprint)
            assertThrowsLan<BambuLanException.TransportIoError> {
                BambuMqttClient().fetchTelemetrySnapshot(config, timeoutMs = 400L)
            }
        }

        val firstChunksSent = CountDownLatch(2)
        val totalSize = 16 * 1024 * 1024L
        val cancelledServer =
            MockFtpsServer(
                serverIdentity = printerIdentity,
                readDelayPerChunkMs = 20L,
                acceptMultipleConnections = true,
            )
        cancelledServer.use { server ->
            val config = testConfig(ftpsPort = server.port, mqttsPort = 1, pin = printerIdentity.info.sha256Fingerprint)
            var sawCancellation = false
            val job =
                launch(Dispatchers.IO) {
                    try {
                        BambuFtpsClient().uploadFileWithResult(
                            config = config,
                            remoteFileName = "cancel_me.gcode.3mf",
                            totalBytes = totalSize,
                            inputStreamProvider = {
                                object : InputStream() {
                                    private var remaining = totalSize.toInt()

                                    override fun read(): Int = if (remaining-- > 0) 0x5A else -1

                                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                                        if (remaining <= 0) return -1
                                        val count = minOf(len, remaining)
                                        for (i in 0 until count) {
                                            b[off + i] = 0x5A
                                        }
                                        remaining -= count
                                        return count
                                    }
                                }
                            },
                            onProgress = { progress ->
                                if (progress.bytesTransferred > 0L) {
                                    firstChunksSent.countDown()
                                }
                            },
                        )
                    } catch (cancelled: CancellationException) {
                        sawCancellation = true
                        throw cancelled
                    }
                }

            assertTrue("Upload did not begin streaming in time", firstChunksSent.await(3, TimeUnit.SECONDS))
            val cancelStartMs = System.currentTimeMillis()
            job.cancelAndJoin()
            val cancelElapsedMs = System.currentTimeMillis() - cancelStartMs
            assertTrue("Cancellation should propagate as CancellationException", sawCancellation)
            assertTrue("Cancellation took too long (${cancelElapsedMs}ms)", cancelElapsedMs < 2_500L)

            val recoveryBytes = "recovery-ok".toByteArray(StandardCharsets.UTF_8)
            val recoveredPath =
                BambuFtpsClient().uploadFileWithResult(
                    config = config,
                    remoteFileName = "after_cancel.gcode.3mf",
                    totalBytes = recoveryBytes.size.toLong(),
                    inputStreamProvider = { ByteArrayInputStream(recoveryBytes) },
                )
            assertEquals("/cache/after_cancel.gcode.3mf", recoveredPath)
            assertArrayEquals(recoveryBytes, server.uploadedBytes.get())
        }
        assertFalse("Mock FTPS server worker thread must terminate cleanly", cancelledServer.isWorkerAlive())

        // Verify ServerCertificateInfo canonical formatting helper rejects invalid lengths.
        assertThrowsIllegalArgument { ServerCertificateInfo.normalizePin("deadbeef") }
        val closedError =
            assertThrowsLan<BambuLanException.TransportIoError> {
                val closedPort = MockFtpsServer(printerIdentity).use { it.port }
                BambuFtpsClient(connectTimeoutMs = 500, ioTimeoutMs = 500).uploadFileWithResult(
                    config = testConfig(ftpsPort = closedPort, mqttsPort = 1, pin = printerIdentity.info.sha256Fingerprint),
                    remoteFileName = "closed.gcode.3mf",
                    totalBytes = 4L,
                    inputStreamProvider = { ByteArrayInputStream(byteArrayOf(1, 2, 3, 4)) },
                )
            }
        assertNotNull(closedError.cause)
    }

    @Test
    fun ftpsReusesControlTlsSessionAcrossPassiveDataChannelAndKeepsPinning() = runBlocking {
        val payload = "session-reuse-payload".toByteArray(StandardCharsets.UTF_8)
        MockFtpsServer(serverIdentity = printerIdentity, enabledProtocols = arrayOf("TLSv1.2")).use { server ->
            val config = testConfig(ftpsPort = server.port, mqttsPort = 1, pin = printerIdentity.info.sha256Fingerprint)
            val remotePath =
                BambuFtpsClient().uploadFileWithResult(
                    config = config,
                    remoteFileName = "reuse.gcode.3mf",
                    totalBytes = payload.size.toLong(),
                    inputStreamProvider = { ByteArrayInputStream(payload) },
                )
            assertEquals("/cache/reuse.gcode.3mf", remotePath)
            assertArrayEquals(payload, server.uploadedBytes.get())
            val controlId = server.lastControlSessionId.get()
            val dataId = server.lastDataSessionId.get()
            assertNotNull("Expected control TLS session ID", controlId)
            assertNotNull("Expected data TLS session ID", dataId)
            val controlHex = controlId!!.joinToString("") { "%02x".format(it) }
            val dataHex = dataId!!.joinToString("") { "%02x".format(it) }
            assertTrue(
                "Expected passive FTPS data channel to reuse control TLS 1.2 session ID " +
                    "(control=$controlHex@${server.lastControlSessionCreationTime.get()}, " +
                    "data=$dataHex@${server.lastDataSessionCreationTime.get()})",
                controlId.contentEquals(dataId),
            )
            assertEquals(server.lastControlSessionCreationTime.get(), server.lastDataSessionCreationTime.get())
        }
    }

    @Test
    fun ftpsRequireSessionReuseAcceptsBambuClientAndRejectsNonResumingRawClientWith522() = runBlocking {
        val payload = "strict-session-reuse-payload".toByteArray(StandardCharsets.UTF_8)
        MockFtpsServer(
            serverIdentity = printerIdentity,
            enabledProtocols = arrayOf("TLSv1.2"),
            requireSessionReuse = true,
        ).use { server ->
            val config = testConfig(ftpsPort = server.port, mqttsPort = 1, pin = printerIdentity.info.sha256Fingerprint)
            val remotePath =
                BambuFtpsClient().uploadFileWithResult(
                    config = config,
                    remoteFileName = "strict_reuse.gcode.3mf",
                    totalBytes = payload.size.toLong(),
                    inputStreamProvider = { ByteArrayInputStream(payload) },
                )
            assertEquals("/cache/strict_reuse.gcode.3mf", remotePath)
            assertArrayEquals(payload, server.uploadedBytes.get())
            assertFalse("Expected no session reuse rejection for BambuFtpsClient", server.rejectedSessionReuse.get())
            val controlId = server.lastControlSessionId.get()
            val dataId = server.lastDataSessionId.get()
            assertNotNull(controlId)
            assertNotNull(dataId)
            assertTrue(controlId!!.isNotEmpty())
            assertTrue(controlId.contentEquals(dataId))
        }

        MockFtpsServer(
            serverIdentity = printerIdentity,
            enabledProtocols = arrayOf("TLSv1.2"),
            requireSessionReuse = true,
        ).use { server ->
            val trustAll =
                arrayOf<TrustManager>(
                    object : X509TrustManager {
                        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

                        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

                        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                    },
                )
            val controlSslContext = SSLContext.getInstance("TLS").apply { init(null, trustAll, SecureRandom()) }
            val freshDataSslContext = SSLContext.getInstance("TLS").apply { init(null, trustAll, SecureRandom()) }

            val controlSocket =
                (controlSslContext.socketFactory.createSocket("127.0.0.1", server.port) as SSLSocket).apply {
                    enabledProtocols = arrayOf("TLSv1.2")
                    soTimeout = 3_000
                    startHandshake()
                }
            controlSocket.use { control ->
                val reader = BufferedReader(InputStreamReader(control.inputStream, StandardCharsets.US_ASCII))
                val writer = control.outputStream

                fun readFtpReply(): String {
                    val first = reader.readLine() ?: error("Unexpected EOF from MockFtpsServer")
                    if (first.length > 3 && first[3] == '-') {
                        val endPrefix = first.substring(0, 3) + " "
                        while (true) {
                            val next = reader.readLine() ?: error("Unexpected EOF in multiline reply")
                            if (next.startsWith(endPrefix)) {
                                return next
                            }
                        }
                    }
                    return first
                }

                fun sendCmd(cmd: String): String {
                    writer.write("$cmd\r\n".toByteArray(StandardCharsets.US_ASCII))
                    writer.flush()
                    return readFtpReply()
                }

                assertTrue(readFtpReply().startsWith("220"))
                assertTrue(sendCmd("PBSZ 0").startsWith("200"))
                assertTrue(sendCmd("PROT P").startsWith("200"))
                assertTrue(sendCmd("USER bblp").startsWith("331"))
                assertTrue(sendCmd("PASS 12345678").startsWith("230"))
                assertTrue(sendCmd("TYPE I").startsWith("200"))
                val pasvReply = sendCmd("PASV")
                assertTrue("Expected 227 PASV reply, got: $pasvReply", pasvReply.startsWith("227"))
                val dataPort = BambuFtpsClient.parsePasvPort(pasvReply)

                val rawDataSocket = Socket("127.0.0.1", dataPort).apply { soTimeout = 3_000 }
                val storReply = sendCmd("STOR no_reuse.gcode.3mf")
                assertTrue("Expected 150 STOR reply, got: $storReply", storReply.startsWith("150"))

                val nonResumingData =
                    (freshDataSslContext.socketFactory.createSocket(rawDataSocket, "127.0.0.1", dataPort, true) as SSLSocket).apply {
                        enabledProtocols = arrayOf("TLSv1.2")
                        soTimeout = 3_000
                    }
                nonResumingData.use { data ->
                    data.startHandshake()
                    val rejectReply = readFtpReply()
                    assertTrue("Expected 522 rejection, got: $rejectReply", rejectReply.startsWith("522"))
                    assertTrue("Expected server to mark rejectedSessionReuse", server.rejectedSessionReuse.get())
                    assertEquals("Server must not read payload after rejecting TLS session reuse", null, server.uploadedBytes.get())
                    assertTrue(
                        "Expected different session IDs",
                        !server.lastControlSessionId.get()!!.contentEquals(server.lastDataSessionId.get()),
                    )
                }
            }
        }
    }

    @Test
    fun mqttsSendsPingReqEvenUnderContinuousTelemetryFasterThanPingInterval() = runBlocking {
        val fastReport = """{"print":{"gcode_state":"RUNNING","mc_percent":50,"layer_num":10}}"""
        val reports = List(12) { fastReport }
        MockMqttsBroker(
            identity = printerIdentity,
            reportPayloadsOnPushAll = reports,
            reportQos = 0,
            respondToPing = true,
        ).use { broker ->
            val config = testConfig(ftpsPort = 1, mqttsPort = broker.port, pin = printerIdentity.info.sha256Fingerprint)
            val mqttClient =
                BambuMqttClient(
                    ioTimeoutMs = 1_500,
                    pingIntervalMs = 80L,
                )
            var collected = 0
            val job =
                launch(Dispatchers.IO) {
                    mqttClient.observeTelemetry(config).collect {
                        collected += 1
                        delay(25L) // Continuously drain packets faster than 80ms pingIntervalMs
                    }
                }
            val deadline = System.currentTimeMillis() + 2_000L
            while ((collected < 6 || broker.pingReqCount.get() == 0) && System.currentTimeMillis() < deadline) {
                delay(20L)
            }
            job.cancelAndJoin()
            assertTrue("Expected continuous telemetry frames, got $collected", collected >= 6)
            assertTrue("Expected PINGREQ even during continuous telemetry", broker.pingReqCount.get() >= 1)
        }
    }

    private fun testConfig(
        ftpsPort: Int,
        mqttsPort: Int,
        pin: String?,
        accessCode: String = "12345678",
        mode: PrinterConnectionMode = PrinterConnectionMode.CLOUD_SAFE,
    ): BambuPrinterConfig = BambuPrinterConfig(
        host = "127.0.0.1",
        serialNumber = "01P00A000000001",
        accessCode = accessCode,
        approvedCertSha256Pin = pin,
        connectionMode = mode,
        ftpsPort = ftpsPort,
        mqttsPort = mqttsPort,
        uploadDirectory = "/cache",
    )

    private suspend inline fun <reified T : Throwable> assertThrowsLan(block: suspend () -> Unit): T {
        try {
            block()
        } catch (expected: Throwable) {
            if (expected is T) {
                return expected
            }
            throw AssertionError("Expected ${T::class.java.simpleName}, got ${expected::class.java.name}: ${expected.message}", expected)
        }
        fail("Expected ${T::class.java.simpleName} to be thrown, but block completed normally.")
        throw AssertionError("Unreachable")
    }

    private fun assertThrowsIllegalArgument(block: () -> Unit) {
        try {
            block()
        } catch (expected: IllegalArgumentException) {
            assertNotNull(expected.message)
            return
        } catch (ioError: IOException) {
            throw AssertionError("Expected IllegalArgumentException, got IOException: ${ioError.message}", ioError)
        }
        fail("Expected IllegalArgumentException to be thrown.")
    }
}
