package com.example.util

import com.example.data.BridgeSettings
import com.example.data.IrRemoteEntity
import com.example.data.IrSignalEntity
import com.example.ir.FlipperIrParser

object CodeTemplates {

    fun lovelaceDashboardCard(
        settings: BridgeSettings,
        remotes: List<IrRemoteEntity>,
        signals: List<IrSignalEntity>,
    ): String {
        val devId = FlipperIrParser.toSlug(settings.haDeviceId.ifBlank { "ir_bridge" })
        val devLabel = settings.haDeviceName.ifBlank { devId }
        val firstRemote = remotes.firstOrNull()
        val remoteSignals = if (firstRemote != null) {
            signals.filter { it.remoteId == firstRemote.id }
        } else {
            emptyList()
        }
        val remoteSlug = firstRemote?.let { FlipperIrParser.toSlug(it.name) } ?: "remote6_led"

        return buildString {
            appendLine("# Home Assistant Dashboard-Karte (Multi-Device Auto-Discovery)")
            appendLine("# Eindeutige Entity-IDs: button.${devId}_<remote>_<taste>")
            appendLine("# Dashboard bearbeiten -> Karte hinzufuegen -> Manuell -> YAML einfuegen")
            appendLine("type: vertical-stack")
            appendLine("cards:")
            appendLine("  - type: entities")
            appendLine("    title: \"$devLabel ($devId)\"")
            appendLine("    entities:")
            appendLine("      - entity: binary_sensor.${devId}_online")
            appendLine("      - entity: sensor.${devId}_battery")
            appendLine("      - entity: sensor.${devId}_ip")
            appendLine("      - entity: select.${devId}_run_routine")
            if (remoteSignals.isNotEmpty()) {
                appendLine("  - type: grid")
                appendLine("    title: \"$devLabel / ${firstRemote?.name ?: "Fernbedienung"}\"")
                appendLine("    columns: 3")
                appendLine("    square: false")
                appendLine("    cards:")
                for (sig in remoteSignals) {
                    val btnSlug = FlipperIrParser.toSlug(sig.displayName)
                    appendLine("      - type: button")
                    appendLine("        name: \"${sig.displayName}\"")
                    appendLine("        entity: button.${devId}_${remoteSlug}_${btnSlug}")
                    appendLine("        tap_action:")
                    appendLine("          action: toggle")
                }
            }
        }.trimEnd()
    }

    fun homeAssistantYaml(
        ip: String,
        settings: BridgeSettings,
        remotes: List<IrRemoteEntity>,
        signals: List<IrSignalEntity>,
    ): String {
        val baseUrl = "http://${ip.ifBlank { "192.168.1.50" }}:${settings.serverPort}"
        val firstRemote = remotes.firstOrNull()
        val sampleSignals = if (firstRemote != null) {
            signals.filter { it.remoteId == firstRemote.id }.take(4)
        } else {
            emptyList()
        }

        val restCommands = buildString {
            appendLine("# In Home Assistant: configuration.yaml")
            appendLine("# Funktioniert 24/7 direkt über Home Assistant – kein Termux nötig!")
            appendLine("rest_command:")
            appendLine("  ir_bridge_send:")
            appendLine("    url: \"$baseUrl/api/send\"")
            appendLine("    method: POST")
            appendLine("    headers:")
            appendLine("      Content-Type: \"application/json\"")
            if (settings.requireAuth) {
                appendLine("      Authorization: \"Bearer ${settings.apiToken}\"")
            }
            appendLine("    payload: '{\"remote\": \"{{ remote }}\", \"button\": \"{{ button }}\", \"repeat\": {{ repeat | default(1) }}}'")
            appendLine()
            appendLine("  ir_bridge_run_routine:")
            appendLine("    url: \"$baseUrl/api/routines/{{ routine_id }}/run\"")
            appendLine("    method: POST")
            if (settings.requireAuth) {
                appendLine("    headers:")
                appendLine("      Authorization: \"Bearer ${settings.apiToken}\"")
            }
        }

        val scripts = if (firstRemote != null && sampleSignals.isNotEmpty()) {
            buildString {
                appendLine()
                appendLine("# Beispiel-Skripte für deine importierten Tasten:")
                appendLine("script:")
                for (sig in sampleSignals) {
                    val slug = "ir_${FlipperIrParser.toSlug(firstRemote.name)}_${FlipperIrParser.toSlug(sig.displayName)}"
                    appendLine("  $slug:")
                    appendLine("    alias: \"${firstRemote.name} – ${sig.displayName}\"")
                    appendLine("    sequence:")
                    appendLine("      - service: rest_command.ir_bridge_send")
                    appendLine("        data:")
                    appendLine("          remote: \"${firstRemote.name}\"")
                    appendLine("          button: \"${sig.displayName}\"")
                }
            }
        } else ""

        val sensor = buildString {
            appendLine()
            appendLine("# Optional: Akku- & Online-Status überwachen (Polling alle 60s)")
            appendLine("sensor:")
            appendLine("  - platform: rest")
            appendLine("    name: \"IR-Bridge Status\"")
            appendLine("    resource: \"$baseUrl/api/status\"")
            appendLine("    scan_interval: 60")
            if (settings.requireAuth) {
                appendLine("    headers:")
                appendLine("      Authorization: \"Bearer ${settings.apiToken}\"")
            }
            appendLine("    value_template: \"{{ 'online' if value_json.ok else 'offline' }}\"")
            appendLine("    json_attributes:")
            appendLine("      - battery_percent")
            appendLine("      - has_ir_emitter")
            appendLine("      - signals_count")
        }

        return (restCommands + scripts + sensor).trimEnd()
    }

    fun dockerCompose247(
        ip: String,
        settings: BridgeSettings,
    ): String {
        val baseUrl = "http://${ip.ifBlank { "192.168.1.50" }}:${settings.serverPort}"
        return """
# 24/7 Docker-Setup für Raspberry Pi, NAS, Proxmox-LXC oder Linux-Server
# Kein Termux, kein screen nötig! Läuft nach Neustart automatisch weiter.
#
# Dateien in einem Ordner anlegen:
#   docker-compose.yml   (dieser Block)
#   .env                 (IR_PHONE_URL & IR_TOKEN)
#   proxy.py             (Tab "Python Proxy")
#
# Starten im Hintergrund:
#   docker compose up -d
# Logs prüfen:
#   docker compose logs -f
# Stoppen:
#   docker compose down

# --- docker-compose.yml ---
services:
  ir-bridge-proxy:
    image: python:3.12-slim
    container_name: ir-bridge-proxy
    restart: unless-stopped
    env_file:
      - .env
    ports:
      - "8000:8000"
    volumes:
      - ./proxy.py:/app/proxy.py:ro
    working_dir: /app
    command: >
      sh -c "pip install --no-cache-dir fastapi uvicorn httpx &&
             uvicorn proxy:app --host 0.0.0.0 --port 8000"
    healthcheck:
      test: ["CMD", "python", "-c", "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8000/health', timeout=3)"]
      interval: 30s
      timeout: 5s
      retries: 3
      start_period: 20s

# --- .env ---
IR_PHONE_URL=$baseUrl
IR_TOKEN=${settings.apiToken}
# Optional: eigener Token für eingehende Requests an den Proxy (leer = offen im LAN)
PROXY_API_KEY=
        """.trimIndent()
    }

    fun systemdService247(
        ip: String,
        settings: BridgeSettings,
    ): String {
        val baseUrl = "http://${ip.ifBlank { "192.168.1.50" }}:${settings.serverPort}"
        return """
# 24/7 Linux systemd-Dienst (ohne screen / tmux / Termux!)
# Startet automatisch beim Booten und startet bei Absturz nach 5 Sek. neu.
#
# 1. Einmalig vorbereiten (Debian / Ubuntu / Raspberry Pi OS):
#    sudo mkdir -p /opt/ir-bridge
#    # Tab "Python Proxy" nach /opt/ir-bridge/proxy.py speichern
#    sudo python3 -m venv /opt/ir-bridge/venv
#    sudo /opt/ir-bridge/venv/bin/pip install fastapi uvicorn httpx
#
# 2. Zugangsdaten ablegen (/opt/ir-bridge/ir-bridge.env):
#    IR_PHONE_URL=$baseUrl
#    IR_TOKEN=${settings.apiToken}
#    PROXY_API_KEY=
#
#    sudo chmod 600 /opt/ir-bridge/ir-bridge.env
#
# 3. Unit-Datei anlegen:
#    sudo tee /etc/systemd/system/ir-bridge.service <<'EOF'
[Unit]
Description=IR-Bridge 24/7 HTTP Proxy
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
WorkingDirectory=/opt/ir-bridge
EnvironmentFile=/opt/ir-bridge/ir-bridge.env
ExecStart=/opt/ir-bridge/venv/bin/uvicorn proxy:app --host 0.0.0.0 --port 8000
Restart=always
RestartSec=5
NoNewPrivileges=true
ProtectSystem=strict

[Install]
WantedBy=multi-user.target
# EOF
#
# 4. Aktivieren & sofort im Hintergrund starten:
#    sudo systemctl daemon-reload
#    sudo systemctl enable --now ir-bridge
#    sudo systemctl status ir-bridge
#    sudo journalctl -u ir-bridge -f
        """.trimIndent()
    }

    fun pythonProxy247(
        ip: String,
        settings: BridgeSettings,
    ): String {
        val baseUrl = "http://${ip.ifBlank { "192.168.1.50" }}:${settings.serverPort}"
        return """
# proxy.py – Robuster 24/7 FastAPI-Proxy für Docker oder systemd
# Abhängigkeiten: pip install fastapi uvicorn httpx
import asyncio
import os
import httpx
from fastapi import FastAPI, Header, HTTPException
from pydantic import BaseModel

IR_PHONE_URL = os.getenv("IR_PHONE_URL", "$baseUrl").rstrip("/")
IR_TOKEN = os.getenv("IR_TOKEN", "")
PROXY_API_KEY = os.getenv("PROXY_API_KEY", "").strip()
RETRIES = 2

app = FastAPI(title="IR-Bridge 24/7 Proxy", version="2.0")

def phone_headers() -> dict[str, str]:
    h = {"Content-Type": "application/json"}
    if IR_TOKEN:
        h["Authorization"] = f"Bearer {IR_TOKEN}"
    return h

def check_client_auth(authorization: str | None) -> None:
    if not PROXY_API_KEY:
        return
    token = (authorization or "").removeprefix("Bearer ").strip()
    if token != PROXY_API_KEY:
        raise HTTPException(status_code=401, detail="Unauthorized")

async def call_phone(method: str, path: str, json_body: dict | None = None):
    last_err = None
    async with httpx.AsyncClient(timeout=6.0) as client:
        for attempt in range(RETRIES + 1):
            try:
                r = await client.request(
                    method,
                    f"{IR_PHONE_URL}{path}",
                    headers=phone_headers(),
                    json=json_body,
                )
                r.raise_for_status()
                return r.json()
            except Exception as exc:
                last_err = exc
                if attempt < RETRIES:
                    await asyncio.sleep(0.4 * (attempt + 1))
    raise HTTPException(status_code=502, detail=f"IR-Handy nicht erreichbar: {last_err}")

class SendPayload(BaseModel):
    remote: str | None = None
    button: str | None = None
    signal_id: int | None = None
    repeat: int = 1

@app.get("/health")
async def health():
    return {"ok": True, "target": IR_PHONE_URL}

@app.get("/status")
async def status(authorization: str | None = Header(default=None)):
    check_client_auth(authorization)
    return await call_phone("GET", "/api/status")

@app.get("/remotes")
async def list_remotes(authorization: str | None = Header(default=None)):
    check_client_auth(authorization)
    return await call_phone("GET", "/api/remotes")

@app.post("/send")
async def send_signal(body: SendPayload, authorization: str | None = Header(default=None)):
    check_client_auth(authorization)
    payload = {k: v for k, v in body.model_dump().items() if v is not None}
    return await call_phone("POST", "/api/send", json_body=payload)

@app.post("/press/{remote}/{button}")
async def press_button(
    remote: str,
    button: str,
    repeat: int = 1,
    authorization: str | None = Header(default=None),
):
    check_client_auth(authorization)
    return await call_phone(
        "POST",
        "/api/send",
        json_body={"remote": remote, "button": button, "repeat": repeat},
    )

@app.post("/routines/{routine_id}/run")
async def run_routine(routine_id: int, authorization: str | None = Header(default=None)):
    check_client_auth(authorization)
    return await call_phone("POST", f"/api/routines/{routine_id}/run")
        """.trimIndent()
    }

    fun homeAssistantAutomation(
        remotes: List<IrRemoteEntity>,
        signals: List<IrSignalEntity>,
    ): String {
        val remote = remotes.firstOrNull()?.name ?: "Remote6 (LED)"
        val button = signals.firstOrNull()?.displayName ?: "An"
        return """
# In Home Assistant: automations.yaml
- alias: "LED per IR-Bridge abends einschalten"
  description: "Sendet '$button' über das 24/7-IR-Handy"
  trigger:
    - platform: sun
      event: sunset
      offset: "-00:15:00"
  action:
    - service: rest_command.ir_bridge_send
      data:
        remote: "$remote"
        button: "$button"
        repeat: 1
  mode: single
        """.trimIndent()
    }

    fun curlExamples(
        ip: String,
        settings: BridgeSettings,
        remotes: List<IrRemoteEntity>,
        signals: List<IrSignalEntity>,
    ): String {
        val baseUrl = "http://${ip.ifBlank { "192.168.1.50" }}:${settings.serverPort}"
        val remote = remotes.firstOrNull()?.name ?: "Remote6 (LED)"
        val button = signals.firstOrNull()?.displayName ?: "An"
        val auth = if (settings.requireAuth) "  -H \"Authorization: Bearer ${settings.apiToken}\" \\\n" else ""

        return """
# 1. Status prüfen
curl "$baseUrl/api/status" \
${if (settings.requireAuth) "  -H \"Authorization: Bearer ${settings.apiToken}\"\n" else ""}
# 2. Taste per JSON senden
curl -X POST "$baseUrl/api/send" \
  -H "Content-Type: application/json" \
$auth  -d '{"remote":"$remote","button":"$button","repeat":1}'

# 3. Alle Fernbedienungen & Tasten abrufen
curl "$baseUrl/api/remotes" \
${if (settings.requireAuth) "  -H \"Authorization: Bearer ${settings.apiToken}\"\n" else ""}
# 4. Routine sofort ausführen (Beispiel ID 1)
curl -X POST "$baseUrl/api/routines/1/run" \
${if (settings.requireAuth) "  -H \"Authorization: Bearer ${settings.apiToken}\"" else ""}
        """.trimIndent()
    }

    fun mqttControlExamples(
        settings: BridgeSettings,
        remotes: List<IrRemoteEntity>,
        signals: List<IrSignalEntity>,
    ): String {
        val devId = FlipperIrParser.toSlug(settings.haDeviceId.ifBlank { "ir_bridge" })
        val broker = settings.haMqttHost.ifBlank { "192.168.178.10" }
        val port = settings.haMqttPort
        val remote = remotes.firstOrNull()?.name ?: "Remote6 (LED)"
        val remoteSlug = FlipperIrParser.toSlug(remote)
        val firstSig = signals.firstOrNull()
        val secondSig = signals.getOrNull(1) ?: firstSig
        val button1 = firstSig?.displayName ?: "An"
        val button2 = secondSig?.displayName ?: "Blau"
        val btn1Slug = FlipperIrParser.toSlug(button1)
        val sigId = firstSig?.id ?: 1L
        val authFlags = if (settings.haMqttUser.isNotBlank()) {
            "-u \"${settings.haMqttUser}\" -P \"<PASSWORT>\" "
        } else ""

        return """
# =====================================================================
# IR-Bridge Smart-MQTT-Struktur (Remote-Editing ohne Glättung!)
# =====================================================================
# Gerät / Remote / Taste: irbridge/$devId/<remote>/<function>
# Plan-Steuerung:         irbridge/$devId/plan/<planSlug>/{enable|activate_only|edit|rename|clone|delete|export|simulate|replace|add_routine}
# Routinen & Schritte:    irbridge/$devId/rt/<id>/{run|enable|set|time|hour|minute|days|jitter|chance|interval|name|profile|clone|delete|export|test}
#                         irbridge/$devId/rt/<id>/steps/{set|add|<index>/set|<index>/delete}
# Broadcast (alle):       irbridge/all/#
#
# Retained Live-States (für HA, Node-RED, MQTT Explorer):
#   irbridge/$devId/state/schema              -> Selbstbeschreibendes Topic-Verzeichnis
#   irbridge/$devId/state/catalog             -> Vollständiger Katalog (Remotes, Pläne, Routinen, Settings)
#   irbridge/$devId/state/plans               -> Alle Pläne + aktiver Plan
#   irbridge/$devId/state/plans/<planSlug>    -> Exaktes, importierbares Plan-JSON
#   irbridge/$devId/state/routines/<id>       -> Exaktes Routine-JSON inkl. Schritte
#   irbridge/$devId/state/active_plan         -> Aktiver Plan | MIXED | NONE
#   irbridge/$devId/state/simulation          -> Ergebnis von simulate
#   irbridge/$devId/state/export              -> JSON-Export / Backup
#   irbridge/$devId/state/last_result         -> {ok, action, request_id, message, data}

# --- 1. Pläne aus der Ferne verwalten ---
# Plan exklusiv aktivieren ("X-Mas" oder "NONE")
mosquitto_pub -h $broker -p $port $authFlags\
  -t "irbridge/$devId/plans/activate_only" -m "X-Mas"

# Plan im Block bearbeiten (Name + exakte Verschiebung ohne Rundung!)
mosquitto_pub -h $broker -p $port $authFlags\
  -t "irbridge/$devId/plan/x_mas/edit" \
  -m '{"new_name":"X-Mas","time_shift_minutes":-15,"jitter_delta_minutes":5,"chance_delta_percent":0,"request_id":"req-1"}'

# Plan klonen / exportieren / Zufalls-Tag simulieren
mosquitto_pub -h $broker -p $port $authFlags\
  -t "irbridge/$devId/plan/x_mas/clone" \
  -m '{"target":"X-Mas Urlaub","enabled":false}'
mosquitto_pub -h $broker -p $port $authFlags\
  -t "irbridge/$devId/plan/x_mas/export" -m ""
mosquitto_pub -h $broker -p $port $authFlags\
  -t "irbridge/$devId/plan/x_mas/simulate" \
  -m '{"day":"Fr","seed":42}'

# Kompletten Plan importieren oder atomar ersetzen
mosquitto_pub -h $broker -p $port $authFlags\
  -t "irbridge/$devId/plans/import" \
  -m '{"profile":"Urlaub","replace_plan":true,"pause_others":false,"routines":[{"name":"Abend","hour":17,"minute":25,"days":["Mo","Fr"],"jitter_minutes":55,"execution_chance":75,"steps":[{"remote":"$remote","button":"$button1","delay_minutes":65,"delay_jitter_percent":55,"repeat":2},{"remote":"$remote","button":"$button2","delay_ms":0,"repeat":2}]}]}'

# Eingebautes X-Mas-Preset neu laden
mosquitto_pub -h $broker -p $port $authFlags\
  -t "irbridge/$devId/plans/load_preset" \
  -m '{"preset":"X-Mas","replace":true,"pause_others":false}'

# --- 2. Einzelne Routine & Schritte PATCHen (nur geänderte Felder!) ---
mosquitto_pub -h $broker -p $port $authFlags\
  -t "irbridge/$devId/rt/1/set" \
  -m '{"time":"17:25","jitter_minutes":55,"execution_chance":85,"days":["Mo","Mi","Fr"],"profile":"X-Mas"}'

# Einzelfeld-Topics (ideal für HA-Automation / Slider)
mosquitto_pub -h $broker -p $port $authFlags-t "irbridge/$devId/rt/1/time" -m "18:05"
mosquitto_pub -h $broker -p $port $authFlags-t "irbridge/$devId/rt/1/jitter" -m "55"
mosquitto_pub -h $broker -p $port $authFlags-t "irbridge/$devId/rt/1/chance" -m "65"
mosquitto_pub -h $broker -p $port $authFlags-t "irbridge/$devId/rt/1/days" -m "Mo,Mi,Fr"

# Einzelnen Schritt (Index 1) exakt ändern oder neuen Schritt hinzufügen
mosquitto_pub -h $broker -p $port $authFlags\
  -t "irbridge/$devId/rt/1/steps/1/set" \
  -m '{"delay_minutes":14,"delay_jitter_percent":50,"repeat":1}'
mosquitto_pub -h $broker -p $port $authFlags\
  -t "irbridge/$devId/rt/1/steps/add" \
  -m '{"remote":"$remote","button":"$button2","delay_minutes":30,"delay_jitter_percent":55,"index":1}'

# Zeitraffer-Test (600x schneller, dry_run=true)
mosquitto_pub -h $broker -p $port $authFlags\
  -t "irbridge/$devId/rt/1/test" \
  -m '{"speed":600,"dry_run":true}'

# --- 3. Tasten, Remotes & Einstellungen fernsteuern ---
mosquitto_pub -h $broker -p $port $authFlags\
  -t "irbridge/$devId/$remoteSlug/$btn1Slug" -m ""
mosquitto_pub -h $broker -p $port $authFlags\
  -t "irbridge/$devId/send" \
  -m '{"remote":"$remote","button":"$button1","repeat":1}'
mosquitto_pub -h $broker -p $port $authFlags\
  -t "irbridge/$devId/button/update" \
  -m '{"signal_id":$sigId,"name":"$button1 (Wohnzimmer)","repeat":2}'
mosquitto_pub -h $broker -p $port $authFlags\
  -t "irbridge/$devId/remote/$remoteSlug/rename" -m "$remote"
mosquitto_pub -h $broker -p $port $authFlags\
  -t "irbridge/$devId/settings/set" \
  -m '{"legacy_mode":true,"default_repeat":2,"low_power_mode":true}'
mosquitto_pub -h $broker -p $port $authFlags\
  -t "irbridge/$devId/schema" -m ""
mosquitto_pub -h $broker -p $port $authFlags\
  -t "irbridge/all/sync" -m ""
        """.trimIndent()
    }
}
