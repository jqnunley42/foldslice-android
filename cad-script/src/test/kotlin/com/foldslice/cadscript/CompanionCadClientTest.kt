package com.foldslice.cadscript

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.cert.X509v3CertificateBuilder
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.net.InetAddress
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.Security
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.Date
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory

class CompanionCadClientTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val validAsciiStl =
        """
        solid freecad_box
          facet normal 0 0 -1
            outer loop
              vertex 0 0 0
              vertex 0 20 0
              vertex 20 20 0
            endloop
          endfacet
          facet normal 0 0 -1
            outer loop
              vertex 0 0 0
              vertex 20 20 0
              vertex 20 0 0
            endloop
          endfacet
          facet normal 0 0 1
            outer loop
              vertex 0 0 10
              vertex 20 20 10
              vertex 0 20 10
            endloop
          endfacet
          facet normal 0 0 1
            outer loop
              vertex 0 0 10
              vertex 20 0 10
              vertex 20 20 10
            endloop
          endfacet
        endsolid freecad_box
        """.trimIndent()

    @Test
    fun rejectsCleartextHttpEndpoint() {
        val error =
            runCatching {
                CompanionCadClient(
                    baseUrl = "http://192.168.1.50:8443",
                    bearerToken = "test-token",
                )
            }.exceptionOrNull()
        assertTrue(error is CadScriptException.SecurityPolicyViolation)
    }

    @Test
    fun requiresExplicitUserApprovalForFreeCadBeforeOpeningAnySocket() = runTest {
        val socketOpened = AtomicBoolean(false)
        val client =
            CompanionCadClient(
                baseUrl = "https://127.0.0.1:8443",
                bearerToken = "secret-bearer",
                tlsSocketConnector = { _, _, _ ->
                    socketOpened.set(true)
                    throw AssertionError("Socket must never open without user approval!")
                },
            )

        val error =
            runCatching {
                client.compile(
                    source = "import FreeCAD\nimport Part\n",
                    language = CadScriptLanguage.FREECAD_PYTHON,
                    outputStlFile = tempFolder.newFile("unapproved.stl"),
                    userApprovedExecution = false,
                )
            }.exceptionOrNull()

        assertTrue(error is CadScriptException.UserApprovalRequired)
        assertFalse(socketOpened.get())
    }

    @Test
    fun compilesFreeCadOverTlsWithBearerAuthAndParsesJsonStlResponse() = runTest {
        val tlsFixture = createSelfSignedTlsFixture()
        val capturedAuthHeader = AtomicReference<String>()
        val capturedBody = AtomicReference<String>()
        val encodedStl = Base64.getEncoder().encodeToString(validAsciiStl.toByteArray(Charsets.UTF_8))
        val jsonBody =
            """{"stlBase64":"$encodedStl","warnings":["Mesh repaired"],"diagnostics":[]}"""

        withTlsMockServer(
            serverSslContext = tlsFixture.serverContext,
            handler = { request ->
                capturedAuthHeader.set(request.headers["authorization"])
                capturedBody.set(request.body)
                assertEquals("POST", request.method)
                assertEquals("/compile", request.path)
                MockHttpResponse(status = 200, contentType = "application/json", body = jsonBody.toByteArray(Charsets.UTF_8))
            },
        ) { port ->
            val client =
                CompanionCadClient(
                    baseUrl = "https://127.0.0.1:$port",
                    bearerToken = "my-lan-secret-123",
                    sslSocketFactory = tlsFixture.clientContext.socketFactory,
                )
            val outputFile = tempFolder.newFile("freecad_box.stl")
            val result =
                client.compile(
                    source = "import FreeCAD\nimport Part\nbox = Part.makeBox(20, 20, 10)",
                    language = CadScriptLanguage.FREECAD_PYTHON,
                    outputStlFile = outputFile,
                    userApprovedExecution = true,
                )

            assertEquals("Bearer my-lan-secret-123", capturedAuthHeader.get())
            val reqJson = Json.parseToJsonElement(capturedBody.get()).jsonObject
            assertEquals("freecad_python", reqJson["language"]?.jsonPrimitive?.content)
            assertEquals(4, result.triangleCount)
            assertEquals(20.0, result.bounds.sizeX, 1e-4)
            assertEquals(20.0, result.bounds.sizeY, 1e-4)
            assertEquals(10.0, result.bounds.sizeZ, 1e-4)
            assertEquals(listOf("Mesh repaired"), result.warnings)
            assertTrue(outputFile.exists())
        }
    }

    @Test
    fun enforcesOutputByteCapAndMapsDiagnosticErrorsOverTls() = runTest {
        val tlsFixture = createSelfSignedTlsFixture()
        val rawOversized = validAsciiStl.toByteArray(Charsets.UTF_8)

        withTlsMockServer(
            serverSslContext = tlsFixture.serverContext,
            handler = { request ->
                if (request.body.contains("OVERSIZED")) {
                    MockHttpResponse(status = 200, contentType = "model/stl", body = rawOversized)
                } else {
                    val errJson =
                        """
                        {
                          "error": "FreeCAD runtime error",
                          "diagnostics": [{"line": 3, "column": 5, "isError": true, "message": "Part failure"}]
                        }
                        """.trimIndent()
                    MockHttpResponse(status = 422, contentType = "application/json", body = errJson.toByteArray(Charsets.UTF_8))
                }
            },
        ) { port ->
            val client =
                CompanionCadClient(
                    baseUrl = "https://127.0.0.1:$port",
                    bearerToken = "tok",
                    sslSocketFactory = tlsFixture.clientContext.socketFactory,
                    maxOutputBytes = 128L,
                )

            val capError =
                runCatching {
                    client.compile(
                        source = "import Part # OVERSIZED",
                        language = CadScriptLanguage.FREECAD_PYTHON,
                        outputStlFile = tempFolder.newFile("big.stl"),
                        userApprovedExecution = true,
                    )
                }.exceptionOrNull()
            assertTrue(capError is CadScriptException.OutputLimitExceeded)

            val diagError =
                runCatching {
                    client.compile(
                        source = "import Part\nbad()",
                        language = CadScriptLanguage.FREECAD_PYTHON,
                        outputStlFile = tempFolder.newFile("bad.stl"),
                        userApprovedExecution = true,
                    )
                }.exceptionOrNull()
            assertTrue(diagError is CadScriptException.CompileFailed)
            val failed = diagError as CadScriptException.CompileFailed
            assertEquals(1, failed.diagnostics.size)
            assertEquals(3, failed.diagnostics[0].line)
            assertEquals(5, failed.diagnostics[0].column)
            assertNotNull(failed.message)
        }
    }

    private data class TlsFixture(val serverContext: SSLContext, val clientContext: SSLContext)

    private data class MockHttpRequest(val method: String, val path: String, val headers: Map<String, String>, val body: String)

    private data class MockHttpResponse(val status: Int, val contentType: String, val body: ByteArray)

    private fun withTlsMockServer(
        serverSslContext: SSLContext,
        handler: (MockHttpRequest) -> MockHttpResponse,
        block: suspend (Int) -> Unit,
    ) = kotlinx.coroutines.runBlocking {
        val serverSocket = serverSslContext.serverSocketFactory.createServerSocket(
            0,
            4,
            InetAddress.getByName("127.0.0.1"),
        ) as SSLServerSocket
        serverSocket.enabledProtocols = arrayOf("TLSv1.3", "TLSv1.2").filter { it in serverSocket.supportedProtocols }.toTypedArray()
        val running = AtomicBoolean(true)
        val serverThread =
            Thread {
                while (running.get()) {
                    val accepted =
                        try {
                            serverSocket.accept() as SSLSocket
                        } catch (_: Exception) {
                            break
                        }
                    accepted.use { socket ->
                        val request = readRequest(BufferedInputStream(socket.inputStream))
                        val response = handler(request)
                        val reason = if (response.status == 200) "OK" else "Error"
                        val head =
                            "HTTP/1.1 ${response.status} $reason\r\n" +
                                "Content-Type: ${response.contentType}\r\n" +
                                "Content-Length: ${response.body.size}\r\n" +
                                "Connection: close\r\n\r\n"
                        socket.outputStream.write(head.toByteArray(Charsets.US_ASCII))
                        socket.outputStream.write(response.body)
                        socket.outputStream.flush()
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }
        try {
            block(serverSocket.localPort)
        } finally {
            running.set(false)
            serverSocket.close()
            serverThread.join(2_000L)
        }
    }

    private fun readRequest(input: BufferedInputStream): MockHttpRequest {
        val requestLine = readLine(input)
        val parts = requestLine.split(' ')
        val headers = mutableMapOf<String, String>()
        while (true) {
            val line = readLine(input)
            if (line.isEmpty()) {
                break
            }
            val idx = line.indexOf(':')
            if (idx > 0) {
                headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
            }
        }
        val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
        val bodyBytes = ByteArray(contentLength)
        var offset = 0
        while (offset < contentLength) {
            val read = input.read(bodyBytes, offset, contentLength - offset)
            if (read <= 0) break
            offset += read
        }
        return MockHttpRequest(
            method = parts[0],
            path = parts[1],
            headers = headers,
            body = String(bodyBytes, 0, offset, Charsets.UTF_8),
        )
    }

    private fun readLine(input: BufferedInputStream): String {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1 || b == '\n'.code) {
                break
            }
            if (b != '\r'.code) {
                out.write(b)
            }
        }
        return out.toString(Charsets.ISO_8859_1.name())
    }

    private fun createSelfSignedTlsFixture(): TlsFixture {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(BouncyCastleProvider())
        }
        val keyPair =
            KeyPairGenerator.getInstance("RSA").apply {
                initialize(2048, SecureRandom())
            }.generateKeyPair()
        val now = System.currentTimeMillis()
        val notBefore = Date(now - 60_000L)
        val notAfter = Date(now + 86_400_000L)
        val subject = X500Name("CN=127.0.0.1")
        val san =
            org.bouncycastle.asn1.x509.GeneralNames(
                org.bouncycastle.asn1.x509.GeneralName(
                    org.bouncycastle.asn1.x509.GeneralName.iPAddress,
                    "127.0.0.1",
                ),
            )
        val certBuilder =
            X509v3CertificateBuilder(
                subject,
                BigInteger.valueOf(now),
                notBefore,
                notAfter,
                subject,
                SubjectPublicKeyInfo.getInstance(keyPair.public.encoded),
            ).addExtension(org.bouncycastle.asn1.x509.Extension.subjectAlternativeName, false, san)
        val signer = JcaContentSignerBuilder("SHA256withRSA").setProvider("BC").build(keyPair.private)
        val cert: X509Certificate = JcaX509CertificateConverter().setProvider("BC").getCertificate(certBuilder.build(signer))

        val password = "changeit".toCharArray()
        val keyStore =
            KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null, password)
                setKeyEntry("server", keyPair.private, password, arrayOf(cert))
            }
        val kmf =
            KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
                init(keyStore, password)
            }
        val trustStore =
            KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null, password)
                setCertificateEntry("server-cert", cert)
            }
        val tmf =
            TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
                init(trustStore)
            }

        val serverContext = SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, SecureRandom()) }
        val clientContext = SSLContext.getInstance("TLS").apply { init(null, tmf.trustManagers, SecureRandom()) }
        return TlsFixture(serverContext = serverContext, clientContext = clientContext)
    }
}
