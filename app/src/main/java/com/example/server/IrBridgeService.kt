package com.example.server

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.example.IrBridgeApp
import com.example.MainActivity
import com.example.R
import com.example.util.NetworkUtils
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class BridgeServerState(
    val running: Boolean = false,
    val port: Int = 8080,
    val localIp: String? = null,
    val error: String? = null,
)

class IrBridgeService : Service() {

    private var server: IrHttpServer? = null
    private var mqttBridge: HaMqttBridge? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as IrBridgeApp
        when (intent?.action) {
            ACTION_STOP -> {
                app.settings.update { it.copy(serverRunningDesired = false) }
                stopServer()
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_RESTART_MQTT -> {
                if (mqttBridge == null) {
                    mqttBridge = HaMqttBridge(this, app.repository)
                }
                if (app.settings.current.haMqttEnabled) {
                    mqttBridge?.start()
                } else {
                    mqttBridge?.stop()
                }
            }

            ACTION_SYNC_MQTT -> {
                mqttBridge?.republishNow()
            }

            else -> {
                val port = app.settings.current.serverPort
                val ip = NetworkUtils.getLocalIpv4Address()
                val addressText = if (ip != null) "http://$ip:$port" else "Port $port (kein WLAN)"
                startForegroundCompat(buildNotification(addressText))

                if (app.settings.current.keepWakeLock) {
                    acquireWakeLock()
                } else {
                    releaseWakeLock()
                }

                if (server?.isRunning != true) {
                    val newServer = IrHttpServer(
                        context = this,
                        repository = app.repository,
                    ) { running, activePort, error ->
                        _state.value = BridgeServerState(
                            running = running,
                            port = activePort,
                            localIp = NetworkUtils.getLocalIpv4Address(),
                            error = error,
                        )
                    }
                    server = newServer
                    newServer.start(port)
                }
                if (mqttBridge == null) {
                    mqttBridge = HaMqttBridge(this, app.repository)
                }
                if (app.settings.current.haMqttEnabled) {
                    mqttBridge?.start()
                }
                app.settings.update { it.copy(serverRunningDesired = true) }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        stopServer()
        super.onDestroy()
    }

    private fun stopServer() {
        server?.stop()
        server = null
        mqttBridge?.stop()
        mqttBridge = null
        releaseWakeLock()
        _state.value = _state.value.copy(running = false)
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "IRBridge::ServerLock").apply {
            setReferenceCounted(false)
            acquire(24 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
        wakeLock = null
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_bridge),
                NotificationManager.IMPORTANCE_LOW,
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(addressText: String): Notification {
        val piFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val openIntent = Intent(this, MainActivity::class.java)
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            piFlags,
        )
        val stopIntent = Intent(this, IrBridgeService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            piFlags,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.bridge_running_title))
            .setContentText(getString(R.string.bridge_running_text, addressText))
            .setOngoing(true)
            .setContentIntent(openPending)
            .addAction(0, "Stoppen", stopPending)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "ir_bridge_server"
        const val NOTIFICATION_ID = 4201
        const val ACTION_START = "com.example.action.START_BRIDGE"
        const val ACTION_STOP = "com.example.action.STOP_BRIDGE"
        const val ACTION_RESTART_MQTT = "com.example.action.RESTART_MQTT"
        const val ACTION_SYNC_MQTT = "com.example.action.SYNC_MQTT"

        private val _state = MutableStateFlow(BridgeServerState())
        val state: StateFlow<BridgeServerState> = _state.asStateFlow()

        fun start(context: Context) {
            val intent = Intent(context, IrBridgeService::class.java).apply { action = ACTION_START }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: Exception) {
                _state.value = _state.value.copy(
                    running = false,
                    error = "Server-Dienst konnte im Hintergrund nicht gestartet werden.",
                )
            }
        }

        fun restartMqtt(context: Context) {
            val intent = Intent(context, IrBridgeService::class.java).apply { action = ACTION_RESTART_MQTT }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: Exception) {
            }
        }

        fun syncMqtt(context: Context) {
            val intent = Intent(context, IrBridgeService::class.java).apply { action = ACTION_SYNC_MQTT }
            try {
                context.startService(intent)
            } catch (_: Exception) {
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, IrBridgeService::class.java).apply { action = ACTION_STOP }
            try {
                context.startService(intent)
            } catch (_: Exception) {
            }
        }

        fun refreshIp() {
            _state.value = _state.value.copy(localIp = NetworkUtils.getLocalIpv4Address())
        }
    }
}
