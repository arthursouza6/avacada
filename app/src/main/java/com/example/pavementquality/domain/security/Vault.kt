package com.example.pavementquality.domain.security

/**
 * Contrato de cofre criptográfico autenticado (Capacidade 9 — GAT108).
 * Declara @Throws(Exception::class) para interoperabilidade estrita com testes Java/Kotlin.
 */
interface Vault {
    @Throws(Exception::class)
    fun encrypt(plain: ByteArray): ByteArray

    @Throws(Exception::class)
    fun decrypt(cipherWithIv: ByteArray): ByteArray
}
