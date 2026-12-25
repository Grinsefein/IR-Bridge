package com.example.server

import android.content.Context
import android.os.Build
import com.example.data.IrRemoteEntity
import com.example.data.IrRepository
import com.example.data.IrSignalEntity
import com.example.data.RoutineEntity
import com.example.data.RoutineWithSteps
import com.example.ir.FlipperIrParser
import com.example.routine.RecommendationEngine
import com.example.routine.RoutineJsonCodec
import com.example.routine.RoutineScheduler
import com.example.util.DurationUtils
import com.example.util.NetworkUtils
import com.example.util.WifiAutoHealer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom

enum class MqttConnectionStatus {
    DISABLED,
    CONNECTING,
    CONNECTED,
    ERROR,
}

data class HaMqttState(
    val status: MqttConnectionStatus = MqttConnectionStatus.DISABLED,
    val publishedEntities: Int = 0,
    val lastError: String? = null,
    val lastSyncAt: Long = 0L,
)

/**
 * Vollständige, streng hierarchische Multi-Device Home Assistant MQTT Auto-Discovery Bridge.
 *
 * Struktur pro Handy:
 *   - Bridge-Gerät:      identifiers = [<devId>], name = <devLabel>
 *   - Remote-Subgerät:   identifiers = [<devId>__<remoteSlug>], via_device = <devId>,
 *                        name = "<devLabel> / <remote.name>"
 *   - Tasten-Topics:     irbridge/<devId>/<remoteSlug>/<btnSlug>
 *                        (garantiert eindeutig selbst bei identischen Remote-Namen auf 2+ Handys!)
 *   - HA Entity-ID:      button.<devId>_<remoteSlug>_<btnSlug> via object_id
 *
 * S5-mini-Optimierung:
 *   - Discovery wird nur bei echten Struktur-/Namensänderungen neu gesendet (nicht bei lastTriggeredAt).
 *   - Telemetrie-Intervall 30 s statt 15 s schont Akku und CPU.
 */
class HaMqttBridge(
    private val context: Context,
    private val repository: IrRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var client: SimpleMqttClient? = null
    private var loopJob: Job? = null
    private var observerJob: Job? = null
    private val publishedConfigTopics = mutableSetOf<String>()

    /** Schnelles Lookup: "<remoteSlug>/<btnSlug>" -> signalId (wird bei Sync aktualisiert). */
    @Volatile
    private var hierarchicalSignalMap: Map<String, Long> = emptyMap()

    fun start() {
        stop()
        val cfg = repository.settings.current
        if (!cfg.haMqttEnabled || cfg.haMqttHost.isBlank()) {
            _state.value = HaMqttState(status = MqttConnectionStatus.DISABLED)
            return
        }

        loopJob = scope.launch {
            var backoffMs = 2_000L
            while (repository.settings.current.haMqttEnabled) {
                val currentCfg = repository.settings.current
                val devId = sanitizeDeviceId(currentCfg.haDeviceId)
                if (currentCfg.haMqttHost.isBlank()) {
                    _state.value = HaMqttState(
                        status = MqttConnectionStatus.ERROR,
                        lastError = "Bitte Broker-IP eingeben.",
                    )
                    break
                }

                _state.value = _state.value.copy(
                    status = MqttConnectionStatus.CONNECTING,
                    lastError = null,
                )

                val baseTopic = baseTopicFor(devId)
                val availabilityTopic = "$baseTopic/availability"
                val uniqueSuffix = ByteArray(2).also { SecureRandom().nextBytes(it) }
                    .joinToString("") { "%02x".format(it) }

                val mqtt = SimpleMqttClient(
                    context = context,
                    host = currentCfg.haMqttHost,
                    port = currentCfg.haMqttPort,
                    clientId = "irbridge_${devId}_$uniqueSuffix",
                    username = currentCfg.haMqttUser,
                    password = currentCfg.haMqttPassword,
                    keepAliveSeconds = 45,
                    willTopic = availabilityTopic,
                    willPayload = "offline",
                    willRetain = true,
                    onMessage = { topic, payload -> handleIncoming(topic, payload) },
                    onDisconnected = { reason ->
                        _state.value = _state.value.copy(
                            status = MqttConnectionStatus.ERROR,
                            lastError = reason ?: "MQTT-Verbindung unterbrochen",
                        )
                    },
                )

                val connectRes = mqtt.connect()
                if (connectRes.isSuccess) {
                    client = mqtt
                    backoffMs = 2_000L
                    WifiAutoHealer.rememberCurrentWorkingNetwork(context, repository.settings, currentCfg.haMqttHost)

                    // Eigene Topics + optionales Multi-Client-Broadcast-Topic abonnieren
                    mqtt.subscribe("$baseTopic/#")
                    mqtt.subscribe("$BROADCAST_TOPIC/#")

                    mqtt.publish(availabilityTopic, "online", retain = true)
                    publishDiscoveryAndState()
                    startDbObserver()

                    while (mqtt.isConnected && repository.settings.current.haMqttEnabled) {
                        delay(30_000L)
                        publishTelemetryOnly(mqtt)
                    }
                    observerJob?.cancel()
                    observerJob = null
                } else {
                    val err = connectRes.exceptionOrNull()?.message ?: "Broker nicht erreichbar"
                    _state.value = _state.value.copy(
                        status = MqttConnectionStatus.ERROR,
                        lastError = err,
                    )
                    if (currentCfg.autoHealNetwork && repository.settings.current.haMqttEnabled) {
                        val heal = WifiAutoHealer.troubleshootAndReconnect(
                            context = context,
                            settings = repository.settings,
                            brokerHost = currentCfg.haMqttHost,
                            brokerPort = currentCfg.haMqttPort,
                            manualTrigger = false,
                        )
                        if (heal.recovered) {
                            backoffMs = 1_500L
                        } else {
                            _state.value = _state.value.copy(
                                lastError = "$err · ${heal.message}",
                            )
                        }
                    }
                }

                client = null
                if (!repository.settings.current.haMqttEnabled) break
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
            }
        }
    }

    fun stop() {
        observerJob?.cancel()
        observerJob = null
        loopJob?.cancel()
        loopJob = null
        val c = client
        client = null
        if (c != null) {
            scope.launch {
                c.disconnectGracefully()
            }
        }
        _state.value = HaMqttState(status = MqttConnectionStatus.DISABLED)
    }

    fun republishNow() {
        scope.launch {
            publishDiscoveryAndState()
        }
    }

    private fun startDbObserver() {
        observerJob?.cancel()
        observerJob = scope.launch {
            var lastStructHash: Int? = null
            var lastStateHash: Int? = null
            // Zweistufig für S5-mini-Performance:
            //   - Strukturänderung -> komplette HA-Discovery + State
            //   - Nur Zeiten/Jitter/Schritte/Settings -> nur kompakte State-/Catalog-Topics!
            combine(
                repository.remotes,
                repository.signals,
                repository.routinesWithSteps,
                repository.settings.state,
            ) { r, s, rt, cfg ->
                val structHash = listOf(
                    r.map { "${it.id}:${it.name}" },
                    s.map { "${it.id}:${it.remoteId}:${it.displayName}" },
                    rt.map { "${it.routine.id}:${it.routine.name}:${it.routine.profileName}" },
                    cfg.haDeviceName,
                ).hashCode()
                val stateHash = listOf(
                    structHash,
                    rt.map {
                        val rr = it.routine
                        val st = it.steps.joinToString(",") { x -> "${x.step.signalId}:${x.step.delayAfterMs}:${x.step.delayJitterPercent}:${x.step.repeatCount}" }
                        "${rr.id}:${rr.enabled}:${rr.hour}:${rr.minute}:${rr.daysOfWeekMask}:${rr.intervalMinutes}:${rr.jitterMinutes}:${rr.executionChancePercent}:$st"
                    },
                    cfg.legacySamsungMode,
                    cfg.defaultRepeat,
                    cfg.lowPowerMode,
                    cfg.keepWakeLock,
                    cfg.showOriginalNames,
                ).hashCode()
                structHash to stateHash
            }
                .distinctUntilChanged()
                .collect { (structHash, stateHash) ->
                    if (lastStructHash == null) {
                        lastStructHash = structHash
                        lastStateHash = stateHash
                        return@collect
                    }
                    delay(500L)
                    if (structHash != lastStructHash) {
                        lastStructHash = structHash
                        lastStateHash = stateHash
                        publishDiscoveryAndState()
                    } else if (stateHash != lastStateHash) {
                        lastStateHash = stateHash
                        publishStateOnly()
                    }
                }
        }
    }

    private suspend fun publishDiscoveryAndState() {
        val mqtt = client ?: return
        if (!mqtt.isConnected) return
        val cfg = repository.settings.current
        val devId = sanitizeDeviceId(cfg.haDeviceId)
        val devLabel = cfg.haDeviceName.trim().ifBlank { "IR-Bridge ($devId)" }
        val prefix = cfg.haDiscoveryPrefix.trim('/').ifBlank { "homeassistant" }
        val baseTopic = baseTopicFor(devId)
        val availabilityTopic = "$baseTopic/availability"
        val hw = repository.transmitter.getHardwareInfo()

        val bridgeDevice = JSONObject()
            .put("identifiers", JSONArray().put(devId))
            .put("name", devLabel)
            .put("manufacturer", "IR-Bridge")
            .put("model", "${hw.deviceLabel} · Android ${Build.VERSION.RELEASE}")
            .put("sw_version", com.example.BuildConfig.VERSION_NAME)

        val newTopics = mutableSetOf<String>()

        fun emitDiscovery(topic: String, payload: JSONObject) {
            newTopics.add(topic)
            mqtt.publish(topic, payload.toString(), retain = true)
        }

        // 1. Diagnose- & Status-Sensoren (mit eindeutiger object_id pro Gerät)
        emitDiscovery(
            "$prefix/binary_sensor/$devId/online/config",
            JSONObject()
                .put("name", "Status")
                .put("object_id", "${devId}_online")
                .put("unique_id", "${devId}__online")
                .put("device_class", "connectivity")
                .put("state_topic", availabilityTopic)
                .put("payload_on", "online")
                .put("payload_off", "offline")
                .put("device", bridgeDevice),
        )

        emitDiscovery(
            "$prefix/sensor/$devId/battery/config",
            JSONObject()
                .put("name", "Akku")
                .put("object_id", "${devId}_battery")
                .put("unique_id", "${devId}__battery")
                .put("device_class", "battery")
                .put("unit_of_measurement", "%")
                .put("state_topic", "$baseTopic/state/battery")
                .put("availability_topic", availabilityTopic)
                .put("device", bridgeDevice),
        )

        emitDiscovery(
            "$prefix/sensor/$devId/ip/config",
            JSONObject()
                .put("name", "Lokale IP")
                .put("object_id", "${devId}_ip")
                .put("unique_id", "${devId}__ip")
                .put("icon", "mdi:ip-network")
                .put("state_topic", "$baseTopic/state/ip")
                .put("availability_topic", availabilityTopic)
                .put("device", bridgeDevice),
        )

        emitDiscovery(
            "$prefix/sensor/$devId/last_tx/config",
            JSONObject()
                .put("name", "Letzte Aktion")
                .put("object_id", "${devId}_last_tx")
                .put("unique_id", "${devId}__last_tx")
                .put("icon", "mdi:history")
                .put("state_topic", "$baseTopic/state/last_tx")
                .put("availability_topic", availabilityTopic)
                .put("device", bridgeDevice),
        )

        // 2. Globale Bridge-Steuerelemente in HA
        emitDiscovery(
            "$prefix/button/$devId/sync/config",
            JSONObject()
                .put("name", "Sync aktualisieren")
                .put("object_id", "${devId}_sync")
                .put("unique_id", "${devId}__sync")
                .put("icon", "mdi:sync")
                .put("command_topic", "$baseTopic/sync")
                .put("availability_topic", availabilityTopic)
                .put("device", bridgeDevice),
        )

        emitDiscovery(
            "$prefix/button/$devId/apply_top_suggestion/config",
            JSONObject()
                .put("name", "Beste Empfehlung anlegen")
                .put("object_id", "${devId}_apply_top_suggestion")
                .put("unique_id", "${devId}__apply_top_suggestion")
                .put("icon", "mdi:auto-fix")
                .put("command_topic", "$baseTopic/routines/apply_top_suggestion")
                .put("availability_topic", availabilityTopic)
                .put("device", bridgeDevice),
        )

        emitDiscovery(
            "$prefix/switch/$devId/legacy_mode/config",
            JSONObject()
                .put("name", "Samsung Legacy IR")
                .put("object_id", "${devId}_legacy_mode")
                .put("unique_id", "${devId}__legacy_mode")
                .put("icon", "mdi:chip")
                .put("command_topic", "$baseTopic/settings/legacy_mode")
                .put("state_topic", "$baseTopic/state/legacy_mode")
                .put("payload_on", "ON")
                .put("payload_off", "OFF")
                .put("availability_topic", availabilityTopic)
                .put("device", bridgeDevice),
        )

        emitDiscovery(
            "$prefix/number/$devId/default_repeat/config",
            JSONObject()
                .put("name", "IR-Wiederholungen")
                .put("object_id", "${devId}_default_repeat")
                .put("unique_id", "${devId}__default_repeat")
                .put("icon", "mdi:repeat")
                .put("min", 1)
                .put("max", 5)
                .put("step", 1)
                .put("command_topic", "$baseTopic/settings/default_repeat")
                .put("state_topic", "$baseTopic/state/default_repeat")
                .put("availability_topic", availabilityTopic)
                .put("device", bridgeDevice),
        )

        emitDiscovery(
            "$prefix/switch/$devId/low_power_mode/config",
            JSONObject()
                .put("name", "S5-mini Sparmodus")
                .put("object_id", "${devId}_low_power_mode")
                .put("unique_id", "${devId}__low_power_mode")
                .put("icon", "mdi:leaf")
                .put("command_topic", "$baseTopic/settings/low_power_mode")
                .put("state_topic", "$baseTopic/state/low_power_mode")
                .put("payload_on", "ON")
                .put("payload_off", "OFF")
                .put("availability_topic", availabilityTopic)
                .put("device", bridgeDevice),
        )

        emitDiscovery(
            "$prefix/button/$devId/export_backup/config",
            JSONObject()
                .put("name", "Backup exportieren")
                .put("object_id", "${devId}_export_backup")
                .put("unique_id", "${devId}__export_backup")
                .put("icon", "mdi:file-export-outline")
                .put("command_topic", "$baseTopic/export")
                .put("availability_topic", availabilityTopic)
                .put("device", bridgeDevice),
        )

        // 3. Fernbedienungen als eindeutige Sub-Geräte (device / remote / function)
        val remotes = repository.getAllRemotes()
        val signals = repository.getAllSignals()
        val remoteSlugs = assignUniqueSlugs(remotes.map { it.id to it.name }, fallbackPrefix = "remote")
        val signalsByRemote = signals.groupBy { it.remoteId }
        val newSignalLookup = mutableMapOf<String, Long>()
        val catalogRemotes = JSONArray()

        for (remote in remotes) {
            val rSlug = remoteSlugs[remote.id] ?: "remote_${remote.id}"
            val remoteDevId = "${devId}__${rSlug}"
            val remoteDevice = JSONObject()
                .put("identifiers", JSONArray().put(remoteDevId))
                .put("name", "$devLabel / ${remote.name}")
                .put("manufacturer", "Flipper .ir ($devId)")
                .put("model", "${remote.name} (${remote.sourceFileName})")
                .put("via_device", devId)

            val rSignals = signalsByRemote[remote.id].orEmpty()
            val btnSlugs = assignUniqueSlugs(rSignals.map { it.id to it.displayName }, fallbackPrefix = "btn")
            val catalogSignals = JSONArray()

            for (sig in rSignals) {
                val bSlug = btnSlugs[sig.id] ?: "btn_${sig.id}"
                val functionPath = "$rSlug/$bSlug"
                val commandTopic = "$baseTopic/$functionPath"
                newSignalLookup[functionPath] = sig.id

                val icon = when (sig.displayName.lowercase()) {
                    "an", "aus", "power" -> "mdi:power"
                    "hell" -> "mdi:brightness-7"
                    "dunkel" -> "mdi:brightness-4"
                    "fade", "flash", "smooth" -> "mdi:auto-fix"
                    "blau", "grun", "grün", "rot", "gelb" -> "mdi:palette"
                    else -> "mdi:remote"
                }

                emitDiscovery(
                    "$prefix/button/$devId/${rSlug}_${bSlug}/config",
                    JSONObject()
                        .put("name", sig.displayName)
                        .put("object_id", "${devId}_${rSlug}_${bSlug}")
                        .put("unique_id", "${devId}__${rSlug}__${sig.id}")
                        .put("icon", icon)
                        .put("command_topic", commandTopic)
                        .put("availability_topic", availabilityTopic)
                        .put("device", remoteDevice),
                )

                catalogSignals.put(
                    JSONObject()
                        .put("id", sig.id)
                        .put("slug", bSlug)
                        .put("name", sig.displayName)
                        .put("original_name", sig.originalName)
                        .put("type", sig.type)
                        .put("topic", commandTopic)
                        .put("ha_entity_id", "button.${devId}_${rSlug}_${bSlug}"),
                )
            }

            catalogRemotes.put(
                JSONObject()
                    .put("id", remote.id)
                    .put("slug", rSlug)
                    .put("name", remote.name)
                    .put("ha_device_name", "$devLabel / ${remote.name}")
                    .put("signals", catalogSignals),
            )
        }
        hierarchicalSignalMap = newSignalLookup

        // 4. Routinen- & Plan-Subgeräte (smart strukturiert: Bridge -> Plan -> Aktionen)
        val routinesWithSteps = repository.getAllRoutinesWithSteps()
        val routines = routinesWithSteps.map { it.routine }
        emitDiscovery(
            "$prefix/sensor/$devId/routines_count/config",
            JSONObject()
                .put("name", "Anzahl Routinen")
                .put("object_id", "${devId}_routines_count")
                .put("unique_id", "${devId}__routines_count")
                .put("icon", "mdi:playlist-check")
                .put("state_topic", "$baseTopic/state/routines_count")
                .put("availability_topic", availabilityTopic)
                .put("device", bridgeDevice),
        )

        val groupedPlans = routinesWithSteps.groupBy { it.routine.profileName }
        val planSlugs = MqttRemoteControl.assignUniquePlanSlugs(groupedPlans.keys.toList())
        if (groupedPlans.isNotEmpty()) {
            val planOptions = JSONArray()
            groupedPlans.keys.sortedBy { it.lowercase() }.forEach { planOptions.put(it) }
            planOptions.put("NONE")
            emitDiscovery(
                "$prefix/select/$devId/active_plan/config",
                JSONObject()
                    .put("name", "Aktiver Plan")
                    .put("object_id", "${devId}_active_plan")
                    .put("unique_id", "${devId}__active_plan")
                    .put("icon", "mdi:calendar-multiselect")
                    .put("options", planOptions)
                    .put("command_topic", "$baseTopic/plans/activate_only")
                    .put("state_topic", "$baseTopic/state/active_plan")
                    .put("availability_topic", availabilityTopic)
                    .put("device", bridgeDevice),
            )

            for ((planName, items) in groupedPlans.entries.sortedBy { it.key.lowercase() }) {
                val pSlug = planSlugs[planName] ?: FlipperIrParser.toSlug(planName)
                val planDevice = JSONObject()
                    .put("identifiers", JSONArray().put("${devId}__plan__$pSlug"))
                    .put("name", "$devLabel / Plan: $planName")
                    .put("manufacturer", "IR-Bridge")
                    .put("model", "Zeitplan (${items.size} Slots)")
                    .put("via_device", devId)

                emitDiscovery(
                    "$prefix/switch/$devId/plan_${pSlug}_en/config",
                    JSONObject()
                        .put("name", "Aktiv")
                        .put("object_id", "${devId}_plan_${pSlug}")
                        .put("unique_id", "${devId}__plan_${pSlug}_en")
                        .put("icon", "mdi:calendar-check")
                        .put("command_topic", "$baseTopic/plan/$pSlug/enable")
                        .put("state_topic", "$baseTopic/plan/$pSlug/state")
                        .put("payload_on", "ON")
                        .put("payload_off", "OFF")
                        .put("availability_topic", availabilityTopic)
                        .put("device", planDevice),
                )
                emitDiscovery(
                    "$prefix/button/$devId/plan_${pSlug}_only/config",
                    JSONObject()
                        .put("name", "Nur diesen aktivieren")
                        .put("object_id", "${devId}_plan_${pSlug}_only")
                        .put("unique_id", "${devId}__plan_${pSlug}_only")
                        .put("icon", "mdi:star-check-outline")
                        .put("command_topic", "$baseTopic/plan/$pSlug/activate_only")
                        .put("availability_topic", availabilityTopic)
                        .put("device", planDevice),
                )
                emitDiscovery(
                    "$prefix/button/$devId/plan_${pSlug}_sim/config",
                    JSONObject()
                        .put("name", "Zufalls-Tag testen")
                        .put("object_id", "${devId}_plan_${pSlug}_simulate")
                        .put("unique_id", "${devId}__plan_${pSlug}_sim")
                        .put("icon", "mdi:dice-multiple-outline")
                        .put("command_topic", "$baseTopic/plan/$pSlug/simulate")
                        .put("availability_topic", availabilityTopic)
                        .put("device", planDevice),
                )
                emitDiscovery(
                    "$prefix/button/$devId/plan_${pSlug}_exp/config",
                    JSONObject()
                        .put("name", "JSON exportieren")
                        .put("object_id", "${devId}_plan_${pSlug}_export")
                        .put("unique_id", "${devId}__plan_${pSlug}_exp")
                        .put("icon", "mdi:code-json")
                        .put("command_topic", "$baseTopic/plan/$pSlug/export")
                        .put("availability_topic", availabilityTopic)
                        .put("device", planDevice),
                )
            }
        }

        if (routines.isNotEmpty()) {
            val options = JSONArray()
            routines.forEach { options.put("${it.id}: ${it.name}") }

            emitDiscovery(
                "$prefix/select/$devId/run_routine/config",
                JSONObject()
                    .put("name", "Routine ausführen")
                    .put("object_id", "${devId}_run_routine")
                    .put("unique_id", "${devId}__select_run_routine")
                    .put("icon", "mdi:play-box-outline")
                    .put("options", options)
                    .put("command_topic", "$baseTopic/routines/run_select")
                    .put("state_topic", "$baseTopic/state/last_routine")
                    .put("availability_topic", availabilityTopic)
                    .put("device", bridgeDevice),
            )
        }

        val rtSlugs = assignUniqueSlugs(routines.map { it.id to it.name }, fallbackPrefix = "rt")
        for (rt in routines) {
            val rtSlug = rtSlugs[rt.id] ?: "rt_${rt.id}"
            emitDiscovery(
                "$prefix/button/$devId/rt_${rt.id}/config",
                JSONObject()
                    .put("name", "Routine: ${rt.name}")
                    .put("object_id", "${devId}_routine_${rtSlug}")
                    .put("unique_id", "${devId}__rt_${rt.id}_run")
                    .put("icon", "mdi:play-circle-outline")
                    .put("command_topic", "$baseTopic/rt/${rt.id}/run")
                    .put("availability_topic", availabilityTopic)
                    .put("device", bridgeDevice),
            )
            emitDiscovery(
                "$prefix/switch/$devId/rt_${rt.id}_en/config",
                JSONObject()
                    .put("name", "Zeitplan: ${rt.name}")
                    .put("object_id", "${devId}_schedule_${rtSlug}")
                    .put("unique_id", "${devId}__rt_${rt.id}_en")
                    .put("icon", "mdi:clock-outline")
                    .put("command_topic", "$baseTopic/rt/${rt.id}/enable")
                    .put("state_topic", "$baseTopic/rt/${rt.id}/state")
                    .put("payload_on", "ON")
                    .put("payload_off", "OFF")
                    .put("availability_topic", availabilityTopic)
                    .put("device", bridgeDevice),
            )
        }

        // Veraltete Discovery-Einträge bereinigen
        val obsolete = publishedConfigTopics - newTopics
        for (oldTopic in obsolete) {
            mqtt.publish(oldTopic, "", retain = true)
        }
        publishedConfigTopics.clear()
        publishedConfigTopics.addAll(newTopics)

        // Retained Schema & vollständige Live-Zustände (Pläne, Routinen, Katalog, Einstellungen)
        mqtt.publish("$baseTopic/state/schema", MqttRemoteControl.buildSchemaJson(baseTopic).toString(), retain = true)
        publishStateSnapshots(mqtt, devId, devLabel, baseTopic, remotes, signals, routinesWithSteps, catalogRemotes)
        publishTelemetryOnly(mqtt)

        _state.value = HaMqttState(
            status = MqttConnectionStatus.CONNECTED,
            publishedEntities = newTopics.size,
            lastError = null,
            lastSyncAt = System.currentTimeMillis(),
        )
    }

    private suspend fun publishStateOnly() {
        val mqtt = client ?: return
        if (!mqtt.isConnected) return
        val cfg = repository.settings.current
        val devId = sanitizeDeviceId(cfg.haDeviceId)
        val devLabel = cfg.haDeviceName.trim().ifBlank { "IR-Bridge ($devId)" }
        val baseTopic = baseTopicFor(devId)
        val remotes = repository.getAllRemotes()
        val signals = repository.getAllSignals()
        val routinesWithSteps = repository.getAllRoutinesWithSteps()
        val remoteSlugs = assignUniqueSlugs(remotes.map { it.id to it.name }, fallbackPrefix = "remote")
        val signalsByRemote = signals.groupBy { it.remoteId }
        val catalogRemotes = JSONArray()
        for (remote in remotes) {
            val rSlug = remoteSlugs[remote.id] ?: "remote_${remote.id}"
            val rSignals = signalsByRemote[remote.id].orEmpty()
            val btnSlugs = assignUniqueSlugs(rSignals.map { it.id to it.displayName }, fallbackPrefix = "btn")
            val catalogSignals = JSONArray()
            for (sig in rSignals) {
                val bSlug = btnSlugs[sig.id] ?: "btn_${sig.id}"
                catalogSignals.put(
                    JSONObject()
                        .put("id", sig.id)
                        .put("slug", bSlug)
                        .put("name", sig.displayName)
                        .put("original_name", sig.originalName)
                        .put("type", sig.type)
                        .put("repeat", sig.repeatCount)
                        .put("topic", "$baseTopic/$rSlug/$bSlug")
                        .put("ha_entity_id", "button.${devId}_${rSlug}_${bSlug}"),
                )
            }
            catalogRemotes.put(
                JSONObject()
                    .put("id", remote.id)
                    .put("slug", rSlug)
                    .put("name", remote.name)
                    .put("ha_device_name", "$devLabel / ${remote.name}")
                    .put("signals", catalogSignals),
            )
        }
        publishStateSnapshots(mqtt, devId, devLabel, baseTopic, remotes, signals, routinesWithSteps, catalogRemotes)
        _state.value = _state.value.copy(lastSyncAt = System.currentTimeMillis())
    }

    private fun publishStateSnapshots(
        mqtt: SimpleMqttClient,
        devId: String,
        devLabel: String,
        baseTopic: String,
        remotes: List<IrRemoteEntity>,
        signals: List<IrSignalEntity>,
        routinesWithSteps: List<RoutineWithSteps>,
        catalogRemotes: JSONArray,
    ) {
        val cfg = repository.settings.current
        val routines = routinesWithSteps.map { it.routine }
        val groupedPlans = routinesWithSteps.groupBy { it.routine.profileName }
        val planSlugs = MqttRemoteControl.assignUniquePlanSlugs(groupedPlans.keys.toList())
        val activePlan = MqttRemoteControl.activePlanLabel(routines)

        val catalogRoutines = JSONArray()
        for (item in routinesWithSteps) {
            val rt = item.routine
            val rtJson = RoutineJsonCodec.serializeRoutineObject(item, remotes, signals, includeId = true)
                .put("topic_prefix", "$baseTopic/rt/${rt.id}")
                .put("topic_run", "$baseTopic/rt/${rt.id}/run")
                .put("topic_enable", "$baseTopic/rt/${rt.id}/enable")
                .put("topic_set", "$baseTopic/rt/${rt.id}/set")
            mqtt.publish("$baseTopic/rt/${rt.id}/state", if (rt.enabled) "ON" else "OFF", retain = true)
            mqtt.publish("$baseTopic/state/routines/${rt.id}", rtJson.toString(), retain = true)
            catalogRoutines.put(rtJson)
        }

        val plansSummary = MqttRemoteControl.buildPlansSummaryJson(baseTopic, routinesWithSteps)
        mqtt.publish("$baseTopic/state/plans", plansSummary.toString(), retain = true)
        mqtt.publish("$baseTopic/state/active_plan", activePlan, retain = true)

        for ((planName, items) in groupedPlans) {
            val pSlug = planSlugs[planName] ?: FlipperIrParser.toSlug(planName)
            val enabledCount = items.count { it.routine.enabled }
            val stateStr = when {
                enabledCount == 0 -> "OFF"
                enabledCount == items.size -> "ON"
                else -> "PARTIAL"
            }
            val switchStr = if (enabledCount > 0) "ON" else "OFF"
            mqtt.publish("$baseTopic/plan/$pSlug/state", switchStr, retain = true)
            mqtt.publish("$baseTopic/state/plans/$pSlug/enabled", stateStr, retain = true)
            mqtt.publish(
                "$baseTopic/state/plans/$pSlug",
                RoutineJsonCodec.exportProfileJson(planName, items, remotes, signals),
                retain = true,
            )
        }

        val settingsJson = JSONObject()
            .put("legacy_mode", cfg.legacySamsungMode)
            .put("default_repeat", cfg.defaultRepeat)
            .put("low_power_mode", cfg.lowPowerMode)
            .put("keep_wake_lock", cfg.keepWakeLock)
            .put("show_original_names", cfg.showOriginalNames)
            .put("device_name", devLabel)

        val catalog = JSONObject()
            .put("version", com.example.BuildConfig.VERSION_NAME)
            .put("device_id", devId)
            .put("device_name", devLabel)
            .put("topic_pattern", "irbridge/$devId/<remote>/<function>")
            .put("schema_topic", "$baseTopic/state/schema")
            .put("active_plan", activePlan)
            .put("legacy_mode", cfg.legacySamsungMode)
            .put("default_repeat", cfg.defaultRepeat)
            .put("settings", settingsJson)
            .put("plans", plansSummary.getJSONArray("plans"))
            .put("remotes", catalogRemotes)
            .put("routines", catalogRoutines)

        mqtt.publish("$baseTopic/state/catalog", catalog.toString(), retain = true)
        mqtt.publish("$baseTopic/state/settings", settingsJson.toString(), retain = true)
        mqtt.publish("$baseTopic/state/routines_count", routines.size.toString(), retain = true)
        mqtt.publish("$baseTopic/state/legacy_mode", if (cfg.legacySamsungMode) "ON" else "OFF", retain = true)
        mqtt.publish("$baseTopic/state/default_repeat", cfg.defaultRepeat.toString(), retain = true)
        mqtt.publish("$baseTopic/state/low_power_mode", if (cfg.lowPowerMode) "ON" else "OFF", retain = true)
    }

    private fun publishTelemetryOnly(mqtt: SimpleMqttClient) {
        val cfg = repository.settings.current
        val baseTopic = baseTopicFor(sanitizeDeviceId(cfg.haDeviceId))
        val battery = NetworkUtils.getBatteryPercent(context)
        val ip = NetworkUtils.getLocalIpv4Address() ?: "unbekannt"
        val heal = WifiAutoHealer.state.value
        val netJson = JSONObject()
            .put("ssid", heal.currentSsid)
            .put("local_ip", ip)
            .put("prefix", heal.prefixLength)
            .put("same_subnet", heal.sameSubnetAsBroker ?: false)
            .put("remembered_ssid", cfg.lastGoodWifiSsid)
            .put("root_available", heal.rootAvailable ?: WifiAutoHealer.hasSuBinary())
            .put("auto_heal", cfg.autoHealNetwork)
            .put("use_root", cfg.useRootForNetworkHeal)
            .put("last_heal_message", heal.lastMessage)
        mqtt.publish("$baseTopic/availability", "online", retain = true)
        if (battery >= 0) {
            mqtt.publish("$baseTopic/state/battery", battery.toString(), retain = true)
        }
        mqtt.publish("$baseTopic/state/ip", ip, retain = true)
        mqtt.publish("$baseTopic/state/network", netJson.toString(), retain = true)
    }

    private fun publishResult(
        summary: String,
        ok: Boolean = true,
        action: String? = null,
        requestId: String? = null,
        data: JSONObject? = null,
    ) {
        val baseTopic = baseTopicFor(sanitizeDeviceId(repository.settings.current.haDeviceId))
        val mqtt = client ?: return
        mqtt.publish("$baseTopic/state/last_tx", summary.take(240), retain = true)
        val obj = JSONObject()
            .put("ok", ok)
            .put("message", summary)
            .put("timestamp", System.currentTimeMillis())
        if (!action.isNullOrBlank()) obj.put("action", action)
        if (!requestId.isNullOrBlank()) obj.put("request_id", requestId)
        if (data != null) obj.put("data", data)
        mqtt.publish("$baseTopic/state/last_result", obj.toString(), retain = false)
    }

    private fun handleIncoming(topic: String, payload: String) {
        val baseTopic = baseTopicFor(sanitizeDeviceId(repository.settings.current.haDeviceId))
        val rel = when {
            topic.startsWith("$baseTopic/") -> topic.removePrefix("$baseTopic/")
            topic.startsWith("$BROADCAST_TOPIC/") -> topic.removePrefix("$BROADCAST_TOPIC/")
            else -> return
        }

        scope.launch {
            try {
                when {
                    // Ignoriere eigene Status-/Availability-Echos
                    rel.startsWith("state/") || rel == "availability" || rel.endsWith("/state") -> return@launch

                    // Einzelne Taste per ID (Abwärtskompatibilität)
                    Regex("^sig/\\d+/press$").matches(rel) -> {
                        val id = rel.split("/")[1].toLongOrNull() ?: return@launch
                        val res = repository.sendSignalById(id, source = "HA-MQTT")
                        publishResult(res.message, res.success, action = "sig/press")
                    }

                    // Generisches Senden (JSON: signal_id oder remote+button+repeat)
                    rel == "send" -> {
                        val json = JSONObject(payload.ifBlank { "{}" })
                        val repeat = if (json.has("repeat")) json.optInt("repeat", 1).coerceIn(1, 10) else null
                        val res = when {
                            json.has("signal_id") -> repository.sendSignalById(json.optLong("signal_id"), source = "HA-MQTT", repeatOverride = repeat)
                            json.has("button") -> {
                                val remote = if (json.has("remote") && !json.isNull("remote")) json.optString("remote") else null
                                repository.sendSignalByName(remote, json.optString("button"), source = "HA-MQTT", repeatOverride = repeat)
                            }
                            else -> return@launch
                        }
                        publishResult(res.message, res.success, action = "send")
                    }

                    // RAW-Signal direkt per MQTT
                    rel == "raw" -> {
                        val json = JSONObject(payload.ifBlank { "{}" })
                        val freq = json.optInt("frequency", 38000)
                        val arr = json.optJSONArray("data") ?: return@launch
                        val pulses = IntArray(arr.length()) { arr.optInt(it, 0) }.filter { it > 0 }.toIntArray()
                        val res = repository.sendRaw(freq, pulses, source = "HA-MQTT")
                        publishResult(res.message, res.success, action = "raw")
                    }

                    // Einzelne Routine auslösen (inkl. AlarmManager-Fortsetzung bei Stunden-Pausen!)
                    Regex("^rt/\\d+/run$").matches(rel) -> {
                        val id = rel.split("/")[1].toLongOrNull() ?: return@launch
                        val outcome = repository.executeRoutineFromStep(id, startStepIndex = 0, source = "HA-MQTT")
                        outcome.nextStep?.let { (nextIdx, delayMs) ->
                            RoutineScheduler.scheduleNextStep(context, id, nextIdx, delayMs, "HA-MQTT")
                        }
                        publishResult(outcome.message, outcome.success, action = "rt/run")
                    }

                    // Zeitraffer-Test direkt über rt/<id>/test
                    Regex("^rt/\\d+/test$").matches(rel) -> {
                        val id = rel.split("/")[1].toLongOrNull() ?: return@launch
                        val json = if (payload.trim().startsWith("{")) JSONObject(payload) else JSONObject()
                        json.put("id", id)
                        handleTestRoutineFastForward(json.toString())
                    }

                    // HA Select-Dropdown ("1: Abendlicht")
                    rel == "routines/run_select" -> {
                        val clean = payload.trim()
                        val id = clean.substringBefore(":").trim().toLongOrNull()
                        val match = if (id != null) {
                            repository.getAllRoutines().firstOrNull { it.id == id }
                        } else {
                            repository.getAllRoutines().firstOrNull { it.name.equals(clean, ignoreCase = true) }
                        }
                        if (match != null) {
                            client?.publish("$baseTopic/state/last_routine", "${match.id}: ${match.name}", retain = true)
                            val outcome = repository.executeRoutineFromStep(match.id, startStepIndex = 0, source = "HA-MQTT")
                            outcome.nextStep?.let { (nextIdx, delayMs) ->
                                RoutineScheduler.scheduleNextStep(context, match.id, nextIdx, delayMs, "HA-MQTT")
                            }
                            publishResult(outcome.message, outcome.success, action = "routines/run_select")
                        } else {
                            publishResult("Routine \"$clean\" nicht gefunden.", false, action = "routines/run_select")
                        }
                    }

                    // Mehrere Routinen nacheinander auslösen
                    rel == "routines/run_multi" || rel == "routines/run" -> {
                        handleRunMultiRoutines(payload)
                    }

                    // Zeitraffer-Test über MQTT: {"id":1,"speed":600,"dry_run":false}
                    rel == "routines/test" -> {
                        handleTestRoutineFastForward(payload)
                    }

                    // Beste Empfehlung automatisch als Routine übernehmen
                    rel == "routines/apply_top_suggestion" -> {
                        val rec = RecommendationEngine.analyzeAndRecommend(
                            repository.getAllRemotes(),
                            repository.getAllSignals(),
                        )
                        val top = rec.suggestions.firstOrNull()
                        if (top != null) {
                            val id = repository.saveRoutine(top.toRoutineEntity(), top.toStepEntities())
                            RoutineScheduler.rescheduleAll(context, repository)
                            publishDiscoveryAndState()
                            publishResult("Empfehlung \"${top.title}\" (#$id, Score ${top.fitScore}) angelegt", true, action = "routines/apply_top_suggestion")
                        } else {
                            publishResult("Keine Empfehlung verfügbar.", false, action = "routines/apply_top_suggestion")
                        }
                    }

                    rel == "sync" -> {
                        publishDiscoveryAndState()
                        publishResult("Sync abgeschlossen.", true, action = "sync")
                    }

                    // Smarte Fernverwaltung: Pläne, Routinen, Schritte, Remotes, Tasten, Einstellungen, Export, Schema
                    else -> {
                        val mgmt = MqttRemoteControl.handleManagementCommand(
                            rel = rel,
                            payload = payload,
                            baseTopic = baseTopic,
                            repository = repository,
                        )
                        if (mgmt.handled) {
                            val mqtt = client
                            if (mqtt != null) {
                                mgmt.publishes.forEach { msg ->
                                    mqtt.publish("$baseTopic/${msg.relativeTopic}", msg.payload, retain = msg.retain)
                                }
                            }
                            if (mgmt.needsReschedule) {
                                RoutineScheduler.rescheduleAll(context, repository)
                            }
                            if (mgmt.needsDiscoverySync) {
                                publishDiscoveryAndState()
                            } else if (mgmt.needsStateSync) {
                                publishStateOnly()
                            }
                            publishResult(
                                summary = mgmt.message,
                                ok = mgmt.ok,
                                action = mgmt.action,
                                requestId = mgmt.requestId,
                                data = mgmt.data,
                            )
                        } else {
                            // Hierarchischer Direktbefehl: irbridge/<devId>/<remoteSlug>/<btnSlug>
                            val normalizedRel = rel.removePrefix("remotes/")
                            val parts = normalizedRel.split("/")
                            if (parts.size == 2 && parts[0] !in RESERVED_SEGMENTS) {
                                val rSlug = parts[0]
                                val bSlug = parts[1]
                                val repeat = payload.trim().toIntOrNull()?.coerceIn(1, 10)
                                val lookupId = hierarchicalSignalMap["$rSlug/$bSlug"]
                                val res = if (lookupId != null) {
                                    repository.sendSignalById(lookupId, source = "HA-MQTT", repeatOverride = repeat)
                                } else {
                                    repository.sendSignalByName(rSlug, bSlug, source = "HA-MQTT", repeatOverride = repeat)
                                }
                                publishResult(res.message, res.success, action = "press")
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                publishResult("MQTT-Fehler: ${e.message ?: "ungültige Nutzlast"}", false)
            }
        }
    }

    private suspend fun handleTestRoutineFastForward(payload: String) {
        val json = JSONObject(payload.ifBlank { "{}" })
        val id = json.optLong("id", -1L)
        val speed = json.optInt("speed", 600).coerceIn(1, 100_000)
        val dryRun = json.optBoolean("dry_run", true)
        val routine = repository.getAllRoutines().firstOrNull { it.id == id }
        val steps = if (routine != null) repository.getStepsForRoutine(id) else emptyList()
        if (routine == null || steps.isEmpty()) {
            publishResult("Zeitraffer-Test: Routine #$id nicht gefunden oder leer.", false)
            return
        }
        var ok = 0
        for ((idx, step) in steps.withIndex()) {
            if (!dryRun) {
                val res = repository.sendSignalById(step.signalId, source = "MQTT-TEST", repeatOverride = step.repeatCount)
                if (res.success) ok++
            } else {
                ok++
            }
            if (idx < steps.lastIndex && step.delayAfterMs > 0) {
                val simDelay = DurationUtils.applyStepJitter(step.delayAfterMs.toLong(), step.delayJitterPercent)
                val waitReal = (simDelay / speed).coerceIn(150L, 15_000L)
                delay(waitReal)
            }
        }
        val mode = if (dryRun) "Vorschau" else "Echt-IR"
        publishResult("Test ($mode, ${speed}×) \"${routine.name}\": $ok/${steps.size} Schritte OK", ok == steps.size)
    }

    private suspend fun handleRunMultiRoutines(payload: String) {
        val allRoutines = repository.getAllRoutines()
        val trimmed = payload.trim()
        val targets = mutableListOf<RoutineEntity>()
        var delayBetweenMs = 1500L

        fun resolveOne(token: String) {
            val clean = token.trim()
            val byId = clean.toLongOrNull()?.let { id -> allRoutines.firstOrNull { it.id == id } }
            val match = byId ?: allRoutines.firstOrNull { it.name.equals(clean, ignoreCase = true) }
            if (match != null && targets.none { it.id == match.id }) {
                targets.add(match)
            }
        }

        when {
            trimmed.startsWith("[") -> {
                val arr = JSONArray(trimmed)
                for (i in 0 until arr.length()) resolveOne(arr.optString(i))
            }
            trimmed.startsWith("{") -> {
                val obj = JSONObject(trimmed)
                delayBetweenMs = obj.optLong("delay_ms", 1500L).coerceIn(0L, 60_000L)
                val arr = obj.optJSONArray("routines")
                if (arr != null) {
                    for (i in 0 until arr.length()) resolveOne(arr.optString(i))
                } else if (obj.has("id")) {
                    resolveOne(obj.optString("id"))
                } else if (obj.has("name")) {
                    resolveOne(obj.optString("name"))
                }
            }
            else -> trimmed.split(",").forEach { resolveOne(it) }
        }

        if (targets.isEmpty()) {
            publishResult("Keine passenden Routinen gefunden ($trimmed).", false)
            return
        }

        var okCount = 0
        for ((idx, rt) in targets.withIndex()) {
            val outcome = repository.executeRoutineFromStep(rt.id, startStepIndex = 0, source = "HA-MQTT")
            if (outcome.success) okCount++
            outcome.nextStep?.let { (nextIdx, dMs) ->
                RoutineScheduler.scheduleNextStep(context, rt.id, nextIdx, dMs, "HA-MQTT")
            }
            if (idx < targets.lastIndex && delayBetweenMs > 0L) {
                delay(delayBetweenMs)
            }
        }
        publishResult("Multi-Routine: $okCount/${targets.size} gestartet (${targets.joinToString(", ") { it.name }})", okCount == targets.size)
    }

    private fun baseTopicFor(deviceId: String): String =
        "irbridge/${sanitizeDeviceId(deviceId)}"

    private fun sanitizeDeviceId(raw: String): String =
        FlipperIrParser.toSlug(raw.ifBlank { "ir_bridge" })

    companion object {
        const val BROADCAST_TOPIC = "irbridge/all"

        private val RESERVED_SEGMENTS = setOf(
            "sig", "rt", "routines", "plan", "plans", "settings", "state",
            "send", "raw", "button", "remote", "remotes", "sync",
            "availability", "export", "schema",
        )

        fun assignUniqueSlugs(items: List<Pair<Long, String>>, fallbackPrefix: String): Map<Long, String> {
            val counts = mutableMapOf<String, Int>()
            val result = mutableMapOf<Long, String>()
            for ((id, name) in items.sortedBy { it.first }) {
                val base = FlipperIrParser.toSlug(name).ifBlank { "${fallbackPrefix}_$id" }
                val seen = counts[base] ?: 0
                counts[base] = seen + 1
                result[id] = if (seen == 0) base else "${base}_${seen + 1}"
            }
            return result
        }

        private val _state = MutableStateFlow(HaMqttState())
        val state: StateFlow<HaMqttState> = _state.asStateFlow()
    }
}
