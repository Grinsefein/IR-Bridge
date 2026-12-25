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

        val tokens = clean.split("_").filter { it.isNotEmpty() }
        // Häufige IRDB-/Flipper-Präfixe abstreifen (z. B. KEY_POWER, BTN_MUTE, TV_POWER, IR_VOL_UP)
        val strippedTokens = stripCommonPrefixes(tokens)
        val stripped = strippedTokens.joinToString("_").ifEmpty { clean }
        val tokenSet = strippedTokens.toSet()
        val allTokenSet = tokens.toSet()
        val compact = stripped.replace("_", "")

        // 1. Power-Unterscheidung zuerst (entscheidend für IR-Sicherheit & Vermeidung von TV/Source-Fehlzuordnungen!)
        val powerToggleExact = setOf(
            "power", "pwr", "standby", "ein_aus", "on_off", "an_aus", "toggle",
            "power_toggle", "pwr_toggle", "pwr_tgl", "power_tgl", "toggle_power",
            "powertoggle", "powerstandby", "onoff", "einaus", "anaus", "main_power",
        )
        val powerOnExact = setOf(
            "an", "ein", "on", "power_on", "pwr_on", "einschalten", "start", "wake",
            "wakeup", "wake_up", "poweron", "pwron", "discrete_on", "all_on", "standby_on",
        )
        val powerOffExact = setOf(
            "aus", "off", "power_off", "pwr_off", "ausschalten", "sleep", "stop_power",
            "poweroff", "pwroff", "discrete_off", "all_off", "standby_off", "shutdown",
            "power_down", "sleep_timer",
        )

        if (stripped in powerToggleExact || clean in powerToggleExact || compact in powerToggleExact) {
            return SignalRole.POWER_TOGGLE
        }
        if (stripped in powerOnExact || clean in powerOnExact || compact in powerOnExact ||
            (hasToken(tokenSet, "power", "pwr") && hasToken(tokenSet, "on", "an", "ein")) ||
            stripped.endsWith("_on") && !hasToken(tokenSet, "audio", "sub", "subtitle", "cc", "eco", "mute", "hdr", "mode")
        ) {
            return SignalRole.POWER_ON
        }
        if (stripped in powerOffExact || clean in powerOffExact || compact in powerOffExact ||
            (hasToken(tokenSet, "power", "pwr") && hasToken(tokenSet, "off", "aus")) ||
            stripped.endsWith("_off") && !hasToken(tokenSet, "audio", "sub", "subtitle", "cc", "eco", "mute", "hdr", "mode")
        ) {
            return SignalRole.POWER_OFF
        }
        // "Stop" alleine nur als POWER_OFF, nicht "stop_playback" -> Playback-Navigation
        if (stripped == "stop") {
            return SignalRole.POWER_OFF
        }
        // Falls "power" / "pwr" noch als Token vorkommt (z. B. "tv_power", "main_pwr")
        if (hasToken(allTokenSet, "power", "pwr", "standby") &&
            !hasToken(allTokenSet, "save", "saving", "eco", "mode", "led", "light")
        ) {
            return SignalRole.POWER_TOGGLE
        }

        // 2. Audio (vor Navigation prüfen, damit vol_up / vol_down nicht als up/down landen!)
        if (hasToken(tokenSet, "mute", "unmute", "stumm", "silence", "quiet", "ton_aus") ||
            compact in setOf("tonaus", "audiomute", "volmute", "keymute", "muteunmute") ||
            (hasToken(tokenSet, "ton", "sound", "audio") && hasToken(tokenSet, "aus", "off", "mute"))
        ) {
            return SignalRole.AUDIO_MUTE
        }
        val isVolumeContext = hasToken(tokenSet, "vol", "vol+", "vol-", "volume", "lautstaerke", "lauter", "leiser", "laut", "leise", "sound", "v+", "v-") ||
            compact.startsWith("volume") || compact.startsWith("volup") || compact.startsWith("voldn") || compact.startsWith("voldown")
        if (isVolumeContext) {
            if (hasToken(tokenSet, "vol+", "v+", "up", "plus", "inc", "raise", "lauter", "laut", "+") ||
                compact.endsWith("up") || compact.endsWith("+")
            ) {
                return SignalRole.AUDIO_UP
            }
            if (hasToken(tokenSet, "vol-", "v-", "down", "dn", "minus", "dec", "lower", "leiser", "leise", "-") ||
                compact.endsWith("down") || compact.endsWith("dn") || compact.endsWith("-")
            ) {
                return SignalRole.AUDIO_DOWN
            }
        }
        if (compact == "vol+" || compact == "volume+" || compact == "lautstaerke+") return SignalRole.AUDIO_UP
        if (compact == "vol-" || compact == "volume-" || compact == "lautstaerke-") return SignalRole.AUDIO_DOWN

        // 3. Helligkeit (LED & Display)
        if (hasToken(tokenSet, "hell", "heller", "bright", "bright+", "brighter", "brightness+", "bri+", "dim+", "lum+", "light+", "dimm+") ||
            compact in setOf("brightnessup", "brightup", "briup", "dimup", "lumup", "lightup", "upbright", "helligkeit+", "helligkeitup") ||
            (hasToken(tokenSet, "bright", "brightness", "bri", "hell", "helligkeit", "lum", "backlight") && hasToken(tokenSet, "up", "plus", "+"))
        ) {
            return SignalRole.BRIGHTNESS_UP
        }
        if (hasToken(tokenSet, "dunkel", "dunkler", "dim", "dim-", "dimmer", "bright-", "brightness-", "bri-", "lum-", "light-", "dark", "night", "nacht", "dimm-", "nachtlicht") ||
            compact in setOf("brightnessdown", "brightdown", "bridown", "dimdown", "dimdn", "lumdown", "lightdown", "helligkeit-", "helligkeitdown", "nightlight", "nightmode") ||
            (hasToken(tokenSet, "bright", "brightness", "bri", "hell", "helligkeit", "lum", "backlight", "dim") && hasToken(tokenSet, "down", "dn", "minus", "-"))
        ) {
            return SignalRole.BRIGHTNESS_DOWN
        }

        // 4. Disco-Effekte (explizit ausschließen in Simulation!)
        if (hasToken(tokenSet, "strobe", "flash", "party", "disco", "blink", "blinken", "jump", "jump3", "jump7", "blitz", "sos", "rave")) {
            return SignalRole.EFFECT_DISCO
        }

        // 5. Klima / Ventilator (vor Media prüfen, damit fan_up / temp_up / speed_up nicht als Navigation landen!)
        if (hasToken(tokenSet, "swing", "speed", "fan", "stufe", "lufter", "luefter", "ventilator", "breeze", "oscillate", "oszi", "airflow", "turbo") ||
            compact.startsWith("fanspeed") || compact.startsWith("windspeed")
        ) {
            return SignalRole.FAN_SPEED
        }
        if (hasToken(tokenSet, "cool", "heat", "eco", "temp", "temp+", "temp-", "temperature", "kalt", "kuhlen", "kuehlen", "heizen", "dry", "dehumidify", "ac", "climate", "klima", "thermostat") ||
            compact.startsWith("tempup") || compact.startsWith("tempdown")
        ) {
            return SignalRole.CLIMATE_MODE
        }

        // 6. Sanfte Licht-Effekte
        if (hasToken(tokenSet, "fade", "fade3", "fade7", "smooth", "cycle", "pulse", "breathe", "auto", "mode", "modus", "wechsel", "slow", "candle", "kerze", "rainbow", "regenbogen", "effect", "effekt", "scene", "szene", "preset")) {
            return SignalRole.EFFECT_CALM
        }

        // 7. Ruhige Farben (token-sicher! "infrared", "paired", "rotate", "credits" treffen NICHT mehr!)
        val colorTokens = setOf(
            "warm", "warmweiss", "warmwhite", "kaltweiss", "coolwhite", "daylight", "tageslicht",
            "weiss", "white", "gelb", "yellow", "orange", "amber", "bernstein", "gold",
            "blau", "blue", "grun", "gruen", "green", "cyan", "turkis", "tuerkis", "aqua", "teal",
            "rosa", "pink", "magenta", "lila", "violett", "violet", "purple", "red", "rot",
            "indigo", "lavender", "lavendel", "coral", "lime", "w1", "w2", "ww", "cw",
            "r", "g", "b", "w", "rgb", "ww+", "cw+",
        )
        if (stripped in colorTokens || hasToken(tokenSet, *colorTokens.toTypedArray())) {
            // Spezielles R/G/B/W/Y: "w" oder "r" nur bei exakt einem Buchstaben als Farbe werten
            val matchedSingle = stripped.length == 1 && stripped in setOf("r", "g", "b", "w")
            val nonSingleMatch = tokenSet.any { it.length > 1 && it in colorTokens } || stripped in setOf("w1", "w2", "ww", "cw")
            if (matchedSingle || nonSingleMatch) {
                return SignalRole.COLOR_CALM
            }
        }

        // 8. Quellen / Input (token-sicher! "favorite", "save", "options", "stop" treffen NICHT mehr!)
        val isHdmi = tokenSet.any { it == "hdmi" || it.matches(Regex("hdmi[0-9]+")) }
        val isAv = tokenSet.any { it == "av" || it.matches(Regex("av[0-9]+")) }
        val isAux = tokenSet.any { it == "aux" || it.matches(Regex("aux[0-9]+")) }
        val sourceTokens = setOf(
            "input", "source", "quelle", "eingang", "tv", "dtv", "cable", "kabel", "sat",
            "usb", "bt", "bluetooth", "opt", "optical", "optisch", "coax", "coaxial",
            "phono", "tuner", "radio", "dvd", "bluray", "bd", "scart", "vga", "pc", "game",
            "component", "composite", "ext", "ext1", "ext2", "antenna", "antenne", "cast",
        )
        if (isHdmi || isAv || isAux || hasToken(tokenSet, *sourceTokens.toTypedArray()) ||
            compact in setOf("sourceselect", "inputselect", "tvinput", "tvsource", "hdmiarc")
        ) {
            return SignalRole.SOURCE_INPUT
        }

        // 9. Sichere Medien-Navigation (token-sicher! "setup", "backup", "shutdown", "book" treffen sauber!)
        val isChannel = hasToken(tokenSet, "ch", "ch+", "ch-", "channel", "kanal", "kanal+", "kanal-", "prog", "prog+", "prog-", "program", "programm", "sender", "sender+", "sender-", "p+", "p-", "page+", "page-", "pg+", "pg-") ||
            compact.startsWith("channelup") || compact.startsWith("channeldown") || compact.startsWith("chup") ||
            compact.startsWith("chdn") || compact.startsWith("chdown") || compact.startsWith("progup") ||
            compact.startsWith("progdn") || compact.startsWith("progdown") || compact.startsWith("pageup") || compact.startsWith("pagedown")
        val isDigit = stripped.matches(Regex("[0-9]")) || compact.matches(Regex("num[0-9]|digit[0-9]|key[0-9]"))
        val navTokens = setOf(
            "guide", "info", "menu", "menue", "epg", "up", "down", "dn", "left", "right",
            "oben", "unten", "links", "rechts", "ok", "enter", "select", "next", "prev",
            "previous", "zap", "back", "return", "zuruck", "zurueck", "exit", "home",
            "smart", "smarttv", "hub", "settings", "setting", "setup", "tools", "options",
            "option", "list", "chlist", "fav", "favorite", "favorites", "favoriten",
            "play", "pause", "playpause", "rewind", "rew", "ff", "fwd", "fast", "forward",
            "fastforward", "skip", "rec", "record", "aufnahme", "eject", "repeat", "shuffle",
            "sub", "subtitle", "subtitles", "untertitel", "text", "teletext", "ttx",
            "netflix", "youtube", "prime", "amazon", "disney", "spotify", "plex", "kodi",
            "apps", "app", "search", "suche", "zoom", "aspect", "format", "picture", "bild",
            "audio", "lang", "language", "sprache", "last", "recall", "previous_ch",
            "ch_list", "channel_list", "source_list", "sleep_mode", "ad", "cc", "pip",
        )
        if (isChannel || isDigit || hasToken(tokenSet, *navTokens.toTypedArray()) ||
            compact in setOf("playpause", "fastforward", "lastchannel", "channellist", "smarttv", "smarthub", "arrowup", "arrowdown", "arrowleft", "arrowright")
        ) {
            return SignalRole.MEDIA_NAV_SAFE
        }

        // 10. Fuzzy-Fallback für häufige Kurzformen / Tippfehler (nur bei sinnvoller Länge!)
        if (compact.length in 3..6) {
            if (fuzzyNear(compact, "grun", 1) || fuzzyNear(compact, "blau", 1) || fuzzyNear(compact, "gelb", 1)) {
                return SignalRole.COLOR_CALM
            }
            if (fuzzyNear(compact, "power", 1)) {
                return SignalRole.POWER_TOGGLE
            }
            if (fuzzyNear(compact, "mute", 1)) {
                return SignalRole.AUDIO_MUTE
            }
        }

        return SignalRole.UNKNOWN
    }

    fun isTvLikeProtocol(protocol: String?): Boolean {
        return when (protocol?.trim()?.lowercase()) {
            "samsung32", "samsung", "sirc", "sirc12", "sirc15", "sirc20", "sony", "sony12", "sony15", "sony20",
            "rc5", "rc5x", "rc6", "kaseikyo", "panasonic", "pioneer", "rca" -> true
            else -> false
        }
    }

    fun categorizeDevice(remoteName: String, signals: List<ClassifiedSignal>): DeviceCategory {
        val nameTokens = normalize(remoteName).split("_").filter { it.isNotEmpty() }.toSet()
        val counts = signals.groupingBy { it.role }.eachCount()

        val hasTvProtocol = signals.any { isTvLikeProtocol(it.signal.protocol) }
        val hasStrongTvButtons = signals.any { sig ->
            val t = stripCommonPrefixes(normalize(sig.signal.displayName).split("_").filter { it.isNotEmpty() }).toSet()
            hasToken(t, "ch+", "ch-", "channel", "kanal", "prog+", "prog-", "epg", "guide", "hdmi", "netflix", "youtube", "smart", "teletext", "back", "exit", "home")
        }
        val teletextColorCount = signals.count { sig ->
            val t = normalize(sig.signal.displayName)
            t in setOf("red", "green", "blue", "yellow", "rot", "grun", "gruen", "blau", "gelb")
        }
        // Auf einer TV-Fernbedienung sind Rot/Grün/Blau/Gelb i. d. R. Teletext-Tasten, keine LED-Farben!
        val effectiveColorCount = if (hasStrongTvButtons || hasTvProtocol) {
            ((counts[SignalRole.COLOR_CALM] ?: 0) - teletextColorCount).coerceAtLeast(0)
        } else {
            counts[SignalRole.COLOR_CALM] ?: 0
        }

        val lightScore = (counts[SignalRole.BRIGHTNESS_UP] ?: 0) * 2 +
            (counts[SignalRole.BRIGHTNESS_DOWN] ?: 0) * 2 +
            effectiveColorCount * 2 +
            (counts[SignalRole.EFFECT_CALM] ?: 0) * 2 +
            (counts[SignalRole.EFFECT_DISCO] ?: 0) * 2 +
            if (hasToken(nameTokens, "led", "licht", "light", "lights", "lamp", "lampe", "strip", "strips", "rgb", "rgbw", "dimmer", "bulb", "kerze", "candle", "wled")) 4 else 0

        val tvScore = (counts[SignalRole.MEDIA_NAV_SAFE] ?: 0) * 2 +
            (counts[SignalRole.SOURCE_INPUT] ?: 0) * 2 +
            (if (hasStrongTvButtons) 4 else 0) +
            (if (hasTvProtocol) 3 else 0) +
            if (hasToken(nameTokens, "tv", "fernseher", "samsung", "lg", "sony", "philips", "panasonic", "hisense", "tcl", "toshiba", "sharp", "grundig", "metz", "telefunken", "vizio", "roku", "fire", "firetv", "stick", "beamer", "projektor", "projector", "receiver", "appletv", "shield", "sky", "magenta", "dvd", "bluray")) 4 else 0

        val audioScore = (counts[SignalRole.AUDIO_UP] ?: 0) * 2 +
            (counts[SignalRole.AUDIO_DOWN] ?: 0) * 2 +
            (counts[SignalRole.AUDIO_MUTE] ?: 0) * 2 +
            if (hasToken(nameTokens, "audio", "sound", "soundbar", "speaker", "avr", "denon", "yamaha", "bose", "hifi", "radio", "marantz", "onkyo", "pioneer", "jbl", "sonos", "amp", "amplifier", "verstaerker", "stereo")) 4 else 0

        val climateScore = (counts[SignalRole.CLIMATE_MODE] ?: 0) * 2 +
            (counts[SignalRole.FAN_SPEED] ?: 0) * 2 +
            if (hasToken(nameTokens, "klima", "klimaanlage", "ac", "aircon", "hvac", "fan", "ventilator", "lufter", "luefter", "heizung", "heater", "dyson")) 4 else 0

        // Bei TV-Fernbedienungen mit Vol+/Vol-/Mute soll TV_MEDIA vor AUDIO gewinnen, sofern TV-Signale vorhanden sind
        val maxScore = maxOf(lightScore, tvScore, audioScore, climateScore)
        return when {
            maxScore <= 0 -> DeviceCategory.GENERIC_SWITCH
            tvScore >= lightScore && tvScore >= climateScore && (tvScore >= audioScore || hasStrongTvButtons) && tvScore >= 2 -> DeviceCategory.TV_MEDIA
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

    internal fun normalize(value: String): String =
        value
            .replace(Regex("([a-z0-9])([A-Z])"), "$1_$2")
            .replace(Regex("([A-Z]+)([A-Z][a-z])"), "$1_$2")
            .replace(Regex("([a-zA-Z])([+\\-])"), "$1_$2")
            .lowercase()
            .replace("ä", "ae")
            .replace("ö", "oe")
            .replace("ü", "ue")
            .replace("ß", "ss")
            .replace(Regex("[^a-z0-9+\\-]+"), "_")
            .trim('_')
            .let { raw ->
                // Kompakt-Formen wie "vol_+", "ch_-" wieder sauber zusammenfassen für Token-Vergleiche
                raw.replace("_+", "+").replace("_-", "-")
            }

    private val commonPrefixes = setOf(
        "key", "btn", "button", "ir", "cmd", "rc", "remote", "ctl", "ctrl",
        "tv", "led", "lamp", "light", "amp", "avr", "dvd", "bd", "stb", "main", "zone1",
    )

    private fun stripCommonPrefixes(tokens: List<String>): List<String> {
        if (tokens.size <= 1) return tokens
        var idx = 0
        while (idx < tokens.size - 1 && tokens[idx] in commonPrefixes) {
            idx++
        }
        return tokens.subList(idx, tokens.size)
    }

    private fun hasToken(tokenSet: Set<String>, vararg keywords: String): Boolean {
        return keywords.any { it in tokenSet }
    }

    /**
     * Findet eine Fernbedienung anhand von ID, Name, Dateiname, Slug oder eindeutigem Teil-/Token-Treffer.
     */
    fun findMatchingRemote(query: String, remotes: List<IrRemoteEntity>): IrRemoteEntity? {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return null
        val rq = trimmed.lowercase()
        val rSlug = FlipperIrParser.toSlug(trimmed)
        val rNorm = normalize(trimmed)

        remotes.firstOrNull {
            it.id.toString() == rq ||
                it.name.lowercase() == rq ||
                it.sourceFileName.removeSuffix(".ir").removeSuffix(".IR").lowercase() == rq ||
                FlipperIrParser.toSlug(it.name) == rSlug ||
                normalize(it.name) == rNorm
        }?.let { return it }

        val rTokens = rNorm.split("_").filter { it.isNotEmpty() }.toSet()
        val partialMatches = remotes.filter { remote ->
            val nameLower = remote.name.lowercase()
            val nameTokens = normalize(remote.name).split("_").filter { it.isNotEmpty() }.toSet()
            nameLower.contains(rq) ||
                rq.contains(nameLower) ||
                (rTokens.isNotEmpty() && rTokens.all { it in nameTokens })
        }
        return partialMatches.firstOrNull()
    }

    /**
     * Findet eine Taste intelligent:
     * 1. Exakter Name / Originalname / Slug
     * 2. CamelCase- & Präfix-normalisierter Vergleich (z. B. KEY_POWER == Power, VolumeUp == Vol+)
     * 3. Semantischer Rollen-Treffer (nur bei eindeutiger Rolle, z. B. "Power" -> POWER_TOGGLE/POWER_ON)
     */
    fun findBestMatchingSignal(buttonQuery: String, pool: List<IrSignalEntity>): IrSignalEntity? {
        if (pool.isEmpty()) return null
        val trimmed = buttonQuery.trim()
        if (trimmed.isEmpty()) return null

        val bq = trimmed.lowercase()
        val bSlug = FlipperIrParser.toSlug(trimmed)
        // 1. Exakt / Slug
        pool.firstOrNull {
            it.displayName.lowercase() == bq ||
                it.originalName.lowercase() == bq ||
                FlipperIrParser.toSlug(it.displayName) == bSlug ||
                FlipperIrParser.toSlug(it.originalName) == bSlug
        }?.let { return it }

        // 2. Normalisiert (CamelCase + IRDB-Präfix abgestreift)
        val qNorm = normalize(trimmed)
        val qStripped = stripCommonPrefixes(qNorm.split("_").filter { it.isNotEmpty() }).joinToString("_")
        pool.firstOrNull { sig ->
            val dNorm = normalize(sig.displayName)
            val oNorm = normalize(sig.originalName)
            val dStripped = stripCommonPrefixes(dNorm.split("_").filter { it.isNotEmpty() }).joinToString("_")
            val oStripped = stripCommonPrefixes(oNorm.split("_").filter { it.isNotEmpty() }).joinToString("_")
            dNorm == qNorm || oNorm == qNorm ||
                (qStripped.isNotEmpty() && (dStripped == qStripped || oStripped == qStripped))
        }?.let { return it }

        // 3. Semantischer Rollen-Fallback (nur für sichere, eindeutige Rollen)
        val queryRole = detectRoleFromName(trimmed)
        if (queryRole != SignalRole.UNKNOWN && queryRole != SignalRole.MEDIA_NAV_SAFE && queryRole != SignalRole.COLOR_CALM) {
            pool.firstOrNull { classifySignal(it).role == queryRole }?.let { return it }
            // Falls explizit "Power" gesucht wird, aber nur diskretes POWER_ON vorhanden ist (und umgekehrt)
            if (queryRole == SignalRole.POWER_TOGGLE) {
                pool.firstOrNull { classifySignal(it).role == SignalRole.POWER_ON }?.let { return it }
            }
        }

        return null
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
