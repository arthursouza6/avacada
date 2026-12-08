package com.example.pavementquality.domain

import com.example.pavementquality.domain.agent.*
import com.example.pavementquality.domain.profiling.ThermalController
import com.example.pavementquality.domain.profiling.ThermalLevel
import com.example.pavementquality.domain.profiling.ThermalPolicyState
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import java.util.Locale
import kotlin.math.abs

/**
 * Testes da Capacidade 8 — Agente, Validação Estruturada, Abstenção Calibrada,
 * Cache Semântico e Degradação Graciosa com Modelo Removido em Execução.
 */
class PavementAgentTest {

    private val reconciler = Reconciler(k = 0.5f, chiSquareThreshold = 5.99f)

    private fun makeObs(
        zAccel: Float,
        speedMps: Float,
        accelAcc: Int = 3,
        speedAcc: Float = 0.5f,
        thermal: ThermalPolicyState = ThermalPolicyState(),
        ts: Long = 10_000L,
        recentPeak: Float = abs(zAccel),
        recentGrossCount: Int = 1
    ): AgentObservation {
        val vib = VibrationSample(zAccel, accelAcc, ts)
        val fix = KinematicFix(-21.23, -44.99, speedMps, speedAcc, ts)
        val recon = reconciler.reconcile(vib, fix)
        return AgentObservation(
            vibration = vib,
            fix = fix,
            reconciled = recon,
            thermalState = thermal,
            recentPeakAbsAz = recentPeak,
            recentGrossErrorCount = recentGrossCount
        )
    }

    @Test
    fun `OutputValidator extrai JSON cercado de texto, rejeita invalidos e mede taxa em 120 decisoes`() {
        val validator = OutputValidator()

        // JSON válido cercado de texto solto / markdown (Seção 6.6)
        val wrapped = "Aqui está a decisão:\n```json\n{\"tool\":\"emitir_alerta_buraco\",\"severity\":\"HIGH\",\"confidence\":0.91,\"reason\":\"Impacto severo\"}\n```"
        val resValid = validator.validate(wrapped)
        assertTrue(resValid is ValidationResult.Valid)
        val call = (resValid as ValidationResult.Valid).toolCall
        assertEquals(AgentTool.EMIT_POTHOLE_ALERT, call.tool)
        assertEquals("HIGH", call.severity)
        assertEquals(0.91, call.confidence, 1e-4)

        // 100 saídas válidas do RuleEngine + 19 saídas propositalmente corrompidas = 120 decisões
        val ruleEngine = RuleEngine()
        for (i in 0 until 100) {
            val az = if (i % 10 == 0) 14.0f else 0.4f
            val raw = ruleEngine.decideRawJson(makeObs(az, 12.0f, ts = 10_000L + i * 50L))
            assertTrue(validator.validate(raw) is ValidationResult.Valid)
        }

        val badOutputs = listOf(
            "",
            "sem json nenhum",
            "{\"tool\":\"ferramenta_inventada\",\"confidence\":0.8,\"reason\":\"teste\"}",
            "{\"tool\":\"emitir_alerta_buraco\",\"confidence\":0.8,\"reason\":\"sem severity\"}",
            "{\"tool\":\"emitir_alerta_buraco\",\"severity\":\"EXTREMO\",\"confidence\":0.8,\"reason\":\"severity invalida\"}",
            "{\"tool\":\"reconfigurar_amostragem\",\"target_period_ms\":77,\"confidence\":0.8,\"reason\":\"periodo invalido\"}",
            "{\"tool\":\"manter_monitoramento_normal\",\"confidence\":1.5,\"reason\":\"confianca fora de faixa\"}",
            "{\"tool\":\"manter_monitoramento_normal\",\"confidence\":0.8,\"reason\":\"\"}",
            "{malformado: true}"
        )
        for (i in 0 until 19) {
            val raw = badOutputs[i % badOutputs.size]
            assertTrue("Deveria rejeitar: $raw", validator.validate(raw) is ValidationResult.Invalid)
        }

        val metrics = validator.metrics()
        println("=== CAPACIDADE 8: CATÁLOGO DE FERRAMENTAS & TAXA DE SAÍDA INVÁLIDA ===")
        println(AgentToolCatalog.toMarkdownSchema())
        println(
            String.format(
                Locale.US,
                "Validações=%d | Válidas=%d | Inválidas=%d | Taxa de saída inválida=%.2f%%",
                metrics.totalValidated, metrics.validCount, metrics.invalidCount, metrics.invalidRate * 100.0
            )
        )
        assertEquals(120L, metrics.totalValidated)
        assertEquals(19L, metrics.invalidCount)
    }

    @Test
    fun `degradacao graciosa continua operando pelo RuleEngine com modelo removido, corrompido, lento ou em excecao`() {
        val model = LocalModelEngine(isEnabled = true)
        var lastAppliedPeriod: Long? = null
        val agent = PavementAgent(
            primaryEngine = model,
            fallbackEngine = RuleEngine(),
            latencyBudgetMs = 25L,
            enableSemanticCache = false,
            onReconfigureSamplingPeriod = { lastAppliedPeriod = it }
        )

        try {
            val potholeObs = makeObs(zAccel = 18.5f, speedMps = 15.0f, recentPeak = 18.5f, recentGrossCount = 2)

            // 1. Modelo ativo decide normalmente
            val d1 = agent.decide(potholeObs)
            assertFalse(d1.usedFallback)
            assertEquals(model.engineName, d1.engineUsed)
            assertEquals(AgentTool.EMIT_POTHOLE_ALERT, d1.toolCall.tool)

            // 2. Modelo REMOVIDO em execução (critério de aprovação obrigatório da Cap. 8!)
            agent.replacePrimaryEngine(null)
            val d2 = agent.decide(potholeObs)
            assertTrue(d2.usedFallback)
            assertEquals("RuleEngine", d2.engineUsed)
            assertEquals(AgentTool.EMIT_POTHOLE_ALERT, d2.toolCall.tool)

            // 3. Recoloca modelo, injeta JSON corrompido -> OutputValidator rejeita -> fallback automático
            agent.replacePrimaryEngine(model)
            model.simulatedFault = SimulatedModelFault.CORRUPT_JSON
            val d3 = agent.decide(potholeObs)
            assertTrue(d3.usedFallback)
            assertEquals("RuleEngine", d3.engineUsed)
            assertEquals(AgentTool.EMIT_POTHOLE_ALERT, d3.toolCall.tool)

            // 4. Ferramenta inexistente -> rejeitada -> fallback
            model.simulatedFault = SimulatedModelFault.UNKNOWN_TOOL
            val d4 = agent.decide(potholeObs)
            assertTrue(d4.usedFallback)
            assertEquals("RuleEngine", d4.engineUsed)

            // 5. Exceção em tempo de execução -> NUNCA propaga -> fallback
            model.simulatedFault = SimulatedModelFault.RUNTIME_EXCEPTION
            val d5 = agent.decide(potholeObs)
            assertTrue(d5.usedFallback)
            assertEquals("RuleEngine", d5.engineUsed)

            // 6. Timeout acima do orçamento de 25ms -> cancela e recua para RuleEngine
            model.simulatedFault = SimulatedModelFault.LATENCY_TIMEOUT
            val d6 = agent.decide(potholeObs)
            assertTrue(d6.usedFallback)
            assertTrue(d6.fallbackReason!!.contains("Orçamento de latência"))
            assertEquals("RuleEngine", d6.engineUsed)

            // 7. Fechamento da malha térmica: reconfigura amostragem da Camada 1
            model.simulatedFault = SimulatedModelFault.NONE
            val thermalCtrl = ThermalController()
            val hotState = thermalCtrl.evaluate(43.5f, 80, 20_000L)
            assertEquals(ThermalLevel.HOT, hotState.level)
            val d7 = agent.decide(makeObs(zAccel = 0.5f, speedMps = 10.0f, thermal = hotState))
            assertEquals(AgentTool.RECONFIGURE_SAMPLING, d7.toolCall.tool)
            assertEquals(200L, d7.appliedReconfigurationPeriodMs)
            assertEquals(200L, lastAppliedPeriod)

            println("=== CAPACIDADE 8: LOG DE RECUO SEGURO E MALHA FECHADA ===")
            listOf(d1, d2, d3, d4, d5, d6, d7).forEach { r ->
                println("  #${r.sequenceId} | motor=${r.engineUsed} | fallback=${r.usedFallback} | tool=${r.toolCall.tool.toolName} | motivo_fb=${r.fallbackReason ?: "-"}")
            }
        } finally {
            agent.shutdown()
        }
    }

    @Test
    fun `abstencao calibrada por limiar e acionada quando corroboracao e fraca`() {
        val agent = PavementAgent(
            primaryEngine = LocalModelEngine(isEnabled = true),
            fallbackEngine = RuleEngine(),
            enableSemanticCache = false
        )
        try {
            // Warmup da thread do executor para evitar timeout de cold-start JVM
            agent.decide(makeObs(zAccel = 0.3f, speedMps = 10.0f))

            // Sensor de acelerômetro com acurácia baixa (1) e GPS impreciso (±3.8 m/s) em vibração moderada
            val weakObs = makeObs(
                zAccel = 4.2f,
                speedMps = 4.0f,
                accelAcc = 1,
                speedAcc = 3.8f,
                recentPeak = 4.2f,
                recentGrossCount = 1
            )
            val dModel = agent.decide(weakObs)
            assertFalse("Modelo local deve responder dentro do orçamento sem fallback", dModel.usedFallback)
            assertEquals(
                "Modelo local deve se abster sob corroboração fraca",
                AgentTool.ABSTAIN_INSUFFICIENT_EVIDENCE,
                dModel.toolCall.tool
            )

            // Também valida abstenção no RuleEngine (modelo removido)
            agent.replacePrimaryEngine(null)
            val dRule = agent.decide(weakObs)
            assertEquals(
                "RuleEngine deve se abster sob corroboração fraca",
                AgentTool.ABSTAIN_INSUFFICIENT_EVIDENCE,
                dRule.toolCall.tool
            )

            println("=== CAPACIDADE 8: LOG DE ABSTENÇÃO EM AÇÃO ===")
            println("  LocalModel: ${dModel.toolCall.rawJson}")
            println("  RuleEngine: ${dRule.toolCall.rawJson}")
        } finally {
            agent.shutdown()
        }
    }

    @Test
    fun `cache semantico reduz latencia de inferencia e compara RuleEngine vs LocalModelEngine em dados reais`() {
        val logFile = listOf(
            File("../concerns/logs/pavement_log_20261024_165517.csv"),
            File("concerns/logs/pavement_log_20261024_165517.csv")
        ).firstOrNull { it.exists() }

        val frames = if (logFile != null) {
            FileInputStream(logFile).use { TelemetryReplay().parseCsv(it) }.take(600)
        } else {
            List(300) { i ->
                val ts = 100_000L + i * 50L
                val az = if (i % 40 == 0) 12.5f else 0.5f
                TelemetryReplay.TelemetryFrame(
                    VibrationSample(az, 3, ts),
                    KinematicFix(-21.23, -44.99, 10.0f, 0.5f, ts)
                )
            }
        }

        // Constrói observações com pico recente de 1s
        val observations = frames.mapIndexed { idx, f ->
            val start = (idx - 10).coerceAtLeast(0)
            var peak = 0f
            for (j in start..idx) {
                val a = abs(frames[j].vibration.zAcceleration)
                if (a > peak) peak = a
            }
            val recon = reconciler.reconcile(f.vibration, f.fix)
            AgentObservation(
                vibration = f.vibration,
                fix = f.fix,
                reconciled = recon,
                recentPeakAbsAz = peak,
                recentGrossErrorCount = if (recon.isGrossError) 2 else 0
            )
        }

        // 1. RuleEngine puro (modelo removido)
        val ruleAgent = PavementAgent(primaryEngine = null, fallbackEngine = RuleEngine(), enableSemanticCache = false)
        // 2. LocalModelEngine SEM cache semântico (com custo realista de prefill = 150 µs)
        val modelNoCache = PavementAgent(
            primaryEngine = LocalModelEngine(simulatedPrefillMicros = 150L),
            fallbackEngine = RuleEngine(),
            enableSemanticCache = false
        )
        // 3. LocalModelEngine COM cache semântico (Anexo G.8)
        val modelWithCache = PavementAgent(
            primaryEngine = LocalModelEngine(simulatedPrefillMicros = 150L),
            fallbackEngine = RuleEngine(),
            enableSemanticCache = true
        )

        try {
            val ruleDecs = observations.map { ruleAgent.decide(it) }
            val modelNoCacheDecs = observations.map { modelNoCache.decide(it) }
            val modelCacheDecs = observations.map { modelWithCache.decide(it) }

            val ruleAvgMs = ruleDecs.map { it.latencyMs }.average()
            val noCacheAvgMs = modelNoCacheDecs.map { it.latencyMs }.average()
            val withCacheAvgMs = modelCacheDecs.map { it.latencyMs }.average()
            val cacheMetrics = modelWithCache.semanticCache.metrics()

            println("=== CAPACIDADE 8: COMPARATIVO NOS MESMOS DADOS REAIS (N=${observations.size}) ===")
            println("| Motor | Alertas | Normal | Abstenções | Latência média (ms) | Taxa Saída Inválida | Cache Hit Rate |")
            println("| :--- | :---: | :---: | :---: | :---: | :---: | :---: |")
            fun row(name: String, decs: List<AgentDecisionRecord>, invRate: Double, hitRate: String) {
                val alerts = decs.count { it.toolCall.tool == AgentTool.EMIT_POTHOLE_ALERT }
                val normal = decs.count { it.toolCall.tool == AgentTool.KEEP_NORMAL_MONITORING }
                val abstain = decs.count { it.toolCall.tool == AgentTool.ABSTAIN_INSUFFICIENT_EVIDENCE }
                val avg = decs.map { it.latencyMs }.average()
                println(String.format(Locale.US, "| %s | %d | %d | %d | %.4f | %.2f%% | %s |", name, alerts, normal, abstain, avg, invRate * 100.0, hitRate))
            }
            row("RuleEngine (determinístico)", ruleDecs, ruleAgent.validator.metrics().invalidRate, "N/A")
            row("LocalModelEngine (sem cache)", modelNoCacheDecs, modelNoCache.validator.metrics().invalidRate, "0.0%")
            row("LocalModelEngine (com cache)", modelCacheDecs, modelWithCache.validator.metrics().invalidRate, String.format(Locale.US, "%.1f%%", cacheMetrics.hitRate * 100.0))

            assertEquals(0.0, ruleAgent.validator.metrics().invalidRate, 1e-6)
            assertEquals(0.0, modelNoCache.validator.metrics().invalidRate, 1e-6)
            assertTrue("Cache semântico deve atingir hit rate > 30% em telemetria contínua", cacheMetrics.hitRate > 0.30)
            assertTrue("Cache semântico deve reduzir latência média ($withCacheAvgMs ms < $noCacheAvgMs ms)", withCacheAvgMs < noCacheAvgMs)
            assertTrue("RuleEngine deve ser rápido ($ruleAvgMs ms < 5ms)", ruleAvgMs < 5.0)
        } finally {
            ruleAgent.shutdown()
            modelNoCache.shutdown()
            modelWithCache.shutdown()
        }
    }
}
