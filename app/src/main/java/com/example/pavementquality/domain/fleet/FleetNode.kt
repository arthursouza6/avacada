package com.example.pavementquality.domain.fleet

import com.example.pavementquality.domain.DomainConstraintException
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Estado de sincronização de relógio de um nó par na frota (Capacidade 9).
 */
data class PeerSyncState(
    val nodeId: String,
    val endpoint: String,
    val clockOffsetMs: Long,
    val rttMs: Long,
    val syncCount: Int,
    val lastSeenMs: Long
)

/**
 * Observação de anomalia de pavimento emitida por um nó específico da frota.
 */
data class FleetPotholeObservation(
    val observationId: String,
    val nodeId: String,
    val rawTimestampMs: Long,
    val correctedTimestampMs: Long,
    val latitude: Double,
    val longitude: Double,
    val gpsAccuracyMeters: Float,
    val peakAz: Float,
    val chi2: Float,
    val severity: String
) {
    init {
        if (nodeId.isBlank()) throw DomainConstraintException("nodeId não pode ser vazio")
        if (latitude < -90.0 || latitude > 90.0) throw DomainConstraintException("Latitude inválida: $latitude")
        if (longitude < -180.0 || longitude > 180.0) throw DomainConstraintException("Longitude inválida: $longitude")
        if (gpsAccuracyMeters <= 0f) throw DomainConstraintException("Acurácia GPS inválida: $gpsAccuracyMeters")
    }
}

/**
 * Alerta único resultante da fusão espaço-temporal multi-nó após correção da deriva de relógio.
 */
data class FusedFleetAlert(
    val alertId: String,
    val fusedLatitude: Double,
    val fusedLongitude: Double,
    val correctedTimestampMs: Long,
    val rawTimestampSpreadMs: Long,
    val correctedTimestampSpreadMs: Long,
    val maxSpatialSpreadMeters: Double,
    val corroboratingNodes: List<String>,
    val maxPeakAz: Float,
    val maxChi2: Float,
    val fusedSeverity: String,
    val observationCount: Int
) {
    val isMultiNodeCorroborated: Boolean
        get() = corroboratingNodes.size >= 2
}

/**
 * Capacidade 9 — Nó de Frota e Estimador de Deriva de Relógio (Protocolo Cristian / SNTP 4 timestamps).
 *
 * Mantém `@JvmStatic fun estimateClockOffsetMs(t0, t1, t2, t3)` no `companion object` para
 * conformidade estrita com o contrato da disciplina (Seção 6.2 do edital GAT108).
 */
class FleetNode(val nodeId: String) {
    init {
        if (nodeId.isBlank()) throw DomainConstraintException("nodeId do FleetNode não pode ser vazio")
    }

    companion object {
        /**
         * Estima a deriva de relógio θ = (relógio_remoto - relógio_local) em milissegundos
         * a partir dos 4 instantes do aperto de mão SNTP:
         *   t0: envio da requisição (relógio local)
         *   t1: recebimento da requisição (relógio remoto)
         *   t2: envio da resposta (relógio remoto)
         *   t3: recebimento da resposta (relógio local)
         *
         * Fórmula: θ = ((t1 - t0) + (t2 - t3)) / 2
         * Logo, para trazer um timestamp remoto ao referencial local: t_local = t_remoto - θ.
         */
        @JvmStatic
        fun estimateClockOffsetMs(t0: Long, t1: Long, t2: Long, t3: Long): Long {
            return ((t1 - t0) + (t2 - t3)) / 2L
        }

        /**
         * Calcula o tempo de ida e volta descontando o processamento remoto: RTT = (t3 - t0) - (t2 - t1).
         */
        @JvmStatic
        fun computeRttMs(t0: Long, t1: Long, t2: Long, t3: Long): Long {
            return ((t3 - t0) - (t2 - t1)).coerceAtLeast(0L)
        }

        @JvmStatic
        fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val r = 6_371_000.0
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = sin(dLat / 2) * sin(dLat / 2) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
                sin(dLon / 2) * sin(dLon / 2)
            val c = 2 * atan2(sqrt(a), sqrt(1 - a))
            return r * c
        }

        @JvmStatic
        fun toLocalCorrectedTime(remoteTimestampMs: Long, estimatedOffsetMs: Long): Long {
            return remoteTimestampMs - estimatedOffsetMs
        }
    }
}
