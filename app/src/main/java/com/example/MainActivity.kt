package com.example

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lan
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.SettingsRemote
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.SettingsRemote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.MainViewModel
import com.example.ui.StatusBanner
import com.example.ui.components.FeedbackBanner
import com.example.ui.screens.BridgeScreen
import com.example.ui.screens.RemotesScreen
import com.example.ui.screens.RoutinesScreen
import com.example.ui.theme.IrBridgeTheme
import com.example.util.NetworkUtils
import kotlinx.coroutines.delay

enum class AppTab(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String,
) {
    REMOTES("Tasten", Icons.Rounded.SettingsRemote, Icons.Outlined.SettingsRemote, "nav_remotes"),
    ROUTINES("Routinen", Icons.Rounded.Schedule, Icons.Outlined.Schedule, "nav_routines"),
    BRIDGE("Bridge", Icons.Rounded.Lan, Icons.Outlined.Lan, "nav_bridge"),
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val vm: MainViewModel = viewModel()
            val settings by vm.bridgeSettings.collectAsStateWithLifecycle()

            IrBridgeTheme(darkTheme = settings.darkTheme) {
                IrBridgeRoot(viewModel = vm)
            }
        }
    }
}

@Composable
private fun IrBridgeRoot(viewModel: MainViewModel) {
    val context = LocalContext.current
    val remotes by viewModel.remotes.collectAsStateWithLifecycle()
    val signals by viewModel.signals.collectAsStateWithLifecycle()
    val routines by viewModel.routines.collectAsStateWithLifecycle()
    val recommendationResult by viewModel.recommendationResult.collectAsStateWithLifecycle()
    val logs by viewModel.logs.collectAsStateWithLifecycle()
    val selectedRemoteId by viewModel.selectedRemoteId.collectAsStateWithLifecycle()
    val editMode by viewModel.editMode.collectAsStateWithLifecycle()
    val lastPressedId by viewModel.lastPressedSignalId.collectAsStateWithLifecycle()
    val settings by viewModel.bridgeSettings.collectAsStateWithLifecycle()
    val serverState by viewModel.serverState.collectAsStateWithLifecycle()
    val mqttState by viewModel.mqttState.collectAsStateWithLifecycle()
    val lanScanState by viewModel.lanScanState.collectAsStateWithLifecycle()
    val networkHealState by viewModel.networkHealState.collectAsStateWithLifecycle()
    val routineTestState by viewModel.routineTestState.collectAsStateWithLifecycle()
    val vpnActive by viewModel.vpnActive.collectAsStateWithLifecycle()
    val banner by viewModel.statusBanner.collectAsStateWithLifecycle()
    val localIp by viewModel.localIp.collectAsStateWithLifecycle()
    val batteryPercent by viewModel.batteryPercent.collectAsStateWithLifecycle()
    val ignoringBattery by viewModel.ignoringBatteryOptimizations.collectAsStateWithLifecycle()

    var currentTab by rememberSaveable { mutableStateOf(AppTab.REMOTES) }
    var localToast by rememberSaveable { mutableStateOf<String?>(null) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshDeviceInfo()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun requestBatteryExemption() {
        if (NetworkUtils.isIgnoringBatteryOptimizations(context)) {
            viewModel.refreshDeviceInfo()
            localToast = "Akkuoptimierung ist bereits deaktiviert."
            return
        }
        try {
            context.startActivity(NetworkUtils.buildBatteryExemptionIntent(context))
        } catch (_: Exception) {
            try {
                context.startActivity(NetworkUtils.buildBatterySettingsFallbackIntent(context))
            } catch (_: Exception) {
                localToast = "Bitte Akkuoptimierung manuell in den Systemeinstellungen deaktivieren."
            }
        }
    }

    fun openAppSettings() {
        try {
            context.startActivity(NetworkUtils.buildAppDetailsIntent(context))
        } catch (_: Exception) {
            localToast = "App-Einstellungen konnten nicht geöffnet werden."
        }
    }

    // Android 13+ Benachrichtigungsberechtigung bei Serverstart anfordern
    val notificationPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { _ ->
        viewModel.startBridgeServer()
        if (!NetworkUtils.isIgnoringBatteryOptimizations(context)) {
            requestBatteryExemption()
        }
    }

    fun startServerWithPermissionCheck() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (granted) {
                viewModel.startBridgeServer()
                if (!NetworkUtils.isIgnoringBatteryOptimizations(context)) {
                    requestBatteryExemption()
                }
            } else {
                notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        } else {
            viewModel.startBridgeServer()
            if (!NetworkUtils.isIgnoringBatteryOptimizations(context)) {
                requestBatteryExemption()
            }
        }
    }

    // Banner automatisch nach kurzer Zeit ausblenden
    LaunchedEffect(banner?.timestamp) {
        if (banner != null) {
            delay(3200)
            viewModel.clearBanner()
        }
    }

    // System-Zurück auf Sekundärtabs führt zur Hauptansicht
    BackHandler(enabled = currentTab != AppTab.REMOTES) {
        currentTab = AppTab.REMOTES
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
            bottomBar = {
                if (!useRail) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface,
                    ) {
                        AppTab.entries.forEach { tab ->
                            val selected = currentTab == tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { currentTab = tab },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = tab.label,
                                    )
                                },
                                label = { Text(tab.label) },
                                modifier = Modifier.testTag(tab.testTag),
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (useRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface,
                    ) {
                        AppTab.entries.forEach { tab ->
                            val selected = currentTab == tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { currentTab = tab },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = tab.label,
                                    )
                                },
                                label = { Text(tab.label) },
                                modifier = Modifier.testTag(tab.testTag),
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 840.dp),
                    ) {
                        FeedbackBanner(
                            banner = banner ?: localToast?.let { StatusBanner(it) },
                            onDismiss = {
                                viewModel.clearBanner()
                                localToast = null
                            },
                            lowPowerMode = settings.lowPowerMode,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )

                        when (currentTab) {
                            AppTab.REMOTES -> RemotesScreen(
                                remotes = remotes,
                                signals = signals,
                                selectedRemoteId = selectedRemoteId,
                                editMode = editMode,
                                lastPressedSignalId = lastPressedId,
                                settings = settings,
                                hardwareInfo = viewModel.hardwareInfo,
                                serverRunning = serverState.running,
                                onSelectRemote = viewModel::selectRemote,
                                onToggleEditMode = viewModel::toggleEditMode,
                                onSendSignal = viewModel::sendSignal,
                                onImportMultipleUris = viewModel::importMultipleFromUris,
                                onImportText = viewModel::importFromText,
                                onLoadSample = viewModel::loadSampleRemote,
                                onRenameRemote = viewModel::renameRemote,
                                onAutoMapRemote = viewModel::autoMapRemote,
                                onDeleteRemote = viewModel::deleteRemote,
                                onUpdateSignal = viewModel::updateSignal,
                                onDeleteSignal = viewModel::deleteSignal,
                                onUpdateSettings = viewModel::updateSettings,
                                onShowCopyToast = { msg -> localToast = msg },
                            )

                            AppTab.ROUTINES -> RoutinesScreen(
                                routines = routines,
                                remotes = remotes,
                                signals = signals,
                                recommendationResult = recommendationResult,
                                routineTestState = routineTestState,
                                onSaveRoutine = viewModel::saveRoutine,
                                onApplySuggestion = viewModel::applySuggestion,
                                onToggleRoutine = viewModel::toggleRoutine,
                                onDeleteRoutine = viewModel::deleteRoutine,
                                onRunRoutine = viewModel::runRoutineNow,
                                onStartRoutineTest = viewModel::startRoutineTest,
                                onCancelRoutineTest = viewModel::cancelRoutineTest,
                                onClearRoutineTest = viewModel::clearRoutineTest,
                                onImportRoutinesJson = viewModel::importRoutinesJson,
                                onToggleProfile = viewModel::setProfileEnabled,
                                onActivateOnlyProfile = viewModel::activateOnlyProfile,
                                onEditProfileBatch = viewModel::updateProfileBatch,
                                onCloneProfile = viewModel::cloneProfile,
                                onDeleteProfile = viewModel::deleteProfile,
                                onShowCopyToast = { msg -> localToast = msg },
                            )

                            AppTab.BRIDGE -> BridgeScreen(
                                serverState = serverState,
                                mqttState = mqttState,
                                lanScanState = lanScanState,
                                networkHealState = networkHealState,
                                vpnActive = vpnActive,
                                settings = settings,
                                localIp = localIp,
                                batteryPercent = batteryPercent,
                                ignoringBatteryOptimizations = ignoringBattery,
                                hardwareInfo = viewModel.hardwareInfo,
                                remotes = remotes,
                                signals = signals,
                                logs = logs,
                                onStartServer = ::startServerWithPermissionCheck,
                                onStopServer = viewModel::stopBridgeServer,
                                onStartLanScan = viewModel::startLanScan,
                                onRunNetworkHeal = viewModel::runNetworkTroubleshoot,
                                onSaveCurrentWifi = viewModel::saveCurrentWifiNetwork,
                                onClearRememberedWifi = viewModel::clearRememberedWifi,
                                onApplyMqtt = viewModel::applyAndConnectMqtt,
                                onSyncMqttNow = viewModel::syncMqttDiscoveryNow,
                                onRequestBatteryExemption = ::requestBatteryExemption,
                                onOpenAppSettings = ::openAppSettings,
                                onRefreshInfo = viewModel::refreshDeviceInfo,
                                onRegenerateToken = viewModel::regenerateToken,
                                onUpdateSettings = viewModel::updateSettings,
                                onTestHaUrl = viewModel::testHomeAssistantConnection,
                                onClearLogs = viewModel::clearLogs,
                                onShowCopyToast = { msg -> localToast = msg },
                            )
                        }
                    }
                }
            }
        }

        LaunchedEffect(localToast) {
            if (localToast != null) {
                delay(2400)
                localToast = null
            }
        }
    }
}
