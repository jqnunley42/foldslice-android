package com.foldslice.bambulan

import com.foldslice.bambulan.model.ServerCertificateInfo
import com.foldslice.bambulan.tls.TofuTlsSocketConnector
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.math.BigInteger
import java.net.InetAddress
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.Security
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Date
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket

/**
 * Generates self-signed X.509 ECDSA certificates in memory using BouncyCastle for local loopback
 * TLS mock servers (zero external network access, zero checked-in keystores).
 */
internal object TestTlsCertificates {
    private const val EC_CURVE = "secp256r1"
    private const val SIGNATURE_ALGORITHM = "SHA256withECDSA"
    private const val KEY_ALIAS = "printer"
    private val KEY_STORE_PASSWORD = "test-password".toCharArray()
    private val RANDOM = SecureRandom()

    init {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(BouncyCastleProvider())
        }
    }

    data class GeneratedTlsIdentity(
        val certificate: X509Certificate,
        val info: ServerCertificateInfo,
        val sslContext: SSLContext,
    ) {
        fun openLoopbackServerSocket(): SSLServerSocket {
            val serverSocket =
                sslContext.serverSocketFactory.createServerSocket(
                    0,
                    16,
                    InetAddress.getLoopbackAddress(),
                ) as SSLServerSocket
            serverSocket.enabledProtocols =
                serverSocket.supportedProtocols
                    .filter { protocol -> protocol == "TLSv1.3" || protocol == "TLSv1.2" }
                    .toTypedArray()
            return serverSocket
        }
    }

    fun generatePrinterIdentity(commonName: String = "BambuLab-H2C-Mock"): GeneratedTlsIdentity {
        val keyPairGenerator = KeyPairGenerator.getInstance("EC", BouncyCastleProvider.PROVIDER_NAME)
        keyPairGenerator.initialize(ECGenParameterSpec(EC_CURVE), RANDOM)
        val keyPair = keyPairGenerator.generateKeyPair()

        val now = Instant.now()
        val subject = X500Name("CN=$commonName, O=FoldSlice Test")
        val serial = BigInteger(128, RANDOM).abs().add(BigInteger.ONE)
        val certBuilder =
            JcaX509v3CertificateBuilder(
                subject,
                serial,
                Date.from(now.minus(1, ChronoUnit.DAYS)),
                Date.from(now.plus(30, ChronoUnit.DAYS)),
                subject,
                keyPair.public,
            )
        val signer =
            JcaContentSignerBuilder(SIGNATURE_ALGORITHM)
                .setProvider(BouncyCastleProvider.PROVIDER_NAME)
                .build(keyPair.private)
        val certHolder = certBuilder.build(signer)
        val certificate =
            JcaX509CertificateConverter()
                .setProvider(BouncyCastleProvider.PROVIDER_NAME)
                .getCertificate(certHolder)

        val keyStore = KeyStore.getInstance(KeyStore.getDefaultType())
        keyStore.load(null, null)
        keyStore.setKeyEntry(KEY_ALIAS, keyPair.private, KEY_STORE_PASSWORD, arrayOf(certificate))

        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(keyStore, KEY_STORE_PASSWORD)

        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(kmf.keyManagers, null, RANDOM)

        return GeneratedTlsIdentity(
            certificate = certificate,
            info = TofuTlsSocketConnector.toCertificateInfo(certificate),
            sslContext = sslContext,
        )
    }
}
