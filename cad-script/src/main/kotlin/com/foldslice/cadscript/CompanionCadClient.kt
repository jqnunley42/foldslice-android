package com.foldslice.cadscript

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URISyntaxException
import java.util.Base64
import java.util.Locale
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val DEFAULT_HTTPS_PORT: Int = 443
private const val DEFAULT_HTTP_PORT: Int = 80
private const val MAX_HEADER_BYTES: Int = 64 * 1024
private const val MAX_HEADER_COUNT: Int = 256
private const val MAX_ERROR_BODY_BYTES: Long = 1L * 1024L * 1024L
private const val BASE64_ENVELOPE_OVERHEAD_BYTES: Long = 1L * 1024L * 1024L
private const val HTTP_OK_MIN: Int = 200
private const val HTTP_OK_MAX_EXCLUSIVE: Int = 300
private const val HTTP_BAD_REQUEST: Int = 400
private const val HTTP_UNPROCESSABLE_ENTITY: Int = 422
private const val READ_BUFFER_BYTES: Int = 8 * 1024

private val ALLOWED_TLS_PROTOCOLS: Set<String> = setOf("TLSv1.3", "TLSv1.2")

/**
 * Injectable TLS socket connector allowing `:app` to bind Wi-Fi sockets or tests to attach custom trust stores.
 */
fun interface TlsSocketConnector {
    fun connect(host: String, port: Int, timeoutMs: Int): Socket
}

@Serializable
private data class CompanionCompileRequest(val language: String, val source: String)

@Serializable
private data class CompanionCompileResponse(
    val stlBase64: String? = null,
    val warnings: List<String> = emptyList(),
    val diagnostics: List<CadDiagnostic> = emptyList(),
    val error: String? = null,
    val message: String? = null,
)

private data class HttpResponseData(val statusCode: Int, val contentType: String, val bodyBytes: ByteArray)

/**
 * HTTPS/TLS client for a self-hosted LAN or Tailscale CAD companion server (`POST /compile`).
 */
class CompanionCadClient private constructor(
    private val baseUri: URI,
    private val bearerToken: String,
    private val tlsSocketConnector: TlsSocketConnector,
    private val timeoutMs: Long,
    private val maxOutputBytes: Long,
    private val allowLoopbackHttpForTesting: Boolean,
) : CadScriptCompiler {
    private val json = Json { ignoreUnknownKeys = true }

    constructor(
        baseUrl: String,
        bearerToken: String,
        sslSocketFactory: SSLSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory,
        timeoutMs: Long = CadScriptLimits.DEFAULT_COMPILE_TIMEOUT_MS,
        maxOutputBytes: Long = CadScriptLimits.MAX_STL_OUTPUT_BYTES,
    ) : this(
        baseUri = parseAndValidateUri(baseUrl, allowLoopbackHttp = false),
        bearerToken = validateBearerToken(bearerToken),
        tlsSocketConnector = DefaultTlsSocketConnector(sslSocketFactory),
        timeoutMs = timeoutMs,
        maxOutputBytes = maxOutputBytes,
        allowLoopbackHttpForTesting = false,
    )

    constructor(
        baseUrl: String,
        bearerToken: String,
        tlsSocketConnector: TlsSocketConnector,
        timeoutMs: Long = CadScriptLimits.DEFAULT_COMPILE_TIMEOUT_MS,
        maxOutputBytes: Long = CadScriptLimits.MAX_STL_OUTPUT_BYTES,
    ) : this(
        baseUri = parseAndValidateUri(baseUrl, allowLoopbackHttp = false),
        bearerToken = validateBearerToken(bearerToken),
        tlsSocketConnector = tlsSocketConnector,
        timeoutMs = timeoutMs,
        maxOutputBytes = maxOutputBytes,
        allowLoopbackHttpForTesting = false,
    )

    internal constructor(
        baseUrl: String,
        bearerToken: String,
        tlsSocketConnector: TlsSocketConnector,
        timeoutMs: Long,
        maxOutputBytes: Long,
        allowLoopbackHttpForTesting: Boolean,
    ) : this(
        baseUri = parseAndValidateUri(baseUrl, allowLoopbackHttp = allowLoopbackHttpForTesting),
        bearerToken = validateBearerToken(bearerToken),
        tlsSocketConnector = tlsSocketConnector,
        timeoutMs = timeoutMs,
        maxOutputBytes = maxOutputBytes,
        allowLoopbackHttpForTesting = allowLoopbackHttpForTesting,
    )

    init {
        require(timeoutMs > 0L) { "timeoutMs must be positive, got $timeoutMs." }
        require(maxOutputBytes > 0L) { "maxOutputBytes must be positive, got $maxOutputBytes." }
    }

    override suspend fun compile(
        source: String,
        language: CadScriptLanguage,
        outputStlFile: File,
        userApprovedExecution: Boolean,
    ): CadCompileResult {
        if (language == CadScriptLanguage.FREECAD_PYTHON && !userApprovedExecution) {
            throw CadScriptException.UserApprovalRequired(
                "Explicit user approval is required before sending FreeCAD Python scripts to the companion server.",
            )
        }
        if (source.isBlank()) {
            throw CadScriptException.CompileFailed(
                diagnostics = emptyList(),
                message = "${language.displayName} source script is empty.",
            )
        }

        val requestPayload =
            json.encodeToString(
                CompanionCompileRequest.serializer(),
                CompanionCompileRequest(
                    language = language.name.lowercase(Locale.ROOT),
                    source = source,
                ),
            )
        val sourceHash = CadCompilePostProcessor.sha256Hex(source)

        val response =
            try {
                withTimeout(timeoutMs) {
                    withContext(Dispatchers.IO) {
                        executePostCompile(requestPayload.toByteArray(Charsets.UTF_8))
                    }
                }
            } catch (e: TimeoutCancellationException) {
                throw CadScriptException.CompileTimeout(
                    message = "Companion CAD compilation exceeded timeout of ${timeoutMs}ms.",
                    cause = e,
                )
            } catch (e: SocketTimeoutException) {
                throw CadScriptException.CompileTimeout(
                    message = "Companion CAD server timed out after ${timeoutMs}ms.",
                    cause = e,
                )
            } catch (e: IOException) {
                throw CadScriptException.CompanionError(
                    message = "Companion CAD server connection failed: ${e.message ?: "I/O error"}.",
                    cause = e,
                )
            }

        return processResponse(response = response, outputStlFile = outputStlFile, sourceHash = sourceHash)
    }

    private suspend fun executePostCompile(requestBody: ByteArray): HttpResponseData {
        val host = baseUri.host
        val scheme = baseUri.scheme.lowercase(Locale.ROOT)
        val defaultPort = if (scheme == "http" && allowLoopbackHttpForTesting) DEFAULT_HTTP_PORT else DEFAULT_HTTPS_PORT
        val port = if (baseUri.port > 0) baseUri.port else defaultPort
        val targetPath = buildCompilePath(baseUri.rawPath)
        val hostHeader = if (port == defaultPort) host else "$host:$port"
        val timeoutMillisInt = timeoutMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val coroutineCtx = currentCoroutineContext()

        return suspendCancellableCoroutine { continuation ->
            var activeSocket: Socket? = null
            continuation.invokeOnCancellation {
                activeSocket?.let { closeQuietly(it) }
            }
            try {
                val socket = tlsSocketConnector.connect(host, port, timeoutMillisInt)
                activeSocket = socket
                socket.soTimeout = timeoutMillisInt
                socket.use { openSocket ->
                    val headerText =
                        buildString {
                            append("POST ").append(targetPath).append(" HTTP/1.1\r\n")
                            append("Host: ").append(hostHeader).append("\r\n")
                            append("Authorization: Bearer ").append(bearerToken).append("\r\n")
                            append("Content-Type: application/json; charset=utf-8\r\n")
                            append("Accept: application/json, model/stl, application/octet-stream\r\n")
                            append("Content-Length: ").append(requestBody.size).append("\r\n")
                            append("Connection: close\r\n\r\n")
                        }
                    val out = openSocket.getOutputStream()
                    out.write(headerText.toByteArray(Charsets.US_ASCII))
                    out.write(requestBody)
                    out.flush()

                    coroutineCtx.ensureActive()
                    val response = readHttpResponse(BufferedInputStream(openSocket.getInputStream()))
                    if (continuation.isActive) {
                        continuation.resume(response)
                    }
                }
            } catch (t: Throwable) {
                if (continuation.isActive) {
                    continuation.resumeWithException(t)
                }
            }
        }
    }

    private fun readHttpResponse(input: BufferedInputStream): HttpResponseData {
        val statusLine = readAsciiLineBounded(input, MAX_HEADER_BYTES)
            ?: throw CadScriptException.CompanionError("Companion CAD server closed connection before HTTP status line.")
        val statusParts = statusLine.split(' ', limit = 3)
        val statusCode =
            statusParts.getOrNull(1)?.toIntOrNull()
                ?: throw CadScriptException.CompanionError("Malformed HTTP status line from companion server: '$statusLine'.")

        var headerBytes = statusLine.length
        val headers = mutableMapOf<String, String>()
        var headerCount = 0
        while (true) {
            val line = readAsciiLineBounded(input, MAX_HEADER_BYTES - headerBytes)
                ?: throw CadScriptException.CompanionError("Unexpected EOF reading HTTP headers from companion server.")
            headerBytes += line.length
            if (line.isEmpty()) {
                break
            }
            headerCount += 1
            if (headerCount > MAX_HEADER_COUNT) {
                throw CadScriptException.CompanionError("Companion CAD server sent too many HTTP headers.")
            }
            val colonIdx = line.indexOf(':')
            if (colonIdx > 0) {
                val key = line.substring(0, colonIdx).trim().lowercase(Locale.ROOT)
                val value = line.substring(colonIdx + 1).trim()
                headers[key] = value
            }
        }

        val contentType = headers["content-type"].orEmpty().lowercase(Locale.ROOT)
        val isSuccess = statusCode in HTTP_OK_MIN until HTTP_OK_MAX_EXCLUSIVE
        val bodyCap =
            when {
                !isSuccess -> MAX_ERROR_BODY_BYTES
                contentType.contains("application/json") -> maxBase64JsonEnvelopeBytes(maxOutputBytes)
                else -> maxOutputBytes
            }

        val transferEncoding = headers["transfer-encoding"].orEmpty().lowercase(Locale.ROOT)
        val contentLength = headers["content-length"]?.toLongOrNull()
        val bodyBytes =
            when {
                transferEncoding.contains("chunked") -> readChunkedBody(input, bodyCap)
                contentLength != null -> readFixedLengthBody(input, contentLength, bodyCap)
                else -> readBoundedUntilEof(input, bodyCap)
            }
        return HttpResponseData(statusCode = statusCode, contentType = contentType, bodyBytes = bodyBytes)
    }

    private fun processResponse(response: HttpResponseData, outputStlFile: File, sourceHash: String): CadCompileResult {
        val isJson = response.contentType.contains("application/json")
        if (response.statusCode !in HTTP_OK_MIN until HTTP_OK_MAX_EXCLUSIVE) {
            handleErrorResponse(response, isJson)
        }

        if (!isJson) {
            return CadCompilePostProcessor.writeAndParseStl(
                stlBytes = response.bodyBytes,
                outputStlFile = outputStlFile,
                warnings = emptyList(),
                diagnostics = emptyList(),
                sourceHash = sourceHash,
                maxOutputBytes = maxOutputBytes,
            )
        }

        val decoded = decodeJsonResponse(response.bodyBytes)
        val hasErrorDiagnostics = decoded.diagnostics.any { it.isError }
        val base64Payload = decoded.stlBase64
        if (hasErrorDiagnostics || base64Payload.isNullOrBlank()) {
            val detail = decoded.error ?: decoded.message ?: decoded.diagnostics.firstOrNull { it.isError }?.message
            throw CadScriptException.CompileFailed(
                diagnostics = decoded.diagnostics,
                message = detail ?: "Companion CAD compilation failed with no STL payload.",
            )
        }

        val stlBytes = decodeBase64Bounded(base64Payload, maxOutputBytes)
        val warnings = decoded.warnings + decoded.diagnostics.filterNot { it.isError }.map { it.message }
        return CadCompilePostProcessor.writeAndParseStl(
            stlBytes = stlBytes,
            outputStlFile = outputStlFile,
            warnings = warnings.distinct(),
            diagnostics = decoded.diagnostics,
            sourceHash = sourceHash,
            maxOutputBytes = maxOutputBytes,
        )
    }

    private fun handleErrorResponse(response: HttpResponseData, isJson: Boolean): Nothing {
        val text = String(response.bodyBytes, Charsets.UTF_8).trim()
        if (isJson && text.isNotEmpty()) {
            val parsed =
                try {
                    json.decodeFromString(CompanionCompileResponse.serializer(), text)
                } catch (_: SerializationException) {
                    null
                }
            if (parsed != null && shouldTreatAsCompileFailure(parsed, response.statusCode)) {
                val detail =
                    parsed.error
                        ?: parsed.message
                        ?: parsed.diagnostics.firstOrNull { it.isError }?.message
                        ?: "HTTP ${response.statusCode}"
                throw CadScriptException.CompileFailed(
                    diagnostics = parsed.diagnostics,
                    message = "Companion CAD compilation failed: $detail",
                )
            }
            val errDetail = parsed?.error ?: parsed?.message
            if (!errDetail.isNullOrBlank()) {
                throw CadScriptException.CompanionError("Companion CAD server returned HTTP ${response.statusCode}: $errDetail")
            }
        }
        val snippet = text.take(240).ifBlank { "No response body" }
        throw CadScriptException.CompanionError("Companion CAD server returned HTTP ${response.statusCode}: $snippet")
    }

    private fun shouldTreatAsCompileFailure(parsed: CompanionCompileResponse, statusCode: Int): Boolean =
        parsed.diagnostics.isNotEmpty() || statusCode == HTTP_BAD_REQUEST || statusCode == HTTP_UNPROCESSABLE_ENTITY

    private fun decodeJsonResponse(bodyBytes: ByteArray): CompanionCompileResponse = try {
        json.decodeFromString(CompanionCompileResponse.serializer(), String(bodyBytes, Charsets.UTF_8))
    } catch (e: SerializationException) {
        throw CadScriptException.CompanionError("Invalid JSON response from companion CAD server.", cause = e)
    }

    private fun decodeBase64Bounded(encoded: String, maxBytes: Long): ByteArray {
        val compact = encoded.filterNot { it.isWhitespace() }
        val estimatedMax = (compact.length.toLong() / 4L) * 3L
        if (estimatedMax > maxBytes + 3L) {
            throw CadScriptException.OutputLimitExceeded(
                "Encoded STL payload exceeds maximum decoded size of $maxBytes bytes.",
            )
        }
        val decoded =
            try {
                Base64.getDecoder().decode(compact)
            } catch (e: IllegalArgumentException) {
                throw CadScriptException.CompanionError("Companion CAD server returned invalid base64 STL data.", cause = e)
            }
        if (decoded.size.toLong() > maxBytes) {
            throw CadScriptException.OutputLimitExceeded(
                "Decoded STL output (${decoded.size} bytes) exceeds maximum allowed size of $maxBytes bytes.",
            )
        }
        return decoded
    }

    private fun readFixedLengthBody(input: InputStream, contentLength: Long, maxBytes: Long): ByteArray {
        if (contentLength < 0L) {
            throw CadScriptException.CompanionError("Invalid negative Content-Length from companion CAD server.")
        }
        if (contentLength > maxBytes) {
            throw CadScriptException.OutputLimitExceeded(
                "Companion CAD response Content-Length ($contentLength bytes) exceeds limit of $maxBytes bytes.",
            )
        }
        val targetSize = contentLength.toInt()
        val buffer = ByteArray(targetSize)
        var offset = 0
        while (offset < targetSize) {
            val read = input.read(buffer, offset, targetSize - offset)
            if (read <= 0) {
                throw CadScriptException.CompanionError("Truncated HTTP response body from companion CAD server.")
            }
            offset += read
        }
        return buffer
    }

    private fun readChunkedBody(input: BufferedInputStream, maxBytes: Long): ByteArray {
        val out = ByteArrayOutputStream()
        var total = 0L
        while (true) {
            val sizeLine = readAsciiLineBounded(input, MAX_HEADER_BYTES)
                ?: throw CadScriptException.CompanionError("Unexpected EOF reading chunk size from companion CAD server.")
            val chunkSize =
                sizeLine.substringBefore(';').trim().toLongOrNull(16)
                    ?: throw CadScriptException.CompanionError("Malformed chunk size '$sizeLine' from companion CAD server.")
            if (chunkSize < 0L) {
                throw CadScriptException.CompanionError("Negative chunk size from companion CAD server.")
            }
            if (chunkSize == 0L) {
                consumeChunkTrailers(input)
                break
            }
            if (total + chunkSize > maxBytes) {
                throw CadScriptException.OutputLimitExceeded(
                    "Companion CAD chunked response exceeds limit of $maxBytes bytes.",
                )
            }
            copyExact(input, out, chunkSize)
            total += chunkSize
            val crlf = readAsciiLineBounded(input, 4)
                ?: throw CadScriptException.CompanionError("Unexpected EOF reading chunk delimiter from companion CAD server.")
            if (crlf.isNotEmpty()) {
                throw CadScriptException.CompanionError("Malformed chunk terminator from companion CAD server.")
            }
        }
        return out.toByteArray()
    }

    private fun consumeChunkTrailers(input: BufferedInputStream) {
        var bytes = 0
        while (true) {
            val line = readAsciiLineBounded(input, MAX_HEADER_BYTES - bytes) ?: return
            bytes += line.length
            if (line.isEmpty()) {
                return
            }
        }
    }

    private fun copyExact(input: InputStream, target: ByteArrayOutputStream, count: Long) {
        var remaining = count
        val buffer = ByteArray(READ_BUFFER_BYTES)
        while (remaining > 0L) {
            val toRead = minOf(remaining, buffer.size.toLong()).toInt()
            val read = input.read(buffer, 0, toRead)
            if (read <= 0) {
                throw CadScriptException.CompanionError("Truncated chunk payload from companion CAD server.")
            }
            target.write(buffer, 0, read)
            remaining -= read.toLong()
        }
    }

    private fun readBoundedUntilEof(input: InputStream, maxBytes: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(READ_BUFFER_BYTES)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read == -1) {
                break
            }
            total += read.toLong()
            if (total > maxBytes) {
                throw CadScriptException.OutputLimitExceeded(
                    "Companion CAD response exceeded limit of $maxBytes bytes.",
                )
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun readAsciiLineBounded(input: InputStream, maxChars: Int): String? {
        if (maxChars <= 0) {
            throw CadScriptException.CompanionError("HTTP header size limit exceeded.")
        }
        val bytes = ByteArrayOutputStream()
        var seenAny = false
        while (true) {
            val next = input.read()
            if (next == -1) {
                return if (seenAny) bytes.toString(Charsets.ISO_8859_1.name()).trimEnd('\r') else null
            }
            seenAny = true
            if (next == '\n'.code) {
                return bytes.toString(Charsets.ISO_8859_1.name()).trimEnd('\r')
            }
            if (bytes.size() >= maxChars) {
                throw CadScriptException.CompanionError("HTTP header line exceeded maximum length of $maxChars bytes.")
            }
            bytes.write(next)
        }
    }

    private fun maxBase64JsonEnvelopeBytes(maxDecodedBytes: Long): Long = (maxDecodedBytes / 3L + 2L) * 4L + BASE64_ENVELOPE_OVERHEAD_BYTES

    private fun buildCompilePath(rawBasePath: String?): String {
        val cleaned = rawBasePath.orEmpty().trimEnd('/')
        return if (cleaned.isEmpty()) "/compile" else "$cleaned/compile"
    }

    private fun closeQuietly(socket: Socket) {
        try {
            socket.close()
        } catch (_: IOException) {
            return
        }
    }

    companion object {
        private fun parseAndValidateUri(baseUrl: String, allowLoopbackHttp: Boolean): URI {
            val uri =
                try {
                    URI(baseUrl.trim())
                } catch (e: URISyntaxException) {
                    throw CadScriptException.SecurityPolicyViolation("Invalid companion server URL: '$baseUrl'.", cause = e)
                }
            val scheme = uri.scheme?.lowercase(Locale.ROOT)
            val host = uri.host
            if (host.isNullOrBlank()) {
                throw CadScriptException.SecurityPolicyViolation("Companion server URL must include a valid host: '$baseUrl'.")
            }
            if (scheme == "http") {
                if (allowLoopbackHttp && isLoopbackHost(host)) {
                    return uri
                }
                throw CadScriptException.SecurityPolicyViolation(
                    "Cleartext HTTP companion URLs are forbidden; use HTTPS/TLS (got '$baseUrl').",
                )
            }
            if (scheme != "https") {
                throw CadScriptException.SecurityPolicyViolation(
                    "Unsupported companion URL scheme '$scheme'; only HTTPS/TLS is permitted.",
                )
            }
            return uri
        }

        private fun isLoopbackHost(host: String): Boolean {
            val lower = host.lowercase(Locale.ROOT)
            return lower == "localhost" || lower == "127.0.0.1" || lower == "::1" || lower == "[::1]"
        }

        private fun validateBearerToken(token: String): String {
            require(token.none { it == '\r' || it == '\n' || it.code < 32 }) {
                "Companion bearer token contains invalid control characters."
            }
            return token.trim()
        }
    }
}

private class DefaultTlsSocketConnector(private val sslSocketFactory: SSLSocketFactory) : TlsSocketConnector {
    override fun connect(host: String, port: Int, timeoutMs: Int): Socket {
        val rawSocket = sslSocketFactory.createSocket()
        try {
            rawSocket.connect(InetSocketAddress(host, port), timeoutMs)
            rawSocket.soTimeout = timeoutMs
            if (rawSocket is SSLSocket) {
                val supported = rawSocket.supportedProtocols.filter { it in ALLOWED_TLS_PROTOCOLS }.toTypedArray()
                if (supported.isEmpty()) {
                    throw CadScriptException.SecurityPolicyViolation("TLSv1.2/TLSv1.3 is not available on this device.")
                }
                rawSocket.enabledProtocols = supported
                val params: SSLParameters = rawSocket.sslParameters
                params.endpointIdentificationAlgorithm = "HTTPS"
                rawSocket.sslParameters = params
                rawSocket.startHandshake()
            } else {
                throw CadScriptException.SecurityPolicyViolation("Configured SSLSocketFactory did not create an SSLSocket.")
            }
            return rawSocket
        } catch (t: Throwable) {
            try {
                rawSocket.close()
            } catch (closeError: IOException) {
                t.addSuppressed(closeError)
            }
            throw t
        }
    }
}
