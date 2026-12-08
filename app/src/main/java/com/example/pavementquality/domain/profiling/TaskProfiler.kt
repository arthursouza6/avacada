package com.example.pavementquality.domain.profiling

import com.example.pavementquality.domain.DomainConstraintException
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * Estatísticas medidas de execução (C_i) e temporização de uma tarefa.
 * Capacidade 6 — Instrumentação e Escalonabilidade.
 */
data class TaskTimingStats(
    val taskId: String,
    val count: Long,
    val meanMs: Double,
    val stdDevMs: Double,
    val minMs: Double,
    val p50Ms: Double,
    val p95Ms: Double,
    val p99Ms: Double,
    val maxMs: Double,
    val expectedPeriodMs: Double,
    val meanInterArrivalMs: Double,
    val maxJitterMs: Double,
    val deadlineMs: Double,
    val deadlineMisses: Long
)

/**
 * Instrumentador thread-safe de baixa sobrecarga em memória constante O(1).
 *
 * Mantém:
 * - Estatísticas exatas de média e variância sobre TODO o histórico via algoritmo de Welford (O(1) de espaço).
 * - Janela circular de capacidade fixa para cálculo determinístico de percentis (P50, P95, P99).
 * - Medição de jitter de chegada (desvio em relação ao período nominal T_i) e contagem de deadline misses.
 */
class TaskProfiler(private val windowCapacity: Int = 2000) {

    init {
        if (windowCapacity <= 0) {
            throw DomainConstraintException("windowCapacity deve ser positivo: $windowCapacity")
        }
    }

    private class TaskAccumulator(
        val taskId: String,
        val expectedPeriodMs: Double,
        val deadlineMs: Double,
        val capacity: Int
    ) {
        var count: Long = 0L
        var meanMs: Double = 0.0
        var m2: Double = 0.0
        var minMs: Double = Double.POSITIVE_INFINITY
        var maxMs: Double = 0.0
        var deadlineMisses: Long = 0L

        var lastStartNanos: Long = -1L
        var arrivalCount: Long = 0L
        var meanInterArrivalMs: Double = 0.0
        var maxJitterMs: Double = 0.0

        private val ring = DoubleArray(capacity)
        private var ringSize: Int = 0
        private var ringHead: Int = 0

        fun record(durationMs: Double, startNanos: Long) {
            count++
            // Algoritmo de Welford para média e variância numericamente estáveis em O(1)
            val delta = durationMs - meanMs
            meanMs += delta / count
            val delta2 = durationMs - meanMs
            m2 += delta * delta2

            if (durationMs < minMs) minMs = durationMs
            if (durationMs > maxMs) maxMs = durationMs
            if (deadlineMs > 0.0 && durationMs > deadlineMs) {
                deadlineMisses++
            }

            // Buffer circular para percentis
            ring[ringHead] = durationMs
            ringHead = (ringHead + 1) % capacity
            if (ringSize < capacity) ringSize++

            // Jitter de período entre chegadas consecutivas
            if (lastStartNanos > 0L && startNanos >= lastStartNanos) {
                val interArrivalMs = (startNanos - lastStartNanos) / 1_000_000.0
                arrivalCount++
                meanInterArrivalMs += (interArrivalMs - meanInterArrivalMs) / arrivalCount
                if (expectedPeriodMs > 0.0) {
                    val jitter = abs(interArrivalMs - expectedPeriodMs)
                    if (jitter > maxJitterMs) maxJitterMs = jitter
                }
            }
            lastStartNanos = startNanos
        }

        fun snapshot(): TaskTimingStats {
            if (count == 0L) {
                return TaskTimingStats(
                    taskId = taskId,
                    count = 0L,
                    meanMs = 0.0,
                    stdDevMs = 0.0,
                    minMs = 0.0,
                    p50Ms = 0.0,
                    p95Ms = 0.0,
                    p99Ms = 0.0,
                    maxMs = 0.0,
                    expectedPeriodMs = expectedPeriodMs,
                    meanInterArrivalMs = 0.0,
                    maxJitterMs = 0.0,
                    deadlineMs = deadlineMs,
                    deadlineMisses = 0L
                )
            }

            val variance = if (count > 1L) m2 / (count - 1L) else 0.0
            val stdDev = sqrt(variance.coerceAtLeast(0.0))

            val sorted = DoubleArray(ringSize)
            for (i in 0 until ringSize) {
                sorted[i] = ring[i]
            }
            sorted.sort()

            return TaskTimingStats(
                taskId = taskId,
                count = count,
                meanMs = meanMs,
                stdDevMs = stdDev,
                minMs = minMs,
                p50Ms = percentile(sorted, 0.50),
                p95Ms = percentile(sorted, 0.95),
                p99Ms = percentile(sorted, 0.99),
                maxMs = maxMs,
                expectedPeriodMs = expectedPeriodMs,
                meanInterArrivalMs = meanInterArrivalMs,
                maxJitterMs = maxJitterMs,
                deadlineMs = deadlineMs,
                deadlineMisses = deadlineMisses
            )
        }

        private fun percentile(sorted: DoubleArray, p: Double): Double {
            if (sorted.isEmpty()) return 0.0
            val idx = ceil(p * sorted.size).toInt().coerceIn(1, sorted.size) - 1
            return sorted[idx]
        }
    }

    private val tasks = LinkedHashMap<String, TaskAccumulator>()

    @Synchronized
    fun recordSample(
        taskId: String,
        durationNanos: Long,
        expectedPeriodMs: Double = 50.0,
        deadlineMs: Double = 40.0,
        startNanos: Long = System.nanoTime()
    ) {
        if (durationNanos < 0L) {
            throw DomainConstraintException("Duração medida negativa: $durationNanos")
        }
        val acc = tasks.getOrPut(taskId) {
            TaskAccumulator(taskId, expectedPeriodMs, deadlineMs, windowCapacity)
        }
        acc.record(durationNanos / 1_000_000.0, startNanos)
    }

    fun <T> measure(
        taskId: String,
        expectedPeriodMs: Double = 50.0,
        deadlineMs: Double = 40.0,
        arrivalTimestampNanos: Long = System.nanoTime(),
        block: () -> T
    ): T {
        val start = System.nanoTime()
        return try {
            block()
        } finally {
            val elapsed = (System.nanoTime() - start).coerceAtLeast(0L)
            recordSample(
                taskId = taskId,
                durationNanos = elapsed,
                expectedPeriodMs = expectedPeriodMs,
                deadlineMs = deadlineMs,
                startNanos = arrivalTimestampNanos
            )
        }
    }

    @Synchronized
    fun getStats(taskId: String): TaskTimingStats? = tasks[taskId]?.snapshot()

    @Synchronized
    fun getAllStats(): List<TaskTimingStats> = tasks.values.map { it.snapshot() }

    @Synchronized
    fun totalDeadlineMisses(): Long = tasks.values.sumOf { it.deadlineMisses }

    @Synchronized
    fun reset() {
        tasks.clear()
    }
}
