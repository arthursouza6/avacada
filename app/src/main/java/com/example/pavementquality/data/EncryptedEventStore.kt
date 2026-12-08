package com.example.pavementquality.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.example.pavementquality.domain.security.AesGcmVault
import com.example.pavementquality.domain.security.EncryptedEventInspectionRow
import com.example.pavementquality.domain.security.EventSensitivityCodec
import com.example.pavementquality.domain.security.StoredPavementEvent
import com.example.pavementquality.domain.security.Vault

/**
 * Capacidade 9 — Persistência Local em SQLiteOpenHelper com Campos Sensíveis Cifrados
 * Individualmente via AesGcmVault + chave protegida no Android Keystore (Decisão 6.5 da rubrica).
 *
 * O que fica em claro (não identificável / operacional):
 *   timestamp_ms, node_id, severity, chi2, peak_az, speed_mps, fused_nodes
 * O que é obrigatoriamente cifrado com IV aleatório por registro:
 *   enc_sensitive_blob = AES-256-GCM({lat, lon, note, engine})
 */
class EncryptedEventStore(
    context: Context,
    private val vault: Vault,
    dbName: String = DATABASE_NAME
) : SQLiteOpenHelper(context, dbName, null, DATABASE_VERSION) {

    private val codec = EventSensitivityCodec(vault)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_EVENTS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                timestamp_ms INTEGER NOT NULL,
                node_id TEXT NOT NULL,
                severity TEXT NOT NULL,
                chi2 REAL NOT NULL,
                peak_az REAL NOT NULL,
                speed_mps REAL NOT NULL,
                fused_nodes INTEGER NOT NULL DEFAULT 1,
                enc_sensitive_blob BLOB NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS $TABLE_EVENTS")
        onCreate(db)
    }

    @Synchronized
    fun insertEvent(event: StoredPavementEvent): Long {
        val blob = codec.encodeSensitivePayload(
            latitude = event.latitude,
            longitude = event.longitude,
            note = event.note,
            engineUsed = event.engineUsed
        )
        val cv = ContentValues().apply {
            put("timestamp_ms", event.timestampMs)
            put("node_id", event.nodeId)
            put("severity", event.severity)
            put("chi2", event.chi2)
            put("peak_az", event.peakAz)
            put("speed_mps", event.speedMps)
            put("fused_nodes", event.fusedNodesCount)
            put("enc_sensitive_blob", blob)
        }
        return writableDatabase.insertOrThrow(TABLE_EVENTS, null, cv)
    }

    /**
     * Lê apenas a visão cifrada crua (sem decifrar), provando que coordenadas GPS e notas
     * estão protegidas em repouso com IV variável por linha.
     */
    @Synchronized
    fun readRawEncryptedRows(limit: Int = 20): List<EncryptedEventInspectionRow> {
        val list = mutableListOf<EncryptedEventInspectionRow>()
        val cursor = readableDatabase.rawQuery(
            "SELECT id, timestamp_ms, node_id, severity, chi2, fused_nodes, enc_sensitive_blob FROM $TABLE_EVENTS ORDER BY id DESC LIMIT ?",
            arrayOf(limit.toString())
        )
        cursor.use { c ->
            while (c.moveToNext()) {
                val blob = c.getBlob(6)
                list.add(
                    EncryptedEventInspectionRow(
                        id = c.getLong(0),
                        timestampMs = c.getLong(1),
                        nodeId = c.getString(2),
                        severity = c.getString(3),
                        chi2 = c.getFloat(4),
                        fusedNodesCount = c.getInt(5),
                        ivHex = AesGcmVault.extractIvHex(blob),
                        cipherSizeBytes = blob.size,
                        cipherPreviewHex = AesGcmVault.toHexPreview(blob, 28)
                    )
                )
            }
        }
        return list
    }

    /**
     * Lê e decifra eventos armazenados usando o Vault vinculado ao Android Keystore.
     */
    @Synchronized
    fun readDecryptedEvents(limit: Int = 20): List<StoredPavementEvent> {
        val list = mutableListOf<StoredPavementEvent>()
        val cursor = readableDatabase.rawQuery(
            "SELECT id, timestamp_ms, node_id, severity, chi2, peak_az, speed_mps, fused_nodes, enc_sensitive_blob FROM $TABLE_EVENTS ORDER BY id DESC LIMIT ?",
            arrayOf(limit.toString())
        )
        cursor.use { c ->
            while (c.moveToNext()) {
                val blob = c.getBlob(8)
                val sensitive = codec.decodeSensitivePayload(blob)
                list.add(
                    StoredPavementEvent(
                        id = c.getLong(0),
                        timestampMs = c.getLong(1),
                        nodeId = c.getString(2),
                        severity = c.getString(3),
                        chi2 = c.getFloat(4),
                        peakAz = c.getFloat(5),
                        speedMps = c.getFloat(6),
                        fusedNodesCount = c.getInt(7),
                        latitude = sensitive.latitude,
                        longitude = sensitive.longitude,
                        note = sensitive.note,
                        engineUsed = sensitive.engineUsed,
                        ivHex = AesGcmVault.extractIvHex(blob),
                        cipherPreviewHex = AesGcmVault.toHexPreview(blob, 28)
                    )
                )
            }
        }
        return list
    }

    @Synchronized
    fun countEvents(): Long {
        val cursor = readableDatabase.rawQuery("SELECT COUNT(*) FROM $TABLE_EVENTS", null)
        return cursor.use { if (it.moveToFirst()) it.getLong(0) else 0L }
    }

    companion object {
        private const val DATABASE_NAME = "pavement_events_encrypted.db"
        private const val DATABASE_VERSION = 1
        private const val TABLE_EVENTS = "pavement_events"
    }
}
