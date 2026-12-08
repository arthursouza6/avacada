package com.example.pavementquality.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.pavementquality.data.FleetWifiTransport
import com.example.pavementquality.domain.Engine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.example.pavementquality.domain.LogEntry
import com.example.pavementquality.domain.agent.AgentDecisionRecord
import com.example.pavementquality.domain.agent.AgentTool
import com.example.pavementquality.domain.agent.SimulatedModelFault
import com.example.pavementquality.domain.evaluation.AmdahlExperimentReport
import com.example.pavementquality.domain.evaluation.BlindValidationSummary
import com.example.pavementquality.domain.evaluation.TrlAssessment
import com.example.pavementquality.domain.fleet.FusedFleetAlert
import com.example.pavementquality.domain.fleet.PeerSyncState
import com.example.pavementquality.domain.learning.DatasetSplit
import com.example.pavementquality.domain.learning.DiscoveredRoadSegment
import com.example.pavementquality.domain.learning.NextStatePrediction
import com.example.pavementquality.domain.learning.OutOfSampleMetrics
import com.example.pavementquality.domain.profiling.SchedulabilityReport
import com.example.pavementquality.domain.profiling.ThermalLevel
import com.example.pavementquality.domain.profiling.ThermalPolicyState
import com.example.pavementquality.domain.security.EncryptedEventInspectionRow
import com.example.pavementquality.domain.security.StoredPavementEvent
import java.util.Locale

@Composable
fun AgentControlCard(
    decision: AgentDecisionRecord?,
    isModelEnabled: Boolean,
    simulatedFault: SimulatedModelFault,
    onToggleModel: (Boolean) -> Unit,
    onTriggerScenario: (SimulatedModelFault, Boolean, Boolean) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.cardElevation(defaultElevation = 4.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val isDarkAgent = isSystemInDarkTheme()
                Column(modifier = Modifier.weight(1f)) {
                    Text("🤖 Agente Substituível (Cap. 8)", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Text(
                        text = if (isModelEnabled) "Primário: LocalModelEngine (MLP 8×8×4)" else "MODELO DESLIGADO → RuleEngine Ativo",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isModelEnabled) (if (isDarkAgent) Color(0xFF90CAF9) else Color(0xFF1565C0))
                        else (if (isDarkAgent) Color(0xFFFF8A65) else Color(0xFFD84315))
                    )
                }
                Switch(checked = isModelEnabled, onCheckedChange = onToggleModel)
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(
                    onClick = { onTriggerScenario(SimulatedModelFault.NONE, true, false) },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
                ) {
                    Text("Buraco Teste", fontSize = 11.sp)
                }
                OutlinedButton(
                    onClick = { onTriggerScenario(SimulatedModelFault.NONE, false, true) },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
                ) {
                    Text("Abstenção", fontSize = 11.sp)
                }
                OutlinedButton(
                    onClick = { onTriggerScenario(SimulatedModelFault.CORRUPT_JSON, true, false) },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
                ) {
                    Text("JSON Inválido", fontSize = 11.sp)
                }
                OutlinedButton(
                    onClick = { onTriggerScenario(SimulatedModelFault.LATENCY_TIMEOUT, true, false) },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
                ) {
                    Text("Timeout", fontSize = 11.sp)
                }
            }

            if (simulatedFault != SimulatedModelFault.NONE) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Falha injetada ativa: ${simulatedFault.name} (toque em 'Buraco Teste' para limpar)",
                    fontSize = 10.sp,
                    color = Color(0xFFC62828)
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            // JSON ao vivo exigido na demonstração (Seção 10.4)
            Surface(
                color = Color(0xFF1E293B),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    if (decision == null) {
                        Text(
                            text = "Aguardando primeira decisão do agente...",
                            color = Color(0xFF94A3B8),
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    } else {
                        val badgeColor = when (decision.toolCall.tool) {
                            AgentTool.EMIT_POTHOLE_ALERT -> Color(0xFFFF8A65)
                            AgentTool.ABSTAIN_INSUFFICIENT_EVIDENCE -> Color(0xFFFFD54F)
                            AgentTool.RECONFIGURE_SAMPLING -> Color(0xFF4FC3F7)
                            AgentTool.KEEP_NORMAL_MONITORING -> Color(0xFF81C784)
                        }
                        Text(
                            text = "Motor: ${decision.engineUsed} • ${String.format(Locale.US, "%.3f ms", decision.latencyMs)}" +
                                (if (decision.usedFallback) " • FALLBACK" else "") +
                                (if (decision.usedSemanticCache) " • CACHE HIT" else ""),
                            color = badgeColor,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                        if (decision.fallbackReason != null) {
                            Text(
                                text = "Motivo recuo: ${decision.fallbackReason}",
                                color = Color(0xFFFCA5A5),
                                fontSize = 10.sp
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = decision.toolCall.rawJson,
                            color = Color(0xFFE2E8F0),
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun EventsSecurityPanel(
    keyProviderStatus: String,
    rawRows: List<EncryptedEventInspectionRow>,
    decryptedEvents: List<StoredPavementEvent>,
    logHistory: List<LogEntry>,
    onInsertDemoEvent: () -> Unit,
    onRefresh: () -> Unit,
    logHistorySection: @Composable (List<LogEntry>) -> Unit
) {
    var showDecrypted by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                val isDarkEvents = isSystemInDarkTheme()
                Text("🔐 Cofre AES-256-GCM + SQLite (Cap. 9)", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text("Chave: $keyProviderStatus", fontSize = 11.sp, color = if (isDarkEvents) Color(0xFF81C784) else Color(0xFF2E7D32))
                Spacer(modifier = Modifier.height(8.dp))

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onInsertDemoEvent, modifier = Modifier.weight(1f)) {
                        Text("Gravar Evento Cifrado", fontSize = 12.sp)
                    }
                    OutlinedButton(onClick = {
                        showDecrypted = !showDecrypted
                        onRefresh()
                    }, modifier = Modifier.weight(1f)) {
                        Text(if (showDecrypted) "Ver Cifrado (SQLite)" else "Decifrar c/ Keystore", fontSize = 12.sp)
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                if (rawRows.isEmpty()) {
                    Text(
                        "Nenhum evento gravado no SQLite ainda. Toque em 'Gravar Evento Cifrado' ou reporte um buraco.",
                        fontSize = 12.sp,
                        color = Color.Gray
                    )
                } else if (!showDecrypted) {
                    Text("Visão em repouso no disco (Lat/Lon/Notas CIFRADOS):", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(modifier = Modifier.height(6.dp))
                    rawRows.take(5).forEach { row ->
                        Surface(
                            color = Color(0xFF0F172A),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)
                        ) {
                            Column(modifier = Modifier.padding(8.dp)) {
                                Text(
                                    "#${row.id} | ${row.severity} | χ²=${String.format(Locale.US, "%.1f", row.chi2)} | Nós=${row.fusedNodesCount}",
                                    color = Color(0xFF38BDF8), fontSize = 11.sp, fontWeight = FontWeight.Bold
                                )
                                Text("IV (12B): ${row.ivHex}", color = Color(0xFFFBBF24), fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                                Text("Blob (${row.cipherSizeBytes}B): ${row.cipherPreviewHex}", color = Color(0xFF94A3B8), fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                            }
                        }
                    }
                } else {
                    Text(
                        "Visão decifrada em memória após autenticação GCM:",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isDarkEvents) Color(0xFF81C784) else Color(0xFF1B5E20)
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    decryptedEvents.take(5).forEach { ev ->
                        Surface(
                            color = if (isDarkEvents) Color(0xFF143524) else Color(0xFFE8F5E9),
                            contentColor = if (isDarkEvents) Color(0xFFF8FAFC) else Color(0xFF0F172A),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)
                        ) {
                            Column(modifier = Modifier.padding(8.dp)) {
                                Text(
                                    "#${ev.id} | ${ev.severity} | Motor: ${ev.engineUsed}",
                                    color = if (isDarkEvents) Color(0xFF81C784) else Color(0xFF1B5E20),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    String.format(Locale.US, "GPS Decifrado: %.5f, %.5f | Pico az: %.2f m/s²", ev.latitude, ev.longitude, ev.peakAz),
                                    fontSize = 11.sp
                                )
                                Text(
                                    "Nota: ${ev.note}",
                                    fontSize = 10.sp,
                                    color = if (isDarkEvents) Color(0xFFCBD5E1) else Color(0xFF37474F)
                                )
                            }
                        }
                    }
                }
            }
        }

        logHistorySection(logHistory)
    }
}

@Composable
fun LearningPanel(
    prediction: NextStatePrediction?,
    segments: List<DiscoveredRoadSegment>,
    outOfSampleMetrics: OutOfSampleMetrics?,
    isBenchmarkRunning: Boolean,
    onRunDemoValidation: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Text("🧠 Aprendizado Online O(1) (Cap. 7)", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text("Data de congelamento da separação: ${DatasetSplit.FREEZE_DATE}", fontSize = 11.sp, color = Color.Gray)
                Spacer(modifier = Modifier.height(8.dp))

                if (prediction != null) {
                    Text("Regime Atual: ${prediction.currentRegime.displayName}", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Próximo Estado Previsto: ${prediction.predictedNextRegime.displayName} (${String.format(Locale.US, "%.1f%%", prediction.confidence * 100.0)})",
                        fontSize = 14.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        String.format(
                            Locale.US,
                            "|az| esperado: %.2f m/s² • Reta asfalto bom: %.2f + %.3f·v • Memória O(1): %d/64 trechos (%d janelas)",
                            prediction.expectedAbsAz, prediction.baselineIntercept, prediction.baselineSlopeK,
                            prediction.activeSegmentCount, prediction.totalWindowsProcessed
                        ),
                        fontSize = 11.sp
                    )
                } else {
                    Text("Nenhuma janela fechada ainda. Ligue o motor ou rode a validação demonstrativa abaixo.", fontSize = 12.sp)
                }

                Spacer(modifier = Modifier.height(10.dp))
                Button(
                    onClick = onRunDemoValidation,
                    enabled = !isBenchmarkRunning,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (isBenchmarkRunning) "Executando validação na borda..." else "Rodar Aprendizado & Validação Fora da Amostra")
                }

                val isDarkLearn = isSystemInDarkTheme()
                outOfSampleMetrics?.let { m ->
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        color = if (isDarkLearn) Color(0xFF172B4D) else Color(0xFFE3F2FD),
                        contentColor = if (isDarkLearn) Color(0xFFF8FAFC) else Color(0xFF0F172A),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(
                                "Resultado em Dados Retidos (Fora da Amostra):",
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp,
                                color = if (isDarkLearn) Color(0xFF90CAF9) else Color(0xFF0D47A1)
                            )
                            Text(
                                String.format(
                                    Locale.US,
                                    "Janelas: %d | Acurácia Top-1: %.2f%% | MAE(|az|): %.3f m/s² | Trechos revisitados: %d | O(1): %s",
                                    m.evaluatedWindows, m.nextStateAccuracy * 100.0, m.vibrationMae, m.recurringSegmentsMatched, m.constantMemoryVerified
                                ),
                                fontSize = 11.sp
                            )
                        }
                    }
                }
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Text("🗺️ Trechos / Lugares Recorrentes Descobertos (${segments.size}/64)", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Spacer(modifier = Modifier.height(6.dp))
                if (segments.isEmpty()) {
                    Text("Sem trechos descobertos ainda.", fontSize = 12.sp, color = Color.Gray)
                } else {
                    segments.take(8).forEach { seg ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    String.format(Locale.US, "Trecho #%d (%.5f, %.5f)", seg.segmentId, seg.centerLat, seg.centerLon),
                                    fontWeight = FontWeight.SemiBold, fontSize = 12.sp
                                )
                                Text(
                                    String.format(
                                        Locale.US,
                                        "Visitas: %d • Janelas: %d • |az|=%.2f±%.2f • v=%.1f km/h",
                                        seg.visitCount, seg.sampleCount, seg.meanAbsAz, seg.stdAbsAz, seg.meanSpeedMps * 3.6
                                    ),
                                    fontSize = 10.sp, color = Color.Gray
                                )
                            }
                            Surface(
                                color = when (seg.quality.name) {
                                    "CRITICAL" -> Color(0xFFFFCDD2)
                                    "POOR" -> Color(0xFFFFE0B2)
                                    "FAIR" -> Color(0xFFFFF9C4)
                                    else -> Color(0xFFC8E6C9)
                                },
                                contentColor = Color(0xFF0F172A),
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(
                                    seg.quality.displayName,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun PerformanceAndBlindPanel(
    thermalState: ThermalPolicyState,
    thermalOverride: Float?,
    schedulabilityReport: SchedulabilityReport?,
    blindSummary: BlindValidationSummary?,
    amdahlReport: AmdahlExperimentReport?,
    isBenchmarkRunning: Boolean,
    onSetThermalOverride: (Float?) -> Unit,
    onRunBenchmarks: () -> Unit
) {
    val isDark = isSystemInDarkTheme()
    val cardTextDark = Color(0xFF0F172A)
    val thermalBg = when (thermalState.level) {
        ThermalLevel.NORMAL -> if (isDark) Color(0xFF143524) else Color(0xFFE8F5E9)
        ThermalLevel.WARM -> if (isDark) Color(0xFF3B2E12) else Color(0xFFFFF8E1)
        ThermalLevel.HOT -> if (isDark) Color(0xFF472512) else Color(0xFFFFE0B2)
        ThermalLevel.CRITICAL -> if (isDark) Color(0xFF4A191C) else Color(0xFFFFCDD2)
    }
    val thermalFg = if (isDark) Color(0xFFF8FAFC) else cardTextDark
    val thermalBorder = if (isDark) Color(0xFFCBD5E1) else Color(0xFF475569)
    val statusGreen = if (isDark) Color(0xFF81C784) else Color(0xFF1B5E20)
    val statusRed = if (isDark) Color(0xFFEF9A9A) else Color(0xFFB71C1C)
    val accentBlue = if (isDark) Color(0xFF90CAF9) else Color(0xFF1565C0)
    val mutedText = if (isDark) Color(0xFFCBD5E1) else Color(0xFF475569)

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Malha Térmica (Cap. 6 + Seção 10.4)
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = thermalBg,
                contentColor = thermalFg
            )
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Text("🌡️ Malha Térmica & Proteção (Cap. 6 / Req. 2.4)", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = thermalFg)
                Text(
                    String.format(
                        Locale.US,
                        "Temp: %.1f °C (%s) • Bateria: %d%% • Nível: %s",
                        thermalState.temperatureC,
                        if (thermalOverride != null) "Simulada" else "Sensor Real",
                        thermalState.batteryPercent,
                        thermalState.level.label
                    ),
                    fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = thermalFg
                )
                Text(
                    String.format(
                        Locale.US,
                        "Taxa Ativa: %.0f Hz (T=%d ms) • Modelo Local: %s • Transições: %d",
                        thermalState.samplingFrequencyHz,
                        thermalState.samplingPeriodMs,
                        if (thermalState.allowLocalModel) "Permitido" else "Pausado",
                        thermalState.transitionCount
                    ),
                    fontSize = 11.sp, color = thermalFg
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val tempButtons = listOf(
                        32.0f to "32°C",
                        39.0f to "39°C",
                        43.0f to "43°C",
                        46.0f to "46°C",
                        null to "Real"
                    )
                    tempButtons.forEach { (targetTemp, label) ->
                        val isSelected = thermalOverride == targetTemp
                        OutlinedButton(
                            onClick = { onSetThermalOverride(targetTemp) },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(2.dp),
                            border = BorderStroke(if (isSelected) 2.dp else 1.dp, if (isSelected) accentBlue else thermalBorder),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (isSelected) (if (isDark) Color(0xFF1E3A5F) else Color(0xFFDBEAFE)) else Color.Transparent,
                                contentColor = thermalFg
                            )
                        ) {
                            Text(label, fontSize = 11.sp, fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium)
                        }
                    }
                }
            }
        }

        // Tabela de Escalonabilidade RTA
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Text("⏱️ Instrumentação & Escalonabilidade RTA (Cap. 6)", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Spacer(modifier = Modifier.height(6.dp))
                if (schedulabilityReport == null) {
                    Text("Aguardando medições de execução (ligue a aquisição ou execute um teste).", fontSize = 12.sp, color = mutedText)
                } else {
                    Text(
                        String.format(
                            Locale.US,
                            "Utilização U=%.3f%% (Limite Liu & Layland: %.1f%%) • %s",
                            schedulabilityReport.totalUtilization * 100.0,
                            schedulabilityReport.liuLaylandBound * 100.0,
                            if (schedulabilityReport.allSchedulableByRta) "ESCALONÁVEL ✅" else "VIOLAÇÃO ❌"
                        ),
                        fontSize = 12.sp, fontWeight = FontWeight.Bold,
                        color = if (schedulabilityReport.allSchedulableByRta) statusGreen else statusRed
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    schedulabilityReport.results.forEach { r ->
                        val s = r.spec.stats
                        Text(
                            String.format(
                                Locale.US,
                                "• P%d %s: méd=%.3f±%.3f | P99=%.3f | máx=%.3f ms | R_i=%.3f ms (D=%.0f)",
                                r.spec.priority, r.spec.name, s.meanMs, s.stdDevMs, s.p99Ms, s.maxMs, r.responseTimeMs, r.spec.deadlineMs
                            ),
                            fontSize = 11.sp, fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }
        }

        // Benchmark Amdahl & Ensaio Cego na Borda (Cap. 10)
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Text("📊 Ensaio Cego, Lei de Amdahl & TRL (Cap. 10)", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Spacer(modifier = Modifier.height(6.dp))
                Button(onClick = onRunBenchmarks, enabled = !isBenchmarkRunning, modifier = Modifier.fillMaxWidth()) {
                    Text(if (isBenchmarkRunning) "Medindo 5 repetições no hardware..." else "Executar Ensaio Cego + Amdahl (5×) no Aparelho")
                }

                blindSummary?.let { b ->
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("Ensaio Cego (Seed ${b.evaluationSeed}, ${b.windowCount} janelas):", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    b.results.forEach { m ->
                        Text(
                            String.format(
                                Locale.US,
                                "• %s: Acc=%.1f%% | Prec=%.1f%% | Rec=%.1f%% | F1=%.1f%% | %.3f ms",
                                m.engineName, m.accuracy * 100.0, m.precision * 100.0, m.recall * 100.0, m.f1Score * 100.0, m.meanLatencyMs
                            ),
                            fontSize = 11.sp
                        )
                    }
                }

                amdahlReport?.let { a ->
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("Lei de Amdahl (${a.availableCores} núcleos, 5 repetições):", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    Text(
                        String.format(
                            Locale.US,
                            "Sem Cache: p=%.1f%% (R²=%.3f) → Speedup máx %.2f×",
                            a.configWithoutCache.estimatedParallelFractionP * 100.0,
                            a.configWithoutCache.rSquared,
                            a.configWithoutCache.points.maxOf { it.meanSpeedup }
                        ),
                        fontSize = 11.sp
                    )
                    Text(
                        String.format(
                            Locale.US,
                            "Com Cache: p=%.1f%% (R²=%.3f) → Speedup máx %.2f× (@4T: %.1f vs %.1f ms)",
                            a.configWithCache.estimatedParallelFractionP * 100.0,
                            a.configWithCache.rSquared,
                            a.configWithCache.points.maxOf { it.meanSpeedup },
                            a.configWithCache.points.first { it.threads == 4 }.meanTimeMs,
                            a.configWithoutCache.points.first { it.threads == 4 }.meanTimeMs
                        ),
                        fontSize = 11.sp
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    "Maturidade Tecnológica: TRL ${TrlAssessment.CURRENT_TRL} (Protótipo demonstrado em ambiente relevante — próximo passo: frota municipal contínua TRL 7).",
                    fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = accentBlue
                )
            }
        }
    }
}

@Composable
fun FleetPanel(
    engine: Engine,
    peers: List<PeerSyncState>,
    fusedAlerts: List<FusedFleetAlert>,
    fleetStatus: String
) {
    val transport = engine.fleetTransport
    val isFleetRunning by (transport?.isRunning?.collectAsState() ?: remember { mutableStateOf(false) })
    var currentSkewMs by remember { mutableStateOf(transport?.simulatedClockSkewMs ?: 0L) }
    var peerIpInput by remember { mutableStateOf("") }
    var localIps by remember { mutableStateOf<List<String>>(emptyList()) }

    LaunchedEffect(isFleetRunning) {
        localIps = withContext(Dispatchers.IO) {
            FleetWifiTransport.getLocalIpv4Addresses()
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Text("🚐 Frota Multi-Nó Wi-Fi Offline (Cap. 9)", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text(
                    "Nó local: ${transport?.coordinator?.localNodeId ?: "N/A"} • UDP ${transport?.listenPort ?: 45678}",
                    fontSize = 12.sp
                )
                Text(
                    "IP local Wi-Fi: ${if (localIps.isEmpty()) "sem Wi-Fi/LAN" else localIps.joinToString(", ")}",
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text("Status: $fleetStatus", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)

                Spacer(modifier = Modifier.height(8.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            if (isFleetRunning) transport?.stop() else transport?.startIfNeeded()
                        },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isFleetRunning) Color(0xFFD32F2F) else Color(0xFF2E7D32)
                        )
                    ) {
                        Text(if (isFleetRunning) "Parar Frota UDP" else "Ligar Frota UDP", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = {
                            transport?.startIfNeeded()
                            transport?.sendHelloAndSync()
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Sync UDP", fontSize = 12.sp)
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = peerIpInput,
                        onValueChange = { peerIpInput = it },
                        label = { Text("IP do par (ex: 192.168.1.177)", fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = {
                            if (transport?.addManualPeer(peerIpInput) == true) {
                                peerIpInput = ""
                            }
                        }
                    ) {
                        Text("Conectar", fontSize = 12.sp)
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                val isDarkFleet = isSystemInDarkTheme()
                Text("Deriva Simulada no Relógio Local (para demo em rede):", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0L to "0 ms", 12_420L to "+12.4 s", -8_650L to "-8.6 s").forEach { (skew, label) ->
                        val isSel = currentSkewMs == skew
                        OutlinedButton(
                            onClick = {
                                currentSkewMs = skew
                                transport?.simulatedClockSkewMs = skew
                            },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (isSel) (if (isDarkFleet) Color(0xFF1E3A5F) else Color(0xFFE3F2FD)) else Color.Transparent,
                                contentColor = if (isSel) (if (isDarkFleet) Color(0xFFF8FAFC) else Color(0xFF0D47A1)) else MaterialTheme.colorScheme.onSurface
                            )
                        ) {
                            Text(label, fontSize = 11.sp)
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            transport?.startIfNeeded()
                            transport?.submitLocalAndBroadcast(-21.23256, -44.99530, 3.0f, 16.0f, 88.0f, "HIGH")
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Enviar Buraco", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = { transport?.triggerThreeNodeDemo() },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Demo 3 Nós Local", fontSize = 12.sp)
                    }
                }
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Text("🕒 Pares Descobertos & Deriva Medida (${peers.size} pares)", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Spacer(modifier = Modifier.height(6.dp))
                if (peers.isEmpty()) {
                    Text("Nenhum par conectado ainda. Conecte no mesmo Hotspot Wi-Fi ou use a simulação de 3 nós.", fontSize = 12.sp, color = Color.Gray)
                } else {
                    peers.forEach { p ->
                        Text(
                            "• ${p.nodeId} (${p.endpoint}) → Deriva θ = ${p.clockOffsetMs} ms | RTT = ${p.rttMs} ms (${p.syncCount}×)",
                            fontSize = 11.sp, fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Text("🔗 Alertas Fundidos Multi-Nó (${fusedAlerts.size})", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Spacer(modifier = Modifier.height(6.dp))
                if (fusedAlerts.isEmpty()) {
                    Text("Nenhum evento fundido ainda.", fontSize = 12.sp, color = Color.Gray)
                } else {
                    val isDarkAlerts = isSystemInDarkTheme()
                    fusedAlerts.take(6).forEach { a ->
                        Surface(
                            color = if (a.isMultiNodeCorroborated) {
                                if (isDarkAlerts) Color(0xFF143524) else Color(0xFFE8F5E9)
                            } else {
                                if (isDarkAlerts) Color(0xFF3B2E12) else Color(0xFFFFF8E1)
                            },
                            contentColor = if (isDarkAlerts) Color(0xFFF8FAFC) else Color(0xFF0F172A),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)
                        ) {
                            Column(modifier = Modifier.padding(8.dp)) {
                                Text(
                                    "${a.fusedSeverity} • ${a.corroboratingNodes.size} nó(s): ${a.corroboratingNodes.joinToString(", ")}",
                                    fontWeight = FontWeight.Bold, fontSize = 11.sp
                                )
                                Text(
                                    String.format(
                                        Locale.US,
                                        "Spread Bruto (antes): %d ms → Corrigido (depois): %d ms | Dist: %.2f m",
                                        a.rawTimestampSpreadMs, a.correctedTimestampSpreadMs, a.maxSpatialSpreadMeters
                                    ),
                                    fontSize = 11.sp
                                )
                                Text(
                                    String.format(
                                        Locale.US,
                                        "Centróide: %.5f, %.5f | Pico az: %.1f m/s² | χ²: %.1f",
                                        a.fusedLatitude, a.fusedLongitude, a.maxPeakAz, a.maxChi2
                                    ),
                                    fontSize = 10.sp,
                                    color = if (isDarkAlerts) Color(0xFFCBD5E1) else Color(0xFF37474F)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
