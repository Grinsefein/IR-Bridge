package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.IrRemoteEntity
import com.example.data.IrSignalEntity
import com.example.data.RoutineWithSteps
import com.example.ir.FlipperIrParser
import com.example.routine.RecommendationEngine
import com.example.routine.RoutineJsonCodec
import com.example.ui.theme.JetBrainsMonoFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader

import androidx.compose.material3.Switch

@Composable
fun RoutineImportSheet(
    routines: List<RoutineWithSteps>,
    remotes: List<IrRemoteEntity>,
    signals: List<IrSignalEntity>,
    existingProfiles: List<String> = emptyList(),
    onImportJson: (json: String, profileOverride: String?, pauseOthers: Boolean) -> Unit,
    onExportAllToFile: ((fileName: String, jsonContent: String) -> Unit)? = null,
    onShowCopyToast: (String) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var selectedTab by remember { mutableIntStateOf(0) } // 0=Import, 1=Format, 2=Tasten
    var jsonInput by remember { mutableStateOf("") }
    var targetProfile by remember { mutableStateOf("") }
    var pauseOthers by remember { mutableStateOf(false) }
    var validationErrors by remember { mutableStateOf<List<String>>(emptyList()) }
    var validationInfo by remember { mutableStateOf<String?>(null) }

    val quickProfileChips = remember(existingProfiles) {
        (existingProfiles + listOf("X-Mas", "Urlaub", "Alltag", "Standard")).distinct().take(6)
    }

    val fullSpecText = remember(remotes, signals) {
        RoutineJsonCodec.buildFormatAndInventoryText(remotes, signals)
    }
    val sampleJson = remember(remotes, signals) {
        RoutineJsonCodec.sampleRoutineJson(remotes, signals)
    }
    val signalsByRemote = remember(signals) { signals.groupBy { it.remoteId } }

    fun copyText(label: String, content: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, content))
        onShowCopyToast("$label kopiert")
    }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val content = withContext(Dispatchers.IO) {
                    try {
                        context.contentResolver.openInputStream(uri)?.use { stream ->
                            BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).readText()
                        }
                    } catch (_: Exception) {
                        null
                    }
                }
                if (!content.isNullOrBlank()) {
                    jsonInput = content
                    if (targetProfile.isBlank()) {
                        RoutineJsonCodec.detectProfileName(content)?.let { targetProfile = it }
                    }
                    validationErrors = emptyList()
                    validationInfo = "Datei geladen (${content.length} Zeichen). Prüfe Vorschau oder importiere direkt."
                } else {
                    validationErrors = listOf("Datei konnte nicht gelesen werden.")
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Routinen importieren", style = MaterialTheme.typography.titleLarge)
                Text(
                    text = "JSON einfügen, Format kopieren & verfügbare Tasten einsehen",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = onClose) { Text("Schließen") }
        }

        // Reiter: Import / Format / Tasten
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = selectedTab == 0,
                onClick = { selectedTab = 0 },
                label = { Text("Importieren") },
                modifier = Modifier.testTag("routine_import_tab_import"),
            )
            FilterChip(
                selected = selectedTab == 1,
                onClick = { selectedTab = 1 },
                label = { Text("Format & Schema") },
                modifier = Modifier.testTag("routine_import_tab_format"),
            )
            FilterChip(
                selected = selectedTab == 2,
                onClick = { selectedTab = 2 },
                label = { Text("Tasten (${signals.size})") },
                modifier = Modifier.testTag("routine_import_tab_commands"),
            )
        }

        when (selectedTab) {
            0 -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilledTonalButton(
                        onClick = { filePicker.launch(arrayOf("application/json", "text/plain", "*/*")) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("pick_routine_json_button"),
                    ) {
                        Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(".json Datei")
                    }
                    OutlinedButton(
                        onClick = {
                            jsonInput = com.example.routine.XmasPresetPlan.JSON_CONTENT
                            targetProfile = com.example.routine.XmasPresetPlan.PROFILE_NAME
                            validationErrors = emptyList()
                            validationInfo = "X-Mas Plan (12 Routinen, ungeglättet) geladen."
                        },
                        modifier = Modifier.testTag("load_xmas_routine_json_button"),
                    ) {
                        Text("X-Mas")
                    }
                    OutlinedButton(
                        onClick = {
                            jsonInput = sampleJson
                            validationErrors = emptyList()
                            validationInfo = "Beispiel geladen – anpassen und importieren."
                        },
                        modifier = Modifier.testTag("load_sample_routine_json_button"),
                    ) {
                        Text("Beispiel")
                    }
                }

                if (routines.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = {
                                val exported = RoutineJsonCodec.exportRoutinesJson(routines, remotes, signals)
                                copyText("Routinen-Backup JSON", exported)
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Kopieren (${routines.size})")
                        }
                        if (onExportAllToFile != null) {
                            FilledTonalButton(
                                onClick = {
                                    val exported = RoutineJsonCodec.exportRoutinesJson(routines, remotes, signals)
                                    onExportAllToFile("irbridge_routinen_backup.json", exported)
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("export_all_routines_file_button"),
                            ) {
                                Icon(Icons.Outlined.FileDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(".json speichern")
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = jsonInput,
                    onValueChange = {
                        jsonInput = it
                        if (targetProfile.isBlank()) {
                            RoutineJsonCodec.detectProfileName(it)?.let { detected -> targetProfile = detected }
                        }
                        validationErrors = emptyList()
                        validationInfo = null
                    },
                    label = { Text("Routinen-JSON") },
                    placeholder = { Text("{\"profile\": \"X-Mas\", \"routines\": [ ... ]}") },
                    minLines = 6,
                    maxLines = 12,
                    textStyle = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("routine_json_input"),
                )

                OutlinedTextField(
                    value = targetProfile,
                    onValueChange = { targetProfile = it },
                    label = { Text("Plan / Profil (optional)") },
                    placeholder = { Text("z. B. X-Mas Urlaub (leer = aus JSON / Standard)") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("routine_import_profile_input"),
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    quickProfileChips.forEach { chip ->
                        FilterChip(
                            selected = targetProfile.equals(chip, ignoreCase = true),
                            onClick = { targetProfile = if (targetProfile == chip) "" else chip },
                            label = { Text(chip) },
                        )
                    }
                }

                if (routines.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                            Text("Andere Pläne pausieren", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Aktiviert direkt nur den importierten Plan",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = pauseOthers, onCheckedChange = { pauseOthers = it })
                    }
                }

                validationInfo?.let { info ->
                    Text(
                        text = info,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                }

                if (validationErrors.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            validationErrors.forEach { err ->
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.Top,
                                ) {
                                    Icon(
                                        Icons.Outlined.WarningAmber,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = err,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                    )
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            val override = targetProfile.trim().takeIf { it.isNotEmpty() }
                            val res = RoutineJsonCodec.parse(jsonInput, remotes, signals, override)
                            validationErrors = res.errors + res.warnings
                            validationInfo = if (res.drafts.isNotEmpty()) {
                                val stepCount = res.drafts.sumOf { it.steps.size }
                                val profiles = res.drafts.map { it.routine.profileName }.distinct().joinToString(", ")
                                "Gültig: ${res.drafts.size} Routine(n), $stepCount Schritte · Plan: $profiles"
                            } else {
                                null
                            }
                        },
                        enabled = jsonInput.isNotBlank(),
                        modifier = Modifier.testTag("validate_routine_json_button"),
                    ) {
                        Text("Prüfen")
                    }
                    Button(
                        onClick = {
                            val override = targetProfile.trim().takeIf { it.isNotEmpty() }
                            val res = RoutineJsonCodec.parse(jsonInput, remotes, signals, override)
                            if (res.drafts.isEmpty()) {
                                validationErrors = res.errors.ifEmpty { listOf("Keine gültige Routine erkannt.") }
                                validationInfo = null
                            } else {
                                onImportJson(jsonInput, override, pauseOthers)
                                onClose()
                            }
                        },
                        enabled = jsonInput.isNotBlank(),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("confirm_import_routines_button"),
                    ) {
                        Icon(Icons.Outlined.FileUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Importieren")
                    }
                }
            }

            1 -> {
                Text(
                    text = "Dieses JSON-Format funktioniert sowohl für den Datei-/Text-Import hier als auch für MQTT (routines/create). Der Kopier-Block enthält automatisch alle deine aktuell importierten Fernbedienungen & Tasten.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FilledTonalButton(
                    onClick = { copyText("Format & Tastenliste", fullSpecText) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("copy_routine_format_button"),
                ) {
                    Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Format + alle verfügbaren Tasten kopieren")
                }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.background,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Text(
                        text = fullSpecText,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp)
                            .verticalScroll(rememberScrollState())
                            .horizontalScroll(rememberScrollState())
                            .padding(12.dp),
                    )
                }
            }

            2 -> {
                if (remotes.isEmpty()) {
                    Text(
                        text = "Noch keine .ir-Dateien importiert. Bitte lade zuerst mindestens eine Fernbedienung im Tab „Tasten“.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(
                        text = "Tippe auf das Kopier-Symbol bei einer Taste, um ein fertiges JSON-Schritt-Snippet in die Zwischenablage zu legen.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FilledTonalButton(
                        onClick = { copyText("Tasten-Referenz", fullSpecText) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Alle Fernbedienungen & Tasten kopieren")
                    }

                    remotes.forEach { remote ->
                        val rSigs = signalsByRemote[remote.id].orEmpty()
                        val rSlug = FlipperIrParser.toSlug(remote.name)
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
                                Text(
                                    text = "${remote.name}  (slug: $rSlug · ID ${remote.id})",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                rSigs.forEach { sig ->
                                    val role = remember(sig.id, sig.displayName, sig.roleOverride) {
                                        RecommendationEngine.classifySignal(sig).role.labelDe
                                    }
                                    val origHint = if (sig.originalName != sig.displayName) {
                                        " · orig: ${sig.originalName}"
                                    } else ""
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = sig.displayName,
                                                style = MaterialTheme.typography.bodyMedium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = "signal_id=${sig.id} · $role$origHint",
                                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        IconButton(
                                            onClick = {
                                                val snippet = "{\"remote\":\"${remote.name}\",\"button\":\"${sig.displayName}\",\"delay_minutes\":30,\"delay_jitter_percent\":25,\"repeat\":1}"
                                                copyText("Schritt \"${sig.displayName}\"", snippet)
                                            },
                                        ) {
                                            Icon(
                                                Icons.Outlined.ContentCopy,
                                                contentDescription = "JSON-Schritt für ${sig.displayName} kopieren",
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
    }
}
