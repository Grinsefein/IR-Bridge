package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Casino
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FileCopy
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PlayCircleOutline
import androidx.compose.material.icons.outlined.ViewTimeline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.RoutineWithSteps
import com.example.routine.RoutinePlanSimulator
import com.example.routine.SimulatedDayEntry
import com.example.ui.components.SectionCard
import com.example.ui.components.StatusLedPill
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.util.DurationUtils

@Composable
fun PlanHeaderCard(
    profileName: String,
    items: List<RoutineWithSteps>,
    hasOtherProfiles: Boolean,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onTogglePlanEnabled: (Boolean) -> Unit,
    onActivateOnly: () -> Unit,
    onOpenDaySimulator: () -> Unit,
    onAddRoutineToPlan: () -> Unit,
    onEditPlan: () -> Unit,
    onClonePlan: () -> Unit,
    onExportPlanCopy: () -> Unit,
    onExportPlanFile: () -> Unit,
    onDeletePlan: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val activeCount = remember(items) { items.count { it.routine.enabled } }
    val allEnabled = activeCount == items.size && items.isNotEmpty()
    val someEnabled = activeCount > 0
    val weekCoverage = remember(items) {
        items.fold(0) { acc, it ->
            val mask = if (it.routine.daysOfWeekMask == 0) 127 else it.routine.daysOfWeekMask
            acc or mask
        }
    }

    var selectedDayBit by remember { mutableIntStateOf(0) } // 0 = Alle Tage
    var showMenu by remember { mutableStateOf(false) }

    val timelineItems = remember(items, selectedDayBit) {
        if (selectedDayBit == 0) items
        else items.filter {
            val mask = if (it.routine.daysOfWeekMask == 0) 127 else it.routine.daysOfWeekMask
            (mask and selectedDayBit) != 0
        }
    }

    SectionCard(modifier = modifier.testTag("plan_card_$profileName")) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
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
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (someEnabled) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surfaceVariant
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ViewTimeline,
                            contentDescription = null,
                            tint = if (someEnabled) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = profileName,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        StatusLedPill(
                            label = "$activeCount/${items.size} aktiv",
                            dotColor = when {
                                allEnabled -> MaterialTheme.colorScheme.secondary
                                someEnabled -> MaterialTheme.colorScheme.tertiary
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }

                Switch(
                    checked = someEnabled,
                    onCheckedChange = { wantEnabled -> onTogglePlanEnabled(wantEnabled) },
                    modifier = Modifier.testTag("plan_switch_$profileName"),
                )

                Box {
                    IconButton(
                        onClick = { showMenu = true },
                        modifier = Modifier.testTag("plan_menu_$profileName"),
                    ) {
                        Icon(Icons.Outlined.MoreVert, contentDescription = "Plan-Optionen")
                    }
                    DropdownMenu(
                        expanded = showMenu,
                        onDismissRequest = { showMenu = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Zeitfenster hinzufügen") },
                            leadingIcon = { Icon(Icons.Outlined.Add, contentDescription = null) },
                            onClick = {
                                showMenu = false
                                onAddRoutineToPlan()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Plan bearbeiten (Name / Zeiten)") },
                            leadingIcon = { Icon(Icons.Outlined.Edit, contentDescription = null) },
                            onClick = {
                                showMenu = false
                                onEditPlan()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Plan klonen") },
                            leadingIcon = { Icon(Icons.Outlined.FileCopy, contentDescription = null) },
                            onClick = {
                                showMenu = false
                                onClonePlan()
                            },
                        )
                        if (hasOtherProfiles) {
                            DropdownMenuItem(
                                text = { Text("Nur diesen Plan aktivieren") },
                                leadingIcon = { Icon(Icons.Outlined.PlayCircleOutline, contentDescription = null) },
                                onClick = {
                                    showMenu = false
                                    onActivateOnly()
                                },
                            )
                        }
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text("Als .json Datei exportieren") },
                            leadingIcon = { Icon(Icons.Outlined.FileDownload, contentDescription = null) },
                            onClick = {
                                showMenu = false
                                onExportPlanFile()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Plan-JSON kopieren") },
                            leadingIcon = { Icon(Icons.Outlined.ContentCopy, contentDescription = null) },
                            onClick = {
                                showMenu = false
                                onExportPlanCopy()
                            },
                        )
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text("Ganzen Plan löschen", color = MaterialTheme.colorScheme.error) },
                            leadingIcon = {
                                Icon(
                                    Icons.Outlined.DeleteOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                )
                            },
                            onClick = {
                                showMenu = false
                                onDeletePlan()
                            },
                        )
                    }
                }
            }

            // Wochentags-Abdeckung & Filter für 24h-Zeitstrahl
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(
                    selected = selectedDayBit == 0,
                    onClick = { selectedDayBit = 0 },
                    label = { Text("Alle (${items.size})") },
                )
                RoutinePlanSimulator.WEEKDAYS.forEach { (label, bit) ->
                    val hasSlot = (weekCoverage and bit) != 0
                    if (hasSlot) {
                        FilterChip(
                            selected = selectedDayBit == bit,
                            onClick = { selectedDayBit = if (selectedDayBit == bit) 0 else bit },
                            label = { Text(label) },
                        )
                    }
                }
            }

            // 24-Stunden-Zeitstrahl (inkl. ±Jitter-Bereiche)
            DayTimelineBar(items = timelineItems)

            // Aktionsleiste: Tages-Simulation + Liste ein-/ausklappen
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilledTonalButton(
                    onClick = onOpenDaySimulator,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("simulate_plan_day_$profileName"),
                ) {
                    Icon(Icons.Outlined.Casino, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Tag würfeln")
                }

                OutlinedButton(
                    onClick = onToggleExpand,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.testTag("toggle_plan_expand_$profileName"),
                ) {
                    Text(if (expanded) "Ausblenden" else "Zeiten (${items.size})")
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun DayTimelineBar(
    items: List<RoutineWithSteps>,
    modifier: Modifier = Modifier,
) {
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val primaryColor = MaterialTheme.colorScheme.primary
    val secondaryColor = MaterialTheme.colorScheme.secondary
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
    val tickColor = MaterialTheme.colorScheme.outlineVariant

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.background,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(26.dp),
            ) {
                val w = size.width
                val h = size.height
                val barY = 4.dp.toPx()
                val barH = h - 8.dp.toPx()

                drawRoundRect(
                    color = trackColor,
                    topLeft = Offset(0f, barY),
                    size = Size(w, barH),
                    cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                )

                // 6-Stunden-Rasterlinien
                listOf(0.25f, 0.5f, 0.75f).forEach { frac ->
                    drawLine(
                        color = tickColor,
                        start = Offset(w * frac, 0f),
                        end = Offset(w * frac, h),
                        strokeWidth = 1.dp.toPx(),
                    )
                }

                // Erst Jitter-Fenster, dann Startpunkte
                items.forEach { item ->
                    val r = item.routine
                    if (r.intervalMinutes > 0) return@forEach
                    val baseMin = r.hour * 60 + r.minute
                    val jitter = r.jitterMinutes.coerceIn(0, 60)
                    val baseColor = when {
                        !r.enabled -> mutedColor
                        r.executionChancePercent >= 70 -> primaryColor
                        else -> secondaryColor
                    }
                    if (jitter > 0) {
                        val startFrac = ((baseMin - jitter).coerceAtLeast(0)) / 1440f
                        val endFrac = ((baseMin + jitter).coerceAtMost(1440)) / 1440f
                        drawRoundRect(
                            color = baseColor.copy(alpha = if (r.enabled) 0.28f else 0.14f),
                            topLeft = Offset(w * startFrac, barY + 2.dp.toPx()),
                            size = Size((w * (endFrac - startFrac)).coerceAtLeast(4.dp.toPx()), barH - 4.dp.toPx()),
                            cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
                        )
                    }
                    val dotX = (w * (baseMin / 1440f)).coerceIn(3.dp.toPx(), w - 3.dp.toPx())
                    drawRoundRect(
                        color = baseColor,
                        topLeft = Offset(dotX - 2.dp.toPx(), barY),
                        size = Size(4.dp.toPx(), barH),
                        cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                listOf("00", "06", "12", "18", "24").forEach { hr ->
                    Text(
                        text = "$hr:00",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
fun DaySimulationDialog(
    profileName: String,
    items: List<RoutineWithSteps>,
    onDismiss: () -> Unit,
) {
    var selectedDayBit by remember { mutableIntStateOf(16) } // Freitag als abwechslungsreicher Start
    var rollSeed by remember { mutableIntStateOf(0) }

    val simulated = remember(items, selectedDayBit, rollSeed) {
        RoutinePlanSimulator.simulateDay(items, selectedDayBit)
    }
    val triggeredCount = simulated.count { it.triggered }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text("Zufalls-Tag: $profileName")
                Text(
                    text = "$triggeredCount von ${simulated.size} Slots ausgelöst (${RoutinePlanSimulator.weekdayLabel(selectedDayBit)})",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    RoutinePlanSimulator.WEEKDAYS.forEach { (label, bit) ->
                        FilterChip(
                            selected = selectedDayBit == bit,
                            onClick = { selectedDayBit = bit },
                            label = { Text(label) },
                        )
                    }
                }

                if (simulated.isEmpty()) {
                    Text(
                        text = "An diesem Wochentag sind keine festen Zeitfenster in „$profileName“ geplant.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        simulated.forEach { entry ->
                            SimulatedEntryCard(entry = entry)
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { rollSeed++ },
                modifier = Modifier.testTag("reroll_day_simulation_button"),
            ) {
                Icon(Icons.Outlined.Casino, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Neu würfeln")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Schließen") }
        },
    )
}

@Composable
private fun SimulatedEntryCard(entry: SimulatedDayEntry) {
    val active = entry.triggered
    val rolledClock = RoutinePlanSimulator.formatMinuteOfDay(entry.rolledMinuteOfDay)
    val baseClock = RoutinePlanSimulator.formatMinuteOfDay(entry.baseMinuteOfDay)
    val jitterSign = if (entry.jitterAppliedMinutes >= 0) "+" else ""

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (active) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.background,
        border = BorderStroke(
            1.dp,
            if (active) MaterialTheme.colorScheme.secondary.copy(alpha = 0.6f)
            else MaterialTheme.colorScheme.outlineVariant,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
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
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    active -> MaterialTheme.colorScheme.secondary
                                    !entry.enabled -> MaterialTheme.colorScheme.outline
                                    else -> MaterialTheme.colorScheme.tertiary
                                }
                            ),
                    )
                    Text(
                        text = if (active) "$rolledClock  ${entry.routineName}" else "$baseClock  ${entry.routineName}",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.Bold,
                            fontFamily = JetBrainsMonoFamily,
                        ),
                        color = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = when {
                        !entry.enabled -> "Aus"
                        active -> "${entry.executionChancePercent}% ✓"
                        else -> "${entry.executionChancePercent}% ✗"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = when {
                        !entry.enabled -> MaterialTheme.colorScheme.onSurfaceVariant
                        active -> MaterialTheme.colorScheme.secondary
                        else -> MaterialTheme.colorScheme.tertiary
                    },
                )
            }

            if (active) {
                Text(
                    text = "Basis $baseClock (${jitterSign}${entry.jitterAppliedMinutes} min) · Dauer ca. ${DurationUtils.formatDuration(entry.totalDurationMs)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                entry.steps.forEach { st ->
                    Text(
                        text = "${st.absoluteTimeLabel}  ${st.signalName}" +
                            (if (st.repeatCount > 1) " ×${st.repeatCount}" else "") +
                            (if (st.delayAfterMs > 0) " → +${DurationUtils.formatDuration(st.delayAfterMs)}" else ""),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFamily),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            } else {
                Text(
                    text = if (!entry.enabled) "Im Plan pausiert."
                    else "Zufallszahl ${entry.rolledChanceValue} > ${entry.executionChancePercent}% → heute übersprungen.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
fun CreatePlanDialog(
    onDismiss: () -> Unit,
    onCreate: (String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Neuen Plan anlegen") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Gib dem Plan einen Namen (z. B. „Ostern“, „Sommerurlaub“). Danach legst du direkt das erste Zeitfenster darin an.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Plan-Name") },
                    placeholder = { Text("z. B. Sommerurlaub") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("create_plan_name_input"),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onCreate(name.trim()) },
                enabled = name.trim().isNotEmpty(),
                modifier = Modifier.testTag("confirm_create_plan_button"),
            ) {
                Text("Weiter")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Abbrechen") }
        },
    )
}

@Composable
fun ClonePlanDialog(
    sourceName: String,
    onDismiss: () -> Unit,
    onConfirm: (targetName: String, enableCloned: Boolean) -> Unit,
) {
    var targetName by remember(sourceName) { mutableStateOf("$sourceName (Kopie)") }
    var enableCloned by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Plan klonen") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Erstellt eine exakte 1:1-Kopie aller Routinen und Schritte aus „$sourceName“ (ohne Rundung).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = targetName,
                    onValueChange = { targetName = it },
                    label = { Text("Neuer Plan-Name") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("clone_plan_name_input"),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Kopie sofort aktivieren", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = enableCloned, onCheckedChange = { enableCloned = it })
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(targetName.trim(), enableCloned) },
                enabled = targetName.trim().isNotEmpty(),
                modifier = Modifier.testTag("confirm_clone_plan_button"),
            ) {
                Text("Klonen")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Abbrechen") }
        },
    )
}

@Composable
fun EditPlanDialog(
    currentName: String,
    routineCount: Int,
    onDismiss: () -> Unit,
    onConfirm: (newName: String, timeShiftMinutes: Int, jitterDelta: Int, chanceDelta: Int) -> Unit,
) {
    var name by remember(currentName) { mutableStateOf(currentName) }
    var timeShiftMinutes by remember { mutableIntStateOf(0) }
    var jitterDelta by remember { mutableIntStateOf(0) }
    var chanceDelta by remember { mutableIntStateOf(0) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Plan bearbeiten") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Plan-Name") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("edit_plan_name_input"),
                )

                Text(
                    text = "Optionale Massen-Anpassung für alle $routineCount Routinen (exakt, keine Glättung):",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                DeltaStepperRow(
                    label = "Startzeiten verschieben",
                    valueText = if (timeShiftMinutes == 0) "Unverändert"
                    else "${if (timeShiftMinutes > 0) "+" else ""}$timeShiftMinutes Min.",
                    onMinus = { timeShiftMinutes = (timeShiftMinutes - 15).coerceAtLeast(-360) },
                    onPlus = { timeShiftMinutes = (timeShiftMinutes + 15).coerceAtMost(360) },
                    onFineMinus = { timeShiftMinutes = (timeShiftMinutes - 1).coerceAtLeast(-360) },
                    onFinePlus = { timeShiftMinutes = (timeShiftMinutes + 1).coerceAtMost(360) },
                )

                DeltaStepperRow(
                    label = "Jitter anpassen (±)",
                    valueText = if (jitterDelta == 0) "Unverändert"
                    else "${if (jitterDelta > 0) "+" else ""}$jitterDelta Min.",
                    onMinus = { jitterDelta = (jitterDelta - 5).coerceAtLeast(-60) },
                    onPlus = { jitterDelta = (jitterDelta + 5).coerceAtMost(60) },
                    onFineMinus = { jitterDelta = (jitterDelta - 1).coerceAtLeast(-60) },
                    onFinePlus = { jitterDelta = (jitterDelta + 1).coerceAtMost(60) },
                )

                DeltaStepperRow(
                    label = "Wahrscheinlichkeit",
                    valueText = if (chanceDelta == 0) "Unverändert"
                    else "${if (chanceDelta > 0) "+" else ""}$chanceDelta %",
                    onMinus = { chanceDelta = (chanceDelta - 10).coerceAtLeast(-90) },
                    onPlus = { chanceDelta = (chanceDelta + 10).coerceAtMost(90) },
                    onFineMinus = { chanceDelta = (chanceDelta - 1).coerceAtLeast(-90) },
                    onFinePlus = { chanceDelta = (chanceDelta + 1).coerceAtMost(90) },
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(name.trim(), timeShiftMinutes, jitterDelta, chanceDelta) },
                enabled = name.trim().isNotEmpty(),
                modifier = Modifier.testTag("confirm_edit_plan_button"),
            ) {
                Text("Speichern")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Abbrechen") }
        },
    )
}

@Composable
private fun DeltaStepperRow(
    label: String,
    valueText: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
    onFineMinus: () -> Unit,
    onFinePlus: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(label, style = MaterialTheme.typography.bodySmall)
                Text(
                    valueText,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFamily,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                OutlinedButton(
                    onClick = onMinus,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("−−") }
                OutlinedButton(
                    onClick = onFineMinus,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("−1") }
                OutlinedButton(
                    onClick = onFinePlus,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("+1") }
                OutlinedButton(
                    onClick = onPlus,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("++") }
            }
        }
    }
}

@Composable
fun RenameProfileDialog(
    currentName: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by remember(currentName) { mutableStateOf(currentName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Plan umbenennen") },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text("Plan-/Profil-Name") },
                placeholder = { Text("z. B. X-Mas Urlaub") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(text.trim()) },
                enabled = text.trim().isNotEmpty(),
            ) {
                Text("Speichern")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Abbrechen") }
        },
    )
}
