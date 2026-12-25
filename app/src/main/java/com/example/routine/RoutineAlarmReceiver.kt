package com.example.routine

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.IrBridgeApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlin.random.Random

class RoutineAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val routineId = intent.getLongExtra(RoutineScheduler.EXTRA_ROUTINE_ID, -1L)
        if (routineId <= 0L) return

        val isContinuation = intent.action?.startsWith(RoutineScheduler.ACTION_RUN_STEP_PREFIX) == true
        val startStepIndex = intent.getIntExtra(RoutineScheduler.EXTRA_STEP_INDEX, 0).coerceAtLeast(0)
        val source = intent.getStringExtra(RoutineScheduler.EXTRA_SOURCE) ?: "ROUTINE"

        val pendingResult = goAsync()
        val app = context.applicationContext as IrBridgeApp

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val routine = app.repository.getAllRoutines().firstOrNull { it.id == routineId }
                    ?: return@launch

                if (isContinuation) {
                    val outcome = app.repository.executeRoutineFromStep(
                        routineId = routineId,
                        startStepIndex = startStepIndex,
                        source = source,
                    )
                    outcome.nextStep?.let { (nextIdx, delayMs) ->
                        RoutineScheduler.scheduleNextStep(context, routineId, nextIdx, delayMs, source)
                    }
                    return@launch
                }

                if (routine.enabled) {
                    val chance = routine.executionChancePercent.coerceIn(10, 100)
                    val shouldRun = chance >= 100 || Random.nextInt(100) < chance
                    if (shouldRun) {
                        val outcome = app.repository.executeRoutineFromStep(
                            routineId = routineId,
                            startStepIndex = 0,
                            source = "ROUTINE",
                        )
                        outcome.nextStep?.let { (nextIdx, delayMs) ->
                            RoutineScheduler.scheduleNextStep(context, routineId, nextIdx, delayMs, "ROUTINE")
                        }
                    }
                    // Nächsten regulären Termin (inkl. neuer Jitter-Streuung) einplanen
                    RoutineScheduler.schedule(context, routine)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
