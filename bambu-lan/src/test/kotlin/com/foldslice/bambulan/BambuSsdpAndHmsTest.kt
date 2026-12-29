package com.foldslice.bambulan

import com.foldslice.bambulan.hms.BambuHmsDecoder
import com.foldslice.bambulan.model.BambuLanException
import com.foldslice.bambulan.model.BambuPrinterConfig
import com.foldslice.bambulan.model.BambuPrinterTelemetry
import com.foldslice.bambulan.model.HmsSeverity
import com.foldslice.bambulan.model.PrintControlCommand
import com.foldslice.bambulan.model.PrinterConnectionMode
import com.foldslice.bambulan.mqtt.BambuMqttClient
import com.foldslice.bambulan.ssdp.BambuSsdpDiscoverer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class BambuSsdpAndHmsTest {
    private val printerIdentity = TestTlsCertificates.generatePrinterIdentity("BambuLab-H2C-Controls")

    @Test
    fun ssdpDiscovererParsesLoopbackResponsesSanitizesHeadersAndDeduplicates() = runBlocking {
        val stopResponder = AtomicBoolean(false)
        val receivedSearchPayload = AtomicReference<String?>(null)
        val responder = DatagramSocket(0, InetAddress.getLoopbackAddress()).apply { soTimeout = 100 }
        val responderThread =
            Thread {
                val buf = ByteArray(4_096)
                while (!stopResponder.get()) {
                    val pkt = DatagramPacket(buf, buf.size)
                    val gotPacket =
                        try {
                            responder.receive(pkt)
                            true
                        } catch (_: SocketTimeoutException) {
                            false
                        } catch (_: java.net.SocketException) {
                            stopResponder.set(true)
                            false
                        }
                    if (!gotPacket) {
                        continue
                    }
                    receivedSearchPayload.set(String(pkt.data, pkt.offset, pkt.length, StandardCharsets.UTF_8))
                    val replies =
                        listOf(
                            // Valid 200 OK with uuid:: wrapper and control chars in display name
                            "HTTP/1.1 200 OK\r\n" +
                                "ST: urn:bambulab-com:device:3dprinter:1\r\n" +
                                "USN: uuid:01P00A111111111::urn:bambulab-com:device:3dprinter:1\r\n" +
                                "Location: http://192.168.1.42:80/desc.xml\r\n" +
                                "DevName.bambu.com: Studio\u0007\u001b H2C\r\n" +
                                "DevModel.bambu.com: O1C\r\n\r\n",
                            // Duplicate serial via NOTIFY should be deduplicated
                            "NOTIFY * HTTP/1.1\r\n" +
                                "NT: urn:bambulab-com:device:3dprinter:1\r\n" +
                                "USN: 01P00A111111111\r\n" +
                                "Location: 192.168.1.42\r\n" +
                                "DevName.bambu.com: Duplicate H2C\r\n" +
                                "DevModel.bambu.com: O1C\r\n\r\n",
                            // Non-Bambu SSDP device should be ignored
                            "HTTP/1.1 200 OK\r\n" +
                                "ST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n" +
                                "USN: uuid:roku-123\r\n" +
                                "Location: http://192.168.1.99:8060/\r\n\r\n",
                            // Second unique Bambu printer with bare USN and no model
                            "NOTIFY * HTTP/1.1\r\n" +
                                "NT: urn:bambulab-com:device:3dprinter:1\r\n" +
                                "USN: 03919A222222222\u0000\r\n" +
                                "Location: 192.168.1.77\r\n" +
                                "DevName.bambu.com: Shop A1\r\n\r\n",
                            // Echoed M-SEARCH should be ignored
                            "M-SEARCH * HTTP/1.1\r\n" +
                                "ST: urn:bambulab-com:device:3dprinter:1\r\n" +
                                "USN: 01P00A999999999\r\n\r\n",
                        )
                    for (reply in replies) {
                        val bytes = reply.toByteArray(StandardCharsets.UTF_8)
                        responder.send(DatagramPacket(bytes, bytes.size, pkt.address, pkt.port))
                    }
                    stopResponder.set(true)
                }
            }.apply {
                isDaemon = true
                start()
            }

        try {
            val discoverer =
                BambuSsdpDiscoverer(
                    discoveryPorts = listOf(responder.localPort),
                    multicastAddress = "127.0.0.1",
                    receiveSliceMs = 60,
                )
            val discovered = discoverer.discover(timeoutMs = 350L)

            val searchText = receivedSearchPayload.get()
            assertNotNull("Expected SSDP M-SEARCH datagram", searchText)
            assertTrue(searchText!!.startsWith("M-SEARCH * HTTP/1.1\r\n"))
            assertTrue(searchText.contains("ST: ${BambuSsdpDiscoverer.BAMBU_SEARCH_TARGET}"))

            assertEquals(2, discovered.size)
            val first = discovered[0]
            assertEquals("127.0.0.1", first.host)
            assertEquals("01P00A111111111", first.serialNumber)
            assertEquals("Studio H2C", first.displayName)
            assertEquals("O1C", first.modelId)
            assertEquals("http://192.168.1.42:80/desc.xml", first.rawLocation)

            val second = discovered[1]
            assertEquals("127.0.0.1", second.host)
            assertEquals("03919A222222222", second.serialNumber)
            assertEquals("Shop A1", second.displayName)
            assertNull(second.modelId)
            assertEquals("192.168.1.77", second.rawLocation)
        } finally {
            stopResponder.set(true)
            responder.close()
            responderThread.join(2_000)
        }

        // Verify Location host fallback when senderHost is blank or unspecified, plus CR/LF stripping
        val fallbackUri =
            BambuSsdpDiscoverer.parseSsdpDatagram(
                rawPayload =
                "HTTP/1.1 200 OK\r\n" +
                    "ST: urn:bambulab-com:device:3dprinter:1\r\n" +
                    "USN: 01S00C\u0000\t1234\r\n" +
                    "Location: http://192.168.10.55:8080/description.xml\r\n" +
                    "DevName.bambu.com: Lab\r\n" +
                    "Injected: evil\r\n" +
                    "DevModel.bambu.com: X1C\r\n\r\n",
                senderHost = "0.0.0.0",
            )
        assertNotNull(fallbackUri)
        assertEquals("192.168.10.55", fallbackUri!!.host)
        assertEquals("01S00C1234", fallbackUri.serialNumber)
        assertEquals("Lab", fallbackUri.displayName)
        assertEquals("X1C", fallbackUri.modelId)

        val bareLocationFallback =
            BambuSsdpDiscoverer.parseSsdpDatagram(
                rawPayload =
                "NOTIFY * HTTP/1.1\r\n" +
                    "NT: urn:bambulab-com:device:3dprinter:1\r\n" +
                    "USN: 01S00C5678\r\n" +
                    "Location: 10.0.0.21\r\n\r\n",
                senderHost = "",
            )
        assertNotNull(bareLocationFallback)
        assertEquals("10.0.0.21", bareLocationFallback!!.host)
        assertEquals("01S00C5678", bareLocationFallback.displayName)
    }

    @Test
    fun ssdpDiscovererSupportsCleanCancellation() = runBlocking {
        val silentResponder = DatagramSocket(0, InetAddress.getLoopbackAddress())
        try {
            val discoverer =
                BambuSsdpDiscoverer(
                    discoveryPorts = listOf(silentResponder.localPort),
                    multicastAddress = "127.0.0.1",
                    receiveSliceMs = 500,
                )
            val job =
                launch(Dispatchers.IO) {
                    discoverer.observeDiscovery(timeoutMs = 10_000L).collect { }
                }
            delay(80L)
            val cancelStart = System.currentTimeMillis()
            job.cancelAndJoin()
            val elapsedMs = System.currentTimeMillis() - cancelStart
            assertTrue("SSDP cancellation took too long (${elapsedMs}ms)", elapsedMs < 2_000L)
        } finally {
            silentResponder.close()
        }
    }

    @Test
    fun hmsDecoderFormatsHexSeveritiesPrefixesAndUnknownFallback() {
        val motion = BambuHmsDecoder.decode(attr = 0x03000D00L, code = 0x00010003L)
        assertEquals("0300-0D00", motion.attrHex)
        assertEquals("0001-0003", motion.codeHex)
        assertEquals(HmsSeverity.WARNING, motion.severity)
        assertTrue(motion.title.contains("Bed leveling", ignoreCase = true))

        val system = BambuHmsDecoder.decode(attr = 0x05000200L, code = 0x00010004L)
        assertEquals("0500-0200", system.attrHex)
        assertEquals("0001-0004", system.codeHex)
        assertEquals(HmsSeverity.INFO, system.severity)
        assertTrue(system.title.contains("thermal", ignoreCase = true))

        val ams = BambuHmsDecoder.decode(attr = 0x07000100L, code = 0x00010002L)
        assertEquals(HmsSeverity.SERIOUS, ams.severity)
        assertTrue(ams.title.contains("AMS", ignoreCase = true))

        val filamentSwitch = BambuHmsDecoder.decode(attr = 0x07012000L, code = 0x00010001L)
        assertEquals(HmsSeverity.FATAL, filamentSwitch.severity)
        assertTrue(filamentSwitch.title.contains("Filament Track Switch", ignoreCase = true))

        val lidar = BambuHmsDecoder.decode(attr = 0x0C000300L, code = 0x00010003L)
        assertEquals(HmsSeverity.WARNING, lidar.severity)
        assertTrue(lidar.title.contains("LiDAR", ignoreCase = true))

        val toolhead = BambuHmsDecoder.decode(attr = 0x12000100L, code = 0x00010002L)
        assertEquals(HmsSeverity.SERIOUS, toolhead.severity)
        assertTrue(toolhead.title.contains("Hotend", ignoreCase = true))

        val unknown = BambuHmsDecoder.decode(attr = 0xDEADBEEFL, code = 0x00020001L)
        assertEquals("DEAD-BEEF", unknown.attrHex)
        assertEquals("0002-0001", unknown.codeHex)
        assertEquals(HmsSeverity.FATAL, unknown.severity)
        assertTrue(unknown.title.contains("DEAD-BEEF"))
        assertTrue(unknown.title.contains("0002-0001"))
        assertTrue(unknown.actionHint.contains("DEAD-BEEF"))
        assertTrue(unknown.actionHint.contains("0002-0001"))
    }

    @Test
    fun mqttTelemetryParsesHmsNumericAndHexArraysAndChamberLightState() {
        val client = BambuMqttClient()
        val initial = BambuPrinterTelemetry.empty(updatedAtEpochMs = 100L)
        assertTrue(initial.hmsAlerts.isEmpty())
        assertNull(initial.chamberLightOn)

        val reportWithAlertsAndLightOn =
            """
                {
                  "print": {
                    "gcode_state": "RUNNING",
                    "hms": [
                      {"attr": 117506048, "code": 65537},
                      {"attr": "0x0C000300", "code": "0001-0003"},
                      {"attr": "not-hex", "code": 65539},
                      {"attr": "-1", "code": 65539}
                    ],
                    "lights_report": [
                      {"node": "work_light", "mode": "off"},
                      {"node": "chamber_light", "mode": "on"}
                    ]
                  }
                }
            """.trimIndent()
        val first = client.parseTelemetryUpdate(reportWithAlertsAndLightOn, initial, 200L)
        assertNotNull(first)
        assertEquals(true, first!!.chamberLightOn)
        assertEquals(2, first.hmsAlerts.size)
        assertEquals("0701-0000", first.hmsAlerts[0].attrHex)
        assertEquals(HmsSeverity.FATAL, first.hmsAlerts[0].severity)
        assertEquals("0C00-0300", first.hmsAlerts[1].attrHex)
        assertEquals("0001-0003", first.hmsAlerts[1].codeHex)
        assertEquals(HmsSeverity.WARNING, first.hmsAlerts[1].severity)

        // Partial delta omits hms and lights_report -> preserves previous values
        val partial = client.parseTelemetryUpdate("""{"print":{"mc_percent":55}}""", first, 300L)
        assertNotNull(partial)
        assertEquals(2, partial!!.hmsAlerts.size)
        assertEquals(true, partial.chamberLightOn)

        // Explicit empty hms clears alerts; chamber_light off updates to false
        val cleared =
            client.parseTelemetryUpdate(
                """{"print":{"hms":[],"lights_report":[{"node":"chamber_light","mode":"off"}]}}""",
                partial,
                400L,
            )
        assertNotNull(cleared)
        assertTrue(cleared!!.hmsAlerts.isEmpty())
        assertEquals(false, cleared.chamberLightOn)
        assertFalse(cleared.chamberLightOn!!)
    }

    @Test
    fun cloudSafeRejectsControlsAndLanDeveloperPublishesPauseResumeStopAndChamberLight() = runBlocking {
        val service = BambuLanService()
        MockMqttsBroker(identity = printerIdentity, acceptMultipleConnections = true).use { broker ->
            val cloudSafeConfig =
                testConfig(
                    mqttsPort = broker.port,
                    pin = printerIdentity.info.sha256Fingerprint,
                    mode = PrinterConnectionMode.CLOUD_SAFE,
                )
            for (cmd in PrintControlCommand.entries) {
                assertThrowsLan<BambuLanException.CloudSafeModeBlocksControl> {
                    service.sendPrintControl(cloudSafeConfig, cmd)
                }
                assertThrowsLan<BambuLanException.CloudSafeModeBlocksControl> {
                    BambuMqttClient().publishPrintControl(cloudSafeConfig, cmd)
                }
            }
            assertThrowsLan<BambuLanException.CloudSafeModeBlocksControl> {
                service.setChamberLight(cloudSafeConfig, true)
            }
            assertThrowsLan<BambuLanException.CloudSafeModeBlocksControl> {
                BambuMqttClient().publishChamberLight(cloudSafeConfig, false)
            }
            assertTrue("CLOUD_SAFE must never connect to MQTT for controls", broker.receivedPackets.isEmpty())

            val lanDevConfig =
                testConfig(
                    mqttsPort = broker.port,
                    pin = printerIdentity.info.sha256Fingerprint,
                    mode = PrinterConnectionMode.LAN_DEVELOPER,
                )
            service.sendPrintControl(lanDevConfig, PrintControlCommand.PAUSE)
            service.sendPrintControl(lanDevConfig, PrintControlCommand.RESUME)
            service.sendPrintControl(lanDevConfig, PrintControlCommand.STOP)
            service.setChamberLight(lanDevConfig, true)
            service.setChamberLight(lanDevConfig, false)

            assertEquals(5, broker.publishedMessages.size)
            val expectedTopic = "device/01P00A000000001/request"
            assertTrue(broker.publishedMessages.all { (topic, _) -> topic == expectedTopic })

            val pauseObj = Json.parseToJsonElement(broker.publishedMessages[0].second).jsonObject["print"]!!.jsonObject
            assertEquals("pause", pauseObj["command"]!!.jsonPrimitive.content)
            assertNotNull(pauseObj["sequence_id"]!!.jsonPrimitive.content)

            val resumeObj = Json.parseToJsonElement(broker.publishedMessages[1].second).jsonObject["print"]!!.jsonObject
            assertEquals("resume", resumeObj["command"]!!.jsonPrimitive.content)

            val stopObj = Json.parseToJsonElement(broker.publishedMessages[2].second).jsonObject["print"]!!.jsonObject
            assertEquals("stop", stopObj["command"]!!.jsonPrimitive.content)

            val lightOnObj = Json.parseToJsonElement(broker.publishedMessages[3].second).jsonObject["system"]!!.jsonObject
            assertEquals("ledctrl", lightOnObj["command"]!!.jsonPrimitive.content)
            assertEquals("chamber_light", lightOnObj["led_node"]!!.jsonPrimitive.content)
            assertEquals("on", lightOnObj["led_mode"]!!.jsonPrimitive.content)
            assertEquals(500, lightOnObj["led_on_time"]!!.jsonPrimitive.int)
            assertEquals(500, lightOnObj["led_off_time"]!!.jsonPrimitive.int)
            assertEquals(0, lightOnObj["loop_times"]!!.jsonPrimitive.int)
            assertEquals(0, lightOnObj["interval_time"]!!.jsonPrimitive.int)

            val lightOffObj = Json.parseToJsonElement(broker.publishedMessages[4].second).jsonObject["system"]!!.jsonObject
            assertEquals("ledctrl", lightOffObj["command"]!!.jsonPrimitive.content)
            assertEquals("chamber_light", lightOffObj["led_node"]!!.jsonPrimitive.content)
            assertEquals("off", lightOffObj["led_mode"]!!.jsonPrimitive.content)
        }
    }

    private fun testConfig(mqttsPort: Int, pin: String?, mode: PrinterConnectionMode): BambuPrinterConfig = BambuPrinterConfig(
        host = "127.0.0.1",
        serialNumber = "01P00A000000001",
        accessCode = "12345678",
        approvedCertSha256Pin = pin,
        connectionMode = mode,
        ftpsPort = 1,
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
}
