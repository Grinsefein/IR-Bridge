package com.example.server

import com.example.data.IrRemoteEntity
import com.example.data.IrRepository
import com.example.data.IrSignalEntity
import com.example.data.RoutineEntity
import com.example.data.RoutineStepEntity
import com.example.data.RoutineWithSteps
import com.example.ir.FlipperIrParser
import com.example.routine.RoutineJsonCodec
import com.example.routine.RoutinePlanSimulator
import com.example.routine.XmasPresetPlan
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import kotlin.random.Random

/**
 * Ergebnis einer ferngesteuerten MQTT-Aktion (entkoppelt vom Socket für saubere Unit-Tests).
 */
data class MqttPublishMessage(
    val relativeTopic: String,
    val payload: String,
    val retain: Boolean = false,
)

data class MqttCommandOutcome(
    val handled: Boolean,
    val ok: Boolean = true,
    val action: String = "",
    val message: String = "",
    val requestId: String? = null,
    val needsDiscoverySync: Boolean = false,
    val needsStateSync: Boolean = false,
    val needsReschedule: Boolean = false,
    val publishes: List<MqttPublishMessage> = emptyList(),
    val data: JSONObject? = null,
)

/**
 * Smarte, hierarchische MQTT-Fernsteuerungs- und Editier-Engine für:
 *   - Pläne (create, import, replace, edit/batch-shift, rename, clone, enable, activate_only, delete, export, simulate, load_preset)
 *   - Routinen (create, set/update PATCH, Einzelfeld-Topics, clone, delete, export)
 *   - Schritte (steps/set, steps/add, steps/<idx>/set, steps/<idx>/delete)
 *   - Fernbedienungen & Tasten (remote/<slug>/rename, remote/<slug>/delete, button/rename, button/update, button/delete, remotes/import_ir)
 *   - Einstellungen (legacy_mode, default_repeat, low_power_mode, keep_wake_lock, show_original_names, device_name, settings/set)
 *   - Schema & Gesamt-Export (schema, export, plans/list)
 *
 * Alle Zahlenwerte (Uhrzeit, Jitter, Wahrscheinlichkeit, Pausen, Delay-Jitter, Repeat) werden
 * exakt und ohne Glättung oder Rundung übernommen.
 */
object MqttRemoteControl {

    private const val MAX_PAYLOAD_CHARS = 256_000
    private val TIME_REGEX = Regex("""^(\d{1,2}):(\d{2})$""")

    fun activePlanLabel(routines: List<RoutineEntity>): String {
        val enabledProfiles = routines.filter { it.enabled }.map { it.profileName }.distinct()
        return when {
            enabledProfiles.isEmpty() -> "NONE"
            enabledProfiles.size == 1 -> enabledProfiles.first()
            else -> "MIXED"
        }
    }

    fun assignUniquePlanSlugs(planNames: List<String>): Map<String, String> {
        val counts = mutableMapOf<String, Int>()
        val result = linkedMapOf<String, String>()
        for (name in planNames.distinct().sortedBy { it.lowercase() }) {
            val base = FlipperIrParser.toSlug(name).ifBlank { "plan" }
            val seen = counts[base] ?: 0
            counts[base] = seen + 1
            result[name] = if (seen == 0) base else "${base}_${seen + 1}"
        }
        return result
    }

    fun resolvePlanName(query: String, existingPlans: List<String>): String? {
        val clean = query.trim()
        if (clean.isEmpty()) return null
        val slugMap = assignUniquePlanSlugs(existingPlans)
        val qSlug = FlipperIrParser.toSlug(clean)
        return existingPlans.firstOrNull { it == clean }
            ?: existingPlans.firstOrNull { it.equals(clean, ignoreCase = true) }
            ?: slugMap.entries.firstOrNull { it.value == clean || it.value == qSlug }?.key
    }

    fun buildPlansSummaryJson(
        baseTopic: String,
        routinesWithSteps: List<RoutineWithSteps>,
    ): JSONObject {
        val grouped = routinesWithSteps.groupBy { it.routine.profileName }
        val slugs = assignUniquePlanSlugs(grouped.keys.toList())
        val active = activePlanLabel(routinesWithSteps.map { it.routine })
        val arr = JSONArray()
        for ((name, items) in grouped.entries.sortedBy { it.key.lowercase() }) {
            val slug = slugs[name] ?: FlipperIrParser.toSlug(name)
            val enabledCount = items.count { it.routine.enabled }
            val state = when {
                enabledCount == 0 -> "OFF"
                enabledCount == items.size -> "ON"
                else -> "PARTIAL"
            }
            val ids = JSONArray()
            items.forEach { ids.put(it.routine.id) }
            arr.put(
                JSONObject()
                    .put("name", name)
                    .put("slug", slug)
                    .put("count", items.size)
                    .put("enabled_count", enabledCount)
                    .put("state", state)
                    .put("routine_ids", ids)
                    .put("topic_prefix", "$baseTopic/plan/$slug")
                    .put("state_export_topic", "$baseTopic/state/plans/$slug"),
            )
        }
        return JSONObject()
            .put("active_plan", active)
            .put("plans_count", grouped.size)
            .put("plans", arr)
    }

    fun buildSchemaJson(baseTopic: String): JSONObject {
        return JSONObject()
            .put("version", "1.0")
            .put("base_topic", baseTopic)
            .put("broadcast_topic", HaMqttBridge.BROADCAST_TOPIC)
            .put(
                "state_topics",
                JSONObject()
                    .put("catalog", "$baseTopic/state/catalog")
                    .put("plans", "$baseTopic/state/plans")
                    .put("active_plan", "$baseTopic/state/active_plan")
                    .put("plan_json", "$baseTopic/state/plans/<planSlug>")
                    .put("plan_enabled", "$baseTopic/state/plans/<planSlug>/enabled")
                    .put("routine_json", "$baseTopic/state/routines/<id>")
                    .put("export", "$baseTopic/state/export")
                    .put("simulation", "$baseTopic/state/simulation")
                    .put("last_result", "$baseTopic/state/last_result")
                    .put("schema", "$baseTopic/state/schema"),
            )
            .put(
                "plan_commands",
                JSONArray()
                    .put("$baseTopic/plans/list")
                    .put("$baseTopic/plans/create  {\"name\":\"Urlaub\",\"enabled\":true,\"routines\":[...]}")
                    .put("$baseTopic/plans/import  {\"profile\":\"X-Mas\",\"replace_plan\":true,\"pause_others\":false,\"routines\":[...]}")
                    .put("$baseTopic/plans/load_preset  {\"preset\":\"X-Mas\",\"replace\":true,\"pause_others\":false}")
                    .put("$baseTopic/plans/activate_only  \"X-Mas\" | \"NONE\"")
                    .put("$baseTopic/plans/enable  {\"plan\":\"X-Mas\",\"enabled\":true}")
                    .put("$baseTopic/plans/edit  {\"plan\":\"X-Mas\",\"new_name\":\"...\",\"time_shift_minutes\":-15,\"jitter_delta_minutes\":5,\"chance_delta_percent\":-10}")
                    .put("$baseTopic/plans/rename  {\"plan\":\"X-Mas\",\"new_name\":\"Winter\"}")
                    .put("$baseTopic/plans/clone  {\"source\":\"X-Mas\",\"target\":\"X-Mas Kopie\",\"enabled\":false}")
                    .put("$baseTopic/plans/delete  {\"plan\":\"X-Mas\"}")
                    .put("$baseTopic/plans/export  \"\" | \"X-Mas\"")
                    .put("$baseTopic/plans/simulate  {\"plan\":\"X-Mas\",\"day\":\"Fr\",\"seed\":42}")
                    .put("$baseTopic/plan/<slug>/{enable|activate_only|edit|rename|clone|delete|export|simulate|replace|add_routine}"),
            )
            .put(
                "routine_commands",
                JSONArray()
                    .put("$baseTopic/routines/create  {Routine-JSON inkl. profile, days, jitter_minutes, execution_chance, steps}")
                    .put("$baseTopic/routines/update  {\"id\":1, ...PATCH-Felder...}")
                    .put("$baseTopic/routines/clone  {\"id\":1,\"name\":\"...\",\"profile\":\"...\",\"enabled\":false}")
                    .put("$baseTopic/routines/delete  {\"id\":1} | \"Name\"")
                    .put("$baseTopic/routines/export")
                    .put("$baseTopic/rt/<id>/{run|enable|set|update|edit|time|hour|minute|days|jitter|chance|interval|name|profile|clone|delete|export|test}")
                    .put("$baseTopic/rt/<id>/steps/{set|add}")
                    .put("$baseTopic/rt/<id>/steps/<index>/{set|delete}"),
            )
            .put(
                "device_commands",
                JSONArray()
                    .put("$baseTopic/<remoteSlug>/<buttonSlug>")
                    .put("$baseTopic/send  {\"remote\":\"...\",\"button\":\"...\",\"repeat\":1}")
                    .put("$baseTopic/remote/<remoteSlug>/rename  \"Neuer Name\"")
                    .put("$baseTopic/remote/<remoteSlug>/delete  {\"confirm\":true}")
                    .put("$baseTopic/remotes/import_ir  {\"name\":\"TV\",\"file_name\":\"tv.ir\",\"content\":\"...\"}")
                    .put("$baseTopic/button/rename  {\"signal_id\":1,\"name\":\"Neu\"}")
                    .put("$baseTopic/button/update  {\"signal_id\":1,\"name\":\"Neu\",\"repeat\":2,\"accent_tag\":\"blue\"}")
                    .put("$baseTopic/button/delete  {\"signal_id\":1,\"confirm\":true}")
                    .put("$baseTopic/settings/{legacy_mode|default_repeat|low_power_mode|keep_wake_lock|show_original_names|device_name|set}")
                    .put("$baseTopic/export")
                    .put("$baseTopic/schema")
                    .put("$baseTopic/sync"),
            )
    }

    suspend fun handleManagementCommand(
        rel: String,
        payload: String,
        baseTopic: String,
        repository: IrRepository,
    ): MqttCommandOutcome {
        if (payload.length > MAX_PAYLOAD_CHARS) {
            return MqttCommandOutcome(
                handled = true,
                ok = false,
                action = rel,
                message = "Payload zu groß (${payload.length} Zeichen, max. $MAX_PAYLOAD_CHARS).",
            )
        }
        val reqId = extractRequestId(payload)
        return try {
            dispatch(rel, payload, baseTopic, repository, reqId)
        } catch (e: Exception) {
            MqttCommandOutcome(
                handled = true,
                ok = false,
                action = rel,
                message = "Fehler bei '$rel': ${e.message ?: "ungültige Nutzlast"}",
                requestId = reqId,
            )
        }
    }

    private suspend fun dispatch(
        rel: String,
        payload: String,
        baseTopic: String,
        repo: IrRepository,
        reqId: String?,
    ): MqttCommandOutcome {
        val trimmed = payload.trim()

        // ---- Globales Schema & Export ----
        if (rel == "schema") {
            val schema = buildSchemaJson(baseTopic)
            return okOutcome(
                action = "schema",
                message = "MQTT-Schema veröffentlicht.",
                reqId = reqId,
                publishes = listOf(MqttPublishMessage("state/schema", schema.toString(), retain = true)),
                data = schema,
            )
        }

        if (rel == "export" || rel == "routines/export") {
            val all = repo.getAllRoutinesWithSteps()
            val remotes = repo.getAllRemotes()
            val signals = repo.getAllSignals()
            val exported = RoutineJsonCodec.exportRoutinesJson(all, remotes, signals)
            return okOutcome(
                action = "export",
                message = "Backup mit ${all.size} Routinen exportiert.",
                reqId = reqId,
                publishes = listOf(MqttPublishMessage("state/export", exported, retain = false)),
            )
        }

        // ---- Plans-Kollektion ----
        when (rel) {
            "plans/list" -> {
                val all = repo.getAllRoutinesWithSteps()
                val summary = buildPlansSummaryJson(baseTopic, all)
                return okOutcome(
                    action = "plans/list",
                    message = "${summary.optInt("plans_count")} Pläne veröffentlicht.",
                    reqId = reqId,
                    publishes = listOf(MqttPublishMessage("state/plans", summary.toString(), retain = true)),
                    data = summary,
                )
            }
            "plans/create" -> return handlePlanCreate(trimmed, repo, reqId)
            "plans/import" -> return handlePlanImport(trimmed, planOverride = null, forceReplace = false, repo = repo, reqId = reqId)
            "plans/load_preset" -> return handleLoadPreset(trimmed, repo, reqId)
            "plans/activate_only" -> return handlePlanActivateOnly(trimmed, repo, reqId)
            "plans/enable" -> {
                val json = JSONObject(trimmed.ifBlank { "{}" })
                val planQuery = json.optString("plan", json.optString("profile", "")).trim()
                val existingPlans = repo.getAllRoutines().map { it.profileName }.distinct()
                val resolved = resolvePlanName(planQuery, existingPlans)
                    ?: return errOutcome("plans/enable", "Plan \"$planQuery\" nicht gefunden.", reqId)
                val targetEnabled = parseToggleBool(json.optString("enabled", "toggle"), currentState = repo.getAllRoutines().filter { it.profileName == resolved }.all { it.enabled })
                repo.setProfileEnabled(resolved, targetEnabled)
                return okOutcome(
                    action = "plans/enable",
                    message = "Plan \"$resolved\" ${if (targetEnabled) "aktiviert" else "pausiert"}.",
                    reqId = reqId,
                    needsStateSync = true,
                    needsReschedule = true,
                )
            }
            "plans/edit", "plans/update" -> {
                val json = JSONObject(trimmed.ifBlank { "{}" })
                val planQuery = json.optString("plan", json.optString("profile", "")).trim()
                return handlePlanEdit(planQuery, json, repo, reqId)
            }
            "plans/rename" -> {
                val json = JSONObject(trimmed.ifBlank { "{}" })
                val planQuery = json.optString("plan", json.optString("old_name", json.optString("profile", ""))).trim()
                val newName = json.optString("new_name", json.optString("name", "")).trim()
                if (newName.isEmpty()) return errOutcome("plans/rename", "'new_name' erforderlich.", reqId)
                return handlePlanEdit(planQuery, JSONObject().put("new_name", newName), repo, reqId)
            }
            "plans/clone" -> {
                val json = JSONObject(trimmed.ifBlank { "{}" })
                val sourceQuery = json.optString("source", json.optString("plan", json.optString("profile", ""))).trim()
                val targetName = json.optString("target", json.optString("new_name", "")).trim()
                val enable = json.optBoolean("enabled", false)
                return handlePlanClone(sourceQuery, targetName, enable, repo, reqId)
            }
            "plans/delete" -> {
                val planQuery = if (trimmed.startsWith("{")) {
                    val j = JSONObject(trimmed)
                    j.optString("plan", j.optString("profile", j.optString("name", ""))).trim()
                } else {
                    trimmed
                }
                return handlePlanDelete(planQuery, repo, reqId)
            }
            "plans/export" -> {
                val query = if (trimmed.startsWith("{")) {
                    val j = JSONObject(trimmed)
                    j.optString("plan", j.optString("profile", "")).trim()
                } else {
                    trimmed
                }
                return handlePlanExport(query, repo, reqId)
            }
            "plans/simulate" -> {
                val json = if (trimmed.startsWith("{")) JSONObject(trimmed) else JSONObject()
                val query = json.optString("plan", json.optString("profile", "")).trim()
                return handlePlanSimulate(query, json, repo, reqId)
            }
        }

        // ---- Kurzformen pro Plan-Slug: plan/<slug>/<action> ----
        val planParts = if (rel.startsWith("plan/")) rel.split("/") else emptyList()
        if (planParts.size == 3) {
            val slug = planParts[1]
            val action = planParts[2]
            val existingPlans = repo.getAllRoutines().map { it.profileName }.distinct()
            val resolved = resolvePlanName(slug, existingPlans)
            return when (action) {
                "replace" -> handlePlanImport(trimmed, planOverride = resolved ?: slug, forceReplace = true, repo = repo, reqId = reqId)
                "add_routine" -> {
                    if (resolved == null) return errOutcome("plan/add_routine", "Plan \"$slug\" nicht gefunden.", reqId)
                    handleRoutineCreate(trimmed, profileOverride = resolved, repo = repo, reqId = reqId)
                }
                "enable" -> {
                    if (resolved == null) return errOutcome("plan/enable", "Plan \"$slug\" nicht gefunden.", reqId)
                    val curAllOn = repo.getAllRoutines().filter { it.profileName == resolved }.all { it.enabled }
                    val target = parseToggleBool(trimmed, curAllOn)
                    repo.setProfileEnabled(resolved, target)
                    okOutcome(
                        action = "plan/enable",
                        message = "Plan \"$resolved\" ${if (target) "aktiviert" else "pausiert"}.",
                        reqId = reqId,
                        needsStateSync = true,
                        needsReschedule = true,
                    )
                }
                "activate_only" -> handlePlanActivateOnly(resolved ?: slug, repo, reqId)
                "edit", "update" -> handlePlanEdit(resolved ?: slug, JSONObject(trimmed.ifBlank { "{}" }), repo, reqId)
                "rename" -> {
                    val newName = if (trimmed.startsWith("{")) {
                        val j = JSONObject(trimmed)
                        j.optString("new_name", j.optString("name", "")).trim()
                    } else trimmed
                    if (newName.isEmpty()) errOutcome("plan/rename", "Neuer Name leer.", reqId)
                    else handlePlanEdit(resolved ?: slug, JSONObject().put("new_name", newName), repo, reqId)
                }
                "clone" -> {
                    val (target, enable) = if (trimmed.startsWith("{")) {
                        val j = JSONObject(trimmed)
                        j.optString("target", j.optString("new_name", "")).trim() to j.optBoolean("enabled", false)
                    } else trimmed to false
                    handlePlanClone(resolved ?: slug, target, enable, repo, reqId)
                }
                "delete" -> handlePlanDelete(resolved ?: slug, repo, reqId)
                "export" -> handlePlanExport(resolved ?: slug, repo, reqId)
                "simulate" -> handlePlanSimulate(resolved ?: slug, if (trimmed.startsWith("{")) JSONObject(trimmed) else JSONObject(), repo, reqId)
                else -> MqttCommandOutcome(handled = false)
            }
        }

        // ---- Routinen-Kollektion ----
        when (rel) {
            "routines/create" -> return handleRoutineCreate(trimmed, profileOverride = null, repo = repo, reqId = reqId)
            "routines/update", "routines/edit" -> {
                val json = JSONObject(trimmed.ifBlank { "{}" })
                val target = resolveRoutine(json, repo)
                    ?: return errOutcome(rel, "Routine nicht gefunden (id oder name angeben).", reqId)
                return handleRoutinePatch(target.id, json, repo, reqId)
            }
            "routines/clone" -> {
                val json = JSONObject(trimmed.ifBlank { "{}" })
                val target = resolveRoutine(json, repo)
                    ?: return errOutcome(rel, "Routine zum Klonen nicht gefunden.", reqId)
                return handleRoutineClone(target.id, json, repo, reqId)
            }
            "routines/delete" -> {
                val id = if (trimmed.startsWith("{")) {
                    val j = JSONObject(trimmed)
                    resolveRoutine(j, repo)?.id ?: -1L
                } else {
                    trimmed.toLongOrNull() ?: repo.getAllRoutines()
                        .firstOrNull { it.name.equals(trimmed, ignoreCase = true) }?.id ?: -1L
                }
                return if (id > 0L && repo.getRoutineById(id) != null) {
                    repo.deleteRoutine(id)
                    okOutcome(
                        action = "routines/delete",
                        message = "Routine #$id gelöscht.",
                        reqId = reqId,
                        needsDiscoverySync = true,
                        needsReschedule = true,
                    )
                } else {
                    errOutcome("routines/delete", "Routine zum Löschen nicht gefunden.", reqId)
                }
            }
        }

        // ---- Einzelne Routine: rt/<id>/<action> & rt/<id>/steps/... ----
        val rtParts = if (rel.startsWith("rt/")) rel.split("/") else emptyList()
        val rtId = rtParts.getOrNull(1)?.toLongOrNull()
        if (rtId != null && rtParts.size >= 3) {
            val action = rtParts[2]
            if (rtParts.size == 3) {
                return when (action) {
                    "enable" -> {
                        val existing = repo.getRoutineById(rtId)
                            ?: return errOutcome("rt/enable", "Routine #$rtId nicht gefunden.", reqId)
                        val enabled = parseToggleBool(trimmed, existing.enabled)
                        repo.setRoutineEnabled(rtId, enabled)
                        okOutcome(
                            action = "rt/enable",
                            message = "Routine \"${existing.name}\" ${if (enabled) "aktiviert" else "pausiert"}.",
                            reqId = reqId,
                            needsStateSync = true,
                            needsReschedule = true,
                            publishes = listOf(MqttPublishMessage("rt/$rtId/state", if (enabled) "ON" else "OFF", retain = true)),
                        )
                    }
                    "set", "update", "edit" -> handleRoutinePatch(rtId, JSONObject(trimmed.ifBlank { "{}" }), repo, reqId)
                    "time" -> {
                        val patch = if (trimmed.startsWith("{")) JSONObject(trimmed) else JSONObject().put("time", trimmed)
                        handleRoutinePatch(rtId, patch, repo, reqId)
                    }
                    "hour" -> {
                        val h = trimmed.toDoubleOrNull()?.toInt() ?: return errOutcome("rt/hour", "Zahl 0..23 erwartet.", reqId)
                        handleRoutinePatch(rtId, JSONObject().put("hour", h), repo, reqId)
                    }
                    "minute" -> {
                        val m = trimmed.toDoubleOrNull()?.toInt() ?: return errOutcome("rt/minute", "Zahl 0..59 erwartet.", reqId)
                        handleRoutinePatch(rtId, JSONObject().put("minute", m), repo, reqId)
                    }
                    "jitter" -> {
                        val j = trimmed.toDoubleOrNull()?.toInt() ?: return errOutcome("rt/jitter", "Zahl 0..60 erwartet.", reqId)
                        handleRoutinePatch(rtId, JSONObject().put("jitter_minutes", j), repo, reqId)
                    }
                    "chance" -> {
                        val c = trimmed.toDoubleOrNull()?.toInt() ?: return errOutcome("rt/chance", "Zahl 10..100 erwartet.", reqId)
                        handleRoutinePatch(rtId, JSONObject().put("execution_chance", c), repo, reqId)
                    }
                    "interval" -> {
                        val iv = trimmed.toDoubleOrNull()?.toInt() ?: return errOutcome("rt/interval", "Zahl >= 0 erwartet.", reqId)
                        handleRoutinePatch(rtId, JSONObject().put("interval_minutes", iv), repo, reqId)
                    }
                    "name" -> {
                        if (trimmed.isEmpty()) errOutcome("rt/name", "Name darf nicht leer sein.", reqId)
                        else handleRoutinePatch(rtId, JSONObject().put("name", trimmed), repo, reqId)
                    }
                    "profile" -> {
                        if (trimmed.isEmpty()) errOutcome("rt/profile", "Plan-Name darf nicht leer sein.", reqId)
                        else handleRoutinePatch(rtId, JSONObject().put("profile", trimmed), repo, reqId)
                    }
                    "days" -> {
                        val patch = when {
                            trimmed.startsWith("[") -> JSONObject().put("days", JSONArray(trimmed))
                            trimmed.startsWith("{") -> JSONObject(trimmed)
                            trimmed.toIntOrNull() != null -> JSONObject().put("days_mask", trimmed.toInt())
                            trimmed.contains(",") -> JSONObject().put("days", JSONArray(trimmed.split(",").map { it.trim() }))
                            else -> JSONObject().put("days", trimmed)
                        }
                        handleRoutinePatch(rtId, patch, repo, reqId)
                    }
                    "clone" -> handleRoutineClone(rtId, if (trimmed.startsWith("{")) JSONObject(trimmed) else JSONObject(), repo, reqId)
                    "delete" -> {
                        val existing = repo.getRoutineById(rtId)
                            ?: return errOutcome("rt/delete", "Routine #$rtId nicht gefunden.", reqId)
                        repo.deleteRoutine(rtId)
                        okOutcome(
                            action = "rt/delete",
                            message = "Routine \"${existing.name}\" (#$rtId) gelöscht.",
                            reqId = reqId,
                            needsDiscoverySync = true,
                            needsReschedule = true,
                        )
                    }
                    "export" -> {
                        val full = repo.getRoutineWithSteps(rtId)
                            ?: return errOutcome("rt/export", "Routine #$rtId nicht gefunden.", reqId)
                        val json = RoutineJsonCodec.serializeRoutineObject(full, repo.getAllRemotes(), repo.getAllSignals(), includeId = true)
                        okOutcome(
                            action = "rt/export",
                            message = "Routine \"${full.routine.name}\" exportiert.",
                            reqId = reqId,
                            publishes = listOf(
                                MqttPublishMessage("state/routines/$rtId", json.toString(), retain = true),
                                MqttPublishMessage("state/export", json.toString(2), retain = false),
                            ),
                            data = json,
                        )
                    }
                    else -> MqttCommandOutcome(handled = false)
                }
            }
            if (rtParts[2] == "steps") {
                if (rtParts.size == 4 && rtParts[3] == "set") {
                    val arr = JSONArray(trimmed)
                    return handleRoutinePatch(rtId, JSONObject().put("steps", arr), repo, reqId)
                }
                if (rtParts.size == 4 && rtParts[3] == "add") {
                    return handleStepAdd(rtId, JSONObject(trimmed.ifBlank { "{}" }), repo, reqId)
                }
                if (rtParts.size == 5) {
                    val stepIdx = rtParts[3].toIntOrNull()
                        ?: return errOutcome("rt/steps", "Ungültiger Schritt-Index '${rtParts[3]}'.", reqId)
                    return when (rtParts[4]) {
                        "set", "update", "edit" -> handleStepPatch(rtId, stepIdx, JSONObject(trimmed.ifBlank { "{}" }), repo, reqId)
                        "delete" -> handleStepDelete(rtId, stepIdx, repo, reqId)
                        else -> MqttCommandOutcome(handled = false)
                    }
                }
            }
        }

        // ---- Fernbedienungen & Tasten ----
        if (rel == "remotes/import_ir") {
            val json = JSONObject(trimmed.ifBlank { "{}" })
            val name = json.optString("name", "").trim()
            val fileName = json.optString("file_name", "${FlipperIrParser.toSlug(name.ifBlank { "remote" })}.ir").trim()
            val content = json.optString("content", "")
            if (content.isBlank()) return errOutcome("remotes/import_ir", "Feld 'content' (.ir-Inhalt) fehlt.", reqId)
            val res = repo.importIrContent(name, fileName, content)
            return if (res.isSuccess) {
                val out = res.getOrThrow()
                okOutcome(
                    action = "remotes/import_ir",
                    message = "Remote \"$name\" (#${out.remoteId}) mit ${out.importedCount} Tasten importiert.",
                    reqId = reqId,
                    needsDiscoverySync = true,
                    data = JSONObject()
                        .put("remote_id", out.remoteId)
                        .put("imported_count", out.importedCount)
                        .put("skipped_count", out.skippedCount),
                )
            } else {
                errOutcome("remotes/import_ir", res.exceptionOrNull()?.message ?: "IR-Import fehlgeschlagen.", reqId)
            }
        }

        val remoteParts = if (rel.startsWith("remote/")) rel.split("/") else emptyList()
        if (remoteParts.size == 3) {
            val rQuery = remoteParts[1]
            val action = remoteParts[2]
            val remote = findRemote(rQuery, repo.getAllRemotes())
                ?: return errOutcome("remote/$action", "Fernbedienung \"$rQuery\" nicht gefunden.", reqId)
            return when (action) {
                "rename" -> {
                    val newName = if (trimmed.startsWith("{")) JSONObject(trimmed).optString("name", "").trim() else trimmed
                    if (newName.isEmpty()) errOutcome("remote/rename", "Neuer Name darf nicht leer sein.", reqId)
                    else {
                        repo.renameRemote(remote.id, newName)
                        okOutcome("remote/rename", "Remote \"${remote.name}\" umbenannt in \"$newName\".", reqId, needsDiscoverySync = true)
                    }
                }
                "delete" -> {
                    val confirmed = trimmed.startsWith("{") && JSONObject(trimmed).optBoolean("confirm", false)
                    if (!confirmed) {
                        errOutcome("remote/delete", "Sicherheitsabfrage: {\"confirm\":true} senden.", reqId)
                    } else {
                        repo.deleteRemote(remote.id)
                        okOutcome("remote/delete", "Remote \"${remote.name}\" gelöscht.", reqId, needsDiscoverySync = true, needsReschedule = true)
                    }
                }
                else -> MqttCommandOutcome(handled = false)
            }
        }

        if (rel == "button/rename" || rel == "button/update") {
            val json = JSONObject(trimmed.ifBlank { "{}" })
            val sig = resolveSignalFromJson(json, repo)
                ?: return errOutcome(rel, "Taste nicht gefunden (signal_id oder remote+button angeben).", reqId)
            val newName = if (json.has("name")) json.optString("name", "").trim().ifEmpty { sig.displayName } else sig.displayName
            val newRepeat = if (json.has("repeat")) json.optInt("repeat", sig.repeatCount).coerceIn(1, 10) else sig.repeatCount
            val newTag = if (json.has("accent_tag")) json.optString("accent_tag", sig.accentTag).trim().ifEmpty { sig.accentTag } else sig.accentTag
            repo.updateSignal(sig.copy(displayName = newName, repeatCount = newRepeat, accentTag = newTag))
            return okOutcome(
                action = rel,
                message = "Taste #${sig.id} aktualisiert (\"$newName\", ${newRepeat}×).",
                reqId = reqId,
                needsDiscoverySync = true,
            )
        }

        if (rel == "button/delete") {
            val json = JSONObject(trimmed.ifBlank { "{}" })
            if (!json.optBoolean("confirm", false)) {
                return errOutcome("button/delete", "Sicherheitsabfrage: {\"signal_id\":...,\"confirm\":true} senden.", reqId)
            }
            val sig = resolveSignalFromJson(json, repo)
                ?: return errOutcome("button/delete", "Taste nicht gefunden.", reqId)
            repo.deleteSignal(sig.id)
            return okOutcome("button/delete", "Taste \"${sig.displayName}\" gelöscht.", reqId, needsDiscoverySync = true, needsReschedule = true)
        }

        // ---- Einstellungen ----
        when (rel) {
            "settings/legacy_mode" -> {
                val en = parseToggleBool(trimmed, repo.settings.current.legacySamsungMode)
                repo.settings.update { it.copy(legacySamsungMode = en) }
                return okOutcome(rel, "Legacy-IR-Modus: ${if (en) "AN" else "AUS"}", reqId, needsStateSync = true)
            }
            "settings/default_repeat" -> {
                val count = trimmed.toDoubleOrNull()?.toInt()?.coerceIn(1, 5)
                    ?: return errOutcome(rel, "Zahl 1..5 erwartet.", reqId)
                repo.settings.update { it.copy(defaultRepeat = count) }
                return okOutcome(rel, "Standard-Wiederholungen: ${count}×", reqId, needsStateSync = true)
            }
            "settings/low_power_mode" -> {
                val en = parseToggleBool(trimmed, repo.settings.current.lowPowerMode)
                repo.settings.update { it.copy(lowPowerMode = en) }
                return okOutcome(rel, "S5-mini-Sparmodus: ${if (en) "AN" else "AUS"}", reqId, needsStateSync = true)
            }
            "settings/keep_wake_lock" -> {
                val en = parseToggleBool(trimmed, repo.settings.current.keepWakeLock)
                repo.settings.update { it.copy(keepWakeLock = en) }
                return okOutcome(rel, "WakeLock: ${if (en) "AN" else "AUS"}", reqId, needsStateSync = true)
            }
            "settings/show_original_names" -> {
                val en = parseToggleBool(trimmed, repo.settings.current.showOriginalNames)
                repo.settings.update { it.copy(showOriginalNames = en) }
                return okOutcome(rel, "Originalnamen: ${if (en) "AN" else "AUS"}", reqId, needsStateSync = true)
            }
            "settings/device_name" -> {
                if (trimmed.isEmpty()) return errOutcome(rel, "Gerätename darf nicht leer sein.", reqId)
                repo.settings.update { it.copy(haDeviceName = trimmed.take(64)) }
                return okOutcome(rel, "Gerätename geändert zu \"$trimmed\".", reqId, needsDiscoverySync = true)
            }
            "settings/set" -> {
                val json = JSONObject(trimmed.ifBlank { "{}" })
                var nameChanged = false
                repo.settings.update { cur ->
                    if (json.has("device_name")) {
                        val n = json.optString("device_name", "").trim()
                        if (n.isNotEmpty() && n != cur.haDeviceName) nameChanged = true
                    }
                    cur.copy(
                        legacySamsungMode = if (json.has("legacy_mode")) json.optBoolean("legacy_mode", cur.legacySamsungMode) else cur.legacySamsungMode,
                        defaultRepeat = if (json.has("default_repeat")) json.optInt("default_repeat", cur.defaultRepeat).coerceIn(1, 5) else cur.defaultRepeat,
                        lowPowerMode = if (json.has("low_power_mode")) json.optBoolean("low_power_mode", cur.lowPowerMode) else cur.lowPowerMode,
                        keepWakeLock = if (json.has("keep_wake_lock")) json.optBoolean("keep_wake_lock", cur.keepWakeLock) else cur.keepWakeLock,
                        showOriginalNames = if (json.has("show_original_names")) json.optBoolean("show_original_names", cur.showOriginalNames) else cur.showOriginalNames,
                        autoHealNetwork = if (json.has("auto_heal_network")) json.optBoolean("auto_heal_network", cur.autoHealNetwork) else cur.autoHealNetwork,
                        useRootForNetworkHeal = if (json.has("use_root_network_heal")) json.optBoolean("use_root_network_heal", cur.useRootForNetworkHeal) else cur.useRootForNetworkHeal,
                        haDeviceName = if (json.has("device_name")) json.optString("device_name", cur.haDeviceName).trim().ifEmpty { cur.haDeviceName }.take(64) else cur.haDeviceName,
                    )
                }
                return okOutcome(
                    action = rel,
                    message = "Einstellungen aktualisiert.",
                    reqId = reqId,
                    needsDiscoverySync = nameChanged,
                    needsStateSync = true,
                )
            }
        }

        return MqttCommandOutcome(handled = false)
    }

    private suspend fun handlePlanCreate(payload: String, repo: IrRepository, reqId: String?): MqttCommandOutcome {
        val json = JSONObject(payload.ifBlank { "{}" })
        val name = json.optString("name", json.optString("profile", "")).trim()
        if (name.isEmpty()) return errOutcome("plans/create", "Plan-Name ('name') erforderlich.", reqId)
        val enabled = json.optBoolean("enabled", true)
        val pauseOthers = json.optBoolean("pause_others", false)
        if (json.has("routines") && json.optJSONArray("routines")?.length() ?: 0 > 0) {
            return handlePlanImport(
                payload = json.toString(),
                planOverride = name,
                forceReplace = json.optBoolean("replace_plan", false),
                repo = repo,
                reqId = reqId,
            )
        }
        val remotes = repo.getAllRemotes()
        val signals = repo.getAllSignals()
        val defaultSig = signals.firstOrNull { it.displayName.equals("An", ignoreCase = true) } ?: signals.firstOrNull()
            ?: return errOutcome("plans/create", "Keine IR-Tasten vorhanden – erst .ir importieren.", reqId)
        if (pauseOthers) {
            repo.getAllRoutines().forEach { repo.setRoutineEnabled(it.id, false) }
        }
        val routine = RoutineEntity(
            name = json.optString("first_routine_name", "Start-Slot").trim().ifEmpty { "Start-Slot" },
            profileName = name,
            enabled = enabled,
            hour = json.optInt("hour", 19).coerceIn(0, 23),
            minute = json.optInt("minute", 0).coerceIn(0, 59),
            daysOfWeekMask = RoutineJsonCodec.parseDaysMask(json),
            jitterMinutes = json.optInt("jitter_minutes", 15).coerceIn(0, 60),
            executionChancePercent = json.optInt("execution_chance", 100).coerceIn(10, 100),
        )
        val newId = repo.saveRoutine(routine, listOf(RoutineStepEntity(routineId = 0L, signalId = defaultSig.id, delayAfterMs = 0, repeatCount = 1, stepOrder = 0)))
        return okOutcome(
            action = "plans/create",
            message = "Plan \"$name\" angelegt (Basis-Slot #$newId).",
            reqId = reqId,
            needsDiscoverySync = true,
            needsReschedule = true,
            data = JSONObject().put("profile", name).put("routine_id", newId).put("remotes_count", remotes.size),
        )
    }

    private suspend fun handlePlanImport(
        payload: String,
        planOverride: String?,
        forceReplace: Boolean,
        repo: IrRepository,
        reqId: String?,
    ): MqttCommandOutcome {
        val remotes = repo.getAllRemotes()
        val signals = repo.getAllSignals()
        val rootObj = if (payload.startsWith("{")) JSONObject(payload) else null
        val replacePlan = forceReplace || (rootObj?.optBoolean("replace_plan", false) == true)
        val pauseOthers = rootObj?.optBoolean("pause_others", false) == true
        val effectiveOverride = planOverride ?: rootObj?.optString("profile_override", "")?.trim()?.takeIf { it.isNotEmpty() }

        val parsed = RoutineJsonCodec.parse(payload, remotes, signals, profileOverride = effectiveOverride)
        if (parsed.drafts.isEmpty()) {
            val err = parsed.errors.joinToString("; ").ifBlank { "Keine gültigen Routinen gefunden." }
            return errOutcome("plans/import", err, reqId)
        }
        val targetProfile = effectiveOverride ?: parsed.drafts.first().routine.profileName
        val createdIds = if (replacePlan) {
            repo.replaceProfileRoutines(
                profileName = targetProfile,
                drafts = parsed.drafts.map { it.routine to it.steps },
                pauseOthers = pauseOthers,
            ).map { it.id }
        } else {
            if (pauseOthers) {
                repo.getAllRoutines().filter { it.profileName != targetProfile }.forEach {
                    repo.setRoutineEnabled(it.id, false)
                }
            }
            parsed.drafts.map { d -> repo.saveRoutine(d.routine, d.steps) }
        }

        val warnSuffix = if (parsed.warnings.isNotEmpty()) " (${parsed.warnings.size} Warnungen)" else ""
        val verb = if (replacePlan) "ersetzt" else "importiert"
        return okOutcome(
            action = if (replacePlan) "plan/replace" else "plans/import",
            message = "Plan \"$targetProfile\" mit ${createdIds.size} Routinen $verb$warnSuffix.",
            reqId = reqId,
            needsDiscoverySync = true,
            needsReschedule = true,
            data = JSONObject()
                .put("profile", targetProfile)
                .put("count", createdIds.size)
                .put("routine_ids", JSONArray(createdIds))
                .put("warnings", JSONArray(parsed.warnings)),
        )
    }

    private suspend fun handleLoadPreset(payload: String, repo: IrRepository, reqId: String?): MqttCommandOutcome {
        val json = if (payload.startsWith("{")) JSONObject(payload) else null
        val preset = (json?.optString("preset", "") ?: payload).trim().ifEmpty { XmasPresetPlan.PROFILE_NAME }
        if (!preset.equals("x-mas", ignoreCase = true) && !preset.equals("xmas", ignoreCase = true)) {
            return errOutcome("plans/load_preset", "Unbekanntes Preset \"$preset\" (verfügbar: X-Mas).", reqId)
        }
        val pauseOthers = json?.optBoolean("pause_others", false) == true
        val replace = json?.optBoolean("replace", false) == true
        if (replace) {
            repo.deleteProfile(XmasPresetPlan.PROFILE_NAME)
        }
        val created = repo.importXmasPresetPlan(pauseOthers = pauseOthers)
        return okOutcome(
            action = "plans/load_preset",
            message = "Preset \"${XmasPresetPlan.PROFILE_NAME}\" (${created.size} Routinen, ungeglättet) geladen.",
            reqId = reqId,
            needsDiscoverySync = true,
            needsReschedule = true,
            data = JSONObject().put("profile", XmasPresetPlan.PROFILE_NAME).put("count", created.size),
        )
    }

    private suspend fun handlePlanActivateOnly(query: String, repo: IrRepository, reqId: String?): MqttCommandOutcome {
        val clean = if (query.startsWith("{")) {
            val j = JSONObject(query)
            j.optString("plan", j.optString("profile", "")).trim()
        } else query.trim()
        if (clean.equals("NONE", ignoreCase = true)) {
            repo.getAllRoutines().forEach { repo.setRoutineEnabled(it.id, false) }
            return okOutcome("plans/activate_only", "Alle Pläne pausiert.", reqId, needsStateSync = true, needsReschedule = true)
        }
        val existing = repo.getAllRoutines().map { it.profileName }.distinct()
        val resolved = resolvePlanName(clean, existing)
            ?: return errOutcome("plans/activate_only", "Plan \"$clean\" nicht gefunden.", reqId)
        repo.setOnlyProfileEnabled(resolved)
        return okOutcome(
            action = "plans/activate_only",
            message = "Nur Plan \"$resolved\" aktiv (alle anderen pausiert).",
            reqId = reqId,
            needsStateSync = true,
            needsReschedule = true,
            data = JSONObject().put("active_plan", resolved),
        )
    }

    private suspend fun handlePlanEdit(planQuery: String, json: JSONObject, repo: IrRepository, reqId: String?): MqttCommandOutcome {
        val existing = repo.getAllRoutines().map { it.profileName }.distinct()
        val resolved = resolvePlanName(planQuery, existing)
            ?: return errOutcome("plans/edit", "Plan \"$planQuery\" nicht gefunden.", reqId)
        val newName = json.optString("new_name", resolved).trim().ifEmpty { resolved }
        val timeShift = json.optInt("time_shift_minutes", 0)
        val jitterDelta = json.optInt("jitter_delta_minutes", 0)
        val chanceDelta = json.optInt("chance_delta_percent", 0)
        val updated = repo.updateProfileBatch(
            oldName = resolved,
            newName = newName,
            timeShiftMinutes = timeShift,
            jitterDeltaMinutes = jitterDelta,
            chanceDeltaPercent = chanceDelta,
        )
        return okOutcome(
            action = "plans/edit",
            message = "Plan \"$newName\" aktualisiert (${updated.size} Routinen, ΔZeit=${timeShift}m, ΔJitter=${jitterDelta}m, ΔChance=${chanceDelta}%).",
            reqId = reqId,
            needsDiscoverySync = newName != resolved,
            needsStateSync = true,
            needsReschedule = true,
            data = JSONObject().put("profile", newName).put("updated_count", updated.size),
        )
    }

    private suspend fun handlePlanClone(
        sourceQuery: String,
        targetName: String,
        enableCloned: Boolean,
        repo: IrRepository,
        reqId: String?,
    ): MqttCommandOutcome {
        val existing = repo.getAllRoutines().map { it.profileName }.distinct()
        val resolved = resolvePlanName(sourceQuery, existing)
            ?: return errOutcome("plans/clone", "Quell-Plan \"$sourceQuery\" nicht gefunden.", reqId)
        val finalTarget = targetName.ifBlank { "$resolved (Kopie)" }
        val created = repo.cloneProfile(resolved, finalTarget, enableCloned = enableCloned)
        return okOutcome(
            action = "plans/clone",
            message = "Plan \"$resolved\" → \"$finalTarget\" geklont (${created.size} Routinen, ${if (enableCloned) "aktiv" else "pausiert"}).",
            reqId = reqId,
            needsDiscoverySync = true,
            needsReschedule = enableCloned,
            data = JSONObject().put("source", resolved).put("target", finalTarget).put("count", created.size),
        )
    }

    private suspend fun handlePlanDelete(planQuery: String, repo: IrRepository, reqId: String?): MqttCommandOutcome {
        val existing = repo.getAllRoutines().map { it.profileName }.distinct()
        val resolved = resolvePlanName(planQuery, existing)
            ?: return errOutcome("plans/delete", "Plan \"$planQuery\" nicht gefunden.", reqId)
        val count = repo.getAllRoutines().count { it.profileName == resolved }
        repo.deleteProfile(resolved)
        return okOutcome(
            action = "plans/delete",
            message = "Plan \"$resolved\" ($count Routinen) gelöscht.",
            reqId = reqId,
            needsDiscoverySync = true,
            needsReschedule = true,
        )
    }

    private suspend fun handlePlanExport(query: String, repo: IrRepository, reqId: String?): MqttCommandOutcome {
        val all = repo.getAllRoutinesWithSteps()
        val remotes = repo.getAllRemotes()
        val signals = repo.getAllSignals()
        if (query.isEmpty()) {
            val json = RoutineJsonCodec.exportRoutinesJson(all, remotes, signals)
            return okOutcome(
                action = "plans/export",
                message = "Alle ${all.size} Routinen exportiert.",
                reqId = reqId,
                publishes = listOf(MqttPublishMessage("state/export", json, retain = false)),
            )
        }
        val names = all.map { it.routine.profileName }.distinct()
        val resolved = resolvePlanName(query, names)
            ?: return errOutcome("plans/export", "Plan \"$query\" nicht gefunden.", reqId)
        val items = all.filter { it.routine.profileName == resolved }
        val slug = assignUniquePlanSlugs(names)[resolved] ?: FlipperIrParser.toSlug(resolved)
        val exported = RoutineJsonCodec.exportProfileJson(resolved, items, remotes, signals)
        return okOutcome(
            action = "plans/export",
            message = "Plan \"$resolved\" (${items.size} Routinen) exportiert.",
            reqId = reqId,
            publishes = listOf(
                MqttPublishMessage("state/plans/$slug", exported, retain = true),
                MqttPublishMessage("state/export", exported, retain = false),
            ),
        )
    }

    private suspend fun handlePlanSimulate(query: String, json: JSONObject, repo: IrRepository, reqId: String?): MqttCommandOutcome {
        val all = repo.getAllRoutinesWithSteps()
        val names = all.map { it.routine.profileName }.distinct()
        val resolved = if (query.isNotEmpty()) {
            resolvePlanName(query, names)
                ?: return errOutcome("plans/simulate", "Plan \"$query\" nicht gefunden.", reqId)
        } else null
        val items = if (resolved != null) all.filter { it.routine.profileName == resolved } else all.filter { it.routine.enabled }
        val dayBit = parseDayBit(json.optString("day", "")) ?: currentDayBit()
        val seed = if (json.has("seed")) json.optLong("seed") else null
        val rng = if (seed != null) Random(seed) else Random.Default
        val sim = RoutinePlanSimulator.simulateDay(items, dayBit = dayBit, random = rng)
        val arr = JSONArray()
        for (slot in sim) {
            val stepsArr = JSONArray()
            for (ev in slot.steps) {
                stepsArr.put(
                    JSONObject()
                        .put("time", ev.absoluteTimeLabel)
                        .put("remote", ev.remoteName)
                        .put("button", ev.signalName)
                        .put("repeat", ev.repeatCount)
                        .put("delay_ms", ev.delayAfterMs),
                )
            }
            arr.put(
                JSONObject()
                    .put("routine_id", slot.routineId)
                    .put("name", slot.routineName)
                    .put("enabled", slot.enabled)
                    .put("base_time", RoutinePlanSimulator.formatMinuteOfDay(slot.baseMinuteOfDay))
                    .put("rolled_time", RoutinePlanSimulator.formatMinuteOfDay(slot.rolledMinuteOfDay))
                    .put("delta_minutes", slot.jitterAppliedMinutes)
                    .put("chance_percent", slot.executionChancePercent)
                    .put("rolled_chance", slot.rolledChanceValue)
                    .put("triggered", slot.triggered)
                    .put("total_duration_ms", slot.totalDurationMs)
                    .put("steps", stepsArr),
            )
        }
        val out = JSONObject()
            .put("plan", resolved ?: "ACTIVE")
            .put("day_bit", dayBit)
            .put("triggered_count", sim.count { it.triggered })
            .put("total_slots", sim.size)
            .put("slots", arr)
        return okOutcome(
            action = "plans/simulate",
            message = "Simulation ${resolved ?: "Aktiv"}: ${sim.count { it.triggered }}/${sim.size} Slots lösen aus.",
            reqId = reqId,
            publishes = listOf(MqttPublishMessage("state/simulation", out.toString(), retain = false)),
            data = out,
        )
    }

    private suspend fun handleRoutineCreate(
        payload: String,
        profileOverride: String?,
        repo: IrRepository,
        reqId: String?,
    ): MqttCommandOutcome {
        val parsed = RoutineJsonCodec.parse(payload, repo.getAllRemotes(), repo.getAllSignals(), profileOverride = profileOverride)
        if (parsed.drafts.isEmpty()) {
            val err = parsed.errors.joinToString("; ").ifBlank { "Routine ungültig." }
            return errOutcome("routines/create", err, reqId)
        }
        val ids = parsed.drafts.map { d -> repo.saveRoutine(d.routine, d.steps) }
        val first = parsed.drafts.first().routine
        val msg = if (ids.size == 1) {
            "Routine \"${first.name}\" (#${ids.first()}) im Plan \"${first.profileName}\" angelegt."
        } else {
            "${ids.size} Routinen im Plan \"${first.profileName}\" angelegt."
        }
        return okOutcome(
            action = "routines/create",
            message = msg,
            reqId = reqId,
            needsDiscoverySync = true,
            needsReschedule = true,
            data = JSONObject().put("routine_ids", JSONArray(ids)).put("profile", first.profileName),
        )
    }

    private suspend fun handleRoutinePatch(
        routineId: Long,
        json: JSONObject,
        repo: IrRepository,
        reqId: String?,
    ): MqttCommandOutcome {
        val existing = repo.getRoutineById(routineId)
            ?: return errOutcome("rt/set", "Routine #$routineId nicht gefunden.", reqId)
        val existingSteps = repo.getStepsForRoutine(routineId)

        var hour = existing.hour
        var minute = existing.minute
        if (json.has("time") && !json.isNull("time")) {
            val match = TIME_REGEX.matchEntire(json.optString("time", "").trim())
                ?: return errOutcome("rt/set", "Ungültiges Zeitformat (erwartet HH:mm).", reqId)
            hour = match.groupValues[1].toInt().coerceIn(0, 23)
            minute = match.groupValues[2].toInt().coerceIn(0, 59)
        }
        if (json.has("hour")) hour = json.optInt("hour", hour).coerceIn(0, 23)
        if (json.has("minute")) minute = json.optInt("minute", minute).coerceIn(0, 59)

        val daysMask = if (json.has("days") || json.has("days_mask")) {
            RoutineJsonCodec.parseDaysMask(json)
        } else {
            existing.daysOfWeekMask
        }

        val newProfile = when {
            json.has("profile") -> json.optString("profile", "").trim().ifEmpty { existing.profileName }
            json.has("plan") -> json.optString("plan", "").trim().ifEmpty { existing.profileName }
            else -> existing.profileName
        }

        val newName = if (json.has("name")) json.optString("name", "").trim().ifEmpty { existing.name } else existing.name
        val newEnabled = if (json.has("enabled")) json.optBoolean("enabled", existing.enabled) else existing.enabled
        val newInterval = if (json.has("interval_minutes")) json.optInt("interval_minutes", existing.intervalMinutes).coerceAtLeast(0) else existing.intervalMinutes
        val newJitter = if (json.has("jitter_minutes")) json.optInt("jitter_minutes", existing.jitterMinutes).coerceIn(0, 60) else existing.jitterMinutes
        val newChance = if (json.has("execution_chance")) json.optInt("execution_chance", existing.executionChancePercent).coerceIn(10, 100) else existing.executionChancePercent

        val newSteps = if (json.has("steps")) {
            val arr = json.optJSONArray("steps")
                ?: return errOutcome("rt/set", "Feld 'steps' muss ein JSON-Array sein.", reqId)
            val remotes = repo.getAllRemotes()
            val signals = repo.getAllSignals()
            val built = mutableListOf<RoutineStepEntity>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val sig = RoutineJsonCodec.resolveSignal(obj, remotes, signals)
                    ?: return errOutcome("rt/set", "Schritt ${i + 1}: Signal nicht gefunden.", reqId)
                built += RoutineStepEntity(
                    routineId = routineId,
                    signalId = sig.id,
                    delayAfterMs = RoutineJsonCodec.parseDelayMs(obj).toInt(),
                    delayJitterPercent = obj.optInt("delay_jitter_percent", 0).coerceIn(0, 60),
                    repeatCount = obj.optInt("repeat", 1).coerceIn(1, 10),
                    stepOrder = built.size,
                )
            }
            if (built.isEmpty()) return errOutcome("rt/set", "Mindestens 1 Schritt erforderlich.", reqId)
            built
        } else {
            existingSteps
        }

        val updated = existing.copy(
            name = newName,
            profileName = newProfile,
            enabled = newEnabled,
            hour = hour,
            minute = minute,
            daysOfWeekMask = daysMask,
            intervalMinutes = newInterval,
            jitterMinutes = newJitter,
            executionChancePercent = newChance,
        )
        repo.saveRoutine(updated, newSteps)

        val structuralChange = newName != existing.name || newProfile != existing.profileName
        return okOutcome(
            action = "rt/set",
            message = "Routine \"$newName\" (#$routineId) aktualisiert (%02d:%02d, ±${newJitter}m, ${newChance}%%).".format(hour, minute),
            reqId = reqId,
            needsDiscoverySync = structuralChange,
            needsStateSync = true,
            needsReschedule = true,
        )
    }

    private suspend fun handleRoutineClone(routineId: Long, json: JSONObject, repo: IrRepository, reqId: String?): MqttCommandOutcome {
        val existing = repo.getRoutineById(routineId)
            ?: return errOutcome("rt/clone", "Routine #$routineId nicht gefunden.", reqId)
        val steps = repo.getStepsForRoutine(routineId)
        val newName = json.optString("name", "${existing.name} (Kopie)").trim().ifEmpty { "${existing.name} (Kopie)" }
        val newProfile = json.optString("profile", json.optString("plan", existing.profileName)).trim().ifEmpty { existing.profileName }
        val enabled = json.optBoolean("enabled", false)
        val copy = existing.copy(
            id = 0L,
            name = newName,
            profileName = newProfile,
            enabled = enabled,
            lastTriggeredAt = 0L,
            createdAt = System.currentTimeMillis(),
        )
        val newId = repo.saveRoutine(copy, steps)
        return okOutcome(
            action = "rt/clone",
            message = "Routine \"${existing.name}\" → \"$newName\" (#$newId) geklont.",
            reqId = reqId,
            needsDiscoverySync = true,
            needsReschedule = enabled,
            data = JSONObject().put("new_id", newId).put("profile", newProfile),
        )
    }

    private suspend fun handleStepAdd(routineId: Long, json: JSONObject, repo: IrRepository, reqId: String?): MqttCommandOutcome {
        val existing = repo.getRoutineById(routineId)
            ?: return errOutcome("rt/steps/add", "Routine #$routineId nicht gefunden.", reqId)
        val sig = RoutineJsonCodec.resolveSignal(json, repo.getAllRemotes(), repo.getAllSignals())
            ?: return errOutcome("rt/steps/add", "Signal nicht gefunden (remote+button oder signal_id).", reqId)
        val currentSteps = repo.getStepsForRoutine(routineId).toMutableList()
        val newStep = RoutineStepEntity(
            routineId = routineId,
            signalId = sig.id,
            delayAfterMs = RoutineJsonCodec.parseDelayMs(json).toInt(),
            delayJitterPercent = json.optInt("delay_jitter_percent", 0).coerceIn(0, 60),
            repeatCount = json.optInt("repeat", 1).coerceIn(1, 10),
            stepOrder = 0,
        )
        val insertIdx = if (json.has("index")) json.optInt("index", currentSteps.size).coerceIn(0, currentSteps.size) else currentSteps.size
        currentSteps.add(insertIdx, newStep)
        repo.saveRoutine(existing, currentSteps)
        return okOutcome(
            action = "rt/steps/add",
            message = "Schritt \"${sig.displayName}\" an Position $insertIdx eingefügt.",
            reqId = reqId,
            needsStateSync = true,
        )
    }

    private suspend fun handleStepPatch(routineId: Long, stepIdx: Int, json: JSONObject, repo: IrRepository, reqId: String?): MqttCommandOutcome {
        val existing = repo.getRoutineById(routineId)
            ?: return errOutcome("rt/steps/set", "Routine #$routineId nicht gefunden.", reqId)
        val currentSteps = repo.getStepsForRoutine(routineId).toMutableList()
        if (stepIdx !in currentSteps.indices) {
            return errOutcome("rt/steps/set", "Schritt-Index $stepIdx ungültig (0..${currentSteps.lastIndex}).", reqId)
        }
        val old = currentSteps[stepIdx]
        val newSigId = if (json.has("signal_id") || json.has("button") || json.has("command")) {
            RoutineJsonCodec.resolveSignal(json, repo.getAllRemotes(), repo.getAllSignals())?.id
                ?: return errOutcome("rt/steps/set", "Neues Signal nicht gefunden.", reqId)
        } else old.signalId

        val hasDelayKey = listOf("delay_hours", "delay_minutes", "delay_seconds", "delay_ms").any { json.has(it) }
        val newDelayMs = if (hasDelayKey) RoutineJsonCodec.parseDelayMs(json).toInt() else old.delayAfterMs
        val newJitter = if (json.has("delay_jitter_percent")) json.optInt("delay_jitter_percent", old.delayJitterPercent).coerceIn(0, 60) else old.delayJitterPercent
        val newRepeat = if (json.has("repeat")) json.optInt("repeat", old.repeatCount).coerceIn(1, 10) else old.repeatCount

        currentSteps[stepIdx] = old.copy(
            signalId = newSigId,
            delayAfterMs = newDelayMs,
            delayJitterPercent = newJitter,
            repeatCount = newRepeat,
        )
        repo.saveRoutine(existing, currentSteps)
        return okOutcome(
            action = "rt/steps/set",
            message = "Routine \"${existing.name}\" Schritt $stepIdx aktualisiert (Pause ${newDelayMs}ms, ±${newJitter}%, ${newRepeat}×).",
            reqId = reqId,
            needsStateSync = true,
        )
    }

    private suspend fun handleStepDelete(routineId: Long, stepIdx: Int, repo: IrRepository, reqId: String?): MqttCommandOutcome {
        val existing = repo.getRoutineById(routineId)
            ?: return errOutcome("rt/steps/delete", "Routine #$routineId nicht gefunden.", reqId)
        val currentSteps = repo.getStepsForRoutine(routineId).toMutableList()
        if (stepIdx !in currentSteps.indices) {
            return errOutcome("rt/steps/delete", "Schritt-Index $stepIdx ungültig.", reqId)
        }
        if (currentSteps.size <= 1) {
            return errOutcome("rt/steps/delete", "Der letzte verbleibende Schritt kann nicht gelöscht werden.", reqId)
        }
        currentSteps.removeAt(stepIdx)
        repo.saveRoutine(existing, currentSteps)
        return okOutcome(
            action = "rt/steps/delete",
            message = "Schritt $stepIdx aus \"${existing.name}\" entfernt.",
            reqId = reqId,
            needsStateSync = true,
        )
    }

    private suspend fun resolveRoutine(json: JSONObject, repo: IrRepository): RoutineEntity? {
        val all = repo.getAllRoutines()
        if (json.has("id")) {
            val id = json.optLong("id", -1L)
            if (id > 0L) return all.firstOrNull { it.id == id }
        }
        val name = json.optString("name", "").trim()
        if (name.isNotEmpty()) return all.firstOrNull { it.name.equals(name, ignoreCase = true) }
        return null
    }

    private suspend fun resolveSignalFromJson(json: JSONObject, repo: IrRepository): IrSignalEntity? {
        val allSignals = repo.getAllSignals()
        if (json.has("signal_id")) {
            val id = json.optLong("signal_id", -1L)
            if (id > 0L) return allSignals.firstOrNull { it.id == id }
        }
        return RoutineJsonCodec.resolveSignal(json, repo.getAllRemotes(), allSignals)
    }

    private fun findRemote(query: String, remotes: List<IrRemoteEntity>): IrRemoteEntity? {
        val clean = query.trim()
        val qSlug = FlipperIrParser.toSlug(clean)
        return remotes.firstOrNull { it.id.toString() == clean }
            ?: remotes.firstOrNull { it.name.equals(clean, ignoreCase = true) }
            ?: remotes.firstOrNull { FlipperIrParser.toSlug(it.name) == qSlug }
    }

    private fun parseToggleBool(raw: String, currentState: Boolean): Boolean {
        return when (raw.trim().lowercase()) {
            "on", "true", "1", "yes", "ja" -> true
            "off", "false", "0", "no", "nein" -> false
            "toggle", "" -> !currentState
            else -> currentState
        }
    }

    private fun parseDayBit(raw: String): Int? {
        val t = raw.trim().lowercase()
        if (t.isEmpty()) return null
        return when {
            t.startsWith("mo") -> 1
            t.startsWith("di") || t.startsWith("tu") -> 2
            t.startsWith("mi") || t.startsWith("we") -> 4
            t.startsWith("do") || t.startsWith("th") -> 8
            t.startsWith("fr") -> 16
            t.startsWith("sa") -> 32
            t.startsWith("so") || t.startsWith("su") -> 64
            else -> null
        }
    }

    private fun currentDayBit(): Int = when (Calendar.getInstance().get(Calendar.DAY_OF_WEEK)) {
        Calendar.MONDAY -> 1
        Calendar.TUESDAY -> 2
        Calendar.WEDNESDAY -> 4
        Calendar.THURSDAY -> 8
        Calendar.FRIDAY -> 16
        Calendar.SATURDAY -> 32
        Calendar.SUNDAY -> 64
        else -> 1
    }

    private fun extractRequestId(payload: String): String? {
        val t = payload.trim()
        if (!t.startsWith("{")) return null
        return try {
            val j = JSONObject(t)
            if (j.has("request_id") && !j.isNull("request_id")) {
                j.optString("request_id", "").takeIf { it.isNotEmpty() }?.take(64)
            } else null
        } catch (_: Exception) {
            null
        }
    }

    private fun okOutcome(
        action: String,
        message: String,
        reqId: String?,
        needsDiscoverySync: Boolean = false,
        needsStateSync: Boolean = false,
        needsReschedule: Boolean = false,
        publishes: List<MqttPublishMessage> = emptyList(),
        data: JSONObject? = null,
    ) = MqttCommandOutcome(
        handled = true,
        ok = true,
        action = action,
        message = message,
        requestId = reqId,
        needsDiscoverySync = needsDiscoverySync,
        needsStateSync = needsStateSync,
        needsReschedule = needsReschedule,
        publishes = publishes,
        data = data,
    )

    private fun errOutcome(action: String, message: String, reqId: String?) = MqttCommandOutcome(
        handled = true,
        ok = false,
        action = action,
        message = message,
        requestId = reqId,
    )
}
