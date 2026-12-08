package com.example.pavementquality.domain

import com.example.pavementquality.domain.learning.DatasetSplit
import com.example.pavementquality.domain.learning.OnlinePavementLearner
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import java.util.Locale

/**
 * Testes da Capacidade 7 — Aprendizado Online sob Memória Constante O(1) e Predição
 * validada em dados retidos fora da amostra (com data de congelamento registrada).
 */
class OnlinePavementLearnerTest {

    @Test(expected = DomainConstraintException::class)
    fun `rejeita capacidade de segmentos invalida fail-fast`() {
        OnlinePavementLearner(maxSegments = 0)
    }

    @Test
    fun `memoria permanece estritamente constante O(1) mesmo atravessando centenas de locais distintos`() {
        val maxCap = 16
        val learner = OnlinePavementLearner(maxSegments = maxCap, segmentRadiusMeters = 100.0, windowDurationMs = 1000L)

        // Simula 200 trechos geograficamente separados (cada um distante ~1 km do anterior)
        var ts = 1_700_000_000_000L
        for (segmentIdx in 0 until 200) {
            val lat = -21.0 + segmentIdx * 0.01 // ~1.1 km por incremento
            val lon = -45.0
            for (sample in 0 until 25) {
                val vib = VibrationSample(zAcceleration = 0.5f, accuracy = 3, timestampMs = ts)
                val fix = KinematicFix(lat, lon, 15.0f, 0.5f, ts)
                learner.observe(vib, fix)
                assertTrue(
                    "Capacidade O(1) violada: ${learner.currentSegmentCount()} > $maxCap",
                    learner.currentSegmentCount() <= maxCap
                )
                ts += 50L
            }
        }

        assertEquals(maxCap, learner.currentSegmentCount())
        assertTrue(learner.totalWindows() >= 200L)
    }

    @Test
    fun `treina na primeira metade de um trajeto real e preve qualidade da segunda metade fora da amostra`() {
        val logFile = locateLogFile("pavement_log_20261024_165517.csv")
        val replay = TelemetryReplay()
        val frames = if (logFile != null) {
            FileInputStream(logFile).use { replay.parseCsv(it) }
        } else {
            syntheticTrip(4000)
        }

        val splitIdx = frames.size / 2
        val firstHalf = frames.subList(0, splitIdx)
        val secondHalf = frames.subList(splitIdx, frames.size)

        val learner = OnlinePavementLearner(maxSegments = 64, segmentRadiusMeters = 150.0, windowDurationMs = 1000L)
        val reconciler = Reconciler(k = 0.5f, chiSquareThreshold = 5.99f)

        for (f in firstHalf) {
            val recon = reconciler.reconcile(f.vibration, f.fix)
            learner.observe(f.vibration, f.fix, recon, f.manualLabel)
        }

        val metrics = learner.evaluateFrozenOnHeldOut(secondHalf)
        println(
            String.format(
                Locale.US,
                "=== CAPACIDADE 7 (Metade 1 -> Metade 2) === Janelas=%d | Acurácia=%.2f%% | MAE=%.3f m/s² | RMSE=%.3f m/s² | Trechos=%d/%d",
                metrics.evaluatedWindows,
                metrics.nextStateAccuracy * 100.0,
                metrics.vibrationMae,
                metrics.vibrationRmse,
                metrics.totalDiscoveredSegments,
                metrics.maxSegmentCapacity
            )
        )

        assertTrue("Deve avaliar janelas suficientes", metrics.evaluatedWindows >= 50)
        assertTrue("Memória constante O(1) garantida", metrics.constantMemoryVerified)
        assertTrue("Acurácia fora da amostra deve superar aleatório (16.7%)", metrics.nextStateAccuracy > 0.50)
    }

    @Test
    fun `treina nos 9 logs congelados de treino e valida nos 2 logs retidos oficiais (AV2)`() {
        val logsDir = locateLogsDirectory() ?: return // Pula apenas se executado sem a pasta concerns/logs
        val replay = TelemetryReplay()
        val reconciler = Reconciler(k = 0.5f, chiSquareThreshold = 5.99f)
        val learner = OnlinePavementLearner(maxSegments = 64, segmentRadiusMeters = 150.0, windowDurationMs = 1000L)

        var totalTrainSamples = 0
        for (filename in DatasetSplit.TRAINING_LOGS) {
            val file = File(logsDir, filename)
            if (!file.exists()) continue
            val frames = FileInputStream(file).use { replay.parseCsv(it) }
            learner.resetWindowBoundary()
            for (f in frames) {
                val recon = reconciler.reconcile(f.vibration, f.fix)
                learner.observe(f.vibration, f.fix, recon, f.manualLabel)
            }
            totalTrainSamples += frames.size
        }

        println("=== CAPACIDADE 7 — VALIDAÇÃO FORA DA AMOSTRA (Data de congelamento: ${DatasetSplit.FREEZE_DATE}) ===")
        println("Amostras de treino (9 logs): $totalTrainSamples | Janelas treinadas: ${learner.totalWindows()} | Trechos em memória: ${learner.currentSegmentCount()}/${learner.maxSegments}")

        val segments = learner.getDiscoveredSegmentsDefensiveCopy()
        println("Top 5 trechos recorrentes descobertos:")
        for (seg in segments.take(5)) {
            println(
                String.format(
                    Locale.US,
                    "  Trecho #%d (%.5f, %.5f) | visitas=%d | janelas=%d | |az| médio=%.2f±%.2f | v=%.1f km/h | qualidade=%s",
                    seg.segmentId, seg.centerLat, seg.centerLon, seg.visitCount, seg.sampleCount,
                    seg.meanAbsAz, seg.stdAbsAz, seg.meanSpeedMps * 3.6, seg.quality.displayName
                )
            )
        }

        for (heldOutName in DatasetSplit.HELD_OUT_BLIND_LOGS) {
            val file = File(logsDir, heldOutName)
            assertTrue("Log retido obrigatório ausente: $heldOutName", file.exists())
            val frames = FileInputStream(file).use { replay.parseCsv(it) }
            val metrics = learner.evaluateFrozenOnHeldOut(frames)

            println(
                String.format(
                    Locale.US,
                    "Log Retido [%s]: Janelas=%d | Top-1 Acc=%.2f%% | MAE(|az|)=%.3f m/s² | RMSE=%.3f m/s² | Trechos revisitados=%d | Memória O(1)=%s",
                    heldOutName,
                    metrics.evaluatedWindows,
                    metrics.nextStateAccuracy * 100.0,
                    metrics.vibrationMae,
                    metrics.vibrationRmse,
                    metrics.recurringSegmentsMatched,
                    metrics.constantMemoryVerified
                )
            )

            assertTrue("Memória constante violada", metrics.constantMemoryVerified)
            assertTrue("Acurácia fora da amostra deve ser >= 60% em $heldOutName", metrics.nextStateAccuracy >= 0.60)
            assertTrue("MAE de vibração deve ser razoável (< 1.5 m/s²)", metrics.vibrationMae < 1.5)
        }
    }

    private fun locateLogsDirectory(): File? {
        val candidates = listOf(File("../concerns/logs"), File("concerns/logs"))
        return candidates.firstOrNull { it.exists() && it.isDirectory }
    }

    private fun locateLogFile(name: String): File? {
        val dir = locateLogsDirectory() ?: return null
        val f = File(dir, name)
        return if (f.exists() && f.isFile) f else null
    }

    private fun syntheticTrip(n: Int): List<TelemetryReplay.TelemetryFrame> {
        return List(n) { i ->
            val ts = 1_700_000_000_000L + i * 50L
            val rough = (i / 400) % 2 == 1
            val az = if (rough) 1.5f else 0.4f
            TelemetryReplay.TelemetryFrame(
                VibrationSample(az, 3, ts),
                KinematicFix(-21.23 + (i % 500) * 0.00001, -44.99, 8.0f, 0.5f, ts)
            )
        }
    }
}
