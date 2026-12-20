package io.opensky.android.providers

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import io.opensky.android.core.DiagnosticsLog
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Hardware-backed Android Keystore AES-256-GCM secret vault (AI-4: keys are always encrypted
 * by the OS; never stored in plaintext SharedPreferences).
 * Custom server keys are cryptographically bound to their normalized base URL so editing
 * the URL can never leak a key to another host.
 */
interface KeyCrypto {
    fun isAvailable(): Boolean
    fun encrypt(plaintext: String): String
    fun decrypt(ciphertextBase64: String): String
}

class AesGcmCrypto(
    private val secretKeyProvider: () -> SecretKey
) : KeyCrypto {
    companion object {
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_LENGTH = 12
        private const val TAG_BITS = 128
    }

    private val random = SecureRandom()

    override fun isAvailable(): Boolean = try {
        secretKeyProvider()
        true
    } catch (_: Exception) {
        false
    }

    override fun encrypt(plaintext: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val iv = ByteArray(IV_LENGTH).also { random.nextBytes(it) }
        cipher.init(Cipher.ENCRYPT_MODE, secretKeyProvider(), GCMParameterSpec(TAG_BITS, iv))
        val encrypted = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(iv.size + encrypted.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
        return Base64.getEncoder().encodeToString(combined)
    }

    override fun decrypt(ciphertextBase64: String): String {
        val combined = Base64.getDecoder().decode(ciphertextBase64)
        require(combined.size > IV_LENGTH) { "Corrupted encrypted credential" }
        val iv = combined.copyOfRange(0, IV_LENGTH)
        val payload = combined.copyOfRange(IV_LENGTH, combined.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKeyProvider(), GCMParameterSpec(TAG_BITS, iv))
        return String(cipher.doFinal(payload), Charsets.UTF_8)
    }
}

object AndroidKeystoreCrypto {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "opensky_vault_aes256_gcm_v1"

    fun create(): KeyCrypto = AesGcmCrypto { getOrCreateKey() }

    @Synchronized
    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        gen.init(spec)
        return gen.generateKey()
    }
}

interface SecretStorage {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun remove(key: String)
}

class SharedPrefsSecretStorage(private val prefs: SharedPreferences) : SecretStorage {
    override fun getString(key: String): String? = prefs.getString(key, null)
    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }
    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }
}

class SecureKeyVault(
    private val storage: SecretStorage,
    private val crypto: KeyCrypto
) {
    companion object {
        private const val VAULT_PREFS = "opensky_secure_vault_v1"

        fun create(context: Context): SecureKeyVault {
            val prefs = context.applicationContext.getSharedPreferences(VAULT_PREFS, Context.MODE_PRIVATE)
            return SecureKeyVault(SharedPrefsSecretStorage(prefs), AndroidKeystoreCrypto.create())
        }
    }

    private val presenceCache = ConcurrentHashMap<String, Boolean>()

    private fun cacheKey(slot: String, customBaseUrl: String?): String =
        if (slot == ProviderId.CUSTOM.keySlot) "$slot:${customBaseUrl.orEmpty()}" else slot

    fun isEncryptionAvailable(): Boolean = crypto.isAvailable()

    fun saveKey(provider: ProviderId, key: String, customBaseUrl: String? = null) {
        val slot = provider.keySlot ?: return
        val clean = ProviderCatalog.sanitizeKeyInput(key)
        ProviderCatalog.validateKeyForProvider(provider, clean)
        if (clean.isEmpty()) {
            storage.remove(slot)
            presenceCache.keys.removeIf { it == slot || it.startsWith("$slot:") }
            return
        }
        val payload = if (provider == ProviderId.CUSTOM) {
            val root = GatewayUrlValidator.normalizeBaseUrl(customBaseUrl)
            "$root\n$clean"
        } else {
            clean
        }
        val encrypted = try {
            crypto.encrypt(payload)
        } catch (e: Exception) {
            DiagnosticsLog.record("VAULT", "Keystore encrypt unavailable: ${e.javaClass.simpleName}")
            throw IllegalStateException("Device keystore encryption is unavailable. Refusing to store key in plaintext.")
        }
        storage.putString(slot, encrypted)
        presenceCache.keys.removeIf { it == slot || it.startsWith("$slot:") }
        val normalizedUrl = if (provider == ProviderId.CUSTOM) GatewayUrlValidator.normalizeBaseUrl(customBaseUrl) else null
        presenceCache[cacheKey(slot, normalizedUrl)] = true
    }

    fun readKey(provider: ProviderId, customBaseUrl: String? = null): String {
        val slot = provider.keySlot ?: return ""
        val encoded = storage.getString(slot) ?: return ""
        return try {
            val plain = crypto.decrypt(encoded)
            if (provider == ProviderId.CUSTOM) {
                val root = customBaseUrl?.let { GatewayUrlValidator.normalizeBaseUrl(it) } ?: return ""
                val prefix = "$root\n"
                if (plain.startsWith(prefix)) plain.removePrefix(prefix) else ""
            } else {
                plain
            }
        } catch (e: Exception) {
            DiagnosticsLog.record("VAULT", "Keystore decrypt failed for $slot: ${e.javaClass.simpleName}")
            ""
        }
    }

    fun hasKey(provider: ProviderId, customBaseUrl: String? = null): Boolean {
        val slot = provider.keySlot ?: return false
        val encoded = storage.getString(slot)
        if (encoded.isNullOrEmpty()) return false
        val normalizedUrl = if (provider == ProviderId.CUSTOM) {
            try { customBaseUrl?.let { GatewayUrlValidator.normalizeBaseUrl(it) } } catch (_: Exception) { null }
        } else null
        val ck = cacheKey(slot, normalizedUrl)
        return presenceCache.getOrPut(ck) {
            if (provider == ProviderId.CUSTOM) {
                readKey(provider, normalizedUrl).isNotEmpty()
            } else {
                // Non-empty encrypted blob in prefs avoids hitting TEE/StrongBox on the main thread
                // during UI renders; decryption still validates on actual use.
                true
            }
        }
    }

    fun deleteKey(provider: ProviderId) {
        val slot = provider.keySlot ?: return
        storage.remove(slot)
        presenceCache.keys.removeIf { it == slot || it.startsWith("$slot:") }
    }
}
