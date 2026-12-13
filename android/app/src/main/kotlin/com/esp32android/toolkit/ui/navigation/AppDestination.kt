package com.esp32android.toolkit.ui.navigation

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.ui.graphics.vector.ImageVector
import com.esp32android.toolkit.ui.i18n.AppStrings

/**
 * 5 大顶层导航路由。
 */
enum class AppDestination(
    val route: String,
    val label: String,
    val icon: ImageVector,
) {
    CONNECT("connect", "连接", Icons.Default.Info),
    FLASHER("flasher", "刷写", Icons.Default.Build),
    TERMINAL("terminal", "终端", Icons.Default.Menu),
    TUNNEL("tunnel", "隧道", Icons.Default.Share),
    SETTINGS("settings", "设置", Icons.Default.Settings);

    fun labelFor(strings: AppStrings): String = when (this) {
        CONNECT -> strings.navConnect
        FLASHER -> strings.navFlasher
        TERMINAL -> strings.navTerminal
        TUNNEL -> strings.navTunnel
        SETTINGS -> strings.navSettings
    }
}
