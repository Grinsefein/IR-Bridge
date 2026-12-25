package com.example.routine

import com.example.data.IrRemoteEntity
import com.example.data.IrSignalEntity
import com.example.data.RoutineEntity
import com.example.data.RoutineStepEntity
import com.example.data.RoutineWithSteps
import com.example.ir.FlipperIrParser
import com.example.util.DurationUtils
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToLong

data class ParsedRoutineDraft(
    val routine: RoutineEntity,
    val steps: List<RoutineStepEntity>,
    val stepWarnings: List<String> = emptyList(),
)

data class RoutineImportResult(
    val drafts: List<ParsedRoutineDraft>,
    val errors: List<String>,
) {
    val warnings: List<String>
        get() = drafts.flatMap { d -> d.stepWarnings.map { "${d.routine.name}: $it" } }
}

/**
 * Importiert und exportiert IR-Routinen in einem schlanken, menschenlesbaren JSON-Format
 * (kompatibel mit dem MQTT-Topic `irbridge/<device>/routines/create`).
 */
object RoutineJsonCodec {

    fun parse(
        jsonText: String,
        remotes: List<IrRemoteEntity>,
        signals: List<IrSignalEntity>,
        profileOverride: String? = null,
    ): RoutineImportResult {
        val trimmed = jsonText.trim()
        if (trimmed.isEmpty()) {
            return RoutineImportResult(emptyList(), listOf("Kein JSON-Text eingegeben."))
        }

        val routineObjects = mutableListOf<JSONObject>()
        var rootProfile: String? = null
        try {
            when {
                trimmed.startsWith("[") -> {
                    val arr = JSONArray(trimmed)
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i)
                        if (obj != null) routineObjects += obj
                    }
                }
                trimmed.startsWith("{") -> {
                    val root = JSONObject(trimmed)
                    rootProfile = extractProfileName(root)
                    val nested = root.optJSONArray("routines")
                    if (nested != null) {
                        for (i in 0 until nested.length()) {
                            val obj = nested.optJSONObject(i)
                            if (obj != null) routineObjects += obj
                        }
                    } else {
                        routineObjects += root
                    }
                }
                else -> {
                    return RoutineImportResult(
                        emptyList(),
                        listOf("JSON muss mit '{' (eine Routine) oder '[' (Liste) beginnen."),
                    )
                }
            }
        } catch (e: Exception) {
            return RoutineImportResult(
                emptyList(),
                listOf("Ungültiges JSON: ${e.message ?: "Syntaxfehler"}"),
            )
        }

        if (routineObjects.isEmpty()) {
            return RoutineImportResult(emptyList(), listOf("Keine Routinen im JSON gefunden."))
        }

        val drafts = mutableListOf<ParsedRoutineDraft>()
        val errors = mutableListOf<String>()

        routineObjects.forEachIndexed { rIdx, obj ->
            val name = obj.optString("name", "").trim()
            val label = name.ifEmpty { "Routine #${rIdx + 1}" }
            val stepsArr = obj.optJSONArray("steps")
            if (stepsArr == null || stepsArr.length() == 0) {
                errors += "$label: Feld 'steps' fehlt oder ist leer."
                return@forEachIndexed
            }

            val parsedSteps = mutableListOf<RoutineStepEntity>()
            val stepWarnings = mutableListOf<String>()

            for (sIdx in 0 until stepsArr.length()) {
                val sObj = stepsArr.optJSONObject(sIdx)
                if (sObj == null) {
                    stepWarnings += "Schritt ${sIdx + 1} ist kein JSON-Objekt (übersprungen)."
                    continue
                }
                val matchedSignal = resolveSignal(sObj, remotes, signals)
                if (matchedSignal == null) {
                    val desc = when {
                        sObj.has("signal_id") -> "signal_id=${sObj.opt("signal_id")}"
                        else -> {
                            val r = sObj.optString("remote", "").ifBlank { "*" }
                            val b = sObj.optString("button", "").ifBlank { "?" }
                            "remote=\"$r\", button=\"$b\""
                        }
                    }
                    stepWarnings += "Schritt ${sIdx + 1} nicht gefunden ($desc) – übersprungen."
                    continue
                }

                val delayMs = parseDelayMs(sObj)
                val jitterPct = sObj.optInt("delay_jitter_percent", 0).coerceIn(0, 60)
                val repeat = sObj.optInt("repeat", 1).coerceIn(1, 10)

                parsedSteps += RoutineStepEntity(
                    routineId = 0L,
                    signalId = matchedSignal.id,
                    delayAfterMs = delayMs.toInt(),
                    delayJitterPercent = jitterPct,
                    repeatCount = repeat,
                    stepOrder = parsedSteps.size,
                )
            }

            if (parsedSteps.isEmpty()) {
                errors += "$label: Keine gültigen Tasten in 'steps' gefunden (${stepWarnings.joinToString("; ")})."
                return@forEachIndexed
            }

            val daysMask = parseDaysMask(obj)
            val cleanOverride = profileOverride?.trim()?.takeIf { it.isNotEmpty() }
            val resolvedProfile = cleanOverride
                ?: extractProfileName(obj)
                ?: rootProfile
                ?: "Standard"
            val entity = RoutineEntity(
                name = label,
                enabled = obj.optBoolean("enabled", true),
                hour = obj.optInt("hour", 19).coerceIn(0, 23),
                minute = obj.optInt("minute", 0).coerceIn(0, 59),
                daysOfWeekMask = daysMask,
                intervalMinutes = obj.optInt("interval_minutes", 0).coerceAtLeast(0),
                jitterMinutes = obj.optInt("jitter_minutes", 0).coerceIn(0, 60),
                executionChancePercent = obj.optInt("execution_chance", 100).coerceIn(10, 100),
                profileName = resolvedProfile,
            )
            drafts += ParsedRoutineDraft(
                routine = entity,
                steps = parsedSteps,
                stepWarnings = stepWarnings,
            )
        }

        return RoutineImportResult(drafts = drafts, errors = errors)
    }

    fun detectProfileName(jsonText: String): String? {
        val trimmed = jsonText.trim()
        if (!trimmed.startsWith("{")) return null
        return try {
            extractProfileName(JSONObject(trimmed))
        } catch (_: Exception) {
            null
        }
    }

    private fun extractProfileName(obj: JSONObject): String? {
        val keys = listOf("profile", "plan", "scenario", "group")
        for (k in keys) {
            if (obj.has(k) && !obj.isNull(k)) {
                val value = obj.optString(k, "").trim()
                if (value.isNotEmpty()) return value
            }
        }
        return null
    }

    internal fun resolveSignal(
        stepObj: JSONObject,
        remotes: List<IrRemoteEntity>,
        signals: List<IrSignalEntity>,
    ): IrSignalEntity? {
        if (stepObj.has("signal_id") && !stepObj.isNull("signal_id")) {
            val id = stepObj.optLong("signal_id", -1L)
            if (id > 0L) {
                return signals.firstOrNull { it.id == id }
            }
        }

        val remoteQuery = stepObj.optString("remote", "").trim()
        val buttonQuery = stepObj.optString("button", stepObj.optString("command", "")).trim()
        if (buttonQuery.isEmpty()) return null

        val pool = if (remoteQuery.isNotEmpty()) {
            val rq = remoteQuery.lowercase()
            val rSlug = FlipperIrParser.toSlug(remoteQuery)
            val matchedRemote = remotes.firstOrNull {
                it.id.toString() == rq ||
                    it.name.lowercase() == rq ||
                    it.sourceFileName.removeSuffix(".ir").lowercase() == rq ||
                    FlipperIrParser.toSlug(it.name) == rSlug
            } ?: return null
            signals.filter { it.remoteId == matchedRemote.id }
        } else {
            signals
        }

        val bq = buttonQuery.lowercase()
        val bSlug = FlipperIrParser.toSlug(buttonQuery)
        return pool.firstOrNull {
            it.displayName.lowercase() == bq ||
                it.originalName.lowercase() == bq ||
                FlipperIrParser.toSlug(it.displayName) == bSlug ||
                FlipperIrParser.toSlug(it.originalName) == bSlug
        }
    }

    internal fun parseDelayMs(stepObj: JSONObject): Long {
        val rawMs = when {
            stepObj.has("delay_hours") -> (stepObj.optDouble("delay_hours", 0.0) * 3_600_000.0).roundToLong()
            stepObj.has("delay_minutes") -> (stepObj.optDouble("delay_minutes", 0.0) * 60_000.0).roundToLong()
            stepObj.has("delay_seconds") -> (stepObj.optDouble("delay_seconds", 0.0) * 1_000.0).roundToLong()
            stepObj.has("delay_ms") -> stepObj.optLong("delay_ms", 0L)
            else -> 1_500L
        }
        return rawMs.coerceIn(0L, DurationUtils.MAX_STEP_DELAY_MS)
    }

    internal fun parseDaysMask(obj: JSONObject): Int {
        if (obj.has("days_mask") && !obj.isNull("days_mask")) {
            return obj.optInt("days_mask", 127).coerceIn(1, 127)
        }
        val daysRaw = obj.opt("days") ?: return 127
        if (daysRaw is String) {
            return when (daysRaw.trim().lowercase()) {
                "weekdays", "werktags", "mo-fr", "mon-fri" -> 31
                "weekends", "wochenende", "sa-so", "sat-sun" -> 96
                "daily", "taeglich", "täglich", "all", "alle" -> 127
                else -> 127
            }
        }
        if (daysRaw is JSONArray) {
            var mask = 0
            for (i in 0 until daysRaw.length()) {
                val tok = daysRaw.optString(i).trim().lowercase()
                val bit = when {
                    tok.startsWith("mo") -> 1
                    tok.startsWith("di") || tok.startsWith("tu") -> 2
                    tok.startsWith("mi") || tok.startsWith("we") -> 4
                    tok.startsWith("do") || tok.startsWith("th") -> 8
                    tok.startsWith("fr") -> 16
                    tok.startsWith("sa") -> 32
                    tok.startsWith("so") || tok.startsWith("su") -> 64
                    else -> 0
                }
                mask = mask or bit
            }
            return if (mask == 0) 127 else mask
        }
        return 127
    }

    internal fun daysMaskToArray(mask: Int): JSONArray {
        val labels = listOf(1 to "Mo", 2 to "Di", 4 to "Mi", 8 to "Do", 16 to "Fr", 32 to "Sa", 64 to "So")
        val arr = JSONArray()
        for ((bit, label) in labels) {
            if ((mask and bit) != 0) arr.put(label)
        }
        return arr
    }

    internal fun serializeRoutineObject(
        item: RoutineWithSteps,
        remotes: List<IrRemoteEntity>,
        signals: List<IrSignalEntity>,
        includeId: Boolean = true,
    ): JSONObject {
        val signalMap = signals.associateBy { it.id }
        val remoteMap = remotes.associateBy { it.id }
        val r = item.routine
        val stepsArr = JSONArray()
        item.steps.forEachIndexed { idx, s ->
            val sig = signalMap[s.step.signalId]
            val rem = sig?.let { remoteMap[it.remoteId] }
            val stepObj = JSONObject()
                .put("remote", rem?.name ?: s.remoteName)
                .put("button", sig?.displayName ?: s.signalName)
                .put("signal_id", s.step.signalId)
                .put("repeat", s.step.repeatCount)
            val delayMs = if (idx == item.steps.lastIndex) 0 else s.step.delayAfterMs
            when {
                delayMs > 0 && delayMs % 3_600_000 == 0 -> stepObj.put("delay_hours", delayMs / 3_600_000)
                delayMs > 0 && delayMs % 60_000 == 0 -> stepObj.put("delay_minutes", delayMs / 60_000)
                delayMs > 0 && delayMs % 1_000 == 0 -> stepObj.put("delay_seconds", delayMs / 1_000)
                else -> stepObj.put("delay_ms", delayMs)
            }
            if (delayMs > 0 && s.step.delayJitterPercent > 0) {
                stepObj.put("delay_jitter_percent", s.step.delayJitterPercent)
            }
            stepsArr.put(stepObj)
        }
        val obj = JSONObject()
            .put("name", r.name)
            .put("profile", r.profileName)
            .put("enabled", r.enabled)
            .put("hour", r.hour)
            .put("minute", r.minute)
            .put("time", "%02d:%02d".format(r.hour, r.minute))
            .put("days", daysMaskToArray(r.daysOfWeekMask))
            .put("days_mask", r.daysOfWeekMask)
            .put("interval_minutes", r.intervalMinutes)
            .put("jitter_minutes", r.jitterMinutes)
            .put("execution_chance", r.executionChancePercent)
            .put("steps", stepsArr)
        if (includeId) obj.put("id", r.id)
        return obj
    }

    fun sampleRoutineJson(
        remotes: List<IrRemoteEntity>,
        signals: List<IrSignalEntity>,
    ): String {
        val rem = remotes.firstOrNull()
        val rSigs = if (rem != null) signals.filter { it.remoteId == rem.id } else signals
        val firstName = rSigs.firstOrNull()?.displayName ?: "An"
        val midName = rSigs.firstOrNull {
            !it.displayName.equals(firstName, ignoreCase = true) &&
                !it.displayName.equals("Aus", ignoreCase = true)
        }?.displayName ?: rSigs.getOrNull(1)?.displayName ?: firstName
        val lastName = rSigs.firstOrNull {
            it.displayName.equals("Aus", ignoreCase = true) ||
                it.displayName.equals("Off", ignoreCase = true)
        }?.displayName ?: firstName
        val remName = rem?.name ?: "Remote6 (LED)"

        val steps = JSONArray()
            .put(
                JSONObject()
                    .put("remote", remName)
                    .put("button", firstName)
                    .put("delay_seconds", 2)
                    .put("delay_jitter_percent", 0)
                    .put("repeat", 1),
            )
            .put(
                JSONObject()
                    .put("remote", remName)
                    .put("button", midName)
                    .put("delay_minutes", 45)
                    .put("delay_jitter_percent", 30)
                    .put("repeat", 1),
            )
            .put(
                JSONObject()
                    .put("remote", remName)
                    .put("button", lastName)
                    .put("delay_ms", 0)
                    .put("repeat", 1),
            )

        val routine = JSONObject()
            .put("name", "Abend-Simulation")
            .put("enabled", true)
            .put("hour", 19)
            .put("minute", 30)
            .put("days", JSONArray().put("Mo").put("Di").put("Mi").put("Do").put("Fr").put("Sa").put("So"))
            .put("jitter_minutes", 25)
            .put("execution_chance", 85)
            .put("steps", steps)

        return JSONObject()
            .put("routines", JSONArray().put(routine))
            .toString(2)
    }

    fun exportRoutinesJson(
        routines: List<RoutineWithSteps>,
        remotes: List<IrRemoteEntity>,
        signals: List<IrSignalEntity>,
    ): String {
        val signalMap = signals.associateBy { it.id }
        val remoteMap = remotes.associateBy { it.id }
        val arr = JSONArray()

        for (item in routines) {
            val r = item.routine
            val stepsArr = JSONArray()
            item.steps.forEachIndexed { idx, s ->
                val sig = signalMap[s.step.signalId]
                val rem = sig?.let { remoteMap[it.remoteId] }
                val stepObj = JSONObject()
                    .put("remote", rem?.name ?: s.remoteName)
                    .put("button", sig?.displayName ?: s.signalName)
                    .put("repeat", s.step.repeatCount)
                val delayMs = if (idx == item.steps.lastIndex) 0 else s.step.delayAfterMs
                when {
                    delayMs > 0 && delayMs % 3_600_000 == 0 -> stepObj.put("delay_hours", delayMs / 3_600_000)
                    delayMs > 0 && delayMs % 60_000 == 0 -> stepObj.put("delay_minutes", delayMs / 60_000)
                    delayMs > 0 && delayMs % 1_000 == 0 -> stepObj.put("delay_seconds", delayMs / 1_000)
                    else -> stepObj.put("delay_ms", delayMs)
                }
                if (delayMs > 0 && s.step.delayJitterPercent > 0) {
                    stepObj.put("delay_jitter_percent", s.step.delayJitterPercent)
                }
                stepsArr.put(stepObj)
            }

            arr.put(
                JSONObject()
                    .put("name", r.name)
                    .put("profile", r.profileName)
                    .put("enabled", r.enabled)
                    .put("hour", r.hour)
                    .put("minute", r.minute)
                    .put("days_mask", r.daysOfWeekMask)
                    .put("interval_minutes", r.intervalMinutes)
                    .put("jitter_minutes", r.jitterMinutes)
                    .put("execution_chance", r.executionChancePercent)
                    .put("steps", stepsArr),
            )
        }
        return JSONObject().put("routines", arr).toString(2)
    }

    fun exportProfileJson(
        profileName: String,
        routines: List<RoutineWithSteps>,
        remotes: List<IrRemoteEntity>,
        signals: List<IrSignalEntity>,
    ): String {
        val base = JSONObject(exportRoutinesJson(routines, remotes, signals))
        return JSONObject()
            .put("profile", profileName)
            .put("routines", base.getJSONArray("routines"))
            .toString(2)
    }

    /**
     * Erzeugt die vollständige, kopierbare Dokumentation inkl. JSON-Schema und aller
     * tatsächlich importierten Fernbedienungen, Tasten, IDs und Rollen.
     */
    fun buildFormatAndInventoryText(
        remotes: List<IrRemoteEntity>,
        signals: List<IrSignalEntity>,
    ): String {
        val signalsByRemote = signals.groupBy { it.remoteId }
        val sb = StringBuilder()

        sb.appendLine("# IR-Bridge Routinen- & Plan-Importformat (JSON)")
        sb.appendLine("Akzeptiert eine einzelne Routine {...}, ein Array [...], oder {\"profile\":\"X-Mas\",\"routines\":[...]}.")
        sb.appendLine()
        sb.appendLine("## Felder auf oberster Ebene (optional)")
        sb.appendLine("- profile           (String, optional)  Plan-/Profil-Name (Aliase: plan, scenario, group), z. B. \"X-Mas Urlaub\"")
        sb.appendLine()
        sb.appendLine("## Felder pro Routine")
        sb.appendLine("- name              (String, Pflicht)   z. B. \"Abendlicht\"")
        sb.appendLine("- profile           (String, optional)  Überschreibt den Plan-Namen nur für diese Routine")
        sb.appendLine("- enabled           (Boolean, optional) Standard: true")
        sb.appendLine("- hour              (0..23, optional)   Startstunde")
        sb.appendLine("- minute            (0..59, optional)   Startminute")
        sb.appendLine("- days              (optional)          [\"Mo\",\"Di\",\"Mi\",\"Do\",\"Fr\",\"Sa\",\"So\"] oder \"daily\" / \"weekdays\" / \"weekends\"")
        sb.appendLine("- days_mask         (optional)          Bitmaske Mo=1, Di=2, Mi=4, Do=8, Fr=16, Sa=32, So=64 (127 = täglich)")
        sb.appendLine("- interval_minutes  (optional)          0 = feste Uhrzeit, >0 = Intervall in Min.")
        sb.appendLine("- jitter_minutes    (0..60, optional)   Zufällige Startzeit-Streuung ± Minuten")
        sb.appendLine("- execution_chance  (10..100, optional) Wahrscheinlichkeit pro Tag in %")
        sb.appendLine("- steps             (Array, Pflicht)    Liste der IR-Schritte")
        sb.appendLine()
        sb.appendLine("## Felder pro Schritt (steps[])")
        sb.appendLine("- remote + button   (String)            Name oder Slug der Fernbedienung & Taste")
        sb.appendLine("  (alternativ: signal_id als Zahl)")
        sb.appendLine("- delay_hours | delay_minutes | delay_seconds | delay_ms  (max. 12 Std.)")
        sb.appendLine("- delay_jitter_percent (0..60, optional) Zufallsstreuung der Pause in %")
        sb.appendLine("- repeat               (1..10, optional) Wiederholungen")
        sb.appendLine()
        sb.appendLine("## Verfügbare Fernbedienungen & Tasten (${remotes.size} Geräte, ${signals.size} Tasten)")
        if (remotes.isEmpty()) {
            sb.appendLine("(Noch keine .ir-Dateien importiert.)")
        } else {
            for (rem in remotes) {
                val rSigs = signalsByRemote[rem.id].orEmpty()
                val rSlug = FlipperIrParser.toSlug(rem.name)
                sb.appendLine("- Remote: \"${rem.name}\" (id=${rem.id}, slug=\"$rSlug\")")
                for (sig in rSigs) {
                    val role = RecommendationEngine.classifySignal(sig).role.labelDe
                    val orig = if (sig.originalName != sig.displayName) ", orig=\"${sig.originalName}\"" else ""
                    sb.appendLine("    • \"${sig.displayName}\" (signal_id=${sig.id}, role=$role$orig)")
                }
            }
        }
        sb.appendLine()
        sb.appendLine("## Beispiel-JSON")
        sb.appendLine(sampleRoutineJson(remotes, signals))
        return sb.toString().trimEnd()
    }
}
