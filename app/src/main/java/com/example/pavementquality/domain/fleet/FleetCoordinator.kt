package com.example.pavementquality.domain.fleet

import com.example.pavementquality.domain.DomainConstraintException
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * Coordenador de Frota Multi-Nó em memória constante O(1) (Capacidade 9).
 *
 * Responsabilidades:
 * 1. Registrar pares descobertos e estimar a deriva de relógio θ_i via SNTP 4 timestamps (`FleetNode.estimateClockOffsetMs`),
 *    mantendo filtro pelo menor RTT (reduz erro de assimetria de rede).
 * 2. Receber observações de buracos de múltiplos nós (2, 3 ou mais veículos).
 * 3. Corrigir os timestamps remotos (`t_corr = t_raw - θ_i`) e fundir observações espaço-temporais
 *    próximas (`<= fusionRadiusMeters` e `<= fusionWindowMs`) em um único `FusedFleetAlert`.
 */
class FleetCoordinator(
    val localNodeId: String = "TabS9-Principal",
    private val fusionRadiusMeters: Double = 35.0,
    private val fusionWindowMs: Long = 6_000L,
    private val maxPeers: Int = 16,
    private val maxObservations: Int = 120,
    private val maxFusedAlerts: Int = 60
) {
    init {
        if (localNodeId.isBlank()) throw DomainConstraintException("localNodeId não pode ser vazio")
        if (fusionRadiusMeters <= 0.0) throw DomainConstraintException("fusionRadiusMeters deve ser positivo")
        if (fusionWindowMs <= 0L) throw DomainConstraintException("fusionWindowMs deve ser positivo")
    }

    private val peers = LinkedHashMap<String, PeerSyncState>()
    private val observations = ArrayDeque<FleetPotholeObservation>(maxObservations)
    private val fusedAlerts = ArrayDeque<FusedFleetAlert>(maxFusedAlerts)
    private val idCounter = AtomicLong(1L)

    /**
     * Registra uma rodada de sincronismo SNTP com um nó par e atualiza sua deriva estimada.
     * Mantém preferência pela amostra de menor RTT (ou média móvel quando RTT é similar).
     */
    @Synchronized
    fun recordClockSync(
        peerNodeId: String,
        endpoint: String,
        t0: Long,
        t1: Long,
        t2: Long,
        t3: Long,
        nowMs: Long = System.currentTimeMillis()
    ): PeerSyncState {
        if (peerNodeId.isBlank()) throw DomainConstraintException("peerNodeId inválido")
        val offset = FleetNode.estimateClockOffsetMs(t0, t1, t2, t3)
        val rtt = FleetNode.computeRttMs(t0, t1, t2, t3)

        val existing = peers[peerNodeId]
        val updated = if (existing == null || existing.syncCount == 0) {
            if (existing == null && peers.size >= maxPeers) {
                val oldestKey = peers.entries.minByOrNull { it.value.lastSeenMs }?.key
                if (oldestKey != null) peers.remove(oldestKey)
            }
            PeerSyncState(peerNodeId, endpoint, offset, rtt, 1, nowMs)
        } else {
            val chosenOffset = when {
                rtt < existing.rttMs -> offset
                rtt <= existing.rttMs + 5L -> (existing.clockOffsetMs + offset) / 2L
                else -> existing.clockOffsetMs
            }
            val bestRtt = minOf(existing.rttMs, rtt)
            PeerSyncState(peerNodeId, endpoint, chosenOffset, bestRtt, existing.syncCount + 1, nowMs)
        }

        peers[peerNodeId] = updated
        return updated
    }

    @Synchronized
    fun registerPeerSeen(peerNodeId: String, endpoint: String, nowMs: Long = System.currentTimeMillis()) {
        if (peerNodeId == localNodeId || peerNodeId.isBlank()) return
        if (!peers.containsKey(peerNodeId)) {
            if (peers.size >= maxPeers) {
                val oldestKey = peers.entries.minByOrNull { it.value.lastSeenMs }?.key
                if (oldestKey != null) peers.remove(oldestKey)
            }
            peers[peerNodeId] = PeerSyncState(peerNodeId, endpoint, 0L, 0L, 0, nowMs)
        } else {
            val cur = peers[peerNodeId]!!
            peers[peerNodeId] = cur.copy(endpoint = endpoint, lastSeenMs = nowMs)
        }
    }

    /**
     * Submete uma observação (local ou remota). Corrige o timestamp usando a deriva conhecida
     * do nó emissor e recalcula a fusão espaço-temporal da frota.
     */
    @Synchronized
    fun submitObservation(
        nodeId: String,
        rawTimestampMs: Long,
        latitude: Double,
        longitude: Double,
        gpsAccuracyMeters: Float,
        peakAz: Float,
        chi2: Float,
        severity: String,
        observationId: String = "$localNodeId-${idCounter.getAndIncrement()}"
    ): FusedFleetAlert {
        // Deduplica por (nodeId, observationId) para evitar duplicatas em retransmissões UDP sem colidir entre nós
        val existingIdx = observations.indexOfFirst { it.nodeId == nodeId && it.observationId == observationId }
        val offset = if (nodeId == localNodeId) 0L else (peers[nodeId]?.clockOffsetMs ?: 0L)
        val correctedTs = FleetNode.toLocalCorrectedTime(rawTimestampMs, offset)

        val obs = FleetPotholeObservation(
            observationId = observationId,
            nodeId = nodeId,
            rawTimestampMs = rawTimestampMs,
            correctedTimestampMs = correctedTs,
            latitude = latitude,
            longitude = longitude,
            gpsAccuracyMeters = gpsAccuracyMeters.coerceAtLeast(0.5f),
            peakAz = peakAz,
            chi2 = chi2,
            severity = severity
        )

        if (existingIdx < 0) {
            if (observations.size >= maxObservations) {
                observations.removeFirst()
            }
            observations.addLast(obs)
        }

        return recomputeFusionFor(obs)
    }

    private fun recomputeFusionFor(anchor: FleetPotholeObservation): FusedFleetAlert {
        // Encontra todas as observações compatíveis em espaço e tempo CORRIGIDO
        val cluster = observations.filter { cand ->
            val dt = abs(cand.correctedTimestampMs - anchor.correctedTimestampMs)
            val dist = FleetNode.haversineMeters(cand.latitude, cand.longitude, anchor.latitude, anchor.longitude)
            dt <= fusionWindowMs && dist <= fusionRadiusMeters
        }

        val group = if (cluster.isNotEmpty()) cluster else listOf(anchor)

        // Centróide ponderado pelo inverso da variância do GPS (w_i = 1 / sigma_i^2)
        var sumW = 0.0
        var sumLat = 0.0
        var sumLon = 0.0
        for (o in group) {
            val sigma = o.gpsAccuracyMeters.toDouble().coerceAtLeast(0.5)
            val w = 1.0 / (sigma * sigma)
            sumW += w
            sumLat += w * o.latitude
            sumLon += w * o.longitude
        }
        val fusedLat = sumLat / sumW
        val fusedLon = sumLon / sumW

        val rawMin = group.minOf { it.rawTimestampMs }
        val rawMax = group.maxOf { it.rawTimestampMs }
        val corrMin = group.minOf { it.correctedTimestampMs }
        val corrMax = group.maxOf { it.correctedTimestampMs }

        var maxDist = 0.0
        for (i in group.indices) {
            for (j in i + 1 until group.size) {
                val d = FleetNode.haversineMeters(
                    group[i].latitude, group[i].longitude,
                    group[j].latitude, group[j].longitude
                )
                if (d > maxDist) maxDist = d
            }
        }

        val nodes = group.map { it.nodeId }.distinct()
        val maxPeak = group.maxOf { it.peakAz }
        val maxChi2 = group.maxOf { it.chi2 }
        val meanCorrTs = group.map { it.correctedTimestampMs }.average().toLong()

        val fusedSev = when {
            nodes.size >= 2 && maxPeak >= 8.0f -> "HIGH"
            group.any { it.severity == "HIGH" } -> "HIGH"
            group.any { it.severity == "MEDIUM" } || nodes.size >= 2 -> "MEDIUM"
            else -> "LOW"
        }

        val alertId = "fused-${nodes.sorted().joinToString("+")}-${meanCorrTs / fusionWindowMs}"
        val alert = FusedFleetAlert(
            alertId = alertId,
            fusedLatitude = fusedLat,
            fusedLongitude = fusedLon,
            correctedTimestampMs = meanCorrTs,
            rawTimestampSpreadMs = rawMax - rawMin,
            correctedTimestampSpreadMs = corrMax - corrMin,
            maxSpatialSpreadMeters = maxDist,
            corroboratingNodes = nodes,
            maxPeakAz = maxPeak,
            maxChi2 = maxChi2,
            fusedSeverity = fusedSev,
            observationCount = group.size
        )

        // Atualiza alerta existente compatível na janela ou insere novo em O(1)
        val existingAlertIdx = fusedAlerts.indexOfLast { existing ->
            abs(existing.correctedTimestampMs - alert.correctedTimestampMs) <= fusionWindowMs &&
                FleetNode.haversineMeters(existing.fusedLatitude, existing.fusedLongitude, alert.fusedLatitude, alert.fusedLongitude) <= fusionRadiusMeters
        }
        if (existingAlertIdx >= 0) {
            val tmp = fusedAlerts.toMutableList()
            tmp[existingAlertIdx] = alert
            fusedAlerts.clear()
            fusedAlerts.addAll(tmp)
        } else {
            if (fusedAlerts.size >= maxFusedAlerts) {
                fusedAlerts.removeFirst()
            }
            fusedAlerts.addLast(alert)
        }
        return alert
    }

    /**
     * Executa uma demonstração determinística de frota com 3 nós (nível Excelente da Cap. 9)
     * com derivas de relógio reais medidas pelo algoritmo SNTP de 4 timestamps e fusão em alerta único.
     */
    @Synchronized
    fun runThreeNodeDemoScenario(
        baseLat: Double = -21.23256,
        baseLon: Double = -44.99530,
        nowMs: Long = System.currentTimeMillis()
    ): FusedFleetAlert {
        // Nó 2 com relógio adiantado em +12.420 ms; Nó 3 com relógio atrasado em -8.650 ms
        val driftNode2 = 12_420L
        val driftNode3 = -8_650L

        // Troca SNTP 4 timestamps Nó 1 <-> Nó 2 (RTT=12ms)
        recordClockSync(
            peerNodeId = "Veiculo-02",
            endpoint = "192.168.43.102:45678",
            t0 = nowMs,
            t1 = nowMs + driftNode2 + 6L,
            t2 = nowMs + driftNode2 + 8L,
            t3 = nowMs + 14L,
            nowMs = nowMs
        )
        // Troca SNTP 4 timestamps Nó 1 <-> Nó 3 (RTT=18ms)
        recordClockSync(
            peerNodeId = "Veiculo-03",
            endpoint = "192.168.43.103:45678",
            t0 = nowMs,
            t1 = nowMs + driftNode3 + 9L,
            t2 = nowMs + driftNode3 + 11L,
            t3 = nowMs + 20L,
            nowMs = nowMs
        )

        // Os 3 veículos passam pelo mesmo buraco quase no mesmo instante físico (~1.1 s entre o 1º e o 3º)
        // Sem correção de deriva, o spread temporal bruto parece ser > 21 segundos (3 eventos desconexos!).
        submitObservation(
            nodeId = localNodeId,
            rawTimestampMs = nowMs,
            latitude = baseLat,
            longitude = baseLon,
            gpsAccuracyMeters = 2.5f,
            peakAz = 16.4f,
            chi2 = 112.5f,
            severity = "HIGH",
            observationId = "demo-n1-$nowMs"
        )
        submitObservation(
            nodeId = "Veiculo-02",
            rawTimestampMs = (nowMs + 450L) + driftNode2,
            latitude = baseLat + 0.00003,
            longitude = baseLon - 0.00002,
            gpsAccuracyMeters = 4.0f,
            peakAz = 14.9f,
            chi2 = 88.2f,
            severity = "HIGH",
            observationId = "demo-n2-$nowMs"
        )
        return submitObservation(
            nodeId = "Veiculo-03",
            rawTimestampMs = (nowMs + 950L) + driftNode3,
            latitude = baseLat - 0.00004,
            longitude = baseLon + 0.00003,
            gpsAccuracyMeters = 3.5f,
            peakAz = 18.1f,
            chi2 = 145.0f,
            severity = "HIGH",
            observationId = "demo-n3-$nowMs"
        )
    }

    @Synchronized
    fun getPeersDefensiveCopy(): List<PeerSyncState> = peers.values.toList()

    @Synchronized
    fun getObservationsDefensiveCopy(): List<FleetPotholeObservation> = observations.toList()

    @Synchronized
    fun getFusedAlertsDefensiveCopy(): List<FusedFleetAlert> = fusedAlerts.toList().reversed()

    @Synchronized
    fun formatFleetReportMarkdown(): String {
        val sb = StringBuilder()
        sb.appendLine("### Pares da Frota & Deriva de Relógio Medida")
        sb.appendLine("| Nó Par | Endpoint | Deriva Estimada θ (ms) | RTT Mín (ms) | Rodadas Sync |")
        sb.appendLine("| :--- | :--- | :---: | :---: | :---: |")
        for (p in peers.values) {
            sb.appendLine("| ${p.nodeId} | `${p.endpoint}` | ${p.clockOffsetMs} ms | ${p.rttMs} ms | ${p.syncCount} |")
        }
        sb.appendLine()
        sb.appendLine("### Eventos Fundidos (Antes vs Depois da Correção de Relógio)")
        sb.appendLine("| ID Alerta | Nós Corroborantes | Dispersão Bruta (Antes) | Dispersão Corrigida (Depois) | Distância Máx (m) | Severidade |")
        sb.appendLine("| :--- | :--- | :---: | :---: | :---: | :---: |")
        for (a in fusedAlerts) {
            sb.appendLine(
                String.format(
                    Locale.US,
                    "| %s | %s (%d nós) | %d ms | %d ms | %.2f m | %s |",
                    a.alertId,
                    a.corroboratingNodes.joinToString(", "),
                    a.corroboratingNodes.size,
                    a.rawTimestampSpreadMs,
                    a.correctedTimestampSpreadMs,
                    a.maxSpatialSpreadMeters,
                    a.fusedSeverity
                )
            )
        }
        return sb.toString()
    }
}
