package com.example.pavementquality.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import com.example.pavementquality.domain.security.AesGcmVault
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * Provedor de chave criptográfica protegida pelo hardware/TEE do Android Keystore (Capacidade 9).
 *
 * A chave AES-256 nunca é exportada para a memória em texto claro do aplicativo nem gravada em
 * SharedPreferences; operações de cifra ocorrem via handle opaco no AndroidKeyStore.
 */
object KeystoreKeyProvider {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "pavement_quality_aes256_gcm_v1"

    fun createVault(): Pair<AesGcmVault, String> {
        return try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existingKey = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
            val secretKey = existingKey ?: generateKeystoreKey()
            Pair(AesGcmVault(secretKey, isKeystoreBacked = true), "AndroidKeyStore ($KEY_ALIAS, AES-256-GCM)")
        } catch (t: Throwable) {
            Log.w("KeystoreProvider", "Keystore indisponível neste ambiente, usando chave efêmera em RAM: ${t.message}")
            Pair(AesGcmVault(AesGcmVault.generateEphemeralKey256()), "Chave AES-256 em RAM (fallback ambiente sem TEE)")
        }
    }

    private fun generateKeystoreKey(): SecretKey {
        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }
}
