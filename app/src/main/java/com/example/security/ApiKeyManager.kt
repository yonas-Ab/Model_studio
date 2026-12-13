package com.example.security

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class ApiKeyStatus(
    val hasKey: Boolean = false,
    val isRevoked: Boolean = false,
    val maskedPreview: String = "No active key",
    val keyBitLength: Int = 256
)

class ApiKeyManager(context: Context) {

    private val prefs = context.getSharedPreferences("sae_keystore_vault", Context.MODE_PRIVATE)
    private val secureRandom = SecureRandom()
    private val isRobolectricTestEnv = Build.FINGERPRINT.equals("robolectric", ignoreCase = true)

    private val _status = MutableStateFlow(ApiKeyStatus())
    val status: StateFlow<ApiKeyStatus> = _status.asStateFlow()

    init {
        runCatching { ensureActiveKeyExistsIfNeverRevoked() }
        runCatching { refreshStatus() }
    }

    @Synchronized
    fun ensureActiveKeyExistsIfNeverRevoked() {
        val revoked = prefs.getBoolean(KEY_REVOKED, false)
        val hasEncrypted = prefs.contains(KEY_CIPHERTEXT) && prefs.contains(KEY_IV)
        if (!revoked && !hasEncrypted) {
            runCatching { generateAndStoreNewKeyLocked() }
        }
    }

    @Synchronized
    fun regenerateKey(): String {
        return try {
            val newKey = generateAndStoreNewKeyLocked()
            refreshStatus()
            newKey
        } catch (_: Throwable) {
            // If existing AndroidKeyStore alias was invalidated by OS/lockscreen change, purge and retry once
            runCatching {
                if (!isRobolectricTestEnv) {
                    KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }.deleteEntry(KEY_ALIAS)
                }
            }
            val retried = generateAndStoreNewKeyLocked()
            refreshStatus()
            retried
        }
    }

    @Synchronized
    fun revokeKey() {
        prefs.edit()
            .remove(KEY_CIPHERTEXT)
            .remove(KEY_IV)
            .putBoolean(KEY_REVOKED, true)
            .apply()
        refreshStatus()
    }

    @Synchronized
    fun revealKeyAfterAuth(): String? {
        if (prefs.getBoolean(KEY_REVOKED, false)) return null
        return decryptStoredKeyLocked()
    }

    fun verifyBearerHeader(authHeader: String?): Boolean {
        if (authHeader.isNullOrBlank()) return false
        val prefix = "Bearer "
        if (!authHeader.startsWith(prefix, ignoreCase = true)) return false
        val presented = authHeader.substring(prefix.length).trim()
        if (presented.isEmpty()) return false
        val stored = synchronized(this) {
            if (prefs.getBoolean(KEY_REVOKED, false)) null else decryptStoredKeyLocked()
        } ?: return false
        return MessageDigest.isEqual(
            presented.toByteArray(StandardCharsets.UTF_8),
            stored.toByteArray(StandardCharsets.UTF_8)
        )
    }

    private fun refreshStatus() {
        val revoked = prefs.getBoolean(KEY_REVOKED, false)
        val decrypted = if (revoked) null else decryptStoredKeyLocked()
        _status.value = if (revoked || decrypted == null) {
            ApiKeyStatus(
                hasKey = false,
                isRevoked = revoked,
                maskedPreview = if (revoked) "Revoked — tap Regenerate" else "Unavailable",
                keyBitLength = 256
            )
        } else {
            val head = decrypted.take(10)
            val tail = decrypted.takeLast(4)
            ApiKeyStatus(
                hasKey = true,
                isRevoked = false,
                maskedPreview = "$head••••••••••••••••$tail",
                keyBitLength = 256
            )
        }
    }

    private fun generateAndStoreNewKeyLocked(): String {
        val rawBytes = ByteArray(32) // 256 bits of CSPRNG entropy
        secureRandom.nextBytes(rawBytes)
        val encoded = Base64.encodeToString(rawBytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        val keyString = "sae-sk-$encoded"

        val secretKey = getOrCreateAesKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val ciphertext = cipher.doFinal(keyString.toByteArray(StandardCharsets.UTF_8))
        val iv = cipher.iv

        prefs.edit()
            .putString(KEY_CIPHERTEXT, Base64.encodeToString(ciphertext, Base64.NO_WRAP))
            .putString(KEY_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
            .putBoolean(KEY_REVOKED, false)
            .apply()

        return keyString
    }

    private fun decryptStoredKeyLocked(): String? {
        val ctB64 = prefs.getString(KEY_CIPHERTEXT, null) ?: return null
        val ivB64 = prefs.getString(KEY_IV, null) ?: return null
        return try {
            val secretKey = getOrCreateAesKey()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            val spec = GCMParameterSpec(128, Base64.decode(ivB64, Base64.NO_WRAP))
            cipher.init(Cipher.DECRYPT_MODE, secretKey, spec)
            val plain = cipher.doFinal(Base64.decode(ctB64, Base64.NO_WRAP))
            String(plain, StandardCharsets.UTF_8)
        } catch (_: Throwable) {
            null
        }
    }

    private fun getOrCreateAesKey(): SecretKey {
        if (isRobolectricTestEnv) {
            robolectricSessionKey?.let { return it }
            val gen = KeyGenerator.getInstance("AES")
            gen.init(256, secureRandom)
            return gen.generateKey().also { robolectricSessionKey = it }
        }

        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "sae_api_key_aes_gcm_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_CIPHERTEXT = "enc_api_key"
        private const val KEY_IV = "enc_api_iv"
        private const val KEY_REVOKED = "key_revoked"
        @Volatile
        private var robolectricSessionKey: SecretKey? = null
    }
}
