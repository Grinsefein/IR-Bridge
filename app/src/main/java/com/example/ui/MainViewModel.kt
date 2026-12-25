package com.example.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.IrBridgeApp
import com.example.data.BridgeSettings
import com.example.data.IrRemoteEntity
import com.example.data.IrSignalEntity
import com.example.data.RoutineEntity
import com.example.data.RoutineStepEntity
import com.example.data.RoutineWithSteps
import com.example.data.TxLogEntity
import com.example.ir.IrHardwareInfo
import com.example.routine.RecommendationEngine
import com.example.routine.RecommendationResult
import com.example.routine.RoutineJsonCodec
import com.example.routine.RoutineScheduler
import com.example.routine.RoutineSuggestion
import com.example.server.BridgeServerState
import com.example.server.HaMqttBridge
import com.example.server.HaMqttState
import com.example.server.IrBridgeService
import com.example.util.DurationUtils
import com.example.util.LanDiscovery
import com.example.util.LanScanState
import com.example.util.NetworkHealState
import com.example.util.NetworkUtils
import com.example.util.WifiAutoHealer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

data class RoutineTestStep(
    val signalId: Long,
    val signalName: String,
    val remoteName: String,
    val delayAfterMs: Long,
    val delayJitterPercent: Int,
    val repeatCount: Int = 1,
)

data class RoutineTestState(
    val running: Boolean = false,
    val finished: Boolean = false,
    val title: String = "",
    val speedMultiplier: Int = 600,
    val dryRun: Boolean = true,
    val currentStepIndex: Int = 0,
    val totalSteps: Int = 0,
    val currentStepLabel: String = "",
    val simulatedElapsedMs: Long = 0L,
    val totalSimulatedMs: Long = 0L,
    val events: List<String> = emptyList(),
    val summary: String? = null,
)

data class StatusBanner(
    val message: String,
    val isError: Boolean = false,
    val isSimulated: Boolean = false,
    val timestamp: Long = System.currentTimeMillis(),
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as IrBridgeApp
    private val repo = app.repository
    val settings = app.settings

    val remotes: StateFlow<List<IrRemoteEntity>> = repo.remotes
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val signals: StateFlow<List<IrSignalEntity>> = repo.signals
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val routines: StateFlow<List<RoutineWithSteps>> = repo.routinesWithSteps
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val logs: StateFlow<List<TxLogEntity>> = repo.recentLogs
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recommendationResult: StateFlow<RecommendationResult?> = combine(
        repo.remotes,
        repo.signals,
    ) { remoteList, signalList ->
        RecommendationEngine.analyzeAndRecommend(remoteList, signalList)
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val bridgeSettings: StateFlow<BridgeSettings> = settings.state
    val serverState: StateFlow<BridgeServerState> = IrBridgeService.state
    val mqttState: StateFlow<HaMqttState> = HaMqttBridge.state
    val networkHealState: StateFlow<NetworkHealState> = WifiAutoHealer.state

    private val _selectedRemoteId = MutableStateFlow<Long?>(null)
    val selectedRemoteId: StateFlow<Long?> = _selectedRemoteId.asStateFlow()

    private val _editMode = MutableStateFlow(false)
    val editMode: StateFlow<Boolean> = _editMode.asStateFlow()

    private val _lastPressedSignalId = MutableStateFlow<Long?>(null)
    val lastPressedSignalId: StateFlow<Long?> = _lastPressedSignalId.asStateFlow()

    private val _statusBanner = MutableStateFlow<StatusBanner?>(null)
    val statusBanner: StateFlow<StatusBanner?> = _statusBanner.asStateFlow()

    private val _localIp = MutableStateFlow<String?>(NetworkUtils.getLocalIpv4Address())
    val localIp: StateFlow<String?> = _localIp.asStateFlow()

    private val _batteryPercent = MutableStateFlow(NetworkUtils.getBatteryPercent(application))
    val batteryPercent: StateFlow<Int> = _batteryPercent.asStateFlow()

    private val _ignoringBatteryOptimizations = MutableStateFlow(
        NetworkUtils.isIgnoringBatteryOptimizations(application)
    )
    val ignoringBatteryOptimizations: StateFlow<Boolean> = _ignoringBatteryOptimizations.asStateFlow()

    private val _vpnActive = MutableStateFlow(NetworkUtils.isVpnActive(application))
    val vpnActive: StateFlow<Boolean> = _vpnActive.asStateFlow()

    private val _lanScanState = MutableStateFlow(LanScanState())
    val lanScanState: StateFlow<LanScanState> = _lanScanState.asStateFlow()

    private val _routineTestState = MutableStateFlow<RoutineTestState?>(null)
    val routineTestState: StateFlow<RoutineTestState?> = _routineTestState.asStateFlow()
    private var routineTestJob: Job? = null

    val hardwareInfo: IrHardwareInfo = repo.transmitter.getHardwareInfo()

    init {
        viewModelScope.launch {
            repo.ensureSampleSeeded()
            val seededXmas = repo.ensureXmasPlanSeeded()
            seededXmas.forEach { r -> RoutineScheduler.schedule(app, r) }
            // Legacy Samsung-Modus automatisch beim ersten Start vorschlagen
            if (hardwareInfo.isLegacySamsungHint && !settings.current.legacySamsungMode) {
                // Nicht ungefragt überschreiben nach dem ersten Hinweis, nur IP aktualisieren
            }
            refreshDeviceInfo()
            RoutineScheduler.rescheduleAll(app, repo)
            if (settings.current.autoStartServer && settings.current.serverRunningDesired) {
                IrBridgeService.start(app)
            }
        }
        viewModelScope.launch {
            remotes.collect { list ->
                val current = _selectedRemoteId.value
                if (current == null || list.none { it.id == current }) {
                    _selectedRemoteId.value = list.firstOrNull()?.id
                }
            }
        }
    }

    fun selectRemote(id: Long) {
        _selectedRemoteId.value = id
    }

    fun toggleEditMode() {
        _editMode.value = !_editMode.value
    }

    fun clearBanner() {
        _statusBanner.value = null
    }

    fun refreshDeviceInfo() {
        _localIp.value = NetworkUtils.getLocalIpv4Address()
        _batteryPercent.value = NetworkUtils.getBatteryPercent(app)
        _ignoringBatteryOptimizations.value = NetworkUtils.isIgnoringBatteryOptimizations(app)
        _vpnActive.value = NetworkUtils.isVpnActive(app)
        WifiAutoHealer.refreshSnapshot(app, settings)
        IrBridgeService.refreshIp()
    }

    fun runNetworkTroubleshoot() {
        viewModelScope.launch {
            val cfg = settings.current
            val res = WifiAutoHealer.troubleshootAndReconnect(
                context = app,
                settings = settings,
                brokerHost = cfg.haMqttHost,
                brokerPort = cfg.haMqttPort,
                manualTrigger = true,
            )
            refreshDeviceInfo()
            _statusBanner.value = StatusBanner(res.message, isError = !res.recovered)
            if (res.recovered && cfg.haMqttEnabled) {
                IrBridgeService.restartMqtt(app)
            }
        }
    }

    fun saveCurrentWifiNetwork() {
        viewModelScope.launch {
            val (ok, msg) = WifiAutoHealer.saveCurrentNetworkManually(app, settings)
            refreshDeviceInfo()
            _statusBanner.value = StatusBanner(msg, isError = !ok)
        }
    }

    fun clearRememberedWifi() {
        settings.clearRememberedWifi()
        _statusBanner.value = StatusBanner("Gemerktes Ziel-WLAN zurückgesetzt.")
    }

    fun startLanScan() {
        if (_lanScanState.value.scanning) return
        viewModelScope.launch {
            refreshDeviceInfo()
            LanDiscovery.scanLocalNetwork(app) { update ->
                _lanScanState.value = update
            }
        }
    }

    fun sendSignal(signal: IrSignalEntity) {
        viewModelScope.launch {
            _lastPressedSignalId.value = signal.id
            val result = repo.sendSignal(signal, source = "APP")
            _statusBanner.value = StatusBanner(
                message = result.message,
                isError = !result.success,
                isSimulated = result.simulated,
            )
            delay(220)
            if (_lastPressedSignalId.value == signal.id) {
                _lastPressedSignalId.value = null
            }
        }
    }

    fun importMultipleFromUris(items: List<Triple<Uri, String, String>>) {
        if (items.isEmpty()) return
        viewModelScope.launch {
            var importedRemotes = 0
            var totalSignals = 0
            var lastRemoteId: Long? = null
            val errors = mutableListOf<String>()

            for ((uri, customName, fileName) in items) {
                val content = withContext(Dispatchers.IO) {
                    try {
                        app.contentResolver.openInputStream(uri)?.use { stream ->
                            BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).readText()
                        }
                    } catch (_: Exception) {
                        null
                    }
                }
                if (content.isNullOrBlank()) {
                    errors += fileName
                    continue
                }
                val res = repo.importIrContent(customName, fileName, content)
                res.onSuccess { outcome ->
                    importedRemotes++
                    totalSignals += outcome.importedCount
                    lastRemoteId = outcome.remoteId
                }.onFailure {
                    errors += fileName
                }
            }

            if (lastRemoteId != null) {
                _selectedRemoteId.value = lastRemoteId
            }

            val autoSummary = if (lastRemoteId != null && importedRemotes == 1) {
                val remote = repo.getAllRemotes().firstOrNull { it.id == lastRemoteId }
                val sigs = repo.getAllSignals().filter { it.remoteId == lastRemoteId }
                val classified = sigs.map { RecommendationEngine.classifySignal(it) }
                val mapped = classified.count { it.role != com.example.routine.SignalRole.UNKNOWN }
                val category = RecommendationEngine.categorizeDevice(remote?.name.orEmpty(), classified)
                " · ${category.labelDe}, $mapped/${sigs.size} erkannt"
            } else ""

            val message = when {
                importedRemotes == 0 -> "Import fehlgeschlagen (${errors.joinToString(", ")})."
                errors.isEmpty() -> "$importedRemotes Fernbedienung(en) mit $totalSignals Tasten importiert$autoSummary."
                else -> "$importedRemotes importiert ($totalSignals Tasten). Fehler bei: ${errors.joinToString(", ")}"
            }
            _statusBanner.value = StatusBanner(message, isError = importedRemotes == 0)
        }
    }

    fun applySuggestion(
        suggestion: RoutineSuggestion,
        hour: Int,
        minute: Int,
        jitterMinutes: Int,
        daysMask: Int,
        chancePercent: Int,
        delayScale: Float = 1f,
        stepJitterOverride: Int? = null,
    ) {
        val routine = suggestion.toRoutineEntity(
            customHour = hour,
            customMinute = minute,
            customJitter = jitterMinutes,
            customDaysMask = daysMask,
            customChance = chancePercent,
        )
        val steps = suggestion.toStepEntities(
            delayScale = delayScale,
            stepJitterOverride = stepJitterOverride,
        )
        saveRoutine(routine, steps)
    }

    fun importRoutinesJson(
        jsonText: String,
        profileOverride: String? = null,
        pauseOthers: Boolean = false,
    ) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.Default) {
                RoutineJsonCodec.parse(
                    jsonText = jsonText,
                    remotes = repo.getAllRemotes(),
                    signals = repo.getAllSignals(),
                    profileOverride = profileOverride,
                )
            }
            if (result.drafts.isEmpty()) {
                val msg = result.errors.firstOrNull() ?: "Keine gültige Routine gefunden."
                _statusBanner.value = StatusBanner(msg, isError = true)
                return@launch
            }
            val importedProfiles = result.drafts.map { it.routine.profileName }.toSet()
            if (pauseOthers && importedProfiles.size == 1) {
                val target = importedProfiles.first()
                val existing = repo.getAllRoutines()
                existing.filter { it.profileName != target && it.enabled }.forEach { other ->
                    repo.setRoutineEnabled(other.id, false)
                    RoutineScheduler.cancel(app, other.id)
                }
            }
            var savedCount = 0
            for (draft in result.drafts) {
                val id = repo.saveRoutine(draft.routine, draft.steps)
                val saved = draft.routine.copy(id = id)
                RoutineScheduler.schedule(app, saved)
                savedCount++
            }
            val warnCount = result.errors.size + result.warnings.size
            val suffix = if (warnCount > 0) " ($warnCount Hinweis${if (warnCount == 1) "" else "e"})" else ""
            val planLabel = if (importedProfiles.size == 1) " in „${importedProfiles.first()}“" else ""
            _statusBanner.value = StatusBanner(
                "$savedCount Routine${if (savedCount == 1) "" else "n"}$planLabel importiert$suffix.",
                isError = false,
            )
        }
    }

    fun setProfileEnabled(profileName: String, enabled: Boolean) {
        viewModelScope.launch {
            repo.setProfileEnabled(profileName, enabled)
            val all = repo.getAllRoutines().filter { it.profileName == profileName }
            all.forEach { r -> RoutineScheduler.schedule(app, r.copy(enabled = enabled)) }
            _statusBanner.value = StatusBanner(
                if (enabled) "Plan „$profileName“ aktiviert (${all.size})."
                else "Plan „$profileName“ pausiert.",
            )
        }
    }

    fun activateOnlyProfile(profileName: String) {
        viewModelScope.launch {
            repo.setOnlyProfileEnabled(profileName)
            val all = repo.getAllRoutines()
            all.forEach { r ->
                RoutineScheduler.schedule(app, r.copy(enabled = (r.profileName == profileName)))
            }
            _statusBanner.value = StatusBanner("Nur Plan „$profileName“ aktiv – andere Pläne pausiert.")
        }
    }

    fun renameProfile(oldName: String, newName: String) {
        val clean = newName.trim().ifEmpty { return }
        viewModelScope.launch {
            repo.renameProfile(oldName, clean)
            _statusBanner.value = StatusBanner("Plan umbenannt in „$clean“.")
        }
    }

    fun deleteProfile(profileName: String) {
        viewModelScope.launch {
            val targets = repo.getAllRoutines().filter { it.profileName == profileName }
            targets.forEach { RoutineScheduler.cancel(app, it.id) }
            repo.deleteProfile(profileName)
            _statusBanner.value = StatusBanner("Plan „$profileName“ gelöscht (${targets.size} Routinen).")
        }
    }

    fun cloneProfile(sourceName: String, targetName: String, enableCloned: Boolean) {
        viewModelScope.launch {
            val created = repo.cloneProfile(sourceName, targetName, enableCloned)
            if (enableCloned) {
                created.forEach { r -> RoutineScheduler.schedule(app, r) }
            }
            val clean = targetName.trim().ifEmpty { "$sourceName (Kopie)" }
            _statusBanner.value = StatusBanner(
                "Plan „$clean“ geklont (${created.size} Routinen${if (enableCloned) ", aktiv" else ", pausiert"}).",
            )
        }
    }

    fun updateProfileBatch(
        oldName: String,
        newName: String,
        timeShiftMinutes: Int,
        jitterDeltaMinutes: Int,
        chanceDeltaPercent: Int,
    ) {
        viewModelScope.launch {
            val updated = repo.updateProfileBatch(
                oldName = oldName,
                newName = newName,
                timeShiftMinutes = timeShiftMinutes,
                jitterDeltaMinutes = jitterDeltaMinutes,
                chanceDeltaPercent = chanceDeltaPercent,
            )
            updated.forEach { r -> RoutineScheduler.schedule(app, r) }
            val clean = newName.trim().ifEmpty { oldName }
            _statusBanner.value = StatusBanner("Plan „$clean“ aktualisiert (${updated.size} Routinen).")
        }
    }

    fun loadXmasPresetPlan(pauseOthers: Boolean = false) {
        viewModelScope.launch {
            val created = repo.importXmasPresetPlan(pauseOthers = pauseOthers)
            if (pauseOthers) {
                repo.getAllRoutines()
                    .filter { !it.profileName.equals(com.example.routine.XmasPresetPlan.PROFILE_NAME, ignoreCase = true) }
                    .forEach { RoutineScheduler.cancel(app, it.id) }
            }
            created.forEach { r -> RoutineScheduler.schedule(app, r) }
            _statusBanner.value = StatusBanner("X-Mas Plan geladen (${created.size} Routinen, ungeglättet).")
        }
    }

    fun importFromUri(uri: Uri, customName: String, fallbackFileName: String) {
        importMultipleFromUris(listOf(Triple(uri, customName, fallbackFileName)))
    }

    fun importFromText(remoteName: String, fileName: String, content: String) {
        viewModelScope.launch {
            val res = repo.importIrContent(remoteName, fileName, content)
            res.onSuccess { outcome ->
                _selectedRemoteId.value = outcome.remoteId
                val sigs = repo.getAllSignals().filter { it.remoteId == outcome.remoteId }
                val classified = sigs.map { RecommendationEngine.classifySignal(it) }
                val mapped = classified.count { it.role != com.example.routine.SignalRole.UNKNOWN }
                val category = RecommendationEngine.categorizeDevice(remoteName, classified)
                val extra = if (outcome.warning != null) " (${outcome.warning})" else ""
                _statusBanner.value = StatusBanner("${outcome.importedCount} Tasten importiert · ${category.labelDe}, $mapped/${sigs.size} erkannt$extra")
            }.onFailure { err ->
                _statusBanner.value = StatusBanner(err.message ?: "Import fehlgeschlagen.", isError = true)
            }
        }
    }

    fun loadSampleRemote() {
        importFromText(
            remoteName = com.example.ir.FlipperIrParser.SAMPLE_REMOTE6_NAME,
            fileName = com.example.ir.FlipperIrParser.SAMPLE_REMOTE6_FILE,
            content = com.example.ir.FlipperIrParser.SAMPLE_REMOTE6_CONTENT,
        )
    }

    fun renameRemote(remoteId: Long, newName: String) {
        viewModelScope.launch {
            repo.renameRemote(remoteId, newName)
            _statusBanner.value = StatusBanner("Fernbedienung umbenannt.")
        }
    }

    fun autoMapRemote(remoteId: Long) {
        viewModelScope.launch {
            repo.resetRoleOverridesForRemote(remoteId)
            val remote = repo.getAllRemotes().firstOrNull { it.id == remoteId }
            val sigs = repo.getAllSignals().filter { it.remoteId == remoteId }
            val classified = sigs.map { RecommendationEngine.classifySignal(it) }
            val mapped = classified.count { it.role != com.example.routine.SignalRole.UNKNOWN }
            val category = RecommendationEngine.categorizeDevice(remote?.name.orEmpty(), classified)
            _statusBanner.value = StatusBanner(
                "Auto-Zuordnung: ${category.labelDe} · $mapped/${sigs.size} Tasten erkannt."
            )
        }
    }

    fun deleteRemote(remoteId: Long) {
        viewModelScope.launch {
            repo.deleteRemote(remoteId)
            _statusBanner.value = StatusBanner("Fernbedienung gelöscht.")
        }
    }

    fun updateSignal(signal: IrSignalEntity) {
        viewModelScope.launch {
            repo.updateSignal(signal)
            _statusBanner.value = StatusBanner("Taste \"${signal.displayName}\" gespeichert.")
        }
    }

    fun deleteSignal(signalId: Long) {
        viewModelScope.launch {
            repo.deleteSignal(signalId)
            _statusBanner.value = StatusBanner("Taste entfernt.")
        }
    }

    fun saveRoutine(routine: RoutineEntity, steps: List<RoutineStepEntity>) {
        viewModelScope.launch {
            val id = repo.saveRoutine(routine, steps)
            val saved = routine.copy(id = id)
            RoutineScheduler.schedule(app, saved)
            _statusBanner.value = StatusBanner(
                if (saved.enabled) "Routine \"${saved.name}\" geplant." else "Routine \"${saved.name}\" gespeichert.",
            )
        }
    }

    fun toggleRoutine(routine: RoutineEntity, enabled: Boolean) {
        viewModelScope.launch {
            repo.setRoutineEnabled(routine.id, enabled)
            RoutineScheduler.schedule(app, routine.copy(enabled = enabled))
        }
    }

    fun deleteRoutine(routineId: Long) {
        viewModelScope.launch {
            RoutineScheduler.cancel(app, routineId)
            repo.deleteRoutine(routineId)
            _statusBanner.value = StatusBanner("Routine gelöscht.")
        }
    }

    fun runRoutineNow(routineId: Long) {
        viewModelScope.launch {
            val outcome = repo.executeRoutineFromStep(
                routineId = routineId,
                startStepIndex = 0,
                source = "ROUTINE",
                inlineDelayLimitMs = 20_000L,
            )
            outcome.nextStep?.let { (nextIdx, delayMs) ->
                RoutineScheduler.scheduleNextStep(app, routineId, nextIdx, delayMs, "ROUTINE")
            }
            _statusBanner.value = StatusBanner(outcome.message, isError = !outcome.success)
        }
    }

    /**
     * Führt eine Routine oder einen Vorschlag im Zeitraffer-Modus aus.
     * [speedMultiplier] = 0 bedeutet "Sofort" (konstante 0,5 s pro Schritt).
     */
    fun startRoutineTest(
        title: String,
        steps: List<RoutineTestStep>,
        speedMultiplier: Int,
        dryRun: Boolean,
    ) {
        routineTestJob?.cancel()
        if (steps.isEmpty()) return

        val resolvedDelays = steps.mapIndexed { idx, s ->
            if (idx == steps.lastIndex) 0L
            else DurationUtils.applyStepJitter(s.delayAfterMs, s.delayJitterPercent)
        }
        val totalSimMs = resolvedDelays.sum()

        routineTestJob = viewModelScope.launch {
            val log = mutableListOf<String>()
            var elapsedSimMs = 0L
            var okCount = 0

            _routineTestState.value = RoutineTestState(
                running = true,
                finished = false,
                title = title,
                speedMultiplier = speedMultiplier,
                dryRun = dryRun,
                currentStepIndex = 0,
                totalSteps = steps.size,
                currentStepLabel = steps.first().signalName,
                simulatedElapsedMs = 0L,
                totalSimulatedMs = totalSimMs,
                events = emptyList(),
            )

            for ((idx, step) in steps.withIndex()) {
                val clock = DurationUtils.formatClockOffset(elapsedSimMs)
                val statusOk = if (dryRun) {
                    true
                } else {
                    repo.sendSignalById(
                        signalId = step.signalId,
                        source = "TEST",
                        repeatOverride = step.repeatCount,
                    ).success
                }
                if (statusOk) okCount++

                val actionTag = if (dryRun) "Vorschau" else if (statusOk) "Gesendet" else "Fehler"
                val waitInfo = if (idx < steps.lastIndex && resolvedDelays[idx] > 0L) {
                    " · warte ${DurationUtils.formatDuration(resolvedDelays[idx])}"
                } else ""
                log += "$clock  ${step.signalName} (${step.remoteName}) — $actionTag$waitInfo"

                _routineTestState.value = _routineTestState.value?.copy(
                    currentStepIndex = idx + 1,
                    currentStepLabel = "${step.signalName} (${step.remoteName})",
                    simulatedElapsedMs = elapsedSimMs,
                    events = log.toList(),
                )

                if (idx < steps.lastIndex) {
                    val simWait = resolvedDelays[idx]
                    val realWaitMs = when {
                        speedMultiplier <= 0 -> 500L
                        simWait <= 0L -> 150L
                        else -> (simWait / speedMultiplier).coerceIn(120L, 10_000L)
                    }
                    delay(realWaitMs)
                    elapsedSimMs += simWait
                }
            }

            _routineTestState.value = _routineTestState.value?.copy(
                running = false,
                finished = true,
                simulatedElapsedMs = totalSimMs,
                summary = if (dryRun) {
                    "Vorschau abgeschlossen: ${steps.size} Schritte über ${DurationUtils.formatDuration(totalSimMs)} simuliert."
                } else {
                    "Echt-Test abgeschlossen: $okCount/${steps.size} IR-Signale gesendet."
                },
            )
        }
    }

    fun cancelRoutineTest() {
        routineTestJob?.cancel()
        routineTestJob = null
        _routineTestState.value = _routineTestState.value?.copy(
            running = false,
            finished = true,
            summary = "Zeitraffer-Test abgebrochen.",
        )
    }

    fun clearRoutineTest() {
        routineTestJob?.cancel()
        routineTestJob = null
        _routineTestState.value = null
    }

    fun startBridgeServer() {
        refreshDeviceInfo()
        IrBridgeService.start(app)
        _statusBanner.value = StatusBanner("HTTP-Bridge wird gestartet…")
    }

    fun stopBridgeServer() {
        IrBridgeService.stop(app)
        _statusBanner.value = StatusBanner("HTTP-Bridge gestoppt.")
    }

    fun restartBridgeServerIfRunning() {
        if (serverState.value.running) {
            IrBridgeService.stop(app)
            viewModelScope.launch {
                delay(250)
                IrBridgeService.start(app)
            }
        }
    }

    fun updateSettings(transform: (BridgeSettings) -> BridgeSettings) {
        val oldPort = settings.current.serverPort
        val oldWakeLock = settings.current.keepWakeLock
        settings.update(transform)
        if (settings.current.serverPort != oldPort || settings.current.keepWakeLock != oldWakeLock) {
            restartBridgeServerIfRunning()
        }
    }

    fun regenerateToken() {
        settings.regenerateToken()
        _statusBanner.value = StatusBanner("Neuer API-Token erzeugt.")
    }

    fun applyAndConnectMqtt(
        enabled: Boolean,
        host: String,
        port: Int,
        user: String,
        password: String,
        deviceId: String,
        deviceName: String,
        prefix: String,
    ) {
        val cleanHost = NetworkUtils.normalizeHost(host)
        val cleanDeviceId = com.example.ir.FlipperIrParser.toSlug(deviceId.ifBlank { "ir_bridge" })
        settings.update {
            it.copy(
                haMqttEnabled = enabled,
                haMqttHost = cleanHost,
                haMqttPort = port.coerceIn(1, 65535),
                haMqttUser = user.trim(),
                haMqttPassword = password,
                haDeviceId = cleanDeviceId,
                haDeviceName = deviceName.trim().ifBlank { "IR-Bridge ($cleanDeviceId)" },
                haDiscoveryPrefix = prefix.trim('/').ifBlank { "homeassistant" },
            )
        }
        if (enabled) {
            IrBridgeService.start(app)
            IrBridgeService.restartMqtt(app)
            _statusBanner.value = StatusBanner("Home Assistant MQTT ($cleanHost · $cleanDeviceId) wird verbunden…")
        } else {
            IrBridgeService.restartMqtt(app)
            _statusBanner.value = StatusBanner("Home Assistant MQTT getrennt.")
        }
    }

    fun syncMqttDiscoveryNow() {
        IrBridgeService.syncMqtt(app)
        _statusBanner.value = StatusBanner("Entitäten werden mit Home Assistant synchronisiert…")
    }

    fun testHomeAssistantConnection(rawUrl: String) {
        val urlText = rawUrl.trim().trimEnd('/')
        if (urlText.isEmpty()) {
            _statusBanner.value = StatusBanner("Bitte zuerst eine Home-Assistant-URL eingeben.", isError = true)
            return
        }
        viewModelScope.launch {
            val (ok, msg) = withContext(Dispatchers.IO) {
                try {
                    val target = URL("$urlText/api/")
                    val lanNet = NetworkUtils.findLocalLanNetwork(app)
                    val conn = (if (lanNet != null && NetworkUtils.isPrivateOrLocalHost(target.host)) {
                        lanNet.openConnection(target)
                    } else {
                        target.openConnection()
                    } as HttpURLConnection).apply {
                        connectTimeout = 4000
                        readTimeout = 4000
                        requestMethod = "GET"
                    }
                    val code = conn.responseCode
                    conn.disconnect()
                    if (code in listOf(200, 401, 403)) {
                        true to "Home Assistant erreichbar (HTTP $code)."
                    } else {
                        false to "Antwort von HA: HTTP $code."
                    }
                } catch (e: Exception) {
                    false to "HA nicht erreichbar: ${e.message ?: "Timeout"}"
                }
            }
            _statusBanner.value = StatusBanner(msg, isError = !ok)
        }
    }

    fun clearLogs() {
        viewModelScope.launch {
            repo.clearLogs()
            _statusBanner.value = StatusBanner("Protokoll geleert.")
        }
    }
}
