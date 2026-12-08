package com.example.pavementquality.domain.security

import com.example.pavementquality.domain.agent.OutputValidator
import java.util.Locale

/**
 * Evento de pavimento estruturado antes da cifragem e após decifragem.
 */
data class StoredPavementEvent(
    val id: Long = 0L,
    val timestampMs: Long,
    val nodeId: String,
    val severity: String,
    val chi2: Float,
    val peakAz: Float,
    val speedMps: Float,
    val latitude: Double,
    val longitude: Double,
    val note: String,
    val engineUsed: String,
    val fusedNodesCount: Int = 1,
    val ivHex: String = "",
    val cipherPreviewHex: String = ""
)

/**
 * Representação crua inspecionável do banco SQLite (para evidenciar que nenhum dado sensível
 * de localização ou descrição textual é salvo em claro).
 */
data class EncryptedEventInspectionRow(
    val id: Long,
    val timestampMs: Long,
    val nodeId: String,
    val severity: String,
    val chi2: Float,
    val fusedNodesCount: Int,
    val ivHex: String,
    val cipherSizeBytes: Int,
    val cipherPreviewHex: String
)

/**
 * Codec puro em Kotlin (100% compatível com Android e testes JVM sem stubs) responsável por
 * serializar e cifrar individualmente os campos sensíveis (coordenadas GPS + nota/motor) usando o Vault AES-GCM.
 */
class EventSensitivityCodec(private val vault: Vault) {

    fun encodeSensitivePayload(
        latitude: Double,
        longitude: Double,
        note: String,
        engineUsed: String
    ): ByteArray {
        val safeNote = escapeJson(note)
        val safeEngine = escapeJson(engineUsed)
        val json = String.format(
            Locale.US,
            "{\"lat\":%.7f,\"lon\":%.7f,\"note\":\"%s\",\"engine\":\"%s\"}",
            latitude,
            longitude,
            safeNote,
            safeEngine
        )
        return vault.encrypt(json.toByteArray(Charsets.UTF_8))
    }

    data class SensitivePayload(
        val latitude: Double,
        val longitude: Double,
        val note: String,
        val engineUsed: String
    )

    fun decodeSensitivePayload(cipherWithIv: ByteArray): SensitivePayload {
        val plain = String(vault.decrypt(cipherWithIv), Charsets.UTF_8)
        val fields = OutputValidator.parseFlatJsonObject(plain)
            ?: throw IllegalArgumentException("Payload sensível decifrado inválido")
        val lat = (fields["lat"] as? Number)?.toDouble()
            ?: throw IllegalArgumentException("Campo lat ausente após decifragem")
        val lon = (fields["lon"] as? Number)?.toDouble()
            ?: throw IllegalArgumentException("Campo lon ausente após decifragem")
        return SensitivePayload(
            latitude = lat,
            longitude = lon,
            note = fields["note"] as? String ?: "",
            engineUsed = fields["engine"] as? String ?: "Unknown"
        )
    }

    companion object {
        fun escapeJson(value: String): String =
            value.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t")
    }
}
