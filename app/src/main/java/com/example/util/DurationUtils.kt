package com.example.util

import java.util.Locale
import kotlin.math.roundToLong
import kotlin.random.Random

/**
 * Hilfsfunktionen für kurze und mehrstündige IR-Routine-Pausen,
 * Zufalls-Streuung (Jitter) und Zeitraffer-Anzeigen.
 */
object DurationUtils {

    const val MAX_STEP_DELAY_MS: Long = 12L * 3_600_000L // 12 Stunden

    fun formatDuration(ms: Long): String {
        val clamped = ms.coerceAtLeast(0L)
        if (clamped == 0L) return "Keine"
        if (clamped < 1_000L) return "${clamped}ms"
        if (clamped < 60_000L) {
            val sec = clamped / 1000.0
            return if (clamped % 1000L == 0L) "${clamped / 1000L} s"
            else String.format(Locale.GERMANY, "%.1f s", sec)
        }
        val totalMinutes = (clamped / 60_000L)
        val hours = totalMinutes / 60L
        val minutes = totalMinutes % 60L
        val seconds = (clamped % 60_000L) / 1000L
        return when {
            hours > 0L && minutes > 0L -> "${hours}h ${minutes}m"
            hours > 0L -> "$hours Std."
            seconds > 0L && totalMinutes < 5L -> "${minutes}m ${seconds}s"
            else -> "${totalMinutes}m"
        }
    }

    fun formatCompact(ms: Long, jitterPercent: Int = 0): String {
        val base = formatDuration(ms)
        return if (ms > 0L && jitterPercent > 0) "$base ±$jitterPercent%" else base
    }

    fun formatClockOffset(ms: Long): String {
        val totalSeconds = (ms.coerceAtLeast(0L) / 1000L)
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return String.format(Locale.GERMANY, "+%02d:%02d:%02d", hours, minutes, seconds)
    }

    fun applyStepJitter(delayMs: Long, jitterPercent: Int, random: Random = Random): Long {
        val base = delayMs.coerceIn(0L, MAX_STEP_DELAY_MS)
        val pct = jitterPercent.coerceIn(0, 60)
        if (base == 0L || pct == 0) return base
        val delta = (base * (pct / 100.0)).roundToLong()
        if (delta <= 0L) return base
        return (base + random.nextLong(-delta, delta + 1L)).coerceIn(0L, MAX_STEP_DELAY_MS)
    }

    fun totalEstimatedMs(steps: List<Pair<Int, Int>>): Long {
        if (steps.size <= 1) return 0L
        return steps.dropLast(1).sumOf { (delayMs, _) -> delayMs.toLong().coerceAtLeast(0L) }
    }
}
