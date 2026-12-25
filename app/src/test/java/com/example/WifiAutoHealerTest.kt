package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppSettings
import com.example.util.SavedWifiNetwork
import com.example.util.WifiAutoHealer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WifiAutoHealerTest {

    @Test
    fun ipv4ParsingAndSubnetComparison() {
        assertNull(WifiAutoHealer.ipv4ToInt("999.1.1.1"))
        assertNull(WifiAutoHealer.ipv4ToInt("homeassistant.local"))

        assertTrue(WifiAutoHealer.isSameSubnet("192.168.178.42", "192.168.178.10", 24))
        assertFalse(WifiAutoHealer.isSameSubnet("192.168.179.42", "192.168.178.10", 24))
        assertTrue(WifiAutoHealer.isSameSubnet("192.168.179.42", "192.168.178.10", 16))
        assertFalse(WifiAutoHealer.isSameSubnet("10.2.0.2", "192.168.178.10", 24))

        assertTrue(WifiAutoHealer.isSameSubnet("192.168.1.100", "192.168.1.120", 25))
        assertFalse(WifiAutoHealer.isSameSubnet("192.168.1.100", "192.168.1.200", 25))

        assertEquals("192.168.178.0/24", WifiAutoHealer.subnetLabel("192.168.178.42", 24))
        assertEquals("unbekannt", WifiAutoHealer.subnetLabel("", 24))
    }

    @Test
    fun parsesWpaCliAndWifiConfigStoreXml() {
        val wpaOutput = """
            network id / ssid / bssid / flags
            0	Gast-WLAN	any	[CURRENT]
            1	Heimnetz	any	
            2	Keller-AP	any	[DISABLED]
            3		any	[DISABLED]
        """.trimIndent()
        val parsed = WifiAutoHealer.parseWpaCliNetworks(wpaOutput)
        assertEquals(3, parsed.size)
        assertEquals("Gast-WLAN", parsed[0].ssid)
        assertTrue(parsed[0].isCurrent)
        assertEquals(1, parsed[1].networkId)
        assertEquals("Heimnetz", parsed[1].ssid)
        assertTrue(parsed[2].isDisabled)

        val xml = """
            <WifiConfigStoreData>
              <NetworkList>
                <Network><WifiConfiguration><string name="SSID">&quot;Home&amp;IoT&quot;</string></WifiConfiguration></Network>
                <Network><WifiConfiguration><string name="SSID">"Guest"</string></WifiConfiguration></Network>
                <Network><WifiConfiguration><string name="SSID">"Guest"</string></WifiConfiguration></Network>
              </NetworkList>
            </WifiConfigStoreData>
        """.trimIndent()
        val xmlParsed = WifiAutoHealer.parseWifiConfigStoreXml(xml)
        assertEquals(listOf("Home&IoT", "Guest"), xmlParsed.map { it.ssid })
        assertTrue(xmlParsed.all { it.networkId == -1 })
    }

    @Test
    fun parsesWpaCliStatusAndCmdWifiOutputs() {
        val wpaStatus = """
            bssid=aa:bb:cc:dd:ee:ff
            freq=5180
            ssid=Heimnetz-5G
            wpa_state=COMPLETED
        """.trimIndent()
        assertEquals("Heimnetz-5G", WifiAutoHealer.parseWpaCliStatusSsid(wpaStatus))
        assertEquals("", WifiAutoHealer.parseWpaCliStatusSsid("wpa_state=DISCONNECTED"))

        val cmdStatus = """
            Wifi is enabled
            Wifi is connected to "Mein WLAN"
            WifiInfo: SSID: "Mein WLAN", BSSID: aa:bb:cc:dd:ee:ff
        """.trimIndent()
        assertEquals("Mein WLAN", WifiAutoHealer.parseCmdWifiStatusSsid(cmdStatus))

        val cmdList = """
            Network Id      SSID                         Security type
            0               Heimnetz 5G                  wpa2-psk
            3               Gast-WLAN                    open
            7               IoT_Netz                     wpa3-sae
        """.trimIndent()
        val networks = WifiAutoHealer.parseCmdWifiListNetworks(cmdList)
        assertEquals(3, networks.size)
        assertEquals(0, networks[0].networkId)
        assertEquals("Heimnetz 5G", networks[0].ssid)
        assertEquals(3, networks[1].networkId)
        assertEquals("Gast-WLAN", networks[1].ssid)
        assertEquals(7, networks[2].networkId)
        assertEquals("IoT_Netz", networks[2].ssid)
    }

    @Test
    fun ordersRememberedNetworkFirstAndSkipsCurrentWrongSubnet() {
        val saved = listOf(
            SavedWifiNetwork(networkId = 0, ssid = "Gast-WLAN", isCurrent = true),
            SavedWifiNetwork(networkId = 1, ssid = "Nachbar-Repeater"),
            SavedWifiNetwork(networkId = 2, ssid = "Heimnetz-5G"),
        )
        val ordered = WifiAutoHealer.orderCandidates(
            saved = saved,
            currentSsid = "Gast-WLAN",
            preferredSsid = "Heimnetz-5G",
            preferredNetId = 2,
            includeCurrentAtEnd = false,
        )
        assertEquals(listOf("Heimnetz-5G", "Nachbar-Repeater"), ordered.map { it.ssid })

        val orderedWithCur = WifiAutoHealer.orderCandidates(
            saved = saved,
            currentSsid = "Gast-WLAN",
            preferredSsid = "Heimnetz-5G",
            preferredNetId = -1,
            includeCurrentAtEnd = true,
        )
        assertEquals(listOf("Heimnetz-5G", "Nachbar-Repeater", "Gast-WLAN"), orderedWithCur.map { it.ssid })

        val injectedWhenEmpty = WifiAutoHealer.orderCandidates(
            saved = emptyList(),
            currentSsid = "Heimnetz-5G",
            preferredSsid = "heimnetz-5g",
            preferredNetId = 5,
            includeCurrentAtEnd = false,
            alwaysIncludePreferred = true,
        )
        assertEquals(1, injectedWhenEmpty.size)
        assertEquals("heimnetz-5g", injectedWhenEmpty[0].ssid)
        assertEquals(5, injectedWhenEmpty[0].networkId)

        val dedupPrefersValidId = WifiAutoHealer.orderCandidates(
            saved = listOf(
                SavedWifiNetwork(networkId = -1, ssid = "Heimnetz-5G", fromRoot = true),
                SavedWifiNetwork(networkId = 4, ssid = "heimnetz-5g", isCurrent = true, fromRoot = true),
            ),
            currentSsid = "Heimnetz-5G",
            preferredSsid = "Heimnetz-5G",
            preferredNetId = -1,
            alwaysIncludePreferred = true,
        )
        assertEquals(1, dedupPrefersValidId.size)
        assertEquals(4, dedupPrefersValidId[0].networkId)
    }

    @Test
    fun shellSingleQuoteAndSsidCleanupAreSafe() {
        assertEquals("'it'\"'\"'s wifi'", WifiAutoHealer.shellSingleQuote("it's wifi"))
        assertEquals("", WifiAutoHealer.cleanSsid("<unknown ssid>"))
        assertEquals("Mein WLAN", WifiAutoHealer.cleanSsid("\"Mein WLAN\""))
    }

    @Test
    fun persistsAndClearsRememberedWifiInAppSettings() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val settings = AppSettings(ctx)
        settings.update {
            it.copy(
                autoHealNetwork = true,
                useRootForNetworkHeal = true,
                lastGoodWifiSsid = "Heimnetz",
                lastGoodWifiNetId = 4,
                lastGoodBrokerIp = "192.168.178.10",
            )
        }
        assertEquals("Heimnetz", settings.current.lastGoodWifiSsid)
        assertEquals(4, settings.current.lastGoodWifiNetId)
        assertEquals("192.168.178.10", settings.current.lastGoodBrokerIp)

        settings.clearRememberedWifi()
        assertEquals("", settings.current.lastGoodWifiSsid)
        assertEquals(-1, settings.current.lastGoodWifiNetId)
        assertEquals("", settings.current.lastGoodBrokerIp)
    }
}
