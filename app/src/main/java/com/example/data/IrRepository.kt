package com.example.data

import com.example.ir.FlipperIrParser
import com.example.ir.IrImportResult
import com.example.ir.IrTransmitResult
import com.example.ir.IrTransmitter
import com.example.util.DurationUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class ImportOutcome(
    val remoteId: Long,
    val importedCount: Int,
    val skippedCount: Int,
    val warning: String?,
)

data class RoutineExecutionOutcome(
    val success: Boolean,
    val message: String,
    val executedSteps: Int,
    val totalSteps: Int,
    /** Wenn gesetzt, soll der nächste Schritt nach delayMs per AlarmManager fortgesetzt werden. */
    val nextStep: Pair<Int, Long>? = null,
)

class IrRepository(
    private val db: AppDatabase,
    val transmitter: IrTransmitter,
    val settings: AppSettings,
) {
    private val seedMutex = Mutex()

    val remotes: Flow<List<IrRemoteEntity>> = db.remoteDao().observeAll()
    val signals: Flow<List<IrSignalEntity>> = db.signalDao().observeAll()
    val recentLogs: Flow<List<TxLogEntity>> = db.txLogDao().observeRecent()

    val routinesWithSteps: Flow<List<RoutineWithSteps>> = combine(
        db.routineDao().observeAllRoutines(),
        db.routineDao().observeAllSteps(),
        db.signalDao().observeAll(),
        db.remoteDao().observeAll(),
    ) { routines, steps, signals, remotes ->
        val signalMap = signals.associateBy { it.id }
        val remoteMap = remotes.associateBy { it.id }
        val groupedSteps = steps.groupBy { it.routineId }

        routines.map { routine ->
            val displaySteps = groupedSteps[routine.id].orEmpty()
                .sortedBy { it.stepOrder }
                .mapNotNull { step ->
                    val sig = signalMap[step.signalId] ?: return@mapNotNull null
                    val rem = remoteMap[sig.remoteId]
                    RoutineStepDisplay(
                        step = step,
                        signalName = sig.displayName,
                        remoteName = rem?.name ?: "Unbekannt",
                    )
                }
            RoutineWithSteps(routine = routine, steps = displaySteps)
        }
    }.flowOn(Dispatchers.Default)

    /**
     * Lädt die mitgelieferte Remote6.ir-Beispieldatei einmalig beim ersten App-Start vor.
     */
    suspend fun ensureSampleSeeded() = seedMutex.withLock {
        if (settings.isSeedDone() || db.remoteDao().count() > 0) {
            settings.markSeedDone()
            return@withLock
        }
        val imported = importIrContent(
            remoteName = FlipperIrParser.SAMPLE_REMOTE6_NAME,
            fileName = FlipperIrParser.SAMPLE_REMOTE6_FILE,
            content = FlipperIrParser.SAMPLE_REMOTE6_CONTENT,
        )
        if (imported.isSuccess) {
            val remoteId = imported.getOrNull()?.remoteId
            if (remoteId != null) {
                val seededSignals = db.signalDao().getByRemote(remoteId)
                val anSig = seededSignals.firstOrNull { it.originalName.equals("An", ignoreCase = true) }
                val blauSig = seededSignals.firstOrNull { it.originalName.equals("Blau", ignoreCase = true) }
                if (anSig != null && blauSig != null) {
                    val routineId = db.routineDao().insertRoutine(
                        RoutineEntity(
                            name = "Abendlicht (Beispiel)",
                            enabled = false,
                            hour = 21,
                            minute = 30,
                            daysOfWeekMask = 127,
                            intervalMinutes = 0,
                        )
                    )
                    db.routineDao().insertSteps(
                        listOf(
                            RoutineStepEntity(
                                routineId = routineId,
                                signalId = anSig.id,
                                delayAfterMs = 800,
                                repeatCount = 1,
                                stepOrder = 0,
                            ),
                            RoutineStepEntity(
                                routineId = routineId,
                                signalId = blauSig.id,
                                delayAfterMs = 0,
                                repeatCount = 1,
                                stepOrder = 1,
                            ),
                        )
                    )
                }
            }
            settings.markSeedDone()
        }
    }

    /**
     * Importiert den exakten 12-Routinen-"X-Mas"-Plan des Nutzers einmalig (ungeglättet).
     * Läuft auch auf Bestandsinstallationen, falls noch nicht geschehen.
     */
    suspend fun ensureXmasPlanSeeded(): List<RoutineEntity> = seedMutex.withLock {
        if (settings.isXmasPlanSeeded()) return@withLock emptyList()
        val existing = db.routineDao().getAllRoutines()
        if (existing.any { it.profileName.equals(com.example.routine.XmasPresetPlan.PROFILE_NAME, ignoreCase = true) }) {
            settings.markXmasPlanSeeded()
            return@withLock emptyList()
        }
        val created = importXmasPresetPlanInternal(pauseOthers = false)
        if (created.isNotEmpty()) {
            settings.markXmasPlanSeeded()
        }
        created
    }

    suspend fun importXmasPresetPlan(pauseOthers: Boolean = false): List<RoutineEntity> =
        seedMutex.withLock {
            importXmasPresetPlanInternal(pauseOthers = pauseOthers)
        }

    private suspend fun importXmasPresetPlanInternal(pauseOthers: Boolean): List<RoutineEntity> {
        var remotes = db.remoteDao().getAll()
        var signals = db.signalDao().getAll()
        if (signals.isEmpty()) {
            importIrContent(
                remoteName = FlipperIrParser.SAMPLE_REMOTE6_NAME,
                fileName = FlipperIrParser.SAMPLE_REMOTE6_FILE,
                content = FlipperIrParser.SAMPLE_REMOTE6_CONTENT,
            )
            remotes = db.remoteDao().getAll()
            signals = db.signalDao().getAll()
        }
        val parsed = com.example.routine.RoutineJsonCodec.parse(
            jsonText = com.example.routine.XmasPresetPlan.JSON_CONTENT,
            remotes = remotes,
            signals = signals,
            profileOverride = com.example.routine.XmasPresetPlan.PROFILE_NAME,
        )
        if (parsed.drafts.isEmpty()) return emptyList()
        if (pauseOthers) {
            db.routineDao().getAllRoutines()
                .filter { !it.profileName.equals(com.example.routine.XmasPresetPlan.PROFILE_NAME, ignoreCase = true) }
                .forEach { db.routineDao().setEnabled(it.id, false) }
        }
        val saved = mutableListOf<RoutineEntity>()
        for (draft in parsed.drafts) {
            val id = saveRoutine(draft.routine, draft.steps)
            saved += draft.routine.copy(id = id)
        }
        return saved
    }

    suspend fun importIrContent(
        remoteName: String,
        fileName: String,
        content: String,
    ): Result<ImportOutcome> {
        val parsed: IrImportResult = FlipperIrParser.parse(content)
        if (parsed.signals.isEmpty()) {
            return Result.failure(IllegalArgumentException(parsed.warning ?: "Keine Signale gefunden."))
        }
        val cleanName = remoteName.trim().ifEmpty {
            fileName.removeSuffix(".ir").removeSuffix(".txt").ifEmpty { "Fernbedienung" }
        }
        val remoteId = db.remoteDao().insert(
            IrRemoteEntity(
                name = cleanName,
                sourceFileName = fileName,
                sortOrder = db.remoteDao().count(),
            )
        )
        val entities = parsed.signals.mapIndexed { idx, sig ->
            IrSignalEntity(
                remoteId = remoteId,
                displayName = sig.name,
                originalName = sig.name,
                type = sig.type,
                protocol = sig.protocol,
                address = sig.address,
                command = sig.command,
                frequency = sig.frequency,
                dutyCycle = sig.dutyCycle,
                rawData = sig.rawData,
                repeatCount = 1,
                accentTag = FlipperIrParser.suggestAccentTag(sig.name),
                sortOrder = idx,
            )
        }
        db.signalDao().insertAll(entities)
        return Result.success(
            ImportOutcome(
                remoteId = remoteId,
                importedCount = entities.size,
                skippedCount = parsed.skippedCount,
                warning = parsed.warning,
            )
        )
    }

    suspend fun renameRemote(remoteId: Long, newName: String) {
        val existing = db.remoteDao().getById(remoteId) ?: return
        val clean = newName.trim()
        if (clean.isNotEmpty()) {
            db.remoteDao().update(existing.copy(name = clean))
        }
    }

    suspend fun deleteRemote(remoteId: Long) {
        db.remoteDao().deleteById(remoteId)
    }

    suspend fun updateSignal(signal: IrSignalEntity) {
        db.signalDao().update(signal)
    }

    suspend fun deleteSignal(signalId: Long) {
        db.signalDao().deleteById(signalId)
    }

    suspend fun getAllRemotes(): List<IrRemoteEntity> = db.remoteDao().getAll()
    suspend fun getAllSignals(): List<IrSignalEntity> = db.signalDao().getAll()
    suspend fun getSignalById(id: Long): IrSignalEntity? = db.signalDao().getById(id)
    suspend fun getAllRoutines(): List<RoutineEntity> = db.routineDao().getAllRoutines()
    suspend fun getRoutineById(id: Long): RoutineEntity? = db.routineDao().getRoutineById(id)
    suspend fun getStepsForRoutine(routineId: Long): List<RoutineStepEntity> =
        db.routineDao().getStepsForRoutine(routineId).sortedBy { it.stepOrder }
    suspend fun getRecentLogs(limit: Int = 50): List<TxLogEntity> = db.txLogDao().getRecent(limit)

    suspend fun getAllRoutinesWithSteps(): List<RoutineWithSteps> {
        val signalMap = db.signalDao().getAll().associateBy { it.id }
        val remoteMap = db.remoteDao().getAll().associateBy { it.id }
        return db.routineDao().getAllRoutines().map { routine ->
            val displaySteps = db.routineDao().getStepsForRoutine(routine.id)
                .sortedBy { it.stepOrder }
                .mapNotNull { step ->
                    val sig = signalMap[step.signalId] ?: return@mapNotNull null
                    val rem = remoteMap[sig.remoteId]
                    RoutineStepDisplay(step, sig.displayName, rem?.name ?: "Unbekannt")
                }
            RoutineWithSteps(routine = routine, steps = displaySteps)
        }
    }

    suspend fun getRoutineWithSteps(routineId: Long): RoutineWithSteps? {
        val routine = db.routineDao().getRoutineById(routineId) ?: return null
        val signalMap = db.signalDao().getAll().associateBy { it.id }
        val remoteMap = db.remoteDao().getAll().associateBy { it.id }
        val displaySteps = db.routineDao().getStepsForRoutine(routine.id)
            .sortedBy { it.stepOrder }
            .mapNotNull { step ->
                val sig = signalMap[step.signalId] ?: return@mapNotNull null
                val rem = remoteMap[sig.remoteId]
                RoutineStepDisplay(step, sig.displayName, rem?.name ?: "Unbekannt")
            }
        return RoutineWithSteps(routine = routine, steps = displaySteps)
    }

    suspend fun sendSignal(
        signal: IrSignalEntity,
        source: String = "APP",
        repeatOverride: Int? = null,
    ): IrTransmitResult {
        val cfg = settings.current
        val remoteName = db.remoteDao().getById(signal.remoteId)?.name ?: "Fernbedienung"
        val repeats = (repeatOverride ?: maxOf(signal.repeatCount, cfg.defaultRepeat)).coerceIn(1, 10)
        val result = transmitter.transmit(
            signal = signal,
            repeatCount = repeats,
            legacyMode = cfg.legacySamsungMode,
        )
        db.txLogDao().insert(
            TxLogEntity(
                signalName = signal.displayName,
                remoteName = remoteName,
                source = source,
                success = result.success,
                simulated = result.simulated,
                message = result.message,
            )
        )
        db.txLogDao().trimOldLogs()
        return result
    }

    suspend fun sendSignalById(
        signalId: Long,
        source: String = "API",
        repeatOverride: Int? = null,
    ): IrTransmitResult {
        val signal = db.signalDao().getById(signalId)
            ?: return IrTransmitResult(
                success = false,
                simulated = false,
                message = "Signal-ID $signalId nicht gefunden.",
            )
        return sendSignal(signal, source = source, repeatOverride = repeatOverride)
    }

    suspend fun sendSignalByName(
        remoteQuery: String?,
        buttonQuery: String,
        source: String = "API",
        repeatOverride: Int? = null,
    ): IrTransmitResult {
        val remotes = db.remoteDao().getAll()
        val signals = db.signalDao().getAll()
        val normalizedBtn = buttonQuery.trim().lowercase()
        val btnSlug = FlipperIrParser.toSlug(buttonQuery)

        val candidateSignals = if (!remoteQuery.isNullOrBlank()) {
            val rq = remoteQuery.trim().lowercase()
            val rSlug = FlipperIrParser.toSlug(remoteQuery)
            val matchedRemote = remotes.firstOrNull {
                it.id.toString() == rq ||
                    it.name.lowercase() == rq ||
                    it.sourceFileName.removeSuffix(".ir").lowercase() == rq ||
                    FlipperIrParser.toSlug(it.name) == rSlug
            }
            if (matchedRemote != null) {
                signals.filter { it.remoteId == matchedRemote.id }
            } else {
                signals.filter { remote ->
                    val rName = remotes.firstOrNull { it.id == remote.remoteId }?.name.orEmpty().lowercase()
                    rName.contains(rq)
                }
            }
        } else {
            signals
        }

        val match = candidateSignals.firstOrNull {
            it.displayName.lowercase() == normalizedBtn ||
                it.originalName.lowercase() == normalizedBtn ||
                FlipperIrParser.toSlug(it.displayName) == btnSlug ||
                FlipperIrParser.toSlug(it.originalName) == btnSlug
        } ?: return IrTransmitResult(
            success = false,
            simulated = false,
            message = "Taste \"$buttonQuery\"${if (!remoteQuery.isNullOrBlank()) " in \"$remoteQuery\"" else ""} nicht gefunden.",
        )

        return sendSignal(match, source = source, repeatOverride = repeatOverride)
    }

    suspend fun sendRaw(
        frequencyHz: Int,
        data: IntArray,
        source: String = "API",
    ): IrTransmitResult {
        val cfg = settings.current
        val result = transmitter.transmitRaw(frequencyHz, data, legacyMode = cfg.legacySamsungMode)
        db.txLogDao().insert(
            TxLogEntity(
                signalName = "RAW ${frequencyHz / 1000} kHz",
                remoteName = "API",
                source = source,
                success = result.success,
                simulated = result.simulated,
                message = result.message,
            )
        )
        db.txLogDao().trimOldLogs()
        return result
    }

    suspend fun saveRoutine(
        routine: RoutineEntity,
        steps: List<RoutineStepEntity>,
    ): Long {
        val id = if (routine.id == 0L) {
            db.routineDao().insertRoutine(routine)
        } else {
            db.routineDao().updateRoutine(routine)
            db.routineDao().deleteStepsForRoutine(routine.id)
            routine.id
        }
        if (steps.isNotEmpty()) {
            db.routineDao().insertSteps(
                steps.mapIndexed { idx, step ->
                    step.copy(id = 0, routineId = id, stepOrder = idx)
                }
            )
        }
        return id
    }

    suspend fun setRoutineEnabled(id: Long, enabled: Boolean) {
        db.routineDao().setEnabled(id, enabled)
    }

    suspend fun setProfileEnabled(profileName: String, enabled: Boolean) {
        db.routineDao().setProfileEnabled(profileName, enabled)
    }

    suspend fun setOnlyProfileEnabled(profileName: String) {
        db.routineDao().setOnlyProfileEnabled(profileName)
    }

    suspend fun renameProfile(oldName: String, newName: String) {
        val clean = newName.trim().ifEmpty { "Standard" }
        db.routineDao().renameProfile(oldName, clean)
    }

    suspend fun deleteProfile(profileName: String) {
        db.routineDao().deleteProfile(profileName)
    }

    /**
     * Ersetzt alle Routinen eines Plans atomar (z. B. beim MQTT-Plan-Update oder Re-Import).
     */
    suspend fun replaceProfileRoutines(
        profileName: String,
        drafts: List<Pair<RoutineEntity, List<RoutineStepEntity>>>,
        pauseOthers: Boolean = false,
    ): List<RoutineEntity> {
        val cleanProfile = profileName.trim().ifEmpty { "Standard" }
        db.routineDao().deleteProfile(cleanProfile)
        if (pauseOthers) {
            db.routineDao().getAllRoutines().forEach {
                db.routineDao().setEnabled(it.id, false)
            }
        }
        val created = mutableListOf<RoutineEntity>()
        for ((routine, steps) in drafts) {
            val fixed = routine.copy(id = 0L, profileName = cleanProfile)
            val newId = saveRoutine(fixed, steps)
            created += fixed.copy(id = newId)
        }
        return created
    }

    /**
     * Klont alle Routinen & Schritte eines Plans 1:1 (ohne Rundung) in ein neues Profil.
     * Standardmäßig pausiert, damit nicht beide Pläne gleichzeitig senden.
     */
    suspend fun cloneProfile(
        sourceName: String,
        targetName: String,
        enableCloned: Boolean = false,
    ): List<RoutineEntity> {
        val cleanTarget = targetName.trim().ifEmpty { "$sourceName (Kopie)" }
        val sources = db.routineDao().getAllRoutines().filter { it.profileName == sourceName }
        val created = mutableListOf<RoutineEntity>()
        for (r in sources) {
            val steps = db.routineDao().getStepsForRoutine(r.id).sortedBy { it.stepOrder }
            val copyRoutine = r.copy(
                id = 0L,
                profileName = cleanTarget,
                enabled = enableCloned,
                lastTriggeredAt = 0L,
                createdAt = System.currentTimeMillis(),
            )
            val newId = saveRoutine(copyRoutine, steps)
            created += copyRoutine.copy(id = newId)
        }
        return created
    }

    /**
     * Bearbeitet einen gesamten Plan: Name ändern sowie optional Startzeiten,
     * Jitter-Minuten und Wahrscheinlichkeit exakt (ohne Glättung) verschieben.
     */
    suspend fun updateProfileBatch(
        oldName: String,
        newName: String,
        timeShiftMinutes: Int = 0,
        jitterDeltaMinutes: Int = 0,
        chanceDeltaPercent: Int = 0,
    ): List<RoutineEntity> {
        val cleanNew = newName.trim().ifEmpty { oldName }
        val items = db.routineDao().getAllRoutines().filter { it.profileName == oldName }
        val updatedList = mutableListOf<RoutineEntity>()
        for (r in items) {
            val newHourMinute = if (r.intervalMinutes == 0 && timeShiftMinutes != 0) {
                val total = (((r.hour * 60 + r.minute + timeShiftMinutes) % 1440) + 1440) % 1440
                (total / 60) to (total % 60)
            } else {
                r.hour to r.minute
            }
            val updated = r.copy(
                profileName = cleanNew,
                hour = newHourMinute.first,
                minute = newHourMinute.second,
                jitterMinutes = if (r.intervalMinutes == 0) {
                    (r.jitterMinutes + jitterDeltaMinutes).coerceIn(0, 60)
                } else {
                    0
                },
                executionChancePercent = if (r.intervalMinutes == 0) {
                    (r.executionChancePercent + chanceDeltaPercent).coerceIn(10, 100)
                } else {
                    100
                },
            )
            db.routineDao().updateRoutine(updated)
            updatedList += updated
        }
        return updatedList
    }

    suspend fun deleteRoutine(id: Long) {
        db.routineDao().deleteRoutineById(id)
    }

    suspend fun executeRoutine(routineId: Long, source: String = "ROUTINE"): Pair<Boolean, String> {
        val outcome = executeRoutineFromStep(
            routineId = routineId,
            startStepIndex = 0,
            source = source,
            inlineDelayLimitMs = 20_000L,
        )
        return outcome.success to outcome.message
    }

    /**
     * Führt eine Routine ab einem bestimmten Schritt aus.
     * Kurze Pausen (<= inlineDelayLimitMs) laufen direkt weiter; lange Pausen (Minuten/Stunden)
     * werden als nextStep zurückgegeben, damit AlarmManager stromsparend & Doze-sicher fortsetzt.
     */
    suspend fun executeRoutineFromStep(
        routineId: Long,
        startStepIndex: Int = 0,
        source: String = "ROUTINE",
        inlineDelayLimitMs: Long = 20_000L,
    ): RoutineExecutionOutcome {
        val routine = db.routineDao().getRoutineById(routineId)
            ?: return RoutineExecutionOutcome(false, "Routine $routineId nicht gefunden.", 0, 0)
        val steps = db.routineDao().getStepsForRoutine(routineId).sortedBy { it.stepOrder }
        if (steps.isEmpty()) {
            return RoutineExecutionOutcome(false, "Routine \"${routine.name}\" enthält keine Schritte.", 0, 0)
        }
        if (startStepIndex >= steps.size) {
            return RoutineExecutionOutcome(true, "Routine \"${routine.name}\" abgeschlossen.", 0, steps.size)
        }

        var okCount = 0
        var executed = 0
        var idx = startStepIndex.coerceAtLeast(0)
        while (idx < steps.size) {
            val step = steps[idx]
            val res = sendSignalById(
                signalId = step.signalId,
                source = source,
                repeatOverride = step.repeatCount.coerceIn(1, 10),
            )
            executed++
            if (res.success) okCount++

            if (idx < steps.lastIndex) {
                val plannedDelay = DurationUtils.applyStepJitter(
                    delayMs = step.delayAfterMs.toLong(),
                    jitterPercent = step.delayJitterPercent,
                )
                if (plannedDelay > inlineDelayLimitMs) {
                    db.routineDao().updateLastTriggered(routineId, System.currentTimeMillis())
                    val nextWait = DurationUtils.formatDuration(plannedDelay)
                    return RoutineExecutionOutcome(
                        success = okCount == executed,
                        message = "Routine \"${routine.name}\": Schritt ${idx + 1}/${steps.size} gesendet · nächster in $nextWait",
                        executedSteps = executed,
                        totalSteps = steps.size,
                        nextStep = (idx + 1) to plannedDelay,
                    )
                } else if (plannedDelay > 0L) {
                    delay(plannedDelay)
                }
            }
            idx++
        }

        db.routineDao().updateLastTriggered(routineId, System.currentTimeMillis())
        val msg = if (startStepIndex == 0) {
            "Routine \"${routine.name}\": $okCount/${steps.size} Schritte gesendet."
        } else {
            "Routine \"${routine.name}\" abgeschlossen (${steps.size}/${steps.size})."
        }
        return RoutineExecutionOutcome(
            success = okCount == executed,
            message = msg,
            executedSteps = executed,
            totalSteps = steps.size,
            nextStep = null,
        )
    }

    suspend fun clearLogs() {
        db.txLogDao().clearAll()
    }
}
