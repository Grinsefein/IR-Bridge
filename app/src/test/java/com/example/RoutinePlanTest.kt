package com.example

import com.example.data.IrRemoteEntity
import com.example.data.IrSignalEntity
import com.example.data.RoutineStepDisplay
import com.example.data.RoutineWithSteps
import com.example.routine.RoutineJsonCodec
import com.example.routine.RoutinePlanSimulator
import com.example.routine.XmasPresetPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
class RoutinePlanTest {

    private val remote = IrRemoteEntity(id = 1L, name = "Remote6 (LED)", sourceFileName = "Remote6.ir")
    private val signals = listOf(
        IrSignalEntity(id = 10L, remoteId = 1L, displayName = "An", originalName = "An", type = "parsed"),
        IrSignalEntity(id = 11L, remoteId = 1L, displayName = "Aus", originalName = "Aus", type = "parsed"),
        IrSignalEntity(id = 12L, remoteId = 1L, displayName = "Dunkel", originalName = "Dunkel", type = "parsed"),
        IrSignalEntity(id = 13L, remoteId = 1L, displayName = "Fade", originalName = "Fade", type = "parsed"),
        IrSignalEntity(id = 14L, remoteId = 1L, displayName = "Grun", originalName = "Grun", type = "parsed"),
        IrSignalEntity(id = 15L, remoteId = 1L, displayName = "Blau", originalName = "Blau", type = "parsed"),
    )

    @Test
    fun parsesAllTwelveXmasRoutinesIntoNamedProfile() {
        val userJson = """
        {
          "routines": [
            { "name": "Morgen-Kurzcheck", "enabled": true, "hour": 10, "minute": 30, "days": ["Mo", "Mi", "Fr"], "jitter_minutes": 55, "execution_chance": 40,
              "steps": [{ "button": "An", "delay_seconds": 2, "repeat": 2 }, { "button": "Dunkel", "delay_minutes": 15, "delay_jitter_percent": 60 }, { "button": "Aus", "delay_ms": 0, "repeat": 2 }] },
            { "name": "Mittags-Deko", "enabled": true, "hour": 13, "minute": 10, "days": ["Di", "Do", "Sa"], "jitter_minutes": 60, "execution_chance": 45,
              "steps": [{ "button": "An", "delay_seconds": 2, "repeat": 2 }, { "button": "Fade", "delay_minutes": 30, "delay_jitter_percent": 60 }, { "button": "Aus", "delay_ms": 0, "repeat": 2 }] },
            { "name": "Nachmittag-Chill", "enabled": true, "hour": 14, "minute": 30, "days": ["Fr", "So"], "jitter_minutes": 45, "execution_chance": 55,
              "steps": [{ "button": "An", "delay_seconds": 2, "repeat": 2 }, { "button": "Grun", "delay_minutes": 45, "delay_jitter_percent": 55 }, { "button": "Aus", "delay_ms": 0, "repeat": 2 }] },
            { "name": "Abend-MoMi", "enabled": true, "hour": 17, "minute": 20, "days": ["Mo", "Mi"], "jitter_minutes": 50, "execution_chance": 70,
              "steps": [{ "button": "An", "delay_seconds": 2, "repeat": 2 }, { "button": "Blau", "delay_minutes": 65, "delay_jitter_percent": 55 }, { "button": "Fade", "delay_minutes": 35, "delay_jitter_percent": 60 }, { "button": "Aus", "delay_ms": 0, "repeat": 2 }] },
            { "name": "Abend-DiDo", "enabled": true, "hour": 18, "minute": 0, "days": ["Di", "Do"], "jitter_minutes": 60, "execution_chance": 65,
              "steps": [{ "button": "An", "delay_seconds": 2, "repeat": 2 }, { "button": "Grun", "delay_minutes": 50, "delay_jitter_percent": 60 }, { "button": "Dunkel", "delay_minutes": 30, "delay_jitter_percent": 50 }, { "button": "Aus", "delay_ms": 0, "repeat": 2 }] },
            { "name": "Abend-Freitag", "enabled": true, "hour": 17, "minute": 25, "days": ["Fr"], "jitter_minutes": 45, "execution_chance": 75,
              "steps": [{ "button": "An", "delay_seconds": 2, "repeat": 2 }, { "button": "Fade", "delay_minutes": 40, "delay_jitter_percent": 60 }, { "button": "Grun", "delay_minutes": 45, "delay_jitter_percent": 55 }, { "button": "Aus", "delay_ms": 0, "repeat": 2 }] },
            { "name": "Abend-SaSo", "enabled": true, "hour": 17, "minute": 35, "days": ["Sa", "So"], "jitter_minutes": 55, "execution_chance": 70,
              "steps": [{ "button": "An", "delay_seconds": 2, "repeat": 2 }, { "button": "Blau", "delay_minutes": 55, "delay_jitter_percent": 55 }, { "button": "Dunkel", "delay_minutes": 35, "delay_jitter_percent": 60 }, { "button": "Aus", "delay_ms": 0, "repeat": 2 }] },
            { "name": "Nacht-MoDo", "enabled": true, "hour": 22, "minute": 15, "days": ["Mo", "Do"], "jitter_minutes": 55, "execution_chance": 90,
              "steps": [{ "button": "An", "delay_seconds": 2, "repeat": 2 }, { "button": "Grun", "delay_minutes": 50, "delay_jitter_percent": 60 }, { "button": "Blau", "delay_minutes": 65, "delay_jitter_percent": 55 }, { "button": "Dunkel", "delay_minutes": 40, "delay_jitter_percent": 60 }, { "button": "Aus", "delay_ms": 0, "repeat": 2 }] },
            { "name": "Nacht-DiMi", "enabled": true, "hour": 22, "minute": 30, "days": ["Di", "Mi"], "jitter_minutes": 60, "execution_chance": 85,
              "steps": [{ "button": "An", "delay_seconds": 2, "repeat": 2 }, { "button": "Fade", "delay_minutes": 40, "delay_jitter_percent": 60 }, { "button": "Dunkel", "delay_minutes": 75, "delay_jitter_percent": 55 }, { "button": "Aus", "delay_ms": 0, "repeat": 2 }] },
            { "name": "Nacht-FrSa", "enabled": true, "hour": 22, "minute": 10, "days": ["Fr", "Sa"], "jitter_minutes": 60, "execution_chance": 95,
              "steps": [{ "button": "An", "delay_seconds": 2, "repeat": 2 }, { "button": "Blau", "delay_minutes": 70, "delay_jitter_percent": 55 }, { "button": "Fade", "delay_minutes": 35, "delay_jitter_percent": 60 }, { "button": "Grun", "delay_minutes": 50, "delay_jitter_percent": 60 }, { "button": "Dunkel", "delay_minutes": 45, "delay_jitter_percent": 60 }, { "button": "Aus", "delay_ms": 0, "repeat": 2 }] },
            { "name": "Nacht-Sonntag", "enabled": true, "hour": 22, "minute": 0, "days": ["So"], "jitter_minutes": 55, "execution_chance": 90,
              "steps": [{ "button": "An", "delay_seconds": 2, "repeat": 2 }, { "button": "Blau", "delay_minutes": 80, "delay_jitter_percent": 55 }, { "button": "Dunkel", "delay_minutes": 55, "delay_jitter_percent": 60 }, { "button": "Aus", "delay_ms": 0, "repeat": 2 }] },
            { "name": "Nacht-Snack-Check", "enabled": true, "hour": 4, "minute": 35, "days": ["Mo", "Di", "Mi", "Do"], "jitter_minutes": 40, "execution_chance": 30,
              "steps": [{ "button": "An", "delay_seconds": 2, "repeat": 2 }, { "button": "Dunkel", "delay_minutes": 14, "delay_jitter_percent": 50 }, { "button": "Aus", "delay_ms": 0, "repeat": 2 }] }
          ]
        }
        """.trimIndent()

        val result = RoutineJsonCodec.parse(userJson, listOf(remote), signals, profileOverride = "X-Mas Urlaub")
        assertTrue("Expected no errors, got ${result.errors}", result.errors.isEmpty())
        assertTrue("Expected no warnings, got ${result.warnings}", result.warnings.isEmpty())
        assertEquals(12, result.drafts.size)
        assertTrue(result.drafts.all { it.routine.profileName == "X-Mas Urlaub" })

        val displayItems = result.drafts.mapIndexed { i, d ->
            RoutineWithSteps(
                routine = d.routine.copy(id = (i + 1).toLong()),
                steps = d.steps.map { st ->
                    val sig = signals.first { it.id == st.signalId }
                    RoutineStepDisplay(st, sig.displayName, remote.name)
                },
            )
        }

        // Freitag (bit=16): Morgen-Kurzcheck, Nachmittag-Chill, Abend-Freitag, Nacht-FrSa = 4 Slots
        val friSim = RoutinePlanSimulator.simulateDay(displayItems, dayBit = 16, random = Random(42))
        assertEquals(4, friSim.size)
        assertTrue(friSim.all { it.rolledMinuteOfDay in 0..1439 })
        assertTrue(friSim.zipWithNext().all { (a, b) ->
            val ta = if (a.triggered) a.rolledMinuteOfDay else a.baseMinuteOfDay
            val tb = if (b.triggered) b.rolledMinuteOfDay else b.baseMinuteOfDay
            ta <= tb
        })

        // Export & Re-Import erhält Profilname
        val exported = RoutineJsonCodec.exportProfileJson("X-Mas Urlaub", displayItems, listOf(remote), signals)
        assertEquals("X-Mas Urlaub", RoutineJsonCodec.detectProfileName(exported))
        val reimported = RoutineJsonCodec.parse(exported, listOf(remote), signals)
        assertEquals(12, reimported.drafts.size)
        assertTrue(reimported.drafts.all { it.routine.profileName == "X-Mas Urlaub" })
    }

    @Test
    fun xmasPresetPlanPreservesAllExactUnsmoothedValues() {
        val result = RoutineJsonCodec.parse(XmasPresetPlan.JSON_CONTENT, listOf(remote), signals)
        assertTrue("Expected no errors, got ${result.errors}", result.errors.isEmpty())
        assertTrue("Expected no warnings, got ${result.warnings}", result.warnings.isEmpty())
        assertEquals(12, result.drafts.size)
        assertTrue(result.drafts.all { it.routine.profileName == XmasPresetPlan.PROFILE_NAME })

        val byName = result.drafts.associateBy { it.routine.name }

        data class ExpectedRoutine(
            val name: String,
            val hour: Int,
            val minute: Int,
            val daysMask: Int,
            val jitterMinutes: Int,
            val chancePercent: Int,
            val stepDelaysMs: List<Int>,
            val stepJitterPct: List<Int>,
            val stepRepeats: List<Int>,
        )

        val expected = listOf(
            ExpectedRoutine("Morgen-Kurzcheck", 10, 30, 1 or 4 or 16, 55, 40, listOf(2_000, 15 * 60_000, 0), listOf(0, 60, 0), listOf(2, 1, 2)),
            ExpectedRoutine("Mittags-Deko", 13, 10, 2 or 8 or 32, 60, 45, listOf(2_000, 30 * 60_000, 0), listOf(0, 60, 0), listOf(2, 1, 2)),
            ExpectedRoutine("Nachmittag-Chill", 14, 30, 16 or 64, 45, 55, listOf(2_000, 45 * 60_000, 0), listOf(0, 55, 0), listOf(2, 1, 2)),
            ExpectedRoutine("Abend-MoMi", 17, 20, 1 or 4, 50, 70, listOf(2_000, 65 * 60_000, 35 * 60_000, 0), listOf(0, 55, 60, 0), listOf(2, 1, 1, 2)),
            ExpectedRoutine("Abend-DiDo", 18, 0, 2 or 8, 60, 65, listOf(2_000, 50 * 60_000, 30 * 60_000, 0), listOf(0, 60, 50, 0), listOf(2, 1, 1, 2)),
            ExpectedRoutine("Abend-Freitag", 17, 25, 16, 45, 75, listOf(2_000, 40 * 60_000, 45 * 60_000, 0), listOf(0, 60, 55, 0), listOf(2, 1, 1, 2)),
            ExpectedRoutine("Abend-SaSo", 17, 35, 32 or 64, 55, 70, listOf(2_000, 55 * 60_000, 35 * 60_000, 0), listOf(0, 55, 60, 0), listOf(2, 1, 1, 2)),
            ExpectedRoutine("Nacht-MoDo", 22, 15, 1 or 8, 55, 90, listOf(2_000, 50 * 60_000, 65 * 60_000, 40 * 60_000, 0), listOf(0, 60, 55, 60, 0), listOf(2, 1, 1, 1, 2)),
            ExpectedRoutine("Nacht-DiMi", 22, 30, 2 or 4, 60, 85, listOf(2_000, 40 * 60_000, 75 * 60_000, 0), listOf(0, 60, 55, 0), listOf(2, 1, 1, 2)),
            ExpectedRoutine("Nacht-FrSa", 22, 10, 16 or 32, 60, 95, listOf(2_000, 70 * 60_000, 35 * 60_000, 50 * 60_000, 45 * 60_000, 0), listOf(0, 55, 60, 60, 60, 0), listOf(2, 1, 1, 1, 1, 2)),
            ExpectedRoutine("Nacht-Sonntag", 22, 0, 64, 55, 90, listOf(2_000, 80 * 60_000, 55 * 60_000, 0), listOf(0, 55, 60, 0), listOf(2, 1, 1, 2)),
            ExpectedRoutine("Nacht-Snack-Check", 4, 35, 1 or 2 or 4 or 8, 40, 30, listOf(2_000, 14 * 60_000, 0), listOf(0, 50, 0), listOf(2, 1, 2)),
        )

        expected.forEach { exp ->
            val draft = requireNotNull(byName[exp.name]) { "Missing routine ${exp.name}" }
            assertEquals("${exp.name} enabled", true, draft.routine.enabled)
            assertEquals("${exp.name} hour", exp.hour, draft.routine.hour)
            assertEquals("${exp.name} minute", exp.minute, draft.routine.minute)
            assertEquals("${exp.name} daysOfWeekMask", exp.daysMask, draft.routine.daysOfWeekMask)
            assertEquals("${exp.name} intervalMinutes", 0, draft.routine.intervalMinutes)
            assertEquals("${exp.name} jitterMinutes", exp.jitterMinutes, draft.routine.jitterMinutes)
            assertEquals("${exp.name} executionChancePercent", exp.chancePercent, draft.routine.executionChancePercent)
            assertEquals("${exp.name} step delays", exp.stepDelaysMs, draft.steps.map { it.delayAfterMs })
            assertEquals("${exp.name} step delay jitter", exp.stepJitterPct, draft.steps.map { it.delayJitterPercent })
            assertEquals("${exp.name} step repeats", exp.stepRepeats, draft.steps.map { it.repeatCount })
        }
    }

    @Test
    fun formatMinuteOfDayWrapsMidnight() {
        assertEquals("23:45", RoutinePlanSimulator.formatMinuteOfDay(-15))
        assertEquals("00:10", RoutinePlanSimulator.formatMinuteOfDay(1450))
        assertEquals("09:05", RoutinePlanSimulator.formatMinuteOfDay(9 * 60 + 5))
    }
}
