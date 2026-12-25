package com.example.util

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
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
 *   1. Prüfen, ob das Handy im selben Subnetz wie der MQTT-Broker ist.
 *   2. Falls WLAN aus oder falsches Subnetz: gespeicherte WLANs durchgehen —
 *      das zuletzt erfolgreich gemerkte WLAN wird dabei immer ZUERST probiert.
 *   3. Erst nicht-root Android-APIs nutzen; nur wenn nötig und erlaubt auf Root (su)
 *      zurückgreifen (`wpa_cli` / `svc wifi` / `cmd wifi`).
 *   4. Sobald der Broker wieder erreichbar ist, dieses WLAN dauerhaft merken.
 */
object WifiAutoHealer {

    private val healMutex = Mutex()
    private val _state = MutableStateFlow(NetworkHealState())
    val state: StateFlow<NetworkHealState> = _state.asStateFlow()

    @Volatile
    private var cachedRootCheck: Boolean? = null

    @Volatile
    private var lastSameSubnetHealMs: Long = 0L

    private const val SAME_SUBNET_COOLDOWN_MS = 120_000L
    private const val MAX_CANDIDATES_PER_RUN = 8
    private const val CONNECT_WAIT_MS = 8_500L

    private val SU_PATHS = listOf(
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/vendor/bin/su",
        "/su/bin/su",
    )

    private val WPA_LINE_REGEX = Regex("""^\s*(\d+)\t([^\t]*)\t([^\t]*)\t(.*)$""")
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
        if (t.isEmpty() || t == "<unknown ssid>" || t == "0x") return ""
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
        return seen.mapIndexed { idx, ssid ->
            SavedWifiNetwork(networkId = idx, ssid = ssid, fromRoot = true)
        }
    }

    /**
     * Sortiert gespeicherte WLANs so, dass das zuletzt funktionierende WLAN
     * (gemerkt nach SSID oder networkId) IMMER als Erstes versucht wird.
     */
    fun orderCandidates(
        saved: List<SavedWifiNetwork>,
        currentSsid: String,
        preferredSsid: String,
        preferredNetId: Int,
        includeCurrentAtEnd: Boolean = false,
    ): List<SavedWifiNetwork> {
        val dedup = linkedMapOf<String, SavedWifiNetwork>()
        for (net in saved) {
            val key = net.ssid.ifBlank { "#${net.networkId}" }
            val existing = dedup[key]
            if (existing == null || (!existing.fromRoot && net.fromRoot)) {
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
                (preferredNetId >= 0 && net.networkId == preferredNetId)
            val isCur = net.isCurrent || (cleanCur.isNotEmpty() && net.ssid.equals(cleanCur, ignoreCase = true))
            when {
                isPref && !isCur -> preferred += net
                isPref && isCur && includeCurrentAtEnd -> preferred += net
                isCur -> if (includeCurrentAtEnd) currentList += net
                else -> others += net
            }
        }
        return (preferred + others + currentList).take(MAX_CANDIDATES_PER_RUN)
    }

    // ---- Android-/Root-Diagnose & Heilung ----

    fun hasSuBinary(): Boolean {
        cachedRootCheck?.let { return it }
        val exists = SU_PATHS.any { path ->
            try {
                File(path).exists()
            } catch (_: Exception) {
                false
            }
        }
        cachedRootCheck = exists
        return exists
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

    fun getCurrentWifiSsid(context: Context): String {
        return try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                ?: return ""
            @Suppress("DEPRECATION")
            cleanSsid(wm.connectionInfo?.ssid)
        } catch (_: Exception) {
            ""
        }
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

    private fun resolveBrokerIpv4(host: String): String? {
        val clean = NetworkUtils.normalizeHost(host)
        if (ipv4ToInt(clean) != null) return clean
        if (clean.isEmpty()) return null
        return try {
            InetAddress.getAllByName(clean).firstOrNull { it is Inet4Address }?.hostAddress
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Merkt sich das aktuell verbundene WLAN als funktionierendes Ziel-WLAN für den Broker.
     */
    fun rememberCurrentWorkingNetwork(
        context: Context,
        settings: AppSettings,
        brokerHost: String,
    ) {
        val ssid = getCurrentWifiSsid(context)
        val netId = getCurrentWifiNetworkId(context)
        val localIp = NetworkUtils.getLocalIpv4Address().orEmpty()
        val prefix = getActivePrefixLength(context)
        val cleanBroker = NetworkUtils.normalizeHost(brokerHost)
        val brokerIp = resolveBrokerIpv4(cleanBroker)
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
            currentSsid = ssid,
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
        val ssid = getCurrentWifiSsid(context)
        val brokerRaw = settings.current.haMqttHost
        val sameSub = if (localIp.isNotEmpty() && brokerRaw.isNotBlank() && ipv4ToInt(NetworkUtils.normalizeHost(brokerRaw)) != null) {
            isSameSubnet(localIp, NetworkUtils.normalizeHost(brokerRaw), prefix)
        } else null
        _state.value = _state.value.copy(
            currentSsid = ssid,
            localIp = localIp,
            prefixLength = prefix,
            sameSubnetAsBroker = sameSub,
            rootAvailable = hasSuBinary(),
        )
    }

    /**
     * Führt die komplette Selbstheilung aus:
     *   Subnetz prüfen -> ggf. gespeicherte WLANs (gemerktes zuerst!) durchprobieren ->
     *   bei Erfolg funktionierendes WLAN merken.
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
            if (cleanBroker.isEmpty()) {
                val msg = "Kein MQTT-Broker eingetragen – Selbstheilung übersprungen."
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

            val curSsid = getCurrentWifiSsid(context)
            val localIp = NetworkUtils.getLocalIpv4Address().orEmpty()
            val prefix = getActivePrefixLength(context)
            val brokerIp = resolveBrokerIpv4(cleanBroker)
            val sameSubnet = localIp.isNotEmpty() && brokerIp != null && isSameSubnet(localIp, brokerIp, prefix)

            _state.value = _state.value.copy(
                currentSsid = curSsid,
                localIp = localIp,
                prefixLength = prefix,
                sameSubnetAsBroker = if (localIp.isNotEmpty() && brokerIp != null) sameSubnet else null,
                rootAvailable = hasSuBinary(),
            )

            // Schritt 1: Bereits im richtigen Subnetz?
            if (sameSubnet) {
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

                // Cooldown im selben Subnetz, damit bei abgeschaltetem Broker kein WLAN-Flapping entsteht
                val now = System.currentTimeMillis()
                if (!manualTrigger && (now - lastSameSubnetHealMs) < SAME_SUBNET_COOLDOWN_MS) {
                    val msg = "Im richtigen Subnetz (${subnetLabel(localIp, prefix)}), aber Broker $cleanBroker:$brokerPort antwortet nicht."
                    _state.value = _state.value.copy(phase = HealPhase.FAILED, lastMessage = msg)
                    return@withLock HealResult(false, true, curSsid, usedRoot, false, msg)
                }
                lastSameSubnetHealMs = now
                log("Gleiches Subnetz (${subnetLabel(localIp, prefix)}), Broker antwortet nicht – prüfe gespeicherte WLANs…")
            } else {
                log(
                    if (localIp.isEmpty()) "Keine lokale WLAN-IP – suche gespeichertes WLAN…"
                    else "Falsches Subnetz: Gerät=${subnetLabel(localIp, prefix)} vs. Broker=${subnetLabel(brokerIp ?: cleanBroker, prefix)}!",
                )
            }

            // Schritt 2: Gespeicherte WLANs sammeln (Non-Root zuerst, Root nur als Fallback)
            val saved = loadSavedNetworks(context, allowRoot) { usedRoot = true }
            val candidates = orderCandidates(
                saved = saved,
                currentSsid = curSsid,
                preferredSsid = cfg.lastGoodWifiSsid,
                preferredNetId = cfg.lastGoodWifiNetId,
                includeCurrentAtEnd = sameSubnet,
            )

            if (candidates.isEmpty()) {
                val hint = when {
                    saved.isEmpty() && !hasSuBinary() ->
                        "Keine gespeicherten WLANs lesbar (Android 10+ ohne Root blockiert den Zugriff)."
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

            log("Teste ${candidates.size} gespeicherte WLAN(s)" + if (cfg.lastGoodWifiSsid.isNotBlank()) " (zuerst „${cfg.lastGoodWifiSsid}“)" else "" + "…")

            // Schritt 3: Kandidaten der Reihe nach verbinden & testen
            for (cand in candidates) {
                _state.value = _state.value.copy(
                    phase = HealPhase.SWITCHING,
                    lastMessage = "Wechsle zu „${cand.ssid}“…",
                    attemptsLog = logs.takeLast(8),
                )
                val (switched, rootForSwitch) = switchToNetwork(context, cand, allowRoot)
                if (rootForSwitch) usedRoot = true
                if (!switched) {
                    logs += "× „${cand.ssid}“: Wechsel nicht möglich."
                    continue
                }

                val newIp = waitForLanIp(timeoutMs = CONNECT_WAIT_MS)
                val newPrefix = getActivePrefixLength(context)
                val resolvedIp = resolveBrokerIpv4(cleanBroker)
                val nowSameSub = newIp != null && resolvedIp != null && isSameSubnet(newIp, resolvedIp, newPrefix)

                if (newIp == null) {
                    logs += "× „${cand.ssid}“: keine IP erhalten."
                    continue
                }
                if (!nowSameSub) {
                    logs += "× „${cand.ssid}“: falsches Subnetz (${subnetLabel(newIp, newPrefix)})."
                    continue
                }

                if (isBrokerReachable(context, cleanBroker, brokerPort, timeoutMs = 3_000)) {
                    // Erfolg! Netzwerk dauerhaft merken.
                    val actualSsid = getCurrentWifiSsid(context).ifBlank { cand.ssid }
                    val actualId = getCurrentWifiNetworkId(context).takeIf { it >= 0 } ?: cand.networkId
                    settings.update { cur ->
                        cur.copy(
                            lastGoodWifiSsid = actualSsid,
                            lastGoodWifiNetId = actualId,
                            lastGoodBrokerIp = resolvedIp ?: cleanBroker,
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
                    logs += "× „${cand.ssid}“: Subnetz passt ($newIp), Broker port $brokerPort nicht erreichbar."
                }
            }

            val finalMsg = "Selbstheilung beendet: kein gespeichertes WLAN erreichte $cleanBroker:$brokerPort."
            _state.value = _state.value.copy(
                phase = HealPhase.FAILED,
                currentSsid = getCurrentWifiSsid(context),
                localIp = NetworkUtils.getLocalIpv4Address().orEmpty(),
                prefixLength = getActivePrefixLength(context),
                usedRootLastRun = usedRoot,
                lastHealAt = System.currentTimeMillis(),
                lastMessage = finalMsg,
                attemptsLog = logs.takeLast(8),
            )
            HealResult(false, sameSubnet, getCurrentWifiSsid(context), usedRoot, false, finalMsg)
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

        // 2. Root-Fallback (nur wenn nötig!): wpa_cli -> WifiConfigStore.xml
        val (wpaOk, wpaOut) = runSu("wpa_cli -i wlan0 list_networks")
        if (wpaOk) {
            val parsed = parseWpaCliNetworks(wpaOut)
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
        // 1. Erst Non-Root (Android 6–9)
        if (!target.fromRoot && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && target.networkId >= 0) {
            try {
                val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                if (wm != null) {
                    @Suppress("DEPRECATION")
                    val enabled = wm.enableNetwork(target.networkId, true)
                    @Suppress("DEPRECATION")
                    wm.reconnect()
                    if (enabled) return true to false
                }
            } catch (_: Exception) {
            }
        }

        if (!allowRoot) return false to false

        // 2. Root-Wechsel: wpa_cli select_network (sehr zuverlässig auf S5 mini & LineageOS)
        val resolvedId = if (target.networkId >= 0) {
            target.networkId
        } else {
            val (listOk, listOut) = runSu("wpa_cli -i wlan0 list_networks")
            if (listOk) {
                parseWpaCliNetworks(listOut)
                    .firstOrNull { it.ssid.equals(target.ssid, ignoreCase = true) }
                    ?.networkId ?: -1
            } else -1
        }
        if (resolvedId >= 0) {
            val (ok, _) = runSu("wpa_cli -i wlan0 enable_network $resolvedId && wpa_cli -i wlan0 select_network $resolvedId && wpa_cli -i wlan0 reconnect")
            if (ok) return true to true
        }

        // 3. Fallback für Android 10+ (cmd wifi mit gespeicherter ID / SSID)
        if (target.ssid.isNotBlank()) {
            val quoted = shellSingleQuote(target.ssid)
            val (ok, _) = runSu("svc wifi enable && cmd wifi list-networks | grep -F -- $quoted")
            if (ok && resolvedId >= 0) {
                val (enOk, _) = runSu("cmd wifi enable-network $resolvedId")
                if (enOk) return true to true
            }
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
