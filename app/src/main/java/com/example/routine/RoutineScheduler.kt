package com.example.routine

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.example.data.IrRepository
import com.example.data.RoutineEntity
import java.util.Calendar

object RoutineScheduler {

    const val EXTRA_ROUTINE_ID = "extra_routine_id"
    const val EXTRA_STEP_INDEX = "extra_step_index"
    const val EXTRA_SOURCE = "extra_source"
    const val ACTION_RUN_STEP_PREFIX = "com.example.action.RUN_ROUTINE_STEP_"

    suspend fun rescheduleAll(context: Context, repository: IrRepository) {
        val routines = repository.getAllRoutines()
        for (routine in routines) {
            if (routine.enabled) {
                schedule(context, routine)
            } else {
                cancel(context, routine.id)
            }
        }
    }

    fun schedule(context: Context, routine: RoutineEntity) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        if (!routine.enabled) {
            cancel(context, routine.id)
            return
        }
        val triggerAt = computeNextTriggerMillis(routine) ?: return
        val pending = pendingIntentFor(context, routine.id)

        scheduleAlarmCompat(alarmManager, triggerAt, pending)
    }

    fun scheduleNextStep(
        context: Context,
        routineId: Long,
        nextStepIndex: Int,
        delayMs: Long,
        source: String = "ROUTINE",
    ) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val triggerAt = System.currentTimeMillis() + delayMs.coerceAtLeast(1000L)
        val pending = pendingIntentForStep(context, routineId, nextStepIndex, source)
        scheduleAlarmCompat(alarmManager, triggerAt, pending)
    }

    private fun scheduleAlarmCompat(
        alarmManager: AlarmManager,
        triggerAt: Long,
        pending: PendingIntent,
    ) {
        try {
            val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                alarmManager.canScheduleExactAlarms()
            } else {
                true
            }
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && canExact ->
                    alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pending)
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ->
                    alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pending)
                canExact ->
                    alarmManager.setExact(AlarmManager.RTC_WAKEUP, triggerAt, pending)
                else ->
                    alarmManager.set(AlarmManager.RTC_WAKEUP, triggerAt, pending)
            }
        } catch (_: SecurityException) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pending)
            } else {
                alarmManager.set(AlarmManager.RTC_WAKEUP, triggerAt, pending)
            }
        }
    }

    fun cancel(context: Context, routineId: Long) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        alarmManager.cancel(pendingIntentFor(context, routineId))
        alarmManager.cancel(pendingIntentForStep(context, routineId, 0, "ROUTINE"))
    }

    fun computeNextTriggerMillis(routine: RoutineEntity, nowMs: Long = System.currentTimeMillis()): Long? {
        if (routine.intervalMinutes > 0) {
            return nowMs + routine.intervalMinutes.coerceAtLeast(1) * 60_000L
        }
        val mask = if (routine.daysOfWeekMask == 0) 127 else routine.daysOfWeekMask
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, routine.hour.coerceIn(0, 23))
            set(Calendar.MINUTE, routine.minute.coerceIn(0, 59))
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        // Bis zu 8 Tage voraus suchen
        val jitter = routine.jitterMinutes.coerceIn(0, 60)
        for (offset in 0..7) {
            val candidate = (cal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, offset) }
            val jitterOffsetMs = if (jitter > 0) {
                kotlin.random.Random.nextLong(-jitter * 60_000L, jitter * 60_000L + 1L)
            } else {
                0L
            }
            val candidateMs = candidate.timeInMillis + jitterOffsetMs
            if (candidateMs <= nowMs + 1000L) continue
            val dayBit = calendarDayToMaskBit(candidate.get(Calendar.DAY_OF_WEEK))
            if ((mask and dayBit) != 0) {
                return candidateMs
            }
        }
        return null
    }

    fun calendarDayToMaskBit(calDay: Int): Int = when (calDay) {
        Calendar.MONDAY -> 1
        Calendar.TUESDAY -> 2
        Calendar.WEDNESDAY -> 4
        Calendar.THURSDAY -> 8
        Calendar.FRIDAY -> 16
        Calendar.SATURDAY -> 32
        Calendar.SUNDAY -> 64
        else -> 1
    }

    fun formatDaysSummary(mask: Int, intervalMinutes: Int): String {
        if (intervalMinutes > 0) {
            return if (intervalMinutes % 60 == 0) {
                "Alle ${intervalMinutes / 60} Std."
            } else {
                "Alle $intervalMinutes Min."
            }
        }
        if (mask == 127 || mask == 0) return "Täglich"
        if (mask == 31) return "Mo–Fr"
        if (mask == 96) return "Sa–So"
        val labels = listOf("Mo" to 1, "Di" to 2, "Mi" to 4, "Do" to 8, "Fr" to 16, "Sa" to 32, "So" to 64)
        return labels.filter { (mask and it.second) != 0 }.joinToString(", ") { it.first }
    }

    private fun pendingIntentFlags(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }

    private fun pendingIntentFor(context: Context, routineId: Long): PendingIntent {
        val intent = Intent(context, RoutineAlarmReceiver::class.java).apply {
            action = "com.example.action.RUN_ROUTINE_$routineId"
            putExtra(EXTRA_ROUTINE_ID, routineId)
        }
        return PendingIntent.getBroadcast(
            context,
            routineId.toInt(),
            intent,
            pendingIntentFlags(),
        )
    }

    private fun pendingIntentForStep(
        context: Context,
        routineId: Long,
        nextStepIndex: Int,
        source: String,
    ): PendingIntent {
        val intent = Intent(context, RoutineAlarmReceiver::class.java).apply {
            action = "$ACTION_RUN_STEP_PREFIX$routineId"
            putExtra(EXTRA_ROUTINE_ID, routineId)
            putExtra(EXTRA_STEP_INDEX, nextStepIndex)
            putExtra(EXTRA_SOURCE, source)
        }
        return PendingIntent.getBroadcast(
            context,
            (100_000 + routineId.toInt()),
            intent,
            pendingIntentFlags(),
        )
    }
}
