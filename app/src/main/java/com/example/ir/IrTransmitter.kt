package com.example.ir

import android.content.Context
import android.hardware.ConsumerIrManager
import android.os.Build
import com.example.data.IrSignalEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

data class IrHardwareInfo(
    val hasIrEmitter: Boolean,
    val frequencyRangesLabel: String,
    val deviceLabel: String,
    val isLegacySamsungHint: Boolean,
)

data class IrTransmitResult(
    val success: Boolean,
    val simulated: Boolean,
    val message: String,
)

/**
 * Thread-sicherer Wrapper um Android ConsumerIrManager.
 * Optimiert für ältere Geräte (Galaxy S4/S5/S5 mini/S6/S7, Xiaomi Mi 10T Lite).
 */
class IrTransmitter(context: Context) {

    private val manager: ConsumerIrManager? =
        context.getSystemService(Context.CONSUMER_IR_SERVICE) as? ConsumerIrManager

    private val txMutex = Mutex()
    private val toggleState = ConcurrentHashMap<String, Int>()

    fun getHardwareInfo(): IrHardwareInfo {
        val hasEmitter = try {
            manager?.hasIrEmitter() == true
        } catch (_: Exception) {
            false
        }

        val rangesLabel = if (hasEmitter) {
            try {
                val ranges = manager?.carrierFrequencies.orEmpty()
                if (ranges.isEmpty()) {
                    "Standard (30–56 kHz)"
                } else {
                    ranges.joinToString(", ") { "${it.minFrequency / 1000}–${it.maxFrequency / 1000} kHz" }
                }
            } catch (_: Exception) {
                "Standard"
            }
        } else {
            "Kein IR-Blaster"
        }

        val manufacturer = Build.MANUFACTURER.orEmpty()
        val model = Build.MODEL.orEmpty()
        val deviceLabel = "$manufacturer $model".trim().ifEmpty { "Android-Gerät" }
        val isLegacySamsung = manufacturer.equals("samsung", ignoreCase = true) &&
            Build.VERSION.SDK_INT <= Build.VERSION_CODES.O

        return IrHardwareInfo(
            hasIrEmitter = hasEmitter,
            frequencyRangesLabel = rangesLabel,
            deviceLabel = deviceLabel,
            isLegacySamsungHint = isLegacySamsung,
        )
    }

    suspend fun transmit(
        signal: IrSignalEntity,
        repeatCount: Int = 1,
        legacyMode: Boolean = false,
    ): IrTransmitResult = withContext(Dispatchers.IO) {
        val toggleBit = if (!signal.type.equals("raw", ignoreCase = true) &&
            IrProtocolEncoder.isToggleProtocol(signal.protocol)
        ) {
            // Pro Fernbedienung + Protokoll das Toggle-Bit bei jedem neuen Tastendruck wechseln
            val key = "${signal.remoteId}:${signal.protocol?.trim()?.lowercase()}"
            val next = ((toggleState[key] ?: 0) xor 1)
            toggleState[key] = next
            next
        } else {
            0
        }

        val encodedResult = IrProtocolEncoder.encode(
            signal = signal,
            legacyMode = legacyMode,
            toggleBit = toggleBit,
        )
        val encoded = encodedResult.getOrElse { err ->
            return@withContext IrTransmitResult(
                success = false,
                simulated = false,
                message = err.message ?: "Signal konnte nicht kodiert werden.",
            )
        }
        transmitEncoded(
            pattern = encoded,
            label = signal.displayName,
            repeatCount = repeatCount.coerceIn(1, 10),
        )
    }

    suspend fun transmitRaw(
        frequencyHz: Int,
        data: IntArray,
        legacyMode: Boolean = false,
    ): IrTransmitResult = withContext(Dispatchers.IO) {
        val cleaned = if (legacyMode && data.size % 2 == 1) {
            (data.map { it.coerceIn(1, 200_000) } + 2000).toIntArray()
        } else {
            data.map { it.coerceIn(1, 200_000) }.toIntArray()
        }
        if (cleaned.isEmpty()) {
            return@withContext IrTransmitResult(
                success = false,
                simulated = false,
                message = "RAW-Pulsfolge ist leer.",
            )
        }
        transmitEncoded(
            pattern = EncodedIrPattern(frequencyHz.coerceIn(20000, 60000), cleaned),
            label = "RAW ${frequencyHz / 1000} kHz",
            repeatCount = 1,
        )
    }

    private suspend fun transmitEncoded(
        pattern: EncodedIrPattern,
        label: String,
        repeatCount: Int,
    ): IrTransmitResult = txMutex.withLock {
        val irManager = manager
        val hasEmitter = try {
            irManager?.hasIrEmitter() == true
        } catch (_: Exception) {
            false
        }

        if (!hasEmitter || irManager == null) {
            // Testmodus für Geräte ohne IR-Hardware (z. B. Emulator)
            delay(40L)
            return@withLock IrTransmitResult(
                success = true,
                simulated = true,
                message = "Testmodus: \"$label\" (${pattern.frequencyHz / 1000} kHz, ${pattern.patternMicros.size} Pulse, ${repeatCount}×)",
            )
        }

        val resolvedFreq = snapFrequency(irManager, pattern.frequencyHz)

        return@withLock try {
            for (i in 0 until repeatCount) {
                irManager.transmit(resolvedFreq, pattern.patternMicros)
                if (i < repeatCount - 1) {
                    delay(65L)
                }
            }
            IrTransmitResult(
                success = true,
                simulated = false,
                message = "Gesendet: \"$label\" (${resolvedFreq / 1000} kHz, ${repeatCount}×)",
            )
        } catch (e: Exception) {
            IrTransmitResult(
                success = false,
                simulated = false,
                message = "IR-Fehler: ${e.message ?: "Unbekannt"}",
            )
        }
    }

    /**
     * Passt die gewünschte Trägerfrequenz an den nächstgelegenen vom IR-Treiber unterstützten Bereich an.
     */
    private fun snapFrequency(manager: ConsumerIrManager, desired: Int): Int {
        val ranges = try {
            manager.carrierFrequencies
        } catch (_: Exception) {
            null
        }
        if (ranges.isNullOrEmpty()) return desired

        var closest = desired
        var bestDist = Int.MAX_VALUE
        for (range in ranges) {
            if (desired in range.minFrequency..range.maxFrequency) {
                return desired
            }
            val distMin = abs(desired - range.minFrequency)
            val distMax = abs(desired - range.maxFrequency)
            if (distMin < bestDist) {
                bestDist = distMin
                closest = range.minFrequency
            }
            if (distMax < bestDist) {
                bestDist = distMax
                closest = range.maxFrequency
            }
        }
        return closest
    }
}
