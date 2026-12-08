package com.example.pavementquality.domain

import com.example.pavementquality.data.FleetWifiTransport
import com.example.pavementquality.domain.fleet.FleetCoordinator
import com.example.pavementquality.domain.fleet.FleetNode
import com.example.pavementquality.domain.security.AesGcmVault
import com.example.pavementquality.domain.security.EventSensitivityCodec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress
import java.util.Locale
import javax.crypto.AEADBadTagException

/**
 * Testes da Capacidade 9 — Criptografia Autenticada AES-GCM, Proteção de Campos Sensíveis
 * e Frota Multi-Nó (Deriva de Relógio SNTP + Fusão Espaço-Temporal sobre Wi-Fi UDP).
 */
class SecurityAndFleetTest {

    @Test
    fun `AesGcmVault usa IV aleatorio por cifragem e rejeita adulteracao de ciphertext`() {
        val key = AesGcmVault.generateEphemeralKey256()
        val vault = AesGcmVault(key)
        val codec = EventSensitivityCodec(vault)

        val lat = -21.23256
        val lon = -44.99530
        val note = "Buraco severo Av. Padre Dehon (Arthur)"

        val c1 = codec.encodeSensitivePayload(lat, lon, note, "LocalModelEngine")
        val c2 = codec.encodeSensitivePayload(lat, lon, note, "LocalModelEngine")

        val iv1 = AesGcmVault.extractIvHex(c1)
        val iv2 = AesGcmVault.extractIvHex(c2)

        assertNotEquals("IV deve variar a cada cifragem do mesmo texto", iv1, iv2)
        assertFalse("Ciphertext não pode conter coordenadas em claro", String(c1, Charsets.UTF_8).contains("-21.23"))
        assertFalse("Ciphertext não pode conter nota pessoal em claro", String(c1, Charsets.UTF_8).contains("Dehon"))

        val decoded = codec.decodeSensitivePayload(c1)
        assertEquals(lat, decoded.latitude, 1e-6)
        assertEquals(lon, decoded.longitude, 1e-6)
        assertEquals(note, decoded.note)

        println("=== CAPACIDADE 9: AMOSTRA DE REGISTRO CIFRADO vs DECIFRADO ===")
        println("IV #1: $iv1 | Ciphertext Preview: ${AesGcmVault.toHexPreview(c1, 32)} (${c1.size} bytes)")
        println("IV #2: $iv2 | Ciphertext Preview: ${AesGcmVault.toHexPreview(c2, 32)} (${c2.size} bytes)")
        println("Decifrado: lat=${decoded.latitude}, lon=${decoded.longitude}, note='${decoded.note}', engine=${decoded.engineUsed}")

        // Adulteração de 1 bit no payload cifrado deve falhar autenticação GCM
        val tampered = c1.copyOf()
        tampered[tampered.size - 1] = (tampered[tampered.size - 1].toInt() xor 0xFF).toByte()
        var authFailed = false
        try {
            vault.decrypt(tampered)
        } catch (_: AEADBadTagException) {
            authFailed = true
        }
        assertTrue("GCM deve rejeitar ciphertext adulterado com AEADBadTagException", authFailed)
    }

    @Test
    fun `FleetNode estima deriva de relogio SNTP e FleetCoordinator funde 3 nos em alerta unico`() {
        // Validação analítica exata da fórmula de 4 timestamps
        // Peer com relógio +12.420 ms adiantado e ida/volta simétrica de 10ms cada trecho
        val t0 = 1_700_000_000_000L
        val t1 = t0 + 12_420L + 10L
        val t2 = t1 + 4L
        val t3 = t2 - 12_420L + 10L
        val offset = FleetNode.estimateClockOffsetMs(t0, t1, t2, t3)
        val rtt = FleetNode.computeRttMs(t0, t1, t2, t3)
        assertEquals(12_420L, offset)
        assertEquals(20L, rtt)

        val coordinator = FleetCoordinator(localNodeId = "TabS9-Principal")
        val fused = coordinator.runThreeNodeDemoScenario(nowMs = 1_700_000_100_000L)

        println("=== CAPACIDADE 9: FROTA MULTI-NÓ (3 NÓS) — DERIVA & FUSÃO ===")
        println(coordinator.formatFleetReportMarkdown())

        assertEquals(2, coordinator.getPeersDefensiveCopy().size)
        assertEquals(3, fused.corroboratingNodes.size)
        assertTrue("Fusão deve ser corroborada por 3 nós", fused.isMultiNodeCorroborated)
        assertTrue(
            "Spread temporal antes da correção (> 20s) deve cair para <= 1.2s após correção",
            fused.rawTimestampSpreadMs > 20_000L && fused.correctedTimestampSpreadMs <= 1_200L
        )
        assertEquals(1, coordinator.getFusedAlertsDefensiveCopy().size)
    }

    @Test
    fun `FleetWifiTransport executa troca real UDP entre 3 nos em localhost com deriva e fusao`() {
        val port1 = 46101
        val port2 = 46102
        val port3 = 46103

        val coord1 = FleetCoordinator(localNodeId = "Node-TabS9")
        val coord2 = FleetCoordinator(localNodeId = "Node-Moto2")
        val coord3 = FleetCoordinator(localNodeId = "Node-Carro3")

        // Usa loopback explícito para provar comunicação UDP real entre sockets distintos na JVM
        val t1 = FleetWifiTransport(
            coordinator = coord1,
            listenPort = port1,
            simulatedClockSkewMs = 0L,
            broadcastAddress = "127.0.0.1",
            extraPeerTargets = listOf(InetSocketAddress("127.0.0.1", port2), InetSocketAddress("127.0.0.1", port3))
        )
        val t2 = FleetWifiTransport(
            coordinator = coord2,
            listenPort = port2,
            simulatedClockSkewMs = 9_500L, // +9.5 segundos de deriva real simulada
            broadcastAddress = "127.0.0.1",
            extraPeerTargets = listOf(InetSocketAddress("127.0.0.1", port1))
        )
        val t3 = FleetWifiTransport(
            coordinator = coord3,
            listenPort = port3,
            simulatedClockSkewMs = -6_200L, // -6.2 segundos de deriva real simulada
            broadcastAddress = "127.0.0.1",
            extraPeerTargets = listOf(InetSocketAddress("127.0.0.1", port1))
        )

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            t1.start(scope)
            t2.start(scope)
            t3.start(scope)

            // Dispara handshake SNTP real via sockets UDP com espera determinística até sincronizar ambos os pares
            val deadlineMs = System.currentTimeMillis() + 3_000L
            while (System.currentTimeMillis() < deadlineMs) {
                t1.sendHelloAndSync()
                Thread.sleep(100L)
                val p = coord1.getPeersDefensiveCopy()
                if (p.size == 2 && p.all { it.syncCount >= 2 }) break
            }

            val peers = coord1.getPeersDefensiveCopy()
            assertEquals("Node-TabS9 deve ter sincronizado com ambos os pares UDP", 2, peers.size)
            val peer2 = peers.first { it.nodeId == "Node-Moto2" }
            val peer3 = peers.first { it.nodeId == "Node-Carro3" }
            assertTrue("Deriva medida Node-Moto2 deve ser ~+9500ms (foi ${peer2.clockOffsetMs})", kotlin.math.abs(peer2.clockOffsetMs - 9500L) < 250L)
            assertTrue("Deriva medida Node-Carro3 deve ser ~-6200ms (foi ${peer3.clockOffsetMs})", kotlin.math.abs(peer3.clockOffsetMs + 6200L) < 250L)

            // Os 3 nós reportam o mesmo buraco em Lavras via pacotes UDP reais
            t1.submitLocalAndBroadcast(-21.23256, -44.99530, 2.5f, 15.8f, 95.0f, "HIGH")
            t2.submitLocalAndBroadcast(-21.23259, -44.99532, 3.0f, 14.2f, 82.0f, "HIGH")
            t3.submitLocalAndBroadcast(-21.23254, -44.99528, 3.2f, 17.1f, 110.0f, "HIGH")

            val fusionDeadline = System.currentTimeMillis() + 2_000L
            while (System.currentTimeMillis() < fusionDeadline) {
                val cur = coord1.getFusedAlertsDefensiveCopy()
                if (cur.isNotEmpty() && cur.first().corroboratingNodes.size == 3) break
                Thread.sleep(50L)
            }

            val alerts = coord1.getFusedAlertsDefensiveCopy()
            assertEquals("Os 3 pacotes UDP devem convergir para 1 alerta único fundido", 1, alerts.size)
            val fused = alerts.first()
            assertEquals(3, fused.corroboratingNodes.size)
            assertTrue(
                String.format(Locale.US, "Spread bruto=%d ms -> corrigido=%d ms", fused.rawTimestampSpreadMs, fused.correctedTimestampSpreadMs),
                fused.rawTimestampSpreadMs > 14_000L && fused.correctedTimestampSpreadMs < 1_000L
            )
            println("UDP Multi-Nó OK: ${fused.corroboratingNodes} | spread bruto=${fused.rawTimestampSpreadMs}ms -> corrigido=${fused.correctedTimestampSpreadMs}ms")
        } finally {
            t1.stop()
            t2.stop()
            t3.stop()
            scope.cancel()
        }
    }
}
