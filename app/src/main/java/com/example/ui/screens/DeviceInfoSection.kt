package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatteryStd
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ui.components.StatusLedPill
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.util.AppVersion
import com.example.util.DeviceDiagnostics
import com.example.util.DeviceTelemetry
import java.util.Locale

@Composable
fun DeviceInfoSection(
    telemetry: DeviceTelemetry,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val apiSupported = telemetry.sdkInt >= AppVersion.minSdk
    var showAllThermals by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("device_info_section"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 1. Kompatibilität & System
        InfoGroupCard(
            icon = Icons.Outlined.PhoneAndroid,
            title = "Gerät & System",
            trailing = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    StatusLedPill(
                        label = if (apiSupported) "API ${AppVersion.minSdk}+ OK" else "Inkompatibel",
                        dotColor = if (apiSupported) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error,
                    )
                    IconButton(
                        onClick = onRefresh,
                        modifier = Modifier.testTag("refresh_device_info_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = "Geräteinformationen aktualisieren",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            },
        ) {
            InfoMetricRow("Modell", "${telemetry.manufacturer} ${telemetry.model}")
            InfoMetricRow("Codename / Board", "${telemetry.deviceCode} · ${telemetry.board}")
            InfoMetricRow("Android", "${telemetry.androidRelease} (API ${telemetry.sdkInt})")
            telemetry.securityPatch?.let { patch ->
                InfoMetricRow("Sicherheitspatch", patch)
            }
            InfoMetricRow("Laufzeit (Uptime)", DeviceDiagnostics.formatDuration(telemetry.uptimeMs))
            InfoMetricRow("Display", telemetry.displaySummary)
            InfoMetricRow(
                label = "IR-Sender",
                value = if (telemetry.hasIrEmitter) "Aktiv (${telemetry.irFrequencies})" else "Nicht erkannt",
                valueColor = if (telemetry.hasIrEmitter) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.tertiary,
            )
            InfoMetricRow(
                label = "WLAN-IP",
                value = buildString {
                    append(telemetry.localIp ?: "Nicht verbunden")
                    if (telemetry.vpnActive) append(" (VPN)")
                },
            )
            Text(
                text = AppVersion.s5MiniCompatibilityNote(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.padding(top = 2.dp),
            )
        }

        // 2. Akku & Temperatur
        InfoGroupCard(
            icon = Icons.Outlined.BatteryStd,
            title = "Akku & Temperatur",
        ) {
            val battTempColor = when {
                telemetry.batteryTempC == null -> MaterialTheme.colorScheme.onSurfaceVariant
                telemetry.batteryTempC >= 45f -> MaterialTheme.colorScheme.error
                telemetry.batteryTempC >= 38f -> MaterialTheme.colorScheme.tertiary
                else -> MaterialTheme.colorScheme.secondary
            }
            InfoMetricRow(
                label = "Akku-Stand",
                value = if (telemetry.batteryPercent >= 0) {
                    "${telemetry.batteryPercent}% · ${telemetry.batteryStatus}"
                } else {
                    telemetry.batteryStatus
                },
            )
            InfoMetricRow("Quelle", telemetry.batteryPlugged)
            InfoMetricRow(
                label = "Akku-Temperatur",
                value = DeviceDiagnostics.formatTemp(telemetry.batteryTempC),
                valueColor = battTempColor,
            )
            InfoMetricRow(
                label = "Spannung",
                value = telemetry.batteryVoltageMv?.let {
                    String.format(Locale.GERMANY, "%.2f V (%d mV)", it / 1000f, it)
                } ?: "—",
            )
            InfoMetricRow(
                label = "Zustand",
                value = buildString {
                    append(telemetry.batteryHealth)
                    telemetry.batteryTech?.let { append(" · $it") }
                },
            )
        }

        // 3. CPU, Last & Thermal-Zonen
        InfoGroupCard(
            icon = Icons.Outlined.Memory,
            title = "CPU, Last & SoC-Temperatur",
        ) {
            val cpuTempColor = when {
                telemetry.primaryCpuTempC == null -> MaterialTheme.colorScheme.onSurfaceVariant
                telemetry.primaryCpuTempC >= 76f -> MaterialTheme.colorScheme.error
                telemetry.primaryCpuTempC >= 60f -> MaterialTheme.colorScheme.tertiary
                else -> MaterialTheme.colorScheme.secondary
            }
            InfoMetricRow("Kerne & ABI", "${telemetry.cpuCores} Kerne · ${telemetry.cpuAbis}")
            InfoMetricRow(
                label = "CPU/SoC-Temp",
                value = telemetry.primaryCpuTempC?.let { DeviceDiagnostics.formatTemp(it) }
                    ?: "Gesperrt (SELinux)",
                valueColor = cpuTempColor,
            )
            InfoMetricRow(
                label = "Taktfrequenz",
                value = telemetry.cpuFreqSummary ?: "Gesperrt (SELinux)",
                valueColor = if (telemetry.cpuFreqSummary != null) {
                    MaterialTheme.colorScheme.onBackground
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            InfoMetricRow(
                label = "System-CPU-Last",
                value = telemetry.systemCpuUsagePercent?.let {
                    String.format(Locale.GERMANY, "%.1f %%", it)
                } ?: "Nicht lesbar",
                valueColor = if (telemetry.systemCpuUsagePercent != null) {
                    MaterialTheme.colorScheme.onBackground
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            InfoMetricRow(
                label = "Load Avg (1/5/15m)",
                value = telemetry.loadAvg ?: "Gesperrt (SELinux)",
                valueColor = if (telemetry.loadAvg != null) {
                    MaterialTheme.colorScheme.onBackground
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            InfoMetricRow(
                label = "App-CPU-Zeit",
                value = DeviceDiagnostics.formatDuration(telemetry.appCpuTimeMs),
            )

            if (telemetry.cpuTempReadings.size > 1) {
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant,
                    modifier = Modifier.padding(vertical = 2.dp),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { showAllThermals = !showAllThermals }
                        .padding(horizontal = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Alle Temperatursensoren (${telemetry.cpuTempReadings.size})",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Icon(
                        imageVector = if (showAllThermals) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        contentDescription = if (showAllThermals) "Sensoren einklappen" else "Sensoren anzeigen",
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
                if (showAllThermals) {
                    telemetry.cpuTempReadings.forEach { reading ->
                        InfoMetricRow(
                            label = reading.label,
                            value = DeviceDiagnostics.formatTemp(reading.tempCelsius),
                        )
                    }
                }
            }
        }

        // 4. Arbeitsspeicher & Speicherplatz
        InfoGroupCard(
            icon = Icons.Outlined.Storage,
            title = "RAM & Speicher",
        ) {
            val usedRam = (telemetry.ramTotalBytes - telemetry.ramAvailableBytes).coerceAtLeast(0L)
            InfoMetricRow(
                label = "RAM belegt",
                value = "${DeviceDiagnostics.formatBytes(usedRam)} / ${DeviceDiagnostics.formatBytes(telemetry.ramTotalBytes)} (${telemetry.ramUsedPercent}%)",
                valueColor = when {
                    telemetry.ramLowMemory || telemetry.ramUsedPercent >= 88 -> MaterialTheme.colorScheme.error
                    telemetry.ramUsedPercent >= 75 -> MaterialTheme.colorScheme.tertiary
                    else -> MaterialTheme.colorScheme.onBackground
                },
            )
            LinearProgressIndicator(
                progress = { (telemetry.ramUsedPercent / 100f).coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp),
                color = when {
                    telemetry.ramLowMemory || telemetry.ramUsedPercent >= 88 -> MaterialTheme.colorScheme.error
                    telemetry.ramUsedPercent >= 75 -> MaterialTheme.colorScheme.tertiary
                    else -> MaterialTheme.colorScheme.secondary
                },
            )
            InfoMetricRow(
                label = "RAM frei",
                value = buildString {
                    append(DeviceDiagnostics.formatBytes(telemetry.ramAvailableBytes))
                    if (telemetry.isLowRamDevice) append(" · Low-RAM")
                },
            )
            InfoMetricRow(
                label = "App-Heap (JVM)",
                value = "${DeviceDiagnostics.formatBytes(telemetry.appHeapUsedBytes)} / ${DeviceDiagnostics.formatBytes(telemetry.appHeapMaxBytes)}",
            )
            val usedStorage = (telemetry.storageTotalBytes - telemetry.storageFreeBytes).coerceAtLeast(0L)
            val storagePct = if (telemetry.storageTotalBytes > 0L) {
                ((usedStorage * 100.0) / telemetry.storageTotalBytes).toInt().coerceIn(0, 100)
            } else {
                0
            }
            InfoMetricRow(
                label = "Interner Speicher",
                value = "${DeviceDiagnostics.formatBytes(telemetry.storageFreeBytes)} frei ($storagePct% belegt)",
            )
            InfoMetricRow(
                label = "Gesamtgröße",
                value = DeviceDiagnostics.formatBytes(telemetry.storageTotalBytes),
            )
        }
    }
}

@Composable
private fun InfoGroupCard(
    icon: ImageVector,
    title: String,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.background,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                    )
                }
                trailing?.invoke()
            }
            content()
        }
    }
}

@Composable
private fun InfoMetricRow(
    label: String,
    value: String,
    valueColor: Color = MaterialTheme.colorScheme.onBackground,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 8.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = JetBrainsMonoFamily,
                fontWeight = FontWeight.Medium,
            ),
            color = valueColor,
            textAlign = TextAlign.End,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
    }
}
