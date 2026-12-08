package com.example.pavementquality.domain.agent

import com.example.pavementquality.domain.KinematicFix
import com.example.pavementquality.domain.ReconciledSample
import com.example.pavementquality.domain.VibrationSample
import com.example.pavementquality.domain.learning.NextStatePrediction
import com.example.pavementquality.domain.profiling.ThermalPolicyState

/**
 * Catálogo oficial de ferramentas do Agente (Capacidade 8 + Anexo G.8).
 * Inclui explicitamente a 4ª saída obrigatória: `declarar_evidencia_insuficiente` (abstenção calibrada por limiar).
 */
enum class AgentTool(
    val toolName: String,
    val description: String,
    val requiredParams: List<String>
) {
    EMIT_POTHOLE_ALERT(
        toolName = "emitir_alerta_buraco",
        description = "Dispara alerta de anomalia severa de pavimento corroborada por vibração, velocidade e resíduo χ².",
        requiredParams = listOf("severity", "confidence", "reason")
    ),
    KEEP_NORMAL_MONITORING(
        toolName = "manter_monitoramento_normal",
        description = "Mantém monitoramento nominal quando a via está compatível com o perfil aprendido.",
        requiredParams = listOf("confidence", "reason")
    ),
    RECONFIGURE_SAMPLING(
        toolName = "reconfigurar_amostragem",
        description = "Fecha a malha reconfigurando o período de amostragem da Camada 1 (50, 100, 200 ou 500 ms).",
        requiredParams = listOf("target_period_ms", "confidence", "reason")
    ),
    ABSTAIN_INSUFFICIENT_EVIDENCE(
        toolName = "declarar_evidencia_insuficiente",
        description = "Abstenção segura por limiar quando a corroboração entre sensores ou a confiança é fraca.",
        requiredParams = listOf("confidence", "reason")
    );

    companion object {
        fun fromToolName(name: String?): AgentTool? =
            entries.firstOrNull { it.toolName.equals(name?.trim(), ignoreCase = false) }
    }
}

/**
 * Esquema formal do catálogo de ferramentas para documentação e auditoria (Seção 10.3 AV2).
 */
object AgentToolCatalog {
    val VALID_SEVERITIES = setOf("LOW", "MEDIUM", "HIGH")
    val VALID_PERIODS_MS = setOf(50L, 100L, 200L, 500L)

    fun toMarkdownSchema(): String {
        val sb = StringBuilder()
        sb.appendLine("| Ferramenta (`tool`) | Parâmetros obrigatórios | Restrições de validação | Finalidade |")
        sb.appendLine("| :--- | :--- | :--- | :--- |")
        for (t in AgentTool.entries) {
            val constraints = when (t) {
                AgentTool.EMIT_POTHOLE_ALERT -> "`severity ∈ {LOW, MEDIUM, HIGH}`, `confidence ∈ [0,1]`"
                AgentTool.RECONFIGURE_SAMPLING -> "`target_period_ms ∈ {50, 100, 200, 500}`, `confidence ∈ [0,1]`"
                AgentTool.KEEP_NORMAL_MONITORING -> "`confidence ∈ [0,1]`, `reason ≠ \"\"`"
                AgentTool.ABSTAIN_INSUFFICIENT_EVIDENCE -> "`confidence ∈ [0,1]`, `reason ≠ \"\"`"
            }
            sb.appendLine("| `${t.toolName}` | `${t.requiredParams.joinToString(", ")}` | $constraints | ${t.description} |")
        }
        return sb.toString()
    }
}

/**
 * Percepção imutável entregue ao Agente (sintetiza Camada 1 + Camada 2 + Malha Térmica).
 */
data class AgentObservation(
    val vibration: VibrationSample,
    val fix: KinematicFix,
    val reconciled: ReconciledSample,
    val prediction: NextStatePrediction? = null,
    val thermalState: ThermalPolicyState = ThermalPolicyState(),
    val recentPeakAbsAz: Float = kotlin.math.abs(vibration.zAcceleration),
    val recentGrossErrorCount: Int = if (reconciled.isGrossError) 1 else 0
)

/**
 * Chamada de ferramenta estruturada e validada pelo OutputValidator.
 */
data class ToolCall(
    val tool: AgentTool,
    val confidence: Double,
    val reason: String,
    val severity: String? = null,
    val targetPeriodMs: Long? = null,
    val rawJson: String
)

/**
 * Contrato substituível de motor de decisão.
 * "O agente é código seu. O modelo de linguagem/ML é peça substituível atrás de uma interface."
 */
interface DecisionEngine {
    val engineName: String
    val isModelBased: Boolean
    fun isAvailable(): Boolean
    fun decideRawJson(observation: AgentObservation): String
}

/**
 * Registro auditável de cada decisão tomada pelo laço do Agente.
 */
data class AgentDecisionRecord(
    val sequenceId: Long,
    val timestampMs: Long,
    val toolCall: ToolCall,
    val engineUsed: String,
    val usedFallback: Boolean,
    val fallbackReason: String?,
    val usedSemanticCache: Boolean,
    val latencyMs: Double,
    val appliedReconfigurationPeriodMs: Long?
)
