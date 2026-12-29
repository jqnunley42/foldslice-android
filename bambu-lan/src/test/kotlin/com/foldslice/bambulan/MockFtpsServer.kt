package com.foldslice.bambulan

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

/**
 * Local loopback Implicit FTPS (TLS control + TLS passive data) mock server mimicking Bambu Lab
 * printer quirks (`220-` multi-line welcome, `227 PASV` returning `0,0,0,0`, `/cache` directory).
 */
internal class MockFtpsServer(
    private val serverIdentity: TestTlsCertificates.GeneratedTlsIdentity,
    private val dataIdentity: TestTlsCertificates.GeneratedTlsIdentity = serverIdentity,
    private val expectedPassword: String = "12345678",
    private val useMultiLineWelcome: Boolean = true,
    private val supportEpsv: Boolean = false,
    private val rejectCacheDirectory: Boolean = false,
    private val pasvAdvertisedIp: String = "0,0,0,0",
    private val stallWelcomeMs: Long = 0L,
    private val readDelayPerChunkMs: Long = 0L,
    private val acceptMultipleConnections: Boolean = false,
    private val enabledProtocols: Array<String>? = null,
    val requireSessionReuse: Boolean = false,
) : Closeable {
    private val serverSocket: SSLServerSocket =
        serverIdentity.openLoopbackServerSocket().apply {
            val forcedProtocols = this@MockFtpsServer.enabledProtocols
            if (forcedProtocols != null) {
                enabledProtocols = forcedProtocols
            }
        }
    private val stopped = AtomicBoolean(false)
    private val workerThread: Thread

    val port: Int get() = serverSocket.localPort
    val commandsReceived: CopyOnWriteArrayList<String> = CopyOnWriteArrayList()
    val uploadedFileName: AtomicReference<String?> = AtomicReference(null)
    val uploadedBytes: AtomicReference<ByteArray?> = AtomicReference(null)
    val lastDirectory: AtomicReference<String> = AtomicReference("/")
    val lastClientError: AtomicReference<Throwable?> = AtomicReference(null)
    val lastControlSessionId: AtomicReference<ByteArray?> = AtomicReference(null)
    val lastControlSessionCreationTime: AtomicReference<Long?> = AtomicReference(null)
    val lastDataSessionId: AtomicReference<ByteArray?> = AtomicReference(null)
    val lastDataSessionCreationTime: AtomicReference<Long?> = AtomicReference(null)
    val rejectedSessionReuse: AtomicBoolean = AtomicBoolean(false)

    init {
        workerThread =
            Thread(::runServer, "mock-ftps-server-$port").apply {
                isDaemon = true
                start()
            }
    }

    private fun runServer() {
        try {
            do {
                val controlSocket =
                    try {
                        serverSocket.accept() as SSLSocket
                    } catch (socketError: SocketException) {
                        if (stopped.get()) {
                            return
                        }
                        lastClientError.set(socketError)
                        return
                    }
                handleClient(controlSocket)
            } while (acceptMultipleConnections && !stopped.get())
        } catch (unexpected: IOException) {
            lastClientError.set(unexpected)
        } finally {
            closeServerSocket()
        }
    }

    private class FtpsSessionState(val output: java.io.OutputStream, val controlSessionId: ByteArray?) {
        var pendingUser: String = ""
        var authenticated: Boolean = false
        var running: Boolean = true
        var passiveServer: ServerSocket? = null
    }

    private fun handleClient(controlSocket: SSLSocket) {
        try {
            controlSocket.use { socket -> serveSession(socket) }
        } catch (ioError: IOException) {
            lastClientError.set(ioError)
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            lastClientError.set(interrupted)
        }
    }

    private fun serveSession(socket: SSLSocket) {
        socket.soTimeout = 5_000
        socket.startHandshake()
        val controlSessionId = socket.session.id
        lastControlSessionId.set(controlSessionId)
        lastControlSessionCreationTime.set(socket.session.creationTime)
        val input = BufferedInputStream(socket.inputStream)
        val state = FtpsSessionState(socket.outputStream, controlSessionId)
        try {
            sendWelcome(state.output)
            while (state.running && !stopped.get()) {
                val line = readNextCommand(input) ?: break
                commandsReceived.add(line)
                handleCommand(state, line)
            }
        } finally {
            state.passiveServer?.close()
        }
    }

    private fun sendWelcome(output: java.io.OutputStream) {
        if (stallWelcomeMs > 0L) {
            Thread.sleep(stallWelcomeMs)
        }
        if (useMultiLineWelcome) {
            writeLine(output, "220-Welcome to Bambu Lab FTPS")
            writeLine(output, "220-Model O1C Ready")
            writeLine(output, "220 Service ready")
        } else {
            writeLine(output, "220 Ready")
        }
    }

    private fun readNextCommand(input: BufferedInputStream): String? = try {
        readLineAscii(input)
    } catch (eof: EOFException) {
        lastClientError.set(eof)
        null
    }

    private fun handleCommand(state: FtpsSessionState, line: String) {
        val spaceIdx = line.indexOf(' ')
        val verb = (if (spaceIdx < 0) line else line.substring(0, spaceIdx)).uppercase()
        val arg = if (spaceIdx < 0) "" else line.substring(spaceIdx + 1)

        when (verb) {
            "PBSZ" -> writeLine(state.output, "200 PBSZ=0")
            "PROT" -> writeLine(state.output, "200 Protection level set to P")
            "USER" -> {
                state.pendingUser = arg
                writeLine(state.output, "331 Specify password")
            }
            "PASS" -> handlePass(state, arg)
            "TYPE" -> writeLine(state.output, "200 Switching to Binary mode")
            "CWD" -> handleCwd(state, arg)
            "MKD" -> handleMkd(state, arg)
            "EPSV" -> handleEpsv(state)
            "PASV" -> handlePasv(state)
            "STOR" -> handleStor(state, arg)
            "QUIT" -> {
                writeLine(state.output, "221 Goodbye")
                state.running = false
            }
            else -> writeLine(state.output, "502 Command not implemented")
        }
    }

    private fun handlePass(state: FtpsSessionState, password: String) {
        if (state.pendingUser == "bblp" && password == expectedPassword) {
            state.authenticated = true
            writeLine(state.output, "230 Login successful")
        } else {
            writeLine(state.output, "530 Login incorrect")
        }
    }

    private fun handleCwd(state: FtpsSessionState, arg: String) {
        if (rejectCacheDirectory && arg == "/cache") {
            writeLine(state.output, "550 Failed to change directory")
        } else {
            lastDirectory.set(arg)
            writeLine(state.output, "250 Directory successfully changed")
        }
    }

    private fun handleMkd(state: FtpsSessionState, arg: String) {
        if (rejectCacheDirectory && arg == "/cache") {
            writeLine(state.output, "550 Permission denied")
        } else {
            writeLine(state.output, "257 \"$arg\" created")
        }
    }

    private fun handleEpsv(state: FtpsSessionState) {
        if (!supportEpsv) {
            writeLine(state.output, "502 EPSV disabled")
            return
        }
        state.passiveServer?.close()
        val server = ServerSocket(0, 4, InetAddress.getLoopbackAddress())
        state.passiveServer = server
        writeLine(state.output, "229 Entering Extended Passive Mode (|||${server.localPort}|)")
    }

    private fun handlePasv(state: FtpsSessionState) {
        state.passiveServer?.close()
        val server = ServerSocket(0, 4, InetAddress.getLoopbackAddress())
        state.passiveServer = server
        val high = server.localPort / 256
        val low = server.localPort % 256
        writeLine(state.output, "227 Entering Passive Mode ($pasvAdvertisedIp,$high,$low)")
    }

    private fun handleStor(state: FtpsSessionState, arg: String) {
        if (!state.authenticated) {
            writeLine(state.output, "530 Not logged in")
            return
        }
        val dataServer = state.passiveServer
        if (dataServer == null) {
            writeLine(state.output, "425 Use PASV or EPSV first")
            return
        }
        uploadedFileName.set(arg)
        writeLine(state.output, "150 Ok to send data")
        val received = readPassiveTlsData(dataServer, state.controlSessionId, state.output)
        state.passiveServer = null
        if (received != null) {
            uploadedBytes.set(received)
            writeLine(state.output, "226 Transfer complete")
        } else {
            state.running = false
        }
    }

    private fun readPassiveTlsData(
        passiveServer: ServerSocket,
        controlSessionId: ByteArray?,
        controlOutput: java.io.OutputStream,
    ): ByteArray? = try {
        passiveServer.soTimeout = 5_000
        passiveServer.use { listener ->
            val rawSocket = listener.accept()
            val sslData =
                dataIdentity.sslContext.socketFactory.createSocket(
                    rawSocket,
                    rawSocket.inetAddress.hostAddress,
                    rawSocket.port,
                    true,
                ) as SSLSocket
            sslData.useClientMode = false
            sslData.enabledProtocols =
                enabledProtocols
                    ?: sslData.supportedProtocols
                        .filter { protocol -> protocol == "TLSv1.3" || protocol == "TLSv1.2" }
                        .toTypedArray()
            sslData.soTimeout = 5_000
            sslData.use { data ->
                data.startHandshake()
                val dataSessionId = data.session.id
                lastDataSessionId.set(dataSessionId)
                lastDataSessionCreationTime.set(data.session.creationTime)
                if (requireSessionReuse && !isMatchingNonEmptySessionId(controlSessionId, dataSessionId)) {
                    rejectedSessionReuse.set(true)
                    writeLine(controlOutput, "522 SSL session reuse required on data channel")
                    return null
                }
                val output = ByteArrayOutputStream()
                val chunk = ByteArray(8 * 1024)
                val input = data.inputStream
                while (true) {
                    val read = input.read(chunk)
                    if (read < 0) {
                        break
                    }
                    output.write(chunk, 0, read)
                    if (readDelayPerChunkMs > 0L) {
                        Thread.sleep(readDelayPerChunkMs)
                    }
                }
                output.toByteArray()
            }
        }
    } catch (ioError: IOException) {
        lastClientError.set(ioError)
        null
    } catch (interrupted: InterruptedException) {
        Thread.currentThread().interrupt()
        lastClientError.set(interrupted)
        null
    }

    private fun isMatchingNonEmptySessionId(controlSessionId: ByteArray?, dataSessionId: ByteArray?): Boolean = controlSessionId != null &&
        controlSessionId.isNotEmpty() &&
        dataSessionId != null &&
        dataSessionId.isNotEmpty() &&
        dataSessionId.contentEquals(controlSessionId)

    private fun writeLine(output: java.io.OutputStream, line: String) {
        output.write("$line\r\n".toByteArray(StandardCharsets.US_ASCII))
        output.flush()
    }

    private fun readLineAscii(input: BufferedInputStream): String {
        val out = ByteArrayOutputStream()
        while (true) {
            val byte = input.read()
            if (byte < 0) {
                throw EOFException("Client disconnected")
            }
            if (byte == '\n'.code) {
                break
            }
            if (byte != '\r'.code) {
                out.write(byte)
            }
        }
        return String(out.toByteArray(), StandardCharsets.US_ASCII)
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
