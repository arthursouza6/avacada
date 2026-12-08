package com.example.pavementquality.domain.profiling

import com.example.pavementquality.domain.DomainConstraintException
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.pow

/**
 * Especificação de uma tarefa periódica ou esporádica para análise de escalonabilidade
 * por prioridade fixa (Rate-Monotonic / Deadline-Monotonic).
 *
 * Convenção de prioridade: menor valor numérico = MAIOR prioridade (ex.: 1 > 2 > 3).
 */
data class RealTimeTaskSpec(
    val id: String,
    val name: String,
    val priority: Int,
    val periodMs: Double,
    val deadlineMs: Double,
    val stats: TaskTimingStats
) {
    init {
        if (priority <= 0) throw DomainConstraintException("Prioridade deve ser positiva (>= 1): $priority")
        if (periodMs <= 0.0) throw DomainConstraintException("Período T_i deve ser positivo: $periodMs")
        if (deadlineMs <= 0.0) throw DomainConstraintException("Prazo D_i deve ser positivo: $deadlineMs")
    }
}

enum class WcetBasis {
    MAX_MEASURED,
    P99_MEASURED
}

data class TaskSchedulabilityResult(
    val spec: RealTimeTaskSpec,
    val ciUsedMs: Double,
    val utilization: Double,
    val responseTimeMs: Double,
    val slackMs: Double,
    val schedulable: Boolean,
    val converged: Boolean
)

data class SchedulabilityReport(
    val basis: WcetBasis,
    val results: List<TaskSchedulabilityResult>,
    val totalUtilization: Double,
    val liuLaylandBound: Double,
    val passesLiuLayland: Boolean,
    val allSchedulableByRta: Boolean,
    val conclusion: String
) {
    /**
     * Gera tabela em Markdown pronta para auditoria e relatório da AV2.
     */
    fun toMarkdownTable(): String {
        val sb = StringBuilder()
        sb.appendLine("| Tarefa | Prio | T_i (ms) | D_i (ms) | C_i médio ± dp (ms) | P95 (ms) | P99 (ms) | C_i máx (ms) | Jitter máx (ms) | U_i (%) | R_i (ms) | Folga (ms) | Escalonável? |")
        sb.appendLine("| :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: |")
        for (r in results) {
            val s = r.spec.stats
            sb.appendLine(
                String.format(
                    Locale.US,
                    "| %s | %d | %.1f | %.1f | %.4f ± %.4f | %.4f | %.4f | %.4f | %.3f | %.3f%% | %.4f | %.4f | %s |",
                    r.spec.name,
                    r.spec.priority,
                    r.spec.periodMs,
                    r.spec.deadlineMs,
                    s.meanMs,
                    s.stdDevMs,
                    s.p95Ms,
                    s.p99Ms,
                    s.maxMs,
                    s.maxJitterMs,
                    r.utilization * 100.0,
                    r.responseTimeMs,
                    r.slackMs,
                    if (r.schedulable) "SIM" else "NÃO"
                )
            )
        }
        sb.appendLine()
        sb.appendLine(
            String.format(
                Locale.US,
                "**Utilização total (U):** %.4f%% | **Limite Liu & Layland (n=%d):** %.2f%% | **Conclusão:** %s",
                totalUtilization * 100.0,
                results.size,
                liuLaylandBound * 100.0,
                conclusion
            )
        )
        return sb.toString()
    }
}

/**
 * Analisador de Escalonabilidade por Prioridade Fixa (Response Time Analysis — Joseph & Pandya).
 *
 * Equação de ponto fixo para cada tarefa i:
 *   R_i^(0) = C_i
 *   R_i^(k+1) = C_i + sum_{j in hp(i)} ceil(R_i^(k) / T_j) * C_j
 *
 * Critério exato: a tarefa i é escalonável se e somente se R_i <= D_i.
 */
class SchedulabilityAnalyzer(private val maxIterations: Int = 1000) {

    fun analyze(
        tasks: List<RealTimeTaskSpec>,
        basis: WcetBasis = WcetBasis.MAX_MEASURED
    ): SchedulabilityReport {
        if (tasks.isEmpty()) {
            throw DomainConstraintException("Lista de tarefas não pode ser vazia para análise de escalonabilidade")
        }

        // Ordena por prioridade crescente (1 = mais prioritária)
        val sorted = tasks.sortedBy { it.priority }
        val results = mutableListOf<TaskSchedulabilityResult>()

        for (i in sorted.indices) {
            val current = sorted[i]
            val ci = selectCi(current.stats, basis)
            val higherPriority = sorted.subList(0, i)

            var rPrev = ci
            var converged = false
            var rNext = ci

            for (iter in 0 until maxIterations) {
                var interference = 0.0
                for (hp in higherPriority) {
                    val cj = selectCi(hp.stats, basis)
                    val activations = if (rPrev == 0.0) 0.0 else ceil(rPrev / hp.periodMs)
                    interference += activations * cj
                }
                rNext = ci + interference

                if (rNext > current.deadlineMs) {
                    // Já violou o prazo D_i — pode encerrar imediatamente
                    converged = false
                    break
                }
                if (kotlin.math.abs(rNext - rPrev) < 1e-9) {
                    converged = true
                    break
                }
                rPrev = rNext
            }

            val schedulable = converged && rNext <= current.deadlineMs
            val slack = current.deadlineMs - rNext
            val utilization = ci / current.periodMs

            results.add(
                TaskSchedulabilityResult(
                    spec = current,
                    ciUsedMs = ci,
                    utilization = utilization,
                    responseTimeMs = rNext,
                    slackMs = slack,
                    schedulable = schedulable,
                    converged = converged
                )
            )
        }

        val totalU = results.sumOf { it.utilization }
        val n = results.size
        val llBound = n * (2.0.pow(1.0 / n) - 1.0)
        val passesLL = totalU <= llBound
        val allRta = results.all { it.schedulable }

        val conclusion = when {
            allRta && passesLL ->
                "ESCALONÁVEL (aprovado tanto pelo critério suficiente de Liu & Layland quanto pelo teste exato de Tempo de Resposta RTA: R_i <= D_i para todas as $n tarefas)."
            allRta && !passesLL ->
                "ESCALONÁVEL pelo teste exato de Tempo de Resposta (R_i <= D_i para todas as $n tarefas), embora a utilização total exceda o limite suficiente de Liu & Layland."
            else -> {
                val failing = results.filter { !it.schedulable }.joinToString(", ") { it.spec.name }
                "NÃO ESCALONÁVEL — violação de prazo (R_i > D_i) nas tarefas: $failing."
            }
        }

        return SchedulabilityReport(
            basis = basis,
            results = results,
            totalUtilization = totalU,
            liuLaylandBound = llBound,
            passesLiuLayland = passesLL,
            allSchedulableByRta = allRta,
            conclusion = conclusion
        )
    }

    private fun selectCi(stats: TaskTimingStats, basis: WcetBasis): Double {
        return when (basis) {
            WcetBasis.MAX_MEASURED -> stats.maxMs
            WcetBasis.P99_MEASURED -> stats.p99Ms
        }
    }
}
