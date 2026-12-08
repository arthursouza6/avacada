package com.example.pavementquality.domain

import com.example.pavementquality.domain.agent.AgentObservation
import com.example.pavementquality.domain.evaluation.AmdahlBenchmark
import com.example.pavementquality.domain.evaluation.BlindValidationRunner
import com.example.pavementquality.domain.evaluation.TrlAssessment
import com.example.pavementquality.domain.learning.DatasetSplit
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import java.util.Locale
import kotlin.math.abs

/**
 * Testes da Capacidade 10 — Validação Cega (4 métricas nos 2 motores),
 * Experimento da Lei de Amdahl (5 repetições com dispersão) e Classificação TRL.
 */
class EvaluationAndAmdahlTest {

    @Test
    fun `ensaio cego compara RuleEngine e LocalModelEngine com as quatro metricas sobre logs retidos`() {
        val logsDir = locateLogsDirectory()
        val replay = TelemetryReplay()

        val trainLogs = if (logsDir != null) {
            DatasetSplit.TRAINING_LOGS.mapNotNull { name ->
                File(logsDir, name).takeIf { it.exists() }?.let { f -> FileInputStream(f).use { replay.parseCsv(it) } }
            }
        } else {
            listOf(syntheticTrip(2000, rough = false))
        }

        val heldOutFrames = if (logsDir != null) {
            DatasetSplit.HELD_OUT_BLIND_LOGS.flatMap { name ->
                val f = File(logsDir, name)
                if (f.exists()) FileInputStream(f).use { replay.parseCsv(it) } else emptyList()
            }
        } else {
            syntheticTrip(2000, rough = true)
        }

        assertTrue("Logs retidos precisam ter amostras para ensaio cego", heldOutFrames.size >= 1000)

        val runner = BlindValidationRunner(seed = 2026L, windowMs = 500L)
        val summary = runner.runBlindValidation(trainLogs, heldOutFrames)

        println("=== CAPACIDADE 10: ENSAIO CEGO (Congelamento=${summary.freezeDate}, Seed=${summary.evaluationSeed}, N=${summary.heldOutSampleCount}) ===")
        println(summary.toMarkdownTable())

        assertEquals(3, summary.results.size)
        for (r in summary.results) {
            assertTrue("Acurácia inválida em ${r.engineName}", r.accuracy in 0.0..1.0)
            assertTrue("Precisão inválida em ${r.engineName}", r.precision in 0.0..1.0)
            assertTrue("Recall inválido em ${r.engineName}", r.recall in 0.0..1.0)
            assertTrue("F1 inválido em ${r.engineName}", r.f1Score in 0.0..1.0)
            assertEquals("Taxa de saída inválida deve ser zero", 0.0, r.invalidOutputRate, 1e-6)
        }
    }

    @Test
    fun `benchmark da Lei de Amdahl executa 5 repeticoes por configuracao e estima fracao paralelizavel`() {
        val logsDir = locateLogsDirectory()
        val replay = TelemetryReplay()
        val rawFrames = if (logsDir != null) {
            val f = File(logsDir, DatasetSplit.HELD_OUT_BLIND_LOGS.first())
            if (f.exists()) {
                val all = FileInputStream(f).use { replay.parseCsv(it) }
                // Amostragem estratificada ao longo de todo o trajeto urbano (diversos regimes de velocidade/impacto)
                val step = (all.size / 1200).coerceAtLeast(1)
                all.filterIndexed { idx, _ -> idx % step == 0 }.take(1200)
            } else syntheticTrip(1200, rough = true)
        } else {
            syntheticTrip(1200, rough = true)
        }

        val reconciler = Reconciler(k = 0.5f, chiSquareThreshold = 5.99f)
        val observations = rawFrames.map { f ->
            AgentObservation(
                vibration = f.vibration,
                fix = f.fix,
                reconciled = reconciler.reconcile(f.vibration, f.fix),
                recentPeakAbsAz = abs(f.vibration.zAcceleration)
            )
        }

        val benchmark = AmdahlBenchmark(
            threadCounts = listOf(1, 2, 4, 8),
            repetitions = 5,
            prefillWorkMicros = 120L,
            microBatchSize = 300
        )
        val report = benchmark.runExperiment(observations)

        println("=== CAPACIDADE 10: LEI DE AMDAHL (Núcleos disponíveis=${report.availableCores}) ===")
        println(report.configWithoutCache.toMarkdownTable())
        println(report.configWithCache.toMarkdownTable())
        println(
            String.format(
                Locale.US,
                "Ganho de Speedup Máximo: Sem Cache=%.3f× (p=%.1f%%) | Com Cache=%.3f× (tempo médio @4T: %.2f ms vs %.2f ms)",
                report.configWithoutCache.points.maxOf { it.meanSpeedup },
                report.configWithoutCache.estimatedParallelFractionP * 100.0,
                report.configWithCache.points.maxOf { it.meanSpeedup },
                report.configWithCache.points.first { it.threads == 4 }.meanTimeMs,
                report.configWithoutCache.points.first { it.threads == 4 }.meanTimeMs
            )
        )

        assertEquals(4, report.configWithoutCache.points.size)
        assertEquals(5, report.configWithoutCache.points.first().runTimesMs.size)
        assertTrue(
            "Paralelização deve acelerar a Config A sem cache (speedup @ 2+ threads > 1.2x)",
            report.configWithoutCache.points.maxOf { it.meanSpeedup } > 1.2
        )
        val medianWithCache1T = report.configWithCache.points.first().runTimesMs.sorted()[2]
        val medianWithoutCache1T = report.configWithoutCache.points.first().runTimesMs.sorted()[2]
        assertTrue(
            "Cache Semântico deve reduzir tempo mediano de execução em 1 thread (comCache=$medianWithCache1T ms, semCache=$medianWithoutCache1T ms)",
            medianWithCache1T < medianWithoutCache1T
        )
    }

    @Test
    fun `avaliacao TRL cobre todos os niveis 1 a 9 e justifica TRL 6`() {
        val levels = TrlAssessment.evaluateAllLevels()
        assertEquals(9, levels.size)
        assertEquals(6, TrlAssessment.CURRENT_TRL)
        println("=== CAPACIDADE 10: CLASSIFICAÇÃO TRL ===")
        println(TrlAssessment.toMarkdownTable())
    }

    private fun locateLogsDirectory(): File? {
        val candidates = listOf(File("../concerns/logs"), File("concerns/logs"))
        return candidates.firstOrNull { it.exists() && it.isDirectory }
    }

    private fun syntheticTrip(n: Int, rough: Boolean): List<TelemetryReplay.TelemetryFrame> {
        return List(n) { i ->
            val ts = 1_700_000_000_000L + i * 50L
            val az = if (rough && i % 80 in 0..2) 12.0f else 0.5f
            TelemetryReplay.TelemetryFrame(
                VibrationSample(az, 3, ts),
                KinematicFix(-21.23, -44.99, 12.0f, 0.5f, ts)
            )
        }
    }
}
