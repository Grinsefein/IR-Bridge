package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.unit.dp
import com.example.data.BridgeSettings
import com.example.ir.IrHardwareInfo
import com.example.ui.components.SectionCard
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.util.AppVersion
import com.example.util.DeviceDiagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
fun AppVersionAndAboutCard(
    hardwareInfo: IrHardwareInfo,
    onShowCopyToast: (String) -> Unit,
    modifier: Modifier = Modifier,
    initiallyExpanded: Boolean = false,
    lowPowerMode: Boolean = false,
) {
    val context = LocalContext.current
    var showChangelog by remember { mutableStateOf(initiallyExpanded) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var telemetry by remember { mutableStateOf(DeviceDiagnostics.collect(context, hardwareInfo)) }

    LaunchedEffect(refreshTick, lowPowerMode, hardwareInfo) {
        telemetry = withContext(Dispatchers.IO) {
            DeviceDiagnostics.collect(context, hardwareInfo)
        }
        val intervalMs = if (lowPowerMode) 6_000L else 3_000L
        delay(intervalMs)
        refreshTick++
    }

    SectionCard(modifier = modifier.testTag("app_version_card")) {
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
                            imageVector = Icons.Outlined.Info,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Column {
                        Text(
                            text = "App-Version & Über IR-Bridge",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = "Semantic Versioning (MAJOR.MINOR.PATCH)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            // Versions-Box
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "IR-Bridge ${AppVersion.displayVersion}",
                                style = MaterialTheme.typography.titleSmall.copy(
                                    fontFamily = JetBrainsMonoFamily,
                                    fontWeight = FontWeight.Bold,
                                ),
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.testTag("app_version_text"),
                            )
                            Text(
                                text = "Build ${AppVersion.code} · SemVer",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        FilledTonalButton(
                            onClick = {
                                val text = DeviceDiagnostics.formatDiagnosticsReport(telemetry)
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cm?.setPrimaryClip(ClipData.newPlainText("IR-Bridge Diagnose", text))
                                onShowCopyToast("Diagnose-Infos kopiert")
                            },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.testTag("copy_diagnostics_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.ContentCopy,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Diagnose")
                        }
                    }

                    Text(
                        text = AppVersion.SEMVER_EXPLANATION,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Erweiterte Geräte-Diagnose & Sensoren (Live)
            DeviceInfoSection(
                telemetry = telemetry,
                onRefresh = { refreshTick++ },
            )

            // Ausklappbarer Versionsverlauf (Changelog)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { showChangelog = !showChangelog }
                    .padding(horizontal = 4.dp, vertical = 6.dp)
                    .testTag("toggle_changelog_button"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Versionsverlauf (${AppVersion.changelog.size} Releases)",
                    style = MaterialTheme.typography.titleSmall,
                )
                Icon(
                    imageVector = if (showChangelog) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = if (showChangelog) "Versionsverlauf einklappen" else "Versionsverlauf ausklappen",
                )
            }

            if (showChangelog) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    AppVersion.changelog.forEachIndexed { idx, entry ->
                        if (idx > 0) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "v${entry.version} · ${entry.title}",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    color = if (idx == 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f),
                                )
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = if (idx == 0) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                ) {
                                    Text(
                                        text = entry.date,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (idx == 0) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    )
                                }
                            }
                            entry.highlights.forEach { bullet ->
                                Text(
                                    text = "• $bullet",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppSettingsModalSheet(
    settings: BridgeSettings,
    hardwareInfo: IrHardwareInfo,
    onUpdateSettings: ((BridgeSettings) -> BridgeSettings) -> Unit,
    onShowCopyToast: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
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
                    Icon(
                        imageVector = Icons.Outlined.Settings,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Column {
                        Text("App-Einstellungen", style = MaterialTheme.typography.titleLarge)
                        Text(
                            text = "IR-Bridge ${AppVersion.fullLabel}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("close_app_settings_button"),
                ) {
                    Text("Fertig")
                }
            }

            SectionCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("Darstellung & Leistung", style = MaterialTheme.typography.titleMedium)

                    QuickSettingSwitchRow(
                        title = "Dunkles Hardware-Design",
                        subtitle = "Stromsparend auf OLED-Displays (S4–S7)",
                        checked = settings.darkTheme,
                        onCheckedChange = { onUpdateSettings { s -> s.copy(darkTheme = it) } },
                    )
                    QuickSettingSwitchRow(
                        title = "Sparsamer UI-Modus (S5 mini)",
                        subtitle = "Ohne Übergangsanimationen für flüssiges Bedienen",
                        checked = settings.lowPowerMode,
                        onCheckedChange = { onUpdateSettings { s -> s.copy(lowPowerMode = it) } },
                    )
                    QuickSettingSwitchRow(
                        title = "Samsung Legacy-IR-Modus",
                        subtitle = "Optimiert Pulsfolgen für Galaxy S4, S5, S5 mini, S6 & S7",
                        checked = settings.legacySamsungMode,
                        onCheckedChange = { onUpdateSettings { s -> s.copy(legacySamsungMode = it) } },
                    )
                    QuickSettingSwitchRow(
                        title = "Originalnamen anzeigen",
                        subtitle = "Zeigt den ursprünglichen .ir-Namen unter Tasten",
                        checked = settings.showOriginalNames,
                        onCheckedChange = { onUpdateSettings { s -> s.copy(showOriginalNames = it) } },
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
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
                                modifier = Modifier.heightIn(min = 48.dp),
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
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text("+") }
                        }
                    }
                }
            }

            AppVersionAndAboutCard(
                hardwareInfo = hardwareInfo,
                onShowCopyToast = onShowCopyToast,
                initiallyExpanded = true,
                lowPowerMode = settings.lowPowerMode,
            )

            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun QuickSettingSwitchRow(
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
