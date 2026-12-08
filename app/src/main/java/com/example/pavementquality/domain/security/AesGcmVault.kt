package com.example.pavementquality.domain.security

import android.util.Base64
import com.example.pavementquality.domain.DomainConstraintException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Capacidade 9 — Cifra Autenticada AES-GCM com IV variável de 12 bytes e Tag de 128 bits.
 *
 * Formato do blob cifrado:
 *   [ IV (12 bytes aleatórios) || Ciphertext + Tag GCM (16 bytes) ]
 *
 * Suporta:
 * 1. `AesGcmVault(key: ByteArray)` — compatível com testes JVM unitários (chave 128/192/256 bits).
 * 2. `AesGcmVault(secretKey: SecretKey, isKeystoreBacked: Boolean)` — chave gerida pelo Android Keystore
 *    (onde o próprio hardware/Keystore gera o IV aleatório em ENCRYPT_MODE para garantir unicidade).
 */
class AesGcmVault : Vault {

    private val secretKey: SecretKey
    private val isKeystoreBacked: Boolean
    private val secureRandom = SecureRandom()

    constructor(key: ByteArray) {
        if (key.size != 16 && key.size != 24 && key.size != 32) {
            throw DomainConstraintException("Chave AES inválida: ${key.size} bytes (esperado 16, 24 ou 32)")
        }
        this.secretKey = SecretKeySpec(key.copyOf(), ALGORITHM_AES)
        this.isKeystoreBacked = false
    }

    constructor(secretKey: SecretKey, isKeystoreBacked: Boolean = true) {
        this.secretKey = secretKey
        this.isKeystoreBacked = isKeystoreBacked
    }

    @Throws(Exception::class)
    override fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val iv: ByteArray

        if (isKeystoreBacked) {
            // Android Keystore com randomizedEncryptionRequired=true gera IV aleatório próprio no enclave
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            iv = cipher.iv
        } else {
            iv = ByteArray(IV_LENGTH_BYTES)
            secureRandom.nextBytes(iv)
            val spec = GCMParameterSpec(TAG_LENGTH_BITS, iv)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, spec)
        }

        if (iv == null || iv.size != IV_LENGTH_BYTES) {
            throw IllegalStateException("IV GCM inválido gerado na cifragem: ${iv?.size ?: 0} bytes")
        }

        val encrypted = cipher.doFinal(plain)
        val output = ByteArray(IV_LENGTH_BYTES + encrypted.size)
        System.arraycopy(iv, 0, output, 0, IV_LENGTH_BYTES)
        System.arraycopy(encrypted, 0, output, IV_LENGTH_BYTES, encrypted.size)
        return output
    }

    @Throws(Exception::class)
    override fun decrypt(cipherWithIv: ByteArray): ByteArray {
        if (cipherWithIv.size <= IV_LENGTH_BYTES + (TAG_LENGTH_BITS / 8)) {
            throw IllegalArgumentException("Payload cifrado curto demais ou corrompido (${cipherWithIv.size} bytes)")
        }

        val iv = cipherWithIv.copyOfRange(0, IV_LENGTH_BYTES)
        val cipherBytes = cipherWithIv.copyOfRange(IV_LENGTH_BYTES, cipherWithIv.size)

        val cipher = Cipher.getInstance(TRANSFORMATION)
        val spec = GCMParameterSpec(TAG_LENGTH_BITS, iv)
        cipher.init(Cipher.DECRYPT_MODE, secretKey, spec)
        return cipher.doFinal(cipherBytes)
    }

    @Throws(Exception::class)
    fun encryptUtf8(plainText: String): ByteArray = encrypt(plainText.toByteArray(Charsets.UTF_8))

    @Throws(Exception::class)
    fun decryptUtf8(cipherWithIv: ByteArray): String = String(decrypt(cipherWithIv), Charsets.UTF_8)

    companion object {
        const val ALGORITHM_AES = "AES"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_LENGTH_BYTES = 12
        const val TAG_LENGTH_BITS = 128

        @JvmStatic
        fun extractIvHex(cipherWithIv: ByteArray): String {
            if (cipherWithIv.size < IV_LENGTH_BYTES) return ""
            return cipherWithIv.copyOfRange(0, IV_LENGTH_BYTES)
                .joinToString("") { "%02x".format(it) }
        }

        @JvmStatic
        fun toHexPreview(bytes: ByteArray, maxBytes: Int = 24): String {
            val slice = if (bytes.size > maxBytes) bytes.copyOfRange(0, maxBytes) else bytes
            val hex = slice.joinToString("") { "%02x".format(it) }
            return if (bytes.size > maxBytes) "$hex..." else hex
        }

        @JvmStatic
        fun generateEphemeralKey256(): ByteArray {
            val key = ByteArray(32)
            SecureRandom().nextBytes(key)
            return key
        }
    }
}
