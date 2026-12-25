package com.example

import com.example.data.IrSignalEntity
import com.example.ir.FlipperIrParser
import com.example.ir.IrProtocolEncoder
import com.example.routine.RoutineScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FlipperIrParserTest {

    @Test
    fun parsesSampleRemote6Completely() {
        val result = FlipperIrParser.parse(FlipperIrParser.SAMPLE_REMOTE6_CONTENT)
        assertEquals(7, result.signals.size)
        assertEquals(0, result.skippedCount)

        val names = result.signals.map { it.name }
        assertEquals(listOf("An", "Aus", "Fade", "Hell", "Dunkel", "Blau", "Grun"), names)

        val hell = result.signals.first { it.name == "Hell" }
        assertEquals("raw", hell.type)
        assertEquals(38000, hell.frequency)
        assertEquals(17, FlipperIrParser.parseRawInts(hell.rawData.orEmpty()).size)
    }

    @Test
    fun encodesNecExtSignalAccurately() {
        val an = IrSignalEntity(
            remoteId = 1,
            displayName = "An",
            originalName = "An",
            type = "parsed",
            protocol = "NECext",
            address = "00 EF 00 00",
            command = "03 FC 00 00",
        )
        val encoded = IrProtocolEncoder.encode(an, legacyMode = false).getOrThrow()
        assertEquals(38000, encoded.frequencyHz)
        // Leader (2) + 32 bits * 2 (64) + Stop mark & gap (2) = 68
        assertEquals(68, encoded.patternMicros.size)
        assertEquals(9000, encoded.patternMicros[0])
        assertEquals(4500, encoded.patternMicros[1])
        assertTrue(encoded.patternMicros.all { it > 0 })
    }

    @Test
    fun encodesRawSignalWithLegacyEvenLength() {
        val hell = IrSignalEntity(
            remoteId = 1,
            displayName = "Hell",
            originalName = "Hell",
            type = "raw",
            frequency = 38000,
            rawData = "214 1524 214 505 320 1029 142 8998 110 2170 298 13555 218 77797 352 2615 691",
        )
        val normal = IrProtocolEncoder.encode(hell, legacyMode = false).getOrThrow()
        assertEquals(17, normal.patternMicros.size)

        val legacy = IrProtocolEncoder.encode(hell, legacyMode = true).getOrThrow()
        assertEquals(18, legacy.patternMicros.size)
    }

    @Test
    fun formatsRoutineDaySummaries() {
        assertEquals("Täglich", RoutineScheduler.formatDaysSummary(127, 0))
        assertEquals("Mo–Fr", RoutineScheduler.formatDaysSummary(31, 0))
        assertEquals("Sa–So", RoutineScheduler.formatDaysSummary(96, 0))
        assertEquals("Alle 30 Min.", RoutineScheduler.formatDaysSummary(127, 30))
        assertEquals("Alle 2 Std.", RoutineScheduler.formatDaysSummary(127, 120))
    }
}
