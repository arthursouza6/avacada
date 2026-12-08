package com.example.pavementquality.domain

import com.example.pavementquality.data.EncryptedEventStore
import com.example.pavementquality.data.FleetWifiTransport
import com.example.pavementquality.data.HardwareSensorManager
import com.example.pavementquality.data.LogRecorder
import com.example.pavementquality.domain.agent.AgentDecisionRecord
import com.example.pavementquality.domain.agent.AgentObservation
import com.example.pavementquality.domain.agent.AgentTool
import com.example.pavementquality.domain.agent.LocalModelEngine
import com.example.pavementquality.domain.agent.PavementAgent
import com.example.pavementquality.domain.agent.RuleEngine
import com.example.pavementquality.domain.agent.SimulatedModelFault
import com.example.pavementquality.domain.evaluation.AmdahlBenchmark
import com.example.pavementquality.domain.evaluation.AmdahlExperimentReport
import com.example.pavementquality.domain.evaluation.BlindValidationRunner
import com.example.pavementquality.domain.evaluation.BlindValidationSummary
import com.example.pavementquality.domain.fleet.FleetCoordinator
import com.example.pavementquality.domain.fleet.FusedFleetAlert
import com.example.pavementquality.domain.fleet.PeerSyncState
import com.example.pavementquality.domain.learning.DiscoveredRoadSegment
import com.example.pavementquality.domain.learning.NextStatePrediction
import com.example.pavementquality.domain.learning.OnlinePavementLearner
import com.example.pavementquality.domain.learning.OutOfSampleMetrics
import com.example.pavementquality.domain.profiling.RealTimeTaskSpec
import com.example.pavementquality.domain.profiling.SchedulabilityAnalyzer
import com.example.pavementquality.domain.profiling.SchedulabilityReport
import com.example.pavementquality.domain.profiling.TaskProfiler
import com.example.pavementquality.domain.profiling.ThermalController
import com.example.pavementquality.domain.profiling.ThermalPolicyState
import com.example.pavementquality.domain.profiling.WcetBasis
import com.example.pavementquality.domain.security.EncryptedEventInspectionRow
import com.example.pavementquality.domain.security.StoredPavementEvent
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlin.math.abs

class Engine(
    private val hardwareManager: HardwareSensorManager,
    private val trackRecord: TrackRecord,
    private val reconciler: Reconciler,
    private val logRecorder: LogRecorder,
    val taskProfiler: TaskProfiler = TaskProfiler(),
    val thermalController: ThermalController = ThermalController(),
    private val schedulabilityAnalyzer: SchedulabilityAnalyzer = SchedulabilityAnalyzer(),
    val groundTruthMarker: GroundTruthMarker = GroundTruthMarker(),
    val onlineLearner: OnlinePavementLearner = OnlinePavementLearner(),
    val localModelEngine: LocalModelEngine = LocalModelEngine(),
    val ruleEngine: RuleEngine = RuleEngine(),
    val encryptedEventStore: EncryptedEventStore? = null,
    val fleetTransport: FleetWifiTransport? = null,
    val keyProviderStatus: String = "Não inicializado"
) {
    val agent: PavementAgent = PavementAgent(
        primaryEngine = localModelEngine,
        fallbackEngine = ruleEngine,
        onReconfigureSamplingPeriod = { periodMs ->
            hardwareManager.updateSamplingPeriod(periodMs)
        }
    )

    companion object {
        const val TASK_BUFFER_WRITE = "T1_BufferCircular"
        const val TASK_RECONCILIATION = "T2_ReconciliacaoMQP"
        const val TASK_LOG_WRITE = "T3_PersistenciaCSV"
        const val TASK_ONLINE_LEARNING = "T4_AprendizadoOnline"
        const val TASK_AGENT_DECISION = "T5_AgenteDecisao"
        const val TASK_ENCRYPTED_STORE = "T6_CifraPersistencia"
        const val TASK_FLEET_FUSION = "T7_FrotaSyncFusao"
    }

    private var job: Job? = null
    private var thermalJob: Job? = null

    private val _latestReconciliation = MutableStateFlow<ReconciledSample?>(null)
    val latestReconciliation: StateFlow<ReconciledSample?> = _latestReconciliation

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning

    private val _lastLogMessage = MutableStateFlow<String?>("Nenhum log gravado ainda.")
    val lastLogMessage: StateFlow<String?> = _lastLogMessage

    private val _thermalState = MutableStateFlow(thermalController.currentState())
    val thermalState: StateFlow<ThermalPolicyState> = _thermalState

    private val _schedulabilityReport = MutableStateFlow<SchedulabilityReport?>(null)
    val schedulabilityReport: StateFlow<SchedulabilityReport?> = _schedulabilityReport

    private val _manualReports = MutableStateFlow<List<ManualRoadReport>>(emptyList())
    val manualReports: StateFlow<List<ManualRoadReport>> = _manualReports

    private val _latestManualBanner = MutableStateFlow<ManualRoadReport?>(null)
    val latestManualBanner: StateFlow<ManualRoadReport?> = _latestManualBanner

    private val _latestPrediction = MutableStateFlow<NextStatePrediction?>(null)
    val latestPrediction: StateFlow<NextStatePrediction?> = _latestPrediction

    private val _discoveredSegments = MutableStateFlow<List<DiscoveredRoadSegment>>(emptyList())
    val discoveredSegments: StateFlow<List<DiscoveredRoadSegment>> = _discoveredSegments

    private val _latestAgentDecision = MutableStateFlow<AgentDecisionRecord?>(null)
    val latestAgentDecision: StateFlow<AgentDecisionRecord?> = _latestAgentDecision

    private val _isLocalModelEnabled = MutableStateFlow(localModelEngine.isEnabled)
    val isLocalModelEnabled: StateFlow<Boolean> = _isLocalModelEnabled

    private val _encryptedRawRows = MutableStateFlow<List<EncryptedEventInspectionRow>>(emptyList())
    val encryptedRawRows: StateFlow<List<EncryptedEventInspectionRow>> = _encryptedRawRows

    private val _decryptedEvents = MutableStateFlow<List<StoredPavementEvent>>(emptyList())
    val decryptedEvents: StateFlow<List<StoredPavementEvent>> = _decryptedEvents

    val fleetPeers: StateFlow<List<PeerSyncState>>? = fleetTransport?.peers
    val fleetFusedAlerts: StateFlow<List<FusedFleetAlert>>? = fleetTransport?.fusedAlerts
    val fleetStatus: StateFlow<String>? = fleetTransport?.lastFleetStatus

    private val _simulatedFault = MutableStateFlow(localModelEngine.simulatedFault)
    val simulatedFault: StateFlow<SimulatedModelFault> = _simulatedFault

    private val _thermalOverrideC = MutableStateFlow<Float?>(null)
    val thermalOverrideC: StateFlow<Float?> = _thermalOverrideC

    private val _outOfSampleDemo = MutableStateFlow<OutOfSampleMetrics?>(null)
    val outOfSampleDemo: StateFlow<OutOfSampleMetrics?> = _outOfSampleDemo

    private val _liveBlindSummary = MutableStateFlow<BlindValidationSummary?>(null)
    val liveBlindSummary: StateFlow<BlindValidationSummary?> = _liveBlindSummary

    private val _liveAmdahlReport = MutableStateFlow<AmdahlExperimentReport?>(null)
    val liveAmdahlReport: StateFlow<AmdahlExperimentReport?> = _liveAmdahlReport

    private val _isBenchmarkRunning = MutableStateFlow(false)
    val isBenchmarkRunning: StateFlow<Boolean> = _isBenchmarkRunning

    val logHistory: StateFlow<List<LogEntry>> = logRecorder.logHistory

    private var lastPersistedAlertMs: Long = 0L

    fun start(scope: CoroutineScope) {
        _isRunning.value = true
        hardwareManager.startAcquisition(scope)
        fleetTransport?.start(scope)
        refreshEncryptedEvents()

        // Malha térmica periódica (1 Hz) lendo temperatura/bateria reais (ou override de ensaio térmico)
        thermalJob?.cancel()
        thermalJob = scope.launch(Dispatchers.Default) {
            while (isActive) {
                val (realTempC, batteryPct) = hardwareManager.readBatteryTelemetry()
                val effectiveTemp = _thermalOverrideC.value ?: realTempC
                updateThermalTelemetry(effectiveTemp, batteryPct)
                delay(1000L)
            }
        }

        job?.cancel()
        job = scope.launch(Dispatchers.Default) {
            var sampleCounter = 0L
            var recentGrossErrors = 0
            hardwareManager.latestVibration
                .filterNotNull()
                .collect { vib ->
                    val currentPeriod = _thermalState.value.samplingPeriodMs.toDouble()
                    val currentDeadline = _thermalState.value.level.deadlineMs

                    // T1: Armazena no buffer circular da Capacidade 3 continuamente
                    taskProfiler.measure(TASK_BUFFER_WRITE, currentPeriod, currentDeadline) {
                        trackRecord.addSample(vib)
                    }

                    // Exige que o GPS tenha fix recente (< 5s) para rodar o MQP (Capacidade 2 requer Z + Velocidade)
                    val fix = hardwareManager.latestFix.value
                    if (fix != null) {
                        val isFixFresh = (System.currentTimeMillis() - fix.timestampMs) <= 5000L
                        if (isFixFresh) {
                            // T2: Reconciliação MQP + detector Qui-Quadrado
                            val result = taskProfiler.measure(TASK_RECONCILIATION, currentPeriod, currentDeadline) {
                                reconciler.reconcile(vib, fix)
                            }
                            _latestReconciliation.value = result
                            if (result.isGrossError) recentGrossErrors++ else recentGrossErrors = (recentGrossErrors - 1).coerceAtLeast(0)

                            val manualLabel = groundTruthMarker.currentCsvLabel(vib.timestampMs)

                            if (_isRecording.value) {
                                // T3: Persistência da amostra em disco (inclui rótulo manual estilo Waze)
                                taskProfiler.measure(TASK_LOG_WRITE, currentPeriod, currentDeadline) {
                                    logRecorder.appendData(vib, fix, manualLabel)
                                }
                            }

                            // T4: Aprendizado Online em memória constante O(1) (respeita proteção térmica)
                            if (_thermalState.value.allowOnlineLearning) {
                                val pred = taskProfiler.measure(TASK_ONLINE_LEARNING, 1000.0, 200.0) {
                                    onlineLearner.observe(vib, fix, result, manualLabel)
                                }
                                if (pred != null) {
                                    _latestPrediction.value = pred
                                    _discoveredSegments.value = onlineLearner.getDiscoveredSegmentsDefensiveCopy()
                                }
                            }

                            // T5: Agente de Decisão (a cada 5 amostras ≈ 250ms ou imediatamente em erro grosseiro)
                            if (result.isGrossError || sampleCounter % 5L == 0L) {
                                val lookbackStart = (vib.timestampMs - 1000L).coerceAtLeast(0L)
                                val recentPeak = trackRecord.getSamplesInWindow(lookbackStart, vib.timestampMs)
                                    .maxOfOrNull { abs(it.zAcceleration) } ?: abs(vib.zAcceleration)
                                val obs = AgentObservation(
                                    vibration = vib,
                                    fix = fix,
                                    reconciled = result,
                                    prediction = _latestPrediction.value,
                                    thermalState = _thermalState.value,
                                    recentPeakAbsAz = recentPeak,
                                    recentGrossErrorCount = recentGrossErrors
                                )
                                val decision = taskProfiler.measure(TASK_AGENT_DECISION, 250.0, 100.0) {
                                    agent.decide(obs)
                                }
                                _latestAgentDecision.value = decision

                                // T6 + T7: Se o agente decidiu emitir alerta de buraco (e passou cooldown de 2s),
                                // cifra o evento em repouso (AES-GCM/SQLite) e difunde para fusão multi-nó (Wi-Fi LAN)
                                if (decision.toolCall.tool == AgentTool.EMIT_POTHOLE_ALERT &&
                                    (vib.timestampMs - lastPersistedAlertMs) >= 2000L
                                ) {
                                    lastPersistedAlertMs = vib.timestampMs
                                    persistAndBroadcastAlert(
                                        fix = fix,
                                        peakAz = recentPeak,
                                        chi2 = result.normalizedResidual,
                                        severity = decision.toolCall.severity ?: "MEDIUM",
                                        note = decision.toolCall.reason,
                                        engineUsed = decision.engineUsed
                                    )
                                }
                            }
                        }
                    }

                    sampleCounter++
                    if (sampleCounter % 20L == 0L) {
                        _schedulabilityReport.value = computeSchedulabilityReport()
                    }
                }
        }
    }

    /**
     * Avalia a malha térmica (real ou injetada em demonstração) e reconfigura a camada 1.
     */
    fun updateThermalTelemetry(temperatureC: Float, batteryPercent: Int = 100): ThermalPolicyState {
        val state = thermalController.evaluate(temperatureC, batteryPercent)
        _thermalState.value = state
        hardwareManager.updateSamplingPeriod(state.samplingPeriodMs)
        return state
    }

    fun computeSchedulabilityReport(basis: WcetBasis = WcetBasis.MAX_MEASURED): SchedulabilityReport? {
        val specs = mutableListOf<RealTimeTaskSpec>()
        val period = _thermalState.value.samplingPeriodMs.toDouble()
        val deadline = _thermalState.value.level.deadlineMs

        taskProfiler.getStats(TASK_BUFFER_WRITE)?.let {
            specs.add(RealTimeTaskSpec(TASK_BUFFER_WRITE, "Buffer Circular (Cap. 3)", 1, period, deadline, it))
        }
        taskProfiler.getStats(TASK_RECONCILIATION)?.let {
            specs.add(RealTimeTaskSpec(TASK_RECONCILIATION, "Reconciliação MQP (Cap. 2)", 2, period, deadline, it))
        }
        taskProfiler.getStats(TASK_LOG_WRITE)?.let {
            specs.add(RealTimeTaskSpec(TASK_LOG_WRITE, "Persistência CSV", 3, period, deadline, it))
        }
        taskProfiler.getStats(TASK_ONLINE_LEARNING)?.let {
            specs.add(RealTimeTaskSpec(TASK_ONLINE_LEARNING, "Aprendizado Online O(1) (Cap. 7)", 4, 1000.0, 200.0, it))
        }
        taskProfiler.getStats(TASK_AGENT_DECISION)?.let {
            specs.add(RealTimeTaskSpec(TASK_AGENT_DECISION, "Agente de Decisão (Cap. 8)", 5, 250.0, 100.0, it))
        }
        taskProfiler.getStats(TASK_ENCRYPTED_STORE)?.let {
            specs.add(RealTimeTaskSpec(TASK_ENCRYPTED_STORE, "Cifra AES-GCM + SQLite (Cap. 9)", 6, 2000.0, 200.0, it))
        }
        taskProfiler.getStats(TASK_FLEET_FUSION)?.let {
            specs.add(RealTimeTaskSpec(TASK_FLEET_FUSION, "Frota Sync + Fusão (Cap. 9)", 7, 2000.0, 500.0, it))
        }
        if (specs.isEmpty()) return null
        return schedulabilityAnalyzer.analyze(specs, basis)
    }

    private fun persistAndBroadcastAlert(
        fix: KinematicFix,
        peakAz: Float,
        chi2: Float,
        severity: String,
        note: String,
        engineUsed: String
    ) {
        val nodeId = fleetTransport?.coordinator?.localNodeId ?: "TabS9-Local"
        val store = encryptedEventStore
        if (store != null) {
            taskProfiler.measure(TASK_ENCRYPTED_STORE, 2000.0, 200.0) {
                runCatching {
                    store.insertEvent(
                        StoredPavementEvent(
                            timestampMs = fix.timestampMs,
                            nodeId = nodeId,
                            severity = severity,
                            chi2 = chi2,
                            peakAz = peakAz,
                            speedMps = fix.speedMetersPerSecond,
                            latitude = fix.latitude,
                            longitude = fix.longitude,
                            note = note,
                            engineUsed = engineUsed
                        )
                    )
                }
            }
            refreshEncryptedEvents()
        }
        val transport = fleetTransport
        if (transport != null) {
            taskProfiler.measure(TASK_FLEET_FUSION, 2000.0, 500.0) {
                transport.submitLocalAndBroadcast(
                    latitude = fix.latitude,
                    longitude = fix.longitude,
                    gpsAccuracyMeters = (fix.speedAccuracyMetersPerSecond * 5f).coerceIn(2f, 20f),
                    peakAz = peakAz,
                    chi2 = chi2,
                    severity = severity
                )
            }
        }
    }

    fun refreshEncryptedEvents() {
        val store = encryptedEventStore ?: return
        runCatching {
            _encryptedRawRows.value = store.readRawEncryptedRows(limit = 10)
            _decryptedEvents.value = store.readDecryptedEvents(limit = 10)
        }
    }

    fun saveManualEventEncryptedAndBroadcast(report: ManualRoadReport) {
        val store = encryptedEventStore
        val nodeId = fleetTransport?.coordinator?.localNodeId ?: "TabS9-Local"
        if (store != null) {
            taskProfiler.measure(TASK_ENCRYPTED_STORE, 2000.0, 200.0) {
                runCatching {
                    store.insertEvent(
                        StoredPavementEvent(
                            timestampMs = report.timestampMs,
                            nodeId = nodeId,
                            severity = if (report.label == RoadAnomalyLabel.POTHOLE) "HIGH" else "MEDIUM",
                            chi2 = report.normalizedResidual,
                            peakAz = report.peakZAccel,
                            speedMps = report.speedMetersPerSecond,
                            latitude = report.latitude,
                            longitude = report.longitude,
                            note = "Marcação manual Waze: ${report.label.displayName}",
                            engineUsed = "GroundTruthWaze"
                        )
                    )
                }
            }
            refreshEncryptedEvents()
        }
        val transport = fleetTransport
        if (transport != null && (report.latitude != 0.0 || report.longitude != 0.0)) {
            taskProfiler.measure(TASK_FLEET_FUSION, 2000.0, 500.0) {
                transport.submitLocalAndBroadcast(
                    latitude = report.latitude,
                    longitude = report.longitude,
                    gpsAccuracyMeters = 5.0f,
                    peakAz = report.peakZAccel,
                    chi2 = report.normalizedResidual,
                    severity = if (report.label == RoadAnomalyLabel.POTHOLE) "HIGH" else "MEDIUM"
                )
            }
        }
    }

    /**
     * Liga ou desliga (remove em execução) o modelo local para demonstrar degradação graciosa ao vivo (Cap. 8).
     */
    fun setLocalModelEnabled(enabled: Boolean) {
        localModelEngine.isEnabled = enabled
        agent.replacePrimaryEngine(if (enabled) localModelEngine else null)
        _isLocalModelEnabled.value = enabled
    }

    fun setThermalOverride(tempC: Float?) {
        _thermalOverrideC.value = tempC
        val (_, batteryPct) = hardwareManager.readBatteryTelemetry()
        val effective = tempC ?: hardwareManager.readBatteryTelemetry().first
        updateThermalTelemetry(effective, batteryPct)
    }

    fun injectAgentScenario(
        fault: SimulatedModelFault = SimulatedModelFault.NONE,
        potholePulse: Boolean = false,
        weakSensor: Boolean = false
    ): AgentDecisionRecord {
        localModelEngine.simulatedFault = fault
        _simulatedFault.value = fault

        val now = System.currentTimeMillis()
        val z = when {
            potholePulse -> 16.4f
            weakSensor -> 4.2f
            else -> 0.55f
        }
        val acc = if (weakSensor) 1 else 3
        val speed = if (weakSensor) 4.0f else 14.5f
        val speedAcc = if (weakSensor) 3.8f else 0.5f

        val vib = VibrationSample(z, acc, now)
        val fix = hardwareManager.latestFix.value?.copy(
            speedMetersPerSecond = speed,
            speedAccuracyMetersPerSecond = speedAcc,
            timestampMs = now
        ) ?: KinematicFix(-21.23256, -44.99530, speed, speedAcc, now)

        val recon = reconciler.reconcile(vib, fix)
        _latestReconciliation.value = recon

        val obs = AgentObservation(
            vibration = vib,
            fix = fix,
            reconciled = recon,
            prediction = _latestPrediction.value,
            thermalState = _thermalState.value,
            recentPeakAbsAz = abs(z),
            recentGrossErrorCount = if (potholePulse) 2 else 1
        )
        val rec = taskProfiler.measure(TASK_AGENT_DECISION, 250.0, 100.0) {
            agent.decide(obs)
        }
        _latestAgentDecision.value = rec
        _schedulabilityReport.value = computeSchedulabilityReport()
        if (rec.toolCall.tool == AgentTool.EMIT_POTHOLE_ALERT) {
            persistAndBroadcastAlert(fix, abs(z), recon.normalizedResidual, rec.toolCall.severity ?: "HIGH", rec.toolCall.reason, rec.engineUsed)
        }
        return rec
    }

    fun insertEncryptedDemoEvent() {
        val now = System.currentTimeMillis()
        val fix = hardwareManager.latestFix.value ?: KinematicFix(-21.23256, -44.99530, 12.0f, 0.5f, now)
        persistAndBroadcastAlert(
            fix = fix.copy(timestampMs = now),
            peakAz = 15.8f,
            chi2 = 74.2f,
            severity = "HIGH",
            note = "Evento demonstração Keystore AES-256-GCM",
            engineUsed = if (_isLocalModelEnabled.value) localModelEngine.engineName else ruleEngine.engineName
        )
        _schedulabilityReport.value = computeSchedulabilityReport()
    }

    fun runOnDeviceLearningAndEvaluationDemo(scope: CoroutineScope) {
        if (_isBenchmarkRunning.value) return
        _isBenchmarkRunning.value = true
        scope.launch(Dispatchers.Default) {
            try {
                // Constrói trajetória determinística reproduzindo trechos urbanos/rodoviários de Lavras
                val trainFrames = buildRepresentativeLavrasFrames(seed = 101, count = 2400, startTs = 1_700_000_000_000L)
                val heldOutFrames = buildRepresentativeLavrasFrames(seed = 2026, count = 1200, startTs = 1_700_005_000_000L)

                onlineLearner.resetWindowBoundary()
                for (f in trainFrames) {
                    val recon = reconciler.reconcile(f.vibration, f.fix)
                    val pred = onlineLearner.observe(f.vibration, f.fix, recon, f.manualLabel)
                    if (pred != null) _latestPrediction.value = pred
                }
                _discoveredSegments.value = onlineLearner.getDiscoveredSegmentsDefensiveCopy()
                _outOfSampleDemo.value = onlineLearner.evaluateFrozenOnHeldOut(heldOutFrames)

                val blindRunner = BlindValidationRunner(seed = 2026L, windowMs = 500L)
                _liveBlindSummary.value = blindRunner.runBlindValidation(listOf(trainFrames), heldOutFrames)

                val observations = heldOutFrames.take(400).map { f ->
                    AgentObservation(
                        vibration = f.vibration,
                        fix = f.fix,
                        reconciled = reconciler.reconcile(f.vibration, f.fix),
                        recentPeakAbsAz = abs(f.vibration.zAcceleration)
                    )
                }
                val amdahl = AmdahlBenchmark(threadCounts = listOf(1, 2, 4, 8), repetitions = 5, prefillWorkMicros = 40L, microBatchSize = 100)
                _liveAmdahlReport.value = amdahl.runExperiment(observations)
                _schedulabilityReport.value = computeSchedulabilityReport()
            } finally {
                _isBenchmarkRunning.value = false
            }
        }
    }

    private fun buildRepresentativeLavrasFrames(seed: Int, count: Int, startTs: Long): List<TelemetryReplay.TelemetryFrame> {
        val rng = kotlin.random.Random(seed)
        val waypoints = listOf(
            Pair(-21.23515, -44.99500),
            Pair(-21.23256, -44.99530),
            Pair(-21.23111, -44.99401),
            Pair(-21.22804, -44.98305)
        )
        return List(count) { i ->
            val ts = startTs + i * 50L
            val wp = waypoints[(i / 150) % waypoints.size]
            val isRoughSeg = ((i / 150) % waypoints.size) == 1
            val isImpact = (i % 120 in 0..2) && (isRoughSeg || rng.nextDouble() < 0.35)
            val az = when {
                isImpact -> 11.5f + rng.nextFloat() * 5.0f
                isRoughSeg -> (rng.nextFloat() - 0.5f) * 2.4f
                else -> (rng.nextFloat() - 0.5f) * 0.9f
            }
            val speed = if (i % 240 in 180..210) 1.5f else 11.0f + rng.nextFloat() * 4.0f
            TelemetryReplay.TelemetryFrame(
                VibrationSample(az, 3, ts),
                KinematicFix(wp.first + rng.nextDouble() * 0.0001, wp.second + rng.nextDouble() * 0.0001, speed, 0.6f, ts)
            )
        }
    }

    /**
     * Registra uma marcação manual em campo ("Botão estilo Waze") para Ground Truth.
     */
    fun reportRoadEvent(label: RoadAnomalyLabel): ManualRoadReport {
        val report = groundTruthMarker.report(
            label = label,
            fix = hardwareManager.latestFix.value,
            trackRecord = trackRecord,
            latestReconciliation = _latestReconciliation.value
        )
        logRecorder.recordManualReportIncrement()
        _manualReports.value = groundTruthMarker.getReportsDefensiveCopy()
        _latestManualBanner.value = report
        saveManualEventEncryptedAndBroadcast(report)
        return report
    }

    /**
     * Desfaz a última marcação manual caso o usuário tenha tocado por engano.
     */
    fun undoLastRoadReport(): ManualRoadReport? {
        val removed = groundTruthMarker.undoLast()
        if (removed != null) {
            logRecorder.recordManualReportDecrement()
            _manualReports.value = groundTruthMarker.getReportsDefensiveCopy()
            _latestManualBanner.value = null
        }
        return removed
    }

    fun dismissManualBanner() {
        _latestManualBanner.value = null
    }

    fun stop() {
        _isRunning.value = false
        hardwareManager.stopAcquisition()
        fleetTransport?.stop()
        if (_isRecording.value) toggleRecording()
        thermalJob?.cancel()
        job?.cancel()
    }

    fun toggleRecording() {
        if (_isRecording.value) {
            _lastLogMessage.value = logRecorder.stopRecording()
            _isRecording.value = false
        } else {
            _lastLogMessage.value = logRecorder.startRecording()
            _isRecording.value = true
        }
    }
}
