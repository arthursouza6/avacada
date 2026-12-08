package com.example.pavementquality.data

import android.util.Log
import com.example.pavementquality.domain.agent.OutputValidator
import com.example.pavementquality.domain.fleet.FleetCoordinator
import com.example.pavementquality.domain.fleet.FleetPotholeObservation
import com.example.pavementquality.domain.fleet.FusedFleetAlert
import com.example.pavementquality.domain.fleet.PeerSyncState
import com.example.pavementquality.domain.security.EventSensitivityCodec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Capacidade 9 — Transporte Multi-Nó 100% Offline via Wi-Fi Local / Ponto de Acesso (UDP).
 *
 * Opera em rede local (hotspot de um dos aparelhos ou Wi-Fi ad-hoc) sem nenhum servidor externo.
 * Implementa:
 * - Descoberta de pares (`HELLO`) via broadcast na sub-rede (e pares explicitamente configurados).
 * - Sincronismo de relógio SNTP de 4 timestamps (`SYNC_REQ` / `SYNC_RESP`).
 * - Difusão de observações de buracos (`OBS`) para fusão em alerta único no `FleetCoordinator`.
 *
 * Usa serialização JSON pura em Kotlin para compatibilidade tanto no Android quanto em testes JVM.
 */
class FleetWifiTransport(
    val coordinator: FleetCoordinator,
    val listenPort: Int = DEFAULT_PORT,
    @Volatile var simulatedClockSkewMs: Long = 0L,
    private val broadcastAddress: String = "255.255.255.255",
    private val extraPeerTargets: List<InetSocketAddress> = emptyList()
) {
    companion object {
        const val DEFAULT_PORT = 45678

        fun getLocalIpv4Addresses(): List<String> = runCatching {
            val result = mutableListOf<String>()
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching emptyList()
            for (iface in interfaces.toList()) {
                if (!iface.isUp || iface.isLoopback) continue
                for (addr in iface.inetAddresses.toList()) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        addr.hostAddress?.let { result.add(it) }
                    }
                }
            }
            result.distinct()
        }.getOrDefault(emptyList())

        fun getSubnetBroadcastAddresses(): List<InetAddress> = runCatching {
            val result = mutableListOf<InetAddress>()
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching emptyList()
            for (iface in interfaces.toList()) {
                if (!iface.isUp || iface.isLoopback) continue
                for (ifaceAddr in iface.interfaceAddresses) {
                    val addr = ifaceAddr.address
                    val bcast = ifaceAddr.broadcast
                    if (addr is Inet4Address && !addr.isLoopbackAddress && bcast != null) {
                        result.add(bcast)
                    }
                }
            }
            result.distinct()
        }.getOrDefault(emptyList())
    }

    private var socket: DatagramSocket? = null
    private var rxJob: Job? = null
    private var syncJob: Job? = null
    private var activeScope: CoroutineScope? = null
    private var ownedScope: CoroutineScope? = null
    private val manualPeerTargets = CopyOnWriteArrayList<Pair<String, Int>>()
    @Volatile
    private var running = false

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning

    private val _peers = MutableStateFlow<List<PeerSyncState>>(emptyList())
    val peers: StateFlow<List<PeerSyncState>> = _peers

    private val _fusedAlerts = MutableStateFlow<List<FusedFleetAlert>>(emptyList())
    val fusedAlerts: StateFlow<List<FusedFleetAlert>> = _fusedAlerts

    private val _lastFleetStatus = MutableStateFlow("Frota offline (porta UDP $listenPort)")
    val lastFleetStatus: StateFlow<String> = _lastFleetStatus

    fun currentNodeClockMs(): Long = System.currentTimeMillis() + simulatedClockSkewMs

    fun startIfNeeded() {
        if (running) return
        val standaloneScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        ownedScope = standaloneScope
        start(standaloneScope)
    }

    fun start(scope: CoroutineScope) {
        if (running) return
        try {
            val s = DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                soTimeout = 500
                bind(InetSocketAddress(listenPort))
            }
            socket = s
            activeScope = scope
            running = true
            _isRunning.value = true
            _lastFleetStatus.value = "Frota ativa na porta UDP $listenPort (nó ${coordinator.localNodeId})"

            rxJob = scope.launch(Dispatchers.IO) {
                val buf = ByteArray(4096)
                while (isActive && running) {
                    try {
                        val pkt = DatagramPacket(buf, buf.size)
                        s.receive(pkt)
                        val msg = String(pkt.data, 0, pkt.length, Charsets.UTF_8)
                        handlePacket(msg, pkt.address, pkt.port)
                    } catch (_: SocketTimeoutException) {
                        // Timeout esperado para checar isActive
                    } catch (e: Exception) {
                        if (running) safeLog("Erro RX UDP: ${e.message}")
                    }
                }
            }

            syncJob = scope.launch(Dispatchers.IO) {
                while (isActive && running) {
                    sendHelloAndSyncBlocking()
                    delay(2_000L)
                }
            }
        } catch (e: Exception) {
            safeLog("Falha ao iniciar transporte UDP: ${e.message}")
            _lastFleetStatus.value = "Erro ao abrir porta UDP $listenPort: ${e.message}"
        }
    }

    fun addManualPeer(endpointText: String): Boolean {
        val cleaned = endpointText.trim()
        if (cleaned.isEmpty()) return false
        val parts = cleaned.split(":")
        val host = parts[0].trim()
        if (host.isEmpty()) return false
        val port = if (parts.size >= 2) parts[1].trim().toIntOrNull()?.coerceIn(1, 65535) ?: listenPort else listenPort
        val pair = host to port
        if (!manualPeerTargets.contains(pair)) {
            manualPeerTargets.add(pair)
        }
        startIfNeeded()
        _lastFleetStatus.value = "Par manual adicionado: $host:$port (sincronizando...)"
        sendHelloAndSync()
        return true
    }

    fun sendHelloAndSync() {
        val scope = activeScope
        if (scope == null || !running) {
            _lastFleetStatus.value = "Ligue a Frota UDP (ou o botão LIGAR) para sincronizar"
            return
        }
        scope.launch(Dispatchers.IO) {
            sendHelloAndSyncBlocking()
        }
    }

    private fun sendHelloAndSyncBlocking() {
        val node = EventSensitivityCodec.escapeJson(coordinator.localNodeId)
        val hello = "{\"type\":\"HELLO\",\"node_id\":\"$node\",\"port\":$listenPort,\"ts\":${currentNodeClockMs()}}"
        sendToAllTargetsBlocking(hello)

        val t0 = currentNodeClockMs()
        val syncReq = "{\"type\":\"SYNC_REQ\",\"node_id\":\"$node\",\"port\":$listenPort,\"t0\":$t0}"
        sendToAllTargetsBlocking(syncReq)
    }

    fun broadcastObservation(obs: FleetPotholeObservation) {
        val scope = activeScope ?: return
        if (!running) return
        val obsId = EventSensitivityCodec.escapeJson(obs.observationId)
        val node = EventSensitivityCodec.escapeJson(obs.nodeId)
        val sev = EventSensitivityCodec.escapeJson(obs.severity)
        val json = String.format(
            Locale.US,
            "{\"type\":\"OBS\",\"obs_id\":\"%s\",\"node_id\":\"%s\",\"port\":%d,\"raw_ts\":%d,\"lat\":%.7f,\"lon\":%.7f,\"gps_acc\":%.3f,\"peak_az\":%.3f,\"chi2\":%.3f,\"severity\":\"%s\"}",
            obsId,
            node,
            listenPort,
            obs.rawTimestampMs,
            obs.latitude,
            obs.longitude,
            obs.gpsAccuracyMeters,
            obs.peakAz,
            obs.chi2,
            sev
        )
        scope.launch(Dispatchers.IO) {
            sendToAllTargetsBlocking(json)
        }
    }

    fun submitLocalAndBroadcast(
        latitude: Double,
        longitude: Double,
        gpsAccuracyMeters: Float,
        peakAz: Float,
        chi2: Float,
        severity: String
    ): FusedFleetAlert {
        val ts = currentNodeClockMs()
        val alert = coordinator.submitObservation(
            nodeId = coordinator.localNodeId,
            rawTimestampMs = ts,
            latitude = latitude,
            longitude = longitude,
            gpsAccuracyMeters = gpsAccuracyMeters,
            peakAz = peakAz,
            chi2 = chi2,
            severity = severity
        )
        val localObs = coordinator.getObservationsDefensiveCopy()
            .lastOrNull { it.nodeId == coordinator.localNodeId && it.rawTimestampMs == ts }
            ?: coordinator.getObservationsDefensiveCopy().lastOrNull()
        localObs?.let { broadcastObservation(it) }
        refreshFlows()
        _lastFleetStatus.value = if (running) {
            "Buraco enviado via UDP (${alert.corroboratingNodes.size} nó(s) no alerta)"
        } else {
            "Buraco local salvo (ligue a Frota UDP para transmitir na rede)"
        }
        return alert
    }

    fun triggerThreeNodeDemo(): FusedFleetAlert {
        val alert = coordinator.runThreeNodeDemoScenario()
        refreshFlows()
        _lastFleetStatus.value =
            "Fusão 3 nós: spread bruto ${alert.rawTimestampSpreadMs}ms → corrigido ${alert.correctedTimestampSpreadMs}ms (${alert.corroboratingNodes.size} nós)"
        return alert
    }

    private fun handlePacket(raw: String, senderAddr: InetAddress, senderPort: Int) {
        val fields = OutputValidator.parseFlatJsonObject(raw) ?: return
        val senderNode = fields["node_id"] as? String ?: return
        if (senderNode.isBlank() || senderNode == coordinator.localNodeId) return
        val replyPort = ((fields["port"] as? Number)?.toInt() ?: senderPort).coerceIn(1, 65535)
        val endpoint = "${senderAddr.hostAddress}:$replyPort"

        when (fields["type"] as? String ?: "") {
            "HELLO" -> {
                coordinator.registerPeerSeen(senderNode, endpoint)
                refreshFlows()
            }
            "SYNC_REQ" -> {
                val t1 = currentNodeClockMs()
                val t0 = (fields["t0"] as? Number)?.toLong() ?: 0L
                val t2 = currentNodeClockMs()
                val node = EventSensitivityCodec.escapeJson(coordinator.localNodeId)
                val resp = "{\"type\":\"SYNC_RESP\",\"node_id\":\"$node\",\"port\":$listenPort,\"t0\":$t0,\"t1\":$t1,\"t2\":$t2}"
                sendUnicast(resp, senderAddr, replyPort)
            }
            "SYNC_RESP" -> {
                val t3 = currentNodeClockMs()
                val t0 = (fields["t0"] as? Number)?.toLong() ?: 0L
                val t1 = (fields["t1"] as? Number)?.toLong() ?: 0L
                val t2 = (fields["t2"] as? Number)?.toLong() ?: 0L
                if (t0 > 0L && t1 > 0L && t2 > 0L) {
                    val state = coordinator.recordClockSync(senderNode, endpoint, t0, t1, t2, t3)
                    refreshFlows()
                    _lastFleetStatus.value = "Sync com ${state.nodeId}: deriva θ=${state.clockOffsetMs}ms (RTT=${state.rttMs}ms)"
                }
            }
            "OBS" -> {
                val alert = coordinator.submitObservation(
                    nodeId = senderNode,
                    rawTimestampMs = (fields["raw_ts"] as? Number)?.toLong() ?: currentNodeClockMs(),
                    latitude = (fields["lat"] as? Number)?.toDouble() ?: 0.0,
                    longitude = (fields["lon"] as? Number)?.toDouble() ?: 0.0,
                    gpsAccuracyMeters = (fields["gps_acc"] as? Number)?.toFloat() ?: 5.0f,
                    peakAz = (fields["peak_az"] as? Number)?.toFloat() ?: 10.0f,
                    chi2 = (fields["chi2"] as? Number)?.toFloat() ?: 10.0f,
                    severity = (fields["severity"] as? String) ?: "MEDIUM",
                    observationId = (fields["obs_id"] as? String) ?: "$senderNode-${System.nanoTime()}"
                )
                refreshFlows()
                _lastFleetStatus.value = "Evento recebido de $senderNode → fundido (${alert.corroboratingNodes.size} nós)"
            }
        }
    }

    private fun sendToAllTargetsBlocking(payload: String) {
        val s = socket ?: return
        val bytes = payload.toByteArray(Charsets.UTF_8)
        val targets = LinkedHashSet<InetSocketAddress>()

        runCatching {
            targets.add(InetSocketAddress(InetAddress.getByName(broadcastAddress), listenPort))
        }
        if (broadcastAddress == "255.255.255.255") {
            for (bcast in getSubnetBroadcastAddresses()) {
                targets.add(InetSocketAddress(bcast, listenPort))
            }
        }
        for (target in extraPeerTargets) {
            targets.add(target)
        }
        for ((host, port) in manualPeerTargets) {
            runCatching {
                targets.add(InetSocketAddress(InetAddress.getByName(host), port))
            }.onFailure { safeLog("Host manual inválido ($host:$port): ${it.message}") }
        }
        for (peer in coordinator.getPeersDefensiveCopy()) {
            val parts = peer.endpoint.split(":")
            if (parts.size == 2) {
                val addr = runCatching { InetAddress.getByName(parts[0]) }.getOrNull()
                val port = parts[1].toIntOrNull()
                if (addr != null && port != null) {
                    targets.add(InetSocketAddress(addr, port))
                }
            }
        }

        for (target in targets) {
            runCatching {
                s.send(DatagramPacket(bytes, bytes.size, target))
            }.onFailure {
                safeLog("Erro TX UDP para $target: ${it.message}")
            }
        }
    }

    private fun sendUnicast(payload: String, addr: InetAddress, port: Int) {
        val s = socket ?: return
        val bytes = payload.toByteArray(Charsets.UTF_8)
        runCatching {
            s.send(DatagramPacket(bytes, bytes.size, addr, port))
        }.onFailure {
            safeLog("Erro TX unicast para $addr:$port: ${it.message}")
        }
    }

    private fun refreshFlows() {
        _peers.value = coordinator.getPeersDefensiveCopy()
        _fusedAlerts.value = coordinator.getFusedAlertsDefensiveCopy()
    }

    private fun safeLog(msg: String) {
        runCatching { Log.w("FleetWifi", msg) }
    }

    fun stop() {
        running = false
        _isRunning.value = false
        syncJob?.cancel()
        rxJob?.cancel()
        ownedScope?.cancel()
        ownedScope = null
        activeScope = null
        runCatching { socket?.close() }
        socket = null
        _lastFleetStatus.value = "Frota encerrada"
    }
}
