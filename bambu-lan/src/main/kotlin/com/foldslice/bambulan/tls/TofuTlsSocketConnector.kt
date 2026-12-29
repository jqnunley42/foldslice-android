package com.foldslice.bambulan.tls

import com.foldslice.bambulan.model.BambuLanException
import com.foldslice.bambulan.model.ServerCertificateInfo
import com.foldslice.bambulan.model.normalizePin
import com.foldslice.bambulan.socket.SocketFactoryProvider
import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateEncodingException
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Establishes TLS 1.2 / 1.3 sockets with strict Trust-On-First-Use (TOFU) X.509 leaf-certificate
 * SHA-256 pinning.
 *
 * Unpinned connections and pin mismatches abort during the TLS handshake before any application
 * credentials (`USER bblp` / `PASS` or MQTT `CONNECT`) can ever be transmitted over the wire.
 */
class TofuTlsSocketConnector(
    private val socketFactoryProvider: SocketFactoryProvider = SocketFactoryProvider.DEFAULT,
) {
    /**
     * Connects to [host]:[port], captures the server's leaf X.509 certificate metadata and
     * canonical SHA-256 fingerprint, and closes the socket immediately without sending payload data.
     */
    fun probeCertificate(
        host: String,
        port: Int,
        timeoutMs: Int = DEFAULT_PROBE_TIMEOUT_MS,
    ): ServerCertificateInfo {
        val trustManager = ProbingTrustManager()
        val sslContext = buildSslContext(trustManager)
        val rawSocket = openRawSocket(host, port, timeoutMs)
        var sslSocket: SSLSocket? = null
        try {
            val wrapped = wrapAndConfigureProtocols(sslContext, rawSocket, host, port, timeoutMs)
            sslSocket = wrapped
            wrapped.startHandshake()
            val leaf =
                trustManager.capturedCertificate
                    ?: extractPeerLeafCertificate(wrapped)
                    ?: throw BambuLanException.ProtocolError(
                        "TLS handshake with $host:$port completed without a peer X.509 certificate.",
                    )
            return toCertificateInfo(leaf)
        } catch (lanError: BambuLanException) {
            throw lanError
        } catch (ioError: IOException) {
            // In TLS 1.3 / 1.2, if the peer closes after sending its certificate flight, return captured cert if present.
            val captured = trustManager.capturedCertificate
            if (captured != null) {
                return toCertificateInfo(captured)
            }
            throw BambuLanException.TransportIoError(
                "Failed to probe TLS certificate from $host:$port.",
                ioError,
            )
        } finally {
            closeQuietly(sslSocket)
            closeQuietly(rawSocket)
        }
    }

    /**
     * Opens a new TCP socket via [SocketFactoryProvider] and upgrades it to a strictly TOFU-pinned
     * [SSLSocket] limited to `TLSv1.3` and `TLSv1.2`.
     */
    fun connectPinnedTlsSocket(
        host: String,
        port: Int,
        approvedSha256Pin: String?,
        timeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    ): SSLSocket =
        connectPinnedTlsSocket(
            host = host,
            port = port,
            approvedSha256Pin = approvedSha256Pin,
            timeoutMs = timeoutMs,
            onSocketCreated = {},
        )

    internal fun connectPinnedTlsSocket(
        host: String,
        port: Int,
        approvedSha256Pin: String?,
        timeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
        onSocketCreated: (Socket) -> Unit,
    ): SSLSocket {
        val parsedPin = parseOptionalExpectedPin(approvedSha256Pin)
        val rawSocket = openRawSocket(host, port, timeoutMs, onSocketCreated)
        return wrapPinnedWithParsedPin(
            rawSocket = rawSocket,
            host = host,
            port = port,
            parsedPin = parsedPin,
            timeoutMs = timeoutMs,
            onSocketCreated = onSocketCreated,
        )
    }

    /**
     * Opens a raw TCP [Socket] using [SocketFactoryProvider] with connect and read timeouts applied.
     */
    fun openRawSocket(
        host: String,
        port: Int,
        timeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    ): Socket = openRawSocket(host, port, timeoutMs, onSocketCreated = {})

    internal fun openRawSocket(
        host: String,
        port: Int,
        timeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
        onSocketCreated: (Socket) -> Unit,
    ): Socket {
        require(host.isNotBlank()) { "Host must not be blank." }
        require(port in MIN_TCP_PORT..MAX_TCP_PORT) { "Port must be in $MIN_TCP_PORT..$MAX_TCP_PORT, got $port." }
        val socket =
            try {
                socketFactoryProvider.createSocket()
            } catch (ioError: IOException) {
                throw BambuLanException.TransportIoError(
                    "SocketFactoryProvider failed to create socket for $host:$port.",
                    ioError,
                )
            }
        onSocketCreated(socket)
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = timeoutMs
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            return socket
        } catch (ioError: IOException) {
            closeQuietly(socket, ioError)
            throw BambuLanException.TransportIoError(
                "Failed to connect TCP socket to $host:$port within ${timeoutMs}ms.",
                ioError,
            )
        }
    }

    /**
     * Wraps an already-connected [rawSocket] (such as an Implicit FTPS passive data channel) in the
     * exact same TOFU-pinned TLS 1.2 / 1.3 verifier used for the control channel.
     */
    fun wrapPinnedTlsSocket(
        rawSocket: Socket,
        host: String,
        port: Int,
        approvedSha256Pin: String?,
        timeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    ): SSLSocket =
        wrapPinnedTlsSocket(
            rawSocket = rawSocket,
            host = host,
            port = port,
            approvedSha256Pin = approvedSha256Pin,
            timeoutMs = timeoutMs,
            onSocketCreated = {},
        )

    internal fun wrapPinnedTlsSocket(
        rawSocket: Socket,
        host: String,
        port: Int,
        approvedSha256Pin: String?,
        timeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
        onSocketCreated: (Socket) -> Unit,
    ): SSLSocket {
        val parsedPin =
            try {
                parseOptionalExpectedPin(approvedSha256Pin)
            } catch (invalidPin: IllegalArgumentException) {
                closeQuietly(rawSocket, invalidPin)
                throw invalidPin
            }
        return wrapPinnedWithParsedPin(
            rawSocket = rawSocket,
            host = host,
            port = port,
            parsedPin = parsedPin,
            timeoutMs = timeoutMs,
            onSocketCreated = onSocketCreated,
        )
    }

    private fun wrapPinnedWithParsedPin(
        rawSocket: Socket,
        host: String,
        port: Int,
        parsedPin: ParsedPin?,
        timeoutMs: Int,
        onSocketCreated: (Socket) -> Unit,
    ): SSLSocket {
        val trustManager = PinnedX509TrustManager(parsedPin)
        val sslContext =
            try {
                buildSslContext(trustManager)
            } catch (lanError: BambuLanException) {
                closeQuietly(rawSocket, lanError)
                throw lanError
            }

        var sslSocket: SSLSocket? = null
        try {
            val wrapped = wrapAndConfigureProtocols(sslContext, rawSocket, host, port, timeoutMs)
            sslSocket = wrapped
            onSocketCreated(wrapped)
            wrapped.startHandshake()
            verifyPostHandshakeLeafPin(wrapped, parsedPin)
            return wrapped
        } catch (lanError: BambuLanException) {
            closeQuietly(sslSocket, lanError)
            closeQuietly(rawSocket, lanError)
            throw lanError
        } catch (sslError: SSLException) {
            closeQuietly(sslSocket, sslError)
            closeQuietly(rawSocket, sslError)
            throw mapHandshakeRejection(trustManager.rejection, host, port, sslError)
        } catch (ioError: IOException) {
            closeQuietly(sslSocket, ioError)
            closeQuietly(rawSocket, ioError)
            throw mapHandshakeRejection(trustManager.rejection, host, port, ioError)
        }
    }

    private fun verifyPostHandshakeLeafPin(
        sslSocket: SSLSocket,
        parsedPin: ParsedPin?,
    ) {
        val leaf =
            extractPeerLeafCertificate(sslSocket)
                ?: throw BambuLanException.ProtocolError(
                    "TLS session established without a peer X.509 certificate.",
                )
        val actualDigest = computeSha256(leaf)
        val actualInfo = toCertificateInfo(leaf, actualDigest)
        if (parsedPin == null) {
            throw BambuLanException.TofuApprovalRequired(actualInfo)
        }
        if (!MessageDigest.isEqual(parsedPin.bytes, actualDigest)) {
            throw BambuLanException.CertificatePinMismatch(
                expectedPin = parsedPin.canonicalFingerprint,
                actualCertificate = actualInfo,
            )
        }
    }

    private fun mapHandshakeRejection(
        rejection: HandshakeRejection?,
        host: String,
        port: Int,
        cause: IOException,
    ): BambuLanException =
        when (rejection) {
            is HandshakeRejection.TofuRequired ->
                BambuLanException.TofuApprovalRequired(
                    certificate = rejection.certificate,
                    cause = cause,
                )
            is HandshakeRejection.PinMismatch ->
                BambuLanException.CertificatePinMismatch(
                    expectedPin = rejection.expectedPin,
                    actualCertificate = rejection.actualCertificate,
                    cause = cause,
                )
            null ->
                BambuLanException.TransportIoError(
                    "TLS handshake failed for $host:$port.",
                    cause,
                )
        }

    private fun wrapAndConfigureProtocols(
        sslContext: SSLContext,
        rawSocket: Socket,
        host: String,
        port: Int,
        timeoutMs: Int,
    ): SSLSocket {
        rawSocket.soTimeout = timeoutMs
        val sslSocket = sslContext.socketFactory.createSocket(rawSocket, host, port, true) as SSLSocket
        sslSocket.soTimeout = timeoutMs
        sslSocket.useClientMode = true
        val allowedProtocols =
            sslSocket.supportedProtocols
                .filter { protocol -> protocol == PROTOCOL_TLS_1_3 || protocol == PROTOCOL_TLS_1_2 }
                .toTypedArray()
        if (allowedProtocols.isEmpty()) {
            throw BambuLanException.ProtocolError(
                "Runtime SSLSocket does not support TLSv1.3 or TLSv1.2 (supported: " +
                    "${sslSocket.supportedProtocols.joinToString()}).",
            )
        }
        sslSocket.enabledProtocols = allowedProtocols
        return sslSocket
    }

    private fun buildSslContext(trustManager: X509TrustManager): SSLContext {
        try {
            val context = SSLContext.getInstance(SSL_CONTEXT_PROTOCOL)
            context.init(null, arrayOf<TrustManager>(trustManager), SecureRandom())
            return context
        } catch (securityError: GeneralSecurityException) {
            throw BambuLanException.TransportIoError(
                "Unable to initialize TLS SSLContext.",
                securityError,
            )
        }
    }

    private fun extractPeerLeafCertificate(sslSocket: SSLSocket): X509Certificate? =
        try {
            sslSocket.session.peerCertificates.firstOrNull() as? X509Certificate
        } catch (unverified: SSLException) {
            throw BambuLanException.ProtocolError(
                "Unable to read verified peer X.509 certificate from TLS session.",
                unverified,
            )
        }

    private fun parseOptionalExpectedPin(approvedSha256Pin: String?): ParsedPin? {
        if (approvedSha256Pin.isNullOrBlank()) {
            return null
        }
        val bytes = normalizePin(approvedSha256Pin)
        return ParsedPin(
            bytes = bytes,
            canonicalFingerprint = ServerCertificateInfo.formatSha256Fingerprint(bytes),
        )
    }

    private class ParsedPin(
        val bytes: ByteArray,
        val canonicalFingerprint: String,
    )

    private sealed class HandshakeRejection {
        data class TofuRequired(
            val certificate: ServerCertificateInfo,
        ) : HandshakeRejection()

        data class PinMismatch(
            val expectedPin: String,
            val actualCertificate: ServerCertificateInfo,
        ) : HandshakeRejection()
    }

    private class ProbingTrustManager : X509TrustManager {
        @Volatile
        var capturedCertificate: X509Certificate? = null
            private set

        override fun checkClientTrusted(
            chain: Array<out X509Certificate>?,
            authType: String?,
        ): Unit = throw CertificateException("Client certificate authentication is not used.")

        override fun checkServerTrusted(
            chain: Array<out X509Certificate>?,
            authType: String?,
        ) {
            if (chain.isNullOrEmpty()) {
                throw CertificateException("Server presented an empty X.509 certificate chain.")
            }
            capturedCertificate = chain[0]
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private class PinnedX509TrustManager(
        private val expectedPin: ParsedPin?,
    ) : X509TrustManager {
        @Volatile
        var rejection: HandshakeRejection? = null
            private set

        override fun checkClientTrusted(
            chain: Array<out X509Certificate>?,
            authType: String?,
        ): Unit = throw CertificateException("Client certificate authentication is not used.")

        override fun checkServerTrusted(
            chain: Array<out X509Certificate>?,
            authType: String?,
        ) {
            if (chain.isNullOrEmpty()) {
                throw CertificateException("Server presented an empty X.509 certificate chain.")
            }
            val leaf = chain[0]
            val actualDigest = computeSha256InTrustManager(leaf)
            val actualInfo = toCertificateInfo(leaf, actualDigest)
            if (expectedPin == null) {
                rejection = HandshakeRejection.TofuRequired(actualInfo)
                throw CertificateException(
                    "First-use TOFU certificate approval required for ${actualInfo.sha256Fingerprint}.",
                )
            }
            if (!MessageDigest.isEqual(expectedPin.bytes, actualDigest)) {
                rejection =
                    HandshakeRejection.PinMismatch(
                        expectedPin = expectedPin.canonicalFingerprint,
                        actualCertificate = actualInfo,
                    )
                throw CertificateException(
                    "Server certificate SHA-256 ${actualInfo.sha256Fingerprint} does not match " +
                        "approved pin ${expectedPin.canonicalFingerprint}.",
                )
            }
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    companion object {
        const val DEFAULT_PROBE_TIMEOUT_MS: Int = 8_000
        const val DEFAULT_CONNECT_TIMEOUT_MS: Int = 10_000
        private const val MIN_TCP_PORT = 1
        private const val MAX_TCP_PORT = 65_535
        private const val SSL_CONTEXT_PROTOCOL = "TLS"
        private const val PROTOCOL_TLS_1_3 = "TLSv1.3"
        private const val PROTOCOL_TLS_1_2 = "TLSv1.2"
        private const val SHA256_ALGORITHM = "SHA-256"

        fun toCertificateInfo(certificate: X509Certificate): ServerCertificateInfo {
            val digest = computeSha256(certificate)
            return toCertificateInfo(certificate, digest)
        }

        private fun toCertificateInfo(
            certificate: X509Certificate,
            sha256Digest: ByteArray,
        ): ServerCertificateInfo =
            ServerCertificateInfo(
                sha256Fingerprint = ServerCertificateInfo.formatSha256Fingerprint(sha256Digest),
                subjectDn = certificate.subjectX500Principal.name,
                issuerDn = certificate.issuerX500Principal.name,
                notBeforeEpochMs = certificate.notBefore.time,
                notAfterEpochMs = certificate.notAfter.time,
            )

        private fun computeSha256(certificate: X509Certificate): ByteArray {
            try {
                return MessageDigest.getInstance(SHA256_ALGORITHM).digest(certificate.encoded)
            } catch (encodingError: CertificateEncodingException) {
                throw BambuLanException.ProtocolError(
                    "Failed to read encoded X.509 certificate bytes.",
                    encodingError,
                )
            }
        }

        private fun computeSha256InTrustManager(certificate: X509Certificate): ByteArray {
            try {
                return MessageDigest.getInstance(SHA256_ALGORITHM).digest(certificate.encoded)
            } catch (encodingError: CertificateEncodingException) {
                throw CertificateException("Failed to encode server X.509 certificate.", encodingError)
            }
        }

        internal fun closeQuietly(
            closeable: Closeable?,
            priorError: Throwable? = null,
        ): IOException? {
            if (closeable == null) {
                return null
            }
            return try {
                closeable.close()
                null
            } catch (closeError: IOException) {
                priorError?.addSuppressed(closeError)
                closeError
            }
        }
    }
}
