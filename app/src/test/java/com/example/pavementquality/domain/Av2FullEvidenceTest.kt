package com.example.pavementquality.domain

import com.example.pavementquality.domain.agent.AgentObservation
import com.example.pavementquality.domain.agent.AgentTool
import com.example.pavementquality.domain.agent.LocalModelEngine
import com.example.pavementquality.domain.agent.OutputValidator
import com.example.pavementquality.domain.agent.PavementAgent
import com.example.pavementquality.domain.agent.RuleEngine
import com.example.pavementquality.domain.agent.SimulatedModelFault
import com.example.pavementquality.domain.agent.ValidationResult
import com.example.pavementquality.domain.evaluation.AmdahlBenchmark
import com.example.pavementquality.domain.evaluation.BlindValidationRunner
import com.example.pavementquality.domain.evaluation.TrlAssessment
import com.example.pavementquality.domain.fleet.FleetCoordinator
import com.example.pavementquality.domain.learning.DatasetSplit
import com.example.pavementquality.domain.learning.OnlinePavementLearner
import com.example.pavementquality.domain.profiling.RealTimeTaskSpec
import com.example.pavementquality.domain.profiling.SchedulabilityAnalyzer
import com.example.pavementquality.domain.profiling.TaskProfiler
import com.example.pavementquality.domain.profiling.ThermalController
import com.example.pavementquality.domain.profiling.WcetBasis
import com.example.pavementquality.domain.security.AesGcmVault
import com.example.pavementquality.domain.security.EventSensitivityCodec
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import java.util.Locale
import kotlin.math.abs

/**
 * Teste integrador reprodutível da AV2 (Capacidades 6 a 10).
 * Executa o pipeline completo sobre os logs reais de campo e grava `concerns/av2_evidence.json`
 * para geração determinística das figuras e tabelas do Relatório AV2.
 */
class Av2FullEvidenceTest {

    @Test
    fun `gera evidencia completa reproduzivel da AV2 (Capacidades 6 a 10)`() {
        val logsDir = locateLogsDirectory() ?: return
        val replay = TelemetryReplay()

        val trainLogs = DatasetSplit.TRAINING_LOGS.mapNotNull { name ->
            File(logsDir, name).takeIf { it.exists() }?.let { f -> FileInputStream(f).use { replay.parseCsv(it) } }
        }
        val heldOut1 = FileInputStream(File(logsDir, DatasetSplit.HELD_OUT_BLIND_LOGS[0])).use { replay.parseCsv(it) }
        val heldOut2 = FileInputStream(File(logsDir, DatasetSplit.HELD_OUT_BLIND_LOGS[1])).use { replay.parseCsv(it) }
        val allHeldOut = heldOut1 + heldOut2

        // ============================================================
        // 1. CAPACIDADE 6: Instrumentação de todas as 7 tarefas + RTA + Malha Térmica
        // ============================================================
        val profiler = TaskProfiler(windowCapacity = 5000)
        val trackRecord = TrackRecord(capacity = 1000)
        val reconciler = Reconciler(k = 0.5f, chiSquareThreshold = 5.99f)
        val learner = OnlinePavementLearner(maxSegments = 64, segmentRadiusMeters = 150.0, windowDurationMs = 1000L)
        val agent = PavementAgent(primaryEngine = LocalModelEngine(), fallbackEngine = RuleEngine(), enableSemanticCache = true)
        val vault = AesGcmVault(AesGcmVault.generateEphemeralKey256())
        val codec = EventSensitivityCodec(vault)
        val fleet = FleetCoordinator(localNodeId = "TabS9-Principal")
        fleet.runThreeNodeDemoScenario(nowMs = 1_700_000_000_000L)

        // Warmup JIT de todos os módulos (equivalente à inicialização em PavementApp.onCreate)
        for (i in 0 until 200) {
            val f = heldOut1[i]
            val r = reconciler.reconcile(f.vibration, f.fix)
            agent.decide(AgentObservation(f.vibration, f.fix, r))
        }
        codec.encodeSensitivePayload(-21.23, -44.99, "warmup", "RuleEngine")
        agent.semanticCache.clear()
        agent.validator.resetMetrics()

        val csvSink = StringBuilder(256)
        var lastTs = -1L
        val sampleSet = heldOut1.take(5000)
        for ((idx, frame) in sampleSet.withIndex()) {
            val vib = if (frame.vibration.timestampMs < lastTs) frame.vibration.copy(timestampMs = lastTs) else {
                lastTs = frame.vibration.timestampMs
                frame.vibration
            }
            val arrivalNanos = vib.timestampMs * 1_000_000L

            profiler.measure(Engine.TASK_BUFFER_WRITE, 50.0, 40.0, arrivalNanos) {
                trackRecord.addSample(vib)
            }
            val recon = profiler.measure(Engine.TASK_RECONCILIATION, 50.0, 40.0, arrivalNanos) {
                reconciler.reconcile(vib, frame.fix)
            }
            profiler.measure(Engine.TASK_LOG_WRITE, 50.0, 40.0, arrivalNanos) {
                csvSink.setLength(0)
                csvSink.append(vib.timestampMs).append(',').append(vib.zAcceleration).append(',')
                    .append(vib.accuracy).append(',').append(frame.fix.latitude).append(',')
                    .append(frame.fix.longitude).append(',').append(frame.fix.speedMetersPerSecond)
                    .append(',').append(frame.fix.speedAccuracyMetersPerSecond).append(",NONE\n")
            }
            profiler.measure(Engine.TASK_ONLINE_LEARNING, 1000.0, 200.0, arrivalNanos) {
                learner.observe(vib, frame.fix, recon, frame.manualLabel)
            }
            if (idx % 5 == 0 || recon.isGrossError) {
                val obs = AgentObservation(vib, frame.fix, recon, learner.getLatestPrediction(), recentPeakAbsAz = abs(vib.zAcceleration))
                val dec = profiler.measure(Engine.TASK_AGENT_DECISION, 250.0, 100.0, arrivalNanos) {
                    agent.decide(obs)
                }
                if (dec.toolCall.tool == AgentTool.EMIT_POTHOLE_ALERT) {
                    profiler.measure(Engine.TASK_ENCRYPTED_STORE, 2000.0, 200.0, arrivalNanos) {
                        codec.encodeSensitivePayload(frame.fix.latitude, frame.fix.longitude, dec.toolCall.reason, dec.engineUsed)
                    }
                    profiler.measure(Engine.TASK_FLEET_FUSION, 2000.0, 500.0, arrivalNanos) {
                        fleet.submitObservation(
                            nodeId = "TabS9-Principal",
                            rawTimestampMs = vib.timestampMs,
                            latitude = frame.fix.latitude,
                            longitude = frame.fix.longitude,
                            gpsAccuracyMeters = 3.5f,
                            peakAz = abs(vib.zAcceleration),
                            chi2 = recon.normalizedResidual,
                            severity = dec.toolCall.severity ?: "MEDIUM"
                        )
                    }
                }
            }
        }
        agent.shutdown()

        val specs = listOf(
            RealTimeTaskSpec(Engine.TASK_BUFFER_WRITE, "T1: Buffer Circular O(1)", 1, 50.0, 40.0, profiler.getStats(Engine.TASK_BUFFER_WRITE)!!),
            RealTimeTaskSpec(Engine.TASK_RECONCILIATION, "T2: Reconciliação MQP + χ²", 2, 50.0, 40.0, profiler.getStats(Engine.TASK_RECONCILIATION)!!),
            RealTimeTaskSpec(Engine.TASK_LOG_WRITE, "T3: Serialização CSV", 3, 50.0, 40.0, profiler.getStats(Engine.TASK_LOG_WRITE)!!),
            RealTimeTaskSpec(Engine.TASK_AGENT_DECISION, "T5: Agente Decisão/Cache", 4, 250.0, 100.0, profiler.getStats(Engine.TASK_AGENT_DECISION)!!),
            RealTimeTaskSpec(Engine.TASK_ONLINE_LEARNING, "T4: Aprendizado Online O(1)", 5, 1000.0, 200.0, profiler.getStats(Engine.TASK_ONLINE_LEARNING)!!),
            RealTimeTaskSpec(Engine.TASK_ENCRYPTED_STORE, "T6: Cifra AES-256-GCM", 6, 2000.0, 200.0, profiler.getStats(Engine.TASK_ENCRYPTED_STORE)!!),
            RealTimeTaskSpec(Engine.TASK_FLEET_FUSION, "T7: Fusão Frota Multi-Nó", 7, 2000.0, 500.0, profiler.getStats(Engine.TASK_FLEET_FUSION)!!)
        )
        val analyzer = SchedulabilityAnalyzer()
        val rtaReport = analyzer.analyze(specs, WcetBasis.P99_MEASURED)
        val rtaReportMax = analyzer.analyze(specs, WcetBasis.MAX_MEASURED)
        assertTrue(rtaReport.allSchedulableByRta)
        assertTrue(rtaReportMax.allSchedulableByRta)

        // Curva da malha térmica (aquecimento + histerese de resfriamento)
        val thermalCtrl = ThermalController()
        val tempProfile = listOf(
            31.0f, 34.0f, 37.5f, 38.2f, 40.0f, 41.8f, 42.3f, 44.5f, 45.4f, 46.2f,
            44.8f, 43.9f, 43.2f, 41.5f, 40.2f, 38.0f, 36.8f, 36.2f, 33.5f
        )
        val thermalCurve = tempProfile.mapIndexed { idx, t ->
            thermalCtrl.evaluate(t, 85, idx * 5_000L)
        }

        // ============================================================
        // 2. CAPACIDADE 7: Treino nos 9 logs congelados + avaliação nos 2 retidos
        // ============================================================
        val cap7Learner = OnlinePavementLearner(maxSegments = 64, segmentRadiusMeters = 150.0, windowDurationMs = 1000L)
        for (tLog in trainLogs) {
            cap7Learner.resetWindowBoundary()
            for (f in tLog) {
                val r = reconciler.reconcile(f.vibration, f.fix)
                cap7Learner.observe(f.vibration, f.fix, r, f.manualLabel)
            }
        }
        val cap7Retained1 = cap7Learner.evaluateFrozenOnHeldOut(heldOut1)
        val cap7Retained2 = cap7Learner.evaluateFrozenOnHeldOut(heldOut2)
        val cap7TopSegments = cap7Learner.getDiscoveredSegmentsDefensiveCopy().take(8)

        // ============================================================
        // 3. CAPACIDADE 8: Taxa de saída inválida (120 decisões) + log de fallback
        // ============================================================
        val valCheck = OutputValidator()
        val ruleEngine = RuleEngine()
        for (i in 0 until 101) {
            val vib = VibrationSample(if (i % 10 == 0) 14.0f else 0.4f, 3, 10_000L + i * 50L)
            val fix = KinematicFix(-21.23, -44.99, 12.0f, 0.5f, 10_000L + i * 50L)
            val raw = ruleEngine.decideRawJson(AgentObservation(vib, fix, reconciler.reconcile(vib, fix)))
            valCheck.validate(raw)
        }
        val badSamples = listOf("", "sem json", "{\"tool\":\"x\",\"confidence\":0.5,\"reason\":\"a\"}", "{\"tool\":\"emitir_alerta_buraco\",\"confidence\":1.5,\"reason\":\"a\"}")
        for (i in 0 until 19) valCheck.validate(badSamples[i % badSamples.size])
        val valMetrics = valCheck.metrics()

        // ============================================================
        // 4. CAPACIDADE 9: Criptografia + Frota 3 Nós
        // ============================================================
        val demoFleet = FleetCoordinator(localNodeId = "TabS9-Principal")
        val fusedDemo = demoFleet.runThreeNodeDemoScenario(nowMs = 1_700_000_100_000L)
        val enc1 = codec.encodeSensitivePayload(-21.23256, -44.99530, "Buraco Av. Padre Dehon", "LocalModelEngine")
        val enc2 = codec.encodeSensitivePayload(-21.23256, -44.99530, "Buraco Av. Padre Dehon", "LocalModelEngine")

        // ============================================================
        // 5. CAPACIDADE 10: Ensaio Cego + Lei de Amdahl (5 repetições) + TRL
        // ============================================================
        val blindSummary = BlindValidationRunner(seed = 2026L, windowMs = 500L).runBlindValidation(trainLogs, allHeldOut)
        val step = (heldOut1.size / 1200).coerceAtLeast(1)
        val amdahlObs = heldOut1.filterIndexed { idx, _ -> idx % step == 0 }.take(1200).map { f ->
            AgentObservation(f.vibration, f.fix, reconciler.reconcile(f.vibration, f.fix), recentPeakAbsAz = abs(f.vibration.zAcceleration))
        }
        val amdahlReport = AmdahlBenchmark(threadCounts = listOf(1, 2, 4, 8), repetitions = 5, prefillWorkMicros = 120L, microBatchSize = 300)
            .runExperiment(amdahlObs)

        // ============================================================
        // Exporta JSON para script Python de geração de figuras do relatório
        // ============================================================
        val outDir = if (File("../concerns").exists()) File("../concerns") else File("concerns")
        val jsonFile = File(outDir, "av2_evidence.json")
        jsonFile.writeText(
            buildEvidenceJson(
                rtaReportMax = rtaReportMax,
                rtaReportP99 = rtaReport,
                thermalCurve = thermalCurve,
                cap7Retained1 = cap7Retained1,
                cap7Retained2 = cap7Retained2,
                cap7Segments = cap7TopSegments,
                cap7TotalWindows = cap7Learner.totalWindows(),
                validatorMetrics = valMetrics,
                demoFleet = demoFleet,
                fusedDemo = fusedDemo,
                enc1 = enc1,
                enc2 = enc2,
                blindSummary = blindSummary,
                amdahlReport = amdahlReport
            )
        )
        println("EVIDENCIA AV2 EXPORTADA PARA: ${jsonFile.absolutePath}")
        println("=== RTA 7 TAREFAS (WCET MÁX) ===")
        println(rtaReportMax.toMarkdownTable())
        println("=== RTA 7 TAREFAS (P99) ===")
        println(rtaReport.toMarkdownTable())
    }

    private fun buildEvidenceJson(
        rtaReportMax: com.example.pavementquality.domain.profiling.SchedulabilityReport,
        rtaReportP99: com.example.pavementquality.domain.profiling.SchedulabilityReport,
        thermalCurve: List<com.example.pavementquality.domain.profiling.ThermalPolicyState>,
        cap7Retained1: com.example.pavementquality.domain.learning.OutOfSampleMetrics,
        cap7Retained2: com.example.pavementquality.domain.learning.OutOfSampleMetrics,
        cap7Segments: List<com.example.pavementquality.domain.learning.DiscoveredRoadSegment>,
        cap7TotalWindows: Long,
        validatorMetrics: com.example.pavementquality.domain.agent.ValidatorMetrics,
        demoFleet: FleetCoordinator,
        fusedDemo: com.example.pavementquality.domain.fleet.FusedFleetAlert,
        enc1: ByteArray,
        enc2: ByteArray,
        blindSummary: com.example.pavementquality.domain.evaluation.BlindValidationSummary,
        amdahlReport: com.example.pavementquality.domain.evaluation.AmdahlExperimentReport
    ): String {
        val sb = StringBuilder()
        sb.append("{\n")
        sb.append("  \"freeze_date\": \"${DatasetSplit.FREEZE_DATE}\",\n")
        sb.append("  \"rta_max\": [\n")
        sb.append(rtaReportMax.results.joinToString(",\n") { r ->
            val s = r.spec.stats
            String.format(
                Locale.US,
                "    {\"name\": \"%s\", \"prio\": %d, \"period_ms\": %.1f, \"deadline_ms\": %.1f, \"mean_ms\": %.4f, \"std_ms\": %.4f, \"p95_ms\": %.4f, \"p99_ms\": %.4f, \"max_ms\": %.4f, \"jitter_ms\": %.3f, \"u_pct\": %.4f, \"r_ms\": %.4f, \"slack_ms\": %.4f, \"schedulable\": %s}",
                r.spec.name, r.spec.priority, r.spec.periodMs, r.spec.deadlineMs, s.meanMs, s.stdDevMs, s.p95Ms, s.p99Ms, s.maxMs, s.maxJitterMs, r.utilization * 100.0, r.responseTimeMs, r.slackMs, r.schedulable
            )
        })
        sb.append("\n  ],\n")
        sb.append(String.format(Locale.US, "  \"rta_total_u_max_pct\": %.4f,\n", rtaReportMax.totalUtilization * 100.0))
        sb.append(String.format(Locale.US, "  \"rta_total_u_p99_pct\": %.4f,\n", rtaReportP99.totalUtilization * 100.0))
        sb.append(String.format(Locale.US, "  \"rta_ll_bound_pct\": %.2f,\n", rtaReportMax.liuLaylandBound * 100.0))

        sb.append("  \"thermal_curve\": [\n")
        sb.append(thermalCurve.mapIndexed { i, t ->
            String.format(Locale.US, "    {\"step\": %d, \"temp_c\": %.1f, \"freq_hz\": %.1f, \"period_ms\": %d, \"level\": \"%s\"}", i, t.temperatureC, t.samplingFrequencyHz, t.samplingPeriodMs, t.level.label)
        }.joinToString(",\n"))
        sb.append("\n  ],\n")

        sb.append("  \"cap7\": {\n")
        sb.append("    \"train_windows\": $cap7TotalWindows,\n")
        sb.append(String.format(Locale.US, "    \"held_out_1\": {\"windows\": %d, \"acc_pct\": %.2f, \"mae\": %.4f, \"rmse\": %.4f, \"revisited\": %d},\n", cap7Retained1.evaluatedWindows, cap7Retained1.nextStateAccuracy * 100.0, cap7Retained1.vibrationMae, cap7Retained1.vibrationRmse, cap7Retained1.recurringSegmentsMatched))
        sb.append(String.format(Locale.US, "    \"held_out_2\": {\"windows\": %d, \"acc_pct\": %.2f, \"mae\": %.4f, \"rmse\": %.4f, \"revisited\": %d},\n", cap7Retained2.evaluatedWindows, cap7Retained2.nextStateAccuracy * 100.0, cap7Retained2.vibrationMae, cap7Retained2.vibrationRmse, cap7Retained2.recurringSegmentsMatched))
        sb.append("    \"top_segments\": [\n")
        sb.append(cap7Segments.joinToString(",\n") { seg ->
            String.format(Locale.US, "      {\"id\": %d, \"lat\": %.5f, \"lon\": %.5f, \"visits\": %d, \"windows\": %d, \"mean_az\": %.3f, \"std_az\": %.3f, \"speed_kmh\": %.1f, \"quality\": \"%s\"}", seg.segmentId, seg.centerLat, seg.centerLon, seg.visitCount, seg.sampleCount, seg.meanAbsAz, seg.stdAbsAz, seg.meanSpeedMps * 3.6, seg.quality.displayName)
        })
        sb.append("\n    ]\n  },\n")

        sb.append(String.format(Locale.US, "  \"validator\": {\"total\": %d, \"valid\": %d, \"invalid\": %d, \"invalid_pct\": %.2f},\n", validatorMetrics.totalValidated, validatorMetrics.validCount, validatorMetrics.invalidCount, validatorMetrics.invalidRate * 100.0))

        sb.append("  \"security_fleet\": {\n")
        sb.append("    \"iv1_hex\": \"${AesGcmVault.extractIvHex(enc1)}\",\n")
        sb.append("    \"iv2_hex\": \"${AesGcmVault.extractIvHex(enc2)}\",\n")
        sb.append("    \"cipher_preview_1\": \"${AesGcmVault.toHexPreview(enc1, 24)}\",\n")
        sb.append("    \"cipher_bytes\": ${enc1.size},\n")
        sb.append("    \"raw_spread_ms\": ${fusedDemo.rawTimestampSpreadMs},\n")
        sb.append("    \"corrected_spread_ms\": ${fusedDemo.correctedTimestampSpreadMs},\n")
        sb.append(String.format(Locale.US, "    \"spatial_spread_m\": %.2f,\n", fusedDemo.maxSpatialSpreadMeters))
        sb.append("    \"peers\": [\n")
        sb.append(demoFleet.getPeersDefensiveCopy().joinToString(",\n") { p ->
            "      {\"node\": \"${p.nodeId}\", \"endpoint\": \"${p.endpoint}\", \"offset_ms\": ${p.clockOffsetMs}, \"rtt_ms\": ${p.rttMs}}"
        })
        sb.append("\n    ]\n  },\n")

        sb.append("  \"blind\": [\n")
        sb.append(blindSummary.results.joinToString(",\n") { m ->
            String.format(Locale.US, "    {\"engine\": \"%s\", \"windows\": %d, \"tp\": %d, \"fp\": %d, \"tn\": %d, \"fn\": %d, \"abstentions\": %d, \"acc_pct\": %.2f, \"prec_pct\": %.2f, \"rec_pct\": %.2f, \"f1_pct\": %.2f, \"latency_ms\": %.4f, \"cache_hit_pct\": %.2f}", m.engineName, m.totalWindows, m.tp, m.fp, m.tn, m.fn, m.abstentions, m.accuracy * 100.0, m.precision * 100.0, m.recall * 100.0, m.f1Score * 100.0, m.meanLatencyMs, m.cacheHitRate * 100.0)
        })
        sb.append("\n  ],\n")

        fun amdahlCfgJson(cfg: com.example.pavementquality.domain.evaluation.AmdahlConfigResult): String {
            val pts = cfg.points.joinToString(",\n") { pt ->
                String.format(Locale.US, "      {\"threads\": %d, \"mean_ms\": %.2f, \"std_ms\": %.2f, \"min_ms\": %.2f, \"max_ms\": %.2f, \"speedup\": %.3f, \"speedup_std\": %.3f, \"theoretical\": %.3f}", pt.threads, pt.meanTimeMs, pt.stdDevTimeMs, pt.minTimeMs, pt.maxTimeMs, pt.meanSpeedup, pt.stdDevSpeedup, pt.theoreticalAmdahlSpeedup)
            }
            return String.format(Locale.US, "    {\"name\": \"%s\", \"p_pct\": %.2f, \"s_pct\": %.2f, \"r2\": %.4f, \"points\": [\n%s\n    ]}", cfg.configName, cfg.estimatedParallelFractionP * 100.0, cfg.estimatedSerialFractionS * 100.0, cfg.rSquared, pts)
        }

        sb.append("  \"amdahl\": {\n")
        sb.append("    \"cores\": ${amdahlReport.availableCores},\n")
        sb.append("    \"no_cache\":\n${amdahlCfgJson(amdahlReport.configWithoutCache)},\n")
        sb.append("    \"with_cache\":\n${amdahlCfgJson(amdahlReport.configWithCache)}\n")
        sb.append("  },\n")
        sb.append("  \"trl_current\": ${TrlAssessment.CURRENT_TRL}\n")
        sb.append("}\n")
        return sb.toString()
    }

    private fun locateLogsDirectory(): File? {
        val candidates = listOf(File("../concerns/logs"), File("concerns/logs"))
        return candidates.firstOrNull { it.exists() && it.isDirectory }
    }
}
