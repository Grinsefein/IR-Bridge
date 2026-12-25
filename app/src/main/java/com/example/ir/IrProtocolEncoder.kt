package com.example.ir

import com.example.data.IrSignalEntity

/**
 * Kodierte Pulsfolge für Android ConsumerIrManager (Trägerfrequenz in Hz, Pattern in µs).
 */
data class EncodedIrPattern(
    val frequencyHz: Int,
    val patternMicros: IntArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EncodedIrPattern) return false
        return frequencyHz == other.frequencyHz && patternMicros.contentEquals(other.patternMicros)
    }

    override fun hashCode(): Int {
        var result = frequencyHz
        result = 31 * result + patternMicros.contentHashCode()
        return result
    }
}

/**
 * Wandelt Flipper-Zero-Protokolle (parsed & raw) exakt in µs-Impulsfolgen für ConsumerIrManager um.
 * Unterstützt: NEC, NECext, NEC42, NEC42ext, Samsung32, RC5, RC5X, RC6, SIRC/15/20, Kaseikyo, raw.
 */
object IrProtocolEncoder {

    fun encode(signal: IrSignalEntity, legacyMode: Boolean = false): Result<EncodedIrPattern> {
        return try {
            if (signal.type.equals("raw", ignoreCase = true)) {
                val freq = (signal.frequency ?: 38000).coerceIn(20000, 60000)
                val data = FlipperIrParser.parseRawInts(signal.rawData.orEmpty())
                if (data.isEmpty()) {
                    return Result.failure(IllegalArgumentException("RAW-Daten sind leer oder ungültig."))
                }
                val sanitized = sanitizePattern(data, legacyMode)
                Result.success(EncodedIrPattern(freq, sanitized))
            } else {
                val protocol = signal.protocol?.trim().orEmpty()
                val addressBytes = parseHexBytes(signal.address.orEmpty())
                val commandBytes = parseHexBytes(signal.command.orEmpty())
                val pattern = when (protocol.lowercase()) {
                    "nec", "necext" -> encodeNec(addressBytes, commandBytes, legacyMode)
                    "nec42", "nec42ext" -> encodeNec42(addressBytes, commandBytes, legacyMode)
                    "samsung32" -> encodeSamsung32(addressBytes, commandBytes, legacyMode)
                    "sirc" -> encodeSirc(addressBytes, commandBytes, totalBits = 12, legacyMode = legacyMode)
                    "sirc15" -> encodeSirc(addressBytes, commandBytes, totalBits = 15, legacyMode = legacyMode)
                    "sirc20" -> encodeSirc(addressBytes, commandBytes, totalBits = 20, legacyMode = legacyMode)
                    "rc5" -> encodeRc5(addressBytes, commandBytes, isRc5X = false, legacyMode = legacyMode)
                    "rc5x" -> encodeRc5(addressBytes, commandBytes, isRc5X = true, legacyMode = legacyMode)
                    "rc6" -> encodeRc6(addressBytes, commandBytes, legacyMode)
                    "kaseikyo" -> encodeKaseikyo(addressBytes, commandBytes, legacyMode)
                    else -> return Result.failure(
                        UnsupportedOperationException("Protokoll \"$protocol\" wird aktuell nicht unterstützt.")
                    )
                }
                Result.success(pattern)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Parst Flipper-Bytefolgen wie "00 EF 00 00" in Int-Bytes.
     */
    fun parseHexBytes(hex: String): IntArray {
        val tokens = hex.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        return tokens.map { it.toInt(16) and 0xFF }.toIntArray()
    }

    private fun byteAt(bytes: IntArray, index: Int): Int =
        if (index in bytes.indices) bytes[index] and 0xFF else 0

    /**
     * Flipper Zero NEC / NECext:
     * 38 kHz, Leader 9000/4500, 16-bit Adresse (byte0, byte1 LSB-first),
     * 16-bit Kommando (byte0, byte1 LSB-first), Stop-Mark 560 µs.
     */
    private fun encodeNec(address: IntArray, command: IntArray, legacyMode: Boolean): EncodedIrPattern {
        val pulses = ArrayList<Int>(72)
        pulses.add(9000)
        pulses.add(4500)

        val payload = intArrayOf(
            byteAt(address, 0),
            byteAt(address, 1),
            byteAt(command, 0),
            byteAt(command, 1),
        )
        for (b in payload) {
            for (bit in 0 until 8) {
                val isOne = ((b shr bit) and 1) == 1
                pulses.add(560)
                pulses.add(if (isOne) 1690 else 560)
            }
        }
        pulses.add(560)
        pulses.add(40000)
        return EncodedIrPattern(38000, sanitizePattern(pulses.toIntArray(), legacyMode))
    }

    /**
     * NEC42 / NEC42ext: 13-bit Adresse + 13-bit invertiert/ext + 8-bit cmd + 8-bit cmd inv.
     */
    private fun encodeNec42(address: IntArray, command: IntArray, legacyMode: Boolean): EncodedIrPattern {
        val pulses = ArrayList<Int>(90)
        pulses.add(9000)
        pulses.add(4500)

        val addrLow = byteAt(address, 0) or (byteAt(address, 1) shl 8)
        val addrHigh = byteAt(address, 2) or (byteAt(address, 3) shl 8)
        val cmdLow = byteAt(command, 0)
        val cmdHigh = byteAt(command, 1)

        fun appendBits(value: Int, count: Int) {
            for (bit in 0 until count) {
                val isOne = ((value shr bit) and 1) == 1
                pulses.add(560)
                pulses.add(if (isOne) 1690 else 560)
            }
        }
        appendBits(addrLow, 13)
        appendBits(addrHigh, 13)
        appendBits(cmdLow, 8)
        appendBits(cmdHigh, 8)
        pulses.add(560)
        pulses.add(40000)
        return EncodedIrPattern(38000, sanitizePattern(pulses.toIntArray(), legacyMode))
    }

    /**
     * Samsung32: 38 kHz, Leader 4500/4500, A0 A0 C0 ~C0 (LSB-first).
     */
    private fun encodeSamsung32(address: IntArray, command: IntArray, legacyMode: Boolean): EncodedIrPattern {
        val a0 = byteAt(address, 0)
        val a1 = if (address.size > 1 && address[1] != 0) byteAt(address, 1) else a0
        val c0 = byteAt(command, 0)
        val c1 = if (command.size > 1) byteAt(command, 1) else (c0.inv() and 0xFF)

        val pulses = ArrayList<Int>(72)
        pulses.add(4500)
        pulses.add(4500)
        for (b in intArrayOf(a0, a1, c0, c1)) {
            for (bit in 0 until 8) {
                val isOne = ((b shr bit) and 1) == 1
                pulses.add(550)
                pulses.add(if (isOne) 1650 else 550)
            }
        }
        pulses.add(550)
        pulses.add(45000)
        return EncodedIrPattern(38000, sanitizePattern(pulses.toIntArray(), legacyMode))
    }

    /**
     * Sony SIRC (12 / 15 / 20 bit): 40 kHz, 2400/600 leader, 3 Repeats im 45ms Raster.
     */
    private fun encodeSirc(address: IntArray, command: IntArray, totalBits: Int, legacyMode: Boolean): EncodedIrPattern {
        val cmd = byteAt(command, 0) and 0x7F
        val addrBits = totalBits - 7
        val addrVal = byteAt(address, 0) or (byteAt(address, 1) shl 8)
        val pulses = ArrayList<Int>(totalBits * 6 + 12)

        repeat(3) {
            var frameDuration = 2400 + 600
            pulses.add(2400)
            for (bit in 0 until 7) {
                val mark = if (((cmd shr bit) and 1) == 1) 1200 else 600
                pulses.add(600)
                pulses.add(mark)
                frameDuration += 600 + mark
            }
            for (bit in 0 until addrBits) {
                val mark = if (((addrVal shr bit) and 1) == 1) 1200 else 600
                pulses.add(600)
                pulses.add(mark)
                frameDuration += 600 + mark
            }
            val gap = (45000 - frameDuration).coerceAtLeast(10000)
            pulses.add(gap)
        }
        return EncodedIrPattern(40000, sanitizePattern(pulses.toIntArray(), legacyMode))
    }

    /**
     * Philips RC5 / RC5X (36 kHz, Manchester-Kodierung, T = 889 µs).
     */
    private fun encodeRc5(address: IntArray, command: IntArray, isRc5X: Boolean, legacyMode: Boolean): EncodedIrPattern {
        val halfBit = 889
        val addr = byteAt(address, 0) and 0x1F
        val cmd = byteAt(command, 0) and 0x7F

        val bits = ArrayList<Int>(14)
        bits.add(1) // Start bit 1
        bits.add(if (isRc5X && (cmd and 0x40) != 0) 0 else 1) // Field/Start 2
        bits.add(0) // Toggle bit
        for (i in 4 downTo 0) bits.add((addr shr i) and 1)
        for (i in 5 downTo 0) bits.add((cmd shr i) and 1)

        // Manchester: 0 -> mark/space, 1 -> space/mark
        val transitions = ArrayList<Boolean>(bits.size * 2) // true = mark
        for (b in bits) {
            if (b == 1) {
                transitions.add(false)
                transitions.add(true)
            } else {
                transitions.add(true)
                transitions.add(false)
            }
        }
        // Mit erstem Mark starten
        val firstMark = transitions.indexOfFirst { it }
        val active = if (firstMark >= 0) transitions.subList(firstMark, transitions.size) else transitions
        val pulses = runLengthEncode(active, halfBit)
        if (pulses.size % 2 == 1) pulses.add(80000)
        return EncodedIrPattern(36000, sanitizePattern(pulses.toIntArray(), legacyMode))
    }

    /**
     * Philips RC6 Mode 0 (36 kHz, T = 444 µs).
     */
    private fun encodeRc6(address: IntArray, command: IntArray, legacyMode: Boolean): EncodedIrPattern {
        val t = 444
        val addr = byteAt(address, 0)
        val cmd = byteAt(command, 0)
        val transitions = ArrayList<Boolean>(64)

        // Leader: 6T mark, 2T space
        repeat(6) { transitions.add(true) }
        repeat(2) { transitions.add(false) }

        fun addManchester(bit: Int, width: Int = 1) {
            repeat(width) { transitions.add(bit == 1) }
            repeat(width) { transitions.add(bit == 0) }
        }

        addManchester(1) // Start bit
        addManchester(0) // Mode 2
        addManchester(0) // Mode 1
        addManchester(0) // Mode 0
        addManchester(0, width = 2) // Trailer bit (double width)

        for (i in 7 downTo 0) addManchester((addr shr i) and 1)
        for (i in 7 downTo 0) addManchester((cmd shr i) and 1)

        val pulses = runLengthEncode(transitions, t)
        if (pulses.size % 2 == 1) pulses.add(50000)
        return EncodedIrPattern(36000, sanitizePattern(pulses.toIntArray(), legacyMode))
    }

    /**
     * Kaseikyo / Panasonic (37 kHz, 3380/1690 leader, 423 µs unit, 48 bit LSB-first).
     */
    private fun encodeKaseikyo(address: IntArray, command: IntArray, legacyMode: Boolean): EncodedIrPattern {
        val pulses = ArrayList<Int>(100)
        pulses.add(3380)
        pulses.add(1690)

        val bytes = intArrayOf(
            byteAt(address, 0),
            byteAt(address, 1),
            byteAt(command, 0),
            byteAt(command, 1),
            byteAt(command, 2),
            byteAt(command, 3),
        )
        for (b in bytes) {
            for (bit in 0 until 8) {
                val isOne = ((b shr bit) and 1) == 1
                pulses.add(423)
                pulses.add(if (isOne) 1269 else 423)
            }
        }
        pulses.add(423)
        pulses.add(40000)
        return EncodedIrPattern(37000, sanitizePattern(pulses.toIntArray(), legacyMode))
    }

    private fun runLengthEncode(states: List<Boolean>, unitMicros: Int): ArrayList<Int> {
        val result = ArrayList<Int>()
        if (states.isEmpty()) return result
        var currentState = states[0]
        var count = 1
        for (i in 1 until states.size) {
            if (states[i] == currentState) {
                count++
            } else {
                result.add(count * unitMicros)
                currentState = states[i]
                count = 1
            }
        }
        result.add(count * unitMicros)
        return result
    }

    /**
     * Bereinigt Pulsdauern für alte Samsung/Xiaomi IR-Treiber (keine 0-Werte,
     * kein Überlauf, im Legacy-Modus gerade Länge mit kleiner End-Pause).
     */
    private fun sanitizePattern(raw: IntArray, legacyMode: Boolean): IntArray {
        val cleaned = raw.map { it.coerceIn(1, 200_000) }.toMutableList()
        if (cleaned.isEmpty()) return intArrayOf(560, 560)
        if (legacyMode && cleaned.size % 2 == 1) {
            // Manche ältere Samsung-Treiber (S4/S5/S5 mini) bevorzugen gerade Array-Längen
            cleaned.add(2000)
        }
        return cleaned.toIntArray()
    }
}
