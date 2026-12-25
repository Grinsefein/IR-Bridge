package com.example.util

import android.content.Context
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.os.Build
import com.example.data.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.util.concurrent.TimeUnit

data class SavedWifiNetwork(
    val networkId: Int,
    val ssid: String,
    val isCurrent: Boolean = false,
    val isDisabled: Boolean = false,
    val fromRoot: Boolean = false,
)

enum class HealPhase {
    IDLE,
    HEALTHY,
    CHECKING,
    SWITCHING,
    FAILED,
}

data class NetworkHealState(
    val phase: HealPhase = HealPhase.IDLE,
    val currentSsid: String = "",
    val localIp: String = "",
    val prefixLength: Int = 24,
    val sameSubnetAsBroker: Boolean? = null,
    val rootAvailable: Boolean? = null,
    val usedRootLastRun: Boolean = false,
    val lastHealAt: Long = 0L,
    val lastMessage: String = "Noch keine Prüfung ausgeführt.",
    val attemptsLog: List<String> = emptyList(),
)

data class HealResult(
    val recovered: Boolean,
    val sameSubnet: Boolean,
    val activeSsid: String,
    val usedRoot: Boolean,
    val switchedNetwork: Boolean,
    val message: String,
)

/**
 * Automatische Netzwerk-Selbstheilung für 24/7 IR-Bridge-Geräte (z. B. Galaxy S5 mini).
 *
 * Ablauf bei Verbindungsproblemen:
 *   1. Prüfen, ob das Handy im selben Subnetz wie der MQTT-Broker ist (mit DNS-Fallback auf gemerkte Broker-IP).
 *   2. Das vom Nutzer gespeicherte oder zuletzt funktionierende Ziel-WLAN wird IMMER zuerst
 *      und bei Bedarf mehrfach versucht — auch wenn `loadSavedNetworks()` auf Android 10+ leer ist.
 *   3. Danach werden weitere gespeicherte WLANs durchgegangen.
 *   4. Erst nicht-root Android-APIs nutzen; nur wenn nötig und erlaubt auf Root (su)
 *      zurückgreifen (`wpa_cli` / `svc wifi` / `cmd wifi` mit echter ID-Auflösung).
 */
object WifiAutoHealer {

    private val healMutex = Mutex()
    private val _state = MutableStateFlow(NetworkHealState())
    val state: StateFlow<NetworkHealState> = _state.asStateFlow()

    @Volatile
    private var cachedRootAvailableTrue: Boolean = false

    @Volatile
    private var lastSameSubnetHealMs: Long = 0L

    private const val SAME_SUBNET_COOLDOWN_MS = 45_000L
    private const val MAX_CANDIDATES_PER_RUN = 8
    private const val CONNECT_WAIT_MS = 9_000L
    private const val PREFERRED_AUTO_RETRIES = 2
    private const val PREFERRED_MANUAL_RETRIES = 3

    private val SU_PATHS = listOf(
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/vendor/bin/su",
        "/su/bin/su",
        "/debug_ramdisk/su",
    )

    private val WPA_LINE_REGEX = Regex("""^\s*(\d+)\t([^\t]*)\t([^\t]*)\t(.*)$""")
    private val WPA_STATUS_SSID_REGEX = Regex("""^\s*ssid=(.+)$""", RegexOption.MULTILINE)
    private val CMD_WIFI_STATUS_SSID_REGEX = Regex("""SSID:\s*"([^"]+)"""")
    private val CMD_WIFI_LIST_LINE_REGEX = Regex("""^\s*(\d+)\s+(.+?)\s{2,}(.+)$""")
    private val XML_SSID_REGEX = Regex("""<string name="SSID">(?:&quot;|")(.*?)(?:&quot;|")</string>""")

    // ---- Reine, unit-testbare Hilfsfunktionen ----

    fun ipv4ToInt(ip: String): Int? {
        val parts = ip.trim().split(".")
        if (parts.size != 4) return null
        var result = 0
        for (part in parts) {
            if (part.isEmpty() || !part.all { it.isDigit() }) return null
            val octet = part.toIntOrNull() ?: return null
            if (octet !in 0..255) return null
            result = (result shl 8) or octet
        }
        return result
    }

    fun isSameSubnet(localIp: String?, brokerIp: String?, prefixLength: Int = 24): Boolean {
        if (localIp.isNullOrBlank() || brokerIp.isNullOrBlank()) return false
        val localInt = ipv4ToInt(localIp) ?: return false
        val brokerInt = ipv4ToInt(brokerIp) ?: return false
        val cleanPrefix = prefixLength.coerceIn(1, 32)
        val mask = if (cleanPrefix == 32) -1 else (-1 shl (32 - cleanPrefix))
        return (localInt and mask) == (brokerInt and mask)
    }

    fun subnetLabel(ip: String?, prefixLength: Int = 24): String {
        val raw = ip?.trim().orEmpty()
        val ipInt = ipv4ToInt(raw) ?: return "unbekannt"
        val cleanPrefix = prefixLength.coerceIn(1, 32)
        val mask = if (cleanPrefix == 32) -1 else (-1 shl (32 - cleanPrefix))
        val net = ipInt and mask
        return "${(net ushr 24) and 0xFF}.${(net ushr 16) and 0xFF}.${(net ushr 8) and 0xFF}.${net and 0xFF}/$cleanPrefix"
    }

    fun cleanSsid(raw: String?): String {
        val t = raw.orEmpty().trim()
        if (t.isEmpty() || t.equals("<unknown ssid>", ignoreCase = true) || t == "0x") return ""
        return t.removeSurrounding("\"").trim()
    }

    /**
     * Sicheres Single-Quoting für Shell-Argumente (verhindert Command-Injection).
     */
    fun shellSingleQuote(value: String): String {
        return "'" + value.replace("'", "'\"'\"'") + "'"
    }

    fun parseWpaCliNetworks(output: String): List<SavedWifiNetwork> {
        val result = mutableListOf<SavedWifiNetwork>()
        for (line in output.lineSequence()) {
            val match = WPA_LINE_REGEX.matchEntire(line) ?: continue
            val id = match.groupValues[1].toIntOrNull() ?: continue
            val ssid = cleanSsid(match.groupValues[2])
            if (ssid.isEmpty()) continue
            val flags = match.groupValues[4].uppercase()
            result += SavedWifiNetwork(
                networkId = id,
                ssid = ssid,
                isCurrent = flags.contains("CURRENT"),
                isDisabled = flags.contains("DISABLED"),
                fromRoot = true,
            )
        }
        return result
    }

    fun parseWpaCliStatusSsid(output: String): String {
        val match = WPA_STATUS_SSID_REGEX.find(output) ?: return ""
        return cleanSsid(match.groupValues[1])
    }

    fun parseCmdWifiStatusSsid(output: String): String {
        val match = CMD_WIFI_STATUS_SSID_REGEX.find(output) ?: return ""
        return cleanSsid(match.groupValues[1])
    }

    /**
     * Parst die Ausgabe von `cmd wifi list-networks` (Android 10+):
     * Format: `Network Id      SSID                         Security type`
     */
    fun parseCmdWifiListNetworks(output: String): List<SavedWifiNetwork> {
        val result = mutableListOf<SavedWifiNetwork>()
        for (line in output.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("Network Id", ignoreCase = true)) continue
            val match = CMD_WIFI_LIST_LINE_REGEX.matchEntire(line)
            if (match != null) {
                val id = match.groupValues[1].toIntOrNull() ?: continue
                val ssid = cleanSsid(match.groupValues[2])
                if (ssid.isNotEmpty()) {
                    result += SavedWifiNetwork(networkId = id, ssid = ssid, fromRoot = true)
                }
            }
        }
        return result
    }

    /**
     * Parst `WifiConfigStore.xml`.
     * WICHTIG: XML enthält KEINE gültige `wpa_supplicant` networkId, daher immer `-1` setzen!
     */
    fun parseWifiConfigStoreXml(xml: String): List<SavedWifiNetwork> {
        val seen = linkedSetOf<String>()
        for (match in XML_SSID_REGEX.findAll(xml)) {
            val ssid = cleanSsid(
                match.groupValues[1]
                    .replace("&amp;", "&")
                    .replace("&lt;", "<")
                    .replace("&gt;", ">")
                    .replace("&quot;", "\""),
            )
            if (ssid.isNotEmpty()) seen += ssid
        }
        return seen.map { ssid ->
            SavedWifiNetwork(networkId = -1, ssid = ssid, fromRoot = true)
        }
    }

    /**
     * Sortiert gespeicherte WLANs so, dass das gemerkte/gespeicherte Ziel-WLAN
     * IMMER als Erstes versucht wird — auch wenn [saved] leer ist oder das Gerät
     * angeblich schon im selben WLAN hängt (z. B. nach Verbindungsabbruch).
     */
    fun orderCandidates(
        saved: List<SavedWifiNetwork>,
        currentSsid: String,
        preferredSsid: String,
        preferredNetId: Int,
        includeCurrentAtEnd: Boolean = false,
        alwaysIncludePreferred: Boolean = false,
    ): List<SavedWifiNetwork> {
        val dedup = linkedMapOf<String, SavedWifiNetwork>()
        for (net in saved) {
            val key = net.ssid.lowercase().ifBlank { "#${net.networkId}" }
            val existing = dedup[key]
            val shouldReplace = existing == null ||
                (existing.networkId < 0 && net.networkId >= 0) ||
                (!existing.fromRoot && net.fromRoot && net.networkId >= 0)
            if (shouldReplace) {
                dedup[key] = net
            }
        }
        val cleanCur = cleanSsid(currentSsid)
        val cleanPref = cleanSsid(preferredSsid)

        val preferred = mutableListOf<SavedWifiNetwork>()
        val others = mutableListOf<SavedWifiNetwork>()
        val currentList = mutableListOf<SavedWifiNetwork>()

        for (net in dedup.values) {
            val isPref = (cleanPref.isNotEmpty() && net.ssid.equals(cleanPref, ignoreCase = true)) ||
                (cleanPref.isEmpty() && preferredNetId >= 0 && net.networkId == preferredNetId)
            val isCur = net.isCurrent || (cleanCur.isNotEmpty() && net.ssid.equals(cleanCur, ignoreCase = true))
            when {
                isPref && (!isCur || alwaysIncludePreferred) -> preferred += net
                isPref && isCur && includeCurrentAtEnd -> preferred += net
                isCur -> if (includeCurrentAtEnd) currentList += net
                else -> others += net
            }
        }

        // Fallback: Ziel-WLAN immer als Kandidat einfügen, auch wenn Android 10+ saved leer liefert
        if (preferred.isEmpty() && (cleanPref.isNotEmpty() || preferredNetId >= 0)) {
            val matchesCur = cleanPref.isNotEmpty() && cleanCur.equals(cleanPref, ignoreCase = true)
            if (!matchesCur || includeCurrentAtEnd || alwaysIncludePreferred) {
                preferred += SavedWifiNetwork(
                    networkId = preferredNetId,
                    ssid = cleanPref.ifEmpty { "Netzwerk #$preferredNetId" },
                    isCurrent = matchesCur,
                    fromRoot = preferredNetId < 0,
                )
            }
        }

        return (preferred + others + currentList).take(MAX_CANDIDATES_PER_RUN)
    }

    // ---- Android-/Root-Diagnose & Heilung ----

    fun hasSuBinary(): Boolean {
        if (cachedRootAvailableTrue) return true
        val existsInPaths = SU_PATHS.any { path ->
            try {
                File(path).exists()
            } catch (_: Exception) {
                false
            }
        }
        if (existsInPaths) {
            cachedRootAvailableTrue = true
            return true
        }
        // Fallback: PATH prüfen (z. B. Magisk/KernelSU/APatch)
        val pathEnv = System.getenv("PATH").orEmpty()
        val foundInEnv = pathEnv.split(":").any { dir ->
            dir.isNotBlank() && try {
                File(dir, "su").exists()
            } catch (_: Exception) {
                false
            }
        }
        if (foundInEnv) cachedRootAvailableTrue = true
        return foundInEnv
    }

    private fun detectWlanInterface(): String {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            interfaces.firstOrNull { it.isUp && it.name.startsWith("wlan") }?.name
                ?: interfaces.firstOrNull { it.name.startsWith("wlan") }?.name
                ?: "wlan0"
        } catch (_: Exception) {
            "wlan0"
        }
    }

    private fun runSu(command: String, timeoutSec: Long = 6L): Pair<Boolean, String> {
        return try {
            val proc = ProcessBuilder("su", "-c", command)
                .redirectErrorStream(true)
                .start()
            val finished = proc.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroy()
                return false to "timeout"
            }
            val output = proc.inputStream.bufferedReader().use { it.readText() }
            (proc.exitValue() == 0) to output
        } catch (e: Exception) {
            false to (e.message ?: "su error")
        }
    }

    fun getCurrentWifiSsid(context: Context, allowRootFallback: Boolean = false): String {
        val fromApi = try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            @Suppress("DEPRECATION")
            cleanSsid(wm?.connectionInfo?.ssid)
        } catch (_: Exception) {
            ""
        }
        if (fromApi.isNotEmpty()) return fromApi
        if (!allowRootFallback || !hasSuBinary()) return ""

        val iface = detectWlanInterface()
        val (wpaOk, wpaOut) = runSu("wpa_cli -i $iface status", timeoutSec = 3L)
        if (wpaOk) {
            val parsed = parseWpaCliStatusSsid(wpaOut)
            if (parsed.isNotEmpty()) return parsed
        }
        val (cmdOk, cmdOut) = runSu("cmd wifi status", timeoutSec = 3L)
        if (cmdOk) {
            val parsed = parseCmdWifiStatusSsid(cmdOut)
            if (parsed.isNotEmpty()) return parsed
        }
        return ""
    }

    @Suppress("DEPRECATION")
    private fun getCurrentWifiNetworkId(context: Context): Int {
        return try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                ?: return -1
            wm.connectionInfo?.networkId ?: -1
        } catch (_: Exception) {
            -1
        }
    }

    fun getActivePrefixLength(context: Context): Int {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return 24
            val lan = NetworkUtils.findLocalLanNetwork(context)
            if (lan != null) {
                val lp = cm.getLinkProperties(lan)
                val match = lp?.linkAddresses?.firstOrNull { it.address is Inet4Address && !it.address.isLoopbackAddress }
                if (match != null && match.prefixLength in 1..32) {
                    return match.prefixLength
                }
            }
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            @Suppress("DEPRECATION")
            val mask = wm?.dhcpInfo?.netmask ?: 0
            if (mask != 0) {
                val count = Integer.bitCount(mask)
                if (count in 1..32) return count
            }
            24
        } catch (_: Exception) {
            24
        }
    }

    fun isWifiEnabled(context: Context): Boolean {
        return try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                ?: return false
            wm.isWifiEnabled
        } catch (_: Exception) {
            false
        }
    }

    private fun isBrokerReachable(context: Context, host: String, port: Int, timeoutMs: Int = 2200): Boolean {
        val cleanHost = NetworkUtils.normalizeHost(host)
        if (cleanHost.isEmpty()) return false
        val sock = NetworkUtils.createSocketForHost(context, cleanHost)
        return try {
            sock.connect(InetSocketAddress(cleanHost, port.coerceIn(1, 65535)), timeoutMs)
            true
        } catch (_: Exception) {
            false
        } finally {
            try { sock.close() } catch (_: Exception) {}
        }
    }

    private fun resolveBrokerIpv4(host: String, fallbackIp: String = ""): String? {
        val clean = NetworkUtils.normalizeHost(host)
        if (ipv4ToInt(clean) != null) return clean
        if (clean.isNotEmpty()) {
            val resolved = try {
                InetAddress.getAllByName(clean).firstOrNull { it is Inet4Address }?.hostAddress
            } catch (_: Exception) {
                null
            }
            if (!resolved.isNullOrBlank()) return resolved
        }
        val cleanFallback = fallbackIp.trim()
        return if (ipv4ToInt(cleanFallback) != null) cleanFallback else null
    }

    /**
     * Speichert das aktuell verbundene WLAN explizit auf Nutzer-Wunsch als Zielnetzwerk
     * (funktioniert auch dann, wenn der MQTT-Broker gerade nicht verbunden oder noch leer ist).
     */
    suspend fun saveCurrentNetworkManually(
        context: Context,
        settings: AppSettings,
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val allowRoot = settings.current.useRootForNetworkHeal
        val ssid = getCurrentWifiSsid(context, allowRootFallback = allowRoot)
        val netId = getCurrentWifiNetworkId(context)
        val localIp = NetworkUtils.getLocalIpv4Address().orEmpty()
        val prefix = getActivePrefixLength(context)
        val cleanBroker = NetworkUtils.normalizeHost(settings.current.haMqttHost)
        val brokerIp = resolveBrokerIpv4(cleanBroker, settings.current.lastGoodBrokerIp)

        if (ssid.isEmpty() && netId < 0) {
            val msg = if (localIp.isEmpty()) {
                "Kein aktives WLAN verbunden – bitte erst mit dem Heimnetz verbinden."
            } else {
                "WLAN-Name nicht lesbar (Android 10+ ohne Root/Standort). IP: $localIp/$prefix"
            }
            _state.value = _state.value.copy(
                currentSsid = ssid,
                localIp = localIp,
                prefixLength = prefix,
                rootAvailable = hasSuBinary(),
                lastMessage = msg,
            )
            return@withContext false to msg
        }

        val resolvedId = if (netId >= 0) netId else lookupNetworkIdBySsid(context, ssid, allowRoot && hasSuBinary())
        settings.update { cur ->
            cur.copy(
                lastGoodWifiSsid = ssid.ifEmpty { cur.lastGoodWifiSsid },
                lastGoodWifiNetId = if (resolvedId >= 0) resolvedId else cur.lastGoodWifiNetId,
                lastGoodBrokerIp = brokerIp ?: cur.lastGoodBrokerIp,
            )
        }

        val label = ssid.ifEmpty { "Netzwerk #$resolvedId" }
        val sameSub = if (localIp.isNotEmpty() && brokerIp != null) isSameSubnet(localIp, brokerIp, prefix) else null
        val msg = "Ziel-WLAN „$label“ gespeichert – Selbstheilung verbindet sich bei Fehlern immer wieder dorthin."
        _state.value = _state.value.copy(
            phase = if (localIp.isNotEmpty()) HealPhase.HEALTHY else _state.value.phase,
            currentSsid = ssid,
            localIp = localIp,
            prefixLength = prefix,
            sameSubnetAsBroker = sameSub,
            rootAvailable = hasSuBinary(),
            lastMessage = msg,
        )
        true to msg
    }

    /**
     * Merkt sich das aktuell verbundene WLAN als funktionierendes Ziel-WLAN für den Broker.
     */
    fun rememberCurrentWorkingNetwork(
        context: Context,
        settings: AppSettings,
        brokerHost: String,
    ) {
        val ssid = getCurrentWifiSsid(context, allowRootFallback = settings.current.useRootForNetworkHeal)
        val netId = getCurrentWifiNetworkId(context)
        val localIp = NetworkUtils.getLocalIpv4Address().orEmpty()
        val prefix = getActivePrefixLength(context)
        val cleanBroker = NetworkUtils.normalizeHost(brokerHost)
        val brokerIp = resolveBrokerIpv4(cleanBroker, settings.current.lastGoodBrokerIp)
        val sameSub = if (localIp.isNotEmpty() && brokerIp != null) {
            isSameSubnet(localIp, brokerIp, prefix)
        } else null

        if (ssid.isNotEmpty() || netId >= 0) {
            settings.update { cur ->
                cur.copy(
                    lastGoodWifiSsid = ssid.ifEmpty { cur.lastGoodWifiSsid },
                    lastGoodWifiNetId = if (netId >= 0) netId else cur.lastGoodWifiNetId,
                    lastGoodBrokerIp = brokerIp ?: cleanBroker.ifEmpty { cur.lastGoodBrokerIp },
                )
            }
        }
        _state.value = _state.value.copy(
            phase = HealPhase.HEALTHY,
            currentSsid = ssid.ifEmpty { _state.value.currentSsid },
            localIp = localIp,
            prefixLength = prefix,
            sameSubnetAsBroker = sameSub,
            rootAvailable = hasSuBinary(),
            lastMessage = if (ssid.isNotEmpty()) {
                "Verbunden über „$ssid“ ($localIp/$prefix)"
            } else {
                "Verbunden ($localIp/$prefix)"
            },
        )
    }

    /**
     * Aktualisiert nur den Status-Snapshot ohne WLAN-Wechsel (z. B. beim Öffnen des Bridge-Tabs).
     */
    fun refreshSnapshot(context: Context, settings: AppSettings) {
        val localIp = NetworkUtils.getLocalIpv4Address().orEmpty()
        val prefix = getActivePrefixLength(context)
        val ssid = getCurrentWifiSsid(context, allowRootFallback = false)
        val brokerRaw = settings.current.haMqttHost
        val brokerIp = resolveBrokerIpv4(brokerRaw, settings.current.lastGoodBrokerIp)
        val sameSub = if (localIp.isNotEmpty() && brokerIp != null) {
            isSameSubnet(localIp, brokerIp, prefix)
        } else null
        _state.value = _state.value.copy(
            currentSsid = ssid.ifEmpty { if (localIp.isNotEmpty()) _state.value.currentSsid else "" },
            localIp = localIp,
            prefixLength = prefix,
            sameSubnetAsBroker = sameSub,
            rootAvailable = hasSuBinary(),
        )
    }

    /**
     * Führt die komplette Selbstheilung aus:
     *   Subnetz prüfen -> gespeichertes Ziel-WLAN IMMER zuerst (ggf. mehrfach) versuchen ->
     *   weitere gespeicherte WLANs durchgehen -> bei Erfolg funktionierendes WLAN merken.
     */
    suspend fun troubleshootAndReconnect(
        context: Context,
        settings: AppSettings,
        brokerHost: String,
        brokerPort: Int,
        manualTrigger: Boolean = false,
    ): HealResult = withContext(Dispatchers.IO) {
        healMutex.withLock {
            val cfg = settings.current
            val cleanBroker = NetworkUtils.normalizeHost(brokerHost)
            val hasSavedTarget = cfg.lastGoodWifiSsid.isNotBlank() || cfg.lastGoodWifiNetId >= 0

            if (cleanBroker.isEmpty() && !hasSavedTarget) {
                val msg = "Kein MQTT-Broker und kein Ziel-WLAN gespeichert – Selbstheilung übersprungen."
                _state.value = _state.value.copy(phase = HealPhase.IDLE, lastMessage = msg)
                return@withLock HealResult(false, false, "", false, false, msg)
            }

            val logs = mutableListOf<String>()
            var usedRoot = false
            val allowRoot = cfg.useRootForNetworkHeal && hasSuBinary()

            fun log(line: String) {
                logs += line
                _state.value = _state.value.copy(
                    phase = HealPhase.CHECKING,
                    lastMessage = line,
                    attemptsLog = logs.takeLast(8),
                )
            }

            // Schritt 0: WLAN einschalten, falls aus
            if (!isWifiEnabled(context)) {
                log("WLAN ist aus – aktiviere WLAN…")
                val enabledNonRoot = tryEnableWifiNonRoot(context)
                if (!enabledNonRoot && allowRoot) {
                    val (ok, _) = runSu("svc wifi enable")
                    if (ok) {
                        usedRoot = true
                        log("WLAN per Root (svc wifi enable) aktiviert.")
                    }
                }
                waitForLanIp(timeoutMs = 6_000L)
            }

            val curSsid = getCurrentWifiSsid(context, allowRootFallback = allowRoot)
            val localIp = NetworkUtils.getLocalIpv4Address().orEmpty()
            val prefix = getActivePrefixLength(context)
            val brokerIp = resolveBrokerIpv4(cleanBroker, cfg.lastGoodBrokerIp)
            val sameSubnet = localIp.isNotEmpty() && brokerIp != null && isSameSubnet(localIp, brokerIp, prefix)

            _state.value = _state.value.copy(
                currentSsid = curSsid,
                localIp = localIp,
                prefixLength = prefix,
                sameSubnetAsBroker = if (localIp.isNotEmpty() && brokerIp != null) sameSubnet else null,
                rootAvailable = hasSuBinary(),
            )

            // Schritt 1: Bereits im richtigen Subnetz? (Oder Broker leer & schon im Ziel-WLAN)
            if (cleanBroker.isEmpty() && hasSavedTarget) {
                val alreadyOnTarget = curSsid.isNotEmpty() &&
                    cfg.lastGoodWifiSsid.isNotBlank() &&
                    curSsid.equals(cfg.lastGoodWifiSsid, ignoreCase = true)
                if (alreadyOnTarget && localIp.isNotEmpty()) {
                    val msg = "Alles OK: bereits im Ziel-WLAN „$curSsid“ ($localIp/$prefix)."
                    _state.value = _state.value.copy(
                        phase = HealPhase.HEALTHY,
                        lastHealAt = System.currentTimeMillis(),
                        lastMessage = msg,
                        attemptsLog = logs.takeLast(8),
                    )
                    return@withLock HealResult(true, true, curSsid, usedRoot, false, msg)
                }
                log("Verbinde zu Ziel-WLAN „${cfg.lastGoodWifiSsid.ifBlank { "#${cfg.lastGoodWifiNetId}" }}“…")
            } else if (sameSubnet) {
                if (isBrokerReachable(context, cleanBroker, brokerPort)) {
                    rememberCurrentWorkingNetwork(context, settings, cleanBroker)
                    val msg = "Alles OK: im Broker-Subnetz (${subnetLabel(localIp, prefix)}) über „${curSsid.ifBlank { "LAN" }}“."
                    _state.value = _state.value.copy(
                        phase = HealPhase.HEALTHY,
                        usedRootLastRun = usedRoot,
                        lastHealAt = System.currentTimeMillis(),
                        lastMessage = msg,
                        attemptsLog = logs.takeLast(8),
                    )
                    return@withLock HealResult(true, true, curSsid, usedRoot, false, msg)
                }

                val now = System.currentTimeMillis()
                if (!manualTrigger && !hasSavedTarget && (now - lastSameSubnetHealMs) < SAME_SUBNET_COOLDOWN_MS) {
                    val msg = "Im richtigen Subnetz (${subnetLabel(localIp, prefix)}), aber Broker $cleanBroker:$brokerPort antwortet nicht."
                    _state.value = _state.value.copy(phase = HealPhase.FAILED, lastMessage = msg)
                    return@withLock HealResult(false, true, curSsid, usedRoot, false, msg)
                }
                if (!manualTrigger && hasSavedTarget &&
                    curSsid.equals(cfg.lastGoodWifiSsid, ignoreCase = true) &&
                    (now - lastSameSubnetHealMs) < SAME_SUBNET_COOLDOWN_MS
                ) {
                    val msg = "Im Ziel-WLAN „$curSsid“, aber Broker $cleanBroker:$brokerPort antwortet noch nicht (nächster Versuch folgt)."
                    _state.value = _state.value.copy(phase = HealPhase.FAILED, lastMessage = msg)
                    return@withLock HealResult(false, true, curSsid, usedRoot, false, msg)
                }
                lastSameSubnetHealMs = now
                log("Gleiches Subnetz (${subnetLabel(localIp, prefix)}), Broker antwortet nicht – versuche Neuverbindung…")
            } else {
                log(
                    if (localIp.isEmpty()) "Keine lokale WLAN-IP – verbinde zu Ziel-WLAN…"
                    else "Falsches Subnetz: Gerät=${subnetLabel(localIp, prefix)} vs. Broker=${subnetLabel(brokerIp ?: cleanBroker, prefix)}!",
                )
            }

            // Schritt 2: Gespeicherte WLANs sammeln — Ziel-WLAN wird dabei IMMER zuerst eingereiht!
            val saved = loadSavedNetworks(context, allowRoot) { usedRoot = true }
            val candidates = orderCandidates(
                saved = saved,
                currentSsid = curSsid,
                preferredSsid = cfg.lastGoodWifiSsid,
                preferredNetId = cfg.lastGoodWifiNetId,
                includeCurrentAtEnd = sameSubnet || localIp.isEmpty(),
                alwaysIncludePreferred = true,
            )

            if (candidates.isEmpty()) {
                val hint = when {
                    saved.isEmpty() && !hasSuBinary() ->
                        "Kein Ziel-WLAN gespeichert und gespeicherte WLANs auf Android 10+ ohne Root nicht lesbar. Tippe oben auf Speichern."
                    saved.isEmpty() && !cfg.useRootForNetworkHeal ->
                        "Root-Hilfe ist deaktiviert – bitte in den Einstellungen aktivieren."
                    else ->
                        "Kein alternatives gespeichertes WLAN gefunden (aktuell: „${curSsid.ifBlank { "keins" }}“)."
                }
                log(hint)
                _state.value = _state.value.copy(
                    phase = HealPhase.FAILED,
                    usedRootLastRun = usedRoot,
                    lastHealAt = System.currentTimeMillis(),
                    lastMessage = hint,
                    attemptsLog = logs.takeLast(8),
                )
                return@withLock HealResult(false, sameSubnet, curSsid, usedRoot, false, hint)
            }

            val prefSuffix = if (cfg.lastGoodWifiSsid.isNotBlank()) " (zuerst „${cfg.lastGoodWifiSsid}“)" else ""
            log("Teste ${candidates.size} WLAN(s)$prefSuffix…")

            val maxPreferredAttempts = if (manualTrigger) PREFERRED_MANUAL_RETRIES else PREFERRED_AUTO_RETRIES

            // Schritt 3: Kandidaten der Reihe nach verbinden & testen (Ziel-WLAN mehrfach probieren!)
            for (cand in candidates) {
                val isPreferred = (cfg.lastGoodWifiSsid.isNotBlank() && cand.ssid.equals(cfg.lastGoodWifiSsid, ignoreCase = true)) ||
                    (cfg.lastGoodWifiSsid.isBlank() && cfg.lastGoodWifiNetId >= 0 && cand.networkId == cfg.lastGoodWifiNetId)
                val attempts = if (isPreferred) maxPreferredAttempts else 1

                for (attempt in 1..attempts) {
                    val attemptLabel = if (attempts > 1) " (Versuch $attempt/$attempts)" else ""
                    _state.value = _state.value.copy(
                        phase = HealPhase.SWITCHING,
                        lastMessage = "Wechsle zu „${cand.ssid}“$attemptLabel…",
                        attemptsLog = logs.takeLast(8),
                    )
                    val (switched, rootForSwitch) = switchToNetwork(context, cand, allowRoot)
                    if (rootForSwitch) usedRoot = true
                    if (!switched) {
                        logs += "× „${cand.ssid}“$attemptLabel: Wechsel nicht möglich."
                        if (attempt < attempts) delay(1_500L)
                        continue
                    }

                    val newIp = waitForLanIp(timeoutMs = CONNECT_WAIT_MS)
                    val newPrefix = getActivePrefixLength(context)
                    val actualSsid = getCurrentWifiSsid(context, allowRootFallback = allowRoot).ifBlank { cand.ssid }

                    if (newIp == null) {
                        logs += "× „${cand.ssid}“$attemptLabel: keine IP erhalten."
                        if (attempt < attempts) delay(1_500L)
                        continue
                    }

                    // Ohne konfigurierten Broker genügt die erfolgreiche Verbindung ins Ziel-WLAN
                    if (cleanBroker.isEmpty()) {
                        val actualId = getCurrentWifiNetworkId(context).takeIf { it >= 0 } ?: cand.networkId
                        if (!hasSavedTarget || isPreferred) {
                            settings.update { cur ->
                                cur.copy(
                                    lastGoodWifiSsid = actualSsid,
                                    lastGoodWifiNetId = if (actualId >= 0) actualId else cur.lastGoodWifiNetId,
                                )
                            }
                        }
                        val okMsg = "Verbunden mit Ziel-WLAN „$actualSsid“ ($newIp/$newPrefix)${if (usedRoot) " · Root" else ""}."
                        logs += "✓ $okMsg"
                        _state.value = _state.value.copy(
                            phase = HealPhase.HEALTHY,
                            currentSsid = actualSsid,
                            localIp = newIp,
                            prefixLength = newPrefix,
                            sameSubnetAsBroker = null,
                            usedRootLastRun = usedRoot,
                            lastHealAt = System.currentTimeMillis(),
                            lastMessage = okMsg,
                            attemptsLog = logs.takeLast(8),
                        )
                        return@withLock HealResult(true, true, actualSsid, usedRoot, true, okMsg)
                    }

                    val resolvedIp = resolveBrokerIpv4(cleanBroker, cfg.lastGoodBrokerIp)
                    val nowSameSub = resolvedIp != null && isSameSubnet(newIp, resolvedIp, newPrefix)
                    if (!nowSameSub) {
                        logs += "× „$actualSsid“$attemptLabel: falsches Subnetz (${subnetLabel(newIp, newPrefix)})."
                        if (attempt < attempts) delay(1_200L)
                        continue
                    }

                    if (isBrokerReachable(context, cleanBroker, brokerPort, timeoutMs = 3_000)) {
                        val actualId = getCurrentWifiNetworkId(context).takeIf { it >= 0 } ?: cand.networkId
                        settings.update { cur ->
                            cur.copy(
                                lastGoodWifiSsid = actualSsid,
                                lastGoodWifiNetId = if (actualId >= 0) actualId else cur.lastGoodWifiNetId,
                                lastGoodBrokerIp = resolvedIp,
                            )
                        }
                        val okMsg = "Wiederverbunden über „$actualSsid“ ($newIp/$newPrefix)${if (usedRoot) " · Root" else ""} – WLAN gemerkt!"
                        logs += "✓ $okMsg"
                        _state.value = _state.value.copy(
                            phase = HealPhase.HEALTHY,
                            currentSsid = actualSsid,
                            localIp = newIp,
                            prefixLength = newPrefix,
                            sameSubnetAsBroker = true,
                            usedRootLastRun = usedRoot,
                            lastHealAt = System.currentTimeMillis(),
                            lastMessage = okMsg,
                            attemptsLog = logs.takeLast(8),
                        )
                        return@withLock HealResult(true, true, actualSsid, usedRoot, true, okMsg)
                    } else {
                        logs += "× „$actualSsid“$attemptLabel: Subnetz passt ($newIp), Broker Port $brokerPort nicht erreichbar."
                        if (attempt < attempts) delay(1_500L)
                    }
                }
            }

            val finalMsg = if (cleanBroker.isEmpty()) {
                "Selbstheilung beendet: Ziel-WLAN „${cfg.lastGoodWifiSsid.ifBlank { "#${cfg.lastGoodWifiNetId}" }}“ nicht erreichbar."
            } else {
                "Selbstheilung beendet: kein WLAN erreichte $cleanBroker:$brokerPort (versucht es automatisch erneut)."
            }
            _state.value = _state.value.copy(
                phase = HealPhase.FAILED,
                currentSsid = getCurrentWifiSsid(context, allowRootFallback = allowRoot),
                localIp = NetworkUtils.getLocalIpv4Address().orEmpty(),
                prefixLength = getActivePrefixLength(context),
                usedRootLastRun = usedRoot,
                lastHealAt = System.currentTimeMillis(),
                lastMessage = finalMsg,
                attemptsLog = logs.takeLast(8),
            )
            HealResult(false, sameSubnet, getCurrentWifiSsid(context, allowRootFallback = false), usedRoot, false, finalMsg)
        }
    }

    private fun tryEnableWifiNonRoot(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return false
        return try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                ?: return false
            @Suppress("DEPRECATION")
            wm.setWifiEnabled(true)
        } catch (_: Exception) {
            false
        }
    }

    private fun lookupNetworkIdBySsid(context: Context, ssid: String, allowRoot: Boolean): Int {
        if (ssid.isBlank()) return -1
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            try {
                val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                @Suppress("DEPRECATION")
                val match = wm?.configuredNetworks.orEmpty().firstOrNull {
                    cleanSsid(it.SSID).equals(ssid, ignoreCase = true)
                }
                if (match != null && match.networkId >= 0) return match.networkId
            } catch (_: Exception) {
            }
        }
        if (!allowRoot) return -1
        val iface = detectWlanInterface()
        val (wpaOk, wpaOut) = runSu("wpa_cli -i $iface list_networks")
        if (wpaOk) {
            parseWpaCliNetworks(wpaOut)
                .firstOrNull { it.ssid.equals(ssid, ignoreCase = true) }
                ?.networkId?.takeIf { it >= 0 }?.let { return it }
        }
        val (cmdOk, cmdOut) = runSu("cmd wifi list-networks")
        if (cmdOk) {
            parseCmdWifiListNetworks(cmdOut)
                .firstOrNull { it.ssid.equals(ssid, ignoreCase = true) }
                ?.networkId?.takeIf { it >= 0 }?.let { return it }
        }
        return -1
    }

    private fun loadSavedNetworks(
        context: Context,
        allowRoot: Boolean,
        onRootUsed: () -> Unit,
    ): List<SavedWifiNetwork> {
        // 1. Erst reguläre Android-API (funktioniert auf S5 mini / Android 6–9 ohne Root!)
        val nonRoot = try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                @Suppress("DEPRECATION")
                wm?.configuredNetworks.orEmpty().mapNotNull { wc ->
                    val ssid = cleanSsid(wc.SSID)
                    if (ssid.isEmpty()) null
                    else SavedWifiNetwork(
                        networkId = wc.networkId,
                        ssid = ssid,
                        isCurrent = wc.status == android.net.wifi.WifiConfiguration.Status.CURRENT,
                        isDisabled = wc.status == android.net.wifi.WifiConfiguration.Status.DISABLED,
                        fromRoot = false,
                    )
                }
            } else {
                emptyList()
            }
        } catch (_: Exception) {
            emptyList()
        }

        if (nonRoot.isNotEmpty() || !allowRoot) return nonRoot

        // 2. Root-Fallback: wpa_cli -> cmd wifi list-networks -> WifiConfigStore.xml
        val iface = detectWlanInterface()
        val (wpaOk, wpaOut) = runSu("wpa_cli -i $iface list_networks")
        if (wpaOk) {
            val parsed = parseWpaCliNetworks(wpaOut)
            if (parsed.isNotEmpty()) {
                onRootUsed()
                return parsed
            }
        }

        val (cmdOk, cmdOut) = runSu("cmd wifi list-networks")
        if (cmdOk) {
            val parsed = parseCmdWifiListNetworks(cmdOut)
            if (parsed.isNotEmpty()) {
                onRootUsed()
                return parsed
            }
        }

        val xmlPaths = listOf(
            "/data/misc/apexdata/com.android.wifi/WifiConfigStore.xml",
            "/data/misc/wifi/WifiConfigStore.xml",
        )
        for (path in xmlPaths) {
            val (ok, xmlOut) = runSu("cat $path")
            if (ok && xmlOut.contains("<string name=\"SSID\">")) {
                val parsed = parseWifiConfigStoreXml(xmlOut)
                if (parsed.isNotEmpty()) {
                    onRootUsed()
                    return parsed
                }
            }
        }
        return emptyList()
    }

    private fun switchToNetwork(
        context: Context,
        target: SavedWifiNetwork,
        allowRoot: Boolean,
    ): Pair<Boolean, Boolean> {
        // 1. Erst Non-Root (Android 6–9) — immer echte ID per SSID auflösen & disconnect() vorher aufrufen!
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            try {
                val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                if (wm != null) {
                    @Suppress("DEPRECATION")
                    val resolvedId = if (target.ssid.isNotBlank()) {
                        wm.configuredNetworks.orEmpty().firstOrNull {
                            cleanSsid(it.SSID).equals(target.ssid, ignoreCase = true)
                        }?.networkId ?: target.networkId
                    } else target.networkId

                    if (resolvedId >= 0) {
                        @Suppress("DEPRECATION")
                        wm.disconnect()
                        @Suppress("DEPRECATION")
                        val enabled = wm.enableNetwork(resolvedId, true)
                        @Suppress("DEPRECATION")
                        val reconnected = wm.reconnect()
                        if (enabled || reconnected) return true to false
                    }
                }
            } catch (_: Exception) {
            }
        }

        if (!allowRoot) return false to false

        val iface = detectWlanInterface()
        // 2. Root-Wechsel: Echte networkId aus wpa_cli holen (nie blinde XML-Indices nutzen!)
        val wpaId = run {
            val (listOk, listOut) = runSu("wpa_cli -i $iface list_networks")
            if (listOk) {
                val nets = parseWpaCliNetworks(listOut)
                if (target.ssid.isNotBlank()) {
                    nets.firstOrNull { it.ssid.equals(target.ssid, ignoreCase = true) }?.networkId ?: -1
                } else {
                    nets.firstOrNull { it.networkId == target.networkId }?.networkId ?: -1
                }
            } else -1
        }
        if (wpaId >= 0) {
            val (ok, _) = runSu(
                "svc wifi enable; wpa_cli -i $iface enable_network $wpaId && wpa_cli -i $iface select_network $wpaId && wpa_cli -i $iface reconnect"
            )
            if (ok) return true to true
        }

        // 3. Root-Fallback für Android 10+: `cmd wifi list-networks` parsen & verbinden
        val cmdId = run {
            val (listOk, listOut) = runSu("cmd wifi list-networks")
            if (listOk) {
                val nets = parseCmdWifiListNetworks(listOut)
                if (target.ssid.isNotBlank()) {
                    nets.firstOrNull { it.ssid.equals(target.ssid, ignoreCase = true) }?.networkId ?: -1
                } else {
                    nets.firstOrNull { it.networkId == target.networkId }?.networkId ?: -1
                }
            } else -1
        }
        if (cmdId >= 0) {
            val (enOk, _) = runSu("svc wifi enable; cmd wifi enable-network $cmdId")
            if (enOk) return true to true
        }

        return false to false
    }

    private suspend fun waitForLanIp(timeoutMs: Long): String? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val ip = NetworkUtils.getLocalIpv4Address()
            if (!ip.isNullOrBlank()) return ip
            delay(500L)
        }
        return null
    }
}
