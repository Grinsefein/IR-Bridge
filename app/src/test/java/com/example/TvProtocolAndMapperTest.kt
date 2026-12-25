package com.example

import com.example.data.IrRemoteEntity
import com.example.data.IrSignalEntity
import com.example.ir.FlipperIrParser
import com.example.ir.IrProtocolEncoder
import com.example.routine.DeviceCategory
import com.example.routine.RecommendationEngine
import com.example.routine.SignalRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TvProtocolAndMapperTest {

    private fun decodePulseDistanceLsbBytes(
        pattern: IntArray,
        startIndex: Int,
        byteCount: Int,
        oneThresholdMicros: Int,
    ): IntArray {
        val bytes = IntArray(byteCount)
        var idx = startIndex
        for (b in 0 until byteCount) {
            var value = 0
            for (bit in 0 until 8) {
                val space = pattern[idx + 1]
                if (space > oneThresholdMicros) {
                    value = value or (1 shl bit)
                }
                idx += 2
            }
            bytes[b] = value
        }
        return bytes
    }

    @Test
    fun samsung32ComputesAddressCopyAndInvertedCommandFromFlipperFormat() {
        val power = IrSignalEntity(
            remoteId = 1,
            displayName = "Power",
            originalName = "Power",
            type = "parsed",
            protocol = "Samsung32",
            address = "07 00 00 00",
            command = "02 00 00 00",
        )
        val encoded = IrProtocolEncoder.encode(power).getOrThrow()
        assertEquals(38000, encoded.frequencyHz)
        assertEquals(4500, encoded.patternMicros[0])
        assertEquals(4500, encoded.patternMicros[1])
        val bytes = decodePulseDistanceLsbBytes(encoded.patternMicros, startIndex = 2, byteCount = 4, oneThresholdMicros = 1000)
        assertEquals(0x07, bytes[0])
        assertEquals(0x07, bytes[1])
        assertEquals(0x02, bytes[2])
        assertEquals(0xFD, bytes[3])
    }

    @Test
    fun necStandardInvertsAddressAndCommandUnlikeNecExt() {
        val lgPower = IrSignalEntity(
            remoteId = 1,
            displayName = "Power",
            originalName = "Power",
            type = "parsed",
            protocol = "NEC",
            address = "04 00 00 00",
            command = "08 00 00 00",
        )
        val encodedNec = IrProtocolEncoder.encode(lgPower).getOrThrow()
        assertEquals(38000, encodedNec.frequencyHz)
        val necBytes = decodePulseDistanceLsbBytes(encodedNec.patternMicros, startIndex = 2, byteCount = 4, oneThresholdMicros = 1000)
        assertEquals(0x04, necBytes[0])
        assertEquals(0xFB, necBytes[1])
        assertEquals(0x08, necBytes[2])
        assertEquals(0xF7, necBytes[3])

        val necExt = lgPower.copy(protocol = "NECext", address = "00 EF 00 00", command = "03 FC 00 00")
        val encodedExt = IrProtocolEncoder.encode(necExt).getOrThrow()
        val extBytes = decodePulseDistanceLsbBytes(encodedExt.patternMicros, startIndex = 2, byteCount = 4, oneThresholdMicros = 1000)
        assertEquals(0x00, extBytes[0])
        assertEquals(0xEF, extBytes[1])
        assertEquals(0x03, extBytes[2])
        assertEquals(0xFC, extBytes[3])
    }

    @Test
    fun nec42AndNec42ExtEncode42BitsCorrectly() {
        val nec42 = IrSignalEntity(
            remoteId = 1,
            displayName = "Power",
            originalName = "Power",
            type = "parsed",
            protocol = "NEC42",
            address = "34 12 00 00",
            command = "0A 00 00 00",
        )
        val p42 = IrProtocolEncoder.encode(nec42).getOrThrow().patternMicros
        // Leader (2) + 42 bits * 2 (84) + stop & gap (2) = 88
        assertEquals(88, p42.size)
        // Decode 42-bit value
        var bits = 0L
        for (i in 0 until 42) {
            if (p42[2 + i * 2 + 1] > 1000) bits = bits or (1L shl i)
        }
        val addr = (bits and 0x1FFFL).toInt()
        val addrInv = ((bits shr 13) and 0x1FFFL).toInt()
        val cmd = ((bits shr 26) and 0xFFL).toInt()
        val cmdInv = ((bits shr 34) and 0xFFL).toInt()
        assertEquals(0x1234, addr)
        assertEquals(0x1234.inv() and 0x1FFF, addrInv)
        assertEquals(0x0A, cmd)
        assertEquals(0xF5, cmdInv)
    }

    @Test
    fun kaseikyoPanasonicMatchesExact48BitWireFrame() {
        val panasonicPower = IrSignalEntity(
            remoteId = 1,
            displayName = "Power",
            originalName = "Power",
            type = "parsed",
            protocol = "Kaseikyo",
            address = "80 02 20 00",
            command = "D0 03 00 00",
        )
        val encoded = IrProtocolEncoder.encode(panasonicPower).getOrThrow()
        assertEquals(37000, encoded.frequencyHz)
        val bytes = decodePulseDistanceLsbBytes(encoded.patternMicros, startIndex = 2, byteCount = 6, oneThresholdMicros = 800)
        assertEquals(0x02, bytes[0])
        assertEquals(0x20, bytes[1])
        assertEquals(0x80, bytes[2])
        assertEquals(0x00, bytes[3])
        assertEquals(0x3D, bytes[4])
        assertEquals(0xBD, bytes[5])
    }

    @Test
    fun sonySircUsesExact45MsFramePeriod() {
        val sonyPower = IrSignalEntity(
            remoteId = 1,
            displayName = "Power",
            originalName = "Power",
            type = "parsed",
            protocol = "SIRC",
            address = "01 00 00 00",
            command = "15 00 00 00",
        )
        val encoded = IrProtocolEncoder.encode(sonyPower).getOrThrow()
        assertEquals(40000, encoded.frequencyHz)
        // 3 frames * (1 leader + 12*(space+mark) + 1 gap) = 3 * 26 = 78
        assertEquals(78, encoded.patternMicros.size)
        val frameSum = encoded.patternMicros.take(26).sum()
        assertEquals(45000, frameSum)
    }

    @Test
    fun rc5AndRc6FlipToggleBit() {
        val rc5 = IrSignalEntity(1, 1, "Power", "Power", "parsed", "RC5", "00 00 00 00", "0C 00 00 00")
        val rc5t0 = IrProtocolEncoder.encode(rc5, toggleBit = 0).getOrThrow()
        val rc5t1 = IrProtocolEncoder.encode(rc5, toggleBit = 1).getOrThrow()
        assertEquals(36000, rc5t0.frequencyHz)
        assertNotEquals(rc5t0, rc5t1)
        assertTrue(IrProtocolEncoder.isToggleProtocol("RC5"))
        assertTrue(IrProtocolEncoder.isToggleProtocol("RC6"))

        val rc6 = IrSignalEntity(1, 1, "Power", "Power", "parsed", "RC6", "04 00 00 00", "0C 00 00 00")
        val rc6t0 = IrProtocolEncoder.encode(rc6, toggleBit = 0).getOrThrow()
        val rc6t1 = IrProtocolEncoder.encode(rc6, toggleBit = 1).getOrThrow()
        assertEquals(36000, rc6t0.frequencyHz)
        assertNotEquals(rc6t0, rc6t1)
    }

    @Test
    fun parserStripsUtf8BomAndAutoMapsTvRemoteAccurately() {
        val bomContent = "\uFEFFFiletype: IR signals file\nVersion: 1\n#\nname: TV_Power\ntype: parsed\nprotocol: Samsung32\naddress: 07 00 00 00\ncommand: 02 00 00 00\n"
        val parsed = FlipperIrParser.parse(bomContent)
        assertEquals(1, parsed.signals.size)
        assertEquals("TV_Power", parsed.signals.first().name)

        val remote = IrRemoteEntity(id = 10, name = "Living Room Remote", sourceFileName = "living.ir")
        val tvSignals = listOf(
            IrSignalEntity(1, 10, "TV_Power", "TV_Power", "parsed", "Samsung32", "07 00 00 00", "02 00 00 00"),
            IrSignalEntity(2, 10, "KEY_VOLUMEUP", "KEY_VOLUMEUP", "parsed", "Samsung32", "07 00 00 00", "07 00 00 00"),
            IrSignalEntity(3, 10, "VolumeDown", "VolumeDown", "parsed", "Samsung32", "07 00 00 00", "0B 00 00 00"),
            IrSignalEntity(4, 10, "Mute", "Mute", "parsed", "Samsung32", "07 00 00 00", "0F 00 00 00"),
            IrSignalEntity(5, 10, "Ch+", "Ch+", "parsed", "Samsung32", "07 00 00 00", "12 00 00 00"),
            IrSignalEntity(6, 10, "Back", "Back", "parsed", "Samsung32", "07 00 00 00", "58 00 00 00"),
            IrSignalEntity(7, 10, "Favorite", "Favorite", "parsed", "Samsung32", "07 00 00 00", "44 00 00 00"),
            IrSignalEntity(8, 10, "Options", "Options", "parsed", "Samsung32", "07 00 00 00", "1A 00 00 00"),
            IrSignalEntity(9, 10, "Red", "Red", "parsed", "Samsung32", "07 00 00 00", "6C 00 00 00"),
            IrSignalEntity(10, 10, "Green", "Green", "parsed", "Samsung32", "07 00 00 00", "14 00 00 00"),
            IrSignalEntity(11, 10, "Blue", "Blue", "parsed", "Samsung32", "07 00 00 00", "16 00 00 00"),
            IrSignalEntity(12, 10, "Yellow", "Yellow", "parsed", "Samsung32", "07 00 00 00", "15 00 00 00"),
            IrSignalEntity(13, 10, "Infrared", "Infrared", "parsed", "Samsung32", "07 00 00 00", "99 00 00 00"),
            IrSignalEntity(14, 10, "Rotate", "Rotate", "parsed", "Samsung32", "07 00 00 00", "98 00 00 00"),
        )

        val classified = tvSignals.map { RecommendationEngine.classifySignal(it) }
        val byName = classified.associateBy { it.signal.displayName }

        // No substring false positives & accurate prefix/CamelCase mapping
        assertEquals(SignalRole.POWER_TOGGLE, byName["TV_Power"]?.role)
        assertEquals(SignalRole.AUDIO_UP, byName["KEY_VOLUMEUP"]?.role)
        assertEquals(SignalRole.AUDIO_DOWN, byName["VolumeDown"]?.role)
        assertEquals(SignalRole.AUDIO_MUTE, byName["Mute"]?.role)
        assertEquals(SignalRole.MEDIA_NAV_SAFE, byName["Ch+"]?.role)
        assertEquals(SignalRole.MEDIA_NAV_SAFE, byName["Back"]?.role)
        assertEquals(SignalRole.MEDIA_NAV_SAFE, byName["Favorite"]?.role)
        assertEquals(SignalRole.MEDIA_NAV_SAFE, byName["Options"]?.role)
        assertEquals(SignalRole.UNKNOWN, byName["Infrared"]?.role)
        assertEquals(SignalRole.UNKNOWN, byName["Rotate"]?.role)

        // Device category must be TV_MEDIA despite teletext Red/Green/Blue/Yellow buttons!
        val category = RecommendationEngine.categorizeDevice(remote.name, classified)
        assertEquals(DeviceCategory.TV_MEDIA, category)

        // Smart signal resolution matches semantic/alias button names without manual renaming
        assertNotNull(RecommendationEngine.findBestMatchingSignal("Power", tvSignals))
        assertEquals(1L, RecommendationEngine.findBestMatchingSignal("Power", tvSignals)?.id)
        assertEquals(2L, RecommendationEngine.findBestMatchingSignal("Vol+", tvSignals)?.id)
        assertEquals(3L, RecommendationEngine.findBestMatchingSignal("Vol-", tvSignals)?.id)
        assertEquals(4L, RecommendationEngine.findBestMatchingSignal("Stumm", tvSignals)?.id)
    }

    @Test
    fun pioneerAndRcaEncodeCleanly() {
        val pioneer = IrSignalEntity(1, 1, "Power", "Power", "parsed", "Pioneer", "A5 00 00 00", "1C 00 00 00")
        val pEnc = IrProtocolEncoder.encode(pioneer).getOrThrow()
        assertEquals(40000, pEnc.frequencyHz)
        val pBytes = decodePulseDistanceLsbBytes(pEnc.patternMicros, startIndex = 2, byteCount = 4, oneThresholdMicros = 1000)
        assertEquals(0xA5, pBytes[0])
        assertEquals(0x5A, pBytes[1])
        assertEquals(0x1C, pBytes[2])
        assertEquals(0xE3, pBytes[3])

        val rca = IrSignalEntity(1, 1, "Power", "Power", "parsed", "RCA", "0F 00 00 00", "2A 00 00 00")
        val rEnc = IrProtocolEncoder.encode(rca).getOrThrow()
        assertEquals(56000, rEnc.frequencyHz)
        assertEquals(52, rEnc.patternMicros.size) // 2 + 24*2 + 2
    }
}
