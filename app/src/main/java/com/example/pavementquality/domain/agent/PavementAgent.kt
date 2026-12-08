package com.example.pavementquality.domain.agent

import com.example.pavementquality.domain.DomainConstraintException
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong

/**
 * Capacidade 8 — Laço do Agente (Perceber -> Decidir -> Validar -> Agir/Reconfigurar -> Fallback).
 *
 * Garantias contratuais:
 * 1. Respeita estritamente o orçamento de latência (`latencyBudgetMs`).
 * 2. Valida toda saída JSON pelo `OutputValidator`.
 * 3. Abstém-se com segurança (`declarar_evidencia_insuficiente`) quando a corroboração é fraca.
 * 4. NUNCA propaga exceção para a Camada 1 ou para a UI.
 * 5. Com o modelo primário removido, desabilitado, lento ou devolvendo saída inválida,
 *    recua automaticamente para o `RuleEngine` determinístico (degradação graciosa).
 */
class PavementAgent(
    @Volatile private var primaryEngine: DecisionEngine? = LocalModelEngine(),
    private val fallbackEngine: DecisionEngine = RuleEngine(),
    val validator: OutputValidator = OutputValidator(),
    val semanticCache: SemanticDecisionCache = SemanticDecisionCache(),
    private val latencyBudgetMs: Long = 25L,
    private val historyCapacity: Int = 200,
    var enableSemanticCache: Boolean = true,
    private val onReconfigureSamplingPeriod: ((Long) -> Unit)? = null
) {
    init {
        if (latencyBudgetMs <= 0L) throw DomainConstraintException("latencyBudgetMs deve ser positivo")
        if (historyCapacity <= 0) throw DomainConstraintException("historyCapacity deve ser positivo")
    }

    private val sequenceCounter = AtomicLong(1L)
    private val decisionHistory = ArrayDeque<AgentDecisionRecord>(historyCapacity)
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "PavementAgent-Inference").apply { isDaemon = true }
    }

    @Volatile
    private var totalDecisions: Long = 0L

    @Volatile
    private var fallbackCount: Long = 0L

    @Volatile
    private var abstentionCount: Long = 0L

    /**
     * Substitui ou remove o motor primário (modelo) em tempo de execução sem interromper o serviço.
     */
    fun replacePrimaryEngine(engine: DecisionEngine?) {
        primaryEngine = engine
        semanticCache.clear()
    }

    fun getPrimaryEngine(): DecisionEngine? = primaryEngine

    fun isModelActive(): Boolean = primaryEngine?.isAvailable() == true

    /**
     * Executa um ciclo completo do agente. NUNCA lança exceção.
     */
    fun decide(observation: AgentObservation): AgentDecisionRecord {
        val startNanos = System.nanoTime()
        val seq = sequenceCounter.getAndIncrement()

        var chosenCall: ToolCall? = null
        var engineUsed = fallbackEngine.engineName
        var usedFallback = false
        var fallbackReason: String? = null
        var usedCache = false

        try {
            val primary = primaryEngine
            val thermalAllowsModel = observation.thermalState.allowLocalModel

            if (primary != null && primary.isAvailable() && thermalAllowsModel) {
                val cacheTag = primary.engineName
                val cached = if (enableSemanticCache) {
                    semanticCache.lookup(observation, cacheTag)
                } else null

                if (cached != null) {
                    chosenCall = cached.first
                    engineUsed = cached.second
                    usedCache = true
                } else {
                    val outcome = invokeWithBudget(primary, observation)
                    if (outcome.first != null) {
                        chosenCall = outcome.first
                        engineUsed = primary.engineName
                        if (enableSemanticCache) {
                            semanticCache.put(observation, cacheTag, outcome.first!!, primary.engineName)
                        }
                    } else {
                        usedFallback = true
                        fallbackReason = outcome.second
                    }
                }
            } else {
                usedFallback = true
                fallbackReason = when {
                    primary == null -> "Modelo removido em execução (primaryEngine == null)"
                    !primary.isAvailable() -> "Modelo desabilitado ou indisponível em execução"
                    else -> "Modelo pausado pela malha térmica (${observation.thermalState.level.label})"
                }
            }

            // Recuo seguro obrigatório para o RuleEngine determinístico
            if (chosenCall == null) {
                val fbRaw = runCatching { fallbackEngine.decideRawJson(observation) }.getOrNull()
                val fbVal = validator.validate(fbRaw)
                if (fbVal is ValidationResult.Valid) {
                    chosenCall = fbVal.toolCall
                    engineUsed = fallbackEngine.engineName
                } else {
                    chosenCall = emergencyAbstentionCall("Fallback também retornou saída inválida")
                    engineUsed = "EmergencySafeGuard"
                }
            }
        } catch (t: Throwable) {
            // Garantia absoluta: nunca propagar exceção
            usedFallback = true
            fallbackReason = "Exceção interceptada: ${t.javaClass.simpleName}: ${t.message}"
            chosenCall = emergencyAbstentionCall(fallbackReason!!)
            engineUsed = "EmergencySafeGuard"
        }

        val finalCall = chosenCall!!

        // Fechamento da malha: se a ferramenta for `reconfigurar_amostragem`, aplica na Camada 1
        var appliedPeriod: Long? = null
        if (finalCall.tool == AgentTool.RECONFIGURE_SAMPLING && finalCall.targetPeriodMs != null) {
            appliedPeriod = finalCall.targetPeriodMs
            runCatching { onReconfigureSamplingPeriod?.invoke(finalCall.targetPeriodMs) }
        }

        val latencyMs = (System.nanoTime() - startNanos) / 1_000_000.0
        val record = AgentDecisionRecord(
            sequenceId = seq,
            timestampMs = observation.vibration.timestampMs,
            toolCall = finalCall,
            engineUsed = engineUsed,
            usedFallback = usedFallback,
            fallbackReason = fallbackReason,
            usedSemanticCache = usedCache,
            latencyMs = latencyMs,
            appliedReconfigurationPeriodMs = appliedPeriod
        )

        recordHistory(record)
        return record
    }

    private fun invokeWithBudget(
        engine: DecisionEngine,
        observation: AgentObservation
    ): Pair<ToolCall?, String?> {
        val future = executor.submit(Callable { engine.decideRawJson(observation) })
        val rawOutput: String = try {
            future.get(latencyBudgetMs, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            future.cancel(true)
            return Pair(null, "Orçamento de latência excedido (> ${latencyBudgetMs}ms)")
        } catch (t: Throwable) {
            future.cancel(true)
            val cause = t.cause ?: t
            return Pair(null, "Falha no motor primário (${cause.javaClass.simpleName}: ${cause.message})")
        }

        return when (val validated = validator.validate(rawOutput)) {
            is ValidationResult.Valid -> Pair(validated.toolCall, null)
            is ValidationResult.Invalid -> Pair(null, "Saída JSON inválida rejeitada pelo OutputValidator: ${validated.error}")
        }
    }

    private fun emergencyAbstentionCall(reason: String): ToolCall {
        val json = RuleEngine.buildJson(
            tool = AgentTool.ABSTAIN_INSUFFICIENT_EVIDENCE.toolName,
            confidence = 0.0,
            reason = reason
        )
        return ToolCall(
            tool = AgentTool.ABSTAIN_INSUFFICIENT_EVIDENCE,
            confidence = 0.0,
            reason = reason,
            rawJson = json
        )
    }

    @Synchronized
    private fun recordHistory(record: AgentDecisionRecord) {
        totalDecisions++
        if (record.usedFallback) fallbackCount++
        if (record.toolCall.tool == AgentTool.ABSTAIN_INSUFFICIENT_EVIDENCE) abstentionCount++
        if (decisionHistory.size >= historyCapacity) {
            decisionHistory.removeFirst()
        }
        decisionHistory.addLast(record)
    }

    @Synchronized
    fun getDecisionHistoryDefensiveCopy(): List<AgentDecisionRecord> = decisionHistory.toList()

    @Synchronized
    fun getSummary(): AgentSummary = AgentSummary(
        totalDecisions = totalDecisions,
        fallbackCount = fallbackCount,
        abstentionCount = abstentionCount,
        validatorMetrics = validator.metrics(),
        cacheMetrics = semanticCache.metrics()
    )

    fun shutdown() {
        executor.shutdownNow()
    }
}

data class AgentSummary(
    val totalDecisions: Long,
    val fallbackCount: Long,
    val abstentionCount: Long,
    val validatorMetrics: ValidatorMetrics,
    val cacheMetrics: SemanticCacheMetrics
)
