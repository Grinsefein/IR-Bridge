package com.example.routine

import com.example.data.RoutineWithSteps
import com.example.util.DurationUtils
import java.util.Locale
import kotlin.random.Random

data class SimulatedStepEvent(
    val offsetFromStartMs: Long,
    val absoluteTimeLabel: String,
    val signalName: String,
    val remoteName: String,
    val repeatCount: Int,
    val delayAfterMs: Long,
)

data class SimulatedDayEntry(
    val routineId: Long,
    val routineName: String,
    val enabled: Boolean,
    val triggered: Boolean,
    val baseMinuteOfDay: Int,
    val rolledMinuteOfDay: Int,
    val jitterAppliedMinutes: Int,
    val executionChancePercent: Int,
    val rolledChanceValue: Int,
    val steps: List<SimulatedStepEvent>,
    val totalDurationMs: Long,
)

/**
 * Simuliert einen zufälligen kompletten Tag (00:00–23:59) für ein ganzes
 * Routinen-Profil (z. B. "X-Mas Urlaub"), inkl. Wahrscheinlichkeit, Start-Jitter
 * und zufälligen Schritt-Pausen.
 */
object RoutinePlanSimulator {

    val WEEKDAYS: List<Pair<String, Int>> = listOf(
        "Mo" to 1,
        "Di" to 2,
        "Mi" to 4,
        "Do" to 8,
        "Fr" to 16,
        "Sa" to 32,
        "So" to 64,
    )

    fun weekdayLabel(dayBit: Int): String =
        WEEKDAYS.firstOrNull { it.second == dayBit }?.first ?: "Mo"

    fun formatMinuteOfDay(minuteOfDay: Int): String {
        val wrapped = ((minuteOfDay % 1440) + 1440) % 1440
        val h = wrapped / 60
        val m = wrapped % 60
        return String.format(Locale.GERMANY, "%02d:%02d", h, m)
    }

    fun simulateDay(
        routines: List<RoutineWithSteps>,
        dayBit: Int,
        random: Random = Random.Default,
    ): List<SimulatedDayEntry> {
        val matching = routines.filter { item ->
            val r = item.routine
            val mask = if (r.daysOfWeekMask == 0) 127 else r.daysOfWeekMask
            r.intervalMinutes == 0 && (mask and dayBit) != 0
        }

        val entries = matching.map { item ->
            val r = item.routine
            val baseMin = (r.hour.coerceIn(0, 23) * 60) + r.minute.coerceIn(0, 59)
            val jitter = r.jitterMinutes.coerceIn(0, 60)
            val appliedJitter = if (jitter > 0) random.nextInt(-jitter, jitter + 1) else 0
            val rolledMin = ((baseMin + appliedJitter) % 1440 + 1440) % 1440

            val chance = r.executionChancePercent.coerceIn(10, 100)
            val roll = random.nextInt(1, 101) // 1..100
            val triggered = r.enabled && (chance >= 100 || roll <= chance)

            var elapsedMs = 0L
            val stepEvents = if (triggered) {
                item.steps.mapIndexed { idx, s ->
                    val absMin = rolledMin + (elapsedMs / 60_000L).toInt()
                    val delayAfter = if (idx == item.steps.lastIndex) {
                        0L
                    } else {
                        DurationUtils.applyStepJitter(
                            delayMs = s.step.delayAfterMs.toLong(),
                            jitterPercent = s.step.delayJitterPercent,
                            random = random,
                        )
                    }
                    val event = SimulatedStepEvent(
                        offsetFromStartMs = elapsedMs,
                        absoluteTimeLabel = formatMinuteOfDay(absMin),
                        signalName = s.signalName,
                        remoteName = s.remoteName,
                        repeatCount = s.step.repeatCount,
                        delayAfterMs = delayAfter,
                    )
                    elapsedMs += delayAfter
                    event
                }
            } else {
                emptyList()
            }

            SimulatedDayEntry(
                routineId = r.id,
                routineName = r.name,
                enabled = r.enabled,
                triggered = triggered,
                baseMinuteOfDay = baseMin,
                rolledMinuteOfDay = rolledMin,
                jitterAppliedMinutes = appliedJitter,
                executionChancePercent = chance,
                rolledChanceValue = roll,
                steps = stepEvents,
                totalDurationMs = elapsedMs,
            )
        }

        return entries.sortedBy { if (it.triggered) it.rolledMinuteOfDay else it.baseMinuteOfDay }
    }
}
