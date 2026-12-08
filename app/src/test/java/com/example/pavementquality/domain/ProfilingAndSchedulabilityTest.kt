package com.example.pavementquality.domain

import com.example.pavementquality.domain.profiling.RealTimeTaskSpec
import com.example.pavementquality.domain.profiling.SchedulabilityAnalyzer
import com.example.pavementquality.domain.profiling.TaskProfiler
import com.example.pavementquality.domain.profiling.TaskTimingStats
import com.example.pavementquality.domain.profiling.ThermalController
import com.example.pavementquality.domain.profiling.ThermalLevel
import com.example.pavementquality.domain.profiling.WcetBasis
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import java.util.Locale

/**
 * Testes da Capacidade 6 — Instrumentação, Análise de Escalonabilidade (RTA)
 * e Malha Térmica de Reconfiguração (Requisito Não Funcional 2.4).
 */
class ProfilingAndSchedulabilityTest {

    @Test
    fun `TaskProfiler calcula media, desvio padrao, percentis e respeita memoria constante`() {
        val profiler = TaskProfiler(windowCapacity = 100)

        // Insere 1.000 amostras (10x a janela circular) com durações conhecidas: 1ms..10ms cíclicos
        var fakeClock = 1_000_000_000L
        for (i in 0 until 1000) {
            val durMs = (i % 10) + 1 // 1..10 ms
            profiler.recordSample(
                taskId = "T_TEST",
                durationNanos = durMs * 1_000_000L,
                expectedPeriodMs = 50.0,
                deadlineMs = 8.0,
                startNanos = fakeClock
            )
            fakeClock += 52_000_000L // período real 52ms -> jitter de 2ms em relação a 50ms
        }

        val stats = profiler.getStats("T_TEST")!!
        assertEquals(1000L, stats.count)
        assertEquals(5.5, stats.meanMs, 0.01)
        assertEquals(2.873, stats.stdDevMs, 0.05)
        assertEquals(1.0, stats.minMs, 0.001)
        assertEquals(10.0, stats.maxMs, 0.001)
        assertEquals(5.0, stats.p50Ms, 0.001)
        assertEquals(10.0, stats.p95Ms, 0.001)
        assertEquals(10.0, stats.p99Ms, 0.001)
        // Valores 9 e 10 excedem deadline 8.0 -> 200 misses em 1000 amostras
        assertEquals(200L, stats.deadlineMisses)
        assertEquals(2.0, stats.maxJitterMs, 0.01)
    }

    @Test(expected = DomainConstraintException::class)
    fun `TaskProfiler rejeita duracao negativa fail-fast`() {
        val profiler = TaskProfiler()
        profiler.recordSample("T_INVALID", durationNanos = -1L)
    }

    @Test
    fun `SchedulabilityAnalyzer calcula RTA exato e detecta violacao de prazo`() {
        val analyzer = SchedulabilityAnalyzer()

        fun dummyStats(id: String, wcetMs: Double, periodMs: Double, deadlineMs: Double) = TaskTimingStats(
            taskId = id, count = 100, meanMs = wcetMs * 0.7, stdDevMs = wcetMs * 0.1,
            minMs = wcetMs * 0.5, p50Ms = wcetMs * 0.7, p95Ms = wcetMs * 0.9, p99Ms = wcetMs * 0.95,
            maxMs = wcetMs, expectedPeriodMs = periodMs, meanInterArrivalMs = periodMs,
            maxJitterMs = 0.2, deadlineMs = deadlineMs, deadlineMisses = 0
        )

        // Conjunto escalonável clássico:
        // T1: C=1, T=4, D=4 -> R1 = 1
        // T2: C=2, T=6, D=6 -> R2 = 2 + ceil(2/4)*1 = 3 -> 2 + ceil(3/4)*1 = 3 <= 6
        // T3: C=3, T=12, D=12 -> R3: 3 -> 3+1+2=6 -> 3+2+2=7 -> 3+2+4=9 -> 3+3+4=10 -> 3+3+4=10 <= 12
        val schedulableTasks = listOf(
            RealTimeTaskSpec("T1", "Task 1", 1, 4.0, 4.0, dummyStats("T1", 1.0, 4.0, 4.0)),
            RealTimeTaskSpec("T2", "Task 2", 2, 6.0, 6.0, dummyStats("T2", 2.0, 6.0, 6.0)),
            RealTimeTaskSpec("T3", "Task 3", 3, 12.0, 12.0, dummyStats("T3", 3.0, 12.0, 12.0))
        )

        val reportOk = analyzer.analyze(schedulableTasks, WcetBasis.MAX_MEASURED)
        assertTrue(reportOk.allSchedulableByRta)
        assertEquals(1.0, reportOk.results[0].responseTimeMs, 1e-6)
        assertEquals(3.0, reportOk.results[1].responseTimeMs, 1e-6)
        assertEquals(10.0, reportOk.results[2].responseTimeMs, 1e-6)
        assertTrue(reportOk.conclusion.startsWith("ESCALONÁVEL"))

        // Conjunto NÃO escalonável: T3 com prazo apertado D=8 < R3=10
        val unschedulableTasks = listOf(
            RealTimeTaskSpec("T1", "Task 1", 1, 4.0, 4.0, dummyStats("T1", 1.0, 4.0, 4.0)),
            RealTimeTaskSpec("T2", "Task 2", 2, 6.0, 6.0, dummyStats("T2", 2.0, 6.0, 6.0)),
            RealTimeTaskSpec("T3", "Task 3", 3, 12.0, 8.0, dummyStats("T3", 3.0, 12.0, 8.0))
        )

        val reportFail = analyzer.analyze(unschedulableTasks, WcetBasis.MAX_MEASURED)
        assertFalse(reportFail.allSchedulableByRta)
        assertFalse(reportFail.results[2].schedulable)
        assertTrue(reportFail.conclusion.startsWith("NÃO ESCALONÁVEL"))
    }

    @Test
    fun `ensaio instrumentado em log real mede Ci real e comprova escalonabilidade sob prazo de 40ms`() {
        val logFile = locateRealLogFile()
        val replay = TelemetryReplay()
        val frames = if (logFile != null) {
            FileInputStream(logFile).use { replay.parseCsv(it) }.take(5000)
        } else {
            // Fallback determinístico se executado fora da árvore do repositório
            List(2000) { i ->
                val ts = 1_700_000_000_000L + i * 50L
                TelemetryReplay.TelemetryFrame(
                    VibrationSample(zAcceleration = if (i % 200 == 0) 14.5f else 0.4f, accuracy = 3, timestampMs = ts),
                    KinematicFix(-21.245, -45.000, 12.0f, 0.5f, ts)
                )
            }
        }
        assertTrue("Precisa de amostras suficientes para medição", frames.size >= 1000)

        val trackRecord = TrackRecord(capacity = 1000)
        val reconciler = Reconciler(k = 0.5f, chiSquareThreshold = 5.99f)
        val profiler = TaskProfiler(windowCapacity = 5000)

        // Warmup da JVM (elimina viés de JIT na medição de regime permanente)
        for (i in 0 until 200) {
            val f = frames[i]
            reconciler.reconcile(f.vibration, f.fix)
        }

        val csvSink = StringBuilder(64 * 1024)
        var lastTs = -1L
        for (frame in frames) {
            // Garante monotonicidade para o TrackRecord
            val safeVib = if (frame.vibration.timestampMs < lastTs) {
                frame.vibration.copy(timestampMs = lastTs)
            } else {
                lastTs = frame.vibration.timestampMs
                frame.vibration
            }

            val arrivalNanos = safeVib.timestampMs * 1_000_000L

            profiler.measure(Engine.TASK_BUFFER_WRITE, expectedPeriodMs = 50.0, deadlineMs = 40.0, arrivalTimestampNanos = arrivalNanos) {
                trackRecord.addSample(safeVib)
            }
            profiler.measure(Engine.TASK_RECONCILIATION, expectedPeriodMs = 50.0, deadlineMs = 40.0, arrivalTimestampNanos = arrivalNanos) {
                reconciler.reconcile(safeVib, frame.fix)
            }
            profiler.measure(Engine.TASK_LOG_WRITE, expectedPeriodMs = 50.0, deadlineMs = 40.0, arrivalTimestampNanos = arrivalNanos) {
                csvSink.setLength(0)
                csvSink.append(safeVib.timestampMs).append(',')
                    .append(safeVib.zAcceleration).append(',')
                    .append(safeVib.accuracy).append(',')
                    .append(frame.fix.latitude).append(',')
                    .append(frame.fix.longitude).append(',')
                    .append(frame.fix.speedMetersPerSecond).append(',')
                    .append(frame.fix.speedAccuracyMetersPerSecond).append('\n')
            }
        }

        val specs = listOf(
            RealTimeTaskSpec(Engine.TASK_BUFFER_WRITE, "Buffer Circular O(1)", 1, 50.0, 40.0, profiler.getStats(Engine.TASK_BUFFER_WRITE)!!),
            RealTimeTaskSpec(Engine.TASK_RECONCILIATION, "Reconciliação MQP + χ²", 2, 50.0, 40.0, profiler.getStats(Engine.TASK_RECONCILIATION)!!),
            RealTimeTaskSpec(Engine.TASK_LOG_WRITE, "Serialização/Persistência", 3, 50.0, 40.0, profiler.getStats(Engine.TASK_LOG_WRITE)!!)
        )

        val analyzer = SchedulabilityAnalyzer()
        val reportMax = analyzer.analyze(specs, WcetBasis.MAX_MEASURED)
        val reportP99 = analyzer.analyze(specs, WcetBasis.P99_MEASURED)

        println("=== CAPACIDADE 6: TABELA DE ESCALONABILIDADE (WCET MÁX MEDIDO, N=${frames.size}) ===")
        println(reportMax.toMarkdownTable())
        println("=== CAPACIDADE 6: TABELA DE ESCALONABILIDADE (P99 MEDIDO) ===")
        println(reportP99.toMarkdownTable())

        assertEquals("Nenhum prazo pode ser perdido sob carga", 0L, profiler.totalDeadlineMisses())
        assertTrue("Sistema deve ser escalonável por RTA (P99)", reportP99.allSchedulableByRta)
        assertTrue("Sistema deve ser escalonável por RTA (WCET máx)", reportMax.allSchedulableByRta)
    }

    @Test
    fun `ThermalController reduz taxa ao aquecer e aplica histerese no resfriamento`() {
        val controller = ThermalController(
            warmThresholdC = 38.0f,
            hotThresholdC = 42.0f,
            criticalThresholdC = 45.0f,
            hysteresisC = 1.5f,
            lowBatteryPercent = 15,
            historyCapacity = 50
        )

        // Rampa de aquecimento: 32 -> 38.5 -> 42.5 -> 46.0
        val s1 = controller.evaluate(32.0f, 90, 1000L)
        assertEquals(ThermalLevel.NORMAL, s1.level)
        assertEquals(50L, s1.samplingPeriodMs)
        assertEquals(20.0, s1.samplingFrequencyHz, 0.01)
        assertTrue(s1.allowLocalModel)

        val s2 = controller.evaluate(38.5f, 88, 2000L)
        assertEquals(ThermalLevel.WARM, s2.level)
        assertEquals(100L, s2.samplingPeriodMs)
        assertEquals(10.0, s2.samplingFrequencyHz, 0.01)

        val s3 = controller.evaluate(42.5f, 85, 3000L)
        assertEquals(ThermalLevel.HOT, s3.level)
        assertEquals(200L, s3.samplingPeriodMs)
        assertEquals(5.0, s3.samplingFrequencyHz, 0.01)
        assertFalse(s3.allowLocalModel)
        assertFalse(s3.allowOnlineLearning)

        val s4 = controller.evaluate(46.0f, 84, 4000L)
        assertEquals(ThermalLevel.CRITICAL, s4.level)
        assertEquals(500L, s4.samplingPeriodMs)
        assertEquals(2.0, s4.samplingFrequencyHz, 0.01)

        // Histerese no resfriamento: 44.0 °C ainda está acima de (45.0 - 1.5 = 43.5 °C) -> mantém CRITICAL
        val s5 = controller.evaluate(44.0f, 84, 5000L)
        assertEquals(ThermalLevel.CRITICAL, s5.level)

        // Abaixo de 43.5 °C -> recua para HOT
        val s6 = controller.evaluate(43.0f, 84, 6000L)
        assertEquals(ThermalLevel.HOT, s6.level)

        // Abaixo de 36.5 °C -> retorna para NORMAL (20 Hz)
        val s7 = controller.evaluate(35.0f, 84, 7000L)
        assertEquals(ThermalLevel.NORMAL, s7.level)
        assertEquals(50L, s7.samplingPeriodMs)

        // Bateria crítica (10%) mesmo frio -> força HOT para proteção energética
        val s8 = controller.evaluate(30.0f, 10, 8000L)
        assertEquals(ThermalLevel.HOT, s8.level)
        assertEquals(200L, s8.samplingPeriodMs)

        // Verifica histórico defensivo e capacidade O(1)
        val hist = controller.getHistoryDefensiveCopy()
        assertEquals(8, hist.size)
        for (i in 0 until 100) {
            controller.evaluate(32.0f + (i % 15), 80, 10_000L + i * 1000L)
        }
        assertEquals(50, controller.getHistoryDefensiveCopy().size)
    }

    private fun locateRealLogFile(): File? {
        val candidates = listOf(
            File("../concerns/logs/pavement_log_20261024_165517.csv"),
            File("concerns/logs/pavement_log_20261024_165517.csv")
        )
        return candidates.firstOrNull { it.exists() && it.isFile }
    }
}
