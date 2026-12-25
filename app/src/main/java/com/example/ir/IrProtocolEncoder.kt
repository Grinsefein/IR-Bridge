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
 * Unterstützt: NEC, NECext, NEC42, NEC42ext, Samsung32, RC5, RC5X, RC6, SIRC/15/20, Kaseikyo, Pioneer, RCA, raw.
 */
object IrProtocolEncoder {

    /**
     * Liefert true für Protokolle mit echtem Toggle-Bit (RC5, RC5X, RC6), das bei jedem
     * neuen Tastendruck umgeschaltet werden sollte, damit TVs auf wiederholte Drücke reagieren.
     */
    fun isToggleProtocol(protocol: String?): Boolean {
        return when (protocol?.trim()?.lowercase()) {
            "rc5", "rc5x", "rc6" -> true
            else -> false
        }
    }

    fun encode(
        signal: IrSignalEntity,
        legacyMode: Boolean = false,
        toggleBit: Int = 0,
    ): Result<EncodedIrPattern> {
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
                    "nec" -> encodeNec(addressBytes, commandBytes, extended = false, legacyMode = legacyMode)
                    "necext", "nec_ext" -> encodeNec(addressBytes, commandBytes, extended = true, legacyMode = legacyMode)
                    "nec42" -> encodeNec42(addressBytes, commandBytes, extended = false, legacyMode = legacyMode)
                    "nec42ext", "nec42_ext" -> encodeNec42(addressBytes, commandBytes, extended = true, legacyMode = legacyMode)
                    "samsung32", "samsung" -> encodeSamsung32(addressBytes, commandBytes, legacyMode)
                    "sirc", "sirc12", "sony", "sony12" -> encodeSirc(addressBytes, commandBytes, totalBits = 12, legacyMode = legacyMode)
                    "sirc15", "sony15" -> encodeSirc(addressBytes, commandBytes, totalBits = 15, legacyMode = legacyMode)
                    "sirc20", "sony20" -> encodeSirc(addressBytes, commandBytes, totalBits = 20, legacyMode = legacyMode)
                    "rc5" -> encodeRc5(addressBytes, commandBytes, isRc5X = false, toggleBit = toggleBit, legacyMode = legacyMode)
                    "rc5x" -> encodeRc5(addressBytes, commandBytes, isRc5X = true, toggleBit = toggleBit, legacyMode = legacyMode)
                    "rc6" -> encodeRc6(addressBytes, commandBytes, toggleBit = toggleBit, legacyMode = legacyMode)
                    "kaseikyo", "panasonic" -> encodeKaseikyo(addressBytes, commandBytes, legacyMode)
                    "pioneer" -> encodePioneer(addressBytes, commandBytes, legacyMode)
                    "rca" -> encodeRca(addressBytes, commandBytes, legacyMode)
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
     * Parst Flipper-Bytefolgen wie "00 EF 00 00" (auch mit optionalem 0x-Präfix oder Kommas) in Int-Bytes.
     */
    fun parseHexBytes(hex: String): IntArray {
        val tokens = hex.trim()
            .split(Regex("[\\s,;]+"))
            .filter { it.isNotEmpty() }
        return tokens.map { token ->
            val cleaned = token.removePrefix("0x").removePrefix("0X")
            cleaned.toInt(16) and 0xFF
        }.toIntArray()
    }

    private fun byteAt(bytes: IntArray, index: Int): Int =
        if (index in bytes.indices) bytes[index] and 0xFF else 0

    /**
     * Flipper Zero NEC / NECext:
     * 38 kHz, Leader 9000/4500, 32 Bit LSB-first, Stop-Mark 560 µs.
     *
     * - Standard NEC (`extended = false`): Flipper speichert nur 8-Bit Adresse/Kommando
     *   (z. B. `address: 04 00 00 00`, `command: 08 00 00 00` für LG-TVs).
     *   Auf der Leitung MUSS `a0, ~a0, c0, ~c0` gesendet werden!
     * - NECext (`extended = true`): 16-Bit Adresse + 16-Bit Kommando werden unverändert gesendet.
     */
    private fun encodeNec(
        address: IntArray,
        command: IntArray,
        extended: Boolean,
        legacyMode: Boolean,
    ): EncodedIrPattern {
        val a0 = byteAt(address, 0)
        val c0 = byteAt(command, 0)
        val a1 = if (extended || (address.size > 1 && byteAt(address, 1) != 0)) {
            byteAt(address, 1)
        } else {
            a0.inv() and 0xFF
        }
        val c1 = if (extended || (command.size > 1 && byteAt(command, 1) != 0)) {
            byteAt(command, 1)
        } else {
            c0.inv() and 0xFF
        }

        val pulses = ArrayList<Int>(72)
        pulses.add(9000)
        pulses.add(4500)

        val payload = intArrayOf(a0, a1, c0, c1)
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
     * Flipper Zero NEC42 / NEC42ext:
     * - NEC42 (`extended = false`): 13-bit Adresse + 13-bit ~Adresse + 8-bit Cmd + 8-bit ~Cmd (LSB-first).
     * - NEC42ext (`extended = true`): 26-bit Adresse (little-endian über Bytes 0..3) + 16-bit Cmd (Bytes 0..1).
     */
    private fun encodeNec42(
        address: IntArray,
        command: IntArray,
        extended: Boolean,
        legacyMode: Boolean,
    ): EncodedIrPattern {
        val pulses = ArrayList<Int>(90)
        pulses.add(9000)
        pulses.add(4500)

        fun appendBits(value: Int, count: Int) {
            for (bit in 0 until count) {
                val isOne = ((value shr bit) and 1) == 1
                pulses.add(560)
                pulses.add(if (isOne) 1690 else 560)
            }
        }

        if (extended) {
            val fullAddr = byteAt(address, 0) or
                (byteAt(address, 1) shl 8) or
                (byteAt(address, 2) shl 16) or
                (byteAt(address, 3) shl 24)
            val fullCmd = byteAt(command, 0) or (byteAt(command, 1) shl 8)
            appendBits(fullAddr, 26)
            appendBits(fullCmd, 16)
        } else {
            val addr13 = (byteAt(address, 0) or (byteAt(address, 1) shl 8)) and 0x1FFF
            val addrInv13 = addr13.inv() and 0x1FFF
            val cmd8 = byteAt(command, 0) and 0xFF
            val cmdInv8 = cmd8.inv() and 0xFF
            appendBits(addr13, 13)
            appendBits(addrInv13, 13)
            appendBits(cmd8, 8)
            appendBits(cmdInv8, 8)
        }

        pulses.add(560)
        pulses.add(40000)
        return EncodedIrPattern(38000, sanitizePattern(pulses.toIntArray(), legacyMode))
    }

    /**
     * Samsung32: 38 kHz, Leader 4500/4500, A0 A0 C0 ~C0 (LSB-first).
     * Flipper Zero speichert immer 4 Bytes (z. B. `address: 07 00 00 00`, `command: 02 00 00 00`).
     * Deshalb MUSS bei `byte1 == 0` zwingend `a1 = a0` und `c1 = ~c0` berechnet werden!
     */
    private fun encodeSamsung32(address: IntArray, command: IntArray, legacyMode: Boolean): EncodedIrPattern {
        val a0 = byteAt(address, 0)
        val a1 = if (address.size > 1 && byteAt(address, 1) != 0) byteAt(address, 1) else a0
        val c0 = byteAt(command, 0)
        val c1 = if (command.size > 1 && byteAt(command, 1) != 0) byteAt(command, 1) else (c0.inv() and 0xFF)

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
     * Sony SIRC (12 / 15 / 20 bit): 40 kHz, 2400/600 leader, 3 Repeats im exakten 45ms Raster.
     */
    private fun encodeSirc(address: IntArray, command: IntArray, totalBits: Int, legacyMode: Boolean): EncodedIrPattern {
        val cmd = byteAt(command, 0) and 0x7F
        val addrBits = totalBits - 7
        val addrVal = byteAt(address, 0) or (byteAt(address, 1) shl 8)
        val pulses = ArrayList<Int>(totalBits * 6 + 12)

        repeat(3) {
            var frameDuration = 2400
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
    private fun encodeRc5(
        address: IntArray,
        command: IntArray,
        isRc5X: Boolean,
        toggleBit: Int,
        legacyMode: Boolean,
    ): EncodedIrPattern {
        val halfBit = 889
        val addr = byteAt(address, 0) and 0x1F
        val cmd = byteAt(command, 0) and 0x7F

        val bits = ArrayList<Int>(14)
        bits.add(1) // Start bit 1
        bits.add(if (isRc5X && (cmd and 0x40) != 0) 0 else 1) // Field / Start 2
        bits.add(toggleBit and 1) // Toggle bit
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
        if (pulses.size % 2 == 1) {
            pulses.add(89000)
        } else {
            pulses[pulses.lastIndex] = pulses[pulses.lastIndex] + 89000
        }
        return EncodedIrPattern(36000, sanitizePattern(pulses.toIntArray(), legacyMode))
    }

    /**
     * Philips RC6 Mode 0 (36 kHz, T = 444 µs).
     */
    private fun encodeRc6(
        address: IntArray,
        command: IntArray,
        toggleBit: Int,
        legacyMode: Boolean,
    ): EncodedIrPattern {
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
        addManchester(toggleBit and 1, width = 2) // Trailer/Toggle bit (double width)

        for (i in 7 downTo 0) addManchester((addr shr i) and 1)
        for (i in 7 downTo 0) addManchester((cmd shr i) and 1)

        val pulses = runLengthEncode(transitions, t)
        if (pulses.size % 2 == 1) {
            pulses.add(80000)
        } else {
            pulses[pulses.lastIndex] = pulses[pulses.lastIndex] + 80000
        }
        return EncodedIrPattern(36000, sanitizePattern(pulses.toIntArray(), legacyMode))
    }

    /**
     * Kaseikyo / Panasonic (37 kHz, 3360/1650 leader, 423 µs unit, 48 bit LSB-first).
     *
     * Exakte Flipper-Zero-Feldabbildung (z. B. Panasonic TV Power:
     * `address: 80 02 20 00`, `command: D0 03 00 00`):
     * - address[0] = (genre1 << 4) | genre2
     * - address[1..2] = 16-bit vendor_id (little-endian, Panasonic = 0x02 0x20)
     * - address[3] = id (2 bits)
     * - command[0..1] = 10-bit command (little-endian)
     * - Wire-Frame (48 bit LSB-first):
     *   [vendorL, vendorH, vendorParity | (genre1 << 4), genre2 | ((cmd & 0x0F) << 4),
     *    ((cmd >> 4) & 0x3F) | ((id & 0x03) << 6), byte2 ^ byte3 ^ byte4]
     */
    private fun encodeKaseikyo(address: IntArray, command: IntArray, legacyMode: Boolean): EncodedIrPattern {
        val genreByte = byteAt(address, 0)
        val genre1 = (genreByte shr 4) and 0x0F
        val genre2 = genreByte and 0x0F
        val vendorLow = byteAt(address, 1)
        val vendorHigh = byteAt(address, 2)
        val id = byteAt(address, 3) and 0x03
        val cmd10 = byteAt(command, 0) or ((byteAt(command, 1) and 0x03) shl 8)

        val vendorParity = (
            vendorLow xor
                (vendorLow shr 4) xor
                vendorHigh xor
                (vendorHigh shr 4)
            ) and 0x0F

        val wire2 = vendorParity or (genre1 shl 4)
        val wire3 = genre2 or ((cmd10 and 0x0F) shl 4)
        val wire4 = ((cmd10 shr 4) and 0x3F) or (id shl 6)
        val wire5 = wire2 xor wire3 xor wire4

        val bytes = intArrayOf(vendorLow, vendorHigh, wire2, wire3, wire4, wire5)

        val pulses = ArrayList<Int>(100)
        pulses.add(3360)
        pulses.add(1650)
        for (b in bytes) {
            for (bit in 0 until 8) {
                val isOne = ((b shr bit) and 1) == 1
                pulses.add(423)
                pulses.add(if (isOne) 1269 else 423)
            }
        }
        pulses.add(423)
        pulses.add(74000)
        return EncodedIrPattern(37000, sanitizePattern(pulses.toIntArray(), legacyMode))
    }

    /**
     * Pioneer (40 kHz, Leader 8500/4250, 530 µs unit, 32 Bit LSB-first: a0 ~a0 c0 ~c0).
     */
    private fun encodePioneer(address: IntArray, command: IntArray, legacyMode: Boolean): EncodedIrPattern {
        val a0 = byteAt(address, 0)
        val a1 = if (address.size > 1 && byteAt(address, 1) != 0) byteAt(address, 1) else (a0.inv() and 0xFF)
        val c0 = byteAt(command, 0)
        val c1 = if (command.size > 1 && byteAt(command, 1) != 0) byteAt(command, 1) else (c0.inv() and 0xFF)

        val pulses = ArrayList<Int>(72)
        pulses.add(8500)
        pulses.add(4250)
        for (b in intArrayOf(a0, a1, c0, c1)) {
            for (bit in 0 until 8) {
                val isOne = ((b shr bit) and 1) == 1
                pulses.add(530)
                pulses.add(if (isOne) 1590 else 530)
            }
        }
        pulses.add(530)
        pulses.add(26000)
        return EncodedIrPattern(40000, sanitizePattern(pulses.toIntArray(), legacyMode))
    }

    /**
     * RCA (56 kHz, Leader 4000/4000, 500 µs mark, 1000/2000 space, 24 Bit MSB-first).
     */
    private fun encodeRca(address: IntArray, command: IntArray, legacyMode: Boolean): EncodedIrPattern {
        val addr4 = byteAt(address, 0) and 0x0F
        val cmd8 = byteAt(command, 0) and 0xFF
        val frame = (addr4 shl 20) or
            (cmd8 shl 12) or
            ((addr4.inv() and 0x0F) shl 8) or
            (cmd8.inv() and 0xFF)

        val pulses = ArrayList<Int>(54)
        pulses.add(4000)
        pulses.add(4000)
        for (bit in 23 downTo 0) {
            val isOne = ((frame shr bit) and 1) == 1
            pulses.add(500)
            pulses.add(if (isOne) 2000 else 1000)
        }
        pulses.add(500)
        pulses.add(8000)
        return EncodedIrPattern(56000, sanitizePattern(pulses.toIntArray(), legacyMode))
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
