package com.example.util

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.PowerManager
import android.provider.Settings
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.Socket

object NetworkUtils {

    private val VPN_PREFIXES = listOf("tun", "wg", "tap", "ppp", "ipsec", "utun", "rmnet")

    /**
     * Ermittelt die echte lokale WLAN-/LAN-IPv4-Adresse (ignoriert VPN-Tunnel wie 10.2.0.2!).
     */
    fun getLocalIpv4Address(): String? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            var preferredIp: String? = null
            var fallbackIp: String? = null
            for (iface in interfaces) {
                if (!iface.isUp || iface.isLoopback) continue
                val name = iface.name.lowercase()
                if (VPN_PREFIXES.any { name.startsWith(it) }) continue
                val isLan = name.startsWith("wlan") || name.startsWith("eth") || name.startsWith("ap") || name.startsWith("en")
                for (addr in iface.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (isLan) {
                            preferredIp = ip
                            break
                        }
                        if (fallbackIp == null) fallbackIp = ip
                    }
                }
                if (preferredIp != null) return preferredIp
            }
            fallbackIp
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Liefert das aktive WLAN- oder Ethernet-Network-Objekt, damit lokale Sockets
     * an einem aktiven VPN (z. B. 10.2.0.2) vorbei direkt über das Heimnetz gehen.
     */
    fun findLocalLanNetwork(context: Context): Network? {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
            @Suppress("DEPRECATION")
            val networks = cm.allNetworks
            var wifi: Network? = null
            var ethernet: Network? = null
            for (net in networks) {
                val caps = cm.getNetworkCapabilities(net) ?: continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                    wifi = net
                } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                    ethernet = net
                }
            }
            wifi ?: ethernet
        } catch (_: Exception) {
            null
        }
    }

    fun isVpnActive(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            @Suppress("DEPRECATION")
            cm.allNetworks.any { net ->
                cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            }
        } catch (_: Exception) {
            false
        }
    }

    fun isPrivateOrLocalHost(host: String): Boolean {
        val h = host.trim().lowercase()
        return h.startsWith("192.168.") ||
            h.startsWith("10.") ||
            h.startsWith("172.") ||
            h.endsWith(".local") ||
            !h.contains(".")
    }

    /**
     * Erstellt ein Socket, das für lokale Ziele bevorzugt direkt über WLAN/LAN gebunden wird
     * (verhindert "failed to connect from 10.2.0.2" bei aktivem VPN/Emulator-Tunnel).
     */
    fun createSocketForHost(context: Context?, host: String): Socket {
        val socket = Socket()
        if (context != null && isPrivateOrLocalHost(host)) {
            val lanNet = findLocalLanNetwork(context)
            if (lanNet != null) {
                try {
                    lanNet.bindSocket(socket)
                } catch (_: Exception) {
                    // Fallback: ungebundenes Socket nutzen
                }
            }
        }
        return socket
    }

    /**
     * Bereinigt Benutzereingaben wie "http://192.168.178.10:8123/" -> "192.168.178.10".
     */
    fun normalizeHost(rawInput: String): String {
        var s = rawInput.trim()
        s = s.removePrefix("mqtt://")
            .removePrefix("mqtts://")
            .removePrefix("tcp://")
            .removePrefix("http://")
            .removePrefix("https://")
        val slashIdx = s.indexOf('/')
        if (slashIdx >= 0) s = s.substring(0, slashIdx)
        val colonIdx = s.lastIndexOf(':')
        if (colonIdx > 0 && !s.contains(']')) {
            val after = s.substring(colonIdx + 1)
            if (after.all { it.isDigit() }) {
                s = s.substring(0, colonIdx)
            }
        }
        return s.trim()
    }

    fun getBatteryPercent(context: Context): Int {
        return try {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                ?: return -1
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (level < 0 || scale <= 0) -1 else (level * 100 / scale)
        } catch (_: Exception) {
            -1
        }
    }

    fun isCharging(context: Context): Boolean {
        return try {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                ?: return false
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        } catch (_: Exception) {
            false
        }
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.M) {
            // Android 5.x (z. B. Galaxy S5 mini Lollipop) kennt noch keinen Doze-Modus.
            return true
        }
        return try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
            pm.isIgnoringBatteryOptimizations(context.packageName)
        } catch (_: Exception) {
            false
        }
    }

    fun buildBatteryExemptionIntent(context: Context): Intent {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.M) {
            return buildAppDetailsIntent(context)
        }
        return Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:${context.packageName}"),
        )
    }

    fun buildBatterySettingsFallbackIntent(context: Context? = null): Intent {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.M) {
            return if (context != null) buildAppDetailsIntent(context)
            else Intent(Settings.ACTION_APPLICATION_SETTINGS)
        }
        return Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
    }

    fun buildAppDetailsIntent(context: Context): Intent {
        return Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}"),
        )
    }
}
