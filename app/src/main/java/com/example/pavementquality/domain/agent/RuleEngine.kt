package com.example.pavementquality.domain.agent

import com.example.pavementquality.domain.profiling.ThermalLevel
import java.util.Locale
import kotlin.math.abs

/**
 * Motor Determinístico de Regras (Capacidade 8 — Obrigatório, piso de comportamento).
 *
 * Implementa as 4 saídas oficiais do catálogo:
 * 1. `reconfigurar_amostragem` (malha térmica / adaptação de cadência)
 * 2. `declarar_evidencia_insuficiente` (abstenção calibrada por limiar — Anexo G.8)
 * 3. `emitir_alerta_buraco` (anomalia severa corroborada)
 * 4. `manter_monitoramento_normal` (via nominal)
 */
class RuleEngine(
    private val chiSquareHighThreshold: Double = 6.5,
    private val chiSquareAmbiguousLow: Double = 3.84,
    private val minImpactAbsAz: Double = 4.5,
    private val maxTrustedSpeedAccMps: Double = 2.5
) : DecisionEngine {

    override val engineName: String = "RuleEngine"
    override val isModelBased: Boolean = false

    override fun isAvailable(): Boolean = true

    override fun decideRawJson(observation: AgentObservation): String {
        val absAz = abs(observation.vibration.zAcceleration).toDouble()
        val peakAz = observation.recentPeakAbsAz.toDouble()
        val chi2 = observation.reconciled.normalizedResidual.toDouble()
        val speedMps = observation.fix.speedMetersPerSecond.toDouble()
        val speedAcc = observation.fix.speedAccuracyMetersPerSecond.toDouble()
        val accelAcc = observation.vibration.accuracy
        val thermal = observation.thermalState

        // 1. Fechamento de malha térmica: se temperatura exige recuo ou retorno de cadência
        if (thermal.level == ThermalLevel.HOT || thermal.level == ThermalLevel.CRITICAL) {
            return buildJson(
                tool = AgentTool.RECONFIGURE_SAMPLING.toolName,
                confidence = 0.96,
                targetPeriodMs = thermal.samplingPeriodMs,
                reason = "Malha térmica em nível ${thermal.level.label} (${String.format(Locale.US, "%.1f", thermal.temperatureC)}°C): reduzindo período para ${thermal.samplingPeriodMs}ms."
            )
        }

        // 2. Abstenção por limiar (Anexo G.8): corroboração fraca ou sensor degradado
        val weakSensorQuality = accelAcc <= 1 || speedAcc > maxTrustedSpeedAccMps
        val ambiguousZone = (chi2 in chiSquareAmbiguousLow..chiSquareHighThreshold && absAz < minImpactAbsAz) ||
            (absAz in 3.0..minImpactAbsAz && speedMps < 2.0)

        if (weakSensorQuality && (observation.reconciled.isGrossError || absAz >= 2.5)) {
            return buildJson(
                tool = AgentTool.ABSTAIN_INSUFFICIENT_EVIDENCE.toolName,
                confidence = 0.42,
                reason = "Corroboração fraca: acurácia do acelerômetro=$accelAcc e incerteza GPS=±${String.format(Locale.US, "%.2f", speedAcc)} m/s."
            )
        }
        if (ambiguousZone && observation.recentGrossErrorCount <= 1) {
            return buildJson(
                tool = AgentTool.ABSTAIN_INSUFFICIENT_EVIDENCE.toolName,
                confidence = 0.48,
                reason = "Zona ambígua (χ²=${String.format(Locale.US, "%.2f", chi2)}, |az|=${String.format(Locale.US, "%.2f", absAz)} m/s²) sem repetição corroborada."
            )
        }

        // 3. Alerta de buraco corroborado por erro grosseiro MQP + impacto vertical mínimo
        val corroboratedImpact = (observation.reconciled.isGrossError && (absAz >= minImpactAbsAz || peakAz >= minImpactAbsAz)) ||
            (absAz >= 6.0 && speedMps >= 2.0)

        if (corroboratedImpact) {
            val severity = when {
                absAz >= 10.0 || peakAz >= 12.0 -> "HIGH"
                absAz >= 6.5 || peakAz >= 7.5 -> "MEDIUM"
                else -> "LOW"
            }
            val conf = (0.70 + (chi2 / 50.0).coerceAtMost(0.28)).coerceIn(0.70, 0.98)
            return buildJson(
                tool = AgentTool.EMIT_POTHOLE_ALERT.toolName,
                confidence = conf,
                severity = severity,
                reason = "Impacto corroborado (|az|=${String.format(Locale.US, "%.2f", absAz)} m/s², χ²=${String.format(Locale.US, "%.2f", chi2)}, v=${String.format(Locale.US, "%.1f", speedMps * 3.6)} km/h)."
            )
        }

        // 4. Condição nominal
        val normalConf = (0.95 - (absAz / 12.0).coerceAtMost(0.25)).coerceIn(0.65, 0.95)
        return buildJson(
            tool = AgentTool.KEEP_NORMAL_MONITORING.toolName,
            confidence = normalConf,
            reason = "Via nominal dentro do envelope físico (|az|=${String.format(Locale.US, "%.2f", absAz)} m/s², χ²=${String.format(Locale.US, "%.2f", chi2)})."
        )
    }

    companion object {
        fun buildJson(
            tool: String,
            confidence: Double,
            reason: String,
            severity: String? = null,
            targetPeriodMs: Long? = null
        ): String {
            val safeReason = reason.replace("\\", "\\\\").replace("\"", "\\\"")
            val sb = StringBuilder()
            sb.append("{\"tool\":\"").append(tool).append("\"")
            sb.append(",\"confidence\":").append(String.format(Locale.US, "%.4f", confidence.coerceIn(0.0, 1.0)))
            if (severity != null) {
                sb.append(",\"severity\":\"").append(severity).append("\"")
            }
            if (targetPeriodMs != null) {
                sb.append(",\"target_period_ms\":").append(targetPeriodMs)
            }
            sb.append(",\"reason\":\"").append(safeReason).append("\"}")
            return sb.toString()
        }
    }
}
