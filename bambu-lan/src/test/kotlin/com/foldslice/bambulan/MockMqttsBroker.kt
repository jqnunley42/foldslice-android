package com.foldslice.bambulan

import com.foldslice.bambulan.mqtt.MqttCodec
import com.foldslice.bambulan.mqtt.MqttPacket
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.IOException
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

/**
 * Local loopback MQTTS 3.1.1 broker backed by [MqttCodec] for deterministic TLS transport tests.
 */
internal class MockMqttsBroker(
    private val identity: TestTlsCertificates.GeneratedTlsIdentity,
    private val expectedPassword: String = "12345678",
    private val authFailureReturnCode: Int = MqttCodec.CONNACK_BAD_USERNAME_OR_PASSWORD,
    private val reportPayloadsOnPushAll: List<String> = emptyList(),
    private val reportQos: Int = 0,
    private val respondToPing: Boolean = true,
    private val stallAfterPushAll: Boolean = false,
    private val acceptMultipleConnections: Boolean = false,
) : Closeable {
    private val serverSocket: SSLServerSocket = identity.openLoopbackServerSocket()
    private val stopped = AtomicBoolean(false)
    private val workerThread: Thread

    val port: Int get() = serverSocket.localPort
    val receivedPackets: CopyOnWriteArrayList<MqttPacket> = CopyOnWriteArrayList()
    val publishedMessages: CopyOnWriteArrayList<Pair<String, String>> = CopyOnWriteArrayList()
    val receivedConnect: AtomicReference<MqttPacket.Connect?> = AtomicReference(null)
    val pingReqCount: AtomicInteger = AtomicInteger(0)
    val pubAckCount: AtomicInteger = AtomicInteger(0)
    val disconnectReceived: AtomicBoolean = AtomicBoolean(false)
    val lastClientError: AtomicReference<Throwable?> = AtomicReference(null)

    init {
        workerThread =
            Thread(::runBroker, "mock-mqtts-broker-$port").apply {
                isDaemon = true
                start()
            }
    }

    private fun runBroker() {
        try {
            do {
                val client =
                    try {
                        serverSocket.accept() as SSLSocket
                    } catch (socketError: SocketException) {
                        if (stopped.get()) {
                            return
                        }
                        lastClientError.set(socketError)
                        return
                    }
                handleClient(client)
            } while (acceptMultipleConnections && !stopped.get())
        } catch (unexpected: IOException) {
            lastClientError.set(unexpected)
        } finally {
            closeServerSocket()
        }
    }

    private class BrokerSessionState(
        val output: java.io.OutputStream,
    ) {
        var subscribedReportTopic: String? = null
        var nextServerPacketId: Int = 100
        var active: Boolean = true
    }

    private fun handleClient(client: SSLSocket) {
        try {
            client.use { socket -> serveSession(socket) }
        } catch (ioError: IOException) {
            lastClientError.set(ioError)
        }
    }

    private fun serveSession(socket: SSLSocket) {
        socket.soTimeout = 5_000
        socket.startHandshake()
        val input = BufferedInputStream(socket.inputStream)
        val state = BrokerSessionState(socket.outputStream)
        while (state.active && !stopped.get()) {
            val packet = MqttCodec.readPacket(input) ?: break
            receivedPackets.add(packet)
            handlePacket(state, packet)
        }
    }

    private fun handlePacket(
        state: BrokerSessionState,
        packet: MqttPacket,
    ) {
        when (packet) {
            is MqttPacket.Connect -> handleConnect(state, packet)
            is MqttPacket.Subscribe -> {
                state.subscribedReportTopic = packet.topicFilter
                MqttCodec.writePacket(
                    state.output,
                    MqttPacket.SubAck(packetId = packet.packetId, returnCodes = listOf(reportQos)),
                )
            }
            is MqttPacket.Publish -> handlePublish(state, packet)
            is MqttPacket.PubAck -> pubAckCount.incrementAndGet()
            MqttPacket.PingReq -> {
                pingReqCount.incrementAndGet()
                if (respondToPing) {
                    MqttCodec.writePacket(state.output, MqttPacket.PingResp)
                }
            }
            MqttPacket.Disconnect -> {
                disconnectReceived.set(true)
                state.active = false
            }
            else -> {
                // Ignore unexpected packet types inside mock broker.
            }
        }
    }

    private fun handleConnect(
        state: BrokerSessionState,
        packet: MqttPacket.Connect,
    ) {
        receivedConnect.set(packet)
        if (packet.username == "bblp" && packet.password == expectedPassword) {
            MqttCodec.writePacket(
                state.output,
                MqttPacket.ConnAck(sessionPresent = false, returnCode = MqttCodec.CONNACK_ACCEPTED),
            )
        } else {
            MqttCodec.writePacket(
                state.output,
                MqttPacket.ConnAck(sessionPresent = false, returnCode = authFailureReturnCode),
            )
            state.active = false
        }
    }

    private fun handlePublish(
        state: BrokerSessionState,
        packet: MqttPacket.Publish,
    ) {
        val payloadText = String(packet.payload, StandardCharsets.UTF_8)
        publishedMessages.add(packet.topic to payloadText)
        if (packet.qos == 1 && packet.packetId != null) {
            MqttCodec.writePacket(state.output, MqttPacket.PubAck(packet.packetId))
        }
        val reportTopic = state.subscribedReportTopic ?: return
        if (payloadText.contains("\"pushall\"") && !stallAfterPushAll) {
            for (reportJson in reportPayloadsOnPushAll) {
                val packetId = if (reportQos > 0) state.nextServerPacketId++ else null
                MqttCodec.writePacket(
                    state.output,
                    MqttPacket.Publish(
                        topic = reportTopic,
                        payload = reportJson.toByteArray(StandardCharsets.UTF_8),
                        qos = reportQos,
                        packetId = packetId,
                    ),
                )
            }
        }
    }

    private fun closeServerSocket() {
        try {
            serverSocket.close()
        } catch (closeError: IOException) {
            lastClientError.compareAndSet(null, closeError)
        }
    }

    override fun close() {
        stopped.set(true)
        closeServerSocket()
        workerThread.join(3_000)
    }

    fun isWorkerAlive(): Boolean = workerThread.isAlive
}
