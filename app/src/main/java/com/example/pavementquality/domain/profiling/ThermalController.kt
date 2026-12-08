package com.example.pavementquality.domain.profiling

import com.example.pavementquality.domain.DomainConstraintException

/**
 * Níveis térmicos operacionais da malha de reconfiguração da Camada 1 (Requisito Não Funcional 2.4).
 */
enum class ThermalLevel(
    val label: String,
    val samplingPeriodMs: Long,
    val deadlineMs: Double,
    val allowLocalModel: Boolean,
    val allowOnlineLearning: Boolean
) {
    NORMAL("Normal", 50L, 40.0, true, true),       // 20 Hz
    WARM("Morno (Recuo N1)", 100L, 80.0, true, true),   // 10 Hz
    HOT("Quente (Recuo N2)", 200L, 160.0, false, false), // 5 Hz — desabilita modelo local e aprendizado
    CRITICAL("Crítico (Proteção)", 500L, 400.0, false, false); // 2 Hz — apenas proteção mínima

    val samplingFrequencyHz: Double
        get() = 1000.0 / samplingPeriodMs.toDouble()
}

data class ThermalSamplePoint(
    val timestampMs: Long,
    val temperatureC: Float,
    val batteryPercent: Int,
    val level: ThermalLevel,
    val samplingPeriodMs: Long,
    val samplingFrequencyHz: Double
)

data class ThermalPolicyState(
    val temperatureC: Float = 30.0f,
    val batteryPercent: Int = 100,
    val level: ThermalLevel = ThermalLevel.NORMAL,
    val samplingPeriodMs: Long = ThermalLevel.NORMAL.samplingPeriodMs,
    val samplingFrequencyHz: Double = ThermalLevel.NORMAL.samplingFrequencyHz,
    val allowLocalModel: Boolean = true,
    val allowOnlineLearning: Boolean = true,
    val transitionCount: Int = 0
)

/**
 * Controlador de Malha Térmica e Proteção do Dispositivo (Capacidade 6 / Req. 2.4).
 *
 * Implementa reconfiguração adaptativa da frequência de amostragem (20 Hz -> 10 Hz -> 5 Hz -> 2 Hz)
 * com banda morta de histerese (-1.5 °C) para evitar oscilação rápida (chattering) na fronteira
 * entre patamares, mantendo histórico da curva (Temperatura x Período/Frequência) em memória O(1).
 */
class ThermalController(
    private val warmThresholdC: Float = 38.0f,
    private val hotThresholdC: Float = 42.0f,
    private val criticalThresholdC: Float = 45.0f,
    private val hysteresisC: Float = 1.5f,
    private val lowBatteryPercent: Int = 15,
    private val historyCapacity: Int = 500
) {
    init {
        if (!(warmThresholdC < hotThresholdC && hotThresholdC < criticalThresholdC)) {
            throw DomainConstraintException("Limiares térmicos devem ser estritamente crescentes")
        }
        if (hysteresisC < 0f || hysteresisC >= (hotThresholdC - warmThresholdC)) {
            throw DomainConstraintException("Histerese inválida: $hysteresisC")
        }
        if (historyCapacity <= 0) {
            throw DomainConstraintException("Capacidade de histórico térmico deve ser positiva: $historyCapacity")
        }
    }

    private var currentLevel: ThermalLevel = ThermalLevel.NORMAL
    private var transitionCount: Int = 0
    private var lastState: ThermalPolicyState = ThermalPolicyState()
    private val history = ArrayDeque<ThermalSamplePoint>(historyCapacity)

    @Synchronized
    fun evaluate(
        temperatureC: Float,
        batteryPercent: Int = 100,
        timestampMs: Long = System.currentTimeMillis()
    ): ThermalPolicyState {
        if (temperatureC < -30f || temperatureC > 120f || temperatureC.isNaN()) {
            throw DomainConstraintException("Temperatura fora da faixa física plausível: $temperatureC °C")
        }
        if (batteryPercent !in 0..100) {
            throw DomainConstraintException("Nível de bateria inválido: $batteryPercent%")
        }

        val thermalTarget = computeThermalLevelWithHysteresis(temperatureC, currentLevel)
        // Proteção de bateria: abaixo do limite crítico, eleva o recuo para pelo menos HOT
        val effectiveLevel = if (batteryPercent <= lowBatteryPercent && thermalTarget.ordinal < ThermalLevel.HOT.ordinal) {
            ThermalLevel.HOT
        } else {
            thermalTarget
        }

        if (effectiveLevel != currentLevel) {
            currentLevel = effectiveLevel
            transitionCount++
        }

        val point = ThermalSamplePoint(
            timestampMs = timestampMs,
            temperatureC = temperatureC,
            batteryPercent = batteryPercent,
            level = currentLevel,
            samplingPeriodMs = currentLevel.samplingPeriodMs,
            samplingFrequencyHz = currentLevel.samplingFrequencyHz
        )

        if (history.size >= historyCapacity) {
            history.removeFirst()
        }
        history.addLast(point)

        lastState = ThermalPolicyState(
            temperatureC = temperatureC,
            batteryPercent = batteryPercent,
            level = currentLevel,
            samplingPeriodMs = currentLevel.samplingPeriodMs,
            samplingFrequencyHz = currentLevel.samplingFrequencyHz,
            allowLocalModel = currentLevel.allowLocalModel,
            allowOnlineLearning = currentLevel.allowOnlineLearning,
            transitionCount = transitionCount
        )
        return lastState
    }

    private fun computeThermalLevelWithHysteresis(tempC: Float, current: ThermalLevel): ThermalLevel {
        // Subida imediata ao cruzar limiares superiores
        if (tempC >= criticalThresholdC) return ThermalLevel.CRITICAL
        if (tempC >= hotThresholdC && current.ordinal < ThermalLevel.CRITICAL.ordinal) return ThermalLevel.HOT
        if (tempC >= warmThresholdC && current.ordinal < ThermalLevel.HOT.ordinal) return ThermalLevel.WARM

        // Descida protegida por histerese
        return when (current) {
            ThermalLevel.CRITICAL -> when {
                tempC < warmThresholdC - hysteresisC -> ThermalLevel.NORMAL
                tempC < hotThresholdC - hysteresisC -> ThermalLevel.WARM
                tempC < criticalThresholdC - hysteresisC -> ThermalLevel.HOT
                else -> ThermalLevel.CRITICAL
            }
            ThermalLevel.HOT -> when {
                tempC < warmThresholdC - hysteresisC -> ThermalLevel.NORMAL
                tempC < hotThresholdC - hysteresisC -> ThermalLevel.WARM
                else -> ThermalLevel.HOT
            }
            ThermalLevel.WARM -> when {
                tempC < warmThresholdC - hysteresisC -> ThermalLevel.NORMAL
                else -> ThermalLevel.WARM
            }
            ThermalLevel.NORMAL -> ThermalLevel.NORMAL
        }
    }

    @Synchronized
    fun currentState(): ThermalPolicyState = lastState

    @Synchronized
    fun getHistoryDefensiveCopy(): List<ThermalSamplePoint> = history.toList()

    @Synchronized
    fun reset() {
        currentLevel = ThermalLevel.NORMAL
        transitionCount = 0
        lastState = ThermalPolicyState()
        history.clear()
    }
}
