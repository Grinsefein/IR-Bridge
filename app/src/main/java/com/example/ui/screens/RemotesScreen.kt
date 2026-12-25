package com.example.ui.screens

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SettingsRemote
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.BridgeSettings
import com.example.data.IrRemoteEntity
import com.example.data.IrSignalEntity
import com.example.ir.FlipperIrParser
import com.example.ir.IrHardwareInfo
import com.example.routine.RecommendationEngine
import com.example.routine.SignalRole
import com.example.ui.components.SectionCard
import com.example.ui.components.StatusLedPill
import com.example.ui.theme.accentColorForTag

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemotesScreen(
    remotes: List<IrRemoteEntity>,
    signals: List<IrSignalEntity>,
    selectedRemoteId: Long?,
    editMode: Boolean,
    lastPressedSignalId: Long?,
    settings: BridgeSettings,
    hardwareInfo: IrHardwareInfo,
    serverRunning: Boolean,
    onSelectRemote: (Long) -> Unit,
    onToggleEditMode: () -> Unit,
    onSendSignal: (IrSignalEntity) -> Unit,
    onImportMultipleUris: (List<Triple<Uri, String, String>>) -> Unit,
    onImportText: (String, String, String) -> Unit,
    onLoadSample: () -> Unit,
    onRenameRemote: (Long, String) -> Unit,
    onAutoMapRemote: (Long) -> Unit,
    onDeleteRemote: (Long) -> Unit,
    onUpdateSignal: (IrSignalEntity) -> Unit,
    onDeleteSignal: (Long) -> Unit,
    onUpdateSettings: ((BridgeSettings) -> BridgeSettings) -> Unit,
    onShowCopyToast: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current

    var showImportSheet by remember { mutableStateOf(false) }
    var showAppSettingsSheet by remember { mutableStateOf(false) }
    var showPasteDialog by remember { mutableStateOf(false) }
    var editingSignal by remember { mutableStateOf<IrSignalEntity?>(null) }
    var showRemoteMenu by remember { mutableStateOf(false) }
    var showRenameRemoteDialog by remember { mutableStateOf(false) }
    var showDeleteRemoteConfirm by remember { mutableStateOf(false) }

    val selectedRemote = remember(remotes, selectedRemoteId) {
        remotes.firstOrNull { it.id == selectedRemoteId } ?: remotes.firstOrNull()
    }
    val activeSignals = remember(signals, selectedRemote) {
        if (selectedRemote == null) emptyList()
        else signals.filter { it.remoteId == selectedRemote.id }
    }

    val activeCategory = remember(selectedRemote, activeSignals) {
        if (selectedRemote == null) null
        else RecommendationEngine.categorizeDevice(
            selectedRemote.name,
            activeSignals.map { RecommendationEngine.classifySignal(it) },
        )
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            val items = uris.map { uri ->
                var displayName = "import.ir"
                try {
                    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { cursor ->
                            if (cursor.moveToFirst()) {
                                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                                if (idx >= 0) {
                                    displayName = cursor.getString(idx) ?: displayName
                                }
                            }
                        }
                } catch (_: Exception) {
                }
                val cleanRemoteName = displayName
                    .removeSuffix(".ir")
                    .removeSuffix(".IR")
                    .removeSuffix(".txt")
                    .ifBlank { "Fernbedienung" }
                Triple(uri, cleanRemoteName, displayName)
            }
            onImportMultipleUris(items)
            showImportSheet = false
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        // Kompakte Kopfzeile
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "IR-Bridge",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Spacer(Modifier.height(4.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusLedPill(
                        label = if (hardwareInfo.hasIrEmitter) "IR bereit" else "Testmodus",
                        dotColor = if (hardwareInfo.hasIrEmitter) {
                            MaterialTheme.colorScheme.secondary
                        } else {
                            MaterialTheme.colorScheme.tertiary
                        },
                    )
                    if (serverRunning) {
                        StatusLedPill(
                            label = "API aktiv",
                            dotColor = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                IconButton(
                    onClick = { showAppSettingsSheet = true },
                    modifier = Modifier.testTag("open_app_settings_sheet_button"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Settings,
                        contentDescription = "App-Einstellungen & Version",
                    )
                }
                FilledTonalButton(
                    onClick = { showImportSheet = true },
                    modifier = Modifier.testTag("import_ir_button"),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(".ir laden")
                }
            }
        }

        if (showAppSettingsSheet) {
            AppSettingsModalSheet(
                settings = settings,
                hardwareInfo = hardwareInfo,
                onUpdateSettings = onUpdateSettings,
                onShowCopyToast = onShowCopyToast,
                onDismiss = { showAppSettingsSheet = false },
            )
        }

        // Fernbedienungs-Auswahl + Bearbeiten-Schalter
        if (remotes.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    remotes.forEach { remote ->
                        val isSelected = remote.id == selectedRemote?.id
                        FilterChip(
                            selected = isSelected,
                            onClick = { onSelectRemote(remote.id) },
                            label = {
                                Text(
                                    text = remote.name,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ),
                            modifier = Modifier.testTag("remote_chip_${remote.id}"),
                        )
                    }
                }

                Spacer(Modifier.width(4.dp))

                IconButton(
                    onClick = onToggleEditMode,
                    modifier = Modifier.testTag("toggle_edit_mode_button"),
                ) {
                    Icon(
                        imageVector = if (editMode) Icons.Rounded.Check else Icons.Rounded.Edit,
                        contentDescription = if (editMode) "Bearbeiten beenden" else "Tasten umbenennen",
                        tint = if (editMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Box {
                    IconButton(
                        onClick = { showRemoteMenu = true },
                        modifier = Modifier.testTag("remote_options_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MoreVert,
                            contentDescription = "Fernbedienungs-Optionen",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    DropdownMenu(
                        expanded = showRemoteMenu,
                        onDismissRequest = { showRemoteMenu = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Fernbedienung umbenennen") },
                            leadingIcon = { Icon(Icons.Outlined.Edit, contentDescription = null) },
                            onClick = {
                                showRemoteMenu = false
                                showRenameRemoteDialog = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Rollen automatisch zuordnen") },
                            leadingIcon = { Icon(Icons.Rounded.Bolt, contentDescription = null) },
                            onClick = {
                                showRemoteMenu = false
                                selectedRemote?.id?.let(onAutoMapRemote)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Neue .ir-Datei importieren") },
                            leadingIcon = { Icon(Icons.Outlined.FolderOpen, contentDescription = null) },
                            onClick = {
                                showRemoteMenu = false
                                showImportSheet = true
                            },
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    "Fernbedienung löschen",
                                    color = MaterialTheme.colorScheme.error,
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    Icons.Outlined.DeleteOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                )
                            },
                            onClick = {
                                showRemoteMenu = false
                                showDeleteRemoteConfirm = true
                            },
                        )
                    }
                }
            }
        }

        // Inhalt: Tasten-Raster oder leerer Zustand
        if (selectedRemote == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                SectionCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(64.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.SettingsRemote,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(32.dp),
                            )
                        }
                        Spacer(Modifier.height(16.dp))
                        Text(
                            text = "Noch keine Fernbedienung",
                            style = MaterialTheme.typography.titleLarge,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "Importiere eine Flipper-Zero-.ir-Datei oder lade die beiliegende Remote6.ir zum Testen.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(20.dp))
                        Button(
                            onClick = { showImportSheet = true },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("empty_import_button"),
                        ) {
                            Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(".ir-Datei importieren")
                        }
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = onLoadSample,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("load_sample_remote_button"),
                        ) {
                            Text("Beispiel Remote6.ir laden")
                        }
                    }
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 148.dp),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                // Kurzer Hinweis im Bearbeitungsmodus
                if (editMode) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Edit,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = "Tippe auf eine Taste, um sie umzubenennen, Farbe/Wiederholung zu ändern oder zu löschen.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            }
                        }
                    }
                }

                // Fernbedienungs-Metazeile inkl. erkannter Gerätekategorie
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 2.dp, vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val catText = activeCategory?.labelDe?.let { " · $it" }.orEmpty()
                        Text(
                            text = "${activeSignals.size} Tasten$catText · ${selectedRemote.sourceFileName}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (!editMode) {
                            Text(
                                text = "Halten = Bearbeiten",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                items(
                    items = activeSignals,
                    key = { it.id },
                    contentType = { "ir_key_card" },
                ) { signal ->
                    IrKeyCard(
                        signal = signal,
                        isPressed = lastPressedSignalId == signal.id,
                        editMode = editMode,
                        showOriginalName = settings.showOriginalNames,
                        onTap = {
                            if (editMode) {
                                editingSignal = signal
                            } else {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSendSignal(signal)
                            }
                        },
                        onLongPress = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            editingSignal = signal
                        },
                    )
                }

                if (!hardwareInfo.hasIrEmitter) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Spacer(Modifier.height(4.dp))
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.7f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.4f)),
                        ) {
                            Text(
                                text = "Dieses Gerät (${hardwareInfo.deviceLabel}) hat keinen IR-Sender. Signale werden sicher im Testmodus protokolliert — auf Galaxy S4/S5/S6/S7 oder Xiaomi Mi 10T Lite wird direkt über Infrarot gesendet.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    // Import Bottom Sheet
    if (showImportSheet) {
        ModalBottomSheet(
            onDismissRequest = { showImportSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Flipper .ir-Datei importieren",
                    style = MaterialTheme.typography.titleLarge,
                )
                Text(
                    text = "Unterstützt sowohl geparste Protokolle (NEC, NECext, NEC42, Samsung32, RC5, RC5X, RC6, SIRC, Kaseikyo, Pioneer, RCA) als auch RAW-Signale.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(
                    onClick = {
                        filePickerLauncher.launch(arrayOf("*/*"))
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .testTag("pick_ir_file_button"),
                ) {
                    Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Text("Eine oder mehrere .ir-Dateien wählen")
                }
                OutlinedButton(
                    onClick = {
                        showImportSheet = false
                        showPasteDialog = true
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .testTag("paste_ir_text_button"),
                ) {
                    Icon(Icons.Outlined.ContentPaste, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(".ir-Inhalt als Text einfügen")
                }
                TextButton(
                    onClick = {
                        showImportSheet = false
                        onLoadSample()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("sheet_load_sample_button"),
                ) {
                    Text("Beispiel Remote6.ir erneut laden")
                }
            }
        }
    }

    // Paste Dialog
    if (showPasteDialog) {
        PasteIrDialog(
            onDismiss = { showPasteDialog = false },
            onConfirm = { name, content ->
                onImportText(name, "${name.ifBlank { "remote" }}.ir", content)
                showPasteDialog = false
            },
        )
    }

    // Taste bearbeiten / umbenennen Dialog
    editingSignal?.let { signal ->
        EditSignalDialog(
            signal = signal,
            onDismiss = { editingSignal = null },
            onSave = { updated ->
                onUpdateSignal(updated)
                editingSignal = null
            },
            onDelete = {
                onDeleteSignal(signal.id)
                editingSignal = null
            },
        )
    }

    // Fernbedienung umbenennen
    if (showRenameRemoteDialog && selectedRemote != null) {
        var nameInput by remember(selectedRemote.id) { mutableStateOf(selectedRemote.name) }
        AlertDialog(
            onDismissRequest = { showRenameRemoteDialog = false },
            title = { Text("Fernbedienung umbenennen") },
            text = {
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("rename_remote_input"),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onRenameRemote(selectedRemote.id, nameInput)
                        showRenameRemoteDialog = false
                    },
                    enabled = nameInput.isNotBlank(),
                ) {
                    Text("Speichern")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRenameRemoteDialog = false }) {
                    Text("Abbrechen")
                }
            },
        )
    }

    // Fernbedienung löschen bestätigen
    if (showDeleteRemoteConfirm && selectedRemote != null) {
        AlertDialog(
            onDismissRequest = { showDeleteRemoteConfirm = false },
            title = { Text("Fernbedienung löschen?") },
            text = {
                Text("\"${selectedRemote.name}\" und alle ${activeSignals.size} zugehörigen Tasten werden entfernt.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteRemote(selectedRemote.id)
                        showDeleteRemoteConfirm = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                ) {
                    Text("Löschen")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteRemoteConfirm = false }) {
                    Text("Abbrechen")
                }
            },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun IrKeyCard(
    signal: IrSignalEntity,
    isPressed: Boolean,
    editMode: Boolean,
    showOriginalName: Boolean,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
) {
    val accent = accentColorForTag(signal.accentTag, MaterialTheme.colorScheme.primary)
    val bgColor = when {
        isPressed -> MaterialTheme.colorScheme.primaryContainer
        editMode -> MaterialTheme.colorScheme.surfaceVariant
        else -> MaterialTheme.colorScheme.surface
    }
    val borderColor = when {
        isPressed -> MaterialTheme.colorScheme.primary
        editMode -> MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
        else -> MaterialTheme.colorScheme.outline
    }

    val isShortRaw = remember(signal.type, signal.rawData) {
        if (!signal.type.equals("raw", ignoreCase = true)) {
            false
        } else {
            val raw = signal.rawData.orEmpty()
            var count = 0
            var inToken = false
            for (i in 0 until raw.length) {
                val c = raw[i]
                if (c.isDigit()) {
                    if (!inToken) {
                        count++
                        if (count >= 20) break
                        inToken = true
                    }
                } else {
                    inToken = false
                }
            }
            count < 20
        }
    }
    val badgeLabel = if (signal.type.equals("raw", ignoreCase = true)) {
        val khz = (signal.frequency ?: 38000) / 1000
        if (isShortRaw) "RAW · ${khz}kHz !" else "RAW · ${khz}kHz"
    } else {
        signal.protocol ?: "PARSED"
    }

    val lowerName = signal.displayName.lowercase()
    val leadingIcon = when {
        lowerName == "an" || lowerName == "aus" || lowerName.contains("power") -> Icons.Outlined.PowerSettingsNew
        signal.type.equals("raw", ignoreCase = true) -> Icons.Rounded.Bolt
        else -> Icons.Rounded.RadioButtonChecked
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height(94.dp)
            .clip(RoundedCornerShape(16.dp))
            .combinedClickable(
                onClick = onTap,
                onLongClick = onLongPress,
                onLongClickLabel = "Taste bearbeiten",
            )
            .testTag("ir_button_${signal.id}"),
        shape = RoundedCornerShape(16.dp),
        color = bgColor,
        border = BorderStroke(if (isPressed || editMode) 1.5.dp else 1.dp, borderColor),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(accent),
                    )
                    Text(
                        text = badgeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (signal.type.equals("raw", ignoreCase = true)) {
                            MaterialTheme.colorScheme.tertiary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                    )
                }
                Icon(
                    imageVector = if (editMode) Icons.Outlined.Edit else leadingIcon,
                    contentDescription = null,
                    tint = if (editMode) MaterialTheme.colorScheme.primary else accent.copy(alpha = 0.85f),
                    modifier = Modifier.size(18.dp),
                )
            }

            Column {
                Text(
                    text = signal.displayName,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (editMode) {
                    val role = remember(signal.id, signal.displayName, signal.originalName, signal.roleOverride) {
                        RecommendationEngine.classifySignal(signal).role
                    }
                    Text(
                        text = if (signal.roleOverride != null) "Manuell: ${role.labelDe}" else "Auto: ${role.labelDe}",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (role == SignalRole.UNKNOWN) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else if (showOriginalName && signal.originalName != signal.displayName) {
                    Text(
                        text = "Orig: ${signal.originalName}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else if (signal.repeatCount > 1) {
                    Text(
                        text = "${signal.repeatCount}× senden",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun EditSignalDialog(
    signal: IrSignalEntity,
    onDismiss: () -> Unit,
    onSave: (IrSignalEntity) -> Unit,
    onDelete: () -> Unit,
) {
    var displayName by remember(signal.id) { mutableStateOf(signal.displayName) }
    var repeatCount by remember(signal.id) { mutableIntStateOf(signal.repeatCount.coerceIn(1, 5)) }
    var accentTag by remember(signal.id) { mutableStateOf(signal.accentTag) }
    var roleOverride by remember(signal.id) { mutableStateOf(signal.roleOverride) }
    val autoClassified = remember(signal.id, displayName) {
        RecommendationEngine.classifySignal(signal.copy(displayName = displayName, roleOverride = null))
    }

    val colorChoices = listOf(
        "default" to "Standard",
        "orange" to "Orange",
        "teal" to "Türkis",
        "blue" to "Blau",
        "green" to "Grün",
        "red" to "Rot",
        "amber" to "Gelb",
        "violet" to "Violett",
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Taste bearbeiten") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = displayName,
                    onValueChange = { displayName = it },
                    label = { Text("Anzeigename") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("edit_signal_name_input"),
                )

                Text(
                    text = "Originalname: ${signal.originalName}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                // Wiederholungen
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Wiederholungen", style = MaterialTheme.typography.bodyMedium)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(
                            onClick = { if (repeatCount > 1) repeatCount-- },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) { Text("−") }
                        Text(
                            text = "${repeatCount}×",
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.padding(horizontal = 12.dp),
                        )
                        OutlinedButton(
                            onClick = { if (repeatCount < 5) repeatCount++ },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) { Text("+") }
                    }
                }

                // Farbmarkierung
                Text("Farbmarkierung", style = MaterialTheme.typography.bodyMedium)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    colorChoices.forEach { (tag, label) ->
                        val color = accentColorForTag(tag, MaterialTheme.colorScheme.primary)
                        FilterChip(
                            selected = accentTag == tag,
                            onClick = { accentTag = tag },
                            leadingIcon = {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .clip(CircleShape)
                                        .background(color),
                                )
                            },
                            label = { Text(label) },
                        )
                    }
                }

                // Semantische Rolle für Routinen-Vorschläge (manuell korrigierbar)
                Text(
                    text = "Rolle für Vorschläge (Auto: ${autoClassified.role.labelDe})",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    FilterChip(
                        selected = roleOverride == null,
                        onClick = { roleOverride = null },
                        label = { Text("Auto") },
                    )
                    SignalRole.entries.filter { it != SignalRole.UNKNOWN }.forEach { role ->
                        FilterChip(
                            selected = roleOverride.equals(role.name, ignoreCase = true),
                            onClick = { roleOverride = role.name },
                            label = { Text(role.labelDe) },
                        )
                    }
                }

                // Technische Details
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        if (signal.type.equals("raw", ignoreCase = true)) {
                            Text(
                                "Typ: RAW · ${signal.frequency ?: 38000} Hz",
                                style = MaterialTheme.typography.labelSmall,
                            )
                            Text(
                                "Data: ${signal.rawData.orEmpty().take(80)}${if ((signal.rawData?.length ?: 0) > 80) "…" else ""}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            Text(
                                "Protokoll: ${signal.protocol}",
                                style = MaterialTheme.typography.labelSmall,
                            )
                            Text(
                                "Addr: ${signal.address}  Cmd: ${signal.command}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                TextButton(
                    onClick = onDelete,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) {
                    Icon(Icons.Outlined.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Taste löschen")
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        signal.copy(
                            displayName = displayName.trim().ifEmpty { signal.originalName },
                            repeatCount = repeatCount,
                            accentTag = accentTag,
                            roleOverride = roleOverride,
                        )
                    )
                },
                modifier = Modifier.testTag("save_signal_edit_button"),
            ) {
                Text("Speichern")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Abbrechen")
            }
        },
    )
}

@Composable
private fun PasteIrDialog(
    onDismiss: () -> Unit,
    onConfirm: (name: String, content: String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(".ir-Text einfügen") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name der Fernbedienung") },
                    placeholder = { Text("z. B. Wohnzimmer LED") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("Flipper Zero .ir Inhalt") },
                    placeholder = { Text("Filetype: IR signals file\nVersion: 1\n...") },
                    minLines = 5,
                    maxLines = 8,
                    textStyle = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(name.ifBlank { "Import" }, text) },
                enabled = text.isNotBlank(),
            ) {
                Text("Importieren")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Abbrechen")
            }
        },
    )
}
