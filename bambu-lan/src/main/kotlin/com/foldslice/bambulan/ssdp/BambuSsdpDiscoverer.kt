package com.foldslice.bambulan.ssdp

import com.foldslice.bambulan.BambuLanProtocolConstants
import com.foldslice.bambulan.model.DiscoveredBambuPrinter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.isActive
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URISyntaxException
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext

/**
 * Discovers Bambu Lab printers on the local network using SSDP `M-SEARCH` and `NOTIFY` datagrams
 * on [BambuLanProtocolConstants.SSDP_PRIMARY_PORT] (`2021`) and
 * [BambuLanProtocolConstants.SSDP_FALLBACK_PORT] (`1990`).
 *
 * Accepts an injectable [datagramSocketFactory], [discoveryPorts], and [multicastAddress] so unit
 * tests execute deterministically over loopback UDP without touching external networks.
 */
class BambuSsdpDiscoverer(
    private val datagramSocketFactory: (Int) -> DatagramSocket = ::createDefaultDatagramSocket,
    private val discoveryPorts: List<Int> =
        listOf(
            BambuLanProtocolConstants.SSDP_PRIMARY_PORT,
            BambuLanProtocolConstants.SSDP_FALLBACK_PORT,
        ),
    private val multicastAddress: String = DEFAULT_MULTICAST_ADDRESS,
    private val receiveSliceMs: Int = DEFAULT_RECEIVE_SLICE_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    init {
        require(discoveryPorts.isNotEmpty()) { "discoveryPorts must not be empty." }
        require(discoveryPorts.all { port -> port in MIN_UDP_PORT..MAX_UDP_PORT }) {
            "All discoveryPorts must be in $MIN_UDP_PORT..$MAX_UDP_PORT, got $discoveryPorts."
        }
        require(multicastAddress.isNotBlank()) { "multicastAddress must not be blank." }
        require(receiveSliceMs > 0) { "receiveSliceMs must be positive, got $receiveSliceMs." }
    }

    /**
     * Sends SSDP `M-SEARCH` probes and collects unique discovered printers until [timeoutMs] elapses.
     */
    suspend fun discover(timeoutMs: Long = DEFAULT_DISCOVERY_TIMEOUT_MS): List<DiscoveredBambuPrinter> =
        observeDiscovery(timeoutMs).toList()

    /**
     * Streams unique [DiscoveredBambuPrinter] records as SSDP `200 OK` or `NOTIFY` packets arrive
     * within [timeoutMs], deduplicated by `serialNumber`.
     */
    fun observeDiscovery(timeoutMs: Long = DEFAULT_DISCOVERY_TIMEOUT_MS): Flow<DiscoveredBambuPrinter> {
        require(timeoutMs > 0L) { "timeoutMs must be positive, got $timeoutMs." }
        return flow {
            val targetAddress = InetAddress.getByName(multicastAddress)
            val deadlineMs = clockMs() + timeoutMs
            val seenSerials = LinkedHashSet<String>()
            val openedSockets = ArrayList<DatagramSocket>(discoveryPorts.size + 1)
            val cancelledFlag = AtomicBoolean(false)
            val coroutineContext = currentCoroutineContext()
            val cancelHandle =
                coroutineContext[kotlinx.coroutines.Job]?.invokeOnCompletion { cause ->
                    if (cause != null) {
                        cancelledFlag.set(true)
                        closeAllQuietly(openedSockets)
                    }
                }
            try {
                val searchSocket = datagramSocketFactory(0)
                if (!registerSocket(openedSockets, cancelledFlag, searchSocket)) {
                    throw CancellationException("SSDP discovery cancelled.")
                }
                sendMSearchProbes(searchSocket, targetAddress)

                if (targetAddress.isMulticastAddress) {
                    openMulticastNotifyListeners(targetAddress, openedSockets, cancelledFlag)
                }

                val receiveBuffer = ByteArray(MAX_DATAGRAM_BYTES)
                var remainingMs = deadlineMs - clockMs()
                while (coroutineContext.isActive && !cancelledFlag.get() && remainingMs > 0L) {
                    val socketSnapshot = snapshotSockets(openedSockets)
                    if (socketSnapshot.isEmpty()) {
                        break
                    }
                    val perSocketTimeoutMs = computeSliceTimeoutMs(remainingMs, socketSnapshot.size)
                    pollSocketsOnce(
                        sockets = socketSnapshot,
                        receiveBuffer = receiveBuffer,
                        perSocketTimeoutMs = perSocketTimeoutMs,
                        coroutineContext = coroutineContext,
                        cancelledFlag = cancelledFlag,
                        seenSerials = seenSerials,
                        onDiscovered = { printer -> emit(printer) },
                    )
                    remainingMs = deadlineMs - clockMs()
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (socketError: SocketException) {
                if (cancelledFlag.get() || !coroutineContext.isActive) {
                    throw CancellationException("SSDP discovery cancelled.", socketError)
                }
                throw socketError
            } finally {
                cancelHandle?.dispose()
                closeAllQuietly(openedSockets)
            }
        }.flowOn(Dispatchers.IO)
    }

    private fun sendMSearchProbes(socket: DatagramSocket, targetAddress: InetAddress) {
        for (port in discoveryPorts) {
            val payload = buildMSearchPayload(multicastAddress, port).toByteArray(StandardCharsets.UTF_8)
            val packet = DatagramPacket(payload, payload.size, targetAddress, port)
            socket.send(packet)
        }
    }

    private fun openMulticastNotifyListeners(
        targetAddress: InetAddress,
        openedSockets: MutableList<DatagramSocket>,
        cancelledFlag: AtomicBoolean,
    ) {
        for (port in discoveryPorts.distinct()) {
            if (cancelledFlag.get()) {
                return
            }
            val listener =
                try {
                    datagramSocketFactory(port)
                } catch (_: IOException) {
                    continue
                }
            try {
                if (listener is MulticastSocket) {
                    listener.joinGroup(InetSocketAddress(targetAddress, port), null)
                }
                if (!registerSocket(openedSockets, cancelledFlag, listener)) {
                    return
                }
            } catch (_: IOException) {
                closeSocketQuietly(listener)
            }
        }
    }

    private suspend fun pollSocketsOnce(
        sockets: List<DatagramSocket>,
        receiveBuffer: ByteArray,
        perSocketTimeoutMs: Int,
        coroutineContext: CoroutineContext,
        cancelledFlag: AtomicBoolean,
        seenSerials: MutableSet<String>,
        onDiscovered: suspend (DiscoveredBambuPrinter) -> Unit,
    ) {
        for (socket in sockets) {
            coroutineContext.ensureActive()
            if (cancelledFlag.get()) {
                return
            }
            val printer =
                receivePrinterFromSocket(
                    socket = socket,
                    receiveBuffer = receiveBuffer,
                    perSocketTimeoutMs = perSocketTimeoutMs,
                    coroutineContext = coroutineContext,
                    cancelledFlag = cancelledFlag,
                )
            if (printer != null && seenSerials.add(printer.serialNumber)) {
                onDiscovered(printer)
            }
        }
    }

    private fun receivePrinterFromSocket(
        socket: DatagramSocket,
        receiveBuffer: ByteArray,
        perSocketTimeoutMs: Int,
        coroutineContext: CoroutineContext,
        cancelledFlag: AtomicBoolean,
    ): DiscoveredBambuPrinter? {
        socket.soTimeout = perSocketTimeoutMs
        val packet = DatagramPacket(receiveBuffer, receiveBuffer.size)
        val received =
            try {
                socket.receive(packet)
                true
            } catch (_: SocketTimeoutException) {
                false
            } catch (socketError: SocketException) {
                if (cancelledFlag.get() || !coroutineContext.isActive) {
                    throw CancellationException("SSDP discovery cancelled.", socketError)
                }
                throw socketError
            }
        if (!received) {
            return null
        }
        val rawText = String(packet.data, packet.offset, packet.length, StandardCharsets.UTF_8)
        val senderHost = packet.address?.hostAddress.orEmpty()
        return parseSsdpDatagram(rawText, senderHost)
    }

    private fun computeSliceTimeoutMs(remainingMs: Long, socketCount: Int): Int {
        val dividedSlice = (receiveSliceMs / socketCount.coerceAtLeast(1)).coerceAtLeast(MIN_SLICE_MS).toLong()
        return minOf(remainingMs, dividedSlice).coerceAtLeast(1L).toInt()
    }

    companion object {
        const val DEFAULT_MULTICAST_ADDRESS: String = "239.255.255.250"
        const val DEFAULT_DISCOVERY_TIMEOUT_MS: Long = 3_000L
        const val DEFAULT_RECEIVE_SLICE_MS: Int = 100
        const val BAMBU_SEARCH_TARGET: String = "urn:bambulab-com:device:3dprinter:1"

        private const val MIN_UDP_PORT = 1
        private const val MAX_UDP_PORT = 65_535
        private const val MIN_SLICE_MS = 25
        private const val MAX_DATAGRAM_BYTES = 8_192
        private const val MX_SECONDS = 2
        private const val UUID_PREFIX = "uuid:"

        private val HEADER_LINE_SPLIT_REGEX = Regex("""\r\n|\r|\n""")
        private val RESPONSE_OK_REGEX = Regex("""^HTTP/1\.[01]\s+200(?:\s+.*)?$""", RegexOption.IGNORE_CASE)

        internal fun buildMSearchPayload(host: String, port: Int): String = buildString {
            append("M-SEARCH * HTTP/1.1\r\n")
            append("HOST: ")
            append(host)
            append(':')
            append(port)
            append("\r\n")
            append("MAN: \"ssdp:discover\"\r\n")
            append("MX: ")
            append(MX_SECONDS)
            append("\r\n")
            append("ST: ")
            append(BAMBU_SEARCH_TARGET)
            append("\r\n\r\n")
        }

        /**
         * Parses an SSDP `NOTIFY` or `HTTP/1.x 200 OK` datagram into a sanitized
         * [DiscoveredBambuPrinter], returning `null` for non-Bambu packets or incomplete payloads.
         */
        internal fun parseSsdpDatagram(rawPayload: String, senderHost: String): DiscoveredBambuPrinter? {
            val lines = rawPayload.split(HEADER_LINE_SPLIT_REGEX)
            val startLine = lines.firstOrNull { it.isNotBlank() }?.trim() ?: return null
            val isNotify = startLine.startsWith("NOTIFY ", ignoreCase = true)
            val isOkResponse = RESPONSE_OK_REGEX.matches(startLine)
            if (!isNotify && !isOkResponse) {
                return null
            }

            val headers = parseHeaders(lines)
            if (!isBambuDeviceAnnouncement(headers)) {
                return null
            }

            val serialNumber = extractSerialFromUsn(headers["usn"].orEmpty())
            if (serialNumber.isEmpty()) {
                return null
            }

            val rawLocation = sanitizeHeaderValue(headers["location"].orEmpty()).ifEmpty { null }
            val resolvedHost = resolveHost(senderHost, rawLocation) ?: return null
            val displayName = sanitizeHeaderValue(headers["devname.bambu.com"].orEmpty()).ifEmpty { serialNumber }
            val modelId = sanitizeHeaderValue(headers["devmodel.bambu.com"].orEmpty()).ifEmpty { null }

            return DiscoveredBambuPrinter(
                host = resolvedHost,
                serialNumber = serialNumber,
                displayName = displayName,
                modelId = modelId,
                rawLocation = rawLocation,
            )
        }

        internal fun sanitizeHeaderValue(raw: String): String = buildString(raw.length) {
            for (ch in raw) {
                if (!isForbiddenHeaderChar(ch)) {
                    append(ch)
                }
            }
        }.trim()

        private fun isForbiddenHeaderChar(ch: Char): Boolean = when (ch) {
            '\r', '\n', '\u0000' -> true
            else -> ch.isISOControl()
        }

        private fun parseHeaders(lines: List<String>): Map<String, String> {
            val headers = LinkedHashMap<String, String>()
            val headerLines =
                lines
                    .dropWhile { it.isBlank() }
                    .drop(1)
                    .takeWhile { it.isNotBlank() }
            for (line in headerLines) {
                val colonIdx = line.indexOf(':')
                if (colonIdx > 0) {
                    val name = line.substring(0, colonIdx).trim().lowercase(Locale.ROOT)
                    val value = line.substring(colonIdx + 1)
                    headers[name] = value
                }
            }
            return headers
        }

        private fun isBambuDeviceAnnouncement(headers: Map<String, String>): Boolean {
            val target = sanitizeHeaderValue(headers["st"] ?: headers["nt"].orEmpty())
            if (target.isNotEmpty()) {
                return target.equals(BAMBU_SEARCH_TARGET, ignoreCase = true)
            }
            return headers.containsKey("devname.bambu.com") || headers.containsKey("devmodel.bambu.com")
        }

        private fun extractSerialFromUsn(rawUsn: String): String {
            val sanitized = sanitizeHeaderValue(rawUsn)
            val beforeDelimiter = sanitized.substringBefore("::")
            val strippedPrefix =
                if (beforeDelimiter.startsWith(UUID_PREFIX, ignoreCase = true)) {
                    beforeDelimiter.substring(UUID_PREFIX.length)
                } else {
                    beforeDelimiter
                }
            return sanitizeHeaderValue(strippedPrefix)
        }

        private fun resolveHost(senderHost: String, rawLocation: String?): String? {
            val cleanedSender = sanitizeHeaderValue(senderHost).removePrefix("/")
            if (cleanedSender.isNotEmpty() && cleanedSender != "0.0.0.0" && cleanedSender != "::") {
                return cleanedSender
            }
            return rawLocation?.let(::extractHostFromLocation)
        }

        private fun extractHostFromLocation(location: String): String? {
            val cleaned = sanitizeHeaderValue(location)
            if (cleaned.isEmpty()) {
                return null
            }
            val parsedUriHost =
                if (cleaned.contains("://")) {
                    try {
                        URI(cleaned).host
                    } catch (_: URISyntaxException) {
                        null
                    }
                } else {
                    null
                }
            if (!parsedUriHost.isNullOrBlank()) {
                return sanitizeHeaderValue(parsedUriHost)
            }
            val withoutPath = cleaned.substringBefore('/').substringBefore('?').substringBefore('#')
            val hostOnly =
                if (withoutPath.startsWith("[")) {
                    withoutPath.substringAfter('[').substringBefore(']')
                } else {
                    withoutPath.substringBefore(':')
                }
            return sanitizeHeaderValue(hostOnly).ifEmpty { null }
        }

        private fun createDefaultDatagramSocket(port: Int): DatagramSocket = MulticastSocket(null).apply {
            reuseAddress = true
            bind(InetSocketAddress(port))
        }

        private fun registerSocket(sockets: MutableList<DatagramSocket>, cancelledFlag: AtomicBoolean, socket: DatagramSocket): Boolean {
            val shouldClose =
                synchronized(sockets) {
                    if (cancelledFlag.get()) {
                        true
                    } else {
                        sockets.add(socket)
                        false
                    }
                }
            if (shouldClose) {
                closeSocketQuietly(socket)
                return false
            }
            return true
        }

        private fun snapshotSockets(sockets: MutableList<DatagramSocket>): List<DatagramSocket> = synchronized(sockets) {
            sockets.toList()
        }

        private fun closeAllQuietly(sockets: MutableList<DatagramSocket>) {
            val snapshot =
                synchronized(sockets) {
                    val copy = sockets.toList()
                    sockets.clear()
                    copy
                }
            for (socket in snapshot) {
                closeSocketQuietly(socket)
            }
        }

        private fun closeSocketQuietly(socket: DatagramSocket) {
            if (!socket.isClosed) {
                socket.close()
            }
        }
    }
}
