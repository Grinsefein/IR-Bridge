package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatterySaver
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Healing
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.rounded.BookmarkAdded
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.BridgeSettings
import com.example.data.IrRemoteEntity
import com.example.data.IrSignalEntity
import com.example.data.TxLogEntity
import com.example.ir.FlipperIrParser
import com.example.ir.IrHardwareInfo
import com.example.server.BridgeServerState
import com.example.server.HaMqttState
import com.example.server.MqttConnectionStatus
import com.example.ui.components.SectionCard
import com.example.ui.components.StatusLedPill
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.util.CodeTemplates
import com.example.util.DiscoveredServiceType
import com.example.util.HealPhase
import com.example.util.LanScanState
import com.example.util.NetworkHealState
import com.example.util.WifiAutoHealer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun BridgeScreen(
    serverState: BridgeServerState,
    mqttState: HaMqttState,
    lanScanState: LanScanState,
    networkHealState: NetworkHealState,
    vpnActive: Boolean,
    settings: BridgeSettings,
    localIp: String?,
    batteryPercent: Int,
    ignoringBatteryOptimizations: Boolean,
    hardwareInfo: IrHardwareInfo,
    remotes: List<IrRemoteEntity>,
    signals: List<IrSignalEntity>,
    logs: List<TxLogEntity>,
    onStartServer: () -> Unit,
    onStopServer: () -> Unit,
    onStartLanScan: () -> Unit,
    onRunNetworkHeal: () -> Unit,
    onSaveCurrentWifi: () -> Unit,
    onClearRememberedWifi: () -> Unit,
    onApplyMqtt: (enabled: Boolean, host: String, port: Int, user: String, pass: String, deviceId: String, deviceName: String, prefix: String) -> Unit,
    onSyncMqttNow: () -> Unit,
    onRequestBatteryExemption: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onRefreshInfo: () -> Unit,
    onRegenerateToken: () -> Unit,
    onUpdateSettings: ((BridgeSettings) -> BridgeSettings) -> Unit,
    onTestHaUrl: (String) -> Unit,
    onClearLogs: () -> Unit,
    onShowCopyToast: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var showToken by remember { mutableStateOf(false) }
    var showMqttPassword by remember { mutableStateOf(false) }
    var selectedSnippet by remember { mutableIntStateOf(0) }
    var portInput by remember(settings.serverPort) { mutableStateOf(settings.serverPort.toString()) }
    var haUrlInput by remember(settings.haBaseUrl) { mutableStateOf(settings.haBaseUrl) }

    var mqttHost by remember(settings.haMqttHost) { mutableStateOf(settings.haMqttHost) }
    var mqttPort by remember(settings.haMqttPort) { mutableStateOf(settings.haMqttPort.toString()) }
    var mqttUser by remember(settings.haMqttUser) { mutableStateOf(settings.haMqttUser) }
    var mqttPass by remember(settings.haMqttPassword) { mutableStateOf(settings.haMqttPassword) }
    var mqttDeviceId by remember(settings.haDeviceId) { mutableStateOf(settings.haDeviceId) }
    var mqttDeviceName by remember(settings.haDeviceName) { mutableStateOf(settings.haDeviceName) }
    var mqttPrefix by remember(settings.haDiscoveryPrefix) { mutableStateOf(settings.haDiscoveryPrefix) }

    val activeDeviceSlug = remember(mqttDeviceId) {
        FlipperIrParser.toSlug(mqttDeviceId.ifBlank { "ir_bridge" })
    }

    val displayIp = localIp ?: serverState.localIp ?: "192.168.x.x"
    val baseUrl = "http://$displayIp:${settings.serverPort}"

    val snippetCode = remember(selectedSnippet, displayIp, settings, remotes, signals) {
        when (selectedSnippet) {
            0 -> CodeTemplates.mqttControlExamples(settings, remotes, signals)
            1 -> CodeTemplates.lovelaceDashboardCard(settings, remotes, signals)
            2 -> CodeTemplates.homeAssistantYaml(displayIp, settings, remotes, signals)
            3 -> CodeTemplates.dockerCompose247(displayIp, settings)
            4 -> CodeTemplates.systemdService247(displayIp, settings)
            5 -> CodeTemplates.pythonProxy247(displayIp, settings)
            6 -> CodeTemplates.homeAssistantAutomation(remotes, signals)
            else -> CodeTemplates.curlExamples(displayIp, settings, remotes, signals)
        }
    }

    fun copyToClipboard(label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, text))
        onShowCopyToast("$label kopiert")
    }

    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier.fillMaxSize(),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Bridge & HA", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        text = "Lokale REST-API & Home Assistant Integration",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(
                    onClick = onRefreshInfo,
                    modifier = Modifier.testTag("refresh_bridge_info_button"),
                ) {
                    Icon(Icons.Outlined.Refresh, contentDescription = "Status aktualisieren")
                }
            }
        }

        // Server Status Card
        item {
            SectionCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (serverState.running) MaterialTheme.colorScheme.secondaryContainer
                                        else MaterialTheme.colorScheme.surfaceVariant
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Lan,
                                    contentDescription = null,
                                    tint = if (serverState.running) MaterialTheme.colorScheme.secondary
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Column {
                                Text("HTTP-Bridge Server", style = MaterialTheme.typography.titleMedium)
                                StatusLedPill(
                                    label = if (serverState.running) "Online" else "Gestoppt",
                                    dotColor = if (serverState.running) MaterialTheme.colorScheme.secondary
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        Switch(
                            checked = serverState.running,
                            onCheckedChange = { wantRun ->
                                if (wantRun) onStartServer() else onStopServer()
                            },
                            modifier = Modifier.testTag("bridge_server_switch"),
                        )
                    }

                    serverState.error?.let { err ->
                        Text(
                            text = "Fehler: $err",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }

                    // Endpoint URL
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = baseUrl,
                                    style = MaterialTheme.typography.titleSmall.copy(fontFamily = JetBrainsMonoFamily),
                                    color = MaterialTheme.colorScheme.secondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "Browser-Fernbedienung & REST-API im WLAN",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(
                                onClick = { copyToClipboard("URL", baseUrl) },
                                modifier = Modifier.testTag("copy_url_button"),
                            ) {
                                Icon(Icons.Outlined.ContentCopy, contentDescription = "URL kopieren", modifier = Modifier.size(18.dp))
                            }
                        }
                    }

                    // API Token Zeile
                    if (settings.requireAuth) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("API-Token", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(
                                        text = if (showToken) settings.apiToken else "••••••••••••••••",
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                IconButton(onClick = { showToken = !showToken }) {
                                    Icon(
                                        imageVector = if (showToken) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                        contentDescription = if (showToken) "Token verbergen" else "Token anzeigen",
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                IconButton(onClick = { copyToClipboard("API-Token", settings.apiToken) }) {
                                    Icon(Icons.Outlined.ContentCopy, contentDescription = "Token kopieren", modifier = Modifier.size(18.dp))
                                }
                                IconButton(onClick = onRegenerateToken) {
                                    Icon(Icons.Outlined.Refresh, contentDescription = "Token neu erzeugen", modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }

                    // Hardware-Infozeile
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "${hardwareInfo.deviceLabel} · ${hardwareInfo.frequencyRangesLabel}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (batteryPercent >= 0) {
                            Text(
                                text = "Akku $batteryPercent%",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        // Home Assistant MQTT Auto-Discovery (Empfohlener Integrationsmodus!)
        item {
            SectionCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val (mqttLabel, mqttColor) = when (mqttState.status) {
                        MqttConnectionStatus.CONNECTED ->
                            "Verbunden · ${mqttState.publishedEntities} Entitäten" to MaterialTheme.colorScheme.secondary
                        MqttConnectionStatus.CONNECTING ->
                            "Verbindet…" to MaterialTheme.colorScheme.tertiary
                        MqttConnectionStatus.ERROR ->
                            "Getrennt / Fehler" to MaterialTheme.colorScheme.error
                        MqttConnectionStatus.DISABLED ->
                            "Nicht aktiv" to MaterialTheme.colorScheme.onSurfaceVariant
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.primaryContainer),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Home,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                            Column {
                                Text("Home Assistant MQTT", style = MaterialTheme.typography.titleMedium)
                                StatusLedPill(label = mqttLabel, dotColor = mqttColor)
                            }
                        }
                    }

                    Text(
                        text = "Empfohlen: Registriert alle Tasten (auch umbenannte!), Routinen, Akku & Online-Status automatisch in Home Assistant – ganz ohne YAML.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    if (vpnActive) {
                        StatusLedPill(
                            label = "VPN aktiv · LAN wird direkt über WLAN geleitet",
                            dotColor = MaterialTheme.colorScheme.tertiary,
                        )
                    }

                    // Automatischer Netzwerk-Scanner (HA & MQTT)
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text("Automatische Server-Suche", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        text = lanScanState.statusText
                                            ?: "Findet Home Assistant (8123) & MQTT (1883) im WLAN",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                FilledTonalButton(
                                    onClick = onStartLanScan,
                                    enabled = !lanScanState.scanning,
                                    modifier = Modifier.testTag("scan_lan_button"),
                                ) {
                                    Icon(Icons.Outlined.Radar, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(if (lanScanState.scanning) "Scanne…" else "Scannen")
                                }
                            }

                            if (lanScanState.scanning) {
                                LinearProgressIndicator(
                                    progress = { (lanScanState.progressPercent / 100f).coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }

                            if (lanScanState.servers.isNotEmpty()) {
                                lanScanState.servers.forEach { server ->
                                    val isMqtt = server.type == DiscoveredServiceType.MQTT_BROKER
                                    Surface(
                                        onClick = {
                                            if (isMqtt) {
                                                mqttHost = server.host
                                                mqttPort = server.port.toString()
                                                onUpdateSettings { s ->
                                                    s.copy(haMqttHost = server.host, haMqttPort = server.port)
                                                }
                                                onShowCopyToast("MQTT-Broker ${server.host}:${server.port} übernommen")
                                            } else {
                                                val url = "http://${server.host}:${server.port}"
                                                haUrlInput = url
                                                val updateMqttToo = mqttHost.isBlank()
                                                if (updateMqttToo) {
                                                    mqttHost = server.host
                                                    mqttPort = "1883"
                                                }
                                                onUpdateSettings { s ->
                                                    s.copy(
                                                        haBaseUrl = url,
                                                        haMqttHost = if (updateMqttToo) server.host else s.haMqttHost,
                                                    )
                                                }
                                                onShowCopyToast(
                                                    if (updateMqttToo) "HA & MQTT-IP ${server.host} übernommen"
                                                    else "Home Assistant ${server.host} übernommen"
                                                )
                                            }
                                        },
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.surface,
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 12.dp, vertical = 10.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = "${server.type.labelDe} · ${server.host}:${server.port}",
                                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                                    color = if (isMqtt) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary,
                                                )
                                                Text(
                                                    text = server.detail,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                            Text(
                                                text = "Übernehmen",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    mqttState.lastError?.let { err ->
                        Text(
                            text = "MQTT-Fehler: $err",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = mqttHost,
                            onValueChange = { mqttHost = it },
                            label = { Text("Broker-IP (HA)") },
                            placeholder = { Text("192.168.178.10") },
                            singleLine = true,
                            modifier = Modifier
                                .weight(2f)
                                .testTag("mqtt_host_input"),
                        )
                        OutlinedTextField(
                            value = mqttPort,
                            onValueChange = { mqttPort = it.filter { c -> c.isDigit() }.take(5) },
                            label = { Text("Port") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = mqttUser,
                            onValueChange = { mqttUser = it },
                            label = { Text("Benutzer") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = mqttPass,
                            onValueChange = { mqttPass = it },
                            label = { Text("Passwort") },
                            singleLine = true,
                            visualTransformation = if (showMqttPassword) {
                                VisualTransformation.None
                            } else {
                                PasswordVisualTransformation()
                            },
                            trailingIcon = {
                                IconButton(onClick = { showMqttPassword = !showMqttPassword }) {
                                    Icon(
                                        imageVector = if (showMqttPassword) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                        contentDescription = if (showMqttPassword) "Passwort verbergen" else "Passwort anzeigen",
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = mqttDeviceName,
                            onValueChange = { mqttDeviceName = it },
                            label = { Text("Gerätename in HA") },
                            singleLine = true,
                            modifier = Modifier.weight(1.4f),
                        )
                        OutlinedTextField(
                            value = mqttPrefix,
                            onValueChange = { mqttPrefix = it },
                            label = { Text("Prefix") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                    }

                    OutlinedTextField(
                        value = mqttDeviceId,
                        onValueChange = { mqttDeviceId = it },
                        label = { Text("Geräte-ID (Multi-Client)") },
                        placeholder = { Text("z. B. wohnzimmer_s7") },
                        supportingText = {
                            Text(
                                text = "Hierarchie: irbridge/$activeDeviceSlug/<remote>/<taste> · Pläne: plan/<slug>/… · Routinen: rt/<id>/… · Schema: state/schema",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                            )
                        },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("mqtt_device_id_input"),
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = {
                                val parsedPort = mqttPort.toIntOrNull()?.coerceIn(1, 65535) ?: 1883
                                mqttPort = parsedPort.toString()
                                mqttDeviceId = activeDeviceSlug
                                onApplyMqtt(
                                    !settings.haMqttEnabled || mqttState.status == MqttConnectionStatus.ERROR,
                                    mqttHost,
                                    parsedPort,
                                    mqttUser,
                                    mqttPass,
                                    activeDeviceSlug,
                                    mqttDeviceName,
                                    mqttPrefix,
                                )
                            },
                            enabled = mqttHost.isNotBlank() || settings.haMqttEnabled,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("mqtt_connect_button"),
                        ) {
                            Text(
                                when {
                                    mqttState.status == MqttConnectionStatus.CONNECTED -> "Trennen"
                                    settings.haMqttEnabled && mqttState.status == MqttConnectionStatus.CONNECTING -> "Stoppen"
                                    else -> "Verbinden & Sync"
                                }
                            )
                        }
                        if (mqttState.status == MqttConnectionStatus.CONNECTED) {
                            OutlinedButton(
                                onClick = onSyncMqttNow,
                                modifier = Modifier.testTag("mqtt_sync_now_button"),
                            ) {
                                Icon(Icons.Outlined.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Sync")
                            }
                        }
                    }
                }
            }
        }

        // Automatische Netzwerk-Selbstheilung (Subnetz-Check, gemerktes WLAN, optional Root)
        item {
            SectionCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val (healLabel, healColor) = when (networkHealState.phase) {
                        HealPhase.HEALTHY -> "OK · Im Broker-Subnetz" to MaterialTheme.colorScheme.secondary
                        HealPhase.CHECKING -> "Prüft Subnetz…" to MaterialTheme.colorScheme.tertiary
                        HealPhase.SWITCHING -> "Wechselt WLAN…" to MaterialTheme.colorScheme.tertiary
                        HealPhase.FAILED -> "Aktion / Prüfung nötig" to MaterialTheme.colorScheme.error
                        HealPhase.IDLE -> when (networkHealState.sameSubnetAsBroker) {
                            true -> "Subnetz passt" to MaterialTheme.colorScheme.secondary
                            false -> "Falsches Subnetz!" to MaterialTheme.colorScheme.error
                            null -> "Bereit" to MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.secondaryContainer),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Healing,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.secondary,
                                )
                            }
                            Column {
                                Text("Auto-Netzwerk-Selbstheilung", style = MaterialTheme.typography.titleMedium)
                                StatusLedPill(label = healLabel, dotColor = healColor)
                            }
                        }
                        val isCurrentSaved = settings.lastGoodWifiSsid.isNotBlank() &&
                            networkHealState.currentSsid.isNotBlank() &&
                            settings.lastGoodWifiSsid.equals(networkHealState.currentSsid, ignoreCase = true)
                        IconButton(
                            onClick = onSaveCurrentWifi,
                            modifier = Modifier.testTag("save_current_wifi_button"),
                        ) {
                            Icon(
                                imageVector = if (isCurrentSaved) Icons.Rounded.BookmarkAdded else Icons.Outlined.BookmarkAdd,
                                contentDescription = if (isCurrentSaved) {
                                    "Aktuelles WLAN ist als Zielnetzwerk gespeichert"
                                } else {
                                    "Aktuelles WLAN als Zielnetzwerk speichern"
                                },
                                tint = if (isCurrentSaved) {
                                    MaterialTheme.colorScheme.secondary
                                } else {
                                    MaterialTheme.colorScheme.primary
                                },
                            )
                        }
                    }

                    Text(
                        text = "Tippe oben rechts auf das Speichern-Symbol, um das aktuelle WLAN fest als Zielnetzwerk zu hinterlegen. Bei Verbindungsfehlern versucht die Selbstheilung immer wieder, sich dorthin zu verbinden (bei Bedarf per Root/su).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            val activeIp = networkHealState.localIp.ifBlank { displayIp }
                            val subLabel = WifiAutoHealer.subnetLabel(activeIp, networkHealState.prefixLength)
                            Text(
                                text = "Aktuell: ${networkHealState.currentSsid.ifBlank { "WLAN unbekannt" }} · $subLabel",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                            )
                            Text(
                                text = "Gemerktes WLAN: ${settings.lastGoodWifiSsid.ifBlank { "(noch keins gelernt)" }}" +
                                    if (settings.lastGoodBrokerIp.isNotBlank()) " → ${settings.lastGoodBrokerIp}" else "",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                                color = MaterialTheme.colorScheme.secondary,
                            )
                            Text(
                                text = "Root (su): ${if (networkHealState.rootAvailable == true) "verfügbar" else "nicht erkannt"} · ${networkHealState.lastMessage}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    if (networkHealState.attemptsLog.isNotEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.background,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                networkHealState.attemptsLog.takeLast(5).forEach { line ->
                                    Text(
                                        text = line,
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }

                    SettingToggleRow(
                        title = "Automatische Selbstheilung",
                        subtitle = "Bei MQTT-Verbindungsfehlern automatisch Subnetz prüfen & WLAN wechseln",
                        checked = settings.autoHealNetwork,
                        onCheckedChange = { onUpdateSettings { s -> s.copy(autoHealNetwork = it) } },
                    )
                    SettingToggleRow(
                        title = "Root (su) nutzen, falls nötig",
                        subtitle = "Erlaubt wpa_cli / svc wifi Fallback, wenn Android den WLAN-Wechsel blockiert",
                        checked = settings.useRootForNetworkHeal,
                        onCheckedChange = { onUpdateSettings { s -> s.copy(useRootForNetworkHeal = it) } },
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = onRunNetworkHeal,
                            enabled = networkHealState.phase != HealPhase.CHECKING && networkHealState.phase != HealPhase.SWITCHING,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("heal_network_button"),
                        ) {
                            Text(
                                when (networkHealState.phase) {
                                    HealPhase.CHECKING -> "Prüft…"
                                    HealPhase.SWITCHING -> "Wechselt…"
                                    else -> "Jetzt prüfen & heilen"
                                }
                            )
                        }
                        if (settings.lastGoodWifiSsid.isNotBlank()) {
                            OutlinedButton(
                                onClick = onClearRememberedWifi,
                                modifier = Modifier.testTag("clear_remembered_wifi_button"),
                            ) {
                                Text("Merken löschen")
                            }
                        }
                    }
                }
            }
        }

        // 24/7 Hintergrundbetrieb & Akkuoptimierung
        item {
            SectionCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.BatterySaver,
                                contentDescription = null,
                                tint = if (ignoringBatteryOptimizations) {
                                    MaterialTheme.colorScheme.secondary
                                } else {
                                    MaterialTheme.colorScheme.tertiary
                                },
                            )
                            Column {
                                Text("24/7 Akkuoptimierung", style = MaterialTheme.typography.titleMedium)
                                StatusLedPill(
                                    label = if (ignoringBatteryOptimizations) "Deaktiviert · 24/7 bereit" else "Aktiv · bitte freigeben",
                                    dotColor = if (ignoringBatteryOptimizations) {
                                        MaterialTheme.colorScheme.secondary
                                    } else {
                                        MaterialTheme.colorScheme.tertiary
                                    },
                                )
                            }
                        }
                    }

                    Text(
                        text = if (ignoringBatteryOptimizations) {
                            "Die App darf dauerhaft im Hintergrund laufen. Für Xiaomi (MIUI) und Samsung (S4–S7) zusätzlich in den App-Einstellungen „Autostart“ erlauben."
                        } else {
                            "Ohne Ausnahme stoppt Android den HTTP-Server und geplante Routinen im Tiefschlaf."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (!ignoringBatteryOptimizations) {
                            Button(
                                onClick = onRequestBatteryExemption,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("request_battery_exemption_button"),
                            ) {
                                Text("Jetzt freigeben")
                            }
                        }
                        OutlinedButton(
                            onClick = onOpenAppSettings,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("open_app_settings_button"),
                        ) {
                            Icon(Icons.Outlined.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("App-Info / Autostart")
                        }
                    }
                }
            }
        }

        // Home Assistant & 24/7 Backend Code Generator
        item {
            SectionCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("24/7 Server & HA-Code", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = "Kein Termux oder screen nötig",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        FilledTonalButton(
                            onClick = { copyToClipboard("Code-Snippet", snippetCode) },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.testTag("copy_snippet_button"),
                        ) {
                            Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Kopieren")
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(
                            "MQTT API",
                            "HA Dashboard",
                            "HA YAML",
                            "Docker Compose",
                            "systemd",
                            "Python Proxy",
                            "HA Automation",
                            "cURL",
                        ).forEachIndexed { idx, label ->
                            FilterChip(
                                selected = selectedSnippet == idx,
                                onClick = { selectedSnippet = idx },
                                label = { Text(label) },
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.background,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Text(
                            text = snippetCode,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(12.dp),
                        )
                    }

                    // Optionaler HA-Erreichbarkeitstest
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = haUrlInput,
                            onValueChange = {
                                haUrlInput = it
                                onUpdateSettings { s -> s.copy(haBaseUrl = it) }
                            },
                            label = { Text("Home Assistant URL (optional)") },
                            placeholder = { Text("http://192.168.178.10:8123") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(
                            onClick = { onTestHaUrl(haUrlInput) },
                            modifier = Modifier.padding(top = 6.dp),
                        ) {
                            Text("Test")
                        }
                    }
                }
            }
        }

        // Einstellungen
        item {
            SectionCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("Einstellungen & alte Geräte", style = MaterialTheme.typography.titleMedium)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = portInput,
                            onValueChange = { portInput = it.filter { c -> c.isDigit() }.take(5) },
                            label = { Text("Server-Port") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        Button(
                            onClick = {
                                val parsed = portInput.toIntOrNull()?.coerceIn(1024, 65535) ?: 8080
                                portInput = parsed.toString()
                                onUpdateSettings { it.copy(serverPort = parsed) }
                                onShowCopyToast("Port auf $parsed gespeichert")
                            },
                            modifier = Modifier.padding(top = 6.dp),
                        ) {
                            Text("Übernehmen")
                        }
                    }

                    SettingToggleRow(
                        title = "Samsung Legacy-IR-Modus",
                        subtitle = "Optimiert Pulsfolgen für Galaxy S4, S5, S5 mini, S6 & S7",
                        checked = settings.legacySamsungMode,
                        onCheckedChange = { onUpdateSettings { s -> s.copy(legacySamsungMode = it) } },
                    )
                    SettingToggleRow(
                        title = "Token-Schutz (Bearer Auth)",
                        subtitle = "Verlangt API-Token für alle /api/*-Anfragen",
                        checked = settings.requireAuth,
                        onCheckedChange = { onUpdateSettings { s -> s.copy(requireAuth = it) } },
                    )
                    SettingToggleRow(
                        title = "Autostart nach Neustart",
                        subtitle = "Startet den HTTP-Server automatisch nach Boot",
                        checked = settings.autoStartServer,
                        onCheckedChange = { onUpdateSettings { s -> s.copy(autoStartServer = it) } },
                    )
                    SettingToggleRow(
                        title = "WakeLock aktiv halten",
                        subtitle = "Hält die WLAN-API im Standby erreichbar",
                        checked = settings.keepWakeLock,
                        onCheckedChange = { onUpdateSettings { s -> s.copy(keepWakeLock = it) } },
                    )
                    SettingToggleRow(
                        title = "Originalnamen anzeigen",
                        subtitle = "Zeigt den ursprünglichen .ir-Namen unter umbenannten Tasten",
                        checked = settings.showOriginalNames,
                        onCheckedChange = { onUpdateSettings { s -> s.copy(showOriginalNames = it) } },
                    )
                    SettingToggleRow(
                        title = "Dunkles Hardware-Design",
                        subtitle = "Stromsparend auf OLED-Displays (S4–S7)",
                        checked = settings.darkTheme,
                        onCheckedChange = { onUpdateSettings { s -> s.copy(darkTheme = it) } },
                    )
                    SettingToggleRow(
                        title = "Sparsamer UI-Modus (S5 mini)",
                        subtitle = "Ohne Übergangsanimationen für flüssiges Bedienen auf älteren Geräten",
                        checked = settings.lowPowerMode,
                        onCheckedChange = { onUpdateSettings { s -> s.copy(lowPowerMode = it) } },
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column {
                            Text("Standard-Wiederholungen", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Erhöht Reichweite bei schwacher IR-LED",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedButton(
                                onClick = {
                                    onUpdateSettings { s -> s.copy(defaultRepeat = (s.defaultRepeat - 1).coerceAtLeast(1)) }
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) { Text("−") }
                            Text(
                                "${settings.defaultRepeat}×",
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.padding(horizontal = 10.dp),
                            )
                            OutlinedButton(
                                onClick = {
                                    onUpdateSettings { s -> s.copy(defaultRepeat = (s.defaultRepeat + 1).coerceAtMost(5)) }
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) { Text("+") }
                        }
                    }
                }
            }
        }

        // App-Version, SemVer & Kompatibilität
        item {
            AppVersionAndAboutCard(
                hardwareInfo = hardwareInfo,
                onShowCopyToast = onShowCopyToast,
                lowPowerMode = settings.lowPowerMode,
            )
        }

        // Aktivitätsprotokoll
        item {
            SectionCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Sende-Protokoll (${logs.size})", style = MaterialTheme.typography.titleMedium)
                        if (logs.isNotEmpty()) {
                            TextButton(onClick = onClearLogs) {
                                Icon(Icons.Outlined.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Leeren")
                            }
                        }
                    }

                    if (logs.isEmpty()) {
                        Text(
                            text = "Noch keine Signale gesendet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        val fmt = remember { SimpleDateFormat("HH:mm:ss", Locale.GERMANY) }
                        logs.take(15).forEach { log ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(
                                            when {
                                                !log.success -> MaterialTheme.colorScheme.error
                                                log.simulated -> MaterialTheme.colorScheme.tertiary
                                                else -> MaterialTheme.colorScheme.secondary
                                            }
                                        ),
                                )
                                Text(
                                    text = fmt.format(Date(log.timestamp)),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                ) {
                                    Text(
                                        text = log.source,
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    )
                                }
                                Text(
                                    text = "${log.signalName} (${log.remoteName})",
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
