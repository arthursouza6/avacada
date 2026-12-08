package com.example.pavementquality.domain.learning

import com.example.pavementquality.domain.DomainConstraintException
import com.example.pavementquality.domain.KinematicFix
import com.example.pavementquality.domain.ReconciledSample
import com.example.pavementquality.domain.RoadAnomalyLabel
import com.example.pavementquality.domain.TelemetryReplay
import com.example.pavementquality.domain.VibrationSample
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Regimes discretos de estado do pavimento descobertos e previstos em fluxo.
 */
enum class PavementRegime(val displayName: String) {
    STOPPED("Veículo Parado"),
    SMOOTH_URBAN("Asfalto Urbano Bom"),
    ROUGH_URBAN("Asfalto Urbano Irregular"),
    SMOOTH_HIGHWAY("Rodovia Lisa"),
    ROUGH_HIGHWAY("Rodovia Irregular"),
    ANOMALY_EVENT("Evento de Impacto / Buraco")
}

/**
 * Qualidade emergente aprendida para um trecho/local geográfico recorrente.
 */
enum class SegmentQuality(val displayName: String) {
    GOOD("Bom"),
    FAIR("Regular"),
    POOR("Ruim"),
    CRITICAL("Crítico")
}

/**
 * Snapshot imutável de um trecho/local geográfico descoberto em fluxo (memória O(1) por trecho).
 */
data class DiscoveredRoadSegment(
    val segmentId: Int,
    val centerLat: Double,
    val centerLon: Double,
    val sampleCount: Long,
    val visitCount: Long,
    val meanAbsAz: Double,
    val stdAbsAz: Double,
    val meanSpeedMps: Double,
    val anomalyCount: Long,
    val manualPotholeConfirmations: Long,
    val lastVisitedMs: Long,
    val quality: SegmentQuality
) {
    val anomalyRate: Double
        get() = if (sampleCount > 0L) anomalyCount.toDouble() / sampleCount.toDouble() else 0.0
}

/**
 * Predição verificável emitida pelo modelo online para a próxima janela de 1 segundo.
 */
data class NextStatePrediction(
    val currentRegime: PavementRegime,
    val predictedNextRegime: PavementRegime,
    val confidence: Double,
    val expectedAbsAz: Double,
    val baselineSlopeK: Double,
    val baselineIntercept: Double,
    val matchedSegment: DiscoveredRoadSegment?,
    val activeSegmentCount: Int,
    val totalWindowsProcessed: Long
)

/**
 * Métricas de avaliação fora da amostra (dados retidos) da Capacidade 7.
 */
data class OutOfSampleMetrics(
    val evaluatedWindows: Int,
    val nextStateAccuracy: Double,
    val anomalyStateRecall: Double,
    val vibrationMae: Double,
    val vibrationRmse: Double,
    val recurringSegmentsMatched: Int,
    val totalDiscoveredSegments: Int,
    val maxSegmentCapacity: Int,
    val constantMemoryVerified: Boolean
)

/**
 * Capacidade 7 — Aprendizado Online sob Memória Constante O(1) e Predição.
 *
 * Atualiza estatísticas suficientes a cada observação SEM reter histórico bruto:
 * 1. Agrupamento incremental geoespacial de trechos recorrentes da via (máx. `maxSegments`, política LRU).
 * 2. Cadeia de Markov online 6×6 para prever o próximo regime do pavimento na janela seguinte.
 * 3. Estimador linear online em fluxo (EWMA / RLS simplificado) do perfil esperado de "asfalto bom" |a_z|(v).
 */
class OnlinePavementLearner(
    val maxSegments: Int = 64,
    private val segmentRadiusMeters: Double = 150.0,
    private val windowDurationMs: Long = 1000L,
    private val ewmaAlpha: Double = 0.02
) {
    init {
        if (maxSegments <= 0) throw DomainConstraintException("maxSegments deve ser positivo: $maxSegments")
        if (segmentRadiusMeters <= 0.0) throw DomainConstraintException("segmentRadiusMeters deve ser positivo")
        if (windowDurationMs <= 0L) throw DomainConstraintException("windowDurationMs deve ser positivo")
        if (ewmaAlpha <= 0.0 || ewmaAlpha >= 1.0) throw DomainConstraintException("ewmaAlpha deve estar em (0,1)")
    }

    private class MutableSegment(
        val id: Int,
        var lat: Double,
        var lon: Double,
        var lastVisitedMs: Long
    ) {
        var sampleCount: Long = 0L
        var visitCount: Long = 1L
        var meanAbsAz: Double = 0.0
        var m2AbsAz: Double = 0.0
        var meanSpeedMps: Double = 0.0
        var anomalyCount: Long = 0L
        var manualConfirmations: Long = 0L

        fun update(
            latObs: Double,
            lonObs: Double,
            absAz: Double,
            speedMps: Double,
            isAnomaly: Boolean,
            manualConfirmed: Boolean,
            timestampMs: Long,
            isNewVisit: Boolean
        ) {
            sampleCount++
            if (isNewVisit) visitCount++

            // Centróide incremental (média móvel exponencial amortecida em O(1))
            val w = (1.0 / sampleCount.coerceAtMost(50L).toDouble())
            lat += (latObs - lat) * w
            lon += (lonObs - lon) * w

            // Welford para |a_z|
            val d1 = absAz - meanAbsAz
            meanAbsAz += d1 / sampleCount
            val d2 = absAz - meanAbsAz
            m2AbsAz += d1 * d2

            // Média incremental de velocidade
            meanSpeedMps += (speedMps - meanSpeedMps) / sampleCount

            if (isAnomaly) anomalyCount++
            if (manualConfirmed) manualConfirmations++
            lastVisitedMs = timestampMs
        }

        fun toImmutable(): DiscoveredRoadSegment {
            val std = if (sampleCount > 1L) sqrt((m2AbsAz / (sampleCount - 1L)).coerceAtLeast(0.0)) else 0.0
            val anomRate = if (sampleCount > 0L) anomalyCount.toDouble() / sampleCount else 0.0
            val quality = when {
                manualConfirmations >= 2L || anomRate >= 0.15 || meanAbsAz >= 2.2 -> SegmentQuality.CRITICAL
                manualConfirmations >= 1L || anomRate >= 0.06 || meanAbsAz >= 1.4 -> SegmentQuality.POOR
                meanAbsAz >= 0.85 -> SegmentQuality.FAIR
                else -> SegmentQuality.GOOD
            }
            return DiscoveredRoadSegment(
                segmentId = id,
                centerLat = lat,
                centerLon = lon,
                sampleCount = sampleCount,
                visitCount = visitCount,
                meanAbsAz = meanAbsAz,
                stdAbsAz = std,
                meanSpeedMps = meanSpeedMps,
                anomalyCount = anomalyCount,
                manualPotholeConfirmations = manualConfirmations,
                lastVisitedMs = lastVisitedMs,
                quality = quality
            )
        }
    }

    // Estruturas estritamente limitadas em O(1)
    private val segments = ArrayList<MutableSegment>(maxSegments)
    private var nextSegmentId = 1
    private var lastSegmentId: Int = -1

    private val numStates = PavementRegime.entries.size
    // Matriz de transição de Markov 6x6 (memória fixa = 36 longs)
    private val transitionCounts = Array(numStates) { LongArray(numStates) { 0L } }
    // Estatística de |a_z| esperado por regime (Welford em O(1))
    private val regimeMeanAbsAz = DoubleArray(numStates) { 0.5 }
    private val regimeWindowCount = LongArray(numStates) { 0L }

    // Estimador linear online (mínimos quadrados exponenciais em O(1)) para |a_z| = beta0 + beta1 * v
    private var baselineIntercept = 0.35
    private var baselineSlopeK = 0.03
    private var baselineSampleCount = 0L

    // Acumulador da janela corrente (1 segundo) — resetado a cada janela, sem guardar amostras!
    private var windowStartMs: Long = -1L
    private var windowSampleCount: Int = 0
    private var windowSumAbsAz: Double = 0.0
    private var windowMaxAbsAz: Double = 0.0
    private var windowSumSpeed: Double = 0.0
    private var windowAnomalyHits: Int = 0
    private var windowLat: Double = 0.0
    private var windowLon: Double = 0.0
    private var windowHasManualDefect: Boolean = false

    private var lastRegime: PavementRegime? = null
    private var totalWindowsProcessed: Long = 0L
    private var latestPrediction: NextStatePrediction? = null

    /**
     * Observa uma amostra do fluxo em tempo real. Atualiza apenas estatísticas suficientes em O(1).
     * Retorna uma nova `NextStatePrediction` quando uma janela de 1 segundo é fechada.
     */
    @Synchronized
    fun observe(
        vibration: VibrationSample,
        fix: KinematicFix,
        reconciled: ReconciledSample? = null,
        manualLabel: RoadAnomalyLabel = RoadAnomalyLabel.NONE
    ): NextStatePrediction? {
        val ts = vibration.timestampMs
        if (windowStartMs < 0L) {
            windowStartMs = ts
        }

        val absAz = abs(vibration.zAcceleration).toDouble()
        val speed = fix.speedMetersPerSecond.toDouble()
        val isAnomaly = (reconciled?.isGrossError == true && absAz >= 3.5) ||
            absAz >= 5.0 ||
            manualLabel.isPavementDefect

        // Atualiza linha de base linear de "asfalto bom" apenas quando NÃO é impacto extremo
        if (!isAnomaly && speed >= 1.0) {
            updateOnlineBaseline(speed, absAz)
        }

        // Acumula na janela atual (O(1))
        windowSampleCount++
        windowSumAbsAz += absAz
        if (absAz > windowMaxAbsAz) windowMaxAbsAz = absAz
        windowSumSpeed += speed
        if (isAnomaly) windowAnomalyHits++
        if (manualLabel.isPavementDefect) windowHasManualDefect = true
        if (fix.latitude != 0.0 || fix.longitude != 0.0) {
            windowLat = fix.latitude
            windowLon = fix.longitude
        }

        // Fecha a janela ao completar windowDurationMs
        if (ts - windowStartMs >= windowDurationMs && windowSampleCount > 0) {
            val prediction = closeWindowAndUpdateModel(ts)
            // Reinicia janela corrente em O(1)
            windowStartMs = ts
            windowSampleCount = 0
            windowSumAbsAz = 0.0
            windowMaxAbsAz = 0.0
            windowSumSpeed = 0.0
            windowAnomalyHits = 0
            windowHasManualDefect = false
            return prediction
        }
        return null
    }

    private fun updateOnlineBaseline(speedMps: Double, absAz: Double) {
        baselineSampleCount++
        val pred = baselineIntercept + baselineSlopeK * speedMps
        val err = absAz - pred
        // Passo LMS normalizado estável (NLMS em O(1))
        val norm = 1.0 + speedMps * speedMps * 0.01
        val step = ewmaAlpha / norm
        baselineIntercept = (baselineIntercept + step * err).coerceIn(0.05, 5.0)
        baselineSlopeK = (baselineSlopeK + step * err * speedMps * 0.01).coerceIn(0.0, 0.5)
    }

    private fun closeWindowAndUpdateModel(nowMs: Long): NextStatePrediction {
        val meanAbsAz = windowSumAbsAz / windowSampleCount
        val meanSpeed = windowSumSpeed / windowSampleCount
        val hasAnomaly = windowAnomalyHits > 0 || windowHasManualDefect || windowMaxAbsAz >= 5.0

        val currentRegime = classifyRegime(meanSpeed, meanAbsAz, hasAnomaly)

        // Atualiza matriz de transição de Markov (6x6)
        val prev = lastRegime
        if (prev != null) {
            transitionCounts[prev.ordinal][currentRegime.ordinal]++
        }
        lastRegime = currentRegime

        // Atualiza média esperada de |a_z| para este regime
        val idx = currentRegime.ordinal
        regimeWindowCount[idx]++
        regimeMeanAbsAz[idx] += (meanAbsAz - regimeMeanAbsAz[idx]) / regimeWindowCount[idx]

        // Atualiza agrupamento geoespacial incremental de trechos recorrentes (O(1) <= maxSegments)
        val segment = if (windowLat != 0.0 || windowLon != 0.0) {
            updateOrCreateSegment(
                lat = windowLat,
                lon = windowLon,
                absAz = meanAbsAz,
                speedMps = meanSpeed,
                isAnomaly = hasAnomaly,
                manualConfirmed = windowHasManualDefect,
                timestampMs = nowMs
            )
        } else {
            null
        }

        totalWindowsProcessed++
        val prediction = buildPrediction(currentRegime, meanSpeed, segment)
        latestPrediction = prediction
        return prediction
    }

    private fun updateOrCreateSegment(
        lat: Double,
        lon: Double,
        absAz: Double,
        speedMps: Double,
        isAnomaly: Boolean,
        manualConfirmed: Boolean,
        timestampMs: Long
    ): DiscoveredRoadSegment {
        var nearest: MutableSegment? = null
        var bestDist = Double.POSITIVE_INFINITY

        for (seg in segments) {
            val d = haversineMeters(lat, lon, seg.lat, seg.lon)
            if (d <= segmentRadiusMeters && d < bestDist) {
                bestDist = d
                nearest = seg
            }
        }

        val chosen = if (nearest != null) {
            val isNewVisit = (nearest.id != lastSegmentId)
            nearest.update(lat, lon, absAz, speedMps, isAnomaly, manualConfirmed, timestampMs, isNewVisit)
            nearest
        } else {
            // Memória estritamente constante (LFU-LRU): preserva trechos recorrentes (mais visitas/amostras)
            // e descarta primeiro trechos transitórios de passagem única mais antigos.
            if (segments.size >= maxSegments) {
                var evictIndex = 0
                var worst = segments[0]
                for (i in 1 until segments.size) {
                    val cand = segments[i]
                    val isWorse = cand.visitCount < worst.visitCount ||
                        (cand.visitCount == worst.visitCount && cand.sampleCount < worst.sampleCount) ||
                        (cand.visitCount == worst.visitCount && cand.sampleCount == worst.sampleCount && cand.lastVisitedMs < worst.lastVisitedMs)
                    if (isWorse) {
                        worst = cand
                        evictIndex = i
                    }
                }
                segments.removeAt(evictIndex)
            }
            val created = MutableSegment(nextSegmentId++, lat, lon, timestampMs)
            created.update(lat, lon, absAz, speedMps, isAnomaly, manualConfirmed, timestampMs, isNewVisit = false)
            segments.add(created)
            created
        }

        lastSegmentId = chosen.id
        return chosen.toImmutable()
    }

    private fun buildPrediction(
        currentRegime: PavementRegime,
        currentSpeedMps: Double,
        matchedSegment: DiscoveredRoadSegment?
    ): NextStatePrediction {
        val row = transitionCounts[currentRegime.ordinal]
        val totalFromState = row.sum()

        var bestNextIdx = currentRegime.ordinal
        var bestCount = -1L
        for (j in 0 until numStates) {
            if (row[j] > bestCount) {
                bestCount = row[j]
                bestNextIdx = j
            }
        }

        // Probabilidade com suavização de Laplace
        val confidence = if (totalFromState > 0L) {
            (bestCount + 1.0) / (totalFromState + numStates.toDouble())
        } else {
            1.0 / numStates.toDouble()
        }

        val predictedRegime = PavementRegime.entries[bestNextIdx]
        val linearPred = baselineIntercept + baselineSlopeK * currentSpeedMps
        val regimePred = regimeMeanAbsAz[predictedRegime.ordinal]
        val expectedAz = if (matchedSegment != null && matchedSegment.sampleCount >= 3L) {
            0.5 * matchedSegment.meanAbsAz + 0.3 * regimePred + 0.2 * linearPred
        } else {
            0.6 * regimePred + 0.4 * linearPred
        }

        return NextStatePrediction(
            currentRegime = currentRegime,
            predictedNextRegime = predictedRegime,
            confidence = confidence,
            expectedAbsAz = expectedAz,
            baselineSlopeK = baselineSlopeK,
            baselineIntercept = baselineIntercept,
            matchedSegment = matchedSegment,
            activeSegmentCount = segments.size,
            totalWindowsProcessed = totalWindowsProcessed
        )
    }

    /**
     * Avalia o modelo CONGELADO (sem treinar/modificar parâmetros internos) sobre dados retidos
     * fora da amostra, medindo acurácia preditiva de próximo estado, MAE/RMSE de vibração e
     * re-identificação de trechos recorrentes.
     */
    @Synchronized
    fun evaluateFrozenOnHeldOut(frames: List<TelemetryReplay.TelemetryFrame>): OutOfSampleMetrics {
        if (frames.isEmpty()) {
            return OutOfSampleMetrics(0, 0.0, 0.0, 0.0, 0.0, 0, segments.size, maxSegments, true)
        }

        // Segmenta os frames retidos em janelas de windowDurationMs sem alterar o modelo treinado
        data class EvalWindow(
            val regime: PavementRegime,
            val meanAbsAz: Double,
            val meanSpeed: Double,
            val lat: Double,
            val lon: Double,
            val isAnomaly: Boolean
        )

        val windows = mutableListOf<EvalWindow>()
        var wStart = frames.first().vibration.timestampMs
        var count = 0
        var sumAz = 0.0
        var maxAz = 0.0
        var sumSpeed = 0.0
        var anomHits = 0
        var lastLat = 0.0
        var lastLon = 0.0

        for (f in frames) {
            val ts = f.vibration.timestampMs
            val absAz = abs(f.vibration.zAcceleration).toDouble()
            val speed = f.fix.speedMetersPerSecond.toDouble()
            count++
            sumAz += absAz
            if (absAz > maxAz) maxAz = absAz
            sumSpeed += speed
            if (absAz >= 5.0 || f.manualLabel.isPavementDefect) anomHits++
            if (f.fix.latitude != 0.0 || f.fix.longitude != 0.0) {
                lastLat = f.fix.latitude
                lastLon = f.fix.longitude
            }

            if (ts - wStart >= windowDurationMs && count > 0) {
                val mAz = sumAz / count
                val mSp = sumSpeed / count
                val hasAnom = anomHits > 0 || maxAz >= 5.0
                windows.add(
                    EvalWindow(
                        regime = classifyRegime(mSp, mAz, hasAnom),
                        meanAbsAz = mAz,
                        meanSpeed = mSp,
                        lat = lastLat,
                        lon = lastLon,
                        isAnomaly = hasAnom
                    )
                )
                wStart = ts
                count = 0
                sumAz = 0.0
                maxAz = 0.0
                sumSpeed = 0.0
                anomHits = 0
            }
        }

        if (windows.size < 2) {
            return OutOfSampleMetrics(0, 0.0, 0.0, 0.0, 0.0, 0, segments.size, maxSegments, segments.size <= maxSegments)
        }

        var correctState = 0
        var anomalyTotal = 0
        var anomalyHitsCorrect = 0
        var sumAbsErr = 0.0
        var sumSqErr = 0.0
        val matchedSegmentIds = HashSet<Int>()

        for (i in 0 until windows.size - 1) {
            val cur = windows[i]
            val next = windows[i + 1]

            val matchedSeg = findNearestSegmentReadOnly(cur.lat, cur.lon)
            if (matchedSeg != null) matchedSegmentIds.add(matchedSeg.segmentId)

            val pred = buildPrediction(cur.regime, cur.meanSpeed, matchedSeg)
            if (pred.predictedNextRegime == next.regime) {
                correctState++
            }
            if (next.isAnomaly) {
                anomalyTotal++
                if (pred.predictedNextRegime == PavementRegime.ANOMALY_EVENT ||
                    pred.predictedNextRegime == PavementRegime.ROUGH_URBAN ||
                    pred.predictedNextRegime == PavementRegime.ROUGH_HIGHWAY ||
                    (matchedSeg != null && matchedSeg.quality.ordinal >= SegmentQuality.POOR.ordinal)
                ) {
                    anomalyHitsCorrect++
                }
            }
            val err = pred.expectedAbsAz - next.meanAbsAz
            sumAbsErr += abs(err)
            sumSqErr += err * err
        }

        val evaluated = windows.size - 1
        val acc = correctState.toDouble() / evaluated
        val anomRecall = if (anomalyTotal > 0) anomalyHitsCorrect.toDouble() / anomalyTotal else 1.0
        val mae = sumAbsErr / evaluated
        val rmse = sqrt(sumSqErr / evaluated)

        return OutOfSampleMetrics(
            evaluatedWindows = evaluated,
            nextStateAccuracy = acc,
            anomalyStateRecall = anomRecall,
            vibrationMae = mae,
            vibrationRmse = rmse,
            recurringSegmentsMatched = matchedSegmentIds.size,
            totalDiscoveredSegments = segments.size,
            maxSegmentCapacity = maxSegments,
            constantMemoryVerified = segments.size <= maxSegments
        )
    }

    @Synchronized
    fun findNearestSegmentReadOnly(lat: Double, lon: Double): DiscoveredRoadSegment? {
        if (lat == 0.0 && lon == 0.0) return null
        var best: MutableSegment? = null
        var bestDist = Double.POSITIVE_INFINITY
        for (seg in segments) {
            val d = haversineMeters(lat, lon, seg.lat, seg.lon)
            if (d <= segmentRadiusMeters && d < bestDist) {
                bestDist = d
                best = seg
            }
        }
        return best?.toImmutable()
    }

    @Synchronized
    fun getDiscoveredSegmentsDefensiveCopy(): List<DiscoveredRoadSegment> =
        segments.map { it.toImmutable() }.sortedByDescending { it.sampleCount }

    @Synchronized
    fun getLatestPrediction(): NextStatePrediction? = latestPrediction

    @Synchronized
    fun getTransitionMatrixCopy(): Array<LongArray> =
        Array(numStates) { i -> transitionCounts[i].copyOf() }

    @Synchronized
    fun currentSegmentCount(): Int = segments.size

    @Synchronized
    fun totalWindows(): Long = totalWindowsProcessed

    @Synchronized
    fun resetWindowBoundary() {
        windowStartMs = -1L
        windowSampleCount = 0
        windowSumAbsAz = 0.0
        windowMaxAbsAz = 0.0
        windowSumSpeed = 0.0
        windowAnomalyHits = 0
        windowHasManualDefect = false
        lastRegime = null
    }

    companion object {
        fun classifyRegime(meanSpeedMps: Double, meanAbsAz: Double, hasAnomaly: Boolean): PavementRegime {
            return when {
                hasAnomaly -> PavementRegime.ANOMALY_EVENT
                meanSpeedMps < 1.0 -> PavementRegime.STOPPED
                meanSpeedMps < 15.0 && meanAbsAz < 1.0 -> PavementRegime.SMOOTH_URBAN
                meanSpeedMps < 15.0 -> PavementRegime.ROUGH_URBAN
                meanAbsAz < 1.0 -> PavementRegime.SMOOTH_HIGHWAY
                else -> PavementRegime.ROUGH_HIGHWAY
            }
        }

        fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val r = 6_371_000.0
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = sin(dLat / 2) * sin(dLat / 2) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
                sin(dLon / 2) * sin(dLon / 2)
            val c = 2 * atan2(sqrt(a), sqrt(1 - a))
            return r * c
        }
    }
}
