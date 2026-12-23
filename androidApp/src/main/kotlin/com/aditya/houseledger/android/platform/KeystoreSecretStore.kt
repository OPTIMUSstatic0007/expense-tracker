package com.aditya.houseledger.android.platform

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.aditya.houseledger.platform.SecretStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.secretStore by preferencesDataStore(name = "secrets")

/**
 * Secrets in DataStore, encrypted with an AES-GCM key that never leaves Android Keystore. After a move to another phone
 * the copied values can't be decrypted there; [get] then returns null, as if nothing had been stored.
 */
class KeystoreSecretStore(context: Context) : SecretStore {
    private val store = context.applicationContext.secretStore

    override suspend fun get(key: String): CharArray? = withContext(Dispatchers.IO) {
        val stored = store.data.first()[stringPreferencesKey(key)] ?: return@withContext null
        try {
            val bytes = Base64.decode(stored, Base64.NO_WRAP)
            if (bytes.size <= IV_LEN) return@withContext null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, bytes, 0, IV_LEN))
            cipher.updateAAD(key.encodeToByteArray())
            val plain = cipher.doFinal(bytes, IV_LEN, bytes.size - IV_LEN)
            try {
                val chars = Charsets.UTF_8.decode(ByteBuffer.wrap(plain))
                CharArray(chars.remaining()).also { chars.get(it) }
            } finally {
                plain.fill(0)
            }
        } catch (e: GeneralSecurityException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    override suspend fun put(key: String, value: CharArray) {
        withContext(Dispatchers.IO) {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey())
            cipher.updateAAD(key.encodeToByteArray())
            val sealed = cipher.iv + cipher.doFinal(value.concatToString().encodeToByteArray())
            store.edit { it[stringPreferencesKey(key)] = Base64.encodeToString(sealed, Base64.NO_WRAP) }
        }
    }

    override suspend fun remove(key: String) {
        store.edit { it.remove(stringPreferencesKey(key)) }
    }

    private fun secretKey(): SecretKey = synchronized(LOCK) {
        val keystore = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (keystore.getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val ALIAS = "houseledger.secrets"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_LEN = 12
        val LOCK = Any()
    }
}
