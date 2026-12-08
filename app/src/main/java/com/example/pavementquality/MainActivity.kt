package com.example.pavementquality

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.pavementquality.data.HardwareSensorManager
import com.example.pavementquality.domain.Engine
import com.example.pavementquality.domain.LogEntry
import com.example.pavementquality.domain.ManualRoadReport
import com.example.pavementquality.domain.RoadAnomalyLabel
import com.example.pavementquality.service.AcquisitionService
import com.example.pavementquality.theme.PavementQualityTheme
import com.example.pavementquality.ui.AgentControlCard
import com.example.pavementquality.ui.EventsSecurityPanel
import com.example.pavementquality.ui.FleetPanel
import com.example.pavementquality.ui.LearningPanel
import com.example.pavementquality.ui.PerformanceAndBlindPanel
import kotlinx.coroutines.delay
import java.util.Locale

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val app = application as PavementApp

        setContent {
            PavementQualityTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    DashboardScreen(
                        hardwareManager = app.hardwareManager,
                        engine = app.engine,
                        onStartService = { startAcquisitionService() },
                        onStopService = { stopAcquisitionService() }
                    )
                }
            }
        }
    }

    private fun startAcquisitionService() {
        val intent = Intent(this, AcquisitionService::class.java)
        startForegroundService(intent)
    }

    private fun stopAcquisitionService() {
        val intent = Intent(this, AcquisitionService::class.java).apply {
            action = "STOP"
        }
        startService(intent)
    }
}

private enum class DashboardTab(val title: String) {
    OPERATION("Operação"),
    EVENTS("Eventos"),
    LEARNING("Aprendizado"),
    PERFORMANCE("Desempenho"),
    FLEET("Frota")
}

@Composable
fun DashboardScreen(
    hardwareManager: HardwareSensorManager,
    engine: Engine,
    onStartService: () -> Unit,
    onStopService: () -> Unit
) {
    val vib by hardwareManager.latestVibration.collectAsState(initial = null)
    val fix by hardwareManager.latestFix.collectAsState(initial = null)
    val gpsStatus by hardwareManager.gpsStatus.collectAsState()
    val recon by engine.latestReconciliation.collectAsState(initial = null)

    val isRecording by engine.isRecording.collectAsState()
    val logMessage by engine.lastLogMessage.collectAsState()
    val logHistory by engine.logHistory.collectAsState()
    val manualReports by engine.manualReports.collectAsState()
    val activeBanner by engine.latestManualBanner.collectAsState()

    val thermalState by engine.thermalState.collectAsState()
    val thermalOverride by engine.thermalOverrideC.collectAsState()
    val schedReport by engine.schedulabilityReport.collectAsState()
    val prediction by engine.latestPrediction.collectAsState()
    val segments by engine.discoveredSegments.collectAsState()
    val outOfSampleDemo by engine.outOfSampleDemo.collectAsState()
    val agentDecision by engine.latestAgentDecision.collectAsState()
    val isModelEnabled by engine.isLocalModelEnabled.collectAsState()
    val simFault by engine.simulatedFault.collectAsState()
    val rawRows by engine.encryptedRawRows.collectAsState()
    val decryptedEvents by engine.decryptedEvents.collectAsState()
    val blindSummary by engine.liveBlindSummary.collectAsState()
    val amdahlReport by engine.liveAmdahlReport.collectAsState()
    val isBenchmarkRunning by engine.isBenchmarkRunning.collectAsState()

    val fleetPeers by (engine.fleetPeers?.collectAsState() ?: remember { mutableStateOf(emptyList()) })
    val fleetFused by (engine.fleetFusedAlerts?.collectAsState() ?: remember { mutableStateOf(emptyList()) })
    val fleetStatus by (engine.fleetStatus?.collectAsState() ?: remember { mutableStateOf("Frota indisponível") })

    val coroutineScope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val haptic = LocalHapticFeedback.current
    val isEngineRunning by engine.isRunning.collectAsState()
    var selectedTab by remember { mutableStateOf(DashboardTab.OPERATION) }

    LaunchedEffect(activeBanner?.id) {
        if (activeBanner != null) {
            delay(4000L)
            engine.dismissManualBanner()
        }
    }

    fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(context, android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(context, android.Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    var startPendingAfterPermission by remember { mutableStateOf(false) }

    val permissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val locOk = results[android.Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            results[android.Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (startPendingAfterPermission && locOk) {
            startPendingAfterPermission = false
            onStartService()
        } else {
            startPendingAfterPermission = false
        }
    }

    LaunchedEffect(Unit) {
        val permissions = mutableListOf(
            android.Manifest.permission.ACCESS_FINE_LOCATION,
            android.Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            permissions.add(android.Manifest.permission.POST_NOTIFICATIONS)
        }
        permissionLauncher.launch(permissions.toTypedArray())
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Cabeçalho compacto + barra de status ao vivo das 3 camadas
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "Qualidade de Pavimento — Borda",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = String.format(
                        Locale.US,
                        "%.0f Hz • %.1f°C • %s • Frota: %d par(es)",
                        thermalState.samplingFrequencyHz,
                        thermalState.temperatureC,
                        if (isModelEnabled) "MLP Local" else "RuleEngine",
                        fleetPeers.size
                    ),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // 5 Painéis exigidos pela Seção 6.3 (Operação, Eventos, Aprendizado, Desempenho, Frota)
            PrimaryScrollableTabRow(
                selectedTabIndex = selectedTab.ordinal,
                edgePadding = 8.dp
            ) {
                DashboardTab.entries.forEach { tab ->
                    Tab(
                        selected = selectedTab == tab,
                        onClick = { selectedTab = tab },
                        text = { Text(tab.title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                    )
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(16.dp)
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                when (selectedTab) {
                    DashboardTab.OPERATION -> {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Button(
                                onClick = {
                                    if (isEngineRunning) {
                                        onStopService()
                                    } else if (hasLocationPermission()) {
                                        onStartService()
                                    } else {
                                        startPendingAfterPermission = true
                                        val permissions = mutableListOf(
                                            android.Manifest.permission.ACCESS_FINE_LOCATION,
                                            android.Manifest.permission.ACCESS_COARSE_LOCATION
                                        )
                                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                                            permissions.add(android.Manifest.permission.POST_NOTIFICATIONS)
                                        }
                                        permissionLauncher.launch(permissions.toTypedArray())
                                    }
                                },
                                modifier = Modifier.weight(1f).height(56.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = if (isEngineRunning) Color(0xFFD32F2F) else Color(0xFF388E3C))
                            ) {
                                Text(text = if (isEngineRunning) "PARAR" else "LIGAR", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                            }

                            Spacer(modifier = Modifier.width(8.dp))

                            Button(
                                onClick = { engine.toggleRecording() },
                                modifier = Modifier.weight(1f).height(56.dp),
                                enabled = isEngineRunning,
                                colors = ButtonDefaults.buttonColors(containerColor = if (isRecording) Color(0xFFB71C1C) else Color(0xFF1976D2))
                            ) {
                                Text(text = if (isRecording) "🔴 GRAVANDO..." else "GRAVAR TRAJETO", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))
                        Text(text = logMessage ?: "", fontSize = 11.sp, color = Color.Gray, textAlign = TextAlign.Center)
                        Spacer(modifier = Modifier.height(10.dp))

                        WazeReportPanel(
                            reports = manualReports,
                            isRecording = isRecording,
                            onReport = { label ->
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                engine.reportRoadEvent(label)
                            }
                        )

                        Spacer(modifier = Modifier.height(12.dp))

                        AgentControlCard(
                            decision = agentDecision,
                            isModelEnabled = isModelEnabled,
                            simulatedFault = simFault,
                            onToggleModel = { engine.setLocalModelEnabled(it) },
                            onTriggerScenario = { fault, pothole, weak ->
                                engine.injectAgentScenario(fault = fault, potholePulse = pothole, weakSensor = weak)
                            }
                        )

                        Spacer(modifier = Modifier.height(12.dp))

                        val isPothole = recon?.isGrossError == true
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(
                                containerColor = if (isPothole) Color(0xFFFFCDD2) else Color(0xFFC8E6C9),
                                contentColor = Color(0xFF0F172A)
                            )
                        ) {
                            Column(modifier = Modifier.padding(14.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("Status da Via (Camada 1 — MQP)", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                Text(
                                    text = if (isPothole) "🚨 BURACO DETECTADO!" else "✅ ASFALTO NORMAL",
                                    fontSize = 19.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isPothole) Color(0xFFB71C1C) else Color(0xFF1B5E20)
                                )
                                Text("Resíduo Global Janela (χ²): ${String.format(Locale.US, "%.2f", recon?.normalizedResidual ?: 0f)}", fontSize = 12.sp)
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        SensorCard(
                            title = "Acelerômetro (Eixo Z Linear)",
                            value = String.format(Locale.US, "%.2f m/s²", vib?.zAcceleration ?: 0f),
                            subValue = "Qualidade do Sensor: ${vib?.accuracy ?: 0} • Período: ${thermalState.samplingPeriodMs} ms"
                        )

                        Spacer(modifier = Modifier.height(12.dp))

                        val isFixFresh = fix != null && (System.currentTimeMillis() - (fix?.timestampMs ?: 0L)) < 5000L
                        SensorCard(
                            title = "Velocidade GPS",
                            value = if (isFixFresh) String.format(Locale.US, "%.1f km/h", (fix?.speedMetersPerSecond ?: 0f) * 3.6f) else "--- km/h",
                            subValue = if (fix != null) {
                                String.format(
                                    Locale.US,
                                    "Lat: %.5f | Lon: %.5f\nPrecisão: ±%.1f m/s • %s",
                                    fix?.latitude, fix?.longitude, fix?.speedAccuracyMetersPerSecond ?: 0f, gpsStatus.statusMessage
                                )
                            } else {
                                gpsStatus.statusMessage
                            }
                        )
                    }

                    DashboardTab.EVENTS -> {
                        EventsSecurityPanel(
                            keyProviderStatus = engine.keyProviderStatus,
                            rawRows = rawRows,
                            decryptedEvents = decryptedEvents,
                            logHistory = logHistory,
                            onInsertDemoEvent = { engine.insertEncryptedDemoEvent() },
                            onRefresh = { engine.refreshEncryptedEvents() },
                            logHistorySection = { history -> LogHistoryCard(history = history) }
                        )
                    }

                    DashboardTab.LEARNING -> {
                        LearningPanel(
                            prediction = prediction,
                            segments = segments,
                            outOfSampleMetrics = outOfSampleDemo,
                            isBenchmarkRunning = isBenchmarkRunning,
                            onRunDemoValidation = { engine.runOnDeviceLearningAndEvaluationDemo(coroutineScope) }
                        )
                    }

                    DashboardTab.PERFORMANCE -> {
                        PerformanceAndBlindPanel(
                            thermalState = thermalState,
                            thermalOverride = thermalOverride,
                            schedulabilityReport = schedReport,
                            blindSummary = blindSummary,
                            amdahlReport = amdahlReport,
                            isBenchmarkRunning = isBenchmarkRunning,
                            onSetThermalOverride = { engine.setThermalOverride(it) },
                            onRunBenchmarks = { engine.runOnDeviceLearningAndEvaluationDemo(coroutineScope) }
                        )
                    }

                    DashboardTab.FLEET -> {
                        FleetPanel(
                            engine = engine,
                            peers = fleetPeers,
                            fusedAlerts = fleetFused,
                            fleetStatus = fleetStatus
                        )
                    }
                }
            }
        }

        // Notificação flutuante estilo Waze no topo da tela com botão DESFAZER
        AnimatedVisibility(
            visible = activeBanner != null,
            enter = slideInVertically(initialOffsetY = { -it }) + fadeIn(),
            exit = slideOutVertically(targetOffsetY = { -it }) + fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(horizontal = 12.dp, vertical = 12.dp)
        ) {
            activeBanner?.let { report ->
                WazeAlertBanner(
                    report = report,
                    onUndo = { engine.undoLastRoadReport() }
                )
            }
        }
    }
}

@Composable
fun WazeReportPanel(
    reports: List<ManualRoadReport>,
    isRecording: Boolean,
    onReport: (RoadAnomalyLabel) -> Unit
) {
    val potholes = reports.count { it.label == RoadAnomalyLabel.POTHOLE }
    val bumps = reports.count { it.label == RoadAnomalyLabel.SPEED_BUMP }
    val rough = reports.count { it.label == RoadAnomalyLabel.ROUGH_PATCH }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 4.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF3E0))
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "📍 Marcação em Campo (Ground Truth)",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFFE65100)
                )
                Surface(
                    color = if (isRecording) Color(0xFFFFCDD2) else Color(0xFFE0E0E0),
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = if (isRecording) "GRAVANDO NO CSV" else "MODO ENSAIO",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isRecording) Color(0xFFB71C1C) else Color(0xFF424242),
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Button(
                onClick = { onReport(RoadAnomalyLabel.POTHOLE) },
                modifier = Modifier.fillMaxWidth().height(58.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF6D00))
            ) {
                Text(
                    text = "⚠️ REPORTAR BURACO AGORA",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = Color.White
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { onReport(RoadAnomalyLabel.SPEED_BUMP) },
                    modifier = Modifier.weight(1f).height(42.dp),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("🟡 Lombada", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF5D4037))
                }
                OutlinedButton(
                    onClick = { onReport(RoadAnomalyLabel.ROUGH_PATCH) },
                    modifier = Modifier.weight(1f).height(42.dp),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("🟠 Pista Irregular", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFBF360C))
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = "Sessão: $potholes buraco(s) • $bumps lombada(s) • $rough irregular(es)",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = Color(0xFF5D4037),
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
fun WazeAlertBanner(
    report: ManualRoadReport,
    onUndo: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 8.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF212121))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp).fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "⚠️ ${report.label.displayName} reportado! (#${report.id})",
                    color = Color(0xFFFFAB40),
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
                Text(
                    text = String.format(
                        Locale.US,
                        "Vel: %.1f km/h • Pico az: %.2f m/s² • χ²: %.1f",
                        report.speedMetersPerSecond * 3.6f,
                        report.peakZAccel,
                        report.normalizedResidual
                    ),
                    color = Color.White,
                    fontSize = 12.sp
                )
            }
            TextButton(onClick = onUndo) {
                Text("DESFAZER", color = Color(0xFFFF5252), fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
            }
        }
    }
}

@Composable
fun LogHistoryCard(history: List<LogEntry>) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "📁 Histórico de Logs CSV",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (history.isNotEmpty()) {
                    Text(
                        text = "${history.size} salvo(s)",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            if (history.isEmpty()) {
                Text(
                    text = "Nenhum trajeto gravado ainda.",
                    fontSize = 12.sp,
                    color = Color.Gray,
                    modifier = Modifier.padding(vertical = 4.dp)
                )
            } else {
                history.forEachIndexed { index, entry ->
                    if (index > 0) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(1.dp)
                                .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = entry.filename,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            val reportsSuffix = if (entry.manualReportCount > 0) " • ${entry.manualReportCount} marcação(ões)" else ""
                            Text(
                                text = "${entry.savedAt} • ${entry.sampleCount} amostras (${entry.durationFormatted})$reportsSuffix",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Surface(
                            color = Color(0xFFE8F5E9),
                            shape = RoundedCornerShape(4.dp),
                            modifier = Modifier.padding(start = 8.dp)
                        ) {
                            Text(
                                text = "Downloads",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF2E7D32),
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SensorCard(title: String, value: String, subValue: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.cardElevation(defaultElevation = 4.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(text = title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Spacer(modifier = Modifier.height(8.dp))
            Text(text = value, fontSize = 30.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
            Spacer(modifier = Modifier.height(4.dp))
            Text(text = subValue, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
