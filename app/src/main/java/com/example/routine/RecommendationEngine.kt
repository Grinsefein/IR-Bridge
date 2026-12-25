package com.example.routine

import com.example.data.IrRemoteEntity
import com.example.data.IrSignalEntity
import com.example.data.RoutineEntity
import com.example.data.RoutineStepEntity
import com.example.ir.FlipperIrParser
import com.example.util.DurationUtils
import kotlin.math.abs
import kotlin.math.roundToInt

// --- Stufe 1: Semantische Rollen & Gerätekategorien ---

enum class SignalRole(val labelDe: String, val isSafetyRisk: Boolean = false) {
    POWER_ON("Ein (sicher)"),
    POWER_OFF("Aus (sicher)"),
    POWER_TOGGLE("Power-Toggle", isSafetyRisk = true),
    BRIGHTNESS_UP("Heller"),
    BRIGHTNESS_DOWN("Dunkler"),
    COLOR_CALM("Ruhige Farbe"),
    COLOR_ACTIVE("Aktive Farbe"),
    EFFECT_CALM("Sanfter Effekt"),
    EFFECT_DISCO("Disco-Effekt", isSafetyRisk = true),
    MEDIA_NAV_SAFE("Navigation (leise)"),
    AUDIO_UP("Lauter"),
    AUDIO_DOWN("Leiser"),
    AUDIO_MUTE("Stumm"),
    SOURCE_INPUT("Eingang/Quelle"),
    CLIMATE_MODE("Klima-Modus"),
    FAN_SPEED("Lüfterstufe"),
    UNKNOWN("Unbekannt"),
}

enum class DeviceCategory(val labelDe: String) {
    LIGHTING("Beleuchtung"),
    TV_MEDIA("TV / Medien"),
    AUDIO("Audio"),
    CLIMATE("Klima / Lüfter"),
    GENERIC_SWITCH("Schalter"),
}

data class ClassifiedSignal(
    val signal: IrSignalEntity,
    val role: SignalRole,
    val isManualOverride: Boolean,
    val needsVerification: Boolean,
    val verificationHint: String? = null,
)

data class ClassifiedDevice(
    val remote: IrRemoteEntity,
    val category: DeviceCategory,
    val signals: List<ClassifiedSignal>,
) {
    fun first(role: SignalRole): ClassifiedSignal? = signals.firstOrNull { it.role == role }
    fun all(role: SignalRole): List<ClassifiedSignal> = signals.filter { it.role == role }
    val hasDiscretePower: Boolean
        get() = first(SignalRole.POWER_ON) != null && first(SignalRole.POWER_OFF) != null
    val hasToggleOnly: Boolean
        get() = !hasDiscretePower && first(SignalRole.POWER_TOGGLE) != null
    val hasAnyPower: Boolean
        get() = hasDiscretePower || first(SignalRole.POWER_TOGGLE) != null
}

// --- Stufe 2: Capability Matrix ---

data class CapabilityProfile(
    val devices: List<ClassifiedDevice>,
    val lightingDevices: List<ClassifiedDevice>,
    val tvDevices: List<ClassifiedDevice>,
    val audioDevices: List<ClassifiedDevice>,
    val climateDevices: List<ClassifiedDevice>,
    val genericDevices: List<ClassifiedDevice>,
    val hasSynergy: Boolean,
    val discretePowerRatio: Float,
    val unverifiedRawSignals: List<ClassifiedSignal>,
)

// --- Stufe 5: Strukturiertes Vorschlags-Objekt ---

data class SuggestedStep(
    val signalId: Long,
    val signalName: String,
    val remoteName: String,
    val role: SignalRole,
    val delayAfterMs: Int,
    val delayJitterPercent: Int = 25,
    val repeatCount: Int = 1,
    val note: String? = null,
)

data class RoutineSuggestion(
    val id: String,
    val blueprintKey: String,
    val title: String,
    val description: String,
    val fitScore: Int, // 0..100
    val confidenceLabel: String,
    val hour: Int,
    val minute: Int,
    val jitterMinutes: Int,
    val daysOfWeekMask: Int,
    val executionChancePercent: Int,
    val steps: List<SuggestedStep>,
    val warnings: List<String>,
    val reasons: List<String>,
) {
    fun toRoutineEntity(
        customHour: Int = hour,
        customMinute: Int = minute,
        customJitter: Int = jitterMinutes,
        customDaysMask: Int = daysOfWeekMask,
        customChance: Int = executionChancePercent,
    ): RoutineEntity = RoutineEntity(
        name = title,
        enabled = true,
        hour = customHour.coerceIn(0, 23),
        minute = customMinute.coerceIn(0, 59),
        daysOfWeekMask = if (customDaysMask == 0) 127 else customDaysMask,
        intervalMinutes = 0,
        jitterMinutes = customJitter.coerceIn(0, 60),
        executionChancePercent = customChance.coerceIn(10, 100),
    )

    fun toStepEntities(
        routineId: Long = 0L,
        delayScale: Float = 1f,
        stepJitterOverride: Int? = null,
    ): List<RoutineStepEntity> =
        steps.mapIndexed { idx, s ->
            val scaledDelay = if (idx == steps.lastIndex) 0
            else (s.delayAfterMs.toLong() * delayScale.coerceIn(0.005f, 3f))
                .roundToInt()
                .coerceIn(0, DurationUtils.MAX_STEP_DELAY_MS.toInt())
            val jitter = if (idx == steps.lastIndex || scaledDelay == 0) 0
            else (stepJitterOverride ?: s.delayJitterPercent).coerceIn(0, 60)
            RoutineStepEntity(
                routineId = routineId,
                signalId = s.signalId,
                delayAfterMs = scaledDelay,
                delayJitterPercent = jitter,
                repeatCount = s.repeatCount,
                stepOrder = idx,
            )
        }
}

data class RecommendationResult(
    val profile: CapabilityProfile,
    val suggestions: List<RoutineSuggestion>,
)

/**
 * 5-Stufen-Routinen-Vorschlagsalgorithmus für Infrarot-Fernbedienungen.
 * Fokus: Kein Rückkanal (Toggle-Sicherheit), realistische Anwesenheitssimulation,
 * Jitter, Lärmschutz und Qualitätsprüfung kurzer RAW-Signale.
 */
object RecommendationEngine {

    private val MIN_RELIABLE_RAW_PULSES = 20

    fun analyzeAndRecommend(
        remotes: List<IrRemoteEntity>,
        signals: List<IrSignalEntity>,
    ): RecommendationResult {
        // Stufe 1: Semantische Analyse
        val signalsByRemote = signals.groupBy { it.remoteId }
        val devices = remotes.map { remote ->
            val classified = signalsByRemote[remote.id].orEmpty().map { classifySignal(it) }
            val category = categorizeDevice(remote.name, classified)
            ClassifiedDevice(remote = remote, category = category, signals = classified)
        }

        // Stufe 2: Fähigkeits-Profil
        val profile = buildCapabilityProfile(devices)

        if (devices.isEmpty()) {
            return RecommendationResult(profile = profile, suggestions = emptyList())
        }

        // Stufe 3 & 4: Blueprints bauen + Sicherheits-/Realismus-Filter
        val candidates = mutableListOf<RoutineSuggestion>()
        buildEveningAmbientLight(profile)?.let(candidates::add)
        buildFeierabendMain(profile)?.let(candidates::add)
        buildHourlyPresenceDrift(profile)?.let(candidates::add)
        buildNightCheck(profile)?.let(candidates::add)
        buildMorningRoutine(profile)?.let(candidates::add)
        buildMultiDeviceChain(profile)?.let(candidates::add)

        // Konflikt-Hinweis prüfen (überlappende Routinen am selben Gerät)
        val filtered = applyOverlapNotes(candidates)

        // Stufe 5: Scoring & Ranking
        val ranked = filtered.sortedByDescending { it.fitScore }.take(6)
        return RecommendationResult(profile = profile, suggestions = ranked)
    }

    // ---------- Stufe 1 ----------

    fun classifySignal(signal: IrSignalEntity): ClassifiedSignal {
        val rawPulseCount = if (signal.type.equals("raw", ignoreCase = true)) {
            FlipperIrParser.parseRawInts(signal.rawData.orEmpty()).size
        } else {
            0
        }
        val needsVerification = signal.type.equals("raw", ignoreCase = true) && rawPulseCount < MIN_RELIABLE_RAW_PULSES
        val hint = if (needsVerification) {
            "Kurzes RAW-Signal ($rawPulseCount Werte) – bitte Taste vorher testen."
        } else {
            null
        }

        val overrideRole = signal.roleOverride?.let { raw ->
            SignalRole.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
        }
        if (overrideRole != null) {
            return ClassifiedSignal(
                signal = signal,
                role = overrideRole,
                isManualOverride = true,
                needsVerification = needsVerification,
                verificationHint = hint,
            )
        }

        // Sowohl umbenannten Namen als auch Originalnamen berücksichtigen
        val detected = detectRoleFromName(signal.displayName).takeIf { it != SignalRole.UNKNOWN }
            ?: detectRoleFromName(signal.originalName)

        return ClassifiedSignal(
            signal = signal,
            role = detected,
            isManualOverride = false,
            needsVerification = needsVerification,
            verificationHint = hint,
        )
    }

    fun detectRoleFromName(name: String): SignalRole {
        val clean = normalize(name)
        if (clean.isEmpty()) return SignalRole.UNKNOWN

        // Exakte Power-Unterscheidung zuerst (entscheidend für IR-Sicherheit!)
        val powerToggleTokens = setOf("power", "pwr", "standby", "ein_aus", "on_off", "an_aus", "toggle")
        if (clean in powerToggleTokens || clean.contains("power_toggle") || clean.contains("ein_aus") || clean.contains("on_off")) {
            return SignalRole.POWER_TOGGLE
        }
        val powerOnExact = setOf("an", "ein", "on", "power_on", "pwr_on", "einschalten", "start", "wake")
        if (clean in powerOnExact || clean.endsWith("_on") || clean.contains("power_on")) {
            return SignalRole.POWER_ON
        }
        val powerOffExact = setOf("aus", "off", "power_off", "pwr_off", "ausschalten", "sleep", "stop")
        if (clean in powerOffExact || clean.endsWith("_off") || clean.contains("power_off")) {
            return SignalRole.POWER_OFF
        }

        // Helligkeit
        if (matchesAny(clean, listOf("hell", "heller", "bright", "dim_up", "dim+", "lum+", "light_up", "up_bright"))) {
            return SignalRole.BRIGHTNESS_UP
        }
        if (matchesAny(clean, listOf("dunkel", "dunkler", "dim", "dim_down", "dim-", "dark", "night", "nacht"))) {
            return SignalRole.BRIGHTNESS_DOWN
        }

        // Disco-Effekte (explizit ausschließen in Simulation!)
        if (matchesAny(clean, listOf("strobe", "flash", "party", "disco", "blink", "jump", "blitz"))) {
            return SignalRole.EFFECT_DISCO
        }

        // Sanfte Effekte
        if (matchesAny(clean, listOf("fade", "smooth", "cycle", "pulse", "breathe", "auto", "mode", "wechsel", "slow"))) {
            return SignalRole.EFFECT_CALM
        }

        // Ruhige Farben (inkl. Tippfehler/ASCII wie "grun", "grn", "weiss")
        if (matchesAny(clean, listOf("warm", "weiss", "white", "gelb", "yellow", "orange", "amber", "blau", "blue", "grun", "green", "cyan", "turkis", "rosa", "pink", "lila", "violett", "purple", "red", "rot", "w1", "w2"))) {
            return SignalRole.COLOR_CALM
        }

        // Audio
        if (matchesAny(clean, listOf("mute", "stumm", "silence"))) {
            return SignalRole.AUDIO_MUTE
        }
        if (matchesAny(clean, listOf("vol_up", "vol+", "volume_up", "lauter", "laut"))) {
            return SignalRole.AUDIO_UP
        }
        if (matchesAny(clean, listOf("vol_down", "vol-", "volume_down", "leiser", "leise"))) {
            return SignalRole.AUDIO_DOWN
        }

        // Sichere Medien-Navigation (für "Lebendigkeit" ohne Lärm)
        if (matchesAny(clean, listOf("ch+", "ch-", "ch_up", "ch_down", "channel", "prog+", "prog-", "guide", "info", "menu", "epg", "up", "down", "left", "right", "ok", "next", "prev", "zap"))) {
            return SignalRole.MEDIA_NAV_SAFE
        }

        // Quellen / Input
        if (matchesAny(clean, listOf("hdmi", "input", "source", "av", "tv", "aux", "bt", "bluetooth", "opt", "optical"))) {
            return SignalRole.SOURCE_INPUT
        }

        // Klima / Ventilator
        if (matchesAny(clean, listOf("swing", "speed", "fan", "stufe", "lufter", "ventilator"))) {
            return SignalRole.FAN_SPEED
        }
        if (matchesAny(clean, listOf("cool", "heat", "eco", "temp", "kalt", "kuhlen", "heizen", "ac"))) {
            return SignalRole.CLIMATE_MODE
        }

        // Fuzzy-Fallback für häufige Kurzformen
        if (fuzzyNear(clean, "grun", 1) || fuzzyNear(clean, "blau", 1) || fuzzyNear(clean, "gelb", 1)) {
            return SignalRole.COLOR_CALM
        }
        if (fuzzyNear(clean, "power", 1)) {
            return SignalRole.POWER_TOGGLE
        }

        return SignalRole.UNKNOWN
    }

    fun categorizeDevice(remoteName: String, signals: List<ClassifiedSignal>): DeviceCategory {
        val nameNorm = normalize(remoteName)
        val counts = signals.groupingBy { it.role }.eachCount()

        val lightScore = (counts[SignalRole.BRIGHTNESS_UP] ?: 0) +
            (counts[SignalRole.BRIGHTNESS_DOWN] ?: 0) +
            (counts[SignalRole.COLOR_CALM] ?: 0) * 2 +
            (counts[SignalRole.EFFECT_CALM] ?: 0) * 2 +
            (counts[SignalRole.EFFECT_DISCO] ?: 0) +
            if (matchesAny(nameNorm, listOf("led", "licht", "light", "lamp", "lampe", "strip", "rgb", "dimmer"))) 3 else 0

        val tvScore = (counts[SignalRole.MEDIA_NAV_SAFE] ?: 0) * 2 +
            (counts[SignalRole.SOURCE_INPUT] ?: 0) +
            if (matchesAny(nameNorm, listOf("tv", "fernseher", "samsung", "lg", "sony", "philips", "fire", "stick", "beamer", "projektor", "receiver"))) 3 else 0

        val audioScore = (counts[SignalRole.AUDIO_UP] ?: 0) +
            (counts[SignalRole.AUDIO_DOWN] ?: 0) +
            (counts[SignalRole.AUDIO_MUTE] ?: 0) * 2 +
            if (matchesAny(nameNorm, listOf("audio", "sound", "speaker", "box", "avr", "denon", "yamaha", "bose", "hifi", "radio"))) 3 else 0

        val climateScore = (counts[SignalRole.CLIMATE_MODE] ?: 0) * 2 +
            (counts[SignalRole.FAN_SPEED] ?: 0) * 2 +
            if (matchesAny(nameNorm, listOf("klima", "ac", "fan", "ventilator", "lufter", "heizung"))) 3 else 0

        val maxScore = maxOf(lightScore, tvScore, audioScore, climateScore)
        return when {
            maxScore <= 0 -> DeviceCategory.GENERIC_SWITCH
            tvScore >= lightScore && tvScore >= audioScore && tvScore >= climateScore && tvScore >= 2 -> DeviceCategory.TV_MEDIA
            lightScore >= audioScore && lightScore >= climateScore -> DeviceCategory.LIGHTING
            climateScore >= audioScore -> DeviceCategory.CLIMATE
            audioScore > 0 -> DeviceCategory.AUDIO
            else -> DeviceCategory.GENERIC_SWITCH
        }
    }

    // ---------- Stufe 2 ----------

    private fun buildCapabilityProfile(devices: List<ClassifiedDevice>): CapabilityProfile {
        val lights = devices.filter { it.category == DeviceCategory.LIGHTING }
        val tvs = devices.filter { it.category == DeviceCategory.TV_MEDIA }
        val audios = devices.filter { it.category == DeviceCategory.AUDIO }
        val climates = devices.filter { it.category == DeviceCategory.CLIMATE }
        val generics = devices.filter { it.category == DeviceCategory.GENERIC_SWITCH }
        val powerCapable = devices.filter { it.hasAnyPower }
        val discreteRatio = if (powerCapable.isEmpty()) 0f else {
            powerCapable.count { it.hasDiscretePower }.toFloat() / powerCapable.size.toFloat()
        }
        val unverified = devices.flatMap { it.signals }.filter { it.needsVerification }

        return CapabilityProfile(
            devices = devices,
            lightingDevices = lights,
            tvDevices = tvs,
            audioDevices = audios,
            climateDevices = climates,
            genericDevices = generics,
            hasSynergy = (lights.isNotEmpty() && (tvs.isNotEmpty() || audios.isNotEmpty())) || lights.size >= 2,
            discretePowerRatio = discreteRatio,
            unverifiedRawSignals = unverified,
        )
    }

    // ---------- Stufe 3 & 4: Blueprints + Guardrails ----------

    private fun buildFeierabendMain(profile: CapabilityProfile): RoutineSuggestion? {
        val light = profile.lightingDevices.firstOrNull()
        val tv = profile.tvDevices.firstOrNull()
        val audio = profile.audioDevices.firstOrNull()
        if (tv == null && audio == null) return null // Single-Light hat seinen eigenen optimierten Blueprint

        val steps = mutableListOf<SuggestedStep>()
        val warnings = mutableListOf<String>()
        val reasons = mutableListOf<String>()

        var score = 40 // Basis + Abend-Tageszeit (+15)
        score += 15

        // Licht zuerst (Raum betreten)
        light?.let { d ->
            appendPowerStart(d, steps, warnings, delayAfterMs = 2_000, delayJitterPercent = 10)
            val calmColor = d.all(SignalRole.COLOR_CALM).firstOrNull()
            val brightUp = d.first(SignalRole.BRIGHTNESS_UP)
            if (calmColor != null) {
                steps += calmColor.toStep(d, delayAfterMs = 45 * 60_000, delayJitterPercent = 30, note = "Angenehme Startfarbe (~45m)")
                if (calmColor.needsVerification) warnings += calmColor.verificationHint!!
            } else if (brightUp != null && !brightUp.needsVerification) {
                steps += brightUp.toStep(d, delayAfterMs = 45 * 60_000, delayJitterPercent = 30)
            }
            if (d.hasDiscretePower) score += 15 else if (d.hasToggleOnly) score -= 12
        }

        // TV einschalten (mit Boot-Wartezeit!)
        tv?.let { d ->
            appendPowerStart(d, steps, warnings, delayAfterMs = 5_000, delayJitterPercent = 10, note = "Boot-Wartezeit TV")
            // Lärmschutz: nach Einschalten optional Mute/Leiser
            val quiet = d.first(SignalRole.AUDIO_DOWN) ?: d.first(SignalRole.AUDIO_MUTE)
            if (quiet != null) {
                steps += quiet.toStep(
                    d,
                    delayAfterMs = 30 * 60_000,
                    delayJitterPercent = 25,
                    repeatCount = if (quiet.role == SignalRole.AUDIO_DOWN) 2 else 1,
                    note = "Lärmschutz (Nachbarn)",
                )
            }
            val zap = d.first(SignalRole.MEDIA_NAV_SAFE)
            if (zap != null) {
                steps += zap.toStep(d, delayAfterMs = 75 * 60_000, delayJitterPercent = 35, note = "Bildwechsel simulieren (~1h 15m)")
                score += 10
            }
            if (d.hasDiscretePower) score += 15 else if (d.hasToggleOnly) score -= 15
        }

        // Audio optional dazu
        audio?.let { d ->
            appendPowerStart(d, steps, warnings, delayAfterMs = 3_000, delayJitterPercent = 10)
            val quiet = d.first(SignalRole.AUDIO_DOWN)
            if (quiet != null) {
                steps += quiet.toStep(d, delayAfterMs = 50 * 60_000, delayJitterPercent = 30, repeatCount = 2, note = "Dezente Lautstärke")
            }
        }

        // Sanfter Wechsel im Licht nach ~1 Std.
        light?.let { d ->
            d.first(SignalRole.EFFECT_CALM)?.let { eff ->
                steps += eff.toStep(d, delayAfterMs = 60 * 60_000, delayJitterPercent = 35, note = "Lebendiger Raumwechsel (~1 Std.)")
                score += 10
            }
            d.first(SignalRole.BRIGHTNESS_DOWN)?.let { dim ->
                steps += dim.toStep(d, delayAfterMs = 35 * 60_000, delayJitterPercent = 30, note = "Abend klingt aus (~35m)")
                score += 5
            }
        }

        // Abschluss: TV aus -> kurze Pause -> Licht aus
        tv?.let { appendPowerEnd(it, steps, delayAfterMs = 3_000) }
        audio?.let { appendPowerEnd(it, steps, delayAfterMs = 2_000) }
        light?.let { appendPowerEnd(it, steps, delayAfterMs = 0) }

        if (profile.hasSynergy) {
            score += 25
            reasons += "Mehrgeräte-Synergie erkannt (+25)"
        }
        if (profile.discretePowerRatio >= 0.8f) {
            reasons += "Diskretes An/Aus erkannt – sehr zuverlässig"
        }
        if (steps.size < 2) return null

        // Letzter Schritt braucht keine Pause
        steps[steps.lastIndex] = steps.last().copy(delayAfterMs = 0)

        return RoutineSuggestion(
            id = "bp_feierabend_main",
            blueprintKey = "FEIERABEND_MAIN",
            title = "Feierabend / Hauptabend",
            description = "Kombiniert Beleuchtung & Medien mit realistischer Boot-Pause, Lärmschutz und sanftem Ausklang.",
            fitScore = score.coerceIn(10, 100),
            confidenceLabel = confidenceFor(score),
            hour = 19,
            minute = 0,
            jitterMinutes = 20,
            daysOfWeekMask = 127,
            executionChancePercent = 90,
            steps = steps,
            warnings = warnings.distinct(),
            reasons = reasons,
        )
    }

    private fun buildEveningAmbientLight(profile: CapabilityProfile): RoutineSuggestion? {
        val light = profile.lightingDevices.firstOrNull() ?: return null
        if (!light.hasAnyPower) return null

        val steps = mutableListOf<SuggestedStep>()
        val warnings = mutableListOf<String>()
        val reasons = mutableListOf<String>()

        var score = 30
        if (light.hasDiscretePower) {
            score += 25
            reasons += "Diskretes An/Aus erkannt – sehr zuverlässig"
        } else {
            score -= 20
        }
        score += 15 // Abend-Zeitfenster

        appendPowerStart(light, steps, warnings, delayAfterMs = 2_000, delayJitterPercent = 10)

        // Bevorzuge ruhige Farben (keine Disco-Effekte!) mit mehrstündigen menschlichen Abständen
        val calmColor = light.all(SignalRole.COLOR_CALM).firstOrNull()
        val fade = light.first(SignalRole.EFFECT_CALM)
        val dim = light.first(SignalRole.BRIGHTNESS_DOWN)
        var livenessCount = 0

        if (calmColor != null) {
            steps += calmColor.toStep(light, delayAfterMs = 50 * 60_000, delayJitterPercent = 30, note = "Ruhige Abendfarbe (~50m)")
            if (calmColor.needsVerification) warnings += calmColor.verificationHint!!
            livenessCount++
        }
        if (fade != null) {
            steps += fade.toStep(light, delayAfterMs = 70 * 60_000, delayJitterPercent = 35, note = "Sanfter Wechsel (~1h 10m)")
            if (fade.needsVerification) warnings += fade.verificationHint!!
            livenessCount++
        }
        if (dim != null) {
            steps += dim.toStep(light, delayAfterMs = 35 * 60_000, delayJitterPercent = 25, note = "Abend dimmen (~35m)")
            if (dim.needsVerification) warnings += dim.verificationHint!!
            livenessCount++
        }

        if (livenessCount > 0) {
            score += 20
            reasons += "Lebendige Licht-Variationen vorhanden ($livenessCount)"
        } else {
            score -= 10
            warnings += "Nur wenige nutzbare Tasten erkannt."
        }

        // Disco-Hinweis falls vorhanden, aber bewusst nicht eingebaut
        if (light.first(SignalRole.EFFECT_DISCO) != null) {
            reasons += "Disco/Flash-Effekte wurden für Natürlichkeit ignoriert"
        }
        // Kurzes RAW-Signal-Warnhinweis (z. B. Hell in Remote6.ir)
        val skippedUnverified = light.first(SignalRole.BRIGHTNESS_UP)
        if (skippedUnverified != null && skippedUnverified.needsVerification) {
            warnings += "Hinweis zu „${skippedUnverified.signal.displayName}“: ${skippedUnverified.verificationHint}"
            score -= 5
        }

        appendPowerEnd(light, steps, delayAfterMs = 0)
        steps[steps.lastIndex] = steps.last().copy(delayAfterMs = 0)

        return RoutineSuggestion(
            id = "bp_ambient_light_${light.remote.id}",
            blueprintKey = "AMBIENT_LIGHT",
            title = "Abend-Stimmung (${light.remote.name})",
            description = "Startet sanft in den Abend mit ruhiger Farbe, optionalem Fade und abendlichem Dimmen vor dem Ausschalten.",
            fitScore = score.coerceIn(10, 100),
            confidenceLabel = confidenceFor(score),
            hour = 18,
            minute = 45,
            jitterMinutes = 20,
            daysOfWeekMask = 127,
            executionChancePercent = 85,
            steps = steps,
            warnings = warnings.distinct(),
            reasons = reasons,
        )
    }

    private fun buildNightCheck(profile: CapabilityProfile): RoutineSuggestion? {
        // Voraussetzung: Diskretes POWER_ON und POWER_OFF (kein Toggle!)
        val light = profile.lightingDevices.firstOrNull { it.hasDiscretePower } ?: return null
        val steps = mutableListOf<SuggestedStep>()
        val warnings = mutableListOf<String>()
        val reasons = listOf(
            "Nutzt ausschließlich diskretes An/Aus (+25)",
            "Kurze Dauer (5–10 Min.) wirkt wie echter Gang ins Zimmer",
            "50% Ausführungs-Wahrscheinlichkeit vermeidet Muster",
        )

        var score = 55 + 25 // Starkes Sicherheitsprofil
        appendPowerStart(light, steps, warnings, delayAfterMs = 2_000, delayJitterPercent = 10)

        val dim = light.first(SignalRole.BRIGHTNESS_DOWN)
        if (dim != null) {
            steps += dim.toStep(light, delayAfterMs = 12 * 60_000, delayJitterPercent = 45, note = "Gedimmt (~12m ±45%)")
            score += 5
            if (dim.needsVerification) {
                warnings += dim.verificationHint!!
                score -= 10
            }
        } else {
            steps[steps.lastIndex] = steps.last().copy(delayAfterMs = 12 * 60_000, delayJitterPercent = 45)
        }

        appendPowerEnd(light, steps, delayAfterMs = 0)
        steps[steps.lastIndex] = steps.last().copy(delayAfterMs = 0)

        return RoutineSuggestion(
            id = "bp_night_check_${light.remote.id}",
            blueprintKey = "NIGHT_CHECK",
            title = "After-Hours / Nacht-Check",
            description = "Schaltet das Licht nach Mitternacht zufällig für ca. 7–17 Min. gedimmt ein und sicher wieder aus.",
            fitScore = score.coerceIn(10, 100),
            confidenceLabel = confidenceFor(score),
            hour = 23,
            minute = 45,
            jitterMinutes = 45,
            daysOfWeekMask = 127,
            executionChancePercent = 45,
            steps = steps,
            warnings = warnings.distinct(),
            reasons = reasons,
        )
    }

    /**
     * Speziell für 24/7 laufende IR-Handys: Mehrstündiger Zufallswechsel über den Tag/Abend,
     * sodass die Wohnung über viele Stunden hinweg lebendig wirkt.
     */
    private fun buildHourlyPresenceDrift(profile: CapabilityProfile): RoutineSuggestion? {
        val light = profile.lightingDevices.firstOrNull() ?: return null
        val calmSignals = (light.all(SignalRole.COLOR_CALM) + listOfNotNull(light.first(SignalRole.EFFECT_CALM)))
            .filter { !it.needsVerification }
        if (calmSignals.isEmpty() && !light.hasDiscretePower) return null

        val steps = mutableListOf<SuggestedStep>()
        val warnings = mutableListOf<String>()
        val reasons = listOf(
            "24/7-Dauerbetrieb: Mehrstündige Wechsel statt kurzer Sekunden-Blitze",
            "Hohe Pausen-Streuung (±40%) verhindert erkennbare Muster",
            "Nutzt ausschließlich ruhige Farben/Modi ohne Disco-Effekte",
        )
        var score = 50
        if (light.hasDiscretePower) score += 20 else score -= 10
        if (calmSignals.size >= 2) score += 15

        appendPowerStart(light, steps, warnings, delayAfterMs = 2_000, delayJitterPercent = 10)
        calmSignals.take(3).forEachIndexed { idx, sig ->
            val pauseMin = when (idx) {
                0 -> 90   // 1h 30m
                1 -> 120  // 2 Std.
                else -> 75 // 1h 15m
            }
            steps += sig.toStep(light, delayAfterMs = pauseMin * 60_000, delayJitterPercent = 40, note = "Stunden-Wechsel (~${pauseMin}m)")
        }
        light.first(SignalRole.BRIGHTNESS_DOWN)?.takeIf { !it.needsVerification }?.let { dim ->
            steps += dim.toStep(light, delayAfterMs = 45 * 60_000, delayJitterPercent = 35, note = "Später Abend gedimmt")
        }
        if (steps.size == 1) {
            steps[0] = steps[0].copy(delayAfterMs = 120 * 60_000, delayJitterPercent = 40)
        }
        appendPowerEnd(light, steps, delayAfterMs = 0)
        steps[steps.lastIndex] = steps.last().copy(delayAfterMs = 0)

        return RoutineSuggestion(
            id = "bp_hourly_drift_${light.remote.id}",
            blueprintKey = "HOURLY_DRIFT",
            title = "Zufälliger Stunden-Wechsel (24/7)",
            description = "Wechselt Lichtstimmungen zufällig über 4–6 Stunden (1–2 Std. Pausen ±40%) – ideal für echte Anwesenheitssimulation.",
            fitScore = score.coerceIn(10, 100),
            confidenceLabel = confidenceFor(score),
            hour = 16,
            minute = 30,
            jitterMinutes = 40,
            daysOfWeekMask = 127,
            executionChancePercent = 75,
            steps = steps,
            warnings = warnings.distinct(),
            reasons = reasons,
        )
    }

    private fun buildMorningRoutine(profile: CapabilityProfile): RoutineSuggestion? {
        val primary = profile.lightingDevices.firstOrNull()
            ?: profile.audioDevices.firstOrNull()
            ?: profile.tvDevices.firstOrNull()
            ?: return null
        if (!primary.hasAnyPower) return null

        val steps = mutableListOf<SuggestedStep>()
        val warnings = mutableListOf<String>()
        val reasons = mutableListOf("Werktags 06:45 (am Wochenende optional +90 Min. später setzen)")

        var score = 40
        if (primary.hasDiscretePower) {
            score += 25
            reasons += "Diskretes An/Aus vorhanden"
        } else {
            score -= 20
        }

        appendPowerStart(primary, steps, warnings, delayAfterMs = 2_000, delayJitterPercent = 10)
        val brightUp = primary.first(SignalRole.BRIGHTNESS_UP)
        if (brightUp != null) {
            steps += brightUp.toStep(primary, delayAfterMs = 25 * 60_000, delayJitterPercent = 25, note = "Aufwach-Helligkeit (~25m)")
            if (brightUp.needsVerification) {
                warnings += brightUp.verificationHint!!
                score -= 10
            } else {
                score += 10
            }
        } else {
            steps[steps.lastIndex] = steps.last().copy(delayAfterMs = 25 * 60_000, delayJitterPercent = 25)
        }
        appendPowerEnd(primary, steps, delayAfterMs = 0)
        steps[steps.lastIndex] = steps.last().copy(delayAfterMs = 0)

        return RoutineSuggestion(
            id = "bp_morning_${primary.remote.id}",
            blueprintKey = "MORNING_ROUTINE",
            title = "Morgen-Routine (Werktags)",
            description = "Kurze Aktivität vor dem Verlassen des Hauses – besonders wirkungsvoll in den Wintermonaten.",
            fitScore = score.coerceIn(10, 100),
            confidenceLabel = confidenceFor(score),
            hour = 6,
            minute = 45,
            jitterMinutes = 15,
            daysOfWeekMask = 31, // Mo–Fr
            executionChancePercent = 85,
            steps = steps,
            warnings = warnings.distinct(),
            reasons = reasons,
        )
    }

    private fun buildMultiDeviceChain(profile: CapabilityProfile): RoutineSuggestion? {
        val powerDevices = profile.devices.filter { it.hasAnyPower }
        if (powerDevices.size < 2) return null

        val steps = mutableListOf<SuggestedStep>()
        val warnings = mutableListOf<String>()
        val reasons = listOf(
            "Versetzte Schaltung über ${powerDevices.size} Geräte (+25)",
            "Wirkt wie Bewegung zwischen zwei Räumen",
        )
        var score = 50 + 25

        powerDevices.take(3).forEachIndexed { idx, d ->
            val pauseAfter = if (idx < powerDevices.take(3).lastIndex) 18 * 60_000 else 65 * 60_000
            appendPowerStart(d, steps, warnings, delayAfterMs = pauseAfter, delayJitterPercent = 30, note = "Gerät ${idx + 1} zeitversetzt")
            if (!d.hasDiscretePower) score -= 10
        }
        powerDevices.take(3).reversed().forEachIndexed { idx, d ->
            val isLast = idx == powerDevices.take(3).lastIndex
            appendPowerEnd(d, steps, delayAfterMs = if (isLast) 0 else 15 * 60_000, delayJitterPercent = 30)
        }

        return RoutineSuggestion(
            id = "bp_multi_chain",
            blueprintKey = "MULTI_DEVICE_CHAIN",
            title = "Multi-Geräte-Kette",
            description = "Schaltet mehrere importierte Fernbedienungen leicht zeitversetzt ein und am Ende zuverlässig wieder aus.",
            fitScore = score.coerceIn(10, 100),
            confidenceLabel = confidenceFor(score),
            hour = 20,
            minute = 15,
            jitterMinutes = 25,
            daysOfWeekMask = 127,
            executionChancePercent = 80,
            steps = steps,
            warnings = warnings.distinct(),
            reasons = reasons,
        )
    }

    private fun appendPowerStart(
        device: ClassifiedDevice,
        steps: MutableList<SuggestedStep>,
        warnings: MutableList<String>,
        delayAfterMs: Int,
        delayJitterPercent: Int = 20,
        note: String? = null,
    ) {
        val on = device.first(SignalRole.POWER_ON)
        val toggle = device.first(SignalRole.POWER_TOGGLE)
        when {
            on != null -> {
                steps += on.toStep(device, delayAfterMs = delayAfterMs, delayJitterPercent = delayJitterPercent, note = note)
                if (on.needsVerification) warnings += on.verificationHint!!
            }
            toggle != null -> {
                steps += toggle.toStep(device, delayAfterMs = delayAfterMs, delayJitterPercent = delayJitterPercent, note = note ?: "Toggle-Warnung beachten")
                warnings += "${device.remote.name}: Nur Power-Toggle vorhanden – Gerät muss beim Start ausgeschaltet sein."
                if (toggle.needsVerification) warnings += toggle.verificationHint!!
            }
        }
    }

    private fun appendPowerEnd(
        device: ClassifiedDevice,
        steps: MutableList<SuggestedStep>,
        delayAfterMs: Int,
        delayJitterPercent: Int = 20,
    ) {
        val off = device.first(SignalRole.POWER_OFF) ?: device.first(SignalRole.POWER_TOGGLE) ?: return
        steps += off.toStep(
            device,
            delayAfterMs = delayAfterMs,
            delayJitterPercent = delayJitterPercent,
            note = if (off.role == SignalRole.POWER_OFF) "Sicheres Aus" else "Toggle Aus",
        )
    }

    private fun ClassifiedSignal.toStep(
        device: ClassifiedDevice,
        delayAfterMs: Int,
        delayJitterPercent: Int = 25,
        repeatCount: Int = 1,
        note: String? = null,
    ) = SuggestedStep(
        signalId = signal.id,
        signalName = signal.displayName,
        remoteName = device.remote.name,
        role = role,
        delayAfterMs = delayAfterMs,
        delayJitterPercent = delayJitterPercent,
        repeatCount = repeatCount,
        note = note,
    )

    private fun applyOverlapNotes(candidates: List<RoutineSuggestion>): List<RoutineSuggestion> {
        return candidates.map { c ->
            val overlap = candidates.any { other ->
                other.id != c.id &&
                    (other.daysOfWeekMask and c.daysOfWeekMask) != 0 &&
                    abs((other.hour * 60 + other.minute) - (c.hour * 60 + c.minute)) < 30 &&
                    other.steps.any { os -> c.steps.any { cs -> cs.remoteName == os.remoteName } }
            }
            if (overlap) {
                c.copy(
                    warnings = (c.warnings + "Zeitliche Nähe zu einem anderen Vorschlag – Startzeit ggf. um 30 Min. versetzen.").distinct(),
                )
            } else {
                c
            }
        }
    }

    private fun confidenceFor(score: Int): String = when {
        score >= 85 -> "Sehr gut"
        score >= 65 -> "Gut"
        score >= 45 -> "Mittel"
        else -> "Eingeschränkt"
    }

    private fun normalize(value: String): String =
        value.lowercase()
            .replace("ä", "ae")
            .replace("ö", "oe")
            .replace("ü", "ue")
            .replace("ß", "ss")
            .replace(Regex("[^a-z0-9+\\-]+"), "_")
            .trim('_')

    private fun matchesAny(text: String, keywords: List<String>): Boolean {
        val tokens = text.split("_").filter { it.isNotEmpty() }
        return keywords.any { kw ->
            text == kw || text.contains(kw) || tokens.any { it == kw }
        }
    }

    private fun fuzzyNear(a: String, b: String, maxDist: Int): Boolean {
        if (abs(a.length - b.length) > maxDist) return false
        val dp = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) dp[i][0] = i
        for (j in 0..b.length) dp[0][j] = j
        for (i in 1..a.length) {
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                dp[i][j] = minOf(
                    dp[i - 1][j] + 1,
                    dp[i][j - 1] + 1,
                    dp[i - 1][j - 1] + cost,
                )
            }
        }
        return dp[a.length][b.length] <= maxDist
    }
}
