package com.example.pavementquality.domain.agent

import com.example.pavementquality.domain.DomainConstraintException
import kotlin.math.abs

data class SemanticCacheMetrics(
    val hits: Long,
    val misses: Long,
    val currentSize: Int,
    val maxCapacity: Int
) {
    val totalLookups: Long get() = hits + misses
    val hitRate: Double get() = if (totalLookups > 0L) hits.toDouble() / totalLookups.toDouble() else 0.0
}

/**
 * Cache Semântico em memória constante O(1) (Anexo G.8 — Extensão nível Excelente).
 *
 * Quantiza a observação ciberfísica em uma chave semântica discreta (faixas de impacto, velocidade,
 * resíduo χ², qualidade do sensor, nível térmico e qualidade do trecho). Consultas semanticamente
 * equivalentes dentro do TTL são servidas diretamente do cache sem consumir inferência/prefill serial.
 */
class SemanticDecisionCache(
    private val capacity: Int = 128,
    private val ttlMs: Long = 5_000L
) {
    init {
        if (capacity <= 0) throw DomainConstraintException("Capacidade do cache semântico deve ser positiva")
        if (ttlMs <= 0L) throw DomainConstraintException("TTL do cache semântico deve ser positivo")
    }

    private data class CacheEntry(
        val toolCall: ToolCall,
        val engineName: String,
        val storedAtMs: Long
    )

    private val map = object : LinkedHashMap<String, CacheEntry>(capacity, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>?): Boolean {
            return size > capacity
        }
    }

    private var hits: Long = 0L
    private var misses: Long = 0L

    @Synchronized
    fun lookup(observation: AgentObservation, engineTag: String, nowMs: Long = observation.vibration.timestampMs): Pair<ToolCall, String>? {
        val key = buildSemanticKey(observation, engineTag)
        val entry = map[key]
        if (entry != null && (nowMs - entry.storedAtMs) in 0..ttlMs) {
            hits++
            return Pair(entry.toolCall, entry.engineName)
        }
        if (entry != null) {
            map.remove(key)
        }
        misses++
        return null
    }

    @Synchronized
    fun put(observation: AgentObservation, engineTag: String, toolCall: ToolCall, engineName: String, nowMs: Long = observation.vibration.timestampMs) {
        val key = buildSemanticKey(observation, engineTag)
        map[key] = CacheEntry(toolCall, engineName, nowMs)
    }

    @Synchronized
    fun metrics(): SemanticCacheMetrics = SemanticCacheMetrics(hits, misses, map.size, capacity)

    @Synchronized
    fun clear() {
        map.clear()
        hits = 0L
        misses = 0L
    }

    companion object {
        fun buildSemanticKey(obs: AgentObservation, engineTag: String): String {
            val azBucket = (abs(obs.vibration.zAcceleration) * 2f).toInt().coerceIn(0, 30)
            val peakBucket = (obs.recentPeakAbsAz * 2f).toInt().coerceIn(0, 30)
            val speedBucket = (obs.fix.speedMetersPerSecond / 3f).toInt().coerceIn(0, 15)
            val chi2Bucket = (obs.reconciled.normalizedResidual / 2f).toInt().coerceIn(0, 15)
            val gpsAccBucket = if (obs.fix.speedAccuracyMetersPerSecond > 2.5f) 0 else 1
            val segQual = obs.prediction?.matchedSegment?.quality?.ordinal ?: -1
            return "$engineTag|az=$azBucket|pk=$peakBucket|v=$speedBucket|c=$chi2Bucket|a=${obs.vibration.accuracy}|g=$gpsAccBucket|t=${obs.thermalState.level.ordinal}|s=$segQual"
        }
    }
}
