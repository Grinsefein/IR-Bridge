package com.example.server

import android.content.Context
import com.example.util.NetworkUtils
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Minimaler, abhängigkeitsfreier MQTT 3.1.1 Client über reines TCP-Socket.
 * Bindet lokale LAN-Verbindungen automatisch ans WLAN/Ethernet (umgeht VPN-Quell-IPs wie 10.2.0.2).
 */
class SimpleMqttClient(
    private val context: Context?,
    private val host: String,
    private val port: Int,
    private val clientId: String,
    private val username: String = "",
    private val password: String = "",
    private val keepAliveSeconds: Int = 30,
    private val willTopic: String? = null,
    private val willPayload: String? = null,
    private val willRetain: Boolean = true,
    private val onMessage: (topic: String, payload: String) -> Unit,
    private val onDisconnected: (reason: String?) -> Unit,
) {
    private var socket: Socket? = null
    private var output: OutputStream? = null
    private val writeLock = Any()
    private val running = AtomicBoolean(false)
    private val packetId = AtomicInteger(1)
    private var readerThread: Thread? = null
    private var pingThread: Thread? = null

    val isConnected: Boolean
        get() = running.get() && socket?.isConnected == true && socket?.isClosed == false

    fun connect(): Result<Unit> {
        val cleanHost = NetworkUtils.normalizeHost(host)
        if (cleanHost.isEmpty()) {
            return Result.failure(IllegalArgumentException("Broker-IP/Hostname ist leer."))
        }
        val cleanPort = port.coerceIn(1, 65535)

        // Erst direkt über WLAN/LAN versuchen (umgeht VPN wie 10.2.0.2); falls nicht verfügbar, Standard-Socket
        val firstSocket = NetworkUtils.createSocketForHost(context, cleanHost)
        val connectedSocket = try {
            firstSocket.connect(InetSocketAddress(cleanHost, cleanPort), 6000)
            firstSocket
        } catch (firstErr: Exception) {
            try { firstSocket.close() } catch (_: Exception) {}
            // Zweiter Versuch nur falls ein gebundenes Socket gescheitert ist
            val fallback = Socket()
            try {
                fallback.connect(InetSocketAddress(cleanHost, cleanPort), 5000)
                fallback
            } catch (_: Exception) {
                try { fallback.close() } catch (_: Exception) {}
                return Result.failure(IllegalStateException(humanizeConnectError(cleanHost, cleanPort, firstErr)))
            }
        }

        return try {
            connectedSocket.soTimeout = (keepAliveSeconds * 2500).coerceAtLeast(30_000)
            val input = DataInputStream(BufferedInputStream(connectedSocket.getInputStream()))
            val out = connectedSocket.getOutputStream()

            val connectPkt = buildConnectPacket()
            synchronized(writeLock) {
                out.write(connectPkt)
                out.flush()
            }

            // CONNACK lesen (4 Bytes: 0x20, 0x02, flags, returnCode)
            val header = input.readUnsignedByte()
            val remainingLen = readRemainingLength(input)
            if (header and 0xF0 != 0x20 || remainingLen < 2) {
                connectedSocket.close()
                return Result.failure(IllegalStateException("Ungültige MQTT-Antwort von $cleanHost:$cleanPort."))
            }
            input.readUnsignedByte() // sessionPresent flags
            val rc = input.readUnsignedByte()
            if (rc != 0) {
                connectedSocket.close()
                val msg = when (rc) {
                    1 -> "MQTT-Protokollversion abgelehnt."
                    2 -> "Client-ID abgelehnt."
                    3 -> "MQTT-Broker nicht verfügbar."
                    4 -> "Benutzername oder Passwort falsch."
                    5 -> "Nicht autorisiert (MQTT-Benutzer/Rechte in HA prüfen)."
                    else -> "MQTT-Verbindung abgelehnt (Code $rc)."
                }
                return Result.failure(IllegalStateException(msg))
            }
            repeat((remainingLen - 2).coerceAtLeast(0)) { input.readUnsignedByte() }

            socket = connectedSocket
            output = out
            running.set(true)

            startReaderLoop(input)
            startPingLoop()
            Result.success(Unit)
        } catch (e: Exception) {
            try { connectedSocket.close() } catch (_: Exception) {}
            closeInternal(notify = false, reason = null)
            Result.failure(IllegalStateException(humanizeConnectError(cleanHost, cleanPort, e)))
        }
    }

    private fun humanizeConnectError(host: String, port: Int, err: Exception): String {
        val raw = err.message.orEmpty()
        return when {
            raw.contains("10.2.0.") || (context != null && NetworkUtils.isVpnActive(context)) ->
                "Kein direkter Zugriff auf $host:$port (VPN/Tunnel aktiv? Route ging über $raw). Bitte LAN-Zugriff im VPN erlauben oder WLAN nutzen."
            raw.contains("ECONNREFUSED", ignoreCase = true) ->
                "Verbindung zu $host:$port abgelehnt – läuft der MQTT-Broker (Mosquitto) auf Port $port?"
            raw.contains("ENETUNREACH", ignoreCase = true) || raw.contains("No route", ignoreCase = true) ->
                "Netzwerk nicht erreichbar ($host:$port). Handy und Home Assistant müssen im selben WLAN sein."
            raw.contains("timed out", ignoreCase = true) || raw.contains("ETIMEDOUT", ignoreCase = true) ->
                "Zeitüberschreitung bei $host:$port – IP-Adresse, Firewall oder WLAN prüfen."
            raw.isNotBlank() ->
                "Fehler bei $host:$port: $raw"
            else ->
                "Verbindung zu $host:$port fehlgeschlagen."
        }
    }

    fun subscribe(topicFilter: String): Boolean {
        if (!running.get()) return false
        return try {
            val id = nextPacketId()
            val body = ByteArrayOutputStream()
            body.write((id shr 8) and 0xFF)
            body.write(id and 0xFF)
            writeUtf8(body, topicFilter)
            body.write(0) // QoS 0
            sendPacket(0x82, body.toByteArray())
            true
        } catch (_: Exception) {
            false
        }
    }

    fun publish(topic: String, payload: String, retain: Boolean = false): Boolean {
        if (!running.get()) return false
        return try {
            val body = ByteArrayOutputStream()
            writeUtf8(body, topic)
            body.write(payload.toByteArray(StandardCharsets.UTF_8))
            val flags = if (retain) 0x31 else 0x30 // QoS 0
            sendPacket(flags, body.toByteArray())
            true
        } catch (_: Exception) {
            false
        }
    }

    fun disconnectGracefully() {
        if (!running.get()) {
            closeInternal(notify = false, reason = null)
            return
        }
        try {
            if (!willTopic.isNullOrBlank() && willPayload != null) {
                publish(willTopic, willPayload, retain = willRetain)
            }
            sendPacket(0xE0, ByteArray(0)) // DISCONNECT
        } catch (_: Exception) {
        }
        closeInternal(notify = false, reason = null)
    }

    private fun startReaderLoop(input: DataInputStream) {
        readerThread = Thread {
            try {
                while (running.get()) {
                    val fixed = input.readUnsignedByte()
                    val pktType = fixed and 0xF0
                    val remLen = readRemainingLength(input)
                    val payload = ByteArray(remLen)
                    input.readFully(payload)

                    if (pktType == 0x30) { // PUBLISH
                        val qos = (fixed shr 1) and 0x03
                        parseAndDispatchPublish(payload, qos)
                    }
                }
            } catch (e: Exception) {
                if (running.get()) {
                    closeInternal(notify = true, reason = e.message ?: "Verbindung getrennt")
                }
            }
        }.apply {
            name = "IrBridgeMqttReader"
            isDaemon = true
            start()
        }
    }

    private fun startPingLoop() {
        val intervalMs = (keepAliveSeconds * 650L).coerceIn(10_000L, 45_000L)
        pingThread = Thread {
            while (running.get()) {
                try {
                    Thread.sleep(intervalMs)
                    if (!running.get()) break
                    sendPacket(0xC0, ByteArray(0)) // PINGREQ
                } catch (_: InterruptedException) {
                    break
                } catch (e: Exception) {
                    if (running.get()) {
                        closeInternal(notify = true, reason = e.message ?: "Ping fehlgeschlagen")
                    }
                    break
                }
            }
        }.apply {
            name = "IrBridgeMqttPing"
            isDaemon = true
            start()
        }
    }

    private fun parseAndDispatchPublish(data: ByteArray, qos: Int) {
        if (data.size < 2) return
        val topicLen = ((data[0].toInt() and 0xFF) shl 8) or (data[1].toInt() and 0xFF)
        if (data.size < 2 + topicLen) return
        val topic = String(data, 2, topicLen, StandardCharsets.UTF_8)
        var offset = 2 + topicLen
        if (qos > 0) {
            if (data.size < offset + 2) return
            offset += 2
        }
        val message = if (offset < data.size) {
            String(data, offset, data.size - offset, StandardCharsets.UTF_8)
        } else {
            ""
        }
        onMessage(topic, message)
    }

    private fun buildConnectPacket(): ByteArray {
        val variableAndPayload = ByteArrayOutputStream()
        writeUtf8(variableAndPayload, "MQTT")
        variableAndPayload.write(0x04) // 3.1.1

        var flags = 0x02 // Clean Session
        val hasWill = !willTopic.isNullOrBlank() && willPayload != null
        val hasUser = username.isNotBlank()
        val hasPass = hasUser && password.isNotEmpty()
        if (hasWill) {
            flags = flags or 0x04
            if (willRetain) flags = flags or 0x20
        }
        if (hasUser) flags = flags or 0x80
        if (hasPass) flags = flags or 0x40

        variableAndPayload.write(flags)
        variableAndPayload.write((keepAliveSeconds shr 8) and 0xFF)
        variableAndPayload.write(keepAliveSeconds and 0xFF)

        writeUtf8(variableAndPayload, clientId)
        if (hasWill) {
            writeUtf8(variableAndPayload, willTopic!!)
            writeUtf8(variableAndPayload, willPayload!!)
        }
        if (hasUser) writeUtf8(variableAndPayload, username)
        if (hasPass) writeUtf8(variableAndPayload, password)

        val body = variableAndPayload.toByteArray()
        val full = ByteArrayOutputStream(body.size + 5)
        full.write(0x10)
        writeRemainingLength(full, body.size)
        full.write(body)
        return full.toByteArray()
    }

    private fun sendPacket(firstByte: Int, body: ByteArray) {
        val out = output ?: throw IllegalStateException("Socket geschlossen")
        val buf = ByteArrayOutputStream(body.size + 5)
        buf.write(firstByte)
        writeRemainingLength(buf, body.size)
        if (body.isNotEmpty()) buf.write(body)
        val bytes = buf.toByteArray()
        synchronized(writeLock) {
            out.write(bytes)
            out.flush()
        }
    }

    private fun closeInternal(notify: Boolean, reason: String?) {
        val wasRunning = running.getAndSet(false)
        try { socket?.close() } catch (_: Exception) {}
        socket = null
        output = null
        pingThread?.interrupt()
        pingThread = null
        readerThread = null
        if (notify && wasRunning) {
            onDisconnected(reason)
        }
    }

    private fun nextPacketId(): Int {
        val v = packetId.getAndIncrement()
        return if (v >= 65535) {
            packetId.set(1)
            1
        } else {
            v
        }
    }

    private fun writeUtf8(out: ByteArrayOutputStream, value: String) {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        out.write((bytes.size shr 8) and 0xFF)
        out.write(bytes.size and 0xFF)
        out.write(bytes)
    }

    private fun writeRemainingLength(out: ByteArrayOutputStream, length: Int) {
        var x = length
        do {
            var encoded = x % 128
            x /= 128
            if (x > 0) encoded = encoded or 128
            out.write(encoded)
        } while (x > 0)
    }

    private fun readRemainingLength(input: DataInputStream): Int {
        var multiplier = 1
        var value = 0
        var count = 0
        do {
            val encoded = input.readUnsignedByte()
            value += (encoded and 127) * multiplier
            multiplier *= 128
            count++
            if (count > 4) throw IllegalStateException("Ungültige MQTT-Paketlänge.")
        } while ((encoded and 128) != 0)
        return value
    }
}
