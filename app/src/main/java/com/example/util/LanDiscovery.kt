package com.example.util

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger

enum class DiscoveredServiceType(val labelDe: String) {
    HOME_ASSISTANT("Home Assistant"),
    MQTT_BROKER("MQTT-Broker"),
}

data class DiscoveredServer(
    val host: String,
    val port: Int,
    val type: DiscoveredServiceType,
    val detail: String,
)

data class LanScanState(
    val scanning: Boolean = false,
    val progressPercent: Int = 0,
    val scannedSubnet: String? = null,
    val servers: List<DiscoveredServer> = emptyList(),
    val statusText: String? = null,
)

/**
 * Schneller, leichtgewichtiger LAN-Scanner für Home Assistant (Port 8123)
 * und MQTT-Broker (Port 1883). Nutzt WLAN-Socket-Binding (umgeht VPN-Tunnel wie 10.2.0.2).
 */
object LanDiscovery {

    private val KNOWN_HOSTNAMES = listOf(
        "homeassistant.local",
        "homeassistant",
        "hassio.local",
        "mqtt.local",
    )

    suspend fun scanLocalNetwork(
        context: Context,
        onUpdate: (LanScanState) -> Unit,
    ): List<DiscoveredServer> = withContext(Dispatchers.IO) {
        val localIp = NetworkUtils.getLocalIpv4Address()
        val subnetPrefix = localIp?.substringBeforeLast('.')?.takeIf { it.count { c -> c == '.' } == 2 }
        val vpnHint = if (NetworkUtils.isVpnActive(context)) " (WLAN direkt)" else ""

        val found = mutableListOf<DiscoveredServer>()
        val foundLock = Any()

        fun addFound(item: DiscoveredServer) {
            synchronized(foundLock) {
                val duplicate = found.any { it.host == item.host && it.port == item.port && it.type == item.type }
                if (!duplicate) {
                    found.add(item)
                    onUpdate(
                        LanScanState(
                            scanning = true,
                            progressPercent = 0,
                            scannedSubnet = subnetPrefix?.let { "$it.0/24" },
                            servers = found.toList(),
                            statusText = "${found.size} Server gefunden…$vpnHint",
                        )
                    )
                }
            }
        }

        onUpdate(
            LanScanState(
                scanning = true,
                progressPercent = 2,
                scannedSubnet = subnetPrefix?.let { "$it.0/24" },
                servers = emptyList(),
                statusText = "Suche bekannte Hostnamen…$vpnHint",
            )
        )

        // 1. Schnelle Hostname-Prüfung (homeassistant.local, hassio.local, ...)
        coroutineScope {
            KNOWN_HOSTNAMES.map { host ->
                async {
                    probeHost(context, host, timeoutMs = 450).forEach { addFound(it) }
                }
            }.awaitAll()
        }

        // 2. Paralleler /24 Subnetz-Scan (begrenzte Parallelität für alte Geräte)
        if (subnetPrefix != null) {
            val hosts = (1..254).map { "$subnetPrefix.$it" }
            val completed = AtomicInteger(0)
            val semaphore = Semaphore(28)

            coroutineScope {
                hosts.map { ip ->
                    async {
                        semaphore.withPermit {
                            val hits = probeHost(context, ip, timeoutMs = 240)
                            hits.forEach { addFound(it) }
                            val done = completed.incrementAndGet()
                            if (done % 12 == 0 || done == hosts.size) {
                                val pct = 10 + (done * 90 / hosts.size)
                                val snapshot = synchronized(foundLock) { found.toList() }
                                onUpdate(
                                    LanScanState(
                                        scanning = true,
                                        progressPercent = pct.coerceIn(0, 99),
                                        scannedSubnet = "$subnetPrefix.0/24",
                                        servers = snapshot,
                                        statusText = "Scanne $subnetPrefix.x ($pct%)$vpnHint",
                                    )
                                )
                            }
                        }
                    }
                }.awaitAll()
            }
        }

        val finalList = synchronized(foundLock) {
            found.sortedWith(compareBy({ it.type.ordinal }, { it.host }))
        }
        val summary = when {
            subnetPrefix == null && finalList.isEmpty() ->
                "Kein lokales WLAN-Subnetz erkannt. Bitte mit dem Heimnetz verbinden."
            finalList.isEmpty() ->
                "Keine Server in $subnetPrefix.0/24 gefunden. Prüfe Port 1883 / 8123 & Firewall."
            else ->
                "${finalList.size} Server gefunden (${subnetPrefix ?: "LAN"})$vpnHint"
        }

        onUpdate(
            LanScanState(
                scanning = false,
                progressPercent = 100,
                scannedSubnet = subnetPrefix?.let { "$it.0/24" },
                servers = finalList,
                statusText = summary,
            )
        )
        finalList
    }

    private fun probeHost(context: Context, host: String, timeoutMs: Int): List<DiscoveredServer> {
        val hits = mutableListOf<DiscoveredServer>()

        // MQTT-Broker (Port 1883)
        if (probeMqtt(context, host, 1883, timeoutMs)) {
            hits += DiscoveredServer(
                host = host,
                port = 1883,
                type = DiscoveredServiceType.MQTT_BROKER,
                detail = "MQTT-Antwort bestätigt (Port 1883)",
            )
        }

        // Home Assistant (Port 8123)
        val haDetail = probeHomeAssistant(context, host, 8123, timeoutMs)
        if (haDetail != null) {
            hits += DiscoveredServer(
                host = host,
                port = 8123,
                type = DiscoveredServiceType.HOME_ASSISTANT,
                detail = haDetail,
            )
        }

        return hits
    }

    /**
     * Sendet ein minimales MQTT-CONNECT-Paket und prüft auf CONNACK (0x20).
     * Auch bei Auth-Ablehnung (rc 4/5) ist bewiesen, dass dort ein echter MQTT-Broker läuft!
     */
    private fun probeMqtt(context: Context, host: String, port: Int, timeoutMs: Int): Boolean {
        var socket: Socket? = null
        return try {
            socket = NetworkUtils.createSocketForHost(context, host)
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            socket.soTimeout = 500

            // MQTT 3.1.1 CONNECT mit ClientID "irprobe"
            val clientId = "irprobe".toByteArray(StandardCharsets.UTF_8)
            val body = byteArrayOf(
                0x00, 0x04, 'M'.code.toByte(), 'Q'.code.toByte(), 'T'.code.toByte(), 'T'.code.toByte(),
                0x04, // Level 3.1.1
                0x02, // Clean Session
                0x00, 0x0A, // Keep Alive 10s
                0x00, clientId.size.toByte(),
            ) + clientId

            val out = socket.getOutputStream()
            out.write(byteArrayOf(0x10, body.size.toByte()) + body)
            out.flush()

            val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
            val fixedHeader = input.readUnsignedByte()
            (fixedHeader and 0xF0) == 0x20
        } catch (_: Exception) {
            false
        } finally {
            try { socket?.close() } catch (_: Exception) {}
        }
    }

    /**
     * Prüft, ob auf host:8123 wirklich Home Assistant antwortet.
     */
    private fun probeHomeAssistant(context: Context, host: String, port: Int, timeoutMs: Int): String? {
        var socket: Socket? = null
        return try {
            socket = NetworkUtils.createSocketForHost(context, host)
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            socket.soTimeout = 600

            val req = "GET /api/ HTTP/1.1\r\nHost: $host:$port\r\nConnection: close\r\n\r\n"
            val out = socket.getOutputStream()
            out.write(req.toByteArray(StandardCharsets.UTF_8))
            out.flush()

            val buf = ByteArray(512)
            val n = socket.getInputStream().read(buf)
            if (n <= 0) return null
            val resp = String(buf, 0, n, StandardCharsets.UTF_8)
            val isHa = resp.contains("Home Assistant", ignoreCase = true) ||
                resp.contains("API running", ignoreCase = true) ||
                (resp.contains("401 Unauthorized", ignoreCase = true) && resp.contains("aiohttp", ignoreCase = true)) ||
                resp.contains("401: Unauthorized", ignoreCase = true)
            if (isHa) {
                "Home Assistant API aktiv (Port $port)"
            } else if (resp.startsWith("HTTP/1.")) {
                "HTTP-Server auf Port $port"
            } else {
                null
            }
        } catch (_: Exception) {
            null
        } finally {
            try { socket?.close() } catch (_: Exception) {}
        }
    }
}
