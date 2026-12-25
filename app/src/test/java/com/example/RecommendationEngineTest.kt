package com.example

import com.example.data.IrRemoteEntity
import com.example.data.IrSignalEntity
import com.example.routine.DeviceCategory
import com.example.routine.RecommendationEngine
import com.example.routine.SignalRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecommendationEngineTest {

    private fun remote6Signals(): List<IrSignalEntity> = listOf(
        IrSignalEntity(1, 1, "An", "An", "parsed", "NECext", "00 EF 00 00", "03 FC 00 00"),
        IrSignalEntity(2, 1, "Aus", "Aus", "parsed", "NECext", "00 EF 00 00", "02 FD 00 00"),
        IrSignalEntity(3, 1, "Fade", "Fade", "parsed", "NECext", "00 EF 00 00", "13 EC 00 00"),
        IrSignalEntity(
            4, 1, "Hell", "Hell", "raw", frequency = 38000,
            rawData = "214 1524 214 505 320 1029 142 8998 110 2170 298 13555 218 77797 352 2615 691",
        ),
        IrSignalEntity(5, 1, "Dunkel", "Dunkel", "parsed", "NECext", "00 EF 00 00", "01 FE 00 00"),
        IrSignalEntity(6, 1, "Blau", "Blau", "parsed", "NECext", "00 EF 00 00", "11 EE 00 00"),
        IrSignalEntity(7, 1, "Grun", "Grun", "parsed", "NECext", "00 EF 00 00", "09 F6 00 00"),
    )

    @Test
    fun classifiesRemote6AndFlagsShortRawSignal() {
        val remote = IrRemoteEntity(id = 1, name = "Remote6 (LED)", sourceFileName = "Remote6.ir")
        val res = RecommendationEngine.analyzeAndRecommend(listOf(remote), remote6Signals())

        val dev = res.profile.devices.single()
        assertEquals(DeviceCategory.LIGHTING, dev.category)
        assertTrue(dev.hasDiscretePower)
        assertFalse(dev.hasToggleOnly)

        val byName = dev.signals.associateBy { it.signal.displayName }
        assertEquals(SignalRole.POWER_ON, byName["An"]?.role)
        assertEquals(SignalRole.POWER_OFF, byName["Aus"]?.role)
        assertEquals(SignalRole.EFFECT_CALM, byName["Fade"]?.role)
        assertEquals(SignalRole.BRIGHTNESS_UP, byName["Hell"]?.role)
        assertTrue(byName["Hell"]?.needsVerification == true)
        assertEquals(SignalRole.BRIGHTNESS_DOWN, byName["Dunkel"]?.role)
        assertEquals(SignalRole.COLOR_CALM, byName["Blau"]?.role)
        assertEquals(SignalRole.COLOR_CALM, byName["Grun"]?.role)

        // Mind. Abend-Stimmung & Kurzer Nacht-Check müssen generiert werden
        assertTrue(res.suggestions.any { it.blueprintKey == "AMBIENT_LIGHT" })
        assertTrue(res.suggestions.any { it.blueprintKey == "NIGHT_CHECK" })
        // Top-Score sollte hoch sein (diskretes An/Aus + Variationen)
        assertTrue(res.suggestions.first().fitScore >= 80)
    }

    @Test
    fun generatesMultiDeviceFeierabendAndToggleWarning() {
        val light = IrRemoteEntity(id = 1, name = "Remote6 (LED)", sourceFileName = "Remote6.ir")
        val tv = IrRemoteEntity(id = 2, name = "Wohnzimmer TV", sourceFileName = "tv.ir")
        val tvSignals = listOf(
            IrSignalEntity(20, 2, "Power", "Power", "parsed", "Samsung32", "07 00", "02 00"),
            IrSignalEntity(21, 2, "Ch+", "Ch+", "parsed", "Samsung32", "07 00", "12 00"),
            IrSignalEntity(22, 2, "Vol-", "Vol-", "parsed", "Samsung32", "07 00", "0B 00"),
        )
        val res = RecommendationEngine.analyzeAndRecommend(
            listOf(light, tv),
            remote6Signals() + tvSignals,
        )

        assertTrue(res.profile.hasSynergy)
        assertEquals(1, res.profile.tvDevices.size)
        assertEquals(1, res.profile.lightingDevices.size)

        val feierabend = res.suggestions.firstOrNull { it.blueprintKey == "FEIERABEND_MAIN" }
        assertTrue(feierabend != null)
        assertTrue(feierabend!!.warnings.any { it.contains("Toggle", ignoreCase = true) })
        assertTrue(res.suggestions.any { it.blueprintKey == "MULTI_DEVICE_CHAIN" })
    }
}
