package com.example.image_back.data.settings

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.image_back.domain.ApiProfile
import java.io.IOException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.serverSettingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "server_settings",
)

interface TokenCipher {
    fun encrypt(plain: String): String
    fun decrypt(stored: String): String?
}

/**
 * AES-256-GCM with a non-exportable Android Keystore key. Only ciphertext and
 * a random IV reach DataStore; the token is never written to Room or logs.
 */
class KeystoreTokenCipher : TokenCipher {
    override fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val packed = cipher.iv + encrypted
        return PREFIX + Base64.encodeToString(packed, Base64.NO_WRAP)
    }

    override fun decrypt(stored: String): String? {
        if (!stored.startsWith(PREFIX)) return null
        return try {
            val packed = Base64.decode(stored.removePrefix(PREFIX), Base64.NO_WRAP)
            if (packed.size <= IV_BYTES) return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                getOrCreateKey(),
                GCMParameterSpec(TAG_BITS, packed.copyOfRange(0, IV_BYTES)),
            )
            String(cipher.doFinal(packed.copyOfRange(IV_BYTES, packed.size)), Charsets.UTF_8)
        } catch (_: Exception) {
            // A restored ciphertext without its device key, or a rotated key,
            // behaves like a missing token. The user must enter it again.
            null
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private companion object {
        const val KEY_ALIAS = "image_back_server_token_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val PREFIX = "v1:"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}

class SettingsStore(
    private val context: Context,
    private val cipher: TokenCipher = KeystoreTokenCipher(),
) {
    private val data: Flow<Preferences> = context.serverSettingsDataStore.data.catch { e ->
        if (e is IOException) emit(emptyPreferences()) else throw e
    }

    val serverBaseUrl: Flow<String?> = data.map { it[SERVER_URL] }
    val hasStoredToken: Flow<Boolean> = data.map { !it[ENCRYPTED_TOKEN].isNullOrBlank() }

    suspend fun currentProfile(): ApiProfile? {
        val prefs = data.first()
        val base = prefs[SERVER_URL]?.takeIf { it.isNotBlank() } ?: return null
        val encrypted = prefs[ENCRYPTED_TOKEN]?.takeIf { it.isNotBlank() } ?: return null
        val token = cipher.decrypt(encrypted)?.takeIf { it.isNotBlank() } ?: return null
        return ApiProfile(base, token)
    }

    /** Decrypts only for an in-flight connectivity test; never expose this to UI state. */
    suspend fun tokenForTestOrNull(): String? {
        val encrypted = data.first()[ENCRYPTED_TOKEN]?.takeIf { it.isNotBlank() } ?: return null
        return cipher.decrypt(encrypted)?.takeIf { it.isNotBlank() }
    }

    suspend fun currentBaseUrl(): String? = data.first()[SERVER_URL]?.takeIf { it.isNotBlank() }

    /**
     * Saves a tested address. A null [newToken] keeps the existing encrypted
     * token; a non-null value replaces it atomically with the address.
     */
    suspend fun saveTestedServer(baseUrl: String, newToken: String?) {
        val encrypted = newToken?.takeIf { it.isNotBlank() }?.let(cipher::encrypt)
        context.serverSettingsDataStore.edit { prefs ->
            prefs[SERVER_URL] = baseUrl
            if (encrypted != null) prefs[ENCRYPTED_TOKEN] = encrypted
        }
    }

    suspend fun clear() {
        context.serverSettingsDataStore.edit { it.clear() }
    }

    private companion object {
        val SERVER_URL = stringPreferencesKey("server_base_url")
        val ENCRYPTED_TOKEN = stringPreferencesKey("encrypted_access_token")
    }
}
