package com.example.util

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.Process
import android.os.StatFs
import android.os.SystemClock
import com.example.ir.IrHardwareInfo
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

data class CpuStatSample(
    val total: Long,
    val idle: Long,
)

data class ThermalReading(
    val label: String,
    val tempCelsius: Float,
)

data class DeviceTelemetry(
    val capturedAtMs: Long,
    // System
    val manufacturer: String,
    val model: String,
    val deviceCode: String,
    val board: String,
    val hardware: String,
    val androidRelease: String,
    val sdkInt: Int,
    val securityPatch: String?,
    val uptimeMs: Long,
    val displaySummary: String,
    // Akku
    val batteryPercent: Int,
    val batteryStatus: String,
    val batteryPlugged: String,
    val batteryTempC: Float?,
    val batteryVoltageMv: Int?,
    val batteryHealth: String,
    val batteryTech: String?,
    // CPU & Thermal
    val cpuCores: Int,
    val cpuAbis: String,
    val cpuTempReadings: List<ThermalReading>,
    val primaryCpuTempC: Float?,
    val systemCpuUsagePercent: Float?,
    val appCpuTimeMs: Long,
    val loadAvg: String?,
    val cpuFreqSummary: String?,
    // Speicher
    val ramTotalBytes: Long,
    val ramAvailableBytes: Long,
    val ramUsedPercent: Int,
    val ramLowMemory: Boolean,
    val isLowRamDevice: Boolean,
    val appHeapUsedBytes: Long,
    val appHeapMaxBytes: Long,
    val storageTotalBytes: Long,
    val storageFreeBytes: Long,
    // Netzwerk & IR
    val localIp: String?,
    val vpnActive: Boolean,
    val hasIrEmitter: Boolean,
    val irFrequencies: String,
)

/**
 * Liest echte, ohne Zusatzberechtigungen erreichbare Geräte-, Akku-, Temperatur-,
 * CPU- und Speicherwerte aus (mit sicheren Fallbacks für SELinux-gesperrte Pfade).
 */
object DeviceDiagnostics {

    @Volatile
    private var lastCpuSample: CpuStatSample? = null

    fun collect(context: Context, hardwareInfo: IrHardwareInfo): DeviceTelemetry {
        val batteryIntent = try {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        } catch (_: Exception) {
            null
        }

        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val batteryPercent = if (level >= 0 && scale > 0) (level * 100 / scale) else -1

        val statusRaw = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val batteryStatus = when (statusRaw) {
            BatteryManager.BATTERY_STATUS_CHARGING -> "Lädt"
            BatteryManager.BATTERY_STATUS_DISCHARGING -> "Entlädt"
            BatteryManager.BATTERY_STATUS_FULL -> "Voll"
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "Lädt nicht"
            else -> "Unbekannt"
        }

        val pluggedRaw = batteryIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val batteryPlugged = when (pluggedRaw) {
            BatteryManager.BATTERY_PLUGGED_AC -> "Netzteil"
            BatteryManager.BATTERY_PLUGGED_USB -> "USB"
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "Kabellos"
            0 -> "Akkubetrieb"
            else -> "Extern"
        }

        val tempRaw = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        val batteryTempC = if (tempRaw != Int.MIN_VALUE && tempRaw > -200 && tempRaw < 1250) {
            tempRaw / 10f
        } else {
            null
        }

        val voltageRaw = batteryIntent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1) ?: -1
        val batteryVoltageMv = voltageRaw.takeIf { it > 0 }

        val healthRaw = batteryIntent?.getIntExtra(BatteryManager.EXTRA_HEALTH, -1) ?: -1
        val batteryHealth = when (healthRaw) {
            BatteryManager.BATTERY_HEALTH_GOOD -> "Gut"
            BatteryManager.BATTERY_HEALTH_OVERHEAT -> "Überhitzt"
            BatteryManager.BATTERY_HEALTH_DEAD -> "Defekt"
            BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "Überspannung"
            BatteryManager.BATTERY_HEALTH_COLD -> "Kalt"
            BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE -> "Fehler"
            else -> "Unbekannt"
        }

        val batteryTech = batteryIntent?.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY)?.takeIf { it.isNotBlank() }

        // Thermal Zones (CPU/SoC-Temperaturen)
        val thermals = readThermalZones()
        val primaryCpuTemp = pickPrimaryCpuTemp(thermals)

        // CPU Usage & Load
        val currentSample = readProcStatSample()
        val cpuUsage = computeCpuUsagePercent(lastCpuSample, currentSample)
        if (currentSample != null) {
            lastCpuSample = currentSample
        }

        val loadAvg = readLoadAverage()
        val cpuCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val cpuFreqSummary = readCpuFrequencySummary(cpuCores)

        // RAM & Heap
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        if (am != null) {
            try {
                am.getMemoryInfo(memInfo)
            } catch (_: Exception) {
            }
        }
        val ramTotal = memInfo.totalMem.coerceAtLeast(0L)
        val ramAvail = memInfo.availMem.coerceAtLeast(0L)
        val ramUsedPct = if (ramTotal > 0L) {
            (((ramTotal - ramAvail).coerceAtLeast(0L) * 100.0) / ramTotal).roundToInt().coerceIn(0, 100)
        } else {
            0
        }

        val runtime = Runtime.getRuntime()
        val heapMax = runtime.maxMemory().coerceAtLeast(0L)
        val heapUsed = (runtime.totalMemory() - runtime.freeMemory()).coerceAtLeast(0L)

        // Interner Speicher
        val (storageTotal, storageFree) = readStorageBytes(context)

        // Display
        val dm = context.resources.displayMetrics
        val displaySummary = "${dm.widthPixels}×${dm.heightPixels} px · ${dm.densityDpi} dpi"

        val securityPatch = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Build.VERSION.SECURITY_PATCH.takeIf { it.isNotBlank() }
        } else {
            null
        }

        val abis = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            Build.SUPPORTED_ABIS.joinToString(", ")
        } else {
            @Suppress("DEPRECATION")
            Build.CPU_ABI
        }

        return DeviceTelemetry(
            capturedAtMs = System.currentTimeMillis(),
            manufacturer = Build.MANUFACTURER,
            model = Build.MODEL,
            deviceCode = Build.DEVICE,
            board = Build.BOARD,
            hardware = Build.HARDWARE,
            androidRelease = Build.VERSION.RELEASE,
            sdkInt = Build.VERSION.SDK_INT,
            securityPatch = securityPatch,
            uptimeMs = SystemClock.elapsedRealtime(),
            displaySummary = displaySummary,
            batteryPercent = batteryPercent,
            batteryStatus = batteryStatus,
            batteryPlugged = batteryPlugged,
            batteryTempC = batteryTempC,
            batteryVoltageMv = batteryVoltageMv,
            batteryHealth = batteryHealth,
            batteryTech = batteryTech,
            cpuCores = cpuCores,
            cpuAbis = abis,
            cpuTempReadings = thermals,
            primaryCpuTempC = primaryCpuTemp,
            systemCpuUsagePercent = cpuUsage,
            appCpuTimeMs = Process.getElapsedCpuTime(),
            loadAvg = loadAvg,
            cpuFreqSummary = cpuFreqSummary,
            ramTotalBytes = ramTotal,
            ramAvailableBytes = ramAvail,
            ramUsedPercent = ramUsedPct,
            ramLowMemory = memInfo.lowMemory,
            isLowRamDevice = am?.isLowRamDevice == true,
            appHeapUsedBytes = heapUsed,
            appHeapMaxBytes = heapMax,
            storageTotalBytes = storageTotal,
            storageFreeBytes = storageFree,
            localIp = NetworkUtils.getLocalIpv4Address(),
            vpnActive = NetworkUtils.isVpnActive(context),
            hasIrEmitter = hardwareInfo.hasIrEmitter,
            irFrequencies = hardwareInfo.frequencyRangesLabel,
        )
    }

    fun normalizeTempCelsius(raw: Double): Float? {
        if (raw.isNaN() || raw.isInfinite()) return null
        val c = when {
            raw in -20.0..125.0 -> raw
            raw in 126.0..1250.0 -> raw / 10.0
            raw in 1251.0..125000.0 -> raw / 1000.0
            else -> return null
        }
        return if (c in -20.0..125.0) c.toFloat() else null
    }

    fun parseLoadAverage(line: String): String? {
        val parts = line.trim().split(Regex("\\s+"))
        if (parts.size < 3) return null
        val l1 = parts[0].toFloatOrNull() ?: return null
        val l5 = parts[1].toFloatOrNull() ?: return null
        val l15 = parts[2].toFloatOrNull() ?: return null
        return String.format(Locale.US, "%.2f / %.2f / %.2f", l1, l5, l15)
    }

    fun parseProcStatLine(line: String): CpuStatSample? {
        val trimmed = line.trim()
        if (!trimmed.startsWith("cpu ")) return null
        val values = trimmed.split(Regex("\\s+")).drop(1).mapNotNull { it.toLongOrNull() }
        if (values.size < 4) return null
        val total = values.sum()
        val idle = values[3] + (values.getOrNull(4) ?: 0L)
        return CpuStatSample(total = total, idle = idle)
    }

    fun computeCpuUsagePercent(prev: CpuStatSample?, current: CpuStatSample?): Float? {
        if (prev == null || current == null) return null
        val totalDelta = current.total - prev.total
        val idleDelta = current.idle - prev.idle
        if (totalDelta <= 0L) return null
        val busy = (totalDelta - idleDelta).coerceIn(0L, totalDelta)
        return (busy.toFloat() * 100f) / totalDelta.toFloat()
    }

    fun pickPrimaryCpuTemp(readings: List<ThermalReading>): Float? {
        if (readings.isEmpty()) return null
        val preferredKeywords = listOf("cpu", "soc", "ap", "tsens", "core", "exynos", "msm", "big", "little", "die")
        val match = readings.firstOrNull { r ->
            val lower = r.label.lowercase(Locale.ROOT)
            preferredKeywords.any { lower.contains(it) } && !lower.contains("batt")
        }
        return (match ?: readings.firstOrNull { !it.label.lowercase(Locale.ROOT).contains("batt") } ?: readings.first()).tempCelsius
    }

    fun formatDuration(millis: Long): String {
        val totalSec = (millis / 1000L).coerceAtLeast(0L)
        val days = totalSec / 86_400L
        val hours = (totalSec % 86_400L) / 3_600L
        val mins = (totalSec % 3_600L) / 60L
        val secs = totalSec % 60L
        return when {
            days > 0 -> "${days} T ${hours} Std. ${mins} Min."
            hours > 0 -> "${hours} Std. ${mins} Min."
            mins > 0 -> "${mins} Min. ${secs} Sek."
            else -> "${secs} Sek."
        }
    }

    fun formatBytes(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe >= 1_073_741_824L -> String.format(Locale.GERMANY, "%.2f GB", safe / 1_073_741_824.0)
            safe >= 1_048_576L -> String.format(Locale.GERMANY, "%.0f MB", safe / 1_048_576.0)
            safe >= 1_024L -> String.format(Locale.GERMANY, "%.0f KB", safe / 1_024.0)
            else -> "$safe B"
        }
    }

    fun formatTemp(tempC: Float?): String =
        if (tempC != null) String.format(Locale.GERMANY, "%.1f °C", tempC) else "—"

    fun formatDiagnosticsReport(t: DeviceTelemetry): String = buildString {
        appendLine("IR-Bridge ${AppVersion.fullLabel} (SemVer)")
        appendLine("Modell: ${t.manufacturer} ${t.model} (${t.deviceCode})")
        appendLine("Board / Hardware: ${t.board} / ${t.hardware}")
        appendLine("Android: ${t.androidRelease} (API ${t.sdkInt})${t.securityPatch?.let { " · Patch $it" } ?: ""}")
        appendLine("Min-SDK: API ${AppVersion.minSdk} (${AppVersion.minAndroidLabel()})")
        appendLine("Uptime: ${formatDuration(t.uptimeMs)}")
        appendLine("Display: ${t.displaySummary}")
        appendLine("---")
        appendLine("Akku: ${if (t.batteryPercent >= 0) "${t.batteryPercent}%" else "—"} · ${t.batteryStatus} (${t.batteryPlugged})")
        appendLine("Akku-Temperatur: ${formatTemp(t.batteryTempC)}")
        appendLine("Akku-Spannung: ${t.batteryVoltageMv?.let { String.format(Locale.GERMANY, "%.2f V", it / 1000f) } ?: "—"}")
        appendLine("Akku-Zustand: ${t.batteryHealth}${t.batteryTech?.let { " ($it)" } ?: ""}")
        appendLine("---")
        appendLine("CPU: ${t.cpuCores} Kerne (${t.cpuAbis})")
        appendLine("CPU/SoC-Temp: ${t.primaryCpuTempC?.let { formatTemp(it) } ?: "nicht zugänglich (SELinux)"}")
        appendLine("CPU-Takt: ${t.cpuFreqSummary ?: "nicht zugänglich"}")
        appendLine("CPU-Last (System): ${t.systemCpuUsagePercent?.let { String.format(Locale.GERMANY, "%.1f %%", it) } ?: "nicht zugänglich"}")
        appendLine("Load Avg (1/5/15m): ${t.loadAvg ?: "nicht zugänglich"}")
        appendLine("App-CPU-Zeit: ${formatDuration(t.appCpuTimeMs)}")
        appendLine("---")
        val usedRam = (t.ramTotalBytes - t.ramAvailableBytes).coerceAtLeast(0L)
        appendLine("RAM: ${formatBytes(usedRam)} / ${formatBytes(t.ramTotalBytes)} (${t.ramUsedPercent}%)${if (t.isLowRamDevice) " · Low-RAM" else ""}")
        appendLine("App-Heap: ${formatBytes(t.appHeapUsedBytes)} / ${formatBytes(t.appHeapMaxBytes)}")
        appendLine("Speicher frei: ${formatBytes(t.storageFreeBytes)} / ${formatBytes(t.storageTotalBytes)}")
        appendLine("---")
        appendLine("WLAN-IP: ${t.localIp ?: "nicht verbunden"}${if (t.vpnActive) " (VPN aktiv)" else ""}")
        appendLine("IR-Sender: ${if (t.hasIrEmitter) "Vorhanden" else "Nicht erkannt"} (${t.irFrequencies})")
    }.trim()

    private fun readThermalZones(): List<ThermalReading> {
        val result = mutableListOf<ThermalReading>()
        val root = File("/sys/class/thermal")
        val zones = try {
            root.listFiles { f -> f.isDirectory && f.name.startsWith("thermal_zone") }
        } catch (_: Exception) {
            null
        } ?: return emptyList()

        for (zone in zones.sortedBy { it.name }.take(24)) {
            val tempText = readTextSafe(File(zone, "temp")) ?: continue
            val raw = tempText.toDoubleOrNull() ?: continue
            val tempC = normalizeTempCelsius(raw) ?: continue
            val typeLabel = readTextSafe(File(zone, "type"))?.ifBlank { zone.name } ?: zone.name
            result.add(ThermalReading(label = typeLabel, tempCelsius = tempC))
        }
        return result
    }

    private fun readProcStatSample(): CpuStatSample? {
        val firstLine = readFirstLineSafe(File("/proc/stat")) ?: return null
        return parseProcStatLine(firstLine)
    }

    private fun readLoadAverage(): String? {
        val line = readFirstLineSafe(File("/proc/loadavg")) ?: return null
        return parseLoadAverage(line)
    }

    private fun readCpuFrequencySummary(cores: Int): String? {
        val curMhz = mutableListOf<Int>()
        val maxMhz = mutableListOf<Int>()
        for (i in 0 until cores.coerceAtMost(12)) {
            val curKhz = readTextSafe(File("/sys/devices/system/cpu/cpu$i/cpufreq/scaling_cur_freq"))?.toLongOrNull()
            if (curKhz != null && curKhz > 0L) curMhz.add((curKhz / 1000L).toInt())
            val maxKhz = readTextSafe(File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq"))?.toLongOrNull()
            if (maxKhz != null && maxKhz > 0L) maxMhz.add((maxKhz / 1000L).toInt())
        }
        if (curMhz.isEmpty() && maxMhz.isEmpty()) return null
        return when {
            curMhz.isNotEmpty() && maxMhz.isNotEmpty() ->
                "${curMhz.max()} / ${maxMhz.max()} MHz"
            curMhz.isNotEmpty() -> "${curMhz.max()} MHz (aktuell)"
            else -> "max. ${maxMhz.max()} MHz"
        }
    }

    private fun readStorageBytes(context: Context): Pair<Long, Long> {
        return try {
            val path = context.filesDir ?: Environment.getDataDirectory()
            val stat = StatFs(path.path)
            val total = stat.totalBytes.coerceAtLeast(0L)
            val avail = stat.availableBytes.coerceAtLeast(0L)
            total to avail
        } catch (_: Exception) {
            0L to 0L
        }
    }

    private fun readTextSafe(file: File): String? = try {
        if (file.canRead()) file.readText().trim().takeIf { it.isNotEmpty() } else null
    } catch (_: Exception) {
        null
    }

    private fun readFirstLineSafe(file: File): String? = try {
        if (file.canRead()) file.bufferedReader().use { it.readLine()?.trim() }?.takeIf { it.isNotEmpty() } else null
    } catch (_: Exception) {
        null
    }
}
