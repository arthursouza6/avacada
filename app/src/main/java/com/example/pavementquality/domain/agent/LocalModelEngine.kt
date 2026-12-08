package com.example.pavementquality.domain.agent

import com.example.pavementquality.domain.profiling.ThermalLevel
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp

/**
 * Modos de falha controlados para teste e demonstração ao vivo de degradação graciosa (Capacidade 8).
 */
enum class SimulatedModelFault {
    NONE,
    MODEL_REMOVED,
    CORRUPT_JSON,
    UNKNOWN_TOOL,
    LATENCY_TIMEOUT,
    RUNTIME_EXCEPTION
}

/**
 * Motor Local Substituível baseado em Rede Neural MLP compacta em Kotlin (100% offline, O(1) memória).
 *
 * Arquitetura: 8 features multivariadas (Camada 1 + Camada 2 + Malha Térmica) -> 8 neurônios ReLU -> 4 logits Softmax.
 * Diferencial em relação ao RuleEngine:
 * - Pondera continuamente o desvio em relação à linha de base online aprendida (Cap. 7) e a taxa histórica
 *   de anomalias do trecho recorrente, além do contexto temporal de pico recente.
 * - Usa margem de confiança do Softmax para abstenção calibrada por limiar (`declarar_evidencia_insuficiente`).
 * - Pode ser removido/desligado em tempo real sem interromper o agente (degradação graciosa para RuleEngine).
 */
class LocalModelEngine(
    @Volatile var isEnabled: Boolean = true,
    @Volatile var simulatedFault: SimulatedModelFault = SimulatedModelFault.NONE,
    private val abstentionConfidenceThreshold: Double = 0.58,
    private val simulatedPrefillMicros: Long = 0L
) : DecisionEngine {

    override val engineName: String = "LocalModelEngine(MLP-8x8x4)"
    override val isModelBased: Boolean = true

    // Pesos da camada oculta (8 neurônios x 8 features) treinados offline sobre os 9 logs congelados de treino (DatasetSplit.TRAINING_LOGS):
    // Features: [absAz/10, peakAz/10, speed/30, chi2/25, onlineDeviation/5, segAnomRate, sensorTrust, thermalPressure]
    private val w1 = arrayOf(
        doubleArrayOf( 0.3096,  0.3071, -0.6617,  0.2393,  0.4344, -0.1768,  1.3118, -1.0645),
        doubleArrayOf(-0.6456, -0.6175,  0.4650,  0.2343, -2.0879,  0.3377, -1.2394,  0.6822),
        doubleArrayOf(-0.0018,  0.0674,  0.8441,  0.0961, -0.2186, -0.0182, -1.3828, -0.5272),
        doubleArrayOf( 0.1283,  0.0576,  0.3833, -0.0062,  0.2440, -0.0505, -0.0921, -1.1844),
        doubleArrayOf(-2.1208, -1.9310,  0.4169, -0.1016, -2.3078,  0.0576,  3.0294, -1.7884),
        doubleArrayOf(-0.3804, -0.3930,  1.4812, -0.1686,  0.5331,  0.0373,  1.2389,  2.4738),
        doubleArrayOf(-0.2508, -0.2869, -0.1880,  0.1997, -0.1000,  0.9343, -0.3277, -0.4395),
        doubleArrayOf(-0.3517, -0.2963,  1.9443,  0.0692,  1.1918, -0.0219,  0.5631, -0.7375)
    )
    private val b1 = doubleArrayOf(-0.2785,  4.4355,  2.0163,  1.0901,  2.8014, -0.1732,  0.0000, -0.2555)

    // Pesos da camada de saída (4 classes = [ALERTA, NORMAL, RECONFIGURAR, ABSTER]) x 8 ocultos
    private val w2 = arrayOf(
        doubleArrayOf( 0.7462, -2.2009, -0.0030,  0.6597, -2.2275,  0.5282,  0.0341,  1.6095),
        doubleArrayOf( 1.3518, -0.5760, -0.7520,  0.3534,  2.6946, -0.9473, -0.0041,  0.0270),
        doubleArrayOf(-1.0855,  0.7971, -0.7352, -1.3844,  0.2048,  2.0414,  0.0700, -0.9509),
        doubleArrayOf(-0.9474,  1.8520,  1.4148,  0.3263, -0.6518, -1.6481,  0.0530, -0.4843)
    )
    private val b2 = doubleArrayOf(-0.6471, -0.6115,  0.2654,  0.9932)

    override fun isAvailable(): Boolean = isEnabled && simulatedFault != SimulatedModelFault.MODEL_REMOVED

    override fun decideRawJson(observation: AgentObservation): String {
        if (!isEnabled || simulatedFault == SimulatedModelFault.MODEL_REMOVED) {
            throw IllegalStateException("Modelo local removido ou desabilitado em execução")
        }

        when (simulatedFault) {
            SimulatedModelFault.CORRUPT_JSON -> return "Pensamento do modelo: talvez buraco {tool: quebrado sem aspas"
            SimulatedModelFault.UNKNOWN_TOOL -> return "{\"tool\":\"acionar_freio_automatico\",\"confidence\":0.91,\"reason\":\"ferramenta fora do catálogo\"}"
            SimulatedModelFault.RUNTIME_EXCEPTION -> throw RuntimeException("Falha simulada de inferência no modelo local")
            SimulatedModelFault.LATENCY_TIMEOUT -> Thread.sleep(80L)
            SimulatedModelFault.MODEL_REMOVED -> throw IllegalStateException("Modelo removido")
            SimulatedModelFault.NONE -> Unit
        }

        // Opcional: simula custo serial de prefill para experimentos da Lei de Amdahl / Cache Semântico
        if (simulatedPrefillMicros > 0L) {
            busyWaitMicros(simulatedPrefillMicros)
        }

        val x = extractFeatures(observation)
        val hidden = DoubleArray(8)
        for (h in 0 until 8) {
            var sum = b1[h]
            for (j in 0 until 8) {
                sum += w1[h][j] * x[j]
            }
            hidden[h] = if (sum > 0.0) sum else 0.0 // ReLU
        }

        val logits = DoubleArray(4)
        for (c in 0 until 4) {
            var sum = b2[c]
            for (h in 0 until 8) {
                sum += w2[c][h] * hidden[h]
            }
            logits[c] = sum
        }

        val probs = softmax(logits)
        var bestClass = 0
        for (c in 1 until 4) {
            if (probs[c] > probs[bestClass]) bestClass = c
        }
        val bestProb = probs[bestClass]

        // Abstenção calibrada por margem de confiança do Softmax (Anexo G.8)
        if (bestProb < abstentionConfidenceThreshold && bestClass != 2) {
            return RuleEngine.buildJson(
                tool = AgentTool.ABSTAIN_INSUFFICIENT_EVIDENCE.toolName,
                confidence = bestProb,
                reason = "Confiança Softmax abaixo do limiar (${String.format(Locale.US, "%.2f", bestProb)} < ${String.format(Locale.US, "%.2f", abstentionConfidenceThreshold)}); abstendo com segurança."
            )
        }

        val absAz = abs(observation.vibration.zAcceleration).toDouble()
        val peakAz = observation.recentPeakAbsAz.toDouble()
        val speedKmh = observation.fix.speedMetersPerSecond * 3.6

        return when (bestClass) {
            0 -> {
                val severity = when {
                    absAz >= 9.5 || peakAz >= 11.5 -> "HIGH"
                    absAz >= 6.0 || peakAz >= 7.0 -> "MEDIUM"
                    else -> "LOW"
                }
                RuleEngine.buildJson(
                    tool = AgentTool.EMIT_POTHOLE_ALERT.toolName,
                    confidence = bestProb,
                    severity = severity,
                    reason = "MLP local detectou buraco (p=${String.format(Locale.US, "%.2f", bestProb)}, |az|=${String.format(Locale.US, "%.2f", absAz)} m/s², pico=${String.format(Locale.US, "%.2f", peakAz)}, v=${String.format(Locale.US, "%.1f", speedKmh)} km/h)."
                )
            }
            2 -> {
                val targetPeriod = observation.thermalState.samplingPeriodMs
                RuleEngine.buildJson(
                    tool = AgentTool.RECONFIGURE_SAMPLING.toolName,
                    confidence = bestProb,
                    targetPeriodMs = targetPeriod,
                    reason = "MLP local acionou reconfiguração de taxa para ${targetPeriod}ms sob pressão térmica (${String.format(Locale.US, "%.1f", observation.thermalState.temperatureC)}°C)."
                )
            }
            3 -> {
                RuleEngine.buildJson(
                    tool = AgentTool.ABSTAIN_INSUFFICIENT_EVIDENCE.toolName,
                    confidence = bestProb,
                    reason = "MLP local classificou evidência como insuficiente (acurácia=${observation.vibration.accuracy}, ±${String.format(Locale.US, "%.1f", observation.fix.speedAccuracyMetersPerSecond)} m/s)."
                )
            }
            else -> {
                RuleEngine.buildJson(
                    tool = AgentTool.KEEP_NORMAL_MONITORING.toolName,
                    confidence = bestProb,
                    reason = "MLP local confirmou via normal (p=${String.format(Locale.US, "%.2f", bestProb)}, |az|=${String.format(Locale.US, "%.2f", absAz)} m/s²)."
                )
            }
        }
    }

    private fun extractFeatures(obs: AgentObservation): DoubleArray {
        val absAz = abs(obs.vibration.zAcceleration).toDouble()
        val peakAz = obs.recentPeakAbsAz.toDouble()
        val speed = obs.fix.speedMetersPerSecond.toDouble()
        val chi2 = obs.reconciled.normalizedResidual.toDouble().coerceIn(0.0, 25.0)

        val expectedAz = obs.prediction?.expectedAbsAz ?: 0.65
        val onlineDev = (absAz - expectedAz).coerceIn(-2.0, 15.0)
        val segAnomRate = obs.prediction?.matchedSegment?.anomalyRate ?: 0.0

        val accelTrust = when (obs.vibration.accuracy) {
            3 -> 1.0
            2 -> 0.75
            1 -> 0.30
            else -> 0.10
        }
        val gpsTrust = (1.0 - (obs.fix.speedAccuracyMetersPerSecond / 5.0)).coerceIn(0.1, 1.0)
        val sensorTrust = 0.5 * accelTrust + 0.5 * gpsTrust

        val thermalPressure = when (obs.thermalState.level) {
            ThermalLevel.NORMAL -> 0.0
            ThermalLevel.WARM -> 0.35
            ThermalLevel.HOT -> 0.85
            ThermalLevel.CRITICAL -> 1.0
        }

        return doubleArrayOf(
            (absAz / 10.0).coerceIn(0.0, 3.0),
            (peakAz / 10.0).coerceIn(0.0, 3.0),
            (speed / 30.0).coerceIn(0.0, 1.5),
            chi2 / 25.0,
            onlineDev / 5.0,
            segAnomRate.coerceIn(0.0, 1.0),
            sensorTrust,
            thermalPressure
        )
    }

    private fun softmax(logits: DoubleArray): DoubleArray {
        val maxLogit = logits.maxOrNull() ?: 0.0
        val exps = DoubleArray(logits.size)
        var sum = 0.0
        for (i in logits.indices) {
            val e = exp((logits[i] - maxLogit).coerceIn(-40.0, 40.0))
            exps[i] = e
            sum += e
        }
        return DoubleArray(logits.size) { i -> exps[i] / sum }
    }

    private fun busyWaitMicros(micros: Long) {
        val target = System.nanoTime() + micros * 1_000L
        while (System.nanoTime() < target) {
            // Simulação determinística de prefill em CPU para benchmark Amdahl / Cache Semântico
        }
    }
}
