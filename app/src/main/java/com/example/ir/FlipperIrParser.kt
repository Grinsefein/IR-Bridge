package com.example.ir

/**
 * Repräsentiert ein einzelnes Signal aus einer Flipper Zero .ir-Datei.
 */
data class ParsedIrSignal(
    val name: String,
    val type: String, // "parsed" oder "raw"
    val protocol: String? = null,
    val address: String? = null,
    val command: String? = null,
    val frequency: Int? = null,
    val dutyCycle: Float? = null,
    val rawData: String? = null,
)

data class IrImportResult(
    val signals: List<ParsedIrSignal>,
    val skippedCount: Int,
    val warning: String? = null,
)

object FlipperIrParser {

    /**
     * Beispiel-Datei (Remote6.ir), die beim ersten App-Start vorgeladen wird.
     */
    const val SAMPLE_REMOTE6_NAME = "Remote6 (LED)"
    const val SAMPLE_REMOTE6_FILE = "Remote6.ir"
    val SAMPLE_REMOTE6_CONTENT = """
        Filetype: IR signals file
        Version: 1
        #
        name: An
        type: parsed
        protocol: NECext
        address: 00 EF 00 00
        command: 03 FC 00 00
        #
        name: Aus
        type: parsed
        protocol: NECext
        address: 00 EF 00 00
        command: 02 FD 00 00
        #
        name: Fade
        type: parsed
        protocol: NECext
        address: 00 EF 00 00
        command: 13 EC 00 00
        #
        name: Hell
        type: raw
        frequency: 38000
        duty_cycle: 0.330000
        data: 214 1524 214 505 320 1029 142 8998 110 2170 298 13555 218 77797 352 2615 691
        #
        name: Dunkel
        type: parsed
        protocol: NECext
        address: 00 EF 00 00
        command: 01 FE 00 00
        #
        name: Blau
        type: parsed
        protocol: NECext
        address: 00 EF 00 00
        command: 11 EE 00 00
        #
        name: Grun
        type: parsed
        protocol: NECext
        address: 00 EF 00 00
        command: 09 F6 00 00
    """.trimIndent()

    fun parse(content: String): IrImportResult {
        val signals = mutableListOf<ParsedIrSignal>()
        var skipped = 0

        val normalized = content.removePrefix("\uFEFF").replace("\r\n", "\n").replace("\r", "\n")
        val lines = normalized.lines()

        var current = mutableMapOf<String, String>()

        fun flushCurrent() {
            if (current.isEmpty()) return
            val name = current["name"]?.trim()
            val type = current["type"]?.trim()?.lowercase()
            if (name.isNullOrEmpty() || type.isNullOrEmpty()) {
                current = mutableMapOf()
                return
            }

            when (type) {
                "parsed" -> {
                    val protocol = current["protocol"]?.trim()
                    val address = current["address"]?.trim()
                    val command = current["command"]?.trim()
                    if (!protocol.isNullOrEmpty() && !address.isNullOrEmpty() && !command.isNullOrEmpty()) {
                        signals += ParsedIrSignal(
                            name = name,
                            type = "parsed",
                            protocol = protocol,
                            address = address,
                            command = command,
                        )
                    } else {
                        skipped++
                    }
                }

                "raw" -> {
                    val frequency = current["frequency"]?.trim()?.toIntOrNull() ?: 38000
                    val dutyCycle = current["duty_cycle"]?.trim()?.toFloatOrNull() ?: 0.33f
                    val rawData = current["data"]?.trim()
                    if (!rawData.isNullOrEmpty() && parseRawInts(rawData).isNotEmpty()) {
                        signals += ParsedIrSignal(
                            name = name,
                            type = "raw",
                            frequency = frequency,
                            dutyCycle = dutyCycle,
                            rawData = rawData,
                        )
                    } else {
                        skipped++
                    }
                }

                else -> skipped++
            }
            current = mutableMapOf()
        }

        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#")) {
                flushCurrent()
                continue
            }
            val colonIdx = line.indexOf(':')
            if (colonIdx <= 0) continue
            val key = line.substring(0, colonIdx).trim().lowercase()
            val value = line.substring(colonIdx + 1).trim()

            // Header-Felder ignorieren
            if (key == "filetype" || key == "version") continue

            // Falls ein neuer name:-Block ohne # beginnt, vorherigen Block abschließen
            if (key == "name" && current.containsKey("name")) {
                flushCurrent()
            }
            current[key] = value
        }
        flushCurrent()

        val warning = when {
            signals.isEmpty() -> "Keine gültigen IR-Signale in der Datei gefunden."
            skipped > 0 -> "$skipped unvollständige Einträge wurden übersprungen."
            else -> null
        }

        return IrImportResult(signals = signals, skippedCount = skipped, warning = warning)
    }

    fun parseRawInts(rawData: String): IntArray {
        return rawData
            .split(Regex("[\\s,;]+"))
            .mapNotNull { it.toIntOrNull() }
            .filter { it > 0 }
            .toIntArray()
    }

    fun suggestAccentTag(name: String): String {
        val spaced = name
            .replace(Regex("([a-z0-9])([A-Z])"), "$1_$2")
            .lowercase()
            .replace("ä", "ae")
            .replace("ö", "oe")
            .replace("ü", "ue")
            .replace("ß", "ss")
        val tokens = spaced.split(Regex("[^a-z0-9+\\-]+")).filter { it.isNotEmpty() }.toSet()
        fun has(vararg words: String) = words.any { it in tokens }
        return when {
            has("power", "pwr", "standby", "aus", "off", "poweroff", "ausschalten", "rot", "red", "mute", "stumm") -> "red"
            has("blau", "blue", "vol+", "vol-", "volume", "lauter", "leiser", "hdmi", "source", "input", "quelle") -> "blue"
            has("grun", "gruen", "green", "play", "ok", "enter", "select") -> "green"
            has("gelb", "yellow", "hell", "heller", "warm", "warmweiss", "bright", "amber") -> "amber"
            has("an", "ein", "on", "poweron", "einschalten", "ch+", "ch-", "channel", "kanal", "prog+", "prog-") -> "teal"
            has("fade", "flash", "strobe", "smooth", "mode", "modus", "menu", "home", "smart", "netflix", "youtube") -> "violet"
            has("orange") -> "orange"
            else -> "default"
        }
    }

    fun toSlug(value: String): String {
        return value
            .lowercase()
            .replace("ä", "ae")
            .replace("ö", "oe")
            .replace("ü", "ue")
            .replace("ß", "ss")
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .ifEmpty { "signal" }
    }
}
