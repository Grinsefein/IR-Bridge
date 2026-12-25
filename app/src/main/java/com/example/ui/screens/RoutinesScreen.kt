package com.example.ui.screens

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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FastForward
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.IrRemoteEntity
import com.example.data.IrSignalEntity
import com.example.data.RoutineEntity
import com.example.data.RoutineStepEntity
import com.example.data.RoutineWithSteps
import com.example.routine.CapabilityProfile
import com.example.routine.RecommendationResult
import com.example.routine.RoutineScheduler
import com.example.routine.RoutineSuggestion
import com.example.ui.RoutineTestState
import com.example.ui.RoutineTestStep
import com.example.ui.components.SectionCard
import com.example.ui.components.StatusLedPill
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.util.DurationUtils
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoutinesScreen(
    routines: List<RoutineWithSteps>,
    remotes: List<IrRemoteEntity>,
    signals: List<IrSignalEntity>,
    recommendationResult: RecommendationResult?,
    routineTestState: RoutineTestState?,
    onSaveRoutine: (RoutineEntity, List<RoutineStepEntity>) -> Unit,
    onApplySuggestion: (RoutineSuggestion, Int, Int, Int, Int, Int, Float, Int) -> Unit,
    onToggleRoutine: (RoutineEntity, Boolean) -> Unit,
    onDeleteRoutine: (Long) -> Unit,
    onRunRoutine: (Long) -> Unit,
    onStartRoutineTest: (title: String, steps: List<RoutineTestStep>, speedMultiplier: Int, dryRun: Boolean) -> Unit,
    onCancelRoutineTest: () -> Unit,
    onClearRoutineTest: () -> Unit,
    onImportRoutinesJson: (json: String, profileOverride: String?, pauseOthers: Boolean) -> Unit,
    onToggleProfile: (profileName: String, enabled: Boolean) -> Unit,
    onActivateOnlyProfile: (profileName: String) -> Unit,
    onEditProfileBatch: (oldName: String, newName: String, timeShiftMin: Int, jitterDelta: Int, chanceDelta: Int) -> Unit,
    onCloneProfile: (sourceName: String, targetName: String, enableCloned: Boolean) -> Unit,
    onDeleteProfile: (profileName: String) -> Unit,
    onShowCopyToast: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var editingRoutine by remember { mutableStateOf<RoutineWithSteps?>(null) }
    var newRoutineProfile by remember { mutableStateOf("Standard") }
    var showEditor by remember { mutableStateOf(false) }
    var showImportSheet by remember { mutableStateOf(false) }
    var showCreatePlanDialog by remember { mutableStateOf(false) }
    var selectedMode by remember { mutableIntStateOf(0) } // 0 = Meine Routinen, 1 = Vorschläge
    var pendingTest by remember { mutableStateOf<Pair<String, List<RoutineTestStep>>?>(null) }
    var simulatingProfile by remember { mutableStateOf<String?>(null) }
    var editingProfile by remember { mutableStateOf<String?>(null) }
    var cloningProfile by remember { mutableStateOf<String?>(null) }
    var deletingProfile by remember { mutableStateOf<String?>(null) }
    var pendingExportJson by remember { mutableStateOf<String?>(null) }
    val expandedProfiles = remember { mutableStateListOf<String>() }

    val exportJsonLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        val content = pendingExportJson
        pendingExportJson = null
        if (uri != null && content != null) {
            try {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(content.toByteArray(Charsets.UTF_8))
                }
                onShowCopyToast("JSON-Datei gespeichert")
            } catch (_: Exception) {
                onShowCopyToast("Fehler beim Speichern der JSON-Datei")
            }
        }
    }

    fun launchJsonFileExport(fileName: String, jsonContent: String) {
        pendingExportJson = jsonContent
        val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]+"), "_")
        exportJsonLauncher.launch(if (safeName.endsWith(".json")) safeName else "$safeName.json")
    }

    val groupedProfiles = remember(routines) {
        routines.groupBy { it.routine.profileName.ifBlank { "Standard" } }
            .entries
            .sortedBy { it.key.lowercase() }
    }
    val existingProfileNames = remember(groupedProfiles) { groupedProfiles.map { it.key } }

    val suggestions = recommendationResult?.suggestions.orEmpty()

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Routinen",
                    style = MaterialTheme.typography.headlineSmall,
                )
                Text(
                    text = "Zeitpläne, Jitter & smarte IR-Vorschläge",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = { showImportSheet = true },
                    modifier = Modifier.testTag("import_routines_button"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.FileUpload,
                        contentDescription = "Routinen importieren & Format anzeigen",
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
                FilledTonalButton(
                    onClick = {
                        editingRoutine = null
                        showEditor = true
                    },
                    enabled = signals.isNotEmpty(),
                    modifier = Modifier.testTag("new_routine_button"),
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Neu")
                }
            }
        }

        // Umschalter: Meine Routinen / Vorschläge
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = selectedMode == 0,
                onClick = { selectedMode = 0 },
                leadingIcon = {
                    Icon(Icons.Outlined.Schedule, contentDescription = null, modifier = Modifier.size(16.dp))
                },
                label = {
                    val label = if (groupedProfiles.size > 1) {
                        "Pläne (${groupedProfiles.size}) · ${routines.size}"
                    } else {
                        "Aktiv (${routines.size})"
                    }
                    Text(label)
                },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
                modifier = Modifier.testTag("routines_mode_mine"),
            )
            FilterChip(
                selected = selectedMode == 1,
                onClick = { selectedMode = 1 },
                leadingIcon = {
                    Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                },
                label = { Text("Vorschläge (${suggestions.size})") },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ),
                modifier = Modifier.testTag("routines_mode_suggestions"),
            )
            OutlinedButton(
                onClick = { showCreatePlanDialog = true },
                enabled = signals.isNotEmpty(),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.testTag("create_plan_button"),
            ) {
                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Plan")
            }
        }

        if (selectedMode == 1) {
            SuggestionsList(
                profile = recommendationResult?.profile,
                suggestions = suggestions,
                onApply = { suggestion, h, m, jitter, days, chance, scale, stepJitter ->
                    onApplySuggestion(suggestion, h, m, jitter, days, chance, scale, stepJitter)
                    selectedMode = 0
                },
                onTest = { title, testSteps ->
                    pendingTest = title to testSteps
                },
            )
        } else {
            if (routines.isEmpty()) {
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
                                    .size(60.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.secondaryContainer),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.AutoAwesome,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.size(30.dp),
                                )
                            }
                            Spacer(Modifier.height(14.dp))
                            Text("Keine Routinen geplant", style = MaterialTheme.typography.titleLarge)
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "Nutze die smarten Vorschläge basierend auf deinen .ir-Dateien oder erstelle einen eigenen Ablauf.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(18.dp))
                            if (suggestions.isNotEmpty()) {
                                Button(
                                    onClick = { selectedMode = 1 },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("${suggestions.size} Vorschläge ansehen")
                                }
                                Spacer(Modifier.height(8.dp))
                            }
                            OutlinedButton(
                                onClick = {
                                    editingRoutine = null
                                    showEditor = true
                                },
                                enabled = signals.isNotEmpty(),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Eigene Routine anlegen")
                            }
                        }
                    }
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    groupedProfiles.forEach { (profileName, profileItems) ->
                        val isExpanded = expandedProfiles.contains(profileName) ||
                            (groupedProfiles.size == 1 && profileItems.size <= 3)

                        item(
                            key = "plan_header_$profileName",
                            contentType = "plan_header",
                        ) {
                            PlanHeaderCard(
                                profileName = profileName,
                                items = profileItems,
                                hasOtherProfiles = groupedProfiles.size > 1,
                                expanded = isExpanded,
                                onToggleExpand = {
                                    if (expandedProfiles.contains(profileName)) {
                                        expandedProfiles.remove(profileName)
                                    } else {
                                        expandedProfiles.add(profileName)
                                    }
                                },
                                onTogglePlanEnabled = { enabled -> onToggleProfile(profileName, enabled) },
                                onActivateOnly = { onActivateOnlyProfile(profileName) },
                                onOpenDaySimulator = { simulatingProfile = profileName },
                                onAddRoutineToPlan = {
                                    editingRoutine = null
                                    newRoutineProfile = profileName
                                    if (!expandedProfiles.contains(profileName)) expandedProfiles.add(profileName)
                                    showEditor = true
                                },
                                onEditPlan = { editingProfile = profileName },
                                onClonePlan = { cloningProfile = profileName },
                                onExportPlanCopy = {
                                    val json = com.example.routine.RoutineJsonCodec.exportProfileJson(
                                        profileName = profileName,
                                        routines = profileItems,
                                        remotes = remotes,
                                        signals = signals,
                                    )
                                    val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                    cm?.setPrimaryClip(android.content.ClipData.newPlainText("Plan $profileName", json))
                                    onShowCopyToast("Plan „$profileName“ als JSON kopiert")
                                },
                                onExportPlanFile = {
                                    val json = com.example.routine.RoutineJsonCodec.exportProfileJson(
                                        profileName = profileName,
                                        routines = profileItems,
                                        remotes = remotes,
                                        signals = signals,
                                    )
                                    launchJsonFileExport("plan_${profileName.lowercase()}.json", json)
                                },
                                onDeletePlan = { deletingProfile = profileName },
                            )
                        }

                        if (isExpanded) {
                            items(
                                items = profileItems,
                                key = { it.routine.id },
                                contentType = { "routine_card" },
                            ) { item ->
                                RoutineCard(
                                    item = item,
                                    onToggle = { enabled -> onToggleRoutine(item.routine, enabled) },
                                    onRunNow = { onRunRoutine(item.routine.id) },
                                    onTest = {
                                        pendingTest = item.routine.name to item.steps.map { s ->
                                            RoutineTestStep(
                                                signalId = s.step.signalId,
                                                signalName = s.signalName,
                                                remoteName = s.remoteName,
                                                delayAfterMs = s.step.delayAfterMs.toLong(),
                                                delayJitterPercent = s.step.delayJitterPercent,
                                                repeatCount = s.step.repeatCount,
                                            )
                                        }
                                    },
                                    onEdit = {
                                        editingRoutine = item
                                        showEditor = true
                                    },
                                    onDelete = { onDeleteRoutine(item.routine.id) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showEditor) {
        ModalBottomSheet(
            onDismissRequest = { showEditor = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            RoutineEditorSheet(
                existing = editingRoutine,
                initialProfileName = newRoutineProfile,
                remotes = remotes,
                signals = signals,
                existingProfiles = existingProfileNames,
                onCancel = { showEditor = false },
                onSave = { routine, steps ->
                    onSaveRoutine(routine, steps)
                    if (!expandedProfiles.contains(routine.profileName)) {
                        expandedProfiles.add(routine.profileName)
                    }
                    showEditor = false
                },
            )
        }
    }

    if (showImportSheet) {
        ModalBottomSheet(
            onDismissRequest = { showImportSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            RoutineImportSheet(
                routines = routines,
                remotes = remotes,
                signals = signals,
                existingProfiles = existingProfileNames,
                onImportJson = onImportRoutinesJson,
                onExportAllToFile = { fileName, json -> launchJsonFileExport(fileName, json) },
                onShowCopyToast = onShowCopyToast,
                onClose = { showImportSheet = false },
            )
        }
    }

    if (showCreatePlanDialog) {
        CreatePlanDialog(
            onDismiss = { showCreatePlanDialog = false },
            onCreate = { planName ->
                showCreatePlanDialog = false
                editingRoutine = null
                newRoutineProfile = planName
                showEditor = true
            },
        )
    }

    simulatingProfile?.let { profile ->
        val items = groupedProfiles.firstOrNull { it.key == profile }?.value.orEmpty()
        DaySimulationDialog(
            profileName = profile,
            items = items,
            onDismiss = { simulatingProfile = null },
        )
    }

    editingProfile?.let { oldName ->
        val count = groupedProfiles.firstOrNull { it.key == oldName }?.value?.size ?: 0
        EditPlanDialog(
            currentName = oldName,
            routineCount = count,
            onDismiss = { editingProfile = null },
            onConfirm = { newName, shiftMin, jitterDelta, chanceDelta ->
                onEditProfileBatch(oldName, newName, shiftMin, jitterDelta, chanceDelta)
                if (newName != oldName && expandedProfiles.remove(oldName)) {
                    expandedProfiles.add(newName)
                }
                editingProfile = null
            },
        )
    }

    cloningProfile?.let { source ->
        ClonePlanDialog(
            sourceName = source,
            onDismiss = { cloningProfile = null },
            onConfirm = { targetName, enableCloned ->
                onCloneProfile(source, targetName, enableCloned)
                if (!expandedProfiles.contains(targetName)) {
                    expandedProfiles.add(targetName)
                }
                cloningProfile = null
            },
        )
    }

    deletingProfile?.let { target ->
        val count = groupedProfiles.firstOrNull { it.key == target }?.value?.size ?: 0
        AlertDialog(
            onDismissRequest = { deletingProfile = null },
            title = { Text("Plan löschen?") },
            text = { Text("Alle $count Routinen im Plan „$target“ werden dauerhaft entfernt.") },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteProfile(target)
                        expandedProfiles.remove(target)
                        deletingProfile = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                ) {
                    Text("Löschen")
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingProfile = null }) { Text("Abbrechen") }
            },
        )
    }

    pendingTest?.let { (title, steps) ->
        RoutineTestDialog(
            title = title,
            steps = steps,
            testState = routineTestState,
            onStart = { speed, dryRun -> onStartRoutineTest(title, steps, speed, dryRun) },
            onCancelRun = onCancelRoutineTest,
            onDismiss = {
                onClearRoutineTest()
                pendingTest = null
            },
        )
    }
}

@Composable
private fun SuggestionsList(
    profile: CapabilityProfile?,
    suggestions: List<RoutineSuggestion>,
    onApply: (RoutineSuggestion, Int, Int, Int, Int, Int, Float, Int) -> Unit,
    onTest: (String, List<RoutineTestStep>) -> Unit,
) {
    if (profile == null || suggestions.isEmpty()) {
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
                    Text("Noch keine Vorschläge", style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "Importiere eine oder mehrere Flipper-.ir-Dateien, um passende Routinen mit Fit-Score berechnen zu lassen.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        return
    }

    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        // Fähigkeits-Profil Zusammenfassung (Stufe 2)
        item {
            SectionCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Erkanntes Setup (${profile.devices.size} Geräte)",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (profile.lightingDevices.isNotEmpty()) {
                            StatusLedPill("${profile.lightingDevices.size}× Licht", MaterialTheme.colorScheme.tertiary)
                        }
                        if (profile.tvDevices.isNotEmpty()) {
                            StatusLedPill("${profile.tvDevices.size}× TV/Medien", MaterialTheme.colorScheme.secondary)
                        }
                        if (profile.audioDevices.isNotEmpty()) {
                            StatusLedPill("${profile.audioDevices.size}× Audio", MaterialTheme.colorScheme.primary)
                        }
                        if (profile.climateDevices.isNotEmpty()) {
                            StatusLedPill("${profile.climateDevices.size}× Klima", MaterialTheme.colorScheme.secondary)
                        }
                        if (profile.genericDevices.isNotEmpty()) {
                            StatusLedPill("${profile.genericDevices.size}× Schalter", MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (profile.unverifiedRawSignals.isNotEmpty()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                Icons.Outlined.WarningAmber,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = "${profile.unverifiedRawSignals.size} kurzes RAW-Signal erkannt – bitte vor Abreise testen.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        items(
            items = suggestions,
            key = { it.id },
            contentType = { "suggestion_card" },
        ) { suggestion ->
            SuggestionCard(suggestion = suggestion, onApply = onApply, onTest = onTest)
        }
    }
}

@Composable
private fun SuggestionCard(
    suggestion: RoutineSuggestion,
    onApply: (RoutineSuggestion, Int, Int, Int, Int, Int, Float, Int) -> Unit,
    onTest: (String, List<RoutineTestStep>) -> Unit,
) {
    var totalMinutes by remember(suggestion.id) { mutableIntStateOf(suggestion.hour * 60 + suggestion.minute) }
    var jitter by remember(suggestion.id) { mutableFloatStateOf(suggestion.jitterMinutes.toFloat()) }
    var stepJitter by remember(suggestion.id) { mutableFloatStateOf(30f) }
    var delayScale by remember(suggestion.id) { mutableFloatStateOf(1f) }
    var chance by remember(suggestion.id) { mutableFloatStateOf(suggestion.executionChancePercent.toFloat()) }
    var daysMask by remember(suggestion.id) { mutableIntStateOf(suggestion.daysOfWeekMask) }

    val hour = ((totalMinutes / 60) % 24 + 24) % 24
    val minute = ((totalMinutes % 60) + 60) % 60
    val timeLabel = String.format(Locale.GERMANY, "%02d:%02d", hour, minute)

    val scaledSteps = remember(suggestion.id, delayScale, stepJitter) {
        suggestion.steps.mapIndexed { idx, s ->
            val scaledMs = if (idx == suggestion.steps.lastIndex) 0L
            else (s.delayAfterMs.toLong() * delayScale).toLong().coerceIn(0L, DurationUtils.MAX_STEP_DELAY_MS)
            s.copy(delayAfterMs = scaledMs.toInt(), delayJitterPercent = stepJitter.roundToInt())
        }
    }
    val totalDurationMs = remember(scaledSteps) {
        scaledSteps.dropLast(1).sumOf { it.delayAfterMs.toLong() }
    }

    val scoreColor = when {
        suggestion.fitScore >= 85 -> MaterialTheme.colorScheme.secondary
        suggestion.fitScore >= 65 -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.tertiary
    }

    SectionCard(modifier = Modifier.testTag("suggestion_card_${suggestion.id}")) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(suggestion.title, style = MaterialTheme.typography.titleMedium)
                    Text(
                        suggestion.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                StatusLedPill(
                    label = "${suggestion.fitScore}/100",
                    dotColor = scoreColor,
                )
            }

            // Timeline Preview (inkl. Gesamtdauer!)
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
            ) {
                val pipeline = scaledSteps.mapIndexed { idx, s ->
                    val rep = if (s.repeatCount > 1) " (${s.repeatCount}×)" else ""
                    val pause = if (idx < scaledSteps.lastIndex && s.delayAfterMs > 0) {
                        " → ${DurationUtils.formatCompact(s.delayAfterMs.toLong(), s.delayJitterPercent)} → "
                    } else if (idx < scaledSteps.lastIndex) " → " else ""
                    "${s.signalName}$rep$pause"
                }.joinToString("")
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "Gesamtdauer: ~${DurationUtils.formatDuration(totalDurationMs)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                    Text(
                        text = pipeline,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }

            // Warnungen / Sicherheits-Hinweise
            suggestion.warnings.forEach { warn ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        Icons.Outlined.WarningAmber,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = warn,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
            }

            // Quick-Tweaks: Startzeit, Jitter, Wahrscheinlichkeit, Wochentage
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Start: $timeLabel ±${jitter.roundToInt()} Min",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedButton(
                        onClick = { totalMinutes = (totalMinutes - 15 + 1440) % 1440 },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    ) { Text("−15m") }
                    OutlinedButton(
                        onClick = { totalMinutes = (totalMinutes + 15) % 1440 },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    ) { Text("+15m") }
                }
            }

            // Dauer-Profil für 24/7-Betrieb (Sekunden bis mehrere Stunden)
            Text("Zeit-Skala (Abstände)", style = MaterialTheme.typography.bodySmall)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                listOf(
                    "Kurz (Sek.)" to 0.01f,
                    "Minuten" to 0.2f,
                    "Stunden (Standard)" to 1.0f,
                    "Extra lang (×1,5)" to 1.5f,
                ).forEach { (label, scale) ->
                    FilterChip(
                        selected = kotlin.math.abs(delayScale - scale) < 0.005f,
                        onClick = { delayScale = scale },
                        label = { Text(label) },
                    )
                }
            }

            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Startzeit-Jitter", style = MaterialTheme.typography.bodySmall)
                    Text("±${jitter.roundToInt()} Min", style = MaterialTheme.typography.labelSmall)
                }
                Slider(
                    value = jitter,
                    onValueChange = { jitter = it },
                    valueRange = 0f..60f,
                    steps = 11,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Pausen-Zufall zwischen Schritten", style = MaterialTheme.typography.bodySmall)
                    Text("±${stepJitter.roundToInt()}%", style = MaterialTheme.typography.labelSmall)
                }
                Slider(
                    value = stepJitter,
                    onValueChange = { stepJitter = it },
                    valueRange = 0f..50f,
                    steps = 9,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Wahrscheinlichkeit / Tag", style = MaterialTheme.typography.bodySmall)
                    Text("${chance.roundToInt()}%", style = MaterialTheme.typography.labelSmall)
                }
                Slider(
                    value = chance,
                    onValueChange = { chance = it },
                    valueRange = 20f..100f,
                    steps = 7,
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("Täglich" to 127, "Mo–Fr" to 31, "Sa–So" to 96).forEach { (label, mask) ->
                    FilterChip(
                        selected = daysMask == mask,
                        onClick = { daysMask = mask },
                        label = { Text(label) },
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        onTest(
                            suggestion.title,
                            scaledSteps.map { s ->
                                RoutineTestStep(
                                    signalId = s.signalId,
                                    signalName = s.signalName,
                                    remoteName = s.remoteName,
                                    delayAfterMs = s.delayAfterMs.toLong(),
                                    delayJitterPercent = s.delayJitterPercent,
                                    repeatCount = s.repeatCount,
                                )
                            },
                        )
                    },
                    modifier = Modifier.testTag("test_suggestion_${suggestion.id}"),
                ) {
                    Icon(Icons.Outlined.FastForward, contentDescription = "Im Zeitraffer testen", modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Testen")
                }
                Button(
                    onClick = {
                        onApply(
                            suggestion,
                            hour,
                            minute,
                            jitter.roundToInt(),
                            daysMask,
                            chance.roundToInt(),
                            delayScale,
                            stepJitter.roundToInt(),
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("apply_suggestion_${suggestion.id}"),
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Übernehmen")
                }
            }
        }
    }
}

@Composable
private fun RoutineCard(
    item: RoutineWithSteps,
    onToggle: (Boolean) -> Unit,
    onRunNow: () -> Unit,
    onTest: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val r = item.routine
    val timeText = if (r.intervalMinutes > 0) {
        if (r.intervalMinutes % 60 == 0) "${r.intervalMinutes / 60}h" else "${r.intervalMinutes}m"
    } else {
        String.format(Locale.GERMANY, "%02d:%02d", r.hour, r.minute)
    }
    val jitterTag = if (r.jitterMinutes > 0 && r.intervalMinutes == 0) " ±${r.jitterMinutes}m" else ""
    val chanceTag = if (r.executionChancePercent < 100) " · ${r.executionChancePercent}%" else ""
    val totalMs = remember(item.steps) {
        item.steps.dropLast(1).sumOf { it.step.delayAfterMs.toLong() }
    }
    val totalTag = if (totalMs > 0L) " · ~${DurationUtils.formatDuration(totalMs)}" else ""
    val scheduleText = RoutineScheduler.formatDaysSummary(r.daysOfWeekMask, r.intervalMinutes) + jitterTag + chanceTag + totalTag
    val lastRun = if (r.lastTriggeredAt > 0L) {
        val fmt = remember { SimpleDateFormat("dd.MM. HH:mm", Locale.GERMANY) }
        "Zuletzt: ${fmt.format(Date(r.lastTriggeredAt))}"
    } else {
        "Noch nicht ausgeführt"
    }

    SectionCard(modifier = Modifier.testTag("routine_card_${r.id}")) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = timeText,
                        style = MaterialTheme.typography.headlineSmall.copy(
                            fontFamily = JetBrainsMonoFamily,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = if (r.enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = r.name,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "$scheduleText · ID ${r.id}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Switch(
                    checked = r.enabled,
                    onCheckedChange = onToggle,
                    modifier = Modifier.testTag("routine_switch_${r.id}"),
                )
            }

            if (item.steps.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    val sequence = item.steps.mapIndexed { idx, s ->
                        val rep = if (s.step.repeatCount > 1) " (${s.step.repeatCount}×)" else ""
                        val pause = if (idx < item.steps.lastIndex && s.step.delayAfterMs > 0) {
                            " → ${DurationUtils.formatCompact(s.step.delayAfterMs.toLong(), s.step.delayJitterPercent)} → "
                        } else if (idx < item.steps.lastIndex) {
                            " → "
                        } else {
                            ""
                        }
                        "${s.signalName}$rep$pause"
                    }.joinToString("")

                    Text(
                        text = sequence,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = lastRun,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onTest,
                        modifier = Modifier.testTag("test_routine_${r.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.FastForward,
                            contentDescription = "Im Zeitraffer testen",
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    FilledTonalButton(
                        onClick = onRunNow,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("run_routine_${r.id}"),
                    ) {
                        Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Start")
                    }
                    IconButton(onClick = onEdit, modifier = Modifier.testTag("edit_routine_${r.id}")) {
                        Icon(
                            imageVector = Icons.Outlined.Edit,
                            contentDescription = "Routine bearbeiten",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    IconButton(onClick = onDelete, modifier = Modifier.testTag("delete_routine_${r.id}")) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = "Routine löschen",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }
}

private data class DraftStep(
    val signalId: Long,
    val signalName: String,
    val remoteName: String,
    val delayAfterMs: Int = 500,
    val delayJitterPercent: Int = 0,
    val repeatCount: Int = 1,
)

@Composable
private fun RoutineEditorSheet(
    existing: RoutineWithSteps?,
    initialProfileName: String = "Standard",
    remotes: List<IrRemoteEntity>,
    signals: List<IrSignalEntity>,
    existingProfiles: List<String> = emptyList(),
    onCancel: () -> Unit,
    onSave: (RoutineEntity, List<RoutineStepEntity>) -> Unit,
) {
    val remoteMap = remember(remotes) { remotes.associateBy { it.id } }

    var name by remember { mutableStateOf(existing?.routine?.name ?: "") }
    var profileName by remember {
        mutableStateOf(existing?.routine?.profileName ?: initialProfileName.ifBlank { "Standard" })
    }
    val profileChips = remember(existingProfiles) {
        (existingProfiles + listOf("Standard", "X-Mas", "Urlaub", "Alltag")).distinct().take(6)
    }
    var useInterval by remember { mutableStateOf((existing?.routine?.intervalMinutes ?: 0) > 0) }
    var hour by remember { mutableIntStateOf(existing?.routine?.hour ?: 21) }
    var minute by remember { mutableIntStateOf(existing?.routine?.minute ?: 30) }
    var daysMask by remember { mutableIntStateOf(existing?.routine?.daysOfWeekMask ?: 127) }
    var jitterMinutes by remember { mutableFloatStateOf((existing?.routine?.jitterMinutes ?: 0).coerceIn(0, 60).toFloat()) }
    var chancePercent by remember { mutableFloatStateOf((existing?.routine?.executionChancePercent ?: 100).coerceIn(10, 100).toFloat()) }
    var intervalMinutes by remember {
        mutableIntStateOf((existing?.routine?.intervalMinutes ?: 60).coerceAtLeast(15))
    }
    var enabled by remember { mutableStateOf(existing?.routine?.enabled ?: true) }
    var showSignalPicker by remember { mutableStateOf(false) }

    val draftSteps = remember {
        mutableStateListOf<DraftStep>().apply {
            existing?.steps?.forEach { s ->
                add(
                    DraftStep(
                        signalId = s.step.signalId,
                        signalName = s.signalName,
                        remoteName = s.remoteName,
                        delayAfterMs = s.step.delayAfterMs,
                        delayJitterPercent = s.step.delayJitterPercent,
                        repeatCount = s.step.repeatCount,
                    )
                )
            }
        }
    }

    val dayChips = listOf(
        "Mo" to 1, "Di" to 2, "Mi" to 4, "Do" to 8, "Fr" to 16, "Sa" to 32, "So" to 64,
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = if (existing == null) "Neue Routine" else "Routine bearbeiten",
            style = MaterialTheme.typography.titleLarge,
        )

        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("Name") },
            placeholder = { Text("z. B. Abendlicht an") },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("routine_name_input"),
        )

        OutlinedTextField(
            value = profileName,
            onValueChange = { profileName = it },
            label = { Text("Plan / Profil") },
            placeholder = { Text("z. B. X-Mas, Urlaub, Standard") },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("routine_profile_input"),
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            profileChips.forEach { chip ->
                FilterChip(
                    selected = profileName.equals(chip, ignoreCase = true),
                    onClick = { profileName = chip },
                    label = { Text(chip) },
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = !useInterval,
                onClick = { useInterval = false },
                label = { Text("Feste Uhrzeit") },
            )
            FilterChip(
                selected = useInterval,
                onClick = { useInterval = true },
                label = { Text("Intervall") },
            )
        }

        if (!useInterval) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TimeStepper(
                        label = "Stunde",
                        value = String.format(Locale.GERMANY, "%02d", hour),
                        onMinus = { hour = (hour + 23) % 24 },
                        onPlus = { hour = (hour + 1) % 24 },
                    )
                    Text(":", style = MaterialTheme.typography.displaySmall)
                    TimeStepper(
                        label = "Minute",
                        value = String.format(Locale.GERMANY, "%02d", minute),
                        onMinus = { minute = (minute + 59) % 60 },
                        onPlus = { minute = (minute + 1) % 60 },
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                dayChips.forEach { (label, bit) ->
                    val selected = (daysMask and bit) != 0
                    FilterChip(
                        selected = selected,
                        onClick = {
                            daysMask = if (selected) daysMask and bit.inv() else daysMask or bit
                        },
                        label = { Text(label) },
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Zufalls-Streuung (Jitter, exakt)", style = MaterialTheme.typography.bodySmall)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = { jitterMinutes = (jitterMinutes.roundToInt() - 1).coerceAtLeast(0).toFloat() },
                            contentPadding = PaddingValues(horizontal = 8.dp),
                        ) { Text("−") }
                        Text(
                            "±${jitterMinutes.roundToInt()} Min",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                        )
                        TextButton(
                            onClick = { jitterMinutes = (jitterMinutes.roundToInt() + 1).coerceAtMost(60).toFloat() },
                            contentPadding = PaddingValues(horizontal = 8.dp),
                        ) { Text("+") }
                    }
                }
                Slider(
                    value = jitterMinutes,
                    onValueChange = { jitterMinutes = it.roundToInt().toFloat() },
                    valueRange = 0f..60f,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Wahrscheinlichkeit pro Tag (exakt)", style = MaterialTheme.typography.bodySmall)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = { chancePercent = (chancePercent.roundToInt() - 1).coerceAtLeast(10).toFloat() },
                            contentPadding = PaddingValues(horizontal = 8.dp),
                        ) { Text("−") }
                        Text(
                            "${chancePercent.roundToInt()}%",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                        )
                        TextButton(
                            onClick = { chancePercent = (chancePercent.roundToInt() + 1).coerceAtMost(100).toFloat() },
                            contentPadding = PaddingValues(horizontal = 8.dp),
                        ) { Text("+") }
                    }
                }
                Slider(
                    value = chancePercent,
                    onValueChange = { chancePercent = it.roundToInt().toFloat() },
                    valueRange = 10f..100f,
                )
            }
        } else {
            val presets = listOf(15, 30, 60, 120, 360)
            Text("Alle wie viele Minuten ausführen?", style = MaterialTheme.typography.bodyMedium)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                presets.forEach { min ->
                    FilterChip(
                        selected = intervalMinutes == min,
                        onClick = { intervalMinutes = min },
                        label = { Text(if (min >= 60) "${min / 60} Std." else "$min Min.") },
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("IR-Ablauf (${draftSteps.size})", style = MaterialTheme.typography.titleMedium)
            OutlinedButton(
                onClick = { showSignalPicker = true },
                modifier = Modifier.testTag("add_routine_step_button"),
            ) {
                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Taste hinzu")
            }
        }

        if (draftSteps.isEmpty()) {
            Text(
                text = "Füge mindestens eine Taste hinzu (z. B. An → Pause → Blau).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            draftSteps.forEachIndexed { idx, step ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${idx + 1}. ${step.signalName}",
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    text = step.remoteName,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Row {
                                IconButton(
                                    onClick = {
                                        if (idx > 0) {
                                            val tmp = draftSteps[idx - 1]
                                            draftSteps[idx - 1] = step
                                            draftSteps[idx] = tmp
                                        }
                                    },
                                    enabled = idx > 0,
                                ) {
                                    Icon(Icons.Rounded.ArrowUpward, contentDescription = "Nach oben", modifier = Modifier.size(18.dp))
                                }
                                IconButton(
                                    onClick = {
                                        if (idx < draftSteps.lastIndex) {
                                            val tmp = draftSteps[idx + 1]
                                            draftSteps[idx + 1] = step
                                            draftSteps[idx] = tmp
                                        }
                                    },
                                    enabled = idx < draftSteps.lastIndex,
                                ) {
                                    Icon(Icons.Rounded.ArrowDownward, contentDescription = "Nach unten", modifier = Modifier.size(18.dp))
                                }
                                IconButton(onClick = { draftSteps.removeAt(idx) }) {
                                    Icon(
                                        Icons.Outlined.DeleteOutline,
                                        contentDescription = "Schritt entfernen",
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Pause:", style = MaterialTheme.typography.bodySmall)
                            listOf(
                                0,
                                2_000,
                                30_000,
                                5 * 60_000,
                                15 * 60_000,
                                30 * 60_000,
                                60 * 60_000,
                                120 * 60_000,
                                180 * 60_000,
                            ).forEach { ms ->
                                FilterChip(
                                    selected = step.delayAfterMs == ms,
                                    onClick = { draftSteps[idx] = step.copy(delayAfterMs = ms) },
                                    label = { Text(DurationUtils.formatDuration(ms.toLong())) },
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Pause: ${DurationUtils.formatDuration(step.delayAfterMs.toLong())} · ×${step.repeatCount}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                                color = MaterialTheme.colorScheme.secondary,
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton(
                                    onClick = {
                                        val next = (step.delayAfterMs - 60_000).coerceAtLeast(0)
                                        draftSteps[idx] = step.copy(delayAfterMs = next)
                                    },
                                    contentPadding = PaddingValues(horizontal = 6.dp),
                                ) { Text("−1m") }
                                TextButton(
                                    onClick = {
                                        val next = (step.delayAfterMs + 60_000).coerceAtMost(DurationUtils.MAX_STEP_DELAY_MS.toInt())
                                        draftSteps[idx] = step.copy(delayAfterMs = next)
                                    },
                                    contentPadding = PaddingValues(horizontal = 6.dp),
                                ) { Text("+1m") }
                                TextButton(
                                    onClick = {
                                        draftSteps[idx] = step.copy(repeatCount = (step.repeatCount - 1).coerceAtLeast(1))
                                    },
                                    contentPadding = PaddingValues(horizontal = 6.dp),
                                ) { Text("−×") }
                                TextButton(
                                    onClick = {
                                        draftSteps[idx] = step.copy(repeatCount = (step.repeatCount + 1).coerceAtMost(10))
                                    },
                                    contentPadding = PaddingValues(horizontal = 6.dp),
                                ) { Text("+×") }
                            }
                        }
                        if (step.delayAfterMs > 0) {
                            Column {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text("Zufall (±${step.delayJitterPercent}%):", style = MaterialTheme.typography.bodySmall)
                                    listOf(0 to "Fest", 15 to "±15%", 30 to "±30%", 50 to "±50%", 55 to "±55%", 60 to "±60%").forEach { (pct, label) ->
                                        FilterChip(
                                            selected = step.delayJitterPercent == pct,
                                            onClick = { draftSteps[idx] = step.copy(delayJitterPercent = pct) },
                                            label = { Text(label) },
                                        )
                                    }
                                }
                                Slider(
                                    value = step.delayJitterPercent.toFloat(),
                                    onValueChange = { draftSteps[idx] = step.copy(delayJitterPercent = it.roundToInt().coerceIn(0, 60)) },
                                    valueRange = 0f..60f,
                                )
                            }
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Routine aktiv", style = MaterialTheme.typography.bodyLarge)
            Switch(checked = enabled, onCheckedChange = { enabled = it })
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(onClick = onCancel, modifier = Modifier.weight(1f)) {
                Text("Abbrechen")
            }
            Button(
                onClick = {
                    val entity = (existing?.routine ?: RoutineEntity(name = "")).copy(
                        name = name.trim().ifEmpty { "Routine ${draftSteps.firstOrNull()?.signalName.orEmpty()}" },
                        enabled = enabled,
                        hour = hour,
                        minute = minute,
                        daysOfWeekMask = if (daysMask == 0) 127 else daysMask,
                        intervalMinutes = if (useInterval) intervalMinutes else 0,
                        jitterMinutes = if (useInterval) 0 else jitterMinutes.roundToInt(),
                        executionChancePercent = if (useInterval) 100 else chancePercent.roundToInt(),
                        profileName = profileName.trim().ifEmpty { "Standard" },
                    )
                    val stepEntities = draftSteps.mapIndexed { i, d ->
                        RoutineStepEntity(
                            routineId = entity.id,
                            signalId = d.signalId,
                            delayAfterMs = d.delayAfterMs,
                            delayJitterPercent = d.delayJitterPercent,
                            repeatCount = d.repeatCount,
                            stepOrder = i,
                        )
                    }
                    onSave(entity, stepEntities)
                },
                enabled = draftSteps.isNotEmpty(),
                modifier = Modifier
                    .weight(1f)
                    .testTag("save_routine_button"),
            ) {
                Text("Speichern")
            }
        }
    }

    if (showSignalPicker) {
        AlertDialog(
            onDismissRequest = { showSignalPicker = false },
            title = { Text("IR-Taste auswählen") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(320.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    signals.forEach { sig ->
                        val rName = remoteMap[sig.remoteId]?.name ?: "Fernbedienung"
                        FilledTonalButton(
                            onClick = {
                                draftSteps.add(
                                    DraftStep(
                                        signalId = sig.id,
                                        signalName = sig.displayName,
                                        remoteName = rName,
                                        delayAfterMs = 1500,
                                        repeatCount = sig.repeatCount,
                                    )
                                )
                                showSignalPicker = false
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            ),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(sig.displayName, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    rName,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSignalPicker = false }) { Text("Schließen") }
            },
        )
    }
}

@Composable
private fun TimeStepper(
    label: String,
    value: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        FilledTonalButton(onClick = onPlus, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)) {
            Text("+")
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.displaySmall.copy(fontFamily = JetBrainsMonoFamily),
        )
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(6.dp))
        FilledTonalButton(onClick = onMinus, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)) {
            Text("−")
        }
    }
}

@Composable
private fun RoutineTestDialog(
    title: String,
    steps: List<RoutineTestStep>,
    testState: RoutineTestState?,
    onStart: (speedMultiplier: Int, dryRun: Boolean) -> Unit,
    onCancelRun: () -> Unit,
    onDismiss: () -> Unit,
) {
    var speedMultiplier by remember { mutableIntStateOf(600) }
    var dryRun by remember { mutableStateOf(true) }

    val totalSimMs = remember(steps) {
        steps.dropLast(1).sumOf { it.delayAfterMs }
    }
    val estRealMs = remember(steps, speedMultiplier) {
        steps.dropLast(1).sumOf { s ->
            when {
                speedMultiplier <= 0 -> 500L
                s.delayAfterMs <= 0L -> 150L
                else -> (s.delayAfterMs / speedMultiplier).coerceIn(120L, 10_000L)
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Zeitraffer-Test: $title", maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (testState == null) {
                    Text(
                        text = "Simulierte Dauer: ${DurationUtils.formatDuration(totalSimMs)} → Testdauer ca. ${DurationUtils.formatDuration(estRealMs)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                    Text("Geschwindigkeit", style = MaterialTheme.typography.titleSmall)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        listOf(
                            10 to "10×",
                            60 to "60×",
                            600 to "600×",
                            3600 to "3600×",
                            0 to "Sofort (0,5s)",
                        ).forEach { (speed, label) ->
                            FilterChip(
                                selected = speedMultiplier == speed,
                                onClick = { speedMultiplier = speed },
                                label = { Text(label) },
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text("Nur Vorschau (kein IR senden)", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = if (dryRun) "Prüft Zeiten & Schritte ohne Licht zu schalten" else "Sendet echte IR-Signale im Zeitraffer!",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = dryRun, onCheckedChange = { dryRun = it })
                    }
                } else {
                    val progress = if (testState.totalSteps > 0) {
                        (testState.currentStepIndex.toFloat() / testState.totalSteps.toFloat()).coerceIn(0f, 1f)
                    } else 0f
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                    Text(
                        text = "Simulierte Zeit: ${DurationUtils.formatClockOffset(testState.simulatedElapsedMs)} · Schritt ${testState.currentStepIndex}/${testState.totalSteps}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                        color = MaterialTheme.colorScheme.primary,
                    )
                    testState.summary?.let { summary ->
                        Text(
                            text = summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.secondary,
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (testState.events.isEmpty()) {
                                Text("Startet…", style = MaterialTheme.typography.labelSmall)
                            } else {
                                testState.events.forEach { ev ->
                                    Text(ev, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            when {
                testState == null -> Button(
                    onClick = { onStart(speedMultiplier, dryRun) },
                    modifier = Modifier.testTag("start_routine_test_button"),
                ) {
                    Text(if (dryRun) "Vorschau starten" else "Echt-Test starten")
                }
                testState.running -> Button(
                    onClick = onCancelRun,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                ) {
                    Text("Stoppen")
                }
                else -> Button(onClick = onDismiss) {
                    Text("Fertig")
                }
            }
        },
        dismissButton = {
            if (testState == null || !testState.running) {
                TextButton(onClick = onDismiss) { Text("Schließen") }
            }
        },
    )
}
