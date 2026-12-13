package com.esp32android.toolkit.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.esp32android.toolkit.Esp32Application
import com.esp32android.toolkit.core.usb.UsbSessionMode
import com.esp32android.toolkit.di.AppContainer
import com.esp32android.toolkit.ui.i18n.LocalAppStrings
import com.esp32android.toolkit.ui.i18n.resolveAppStrings
import com.esp32android.toolkit.ui.navigation.AppDestination
import com.esp32android.toolkit.ui.screens.BridgeTunnelScreen
import com.esp32android.toolkit.ui.screens.ConnectScreen
import com.esp32android.toolkit.ui.screens.FlasherScreen
import com.esp32android.toolkit.ui.screens.SettingsScreen
import com.esp32android.toolkit.ui.screens.TerminalScreen
import com.esp32android.toolkit.ui.theme.Esp32ToolkitTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val appContainer = (application as Esp32Application).container
        appContainer.usbDeviceManager.refreshDevices()
        setContent {
            val langPref by appContainer.settingsRepository.appLanguageFlow.collectAsStateWithLifecycle(initialValue = "system")
            val themePref by appContainer.settingsRepository.themeModeFlow.collectAsStateWithLifecycle(initialValue = "system")
            val darkTheme = when (themePref) {
                "light" -> false
                "dark" -> true
                else -> isSystemInDarkTheme()
            }
            val appStrings = remember(langPref) { resolveAppStrings(langPref) }

            CompositionLocalProvider(LocalAppStrings provides appStrings) {
                Esp32ToolkitTheme(darkTheme = darkTheme) {
                    ToolkitApp(appContainer = appContainer)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val appContainer = (application as Esp32Application).container
        appContainer.usbDeviceManager.refreshDevices()
    }
}

@Composable
private fun ToolkitApp(appContainer: AppContainer) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val strings = LocalAppStrings.current

    val usbState by appContainer.usbSessionManager.state.collectAsStateWithLifecycle()
    val bridgeState by appContainer.bridgeController.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val snackScope = rememberCoroutineScope()

    val showMessage: (String) -> Unit = { msg ->
        snackScope.launch {
            snackbarHostState.showSnackbar(msg)
        }
    }

    val navigateTo: (AppDestination) -> Unit = { destination ->
        navController.navigate(destination.route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    val usbConnected = usbState.connectedDevice != null && usbState.mode != UsbSessionMode.DISCONNECTED

    Scaffold(
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            GlobalStatusBanner(
                usbConnected = usbConnected,
                usbLabel = if (usbConnected) {
                    usbState.connectedDevice?.productName?.takeIf { it.isNotBlank() } ?: strings.bannerUsbConnected
                } else {
                    strings.bannerUsbDisconnected
                },
                bridgeOnline = bridgeState.serverRunning,
                bridgeLabel = if (bridgeState.serverRunning) strings.bannerBridgeOnline else strings.bannerBridgeOffline,
                onClickUsb = { navigateTo(AppDestination.CONNECT) },
                onClickBridge = { navigateTo(AppDestination.TUNNEL) },
            )
        },
        bottomBar = {
            NavigationBar {
                AppDestination.entries.forEach { destination ->
                    val label = destination.labelFor(strings)
                    NavigationBarItem(
                        selected = currentRoute == destination.route,
                        onClick = { navigateTo(destination) },
                        icon = { Icon(destination.icon, contentDescription = label) },
                        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                }
            }
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = AppDestination.CONNECT.route,
            modifier = Modifier.padding(innerPadding),
        ) {
            composable(AppDestination.CONNECT.route) {
                ConnectScreen(
                    appContainer = appContainer,
                    onOpenTerminal = { navigateTo(AppDestination.TERMINAL) },
                )
            }
            composable(AppDestination.FLASHER.route) {
                FlasherScreen(
                    appContainer = appContainer,
                    onOpenConnect = { navigateTo(AppDestination.CONNECT) },
                    onOpenTerminal = { navigateTo(AppDestination.TERMINAL) },
                )
            }
            composable(AppDestination.TERMINAL.route) {
                TerminalScreen(appContainer = appContainer)
            }
            composable(AppDestination.TUNNEL.route) {
                BridgeTunnelScreen(appContainer = appContainer)
            }
            composable(AppDestination.SETTINGS.route) {
                SettingsScreen(
                    appContainer = appContainer,
                    onNotify = showMessage,
                )
            }
        }
    }
}

@Composable
private fun GlobalStatusBanner(
    usbConnected: Boolean,
    usbLabel: String,
    bridgeOnline: Boolean,
    bridgeLabel: String,
    onClickUsb: () -> Unit,
    onClickBridge: () -> Unit,
) {
    Surface(
        tonalElevation = 2.dp,
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding(),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusPill(
                    active = usbConnected,
                    text = usbLabel,
                    onClick = onClickUsb,
                    modifier = Modifier.weight(1f),
                )
                StatusPill(
                    active = bridgeOnline,
                    text = bridgeLabel,
                    onClick = onClickBridge,
                    modifier = Modifier.weight(1f),
                    alignEnd = true,
                )
            }
            HorizontalDivider()
        }
    }
}

@Composable
private fun StatusPill(
    active: Boolean,
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    alignEnd: Boolean = false,
) {
    Row(
        modifier = modifier
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp),
        horizontalArrangement = if (alignEnd) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(if (active) Color(0xFF2E7D32) else MaterialTheme.colorScheme.outline),
        )
        Text(
            text = " $text",
            style = MaterialTheme.typography.labelMedium,
            color = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
