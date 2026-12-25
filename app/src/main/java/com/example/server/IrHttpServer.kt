package com.example.server

import android.content.Context
import com.example.data.IrRepository
import com.example.ir.FlipperIrParser
import com.example.routine.RoutineScheduler
import com.example.util.NetworkUtils
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Schlanker eingebetteter HTTP/1.1 Server (ohne schwere Frameworks).
 * Ideal für ältere IR-Smartphones wie Galaxy S4/S5/S5 mini/S6/S7 und Xiaomi Mi 10T Lite.
 */
class IrHttpServer(
    private val context: Context,
    private val repository: IrRepository,
    private val onStatusChange: (running: Boolean, port: Int, error: String?) -> Unit,
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var workerPool: ExecutorService? = null
    private var startedAtMs: Long = 0L

    val isRunning: Boolean
        get() = running.get()

    fun start(port: Int) {
        if (running.get()) return
        try {
            val socket = ServerSocket()
            socket.reuseAddress = true
            socket.bind(InetSocketAddress("0.0.0.0", port))
            serverSocket = socket
            startedAtMs = System.currentTimeMillis()
            running.set(true)
            workerPool = Executors.newFixedThreadPool(4)

            acceptThread = Thread {
                while (running.get()) {
                    try {
                        val client = socket.accept()
                        client.soTimeout = 6000
                        workerPool?.execute { handleClient(client) }
                    } catch (_: Exception) {
                        if (running.get()) {
                            // Kurz pausieren bei transientem Socket-Fehler
                            try { Thread.sleep(50) } catch (_: InterruptedException) { break }
                        }
                    }
                }
            }.apply {
                name = "IrBridgeHttpAccept"
                isDaemon = true
                start()
            }

            onStatusChange(true, port, null)
        } catch (e: Exception) {
            running.set(false)
            onStatusChange(false, port, e.message ?: "Port $port konnte nicht geöffnet werden.")
        }
    }

    fun stop() {
        running.set(false)
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        workerPool?.shutdownNow()
        workerPool = null
        acceptThread?.interrupt()
        acceptThread = null
        onStatusChange(false, repository.settings.current.serverPort, null)
    }

    private fun handleClient(socket: Socket) {
        socket.use { client ->
            try {
                val input = BufferedInputStream(client.getInputStream())
                val request = readHttpRequest(input) ?: return
                val response = routeRequest(request)
                val out = client.getOutputStream()
                val header = buildString {
                    append("HTTP/1.1 ${response.status} ${statusText(response.status)}\r\n")
                    append("Content-Type: ${response.contentType}\r\n")
                    append("Content-Length: ${response.body.size}\r\n")
                    append("Access-Control-Allow-Origin: *\r\n")
                    append("Access-Control-Allow-Headers: Content-Type, Authorization, X-API-Key\r\n")
                    append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
                    append("Connection: close\r\n")
                    append("\r\n")
                }.toByteArray(StandardCharsets.UTF_8)
                out.write(header)
                out.write(response.body)
                out.flush()
            } catch (_: Exception) {
                // Client-Timeout oder abgebrochene Verbindung ignorieren
            }
        }
    }

    private fun routeRequest(req: HttpRequest): HttpResponse {
        if (req.method == "OPTIONS") {
            return HttpResponse(204, "text/plain", ByteArray(0))
        }

        val path = req.path

        // Minimaler Healthcheck ohne Auth
        if (req.method == "GET" && path == "/health") {
            return jsonResponse(
                200,
                JSONObject()
                    .put("ok", true)
                    .put("service", "ir-bridge")
                    .put("version", com.example.BuildConfig.VERSION_NAME)
                    .put("version_code", com.example.BuildConfig.VERSION_CODE),
            )
        }

        // Eingebettete Web-Fernbedienung (Browser im Heimnetz)
        if (req.method == "GET" && (path == "/" || path == "/index.html")) {
            return HttpResponse(
                status = 200,
                contentType = "text/html; charset=utf-8",
                body = buildWebUiHtml().toByteArray(StandardCharsets.UTF_8),
            )
        }

        // Auth-Prüfung für alle API-Endpunkte
        val cfg = repository.settings.current
        if (cfg.requireAuth && cfg.apiToken.isNotBlank()) {
            val bearer = req.headers["authorization"]?.removePrefix("Bearer ")?.removePrefix("bearer ")?.trim()
            val apiKey = req.headers["x-api-key"]?.trim()
            val queryToken = req.query["token"]?.trim()
            val provided = bearer ?: apiKey ?: queryToken
            if (provided != cfg.apiToken) {
                return jsonResponse(
                    401,
                    JSONObject().put("ok", false).put("error", "Ungültiger oder fehlender API-Token."),
                )
            }
        }

        return runBlocking {
            when {
                req.method == "GET" && path == "/api/status" -> handleStatus()
                req.method == "GET" && path == "/api/remotes" -> handleGetRemotes()
                req.method == "GET" && path == "/api/signals" -> handleGetSignals()
                req.method == "GET" && path == "/api/routines" -> handleGetRoutines()
                req.method == "GET" && path == "/api/logs" -> handleGetLogs()
                req.method == "POST" && path == "/api/send" -> handlePostSend(req.body)
                req.method == "POST" && path == "/api/raw" -> handlePostRaw(req.body)
                req.method == "GET" && path.startsWith("/api/send/") -> handleGetSendPath(path, req.query)
                req.method == "POST" && Regex("^/api/routines/\\d+/run$").matches(path) -> handleRunRoutine(path)
                req.method == "POST" && Regex("^/api/routines/\\d+/toggle$").matches(path) -> handleToggleRoutine(path, req.body)
                else -> jsonResponse(
                    404,
                    JSONObject().put("ok", false).put("error", "Endpunkt nicht gefunden: ${req.method} $path"),
                )
            }
        }
    }

    private suspend fun handleStatus(): HttpResponse {
        val hw = repository.transmitter.getHardwareInfo()
        val remotes = repository.getAllRemotes()
        val signals = repository.getAllSignals()
        val routines = repository.getAllRoutines()
        val uptimeSec = ((System.currentTimeMillis() - startedAtMs) / 1000L).coerceAtLeast(0L)

        val json = JSONObject()
            .put("ok", true)
            .put("version", com.example.BuildConfig.VERSION_NAME)
            .put("version_code", com.example.BuildConfig.VERSION_CODE)
            .put("device", hw.deviceLabel)
            .put("has_ir_emitter", hw.hasIrEmitter)
            .put("carrier_ranges", hw.frequencyRangesLabel)
            .put("battery_percent", NetworkUtils.getBatteryPercent(context))
            .put("is_charging", NetworkUtils.isCharging(context))
            .put("ip", NetworkUtils.getLocalIpv4Address() ?: "unknown")
            .put("port", repository.settings.current.serverPort)
            .put("uptime_seconds", uptimeSec)
            .put("remotes_count", remotes.size)
            .put("signals_count", signals.size)
            .put("routines_count", routines.size)
            .put("legacy_mode", repository.settings.current.legacySamsungMode)
        return jsonResponse(200, json)
    }

    private suspend fun handleGetRemotes(): HttpResponse {
        val remotes = repository.getAllRemotes()
        val signals = repository.getAllSignals().groupBy { it.remoteId }
        val arr = JSONArray()
        for (r in remotes) {
            val sigArr = JSONArray()
            for (s in signals[r.id].orEmpty()) {
                sigArr.put(
                    JSONObject()
                        .put("id", s.id)
                        .put("display_name", s.displayName)
                        .put("original_name", s.originalName)
                        .put("slug", FlipperIrParser.toSlug(s.displayName))
                        .put("type", s.type)
                        .put("protocol", s.protocol ?: JSONObject.NULL)
                        .put("frequency", s.frequency ?: 38000)
                )
            }
            arr.put(
                JSONObject()
                    .put("id", r.id)
                    .put("name", r.name)
                    .put("slug", FlipperIrParser.toSlug(r.name))
                    .put("source_file", r.sourceFileName)
                    .put("signals", sigArr)
            )
        }
        return jsonResponse(200, JSONObject().put("ok", true).put("remotes", arr))
    }

    private suspend fun handleGetSignals(): HttpResponse {
        val remotes = repository.getAllRemotes().associateBy { it.id }
        val arr = JSONArray()
        for (s in repository.getAllSignals()) {
            arr.put(
                JSONObject()
                    .put("id", s.id)
                    .put("remote_id", s.remoteId)
                    .put("remote_name", remotes[s.remoteId]?.name.orEmpty())
                    .put("display_name", s.displayName)
                    .put("original_name", s.originalName)
                    .put("type", s.type)
                    .put("protocol", s.protocol ?: JSONObject.NULL)
            )
        }
        return jsonResponse(200, JSONObject().put("ok", true).put("signals", arr))
    }

    private suspend fun handleGetRoutines(): HttpResponse {
        val arr = JSONArray()
        for (rt in repository.getAllRoutines()) {
            arr.put(
                JSONObject()
                    .put("id", rt.id)
                    .put("name", rt.name)
                    .put("enabled", rt.enabled)
                    .put("hour", rt.hour)
                    .put("minute", rt.minute)
                    .put("interval_minutes", rt.intervalMinutes)
                    .put("days_mask", rt.daysOfWeekMask)
                    .put("last_triggered_at", rt.lastTriggeredAt)
            )
        }
        return jsonResponse(200, JSONObject().put("ok", true).put("routines", arr))
    }

    private suspend fun handleGetLogs(): HttpResponse {
        val arr = JSONArray()
        for (l in repository.getRecentLogs(30)) {
            arr.put(
                JSONObject()
                    .put("id", l.id)
                    .put("signal", l.signalName)
                    .put("remote", l.remoteName)
                    .put("source", l.source)
                    .put("success", l.success)
                    .put("simulated", l.simulated)
                    .put("message", l.message)
                    .put("timestamp", l.timestamp)
            )
        }
        return jsonResponse(200, JSONObject().put("ok", true).put("logs", arr))
    }

    private suspend fun handlePostSend(body: String): HttpResponse {
        val json = try {
            JSONObject(body.ifBlank { "{}" })
        } catch (_: Exception) {
            return jsonResponse(400, JSONObject().put("ok", false).put("error", "Ungültiges JSON."))
        }
        val repeat = if (json.has("repeat")) json.optInt("repeat", 1).coerceIn(1, 10) else null
        val result = when {
            json.has("signal_id") -> {
                repository.sendSignalById(json.optLong("signal_id"), source = "API", repeatOverride = repeat)
            }
            json.has("button") -> {
                val remote = if (json.has("remote") && !json.isNull("remote")) json.optString("remote") else null
                repository.sendSignalByName(remote, json.optString("button"), source = "API", repeatOverride = repeat)
            }
            else -> return jsonResponse(
                400,
                JSONObject().put("ok", false).put("error", "Bitte 'signal_id' oder 'button' (optional 'remote') angeben."),
            )
        }
        return jsonResponse(
            if (result.success) 200 else 404,
            JSONObject()
                .put("ok", result.success)
                .put("simulated", result.simulated)
                .put("message", result.message),
        )
    }

    private suspend fun handleGetSendPath(path: String, query: Map<String, String>): HttpResponse {
        val segments = path.removePrefix("/api/send/").split("/").filter { it.isNotEmpty() }
            .map { URLDecoder.decode(it, "UTF-8") }
        val repeat = query["repeat"]?.toIntOrNull()?.coerceIn(1, 10)
        val result = when (segments.size) {
            1 -> {
                val id = segments[0].toLongOrNull()
                if (id != null) {
                    repository.sendSignalById(id, source = "API", repeatOverride = repeat)
                } else {
                    repository.sendSignalByName(null, segments[0], source = "API", repeatOverride = repeat)
                }
            }
            2 -> repository.sendSignalByName(segments[0], segments[1], source = "API", repeatOverride = repeat)
            else -> return jsonResponse(400, JSONObject().put("ok", false).put("error", "Ungültiger Pfad."))
        }
        return jsonResponse(
            if (result.success) 200 else 404,
            JSONObject()
                .put("ok", result.success)
                .put("simulated", result.simulated)
                .put("message", result.message),
        )
    }

    private suspend fun handlePostRaw(body: String): HttpResponse {
        val json = try {
            JSONObject(body.ifBlank { "{}" })
        } catch (_: Exception) {
            return jsonResponse(400, JSONObject().put("ok", false).put("error", "Ungültiges JSON."))
        }
        val freq = json.optInt("frequency", 38000)
        val arr = json.optJSONArray("data")
            ?: return jsonResponse(400, JSONObject().put("ok", false).put("error", "Feld 'data' (Int-Array) fehlt."))
        val pulses = IntArray(arr.length()) { arr.optInt(it, 0) }.filter { it > 0 }.toIntArray()
        val res = repository.sendRaw(freq, pulses, source = "API")
        return jsonResponse(
            if (res.success) 200 else 400,
            JSONObject().put("ok", res.success).put("simulated", res.simulated).put("message", res.message),
        )
    }

    private suspend fun handleRunRoutine(path: String): HttpResponse {
        val id = path.removePrefix("/api/routines/").removeSuffix("/run").toLongOrNull()
            ?: return jsonResponse(400, JSONObject().put("ok", false).put("error", "Ungültige Routine-ID."))
        val (ok, msg) = repository.executeRoutine(id, source = "API")
        return jsonResponse(if (ok) 200 else 404, JSONObject().put("ok", ok).put("message", msg))
    }

    private suspend fun handleToggleRoutine(path: String, body: String): HttpResponse {
        val id = path.removePrefix("/api/routines/").removeSuffix("/toggle").toLongOrNull()
            ?: return jsonResponse(400, JSONObject().put("ok", false).put("error", "Ungültige Routine-ID."))
        val json = try { JSONObject(body.ifBlank { "{}" }) } catch (_: Exception) { JSONObject() }
        val enabled = json.optBoolean("enabled", true)
        repository.setRoutineEnabled(id, enabled)
        RoutineScheduler.rescheduleAll(context, repository)
        return jsonResponse(200, JSONObject().put("ok", true).put("enabled", enabled))
    }

    private fun jsonResponse(status: Int, json: JSONObject): HttpResponse =
        HttpResponse(status, "application/json; charset=utf-8", json.toString().toByteArray(StandardCharsets.UTF_8))

    private fun statusText(code: Int): String = when (code) {
        200 -> "OK"
        204 -> "No Content"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        404 -> "Not Found"
        else -> "Error"
    }

    private fun readHttpRequest(input: BufferedInputStream): HttpRequest? {
        val headerBytes = ByteArrayOutputStream()
        var matched = 0
        val sentinel = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())
        while (true) {
            val b = input.read()
            if (b == -1) return null
            headerBytes.write(b)
            if (headerBytes.size() > 32 * 1024) return null
            if (b.toByte() == sentinel[matched]) {
                matched++
                if (matched == 4) break
            } else {
                matched = if (b.toByte() == sentinel[0]) 1 else 0
            }
        }
        val headerText = headerBytes.toString("UTF-8")
        val lines = headerText.split("\r\n").filter { it.isNotEmpty() }
        if (lines.isEmpty()) return null
        val requestLine = lines[0].split(" ")
        if (requestLine.size < 2) return null
        val method = requestLine[0].uppercase()
        val fullPath = requestLine[1]
        val qIdx = fullPath.indexOf('?')
        val path = if (qIdx >= 0) fullPath.substring(0, qIdx) else fullPath
        val query = mutableMapOf<String, String>()
        if (qIdx >= 0) {
            fullPath.substring(qIdx + 1).split("&").forEach { pair ->
                val eq = pair.indexOf('=')
                if (eq > 0) {
                    val k = URLDecoder.decode(pair.substring(0, eq), "UTF-8")
                    val v = URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
                    query[k] = v
                }
            }
        }

        val headers = mutableMapOf<String, String>()
        for (i in 1 until lines.size) {
            val colon = lines[i].indexOf(':')
            if (colon > 0) {
                headers[lines[i].substring(0, colon).trim().lowercase()] = lines[i].substring(colon + 1).trim()
            }
        }

        val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 256 * 1024) ?: 0
        val bodyBytes = ByteArray(contentLength)
        var readTotal = 0
        while (readTotal < contentLength) {
            val n = input.read(bodyBytes, readTotal, contentLength - readTotal)
            if (n <= 0) break
            readTotal += n
        }
        return HttpRequest(
            method = method,
            path = path,
            query = query,
            headers = headers,
            body = String(bodyBytes, 0, readTotal, StandardCharsets.UTF_8),
        )
    }

    private fun buildWebUiHtml(): String {
        val requireAuth = repository.settings.current.requireAuth
        return """<!DOCTYPE html>
<html lang="de"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>IR-Bridge</title>
<style>
body{margin:0;background:#0E1114;color:#F0F4F8;font-family:system-ui,-apple-system,sans-serif;padding:16px}
h1{font-size:20px;margin:0 0 8px;color:#FF5A1F}
.row{display:flex;gap:8px;margin-bottom:14px;flex-wrap:wrap;align-items:center}
input{background:#161B22;border:1px solid #2A3340;color:#F0F4F8;padding:10px 12px;border-radius:10px;font-size:15px}
button{background:#202731;border:1px solid #2E3846;color:#F0F4F8;border-radius:12px;padding:14px 12px;font-size:15px;font-weight:600;cursor:pointer;min-height:48px}
button:active{background:#FF5A1F;color:#0E1114;border-color:#FF5A1F}
.grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(130px,1fr));gap:10px;margin-bottom:20px}
.card{background:#161B22;border:1px solid #26303D;border-radius:16px;padding:14px;margin-bottom:14px}
.muted{color:#8B98A9;font-size:13px}
#status{font-size:13px;color:#00D1B2;min-height:18px;margin-bottom:10px}
</style></head><body>
<h1>IR-Bridge Fernbedienung</h1>
<div id="status">Bereit</div>
${if (requireAuth) """<div class="row"><input id="tok" type="password" placeholder="API-Token eingeben"><button onclick="saveTok()">Laden</button></div>""" else ""}
<div id="app"><p class="muted">Lade Fernbedienungen…</p></div>
<script>
const needsAuth = $requireAuth;
function getTok(){return localStorage.getItem('ir_tok')||'';}
function headers(){const h={'Content-Type':'application/json'};const t=getTok();if(t)h['Authorization']='Bearer '+t;return h;}
function saveTok(){localStorage.setItem('ir_tok',document.getElementById('tok').value.trim());load();}
async function sendBtn(id,name){
  const st=document.getElementById('status');st.textContent='Sende '+name+'…';
  const r=await fetch('/api/send',{method:'POST',headers:headers(),body:JSON.stringify({signal_id:id})});
  const j=await r.json();st.textContent=j.message||j.error||'Fertig';
}
async function load(){
  try{
    const r=await fetch('/api/remotes',{headers:headers()});
    const j=await r.json();
    if(!j.ok){document.getElementById('app').innerHTML='<p class="muted">'+(j.error||'Token benötigt')+'</p>';return;}
    document.getElementById('app').innerHTML=j.remotes.map(rem=>
      '<div class="card"><div style="font-weight:700;margin-bottom:10px">'+rem.name+'</div><div class="grid">'+
      rem.signals.map(s=>'<button onclick="sendBtn('+s.id+','+JSON.stringify(s.display_name).replace(/"/g,'&quot;')+')">'+s.display_name+'</button>').join('')+
      '</div></div>'
    ).join('')||'<p class="muted">Noch keine Fernbedienungen importiert.</p>';
  }catch(e){document.getElementById('status').textContent='Verbindungsfehler';}
}
if(needsAuth && document.getElementById('tok')) document.getElementById('tok').value=getTok();
load();
</script></body></html>""".trimIndent()
    }

    private data class HttpRequest(
        val method: String,
        val path: String,
        val query: Map<String, String>,
        val headers: Map<String, String>,
        val body: String,
    )

    private data class HttpResponse(
        val status: Int,
        val contentType: String,
        val body: ByteArray,
    )
}
