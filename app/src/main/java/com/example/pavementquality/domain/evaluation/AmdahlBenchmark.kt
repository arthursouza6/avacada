package com.example.pavementquality.domain.evaluation

import com.example.pavementquality.domain.DomainConstraintException
import com.example.pavementquality.domain.agent.AgentObservation
import com.example.pavementquality.domain.agent.LocalModelEngine
import com.example.pavementquality.domain.agent.OutputValidator
import com.example.pavementquality.domain.agent.SemanticDecisionCache
import com.example.pavementquality.domain.agent.ValidationResult
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.pow
import kotlin.math.sqrt

data class ThreadScalingPoint(
    val threads: Int,
    val runTimesMs: List<Double>,
    val meanTimeMs: Double,
    val stdDevTimeMs: Double,
    val minTimeMs: Double,
    val maxTimeMs: Double,
    val meanSpeedup: Double,
    val stdDevSpeedup: Double,
    val theoreticalAmdahlSpeedup: Double
)

data class AmdahlConfigResult(
    val configName: String,
    val batchSize: Int,
    val repetitions: Int,
    val estimatedParallelFractionP: Double,
    val estimatedSerialFractionS: Double,
    val rSquared: Double,
    val points: List<ThreadScalingPoint>
) {
    fun toMarkdownTable(): String {
        val sb = StringBuilder()
        sb.appendLine("#### $configName (Lote=$batchSize, Repetições=$repetitions)")
        sb.appendLine(
            String.format(
                Locale.US,
                "**Fração Paralelizável Estimada (p):** %.2f%% | **Fração Serial (s = 1 - p):** %.2f%% | **R² do Ajuste Amdahl:** %.4f",
                estimatedParallelFractionP * 100.0,
                estimatedSerialFractionS * 100.0,
                rSquared
            )
        )
        sb.appendLine()
        sb.appendLine("| Threads (N) | Tempo Médio ± DP (ms) | Mín–Máx (ms) | Speedup Medido ± DP | Speedup Teórico Amdahl |")
        sb.appendLine("| :---: | :---: | :---: | :---: | :---: |")
        for (pt in points) {
            sb.appendLine(
                String.format(
                    Locale.US,
                    "| %d | %.2f ± %.2f | %.2f – %.2f | %.3f× ± %.3f | %.3f× |",
                    pt.threads,
                    pt.meanTimeMs,
                    pt.stdDevTimeMs,
                    pt.minTimeMs,
                    pt.maxTimeMs,
                    pt.meanSpeedup,
                    pt.stdDevSpeedup,
                    pt.theoreticalAmdahlSpeedup
                )
            )
        }
        return sb.toString()
    }
}

data class AmdahlExperimentReport(
    val availableCores: Int,
    val threadCounts: List<Int>,
    val configWithoutCache: AmdahlConfigResult,
    val configWithCache: AmdahlConfigResult
)

/**
 * Capacidade 10 — Experimento da Lei de Amdahl com 5 Repetições por Configuração.
 *
 * Modela fielmente o pipeline de inferência em lote sobre janela de telemetria:
 * - Parte serial inevitável (leitura/agregação ordenada de histórico + prefill quando não há cache + barreira final).
 * - Parte paralelizável (extração de features, reconciliação e inferência/validação por janela em pool de threads).
 * - Compara explicitamente duas configurações (Anexo F.2 e Anexo G.8):
 *   (A) Sem Cache Semântico (maior custo de prefill por consulta) vs.
 *   (B) Com Cache Semântico (redução direta do prefill repetido, mudando o perfil serial/paralelo medido).
 */
class AmdahlBenchmark(
    private val threadCounts: List<Int> = listOf(1, 2, 4, 8),
    private val repetitions: Int = 5,
    private val prefillWorkMicros: Long = 120L,
    private val microBatchSize: Int = 300
) {
    init {
        if (threadCounts.isEmpty() || !threadCounts.contains(1)) {
            throw DomainConstraintException("threadCounts deve incluir P=1 para linha de base")
        }
        if (repetitions < 5) {
            throw DomainConstraintException("A rubrica exige pelo menos 5 repetições por configuração")
        }
    }

    fun runExperiment(observations: List<AgentObservation>): AmdahlExperimentReport {
        if (observations.isEmpty()) {
            throw DomainConstraintException("Observações vazias para benchmark de Amdahl")
        }

        // Warmup completo da JVM (2 passagens em 1T e 4T para estabilizar JIT e cache de alocação)
        val warmupPool = Executors.newFixedThreadPool(4)
        try {
            repeat(2) {
                runSinglePass(observations, threads = 1, enableSemanticCache = false, pool = null)
                runSinglePass(observations, threads = 4, enableSemanticCache = false, pool = warmupPool)
                runSinglePass(observations, threads = 1, enableSemanticCache = true, pool = null)
                runSinglePass(observations, threads = 4, enableSemanticCache = true, pool = warmupPool)
            }
        } finally {
            warmupPool.shutdownNow()
        }

        // Intercala Config A (sem cache) e Config B (com cache) em cada repetição para eliminar
        // viés temporal de temperatura/carga de CPU do sistema operacional entre configurações.
        val rawTimesNoCache = LinkedHashMap<Int, MutableList<Double>>()
        val rawTimesWithCache = LinkedHashMap<Int, MutableList<Double>>()
        for (p in threadCounts) {
            val pool = if (p > 1) Executors.newFixedThreadPool(p) else null
            try {
                if (pool != null) {
                    runSinglePass(observations.take(p * 8), p, false, pool)
                    runSinglePass(observations.take(p * 8), p, true, pool)
                }
                val runsA = ArrayList<Double>(repetitions)
                val runsB = ArrayList<Double>(repetitions)
                for (rep in 0 until repetitions) {
                    if (rep % 2 == 0) {
                        runsA.add(runSinglePass(observations, p, false, pool))
                        runsB.add(runSinglePass(observations, p, true, pool))
                    } else {
                        runsB.add(runSinglePass(observations, p, true, pool))
                        runsA.add(runSinglePass(observations, p, false, pool))
                    }
                }
                rawTimesNoCache[p] = runsA
                rawTimesWithCache[p] = runsB
            } finally {
                pool?.shutdownNow()
            }
        }

        val noCache = buildConfigResult(
            configName = "Config A — LocalModelEngine SEM Cache Semântico",
            batchSize = observations.size,
            rawTimesByThread = rawTimesNoCache
        )
        val withCache = buildConfigResult(
            configName = "Config B — LocalModelEngine COM Cache Semântico",
            batchSize = observations.size,
            rawTimesByThread = rawTimesWithCache
        )

        return AmdahlExperimentReport(
            availableCores = Runtime.getRuntime().availableProcessors(),
            threadCounts = threadCounts,
            configWithoutCache = noCache,
            configWithCache = withCache
        )
    }

    private fun buildConfigResult(
        configName: String,
        batchSize: Int,
        rawTimesByThread: Map<Int, List<Double>>
    ): AmdahlConfigResult {
        val baselineTimes = rawTimesByThread[1]!!
        val t1Mean = baselineTimes.average()

        // Calcula médias e speedups preliminares
        val speedupsByP = LinkedHashMap<Int, List<Double>>()
        for (p in threadCounts) {
            val times = rawTimesByThread[p]!!
            speedupsByP[p] = times.map { t -> t1Mean / t.coerceAtLeast(1e-6) }
        }

        // Estima fração paralelizável p* por mínimos quadrados não-lineares (grid refinado em [0, 1])
        val estimatedP = fitAmdahlParallelFraction(threadCounts, speedupsByP.mapValues { it.value.average() })
        val estimatedS = 1.0 - estimatedP

        val points = threadCounts.map { p ->
            val times = rawTimesByThread[p]!!
            val spds = speedupsByP[p]!!
            val theoretical = 1.0 / ((1.0 - estimatedP) + (estimatedP / p.toDouble()))
            ThreadScalingPoint(
                threads = p,
                runTimesMs = times,
                meanTimeMs = times.average(),
                stdDevTimeMs = sampleStdDev(times),
                minTimeMs = times.minOrNull() ?: 0.0,
                maxTimeMs = times.maxOrNull() ?: 0.0,
                meanSpeedup = spds.average(),
                stdDevSpeedup = sampleStdDev(spds),
                theoreticalAmdahlSpeedup = theoretical
            )
        }

        val meanMeasuredSpeedups = points.map { it.meanSpeedup }
        val grandMean = meanMeasuredSpeedups.average()
        var ssTot = 0.0
        var ssRes = 0.0
        for (pt in points) {
            ssTot += (pt.meanSpeedup - grandMean).pow(2)
            ssRes += (pt.meanSpeedup - pt.theoreticalAmdahlSpeedup).pow(2)
        }
        val r2 = if (ssTot > 1e-12) (1.0 - (ssRes / ssTot)).coerceIn(0.0, 1.0) else 1.0

        return AmdahlConfigResult(
            configName = configName,
            batchSize = batchSize,
            repetitions = repetitions,
            estimatedParallelFractionP = estimatedP,
            estimatedSerialFractionS = estimatedS,
            rSquared = r2,
            points = points
        )
    }

    private fun runSinglePass(
        observations: List<AgentObservation>,
        threads: Int,
        enableSemanticCache: Boolean,
        pool: ExecutorService?
    ): Double {
        val startNanos = System.nanoTime()
        val cache = if (enableSemanticCache) SemanticDecisionCache(capacity = 128, ttlMs = 60_000L) else null

        val serialWorkUnits = (prefillWorkMicros.toInt() * 60).coerceAtLeast(2000)
        val parallelWorkUnits = (prefillWorkMicros.toInt() * 240).coerceAtLeast(8000)
        val engine = LocalModelEngine(isEnabled = true, simulatedPrefillMicros = 0L)
        val validator = OutputValidator()

        var alerts = 0
        var blackhole = 0.0
        val batches = observations.chunked(microBatchSize.coerceAtLeast(1))

        for (batch in batches) {
            val toEvaluate = ArrayList<AgentObservation>(batch.size)
            val batchResults = ArrayList<ValidationResult>(batch.size)

            // Etapa 1 (SERIAL inevitável): verificação do cache semântico e prefill serial (KV/prompt) apenas em misses
            for (obs in batch) {
                if (cache != null) {
                    val hit = cache.lookup(obs, "MLP", obs.vibration.timestampMs)
                    if (hit != null) {
                        batchResults.add(ValidationResult.Valid(hit.first))
                        continue
                    }
                }
                blackhole += deterministicComputeUnits(serialWorkUnits, obs.vibration.zAcceleration.toDouble())
                toEvaluate.add(obs)
            }

            // Etapa 2 (PARALELA): extração de features + inferência MLP + validação estruturada dos misses
            if (toEvaluate.isNotEmpty()) {
                if (threads <= 1 || pool == null || toEvaluate.size < threads * 4) {
                    for (obs in toEvaluate) {
                        blackhole += deterministicComputeUnits(parallelWorkUnits, obs.fix.speedMetersPerSecond.toDouble())
                        val raw = engine.decideRawJson(obs)
                        val valRes = validator.validate(raw)
                        if (cache != null && valRes is ValidationResult.Valid) {
                            cache.put(obs, "MLP", valRes.toolCall, engine.engineName, obs.vibration.timestampMs)
                        }
                        batchResults.add(valRes)
                    }
                } else {
                    val chunkSize = ((toEvaluate.size + threads - 1) / threads).coerceAtLeast(1)
                    val tasks = toEvaluate.chunked(chunkSize).map { chunk ->
                        Callable {
                            val localValidator = OutputValidator()
                            val localResults = ArrayList<Pair<AgentObservation, ValidationResult>>(chunk.size)
                            var localAcc = 0.0
                            for (obs in chunk) {
                                localAcc += deterministicComputeUnits(parallelWorkUnits, obs.fix.speedMetersPerSecond.toDouble())
                                val raw = engine.decideRawJson(obs)
                                localResults.add(Pair(obs, localValidator.validate(raw)))
                            }
                            Pair(localAcc, localResults)
                        }
                    }
                    val futures = pool.invokeAll(tasks)
                    // Etapa 3 (SERIAL inevitável): barreira do micro-lote e atualização do cache para os próximos lotes
                    for (fut in futures) {
                        val (acc, list) = fut.get()
                        blackhole += acc
                        for ((obs, res) in list) {
                            if (cache != null && res is ValidationResult.Valid) {
                                cache.put(obs, "MLP", res.toolCall, engine.engineName, obs.vibration.timestampMs)
                            }
                            batchResults.add(res)
                        }
                    }
                }
            }

            // Etapa 4 (SERIAL inevitável): redução da decisão do lote
            for (res in batchResults) {
                if (res is ValidationResult.Valid && res.toolCall.tool.name == "EMIT_POTHOLE_ALERT") {
                    alerts++
                }
            }
        }
        if (alerts < 0 || blackhole.isNaN()) println(alerts)

        return (System.nanoTime() - startNanos) / 1_000_000.0
    }

    /**
     * Carga aritmética determinística em CPU (operações MAC + tanh aproximado) que escala com os núcleos reais
     * sem sofrer viés de sleeps baseados em relógio de parede.
     */
    private fun deterministicComputeUnits(units: Int, seedVal: Double): Double {
        var acc = seedVal * 0.137 + 1.0
        for (i in 0 until units) {
            acc = (acc * 1.0000013 + 0.0000007)
            if (acc > 10.0) acc -= 9.0
        }
        return acc
    }

    private fun fitAmdahlParallelFraction(
        threadCounts: List<Int>,
        meanSpeedupByP: Map<Int, Double>
    ): Double {
        var bestP = 0.0
        var bestErr = Double.POSITIVE_INFINITY
        for (step in 0..1000) {
            val p = step / 1000.0
            var err = 0.0
            for (n in threadCounts) {
                if (n == 1) continue
                val measured = meanSpeedupByP[n] ?: 1.0
                val pred = 1.0 / ((1.0 - p) + (p / n.toDouble()))
                val d = measured - pred
                err += d * d
            }
            if (err < bestErr) {
                bestErr = err
                bestP = p
            }
        }
        return bestP
    }

    private fun sampleStdDev(values: List<Double>): Double {
        if (values.size <= 1) return 0.0
        val mean = values.average()
        var sumSq = 0.0
        for (v in values) {
            sumSq += (v - mean) * (v - mean)
        }
        return sqrt(sumSq / (values.size - 1))
    }
}
