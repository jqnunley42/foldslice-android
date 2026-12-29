package com.foldslice.app.security

import com.foldslice.bambulan.BambuLanProtocolConstants
import com.foldslice.bambulan.model.PrinterConnectionMode
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.PredefinedAeadParameters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.security.GeneralSecurityException
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger

class TinkCredentialVaultTest {
    private class InMemoryVaultKeyValueStore : VaultKeyValueStore {
        private val values = linkedMapOf<String, String>()

        override fun getString(key: String): String? = values[key]

        override fun putString(key: String, value: String) {
            values[key] = value
        }

        override fun remove(key: String) {
            values.remove(key)
        }

        override fun clear() {
            values.clear()
        }

        fun snapshot(): Map<String, String> = values.toMap()
    }

    @Test
    fun roundTripEncryptsWithRealTinkAes256GcmAndHidesSecrets() {
        val store = InMemoryVaultKeyValueStore()
        val aead = generateRealAead()
        val resetCount = AtomicInteger(0)
        val vault =
            TinkCredentialVault(
                store = store,
                aeadProvider = { aead },
                clearKeysetOnReset = { resetCount.incrementAndGet() },
                logger = {},
            )

        val profile =
            SavedPrinterProfile(
                displayName = "H2C Studio",
                host = "192.168.10.42",
                serialNumber = "01P00A420000123",
                accessCode = "98765432",
                approvedCertSha256Pin = "AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99",
            )

        assertEquals(PrinterConnectionMode.CLOUD_SAFE, profile.connectionMode)
        assertEquals(BambuLanProtocolConstants.FTPS_IMPLICIT_TLS_PORT, profile.ftpsPort)
        assertEquals(BambuLanProtocolConstants.MQTTS_TLS_PORT, profile.mqttsPort)
        assertEquals("/cache", profile.uploadDirectory)

        vault.savePrinterProfile(profile)

        assertTrue(vault.hasSavedPrinterProfile())
        val rawStored = store.getString(TinkCredentialVault.PROFILE_CIPHERTEXT_KEY)
        assertNotNull(rawStored)
        val ciphertext = requireNotNull(rawStored)

        assertFalse("Ciphertext must not contain plaintext access code", ciphertext.contains(profile.accessCode))
        assertFalse("Ciphertext must not contain plaintext host IP", ciphertext.contains(profile.host))
        assertFalse("Ciphertext must not contain plaintext serial", ciphertext.contains(profile.serialNumber))
        assertFalse(
            "Ciphertext must not contain plaintext certificate pin",
            ciphertext.contains(requireNotNull(profile.approvedCertSha256Pin)),
        )
        assertNotEquals(profile.toString(), ciphertext)

        val loaded = vault.loadPrinterProfile()
        assertEquals(profile, loaded)
        assertEquals(0, resetCount.get())
        assertNull(vault.vaultResetNotice)
    }

    @Test
    fun savedProfileDefaultsToCloudSafeAndRedactsAccessCodeInToString() {
        val profile =
            SavedPrinterProfile(
                displayName = "X1C Workshop",
                host = "10.0.0.55",
                serialNumber = "00M09A123456789",
                accessCode = "13579246",
            )

        assertEquals(PrinterConnectionMode.CLOUD_SAFE, profile.connectionMode)
        assertFalse(profile.toString().contains(profile.accessCode))
        assertTrue(profile.toString().contains("<redacted>"))

        val lanConfig = profile.toBambuPrinterConfig()
        assertEquals(PrinterConnectionMode.CLOUD_SAFE, lanConfig.connectionMode)
        assertEquals(profile.host, lanConfig.host)
        assertEquals(profile.serialNumber, lanConfig.serialNumber)
        assertEquals(profile.accessCode, lanConfig.accessCode)
        assertFalse(lanConfig.toString().contains(profile.accessCode))
    }

    @Test
    fun clearPrinterProfileDeletesCiphertextWithoutResettingKeyset() {
        val store = InMemoryVaultKeyValueStore()
        val aead = generateRealAead()
        val resetCount = AtomicInteger(0)
        val vault =
            TinkCredentialVault(
                store = store,
                aeadProvider = { aead },
                clearKeysetOnReset = { resetCount.incrementAndGet() },
                logger = {},
            )

        vault.savePrinterProfile(sampleProfile())
        assertTrue(vault.hasSavedPrinterProfile())

        vault.clearPrinterProfile()
        assertFalse(vault.hasSavedPrinterProfile())
        assertNull(vault.loadPrinterProfile())
        assertEquals(0, resetCount.get())
        assertNull(vault.vaultResetNotice)
    }

    @Test
    fun emptyVaultLoadReturnsNullWithoutReset() {
        val store = InMemoryVaultKeyValueStore()
        val resetCount = AtomicInteger(0)
        val vault =
            TinkCredentialVault(
                store = store,
                aeadProvider = { throw AssertionError("Empty vault should not initialize AEAD") },
                clearKeysetOnReset = { resetCount.incrementAndGet() },
                logger = {},
            )

        assertNull(vault.loadPrinterProfile())
        assertEquals(0, resetCount.get())
        assertNull(vault.vaultResetNotice)
    }

    @Test
    fun tamperedCiphertextRecoversCleanlyAndSetsNotice() {
        val store = InMemoryVaultKeyValueStore()
        val aead = generateRealAead()
        val resetCount = AtomicInteger(0)
        val logs = mutableListOf<String>()
        val vault =
            TinkCredentialVault(
                store = store,
                aeadProvider = { aead },
                clearKeysetOnReset = { resetCount.incrementAndGet() },
                logger = { logs.add(it) },
            )

        val profile = sampleProfile()
        vault.savePrinterProfile(profile)

        val encoded = requireNotNull(store.getString(TinkCredentialVault.PROFILE_CIPHERTEXT_KEY))
        val tamperedBytes = Base64.getDecoder().decode(encoded)
        tamperedBytes[tamperedBytes.lastIndex] = (tamperedBytes.last().toInt() xor 0xFF).toByte()
        store.putString(
            TinkCredentialVault.PROFILE_CIPHERTEXT_KEY,
            Base64.getEncoder().encodeToString(tamperedBytes),
        )

        val recovered = vault.loadPrinterProfile()
        assertNull(recovered)
        assertTrue(store.snapshot().isEmpty())
        assertEquals(1, resetCount.get())
        assertNotNull(vault.vaultResetNotice)
        assertTrue(logs.isNotEmpty())
        assertFalse(logs.joinToString("\n").contains(profile.accessCode))

        val consumed = vault.consumeVaultResetNotice()
        assertNotNull(consumed)
        assertNull(vault.vaultResetNotice)

        vault.savePrinterProfile(profile)
        assertEquals(profile, vault.loadPrinterProfile())
    }

    @Test
    fun invalidBase64CiphertextRecoversCleanly() {
        val store = InMemoryVaultKeyValueStore()
        val aead = generateRealAead()
        val resetCount = AtomicInteger(0)
        val vault =
            TinkCredentialVault(
                store = store,
                aeadProvider = { aead },
                clearKeysetOnReset = { resetCount.incrementAndGet() },
                logger = {},
            )

        store.putString(TinkCredentialVault.PROFILE_CIPHERTEXT_KEY, "%%%NOT-VALID-BASE64%%%")
        assertNull(vault.loadPrinterProfile())
        assertTrue(store.snapshot().isEmpty())
        assertEquals(1, resetCount.get())
        assertNotNull(vault.vaultResetNotice)
    }

    @Test
    fun wrongAadCiphertextRecoversCleanly() {
        val store = InMemoryVaultKeyValueStore()
        val aead = generateRealAead()
        val resetCount = AtomicInteger(0)
        val vault =
            TinkCredentialVault(
                store = store,
                aeadProvider = { aead },
                clearKeysetOnReset = { resetCount.incrementAndGet() },
                logger = {},
            )

        val wrongAadCiphertext =
            aead.encrypt(
                """{"displayName":"X","host":"1.2.3.4","serialNumber":"S","accessCode":"1234"}""".toByteArray(),
                "wrong-aad-context".toByteArray(),
            )
        store.putString(
            TinkCredentialVault.PROFILE_CIPHERTEXT_KEY,
            Base64.getEncoder().encodeToString(wrongAadCiphertext),
        )

        assertNull(vault.loadPrinterProfile())
        assertTrue(store.snapshot().isEmpty())
        assertEquals(1, resetCount.get())
        assertNotNull(vault.vaultResetNotice)
    }

    @Test
    fun corruptDecryptedJsonRecoversCleanly() {
        val store = InMemoryVaultKeyValueStore()
        val aead = generateRealAead()
        val resetCount = AtomicInteger(0)
        val vault =
            TinkCredentialVault(
                store = store,
                aeadProvider = { aead },
                clearKeysetOnReset = { resetCount.incrementAndGet() },
                logger = {},
            )

        val corruptJsonBytes = aead.encrypt("{not-valid-json".toByteArray(), TinkCredentialVault.PROFILE_AAD_BYTES)
        store.putString(
            TinkCredentialVault.PROFILE_CIPHERTEXT_KEY,
            Base64.getEncoder().encodeToString(corruptJsonBytes),
        )

        assertNull(vault.loadPrinterProfile())
        assertTrue(store.snapshot().isEmpty())
        assertEquals(1, resetCount.get())
        assertNotNull(vault.vaultResetNotice)
    }

    @Test
    fun simulatedKeystoreKeyLossOnLoadRecoversAndAllowsResave() {
        val store = InMemoryVaultKeyValueStore()
        val originalAead = generateRealAead()
        val replacementAead = generateRealAead()
        val resetCount = AtomicInteger(0)
        var simulateKeyLoss = false

        val vault =
            TinkCredentialVault(
                store = store,
                aeadProvider = {
                    if (simulateKeyLoss) {
                        throw GeneralSecurityException("Simulated Android Keystore key permanently invalidated")
                    }
                    replacementAead
                },
                clearKeysetOnReset = {
                    resetCount.incrementAndGet()
                    simulateKeyLoss = false
                },
                logger = {},
            )

        // Pre-populate store with ciphertext encrypted under a now-lost keyset.
        val oldVault =
            TinkCredentialVault(
                store = store,
                aeadProvider = { originalAead },
                clearKeysetOnReset = {},
                logger = {},
            )
        val profile = sampleProfile()
        oldVault.savePrinterProfile(profile)

        simulateKeyLoss = true
        assertNull(vault.loadPrinterProfile())
        assertEquals(1, resetCount.get())
        assertTrue(store.snapshot().isEmpty())
        assertNotNull(vault.consumeVaultResetNotice())

        // Re-saving with fresh keyset must now succeed cleanly.
        vault.savePrinterProfile(profile)
        assertEquals(profile, vault.loadPrinterProfile())
    }

    @Test
    fun simulatedKeystoreKeyLossOnSaveResetsAndRetriesSuccessfully() {
        val store = InMemoryVaultKeyValueStore()
        val replacementAead = generateRealAead()
        val resetCount = AtomicInteger(0)
        var failNextProviderCall = true

        val vault =
            TinkCredentialVault(
                store = store,
                aeadProvider = {
                    if (failNextProviderCall) {
                        throw GeneralSecurityException("Simulated Keystore failure during save")
                    }
                    replacementAead
                },
                clearKeysetOnReset = {
                    resetCount.incrementAndGet()
                    failNextProviderCall = false
                },
                logger = {},
            )

        val profile = sampleProfile()
        vault.savePrinterProfile(profile)

        assertEquals(1, resetCount.get())
        assertNotNull(vault.vaultResetNotice)
        assertEquals(profile, vault.loadPrinterProfile())
    }

    @Test
    fun companionConfigEncryptsWithDistinctAadAndRedactsBearerToken() {
        val store = InMemoryVaultKeyValueStore()
        val aead = generateRealAead()
        val resetCount = AtomicInteger(0)
        val vault =
            TinkCredentialVault(
                store = store,
                aeadProvider = { aead },
                clearKeysetOnReset = { resetCount.incrementAndGet() },
                logger = {},
            )

        val printer = sampleProfile()
        val companion =
            SavedCompanionConfig(
                serverUrl = "https://cad.home.arpa:8443",
                bearerToken = "super-secret-companion-token-xyz",
            )
        assertFalse(companion.toString().contains(companion.bearerToken))
        assertTrue(companion.toString().contains("<redacted>"))

        vault.savePrinterProfile(printer)
        vault.saveCompanionConfig(companion)
        assertTrue(vault.hasSavedCompanionConfig())

        val rawCipher = requireNotNull(store.getString(TinkCredentialVault.COMPANION_CIPHERTEXT_KEY))
        assertFalse(rawCipher.contains(companion.bearerToken))
        assertFalse(rawCipher.contains(companion.serverUrl))
        assertEquals(companion, vault.loadCompanionConfig())

        // Clearing companion config preserves the saved printer profile and healthy keyset.
        vault.clearCompanionConfig()
        assertFalse(vault.hasSavedCompanionConfig())
        assertNull(vault.loadCompanionConfig())
        assertEquals(printer, vault.loadPrinterProfile())
        assertEquals(0, resetCount.get())

        // Swapping ciphertext between keys must fail GCM authentication due to distinct AAD.
        val printerCipher = requireNotNull(store.getString(TinkCredentialVault.PROFILE_CIPHERTEXT_KEY))
        store.putString(TinkCredentialVault.COMPANION_CIPHERTEXT_KEY, printerCipher)
        assertNull(vault.loadCompanionConfig())
        assertEquals(1, resetCount.get())
        assertNotNull(vault.vaultResetNotice)
    }

    private fun sampleProfile(): SavedPrinterProfile = SavedPrinterProfile(
        displayName = "Bambu H2C",
        host = "192.168.1.90",
        serialNumber = "01S00B998877665",
        accessCode = "24681357",
        approvedCertSha256Pin = "01:23:45:67:89:AB:CD:EF:01:23:45:67:89:AB:CD:EF:01:23:45:67:89:AB:CD:EF:01:23:45:67:89:AB:CD:EF",
        connectionMode = PrinterConnectionMode.CLOUD_SAFE,
    )

    companion object {
        @BeforeClass
        @JvmStatic
        fun registerTink() {
            AeadConfig.register()
        }

        private fun generateRealAead(): Aead {
            val handle = KeysetHandle.generateNew(PredefinedAeadParameters.AES256_GCM)
            return handle.getPrimitive(RegistryConfiguration.get(), Aead::class.java)
        }
    }
}
