package com.example.data

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.SecureRandom

data class BridgeSettings(
    val serverPort: Int = 8080,
    val apiToken: String = "",
    val requireAuth: Boolean = true,
    val autoStartServer: Boolean = true,
    val legacySamsungMode: Boolean = false,
    val defaultRepeat: Int = 1,
    val keepWakeLock: Boolean = true,
    val showOriginalNames: Boolean = true,
    val darkTheme: Boolean = true,
    val lowPowerMode: Boolean = false,
    val haBaseUrl: String = "",
    val serverRunningDesired: Boolean = false,
    // Home Assistant MQTT Auto-Discovery
    val haMqttEnabled: Boolean = false,
    val haMqttHost: String = "",
    val haMqttPort: Int = 1883,
    val haMqttUser: String = "",
    val haMqttPassword: String = "",
    val haDiscoveryPrefix: String = "homeassistant",
    val haDeviceId: String = "",
    val haDeviceName: String = "",
    // Selbstheilung & gemerktes WLAN
    val autoHealNetwork: Boolean = true,
    val useRootForNetworkHeal: Boolean = true,
    val lastGoodWifiSsid: String = "",
    val lastGoodWifiNetId: Int = -1,
    val lastGoodBrokerIp: String = "",
)

/**
 * Schlanke SharedPreferences-Verwaltung (extrem schnell und speicherschonend auf alten Geräten).
 */
class AppSettings(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(load())
    val state: StateFlow<BridgeSettings> = _state.asStateFlow()

    val current: BridgeSettings
        get() = _state.value

    init {
        var changed = false
        val editor = prefs.edit()
        if (prefs.getString(KEY_API_TOKEN, null).isNullOrBlank()) {
            editor.putString(KEY_API_TOKEN, generateHex(12))
            changed = true
        }
        if (prefs.getString(KEY_HA_DEVICE_ID, null).isNullOrBlank()) {
            editor.putString(KEY_HA_DEVICE_ID, "ir_${generateHex(3)}")
            changed = true
        }
        if (prefs.getString(KEY_HA_DEVICE_NAME, null).isNullOrBlank()) {
            val model = Build.MODEL.orEmpty().ifBlank { "Android" }
            editor.putString(KEY_HA_DEVICE_NAME, "IR-Bridge ($model)")
            changed = true
        }
        if (!prefs.contains(KEY_LOW_POWER_MODE)) {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val model = Build.MODEL.orEmpty().uppercase()
            val isLegacyDevice = (am?.isLowRamDevice == true) ||
                Build.VERSION.SDK_INT <= Build.VERSION_CODES.O ||
                listOf("SM-G800", "SM-G900", "GT-I9505", "SM-G920", "SM-G930", "S5 MINI").any { model.contains(it) }
            editor.putBoolean(KEY_LOW_POWER_MODE, isLegacyDevice)
            changed = true
        }
        if (changed) {
            editor.apply()
            _state.value = load()
        }
    }

    private fun load(): BridgeSettings {
        return BridgeSettings(
            serverPort = prefs.getInt(KEY_PORT, 8080).coerceIn(1024, 65535),
            apiToken = prefs.getString(KEY_API_TOKEN, "").orEmpty(),
            requireAuth = prefs.getBoolean(KEY_REQUIRE_AUTH, true),
            autoStartServer = prefs.getBoolean(KEY_AUTO_START, true),
            legacySamsungMode = prefs.getBoolean(KEY_LEGACY_MODE, false),
            defaultRepeat = prefs.getInt(KEY_DEFAULT_REPEAT, 1).coerceIn(1, 5),
            keepWakeLock = prefs.getBoolean(KEY_WAKE_LOCK, true),
            showOriginalNames = prefs.getBoolean(KEY_SHOW_ORIGINAL, true),
            darkTheme = prefs.getBoolean(KEY_DARK_THEME, true),
            lowPowerMode = prefs.getBoolean(KEY_LOW_POWER_MODE, false),
            haBaseUrl = prefs.getString(KEY_HA_URL, "").orEmpty(),
            serverRunningDesired = prefs.getBoolean(KEY_SERVER_DESIRED, false),
            haMqttEnabled = prefs.getBoolean(KEY_HA_MQTT_ENABLED, false),
            haMqttHost = prefs.getString(KEY_HA_MQTT_HOST, "").orEmpty(),
            haMqttPort = prefs.getInt(KEY_HA_MQTT_PORT, 1883).coerceIn(1, 65535),
            haMqttUser = prefs.getString(KEY_HA_MQTT_USER, "").orEmpty(),
            haMqttPassword = prefs.getString(KEY_HA_MQTT_PASS, "").orEmpty(),
            haDiscoveryPrefix = prefs.getString(KEY_HA_PREFIX, "homeassistant").orEmpty(),
            haDeviceId = prefs.getString(KEY_HA_DEVICE_ID, "ir_bridge").orEmpty(),
            haDeviceName = prefs.getString(KEY_HA_DEVICE_NAME, "IR-Bridge").orEmpty(),
            autoHealNetwork = prefs.getBoolean(KEY_AUTO_HEAL_NETWORK, true),
            useRootForNetworkHeal = prefs.getBoolean(KEY_USE_ROOT_HEAL, true),
            lastGoodWifiSsid = prefs.getString(KEY_LAST_GOOD_SSID, "").orEmpty(),
            lastGoodWifiNetId = prefs.getInt(KEY_LAST_GOOD_NET_ID, -1),
            lastGoodBrokerIp = prefs.getString(KEY_LAST_GOOD_BROKER_IP, "").orEmpty(),
        )
    }

    fun update(transform: (BridgeSettings) -> BridgeSettings) {
        val next = transform(_state.value)
        val cleanPort = next.serverPort.coerceIn(1024, 65535)
        val cleanMqttPort = next.haMqttPort.coerceIn(1, 65535)
        val cleanRepeat = next.defaultRepeat.coerceIn(1, 5)
        prefs.edit()
            .putInt(KEY_PORT, cleanPort)
            .putString(KEY_API_TOKEN, next.apiToken.trim())
            .putBoolean(KEY_REQUIRE_AUTH, next.requireAuth)
            .putBoolean(KEY_AUTO_START, next.autoStartServer)
            .putBoolean(KEY_LEGACY_MODE, next.legacySamsungMode)
            .putInt(KEY_DEFAULT_REPEAT, cleanRepeat)
            .putBoolean(KEY_WAKE_LOCK, next.keepWakeLock)
            .putBoolean(KEY_SHOW_ORIGINAL, next.showOriginalNames)
            .putBoolean(KEY_DARK_THEME, next.darkTheme)
            .putBoolean(KEY_LOW_POWER_MODE, next.lowPowerMode)
            .putString(KEY_HA_URL, next.haBaseUrl.trim())
            .putBoolean(KEY_SERVER_DESIRED, next.serverRunningDesired)
            .putBoolean(KEY_HA_MQTT_ENABLED, next.haMqttEnabled)
            .putString(KEY_HA_MQTT_HOST, next.haMqttHost.trim())
            .putInt(KEY_HA_MQTT_PORT, cleanMqttPort)
            .putString(KEY_HA_MQTT_USER, next.haMqttUser.trim())
            .putString(KEY_HA_MQTT_PASS, next.haMqttPassword)
            .putString(KEY_HA_PREFIX, next.haDiscoveryPrefix.trim('/').ifBlank { "homeassistant" })
            .putString(KEY_HA_DEVICE_ID, next.haDeviceId.trim().ifBlank { "ir_bridge" })
            .putString(KEY_HA_DEVICE_NAME, next.haDeviceName.trim().ifBlank { "IR-Bridge" })
            .putBoolean(KEY_AUTO_HEAL_NETWORK, next.autoHealNetwork)
            .putBoolean(KEY_USE_ROOT_HEAL, next.useRootForNetworkHeal)
            .putString(KEY_LAST_GOOD_SSID, next.lastGoodWifiSsid.trim())
            .putInt(KEY_LAST_GOOD_NET_ID, next.lastGoodWifiNetId)
            .putString(KEY_LAST_GOOD_BROKER_IP, next.lastGoodBrokerIp.trim())
            .apply()
        _state.value = next.copy(
            serverPort = cleanPort,
            haMqttPort = cleanMqttPort,
            defaultRepeat = cleanRepeat,
        )
    }

    fun regenerateToken(): String {
        val token = generateHex(12)
        update { it.copy(apiToken = token) }
        return token
    }

    fun isSeedDone(): Boolean = prefs.getBoolean(KEY_SEED_DONE, false)

    fun markSeedDone() {
        prefs.edit().putBoolean(KEY_SEED_DONE, true).apply()
    }

    fun isXmasPlanSeeded(): Boolean = prefs.getBoolean(KEY_XMAS_PLAN_SEEDED, false)

    fun markXmasPlanSeeded() {
        prefs.edit().putBoolean(KEY_XMAS_PLAN_SEEDED, true).apply()
    }

    fun clearRememberedWifi() {
        update { it.copy(lastGoodWifiSsid = "", lastGoodWifiNetId = -1, lastGoodBrokerIp = "") }
    }

    private fun generateHex(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val PREFS_NAME = "ir_bridge_settings"
        private const val KEY_PORT = "server_port"
        private const val KEY_API_TOKEN = "api_token"
        private const val KEY_REQUIRE_AUTH = "require_auth"
        private const val KEY_AUTO_START = "auto_start"
        private const val KEY_LEGACY_MODE = "legacy_mode"
        private const val KEY_DEFAULT_REPEAT = "default_repeat"
        private const val KEY_WAKE_LOCK = "wake_lock"
        private const val KEY_SHOW_ORIGINAL = "show_original"
        private const val KEY_DARK_THEME = "dark_theme"
        private const val KEY_LOW_POWER_MODE = "low_power_mode"
        private const val KEY_HA_URL = "ha_url"
        private const val KEY_SERVER_DESIRED = "server_desired"
        private const val KEY_SEED_DONE = "seed_done"
        private const val KEY_XMAS_PLAN_SEEDED = "xmas_plan_seeded"
        private const val KEY_HA_MQTT_ENABLED = "ha_mqtt_enabled"
        private const val KEY_HA_MQTT_HOST = "ha_mqtt_host"
        private const val KEY_HA_MQTT_PORT = "ha_mqtt_port"
        private const val KEY_HA_MQTT_USER = "ha_mqtt_user"
        private const val KEY_HA_MQTT_PASS = "ha_mqtt_pass"
        private const val KEY_HA_PREFIX = "ha_mqtt_prefix"
        private const val KEY_HA_DEVICE_ID = "ha_device_id"
        private const val KEY_HA_DEVICE_NAME = "ha_device_name"
        private const val KEY_AUTO_HEAL_NETWORK = "auto_heal_network"
        private const val KEY_USE_ROOT_HEAL = "use_root_heal"
        private const val KEY_LAST_GOOD_SSID = "last_good_ssid"
        private const val KEY_LAST_GOOD_NET_ID = "last_good_net_id"
        private const val KEY_LAST_GOOD_BROKER_IP = "last_good_broker_ip"
    }
}
