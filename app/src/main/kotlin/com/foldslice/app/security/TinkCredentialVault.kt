package com.foldslice.app.security

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.core.content.edit
import com.foldslice.bambulan.BambuLanProtocolConstants
import com.foldslice.bambulan.model.BambuPrinterConfig
import com.foldslice.bambulan.model.PrinterConnectionMode
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.Base64

/**
 * Persisted LAN printer profile and TOFU certificate pin stored inside [TinkCredentialVault].
 *
 * Defaults to [PrinterConnectionMode.CLOUD_SAFE] so Bambu Handy cloud features remain connected
 * unless the user explicitly opts into LAN + Developer mode.
 */
@Serializable
data class SavedPrinterProfile(
    val displayName: String,
    val host: String,
    val serialNumber: String,
    val accessCode: String,
    val approvedCertSha256Pin: String? = null,
    val connectionMode: PrinterConnectionMode = PrinterConnectionMode.CLOUD_SAFE,
    val ftpsPort: Int = BambuLanProtocolConstants.FTPS_IMPLICIT_TLS_PORT,
    val mqttsPort: Int = BambuLanProtocolConstants.MQTTS_TLS_PORT,
    val uploadDirectory: String = DEFAULT_UPLOAD_DIRECTORY,
) {
    /**
     * Converts this stored profile into the `:bambu-lan` connection configuration.
     */
    fun toBambuPrinterConfig(): BambuPrinterConfig = BambuPrinterConfig(
        host = host,
        serialNumber = serialNumber,
        accessCode = accessCode,
        approvedCertSha256Pin = approvedCertSha256Pin,
        connectionMode = connectionMode,
        ftpsPort = ftpsPort,
        mqttsPort = mqttsPort,
        uploadDirectory = uploadDirectory,
    )

    override fun toString(): String = "SavedPrinterProfile(displayName=$displayName, host=$host, serialNumber=$serialNumber, " +
        "accessCode=<redacted>, approvedCertSha256Pin=$approvedCertSha256Pin, " +
        "connectionMode=$connectionMode, ftpsPort=$ftpsPort, mqttsPort=$mqttsPort, " +
        "uploadDirectory=$uploadDirectory)"

    companion object {
        const val DEFAULT_UPLOAD_DIRECTORY: String = "/cache"
    }
}

/**
 * Persisted HTTPS CAD companion server endpoint and bearer token stored inside
 * [TinkCredentialVault]. Redacts [bearerToken] in [toString].
 */
@Serializable
data class SavedCompanionConfig(val serverUrl: String, val bearerToken: String) {
    override fun toString(): String = "SavedCompanionConfig(serverUrl=$serverUrl, bearerToken=<redacted>)"
}

/**
 * Minimal key-value backing store abstraction enabling pure-JVM unit testing of
 * [TinkCredentialVault] with real Google Tink AEAD primitives.
 */
interface VaultKeyValueStore {
    fun getString(key: String): String?

    fun putString(key: String, value: String)

    fun remove(key: String)

    fun clear()
}

/**
 * Android [SharedPreferences] implementation of [VaultKeyValueStore].
 */
class SharedPreferencesVaultStore(private val preferences: SharedPreferences) : VaultKeyValueStore {
    override fun getString(key: String): String? = preferences.getString(key, null)

    override fun putString(key: String, value: String) {
        preferences.edit { putString(key, value) }
    }

    override fun remove(key: String) {
        preferences.edit { remove(key) }
    }

    override fun clear() {
        preferences.edit { clear() }
    }
}

/**
 * Encrypts and stores Bambu Lab LAN printer credentials using Google Tink `AES256_GCM` backed by
 * the Android Keystore (`android-keystore://foldslice_printer_vault_key`).
 *
 * Ciphertexts are bound with schema-versioned Associated Data (AAD). If the Android Keystore key
 * is invalidated or either the Tink keyset or stored ciphertext is corrupted, the vault resets
 * cleanly, exposes a user-facing notice via [vaultResetNotice], and never crashes the app.
 */
class TinkCredentialVault(
    private val store: VaultKeyValueStore,
    private val aeadProvider: () -> Aead,
    private val clearKeysetOnReset: () -> Unit,
    private val logger: (String) -> Unit = { message -> Log.w(LOG_TAG, message) },
) {
    private val lock = Any()
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    private var cachedAead: Aead? = null
    private var pendingResetNotice: String? = null

    /**
     * Non-null user-facing notice when the vault had to reset due to Keystore invalidation or
     * corrupted keyset/ciphertext data.
     */
    val vaultResetNotice: String?
        get() = synchronized(lock) { pendingResetNotice }

    /**
     * Returns and clears any pending [vaultResetNotice].
     */
    fun consumeVaultResetNotice(): String? = synchronized(lock) {
        val notice = pendingResetNotice
        pendingResetNotice = null
        notice
    }

    /**
     * Encrypts and persists [profile] with schema-bound AAD. If Keystore or keyset initialization
     * fails, resets the vault once and retries with a freshly initialized keyset.
     */
    fun savePrinterProfile(profile: SavedPrinterProfile) {
        saveEncryptedPayload(
            storageKey = PROFILE_CIPHERTEXT_KEY,
            plaintextBytes = json.encodeToString(profile).toByteArray(StandardCharsets.UTF_8),
            aadBytes = PROFILE_AAD_BYTES,
        )
    }

    /**
     * Decrypts and returns the saved printer profile, or `null` if none is stored or if recovery
     * reset was required due to Keystore invalidation or data corruption.
     */
    fun loadPrinterProfile(): SavedPrinterProfile? = loadEncryptedPayload(
        storageKey = PROFILE_CIPHERTEXT_KEY,
        aadBytes = PROFILE_AAD_BYTES,
    ) { payload -> json.decodeFromString<SavedPrinterProfile>(payload) }

    /**
     * Lightweight existence check that does not invoke Android Keystore decryption.
     */
    fun hasSavedPrinterProfile(): Boolean = synchronized(lock) {
        !store.getString(PROFILE_CIPHERTEXT_KEY).isNullOrBlank()
    }

    /**
     * Deletes the saved printer profile ciphertext while keeping the healthy Tink keyset intact.
     */
    fun clearPrinterProfile() {
        synchronized(lock) {
            store.remove(PROFILE_CIPHERTEXT_KEY)
        }
    }

    /**
     * Encrypts and persists [config] with schema-bound companion AAD.
     */
    fun saveCompanionConfig(config: SavedCompanionConfig) {
        saveEncryptedPayload(
            storageKey = COMPANION_CIPHERTEXT_KEY,
            plaintextBytes = json.encodeToString(config).toByteArray(StandardCharsets.UTF_8),
            aadBytes = COMPANION_AAD_BYTES,
        )
    }

    /**
     * Decrypts and returns the saved CAD companion config, or `null` if absent or reset on error.
     */
    fun loadCompanionConfig(): SavedCompanionConfig? = loadEncryptedPayload(
        storageKey = COMPANION_CIPHERTEXT_KEY,
        aadBytes = COMPANION_AAD_BYTES,
    ) { payload -> json.decodeFromString<SavedCompanionConfig>(payload) }

    /**
     * Lightweight existence check for a saved companion configuration without touching Keystore.
     */
    fun hasSavedCompanionConfig(): Boolean = synchronized(lock) {
        !store.getString(COMPANION_CIPHERTEXT_KEY).isNullOrBlank()
    }

    /**
     * Deletes the saved CAD companion configuration while keeping the Tink keyset and printer profile intact.
     */
    fun clearCompanionConfig() {
        synchronized(lock) {
            store.remove(COMPANION_CIPHERTEXT_KEY)
        }
    }

    private fun saveEncryptedPayload(storageKey: String, plaintextBytes: ByteArray, aadBytes: ByteArray) {
        synchronized(lock) {
            val encryptedBase64 =
                try {
                    encryptToBase64(acquireAeadLocked(), plaintextBytes, aadBytes)
                } catch (firstError: GeneralSecurityException) {
                    logger("Credential vault reset during save after ${firstError.javaClass.simpleName}.")
                    resetVaultLocked(KEYSTORE_RESET_NOTICE)
                    encryptAfterResetOrThrow(plaintextBytes, aadBytes)
                } catch (firstError: IllegalArgumentException) {
                    logger("Credential vault reset during save after ${firstError.javaClass.simpleName}.")
                    resetVaultLocked(KEYSTORE_RESET_NOTICE)
                    encryptAfterResetOrThrow(plaintextBytes, aadBytes)
                } catch (firstError: IOException) {
                    logger("Credential vault reset during save after ${firstError.javaClass.simpleName}.")
                    resetVaultLocked(KEYSTORE_RESET_NOTICE)
                    encryptAfterResetOrThrow(plaintextBytes, aadBytes)
                }
            store.putString(storageKey, encryptedBase64)
        }
    }

    private fun <T> loadEncryptedPayload(storageKey: String, aadBytes: ByteArray, decode: (String) -> T): T? = synchronized(lock) {
        val encoded = store.getString(storageKey)
        if (encoded.isNullOrBlank()) {
            return@synchronized null
        }
        try {
            val ciphertextBytes = Base64.getDecoder().decode(encoded)
            val plaintextBytes = acquireAeadLocked().decrypt(ciphertextBytes, aadBytes)
            val payload = String(plaintextBytes, StandardCharsets.UTF_8)
            decode(payload)
        } catch (error: GeneralSecurityException) {
            logger("Credential vault reset during load after ${error.javaClass.simpleName}.")
            resetVaultLocked(CORRUPTED_VAULT_NOTICE)
            null
        } catch (error: SerializationException) {
            logger("Credential vault reset during load after ${error.javaClass.simpleName}.")
            resetVaultLocked(CORRUPTED_VAULT_NOTICE)
            null
        } catch (error: IllegalArgumentException) {
            logger("Credential vault reset during load after ${error.javaClass.simpleName}.")
            resetVaultLocked(CORRUPTED_VAULT_NOTICE)
            null
        } catch (error: IOException) {
            logger("Credential vault reset during load after ${error.javaClass.simpleName}.")
            resetVaultLocked(CORRUPTED_VAULT_NOTICE)
            null
        }
    }

    private fun acquireAeadLocked(): Aead = cachedAead ?: aeadProvider().also { freshAead ->
        cachedAead = freshAead
    }

    private fun encryptToBase64(aead: Aead, plaintextBytes: ByteArray, aadBytes: ByteArray): String {
        val ciphertextBytes = aead.encrypt(plaintextBytes, aadBytes)
        return Base64.getEncoder().encodeToString(ciphertextBytes)
    }

    private fun encryptAfterResetOrThrow(plaintextBytes: ByteArray, aadBytes: ByteArray): String = try {
        encryptToBase64(acquireAeadLocked(), plaintextBytes, aadBytes)
    } catch (retryError: GeneralSecurityException) {
        throw IllegalStateException(
            "Unable to re-initialize printer credential vault (${retryError.javaClass.simpleName}).",
            retryError,
        )
    } catch (retryError: IllegalArgumentException) {
        throw IllegalStateException(
            "Unable to re-initialize printer credential vault (${retryError.javaClass.simpleName}).",
            retryError,
        )
    } catch (retryError: IOException) {
        throw IllegalStateException(
            "Unable to re-initialize printer credential vault (${retryError.javaClass.simpleName}).",
            retryError,
        )
    }

    private fun resetVaultLocked(notice: String) {
        cachedAead = null
        clearKeysetOnReset()
        store.clear()
        pendingResetNotice = notice
    }

    companion object {
        const val KEYSET_NAME: String = "foldslice_master_keyset"
        const val KEYSET_PREFS_NAME: String = "foldslice_tink_keyset"
        const val VAULT_PREFS_NAME: String = "foldslice_printer_vault"
        const val MASTER_KEY_ALIAS: String = "foldslice_printer_vault_key"
        const val MASTER_KEY_URI: String = "android-keystore://$MASTER_KEY_ALIAS"
        const val PROFILE_CIPHERTEXT_KEY: String = "saved_printer_profile_v1"
        const val VAULT_AAD_CONTEXT: String = "foldslice:printer_vault:v1:saved_printer_profile"
        const val COMPANION_CIPHERTEXT_KEY: String = "saved_companion_config_v1"
        const val COMPANION_AAD_CONTEXT: String = "foldslice:printer_vault:v1:saved_companion_config"

        private const val LOG_TAG: String = "TinkCredentialVault"
        private const val ANDROID_KEYSTORE_PROVIDER: String = "AndroidKeyStore"
        private const val AES256_GCM_TEMPLATE: String = "AES256_GCM"

        private const val KEYSTORE_RESET_NOTICE: String =
            "Printer credential vault was reset because the encryption key could not be accessed. " +
                "Please re-save your printer LAN credentials."
        private const val CORRUPTED_VAULT_NOTICE: String =
            "Saved printer credentials could not be decrypted and were cleared for safety. " +
                "Please re-enter your printer LAN details."

        internal val PROFILE_AAD_BYTES: ByteArray = VAULT_AAD_CONTEXT.toByteArray(StandardCharsets.UTF_8)
        internal val COMPANION_AAD_BYTES: ByteArray = COMPANION_AAD_CONTEXT.toByteArray(StandardCharsets.UTF_8)

        /**
         * Creates an Android Keystore-backed [TinkCredentialVault] using Google Tink `AES256_GCM`.
         */
        fun create(context: Context): TinkCredentialVault {
            val appContext = context.applicationContext
            AeadConfig.register()
            val vaultPrefs = appContext.getSharedPreferences(VAULT_PREFS_NAME, Context.MODE_PRIVATE)
            val keysetPrefs = appContext.getSharedPreferences(KEYSET_PREFS_NAME, Context.MODE_PRIVATE)
            return TinkCredentialVault(
                store = SharedPreferencesVaultStore(vaultPrefs),
                aeadProvider = { createAndroidKeysetAead(appContext) },
                clearKeysetOnReset = {
                    keysetPrefs.edit { clear() }
                    deleteAndroidKeystoreMasterKey()
                },
            )
        }

        private fun createAndroidKeysetAead(context: Context): Aead {
            val keysetHandle =
                AndroidKeysetManager
                    .Builder()
                    .withSharedPref(context, KEYSET_NAME, KEYSET_PREFS_NAME)
                    .withKeyTemplate(KeyTemplates.get(AES256_GCM_TEMPLATE))
                    .withMasterKeyUri(MASTER_KEY_URI)
                    .build()
                    .keysetHandle
            return keysetHandle.getPrimitive(RegistryConfiguration.get(), Aead::class.java)
        }

        private fun deleteAndroidKeystoreMasterKey() {
            try {
                val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE_PROVIDER)
                keyStore.load(null)
                if (keyStore.containsAlias(MASTER_KEY_ALIAS)) {
                    keyStore.deleteEntry(MASTER_KEY_ALIAS)
                }
            } catch (error: GeneralSecurityException) {
                Log.w(LOG_TAG, "Unable to delete invalidated Android Keystore alias (${error.javaClass.simpleName}).")
            } catch (error: IOException) {
                Log.w(LOG_TAG, "I/O error deleting Android Keystore alias (${error.javaClass.simpleName}).")
            }
        }
    }
}
