package com.example

import com.example.data.IrRemoteEntity
import com.example.data.IrSignalEntity
import com.example.routine.RecommendationEngine
import com.example.server.HaMqttBridge
import com.example.util.DurationUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class MultiDeviceAndDurationTest {

    @Test
    fun assignUniqueSlugsHandlesDuplicateNames() {
        val slugs = HaMqttBridge.assignUniqueSlugs(
            listOf(1L to "LED", 2L to "LED", 3L to "Wohnzimmer TV"),
            fallbackPrefix = "remote",
        )
        assertEquals("led", slugs[1L])
        assertEquals("led_2", slugs[2L])
        assertEquals("wohnzimmer_tv", slugs[3L])
    }

    @Test
    fun durationFormattingAndJitterBounds() {
        assertEquals("Keine", DurationUtils.formatDuration(0L))
        assertEquals("2 s", DurationUtils.formatDuration(2_000L))
        assertEquals("45m", DurationUtils.formatDuration(45 * 60_000L))
        assertEquals("1h 30m", DurationUtils.formatDuration(90 * 60_000L))
        assertEquals("2 Std.", DurationUtils.formatDuration(120 * 60_000L))
        assertEquals("+01:05:30", DurationUtils.formatClockOffset(3930_000L))

        val base = 60 * 60_000L // 1 hour
        val rng = Random(42)
        repeat(50) {
            val sample = DurationUtils.applyStepJitter(base, jitterPercent = 30, random = rng)
            assertTrue("Sample $sample below 42m", sample >= 42 * 60_000L)
            assertTrue("Sample $sample above 78m", sample <= 78 * 60_000L)
        }
    }

    @Test
    fun recommendationsIncludeMultiHourPresenceDrift() {
        val remote = IrRemoteEntity(id = 1, name = "LED Streifen", sourceFileName = "led.ir")
        val signals = listOf(
            IrSignalEntity(1, 1, "An", "An", "parsed", "NECext", "00 EF 00 00", "03 FC 00 00"),
            IrSignalEntity(2, 1, "Aus", "Aus", "parsed", "NECext", "00 EF 00 00", "02 FD 00 00"),
            IrSignalEntity(3, 1, "Fade", "Fade", "parsed", "NECext", "00 EF 00 00", "13 EC 00 00"),
            IrSignalEntity(4, 1, "Dunkel", "Dunkel", "parsed", "NECext", "00 EF 00 00", "01 FE 00 00"),
            IrSignalEntity(5, 1, "Blau", "Blau", "parsed", "NECext", "00 EF 00 00", "11 EE 00 00"),
            IrSignalEntity(6, 1, "Grun", "Grun", "parsed", "NECext", "00 EF 00 00", "09 F6 00 00"),
        )
        val res = RecommendationEngine.analyzeAndRecommend(listOf(remote), signals)
        val drift = res.suggestions.firstOrNull { it.blueprintKey == "HOURLY_DRIFT" }
        assertTrue(drift != null)
        val totalMs = drift!!.steps.dropLast(1).sumOf { it.delayAfterMs.toLong() }
        // Multi-hour simulation should span at least 3 hours
        assertTrue("Expected >= 3h, got ${totalMs}ms", totalMs >= 3L * 3_600_000L)
    }
}
