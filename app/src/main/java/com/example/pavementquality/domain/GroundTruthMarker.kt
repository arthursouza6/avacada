package com.example.pavementquality.domain

import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * Gerenciador de marcação manual em campo ("Botão estilo Waze") para coleta de Ground Truth real.
 *
 * Mantém um histórico em memória constante O(1) e uma janela ativa de rotulagem para associar
 * o clique humano às amostras gravadas no CSV, registrando também o pico de vibração recente
 * (compensando o tempo de reação humana de ~0.5s a 2.0s após passar no buraco).
 */
class GroundTruthMarker(
    private val historyCapacity: Int = 200,
    private val activeWindowMs: Long = 1500L,
    private val reactionLookbackMs: Long = 2000L
) {
    init {
        if (historyCapacity <= 0) throw DomainConstraintException("historyCapacity deve ser positivo")
        if (activeWindowMs < 0L) throw DomainConstraintException("activeWindowMs não pode ser negativo")
        if (reactionLookbackMs < 0L) throw DomainConstraintException("reactionLookbackMs não pode ser negativo")
    }

    private val idGenerator = AtomicLong(1L)
    private val reports = ArrayDeque<ManualRoadReport>(historyCapacity)

    private var activeLabel: RoadAnomalyLabel = RoadAnomalyLabel.NONE
    private var activeUntilMs: Long = 0L

    @Synchronized
    fun report(
        label: RoadAnomalyLabel,
        fix: KinematicFix?,
        trackRecord: TrackRecord?,
        latestReconciliation: ReconciledSample?,
        nowMs: Long = System.currentTimeMillis()
    ): ManualRoadReport {
        if (label == RoadAnomalyLabel.NONE) {
            throw DomainConstraintException("Selecione um tipo de evento válido para reportar")
        }

        // Busca o pico de aceleração vertical nos últimos reactionLookbackMs para compensar o tempo de reação
        val lookbackStart = (nowMs - reactionLookbackMs).coerceAtLeast(0L)
        val recentSamples = trackRecord?.getSamplesInWindow(lookbackStart, nowMs).orEmpty()
        val peakZ = recentSamples.maxByOrNull { abs(it.zAcceleration) }?.zAcceleration
            ?: latestReconciliation?.reconciledAz
            ?: 0f

        val report = ManualRoadReport(
            id = idGenerator.getAndIncrement(),
            label = label,
            timestampMs = nowMs,
            latitude = fix?.latitude ?: 0.0,
            longitude = fix?.longitude ?: 0.0,
            speedMetersPerSecond = fix?.speedMetersPerSecond ?: 0f,
            peakZAccel = peakZ,
            normalizedResidual = latestReconciliation?.normalizedResidual ?: 0f
        )

        if (reports.size >= historyCapacity) {
            reports.removeFirst()
        }
        reports.addLast(report)

        activeLabel = label
        activeUntilMs = nowMs + activeWindowMs
        return report
    }

    /**
     * Desfaz a última marcação manual caso o usuário tenha tocado por engano.
     */
    @Synchronized
    fun undoLast(): ManualRoadReport? {
        if (reports.isEmpty()) return null
        val removed = reports.removeLast()
        activeLabel = RoadAnomalyLabel.NONE
        activeUntilMs = 0L
        return removed
    }

    /**
     * Retorna o rótulo ativo para gravar na coluna `manual_label` do CSV no instante informado.
     */
    @Synchronized
    fun currentCsvLabel(nowMs: Long = System.currentTimeMillis()): RoadAnomalyLabel {
        return if (nowMs <= activeUntilMs) activeLabel else RoadAnomalyLabel.NONE
    }

    @Synchronized
    fun getReportsDefensiveCopy(): List<ManualRoadReport> = reports.toList()

    @Synchronized
    fun countByLabel(label: RoadAnomalyLabel): Int = reports.count { it.label == label }

    @Synchronized
    fun totalCount(): Int = reports.size

    @Synchronized
    fun clear() {
        reports.clear()
        activeLabel = RoadAnomalyLabel.NONE
        activeUntilMs = 0L
    }
}
