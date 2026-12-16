package com.esp32android.toolkit.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.esp32android.toolkit.Esp32Application
import com.esp32android.toolkit.core.usb.UsbSessionMode
import com.esp32android.toolkit.di.AppContainer
import com.esp32android.toolkit.ui.bridge.PrimaryModeKind
import com.esp32android.toolkit.ui.bridge.TunnelChannelId
import com.esp32android.toolkit.ui.bridge.evaluateChannelSummaries
import com.esp32android.toolkit.ui.bridge.resolvePrimaryConnectionMode
import com.esp32android.toolkit.ui.components.StatusDot
import com.esp32android.toolkit.ui.components.rememberAppSemanticColors
import com.esp32android.toolkit.ui.i18n.LocalAppStrings
import com.esp32android.toolkit.ui.i18n.resolveAppStrings
import com.esp32android.toolkit.ui.navigation.AppDestination
import com.esp32android.toolkit.ui.screens.BridgeTunnelScreen
import com.esp32android.toolkit.ui.screens.ConnectScreen
import com.esp32android.toolkit.ui.screens.DocsScreen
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

    val openDocs: (String) -> Unit = { section ->
        navController.navigate("docs?section=$section") {
            launchSingleTop = true
        }
    }

    val usbConnected = usbState.connectedDevice != null && usbState.mode != UsbSessionMode.DISCONNECTED
    val semanticColors = rememberAppSemanticColors()
    val bridgeMode = remember(bridgeState) {
        resolvePrimaryConnectionMode(
            bridgeState,
            evaluateChannelSummaries(bridgeState, appContainer.bridgeController.bridgeConfig.port),
        )
    }
    val (bridgeDotColor, bridgeLabel) = when (bridgeMode.kind) {
        PrimaryModeKind.REMOTE_ACTIVE -> {
            val chName = when (bridgeMode.activeRemoteIds.firstOrNull()) {
                TunnelChannelId.TAILNET -> "Tailnet"
                TunnelChannelId.CLOUDFLARED -> "Cloudflare"
                TunnelChannelId.REVERSE_SSH -> "SSH"
                else -> "远程"
            }
            semanticColors.ok to "$chName 就绪"
        }
        PrimaryModeKind.REMOTE_STARTING -> semanticColors.warn to "隧道连接中"
        PrimaryModeKind.LOCAL_ONLY -> semanticColors.ok to "本地就绪"
        PrimaryModeKind.STOPPED -> semanticColors.neutral to strings.bannerBridgeOffline
    }

    Scaffold(
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            GlobalStatusBanner(
                usbDotColor = if (usbConnected) semanticColors.ok else semanticColors.neutral,
                usbActive = usbConnected,
                usbLabel = if (usbConnected) {
                    usbState.connectedDevice?.productName?.takeIf { it.isNotBlank() } ?: strings.bannerUsbConnected
                } else {
                    strings.bannerUsbDisconnected
                },
                bridgeDotColor = bridgeDotColor,
                bridgeActive = bridgeMode.kind != PrimaryModeKind.STOPPED,
                bridgeLabel = bridgeLabel,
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
                BridgeTunnelScreen(
                    appContainer = appContainer,
                    onOpenDocs = openDocs,
                )
            }
            composable(AppDestination.SETTINGS.route) {
                SettingsScreen(
                    appContainer = appContainer,
                    onNotify = showMessage,
                    onOpenDocs = openDocs,
                )
            }
            composable(
                route = "docs?section={section}",
                arguments = listOf(
                    navArgument("section") {
                        type = NavType.StringType
                        defaultValue = "skill"
                    },
                ),
            ) { entry ->
                val section = entry.arguments?.getString("section") ?: "skill"
                DocsScreen(
                    initialSection = section,
                    appContainer = appContainer,
                    onBack = { navController.popBackStack() },
                    onNotify = showMessage,
                )
            }
        }
    }
}

@Composable
private fun GlobalStatusBanner(
    usbDotColor: Color,
    usbActive: Boolean,
    usbLabel: String,
    bridgeDotColor: Color,
    bridgeActive: Boolean,
    bridgeLabel: String,
    onClickUsb: () -> Unit,
    onClickBridge: () -> Unit,
) {
    Surface(
        tonalElevation = 1.dp,
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding(),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusPill(
                    dotColor = usbDotColor,
                    active = usbActive,
                    text = usbLabel,
                    onClick = onClickUsb,
                    modifier = Modifier.weight(1f),
                )
                StatusPill(
                    dotColor = bridgeDotColor,
                    active = bridgeActive,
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
    dotColor: Color,
    active: Boolean,
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    alignEnd: Boolean = false,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = if (alignEnd) Arrangement.End else Arrangement.Start,
    ) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (active) 0.85f else 0.5f),
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .clickable(onClick = onClick),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusDot(color = dotColor, size = 8.dp)
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                    color = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
