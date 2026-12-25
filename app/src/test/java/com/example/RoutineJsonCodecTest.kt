package com.example

import com.example.data.IrRemoteEntity
import com.example.data.IrSignalEntity
import com.example.data.RoutineEntity
import com.example.data.RoutineStepDisplay
import com.example.data.RoutineStepEntity
import com.example.data.RoutineWithSteps
import com.example.routine.RoutineJsonCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RoutineJsonCodecTest {

    private val remotes = listOf(
        IrRemoteEntity(id = 1, name = "Wohnzimmer LED", sourceFileName = "led.ir"),
    )
    private val signals = listOf(
        IrSignalEntity(10, 1, "Einschalten", "An", "parsed", "NECext", "00 EF 00 00", "03 FC 00 00"),
        IrSignalEntity(11, 1, "Blau", "Blau", "parsed", "NECext", "00 EF 00 00", "11 EE 00 00"),
        IrSignalEntity(12, 1, "Aus", "Aus", "parsed", "NECext", "00 EF 00 00", "02 FD 00 00"),
    )

    @Test
    fun parsesMultiHourRoutineWithFriendlyDaysAndOriginalNames() {
        val json = """
            {
              "routines": [
                {
                  "name": "Langer Abend",
                  "enabled": true,
                  "hour": 19,
                  "minute": 45,
                  "days": ["Mo", "Mi", "Fr"],
                  "jitter_minutes": 20,
                  "execution_chance": 80,
                  "steps": [
                    {"remote": "wohnzimmer_led", "button": "An", "delay_minutes": 45, "delay_jitter_percent": 30},
                    {"signal_id": 11, "delay_hours": 1.5, "delay_jitter_percent": 25},
                    {"remote": "Wohnzimmer LED", "button": "Aus", "delay_ms": 0}
                  ]
                }
              ]
            }
        """.trimIndent()

        val result = RoutineJsonCodec.parse(json, remotes, signals)
        assertTrue(result.errors.isEmpty())
        assertTrue(result.warnings.isEmpty())
        assertEquals(1, result.drafts.size)

        val draft = result.drafts.single()
        assertEquals("Langer Abend", draft.routine.name)
        assertEquals(1 or 4 or 16, draft.routine.daysOfWeekMask)
        assertEquals(20, draft.routine.jitterMinutes)
        assertEquals(80, draft.routine.executionChancePercent)
        assertEquals(3, draft.steps.size)
        assertEquals(10L, draft.steps[0].signalId)
        assertEquals(45 * 60_000, draft.steps[0].delayAfterMs)
        assertEquals(30, draft.steps[0].delayJitterPercent)
        assertEquals(11L, draft.steps[1].signalId)
        assertEquals(90 * 60_000, draft.steps[1].delayAfterMs)
        assertEquals(12L, draft.steps[2].signalId)
    }

    @Test
    fun reportsMissingSignalWarningWithoutDroppingValidSteps() {
        val json = """
            {
              "name": "Teilweise gueltig",
              "days": "weekdays",
              "steps": [
                {"remote": "Wohnzimmer LED", "button": "GibtEsNicht"},
                {"remote": "Wohnzimmer LED", "button": "Einschalten", "delay_seconds": 5}
              ]
            }
        """.trimIndent()

        val result = RoutineJsonCodec.parse(json, remotes, signals)
        assertEquals(1, result.drafts.size)
        assertEquals(31, result.drafts.single().routine.daysOfWeekMask)
        assertEquals(1, result.drafts.single().steps.size)
        assertEquals(5_000, result.drafts.single().steps.single().delayAfterMs)
        assertEquals(1, result.warnings.size)
    }

    @Test
    fun exportAndFormatDocsContainAllCommandsAndRoundTrip() {
        val existing = RoutineWithSteps(
            routine = RoutineEntity(id = 1, name = "Backup Test", hour = 20, minute = 15, daysOfWeekMask = 127),
            steps = listOf(
                RoutineStepDisplay(RoutineStepEntity(1, 1, 10, 60 * 60_000, 20, 1, 0), "Einschalten", "Wohnzimmer LED"),
                RoutineStepDisplay(RoutineStepEntity(2, 1, 12, 0, 0, 1, 1), "Aus", "Wohnzimmer LED"),
            ),
        )
        val exported = RoutineJsonCodec.exportRoutinesJson(listOf(existing), remotes, signals)
        val reparsed = RoutineJsonCodec.parse(exported, remotes, signals)
        assertEquals(1, reparsed.drafts.size)
        assertEquals(60 * 60_000, reparsed.drafts.single().steps[0].delayAfterMs)
        assertEquals(20, reparsed.drafts.single().steps[0].delayJitterPercent)

        val docs = RoutineJsonCodec.buildFormatAndInventoryText(remotes, signals)
        assertTrue(docs.contains("Wohnzimmer LED"))
        assertTrue(docs.contains("Einschalten"))
        assertTrue(docs.contains("signal_id=10"))
        assertTrue(docs.contains("delay_hours"))
    }
}
