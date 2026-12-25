package com.example

import com.example.util.CpuStatSample
import com.example.util.DeviceDiagnostics
import com.example.util.ThermalReading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DeviceDiagnosticsTest {

    @Test
    fun normalizeTempCelsiusHandlesMillidegreesTenthsAndDegrees() {
        assertEquals(42.5f, DeviceDiagnostics.normalizeTempCelsius(42500.0)!!, 0.01f)
        assertEquals(36.2f, DeviceDiagnostics.normalizeTempCelsius(362.0)!!, 0.01f)
        assertEquals(41.0f, DeviceDiagnostics.normalizeTempCelsius(41.0)!!, 0.01f)
        assertNull(DeviceDiagnostics.normalizeTempCelsius(999999.0))
        assertNull(DeviceDiagnostics.normalizeTempCelsius(-50.0))
    }

    @Test
    fun parseLoadAverageExtractsThreeValues() {
        assertEquals("1.23 / 0.85 / 0.42", DeviceDiagnostics.parseLoadAverage("1.23 0.85 0.42 2/314 1984"))
        assertNull(DeviceDiagnostics.parseLoadAverage("invalid"))
        assertNull(DeviceDiagnostics.parseLoadAverage("1.0 2.0"))
    }

    @Test
    fun parseProcStatAndComputeCpuUsage() {
        val s1 = DeviceDiagnostics.parseProcStatLine("cpu  100 0 50 300 50 0 0 0 0 0")
        val s2 = DeviceDiagnostics.parseProcStatLine("cpu  160 0 70 320 50 0 0 0 0 0")
        assertNotNull(s1)
        assertNotNull(s2)
        // delta total = 100, delta idle = 20 -> 80% busy
        assertEquals(80.0f, DeviceDiagnostics.computeCpuUsagePercent(s1, s2)!!, 0.05f)
        assertNull(DeviceDiagnostics.computeCpuUsagePercent(s1, s1))
        assertNull(DeviceDiagnostics.computeCpuUsagePercent(null, s2))
        assertNull(DeviceDiagnostics.parseProcStatLine("cpu0 10 20 30"))
    }

    @Test
    fun pickPrimaryCpuTempPrefersCpuZoneOverBattery() {
        val readings = listOf(
            ThermalReading("battery", 31.0f),
            ThermalReading("tsens_tz_sensor0", 48.5f),
            ThermalReading("exynos-cpu", 52.0f),
        )
        assertEquals(48.5f, DeviceDiagnostics.pickPrimaryCpuTemp(readings)!!, 0.01f)

        val onlyBatt = listOf(ThermalReading("battery", 30.0f))
        assertEquals(30.0f, DeviceDiagnostics.pickPrimaryCpuTemp(onlyBatt)!!, 0.01f)
        assertNull(DeviceDiagnostics.pickPrimaryCpuTemp(emptyList()))
    }

    @Test
    fun formatDurationAndBytes() {
        assertEquals("45 Sek.", DeviceDiagnostics.formatDuration(45_000L))
        assertEquals("2 Min. 5 Sek.", DeviceDiagnostics.formatDuration(125_000L))
        assertEquals("1 Std. 30 Min.", DeviceDiagnostics.formatDuration(5_400_000L))
        assertEquals("2 T 3 Std. 4 Min.", DeviceDiagnostics.formatDuration(((2 * 86400L) + (3 * 3600L) + (4 * 60L)) * 1000L))
        assertEquals("512 B", DeviceDiagnostics.formatBytes(512L))
        assertEquals("10 KB", DeviceDiagnostics.formatBytes(10 * 1024L))
        assertEquals("128 MB", DeviceDiagnostics.formatBytes(128 * 1_048_576L))
        assertEquals("1,50 GB", DeviceDiagnostics.formatBytes((1.5 * 1_073_741_824L).toLong()))
    }

    @Test
    fun cpuUsageHandlesOverflowOrZeroSafely() {
        val a = CpuStatSample(total = 500, idle = 400)
        val b = CpuStatSample(total = 600, idle = 500)
        assertEquals(0.0f, DeviceDiagnostics.computeCpuUsagePercent(a, b)!!, 0.01f)
        assertNull(DeviceDiagnostics.computeCpuUsagePercent(b, a))
    }
}
