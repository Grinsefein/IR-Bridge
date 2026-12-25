package com.example.util

import android.os.Build
import com.example.BuildConfig
import com.example.ir.IrHardwareInfo

data class VersionEntry(
    val version: String,
    val date: String,
    val title: String,
    val highlights: List<String>,
)

/**
 * Zentrale Semantic-Versioning-Konfiguration (MAJOR.MINOR.PATCH) und Kompatibilitätsinfos.
 * Die Versionsnummer wird direkt aus app/build.gradle.kts (BuildConfig) gelesen.
 */
object AppVersion {
    val name: String get() = BuildConfig.VERSION_NAME
    val code: Int get() = BuildConfig.VERSION_CODE
    val minSdk: Int get() = BuildConfig.MIN_SDK_VERSION
    val displayVersion: String get() = "v$name"
    val fullLabel: String get() = "v$name (Build $code)"

    private val SEMVER_REGEX = Regex("""^\d+\.\d+\.\d+(-[0-9A-Za-z.-]+)?$""")

    fun formatVersionName(major: Int, minor: Int, patch: Int): String = "$major.$minor.$patch"

    fun formatVersionCode(major: Int, minor: Int, patch: Int): Int {
        require(major >= 0 && minor in 0..99 && patch in 0..99) {
            "SemVer-Teile außerhalb des gültigen Bereichs für versionCode."
        }
        return major * 10000 + minor * 100 + patch
    }

    fun isValidSemVer(version: String): Boolean = SEMVER_REGEX.matches(version.trim())

    fun minAndroidLabel(sdk: Int = minSdk): String = when (sdk) {
        21 -> "Android 5.0 (Lollipop)"
        22 -> "Android 5.1 (Lollipop)"
        23 -> "Android 6.0 (Marshmallow)"
        24 -> "Android 7.0 (Nougat)"
        else -> "Android API $sdk"
    }

    fun s5MiniCompatibilityNote(sdk: Int = minSdk): String = when {
        sdk <= 22 -> "Kompatibel mit Galaxy S5 mini (SM-G800F/H) ab Stock-Android 5.1.1 sowie 6.0.1 & Custom-ROMs."
        sdk == 23 -> "Kompatibel mit Galaxy S5 mini (SM-G800F/H) ab offiziellem Android 6.0.1 (Marshmallow) & Custom-ROMs."
        else -> "Erfordert Android $sdk+ (z. B. LineageOS auf Galaxy S5 mini)."
    }

    fun diagnosticsText(hardwareInfo: IrHardwareInfo): String = buildString {
        appendLine("IR-Bridge $fullLabel (SemVer)")
        appendLine("Modell: ${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        appendLine("Min-SDK: API $minSdk (${minAndroidLabel()})")
        appendLine("IR-Sender: ${if (hardwareInfo.hasIrEmitter) "Vorhanden" else "Nicht erkannt"}")
        appendLine("Frequenzen: ${hardwareInfo.frequencyRangesLabel}")
    }.trim()

    const val SEMVER_EXPLANATION =
        "MAJOR: inkompatible Änderungen · MINOR: neue Funktionen · PATCH: Fehlerbehebungen & Optimierungen"

    val changelog: List<VersionEntry> = listOf(
        VersionEntry(
            version = "1.8.0",
            date = "Aktuell",
            title = "Auto-Netzwerk-Selbstheilung & gemerktes WLAN",
            highlights = listOf(
                "Automatischer Subnetz-Vergleich zwischen Handy und MQTT-Broker bei Verbindungsfehlern",
                "Iteriert durch gespeicherte WLANs – das zuletzt funktionierende WLAN wird immer zuerst probiert",
                "Optionaler Root-Fallback (su / wpa_cli / svc wifi), falls Android den WLAN-Wechsel blockiert",
                "Status-Karte im Bridge-Tab & MQTT-Telemetrie unter state/network",
            ),
        ),
        VersionEntry(
            version = "1.7.0",
            date = "Release",
            title = "Smarte MQTT-Fernverwaltung für Pläne, Routinen & Schritte",
            highlights = listOf(
                "Pläne per MQTT erstellen, importieren, ersetzen, klonen, verschieben, aktivieren & löschen",
                "Routinen & Einzelschritte per PATCH (rt/<id>/set) oder Einzelfeld-Topics exakt bearbeiten",
                "Home Assistant Plan-Subgeräte, Aktiver-Plan-Dropdown & Zufalls-Tag-Simulation per MQTT",
                "Selbstbeschreibendes Schema (state/schema), Live-Exports & Settings-/Remote-Bearbeitung",
            ),
        ),
        VersionEntry(
            version = "1.6.0",
            date = "Release",
            title = "X-Mas Plan, volle Plan-Verwaltung & .json-Export",
            highlights = listOf(
                "Exakter 12-Routinen-„X-Mas“-Plan vorimportiert (ohne Rundung/Glättung)",
                "Pläne direkt in der App erstellen, bearbeiten, Zeiten verschieben & klonen",
                "Echter Datei-Export (.json) für einzelne Pläne und Gesamt-Backups",
                "Stufenlose Jitter-, Wahrscheinlichkeits- & Pausen-Regler (exakte 1%-/1-Min.-Werte)",
            ),
        ),
        VersionEntry(
            version = "1.5.0",
            date = "Release",
            title = "Routinen-Pläne (Profile), 24h-Zeitstrahl & Zufalls-Tag",
            highlights = listOf(
                "Mehrere Zeitfenster in benannten Plänen bündeln (z. B. X-Mas, Urlaub, Alltag)",
                "Kompakter 24-Stunden-Zeitstrahl inkl. Jitter-Fenster & Wochentagsfilter",
                "Zufalls-Tag-Simulator („Tag würfeln“) für realistische Tagesvorschauen",
                "Plan-Import/-Export per JSON, Umbenennen & „Nur diesen Plan aktivieren“",
            ),
        ),
        VersionEntry(
            version = "1.4.0",
            date = "Release",
            title = "App-Einstellungen, SemVer & S5-mini-Kompatibilität",
            highlights = listOf(
                "App-Einstellungen mit Versionsanzeige, Changelog & Diagnose-Kopie",
                "Semantic Versioning (MAJOR.MINOR.PATCH) für App, MQTT & REST-API",
                "Android 6.0 (API 23) Kompatibilität für Samsung Galaxy S5 mini (SM-G800F/H)",
            ),
        ),
        VersionEntry(
            version = "1.3.0",
            date = "Release",
            title = "Routinen-JSON-Import & Befehlsübersicht",
            highlights = listOf(
                "Routinen per JSON importieren/exportieren mit Vorschau & Validierung",
                "Format-Hilfe mit allen verfügbaren Fernbedienungen & Tasten-Slugs",
            ),
        ),
        VersionEntry(
            version = "1.2.0",
            date = "Release",
            title = "Multi-Device-MQTT, S5-mini-Turbo & Zeitraffer-Test",
            highlights = listOf(
                "Hierarchische MQTT-Topics (device/remote/function) & HA Sub-Geräte",
                "Mehrstündige Routine-Verzögerungen, Zufalls-Jitter & Zeitraffer-Testmodus",
                "Sparsamer UI-Modus & geringere Hintergrundlast für ältere Smartphones",
            ),
        ),
        VersionEntry(
            version = "1.1.0",
            date = "Release",
            title = "LAN-Auto-Scan, VPN-Fix & Routinen-Vorschläge",
            highlights = listOf(
                "Automatische Suche nach Home Assistant & MQTT-Broker im WLAN",
                "Direktes WLAN-Socket-Binding (verhindert VPN-Verbindungsfehler)",
                "5-stufige Empfehlungs-Pipeline für realistische Anwesenheitsroutinen",
            ),
        ),
        VersionEntry(
            version = "1.0.0",
            date = "Initial",
            title = "Erstveröffentlichung",
            highlights = listOf(
                "Flipper Zero .ir Import (parsed & raw) mit Umbenennung & Mehrfach-Remotes",
                "Lokaler 24/7 HTTP-Bridge-Server, WakeLock & Akkuoptimierungs-Ausnahme",
            ),
        ),
    )
}
