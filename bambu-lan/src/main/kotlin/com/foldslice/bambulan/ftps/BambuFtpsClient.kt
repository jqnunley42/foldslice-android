package com.foldslice.bambulan.ftps

import com.foldslice.bambulan.BambuLanProtocolConstants
import com.foldslice.bambulan.model.BambuLanException
import com.foldslice.bambulan.model.BambuPrinterConfig
import com.foldslice.bambulan.model.UploadProgress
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
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.nio.charset.StandardCharsets
import javax.net.ssl.SSLSocket

/**
 * Implicit FTPS (TLS on port 990) client tailored for Bambu Lab printers.
 *
 * Enforces strict TOFU leaf-certificate pinning on both control and passive data channels,
 * sanitizes remote filenames and directories against traversal/CRLF injection, and always
 * connects passive data sockets to `config.host` regardless of `0.0.0.0`/LAN IP in `227 PASV`.
 */
class BambuFtpsClient(
    private val tlsConnector: TofuTlsSocketConnector = TofuTlsSocketConnector(),
    private val chunkSizeBytes: Int = DEFAULT_CHUNK_SIZE_BYTES,
    private val connectTimeoutMs: Int = TofuTlsSocketConnector.DEFAULT_CONNECT_TIMEOUT_MS,
    private val ioTimeoutMs: Int = DEFAULT_IO_TIMEOUT_MS,
) {
    init {
        require(chunkSizeBytes > 0) { "chunkSizeBytes must be positive, got $chunkSizeBytes." }
        require(connectTimeoutMs > 0) { "connectTimeoutMs must be positive, got $connectTimeoutMs." }
        require(ioTimeoutMs > 0) { "ioTimeoutMs must be positive, got $ioTimeoutMs." }
    }

    /**
     * Streams a file to the printer via Implicit FTPS, emitting [UploadProgress] snapshots.
     */
    fun uploadFile(
        config: BambuPrinterConfig,
        remoteFileName: String,
        totalBytes: Long,
        inputStreamProvider: () -> InputStream,
    ): Flow<UploadProgress> = flow {
        uploadFileInCurrentContext(
            config = config,
            remoteFileName = remoteFileName,
            totalBytes = totalBytes,
            inputStreamProvider = inputStreamProvider,
            onProgress = { progress -> emit(progress) },
        )
    }.flowOn(Dispatchers.IO)

    /**
     * Uploads a file to the printer via Implicit FTPS and returns the resolved remote path
     * (for example `"/cache/plate.gcode.3mf"`, or `"/plate.gcode.3mf"` after root fallback).
     */
    suspend fun uploadFileWithResult(
        config: BambuPrinterConfig,
        remoteFileName: String,
        totalBytes: Long,
        inputStreamProvider: () -> InputStream,
        onProgress: suspend (UploadProgress) -> Unit = {},
    ): String {
        val sanitizedFileName = sanitizeRemoteFileName(remoteFileName)
        val sanitizedDir = sanitizeUploadDirectory(config.uploadDirectory)
        validateCredentialValue(config.accessCode, "accessCode")
        require(totalBytes >= 0L) { "totalBytes must be non-negative, got $totalBytes." }

        return withContext(Dispatchers.IO) {
            executeUpload(
                config = config,
                sanitizedDir = sanitizedDir,
                sanitizedFileName = sanitizedFileName,
                totalBytes = totalBytes,
                inputStreamProvider = inputStreamProvider,
                onProgress = onProgress,
            )
        }
    }

    internal suspend fun uploadFileInCurrentContext(
        config: BambuPrinterConfig,
        remoteFileName: String,
        totalBytes: Long,
        inputStreamProvider: () -> InputStream,
        onProgress: suspend (UploadProgress) -> Unit = {},
    ): String {
        val sanitizedFileName = sanitizeRemoteFileName(remoteFileName)
        val sanitizedDir = sanitizeUploadDirectory(config.uploadDirectory)
        validateCredentialValue(config.accessCode, "accessCode")
        require(totalBytes >= 0L) { "totalBytes must be non-negative, got $totalBytes." }
        return executeUpload(
            config = config,
            sanitizedDir = sanitizedDir,
            sanitizedFileName = sanitizedFileName,
            totalBytes = totalBytes,
            inputStreamProvider = inputStreamProvider,
            onProgress = onProgress,
        )
    }

    private suspend fun executeUpload(
        config: BambuPrinterConfig,
        sanitizedDir: String,
        sanitizedFileName: String,
        totalBytes: Long,
        inputStreamProvider: () -> InputStream,
        onProgress: suspend (UploadProgress) -> Unit,
    ): String {
        val socketTracker = CancellableSocketTracker()
        val cancelHandle = socketTracker.attachTo(currentCoroutineContext())
        var controlSocket: SSLSocket? = null
        var dataSslSocket: SSLSocket? = null
        var rawDataSocket: Socket? = null
        var primaryError: Throwable? = null
        try {
            onProgress(UploadProgress(0L, totalBytes, STAGE_CONNECTING))
            currentCoroutineContext().ensureActive()

            val pinnedSession = tlsConnector.createPinnedTlsSession(config.approvedCertSha256Pin)
            val connectedControl =
                tlsConnector.connectPinnedTlsSocket(
                    host = config.host,
                    port = config.ftpsPort,
                    approvedSha256Pin = config.approvedCertSha256Pin,
                    timeoutMs = connectTimeoutMs,
                    pinnedSession = pinnedSession,
                    onSocketCreated = socketTracker::track,
                )
            controlSocket = connectedControl
            connectedControl.soTimeout = ioTimeoutMs

            val controlInput = BufferedInputStream(connectedControl.inputStream)
            val controlOutput = connectedControl.outputStream

            authenticateAndConfigureControlChannel(controlInput, controlOutput, config.accessCode)

            val resolvedDir = prepareRemoteDirectory(controlInput, controlOutput, sanitizedDir)
            val resolvedRemotePath =
                if (resolvedDir == ROOT_DIR) {
                    "/$sanitizedFileName"
                } else {
                    "$resolvedDir/$sanitizedFileName"
                }

            val dataPort = negotiatePassivePort(controlInput, controlOutput)
            currentCoroutineContext().ensureActive()

            val openedDataSocket =
                tlsConnector.openRawSocket(
                    host = config.host,
                    port = dataPort,
                    timeoutMs = connectTimeoutMs,
                    onSocketCreated = socketTracker::track,
                )
            rawDataSocket = openedDataSocket

            sendCommand(controlOutput, "STOR $sanitizedFileName")
            val storReply = readReply(controlInput)
            if (storReply.code != CODE_DATA_OPENING_150 && storReply.code != CODE_DATA_ALREADY_OPEN_125) {
                throw BambuLanException.ProtocolError(
                    "Unexpected FTPS reply to STOR $sanitizedFileName: ${storReply.code} ${storReply.message}.",
                )
            }

            val wrappedDataSocket =
                tlsConnector.wrapPinnedTlsSocket(
                    rawSocket = openedDataSocket,
                    host = config.host,
                    port = dataPort,
                    approvedSha256Pin = config.approvedCertSha256Pin,
                    timeoutMs = ioTimeoutMs,
                    pinnedSession = pinnedSession,
                    sessionCachePort = connectedControl.port,
                    onSocketCreated = socketTracker::track,
                )
            dataSslSocket = wrappedDataSocket

            val bytesTransferred =
                streamPayload(
                    dataOutput = wrappedDataSocket.outputStream,
                    inputStreamProvider = inputStreamProvider,
                    sanitizedFileName = sanitizedFileName,
                    totalBytes = totalBytes,
                    onProgress = onProgress,
                )

            // Explicitly close the TLS data socket so the printer receives close_notify before replying 226.
            wrappedDataSocket.close()
            dataSslSocket = null
            rawDataSocket = null

            val completeReply = readReply(controlInput)
            if (completeReply.code != CODE_TRANSFER_COMPLETE_226 && completeReply.code != CODE_ACTION_OK_250) {
                throw BambuLanException.ProtocolError(
                    "FTPS upload did not complete cleanly: ${completeReply.code} ${completeReply.message}.",
                )
            }

            onProgress(UploadProgress(bytesTransferred, totalBytes, STAGE_COMPLETE))
            sendQuitBestEffort(connectedControl, controlInput, controlOutput)
            return resolvedRemotePath
        } catch (cancel: CancellationException) {
            primaryError = cancel
            throw cancel
        } catch (lanError: BambuLanException) {
            primaryError = lanError
            throw lanError
        } catch (ioError: IOException) {
            if (!currentCoroutineContext().isActive) {
                val cancelled = CancellationException("FTPS upload cancelled.", ioError)
                primaryError = cancelled
                throw cancelled
            }
            val transportError =
                BambuLanException.TransportIoError(
                    "FTPS upload failed for ${config.host}:${config.ftpsPort}.",
                    ioError,
                )
            primaryError = transportError
            throw transportError
        } finally {
            cancelHandle?.dispose()
            TofuTlsSocketConnector.closeQuietly(dataSslSocket, primaryError)
            TofuTlsSocketConnector.closeQuietly(rawDataSocket, primaryError)
            TofuTlsSocketConnector.closeQuietly(controlSocket, primaryError)
            socketTracker.close()
        }
    }

    private fun authenticateAndConfigureControlChannel(
        controlInput: BufferedInputStream,
        controlOutput: OutputStream,
        accessCode: String,
    ) {
        val welcome = readReply(controlInput)
        if (welcome.code != CODE_SERVICE_READY_220) {
            throw BambuLanException.ProtocolError(
                "Expected FTPS 220 welcome reply, got ${welcome.code} ${welcome.message}.",
            )
        }

        expectPositiveCompletion(controlInput, controlOutput, "PBSZ 0", "PBSZ 0")
        expectPositiveCompletion(controlInput, controlOutput, "PROT P", "PROT P")

        sendCommand(controlOutput, "USER ${BambuLanProtocolConstants.LAN_USERNAME}")
        val userReply = readReply(controlInput)
        when (userReply.code) {
            CODE_PASSWORD_REQUIRED_331 -> {
                sendCommand(controlOutput, "PASS $accessCode")
                val passReply = readReply(controlInput)
                if (passReply.code == CODE_NOT_LOGGED_IN_530 || passReply.code == CODE_INVALID_USER_PASS_430) {
                    throw BambuLanException.AuthenticationFailed(
                        "Printer rejected FTPS credentials (code ${passReply.code}).",
                    )
                }
                if (passReply.code !in POSITIVE_COMPLETION_RANGE) {
                    throw BambuLanException.ProtocolError(
                        "Unexpected FTPS PASS reply: ${passReply.code} ${passReply.message}.",
                    )
                }
            }
            CODE_NOT_LOGGED_IN_530, CODE_INVALID_USER_PASS_430 -> {
                throw BambuLanException.AuthenticationFailed(
                    "Printer rejected FTPS username (code ${userReply.code}).",
                )
            }
            CODE_USER_LOGGED_IN_230 -> {
                // Server allowed login immediately after USER.
            }
            else -> {
                throw BambuLanException.ProtocolError(
                    "Unexpected FTPS USER reply: ${userReply.code} ${userReply.message}.",
                )
            }
        }

        expectPositiveCompletion(controlInput, controlOutput, "TYPE I", "TYPE I")
    }

    private fun prepareRemoteDirectory(controlInput: BufferedInputStream, controlOutput: OutputStream, sanitizedDir: String): String {
        if (sanitizedDir == ROOT_DIR) {
            return ROOT_DIR
        }
        sendCommand(controlOutput, "CWD $sanitizedDir")
        val cwdReply = readReply(controlInput)
        if (cwdReply.code in POSITIVE_COMPLETION_RANGE) {
            return sanitizedDir
        }

        sendCommand(controlOutput, "MKD $sanitizedDir")
        val mkdReply = readReply(controlInput)
        if (mkdReply.code in POSITIVE_COMPLETION_RANGE || mkdReply.code == CODE_FILE_ACTION_NOT_TAKEN_550) {
            sendCommand(controlOutput, "CWD $sanitizedDir")
            val retryCwd = readReply(controlInput)
            if (retryCwd.code in POSITIVE_COMPLETION_RANGE) {
                return sanitizedDir
            }
        }

        sendCommand(controlOutput, "CWD $ROOT_DIR")
        val rootCwd = readReply(controlInput)
        if (rootCwd.code !in POSITIVE_COMPLETION_RANGE) {
            throw BambuLanException.ProtocolError(
                "Unable to select upload directory $sanitizedDir or fallback root: ${rootCwd.code} ${rootCwd.message}.",
            )
        }
        return ROOT_DIR
    }

    private fun negotiatePassivePort(controlInput: BufferedInputStream, controlOutput: OutputStream): Int {
        sendCommand(controlOutput, "EPSV")
        val epsvReply = readReply(controlInput)
        if (epsvReply.code == CODE_EXTENDED_PASSIVE_229) {
            return parseEpsvPort(epsvReply.message)
        }

        sendCommand(controlOutput, "PASV")
        val pasvReply = readReply(controlInput)
        if (pasvReply.code != CODE_PASSIVE_227) {
            throw BambuLanException.ProtocolError(
                "Failed to negotiate FTPS passive port (EPSV=${epsvReply.code}, PASV=${pasvReply.code} ${pasvReply.message}).",
            )
        }
        return parsePasvPort(pasvReply.message)
    }

    private suspend fun streamPayload(
        dataOutput: OutputStream,
        inputStreamProvider: () -> InputStream,
        sanitizedFileName: String,
        totalBytes: Long,
        onProgress: suspend (UploadProgress) -> Unit,
    ): Long {
        var bytesTransferred = 0L
        val buffer = ByteArray(chunkSizeBytes)
        val stage = "Uploading $sanitizedFileName..."
        onProgress(UploadProgress(0L, totalBytes, stage))

        inputStreamProvider().use { input ->
            var read = 0
            while (read >= 0) {
                currentCoroutineContext().ensureActive()
                read = input.read(buffer)
                if (read > 0) {
                    currentCoroutineContext().ensureActive()
                    dataOutput.write(buffer, 0, read)
                    bytesTransferred += read.toLong()
                    onProgress(UploadProgress(bytesTransferred, totalBytes, stage))
                }
            }
        }
        dataOutput.flush()
        return bytesTransferred
    }

    private fun sendQuitBestEffort(controlSocket: SSLSocket, controlInput: BufferedInputStream, controlOutput: OutputStream) {
        try {
            sendCommand(controlOutput, "QUIT")
            readReply(controlInput)
        } catch (quitError: IOException) {
            TofuTlsSocketConnector.closeQuietly(controlSocket, quitError)
        }
    }

    private fun expectPositiveCompletion(
        controlInput: BufferedInputStream,
        controlOutput: OutputStream,
        command: String,
        label: String,
    ): FtpReply {
        sendCommand(controlOutput, command)
        val reply = readReply(controlInput)
        if (reply.code !in POSITIVE_COMPLETION_RANGE) {
            throw BambuLanException.ProtocolError(
                "Unexpected FTPS reply to $label: ${reply.code} ${reply.message}.",
            )
        }
        return reply
    }

    private fun sendCommand(output: OutputStream, command: String) {
        require(command.none { ch -> ch == '\r' || ch == '\n' || ch == '\u0000' }) {
            "FTPS command must not contain CR, LF, or NUL characters."
        }
        output.write("$command\r\n".toByteArray(StandardCharsets.US_ASCII))
        output.flush()
    }

    private fun readReply(input: BufferedInputStream): FtpReply {
        val firstLine = readLineAscii(input)
        val code = parseReplyCode(firstLine)
        val lines = ArrayList<String>(4)
        lines.add(firstLine)
        if (firstLine.length > REPLY_CODE_LENGTH && firstLine[REPLY_CODE_LENGTH] == '-') {
            val terminatorPrefix = "${code.toString().padStart(REPLY_CODE_LENGTH, '0')} "
            val exactCode = code.toString().padStart(REPLY_CODE_LENGTH, '0')
            var lineCount = 1
            while (true) {
                if (lineCount >= MAX_REPLY_LINES) {
                    throw BambuLanException.ProtocolError("FTPS multi-line reply exceeded $MAX_REPLY_LINES lines.")
                }
                val nextLine = readLineAscii(input)
                lines.add(nextLine)
                lineCount++
                if (nextLine.startsWith(terminatorPrefix) || nextLine == exactCode) {
                    break
                }
            }
        }
        return FtpReply(code = code, message = lines.joinToString("\n"))
    }

    private fun parseReplyCode(line: String): Int {
        if (line.length < REPLY_CODE_LENGTH) {
            throw BambuLanException.ProtocolError("Malformed FTPS reply line: '$line'.")
        }
        val codeText = line.substring(0, REPLY_CODE_LENGTH)
        val hasValidSeparator =
            line.length == REPLY_CODE_LENGTH ||
                line[REPLY_CODE_LENGTH] == ' ' ||
                line[REPLY_CODE_LENGTH] == '-'
        val code = codeText.toIntOrNull()
        if (!hasValidSeparator || code == null || !codeText.all { it.isDigit() }) {
            throw BambuLanException.ProtocolError("Malformed FTPS reply code in line: '$line'.")
        }
        return code
    }

    private fun readLineAscii(input: BufferedInputStream): String {
        val buffer = ByteArrayOutputStream(INITIAL_LINE_CAPACITY)
        while (true) {
            val next = input.read()
            if (next < 0) {
                throw EOFException("Unexpected EOF while reading FTPS control reply.")
            }
            if (next == LF_BYTE) {
                break
            }
            if (buffer.size() >= MAX_REPLY_LINE_LENGTH) {
                throw BambuLanException.ProtocolError("FTPS reply line exceeded $MAX_REPLY_LINE_LENGTH bytes.")
            }
            buffer.write(next)
        }
        val raw = buffer.toByteArray()
        val end = if (raw.isNotEmpty() && raw[raw.size - 1].toInt() == CR_BYTE) raw.size - 1 else raw.size
        return String(raw, 0, end, StandardCharsets.US_ASCII)
    }

    private data class FtpReply(val code: Int, val message: String)

    companion object {
        const val DEFAULT_CHUNK_SIZE_BYTES: Int = 16 * 1024
        const val DEFAULT_IO_TIMEOUT_MS: Int = 15_000
        private const val ROOT_DIR = "/"
        private const val MAX_REMOTE_FILENAME_LENGTH = 255
        private const val MAX_REPLY_LINE_LENGTH = 4_096
        private const val MAX_REPLY_LINES = 64
        private const val INITIAL_LINE_CAPACITY = 128
        private const val REPLY_CODE_LENGTH = 3
        private const val CR_BYTE = 0x0D
        private const val LF_BYTE = 0x0A
        private const val PASV_BYTE_MULTIPLIER = 256
        private const val MAX_BYTE_VALUE = 255
        private const val MIN_TCP_PORT = 1
        private const val MAX_TCP_PORT = 65_535
        private const val EPSV_MIN_DELIMITER = 33
        private const val EPSV_MAX_DELIMITER = 126

        private const val CODE_DATA_ALREADY_OPEN_125 = 125
        private const val CODE_DATA_OPENING_150 = 150
        private const val CODE_SERVICE_READY_220 = 220
        private const val CODE_TRANSFER_COMPLETE_226 = 226
        private const val CODE_PASSIVE_227 = 227
        private const val CODE_EXTENDED_PASSIVE_229 = 229
        private const val CODE_USER_LOGGED_IN_230 = 230
        private const val CODE_ACTION_OK_250 = 250
        private const val CODE_PASSWORD_REQUIRED_331 = 331
        private const val CODE_INVALID_USER_PASS_430 = 430
        private const val CODE_NOT_LOGGED_IN_530 = 530
        private const val CODE_FILE_ACTION_NOT_TAKEN_550 = 550
        private val POSITIVE_COMPLETION_RANGE = 200..299

        private const val STAGE_CONNECTING = "Connecting to printer FTPS..."
        private const val STAGE_COMPLETE = "Upload complete"

        private val PASV_REGEX = Regex("""(\d+),(\d+),(\d+),(\d+),(\d+),(\d+)""")
        private val EPSV_REGEX = Regex("""\((.)\1\1(\d+)\1\)""")

        /**
         * Strips path separators (`/`, `\`), CR/LF, NUL, ISO control chars, traversal sequences
         * (`..`), and leading dots/whitespace. Rejects blank or overly long names.
         */
        fun sanitizeRemoteFileName(rawName: String): String {
            var cleaned =
                buildString(rawName.length) {
                    for (ch in rawName) {
                        val forbidden =
                            ch == '/' ||
                                ch == '\\' ||
                                ch == '\r' ||
                                ch == '\n' ||
                                ch == '\u0000' ||
                                ch.isISOControl()
                        if (!forbidden) {
                            append(ch)
                        }
                    }
                }
            while (cleaned.contains("..")) {
                cleaned = cleaned.replace("..", "")
            }
            cleaned = cleaned.trimEnd()
            while (cleaned.isNotEmpty() && (cleaned[0] == '.' || cleaned[0].isWhitespace())) {
                cleaned = cleaned.drop(1)
            }
            require(cleaned.isNotEmpty()) {
                "Remote file name must not be blank after sanitization."
            }
            require(cleaned.length <= MAX_REMOTE_FILENAME_LENGTH) {
                "Remote file name exceeds $MAX_REMOTE_FILENAME_LENGTH characters."
            }
            return cleaned
        }

        /**
         * Normalizes and validates an FTPS remote upload directory path (for example `"/cache"`).
         * Rejects control characters, NUL, CR/LF, and `..` traversal segments.
         */
        fun sanitizeUploadDirectory(rawDirectory: String): String {
            for (ch in rawDirectory) {
                require(ch != '\r' && ch != '\n' && ch != '\u0000' && !ch.isISOControl()) {
                    "Upload directory must not contain CR, LF, NUL, or control characters."
                }
            }
            val normalized = rawDirectory.trim().replace('\\', '/')
            if (normalized.isEmpty() || normalized == ROOT_DIR) {
                return ROOT_DIR
            }
            val segments = ArrayList<String>()
            for (segment in normalized.split('/')) {
                val trimmed = segment.trim()
                if (trimmed.isEmpty() || trimmed == ".") {
                    continue
                }
                require(trimmed != "..") {
                    "Upload directory must not contain '..' path traversal segments."
                }
                segments.add(trimmed)
            }
            return if (segments.isEmpty()) ROOT_DIR else "/${segments.joinToString("/")}"
        }

        internal fun parseEpsvPort(message: String): Int {
            val match =
                EPSV_REGEX.find(message)
                    ?: throw BambuLanException.ProtocolError("Malformed FTPS 229 EPSV reply: '$message'.")
            val delimiter = match.groupValues[1][0].code
            if (delimiter !in EPSV_MIN_DELIMITER..EPSV_MAX_DELIMITER) {
                throw BambuLanException.ProtocolError("Invalid EPSV delimiter in reply: '$message'.")
            }
            val port =
                match.groupValues[2].toIntOrNull()
                    ?: throw BambuLanException.ProtocolError("Invalid EPSV port in reply: '$message'.")
            if (port !in MIN_TCP_PORT..MAX_TCP_PORT) {
                throw BambuLanException.ProtocolError("EPSV port out of range: $port.")
            }
            return port
        }

        /**
         * Parses only the passive TCP port from a `227` PASV response, intentionally ignoring the
         * embedded IPv4 address (Bambu Lab printers frequently report `0,0,0,0` or an internal IP).
         */
        internal fun parsePasvPort(message: String): Int {
            val match =
                PASV_REGEX.find(message)
                    ?: throw BambuLanException.ProtocolError("Malformed FTPS 227 PASV reply: '$message'.")
            val high = match.groupValues[5].toIntOrNull()
            val low = match.groupValues[6].toIntOrNull()
            val validHigh = high != null && high in 0..MAX_BYTE_VALUE
            val validLow = low != null && low in 0..MAX_BYTE_VALUE
            if (!validHigh || !validLow) {
                throw BambuLanException.ProtocolError("Invalid PASV port bytes in reply: '$message'.")
            }
            val port = high * PASV_BYTE_MULTIPLIER + low
            if (port !in MIN_TCP_PORT..MAX_TCP_PORT) {
                throw BambuLanException.ProtocolError("PASV port out of range: $port.")
            }
            return port
        }

        private fun validateCredentialValue(value: String, label: String) {
            require(value.none { ch -> ch == '\r' || ch == '\n' || ch == '\u0000' }) {
                "$label must not contain CR, LF, or NUL characters."
            }
        }
    }
}
