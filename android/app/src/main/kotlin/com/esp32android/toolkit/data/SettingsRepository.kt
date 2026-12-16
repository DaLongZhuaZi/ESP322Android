package com.esp32android.toolkit.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.esp32android.toolkit.core.bridge.StoredPairedClient
import com.esp32android.toolkit.core.terminal.BinaryFrameSpec
import com.esp32android.toolkit.core.terminal.ChecksumAlgorithm
import com.esp32android.toolkit.core.terminal.ChecksumScope
import com.esp32android.toolkit.core.terminal.QuickCommand
import com.esp32android.toolkit.core.terminal.SerialConfig
import com.esp32android.toolkit.core.tunnel.CloudflaredTunnelConfig
import com.esp32android.toolkit.core.tunnel.ReverseSshTunnelConfig
import com.esp32android.toolkit.core.tunnel.TailnetTunnelConfig
import com.esp32android.toolkit.core.usb.ResetStrategy
import com.esp32android.toolkit.core.usb.ResetTimings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

private val Context.toolkitDataStore: DataStore<Preferences> by preferencesDataStore(name = "esp32_toolkit_prefs")

/**
 * 基于 Jetpack DataStore Preferences 的用户配置持久化仓库。
 */
class SettingsRepository(private val context: Context) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    val serialConfigFlow: Flow<SerialConfig> = context.toolkitDataStore.data.map { prefs ->
        prefs[KEY_SERIAL_CONFIG]?.let { raw ->
            runCatching { json.decodeFromString<SerialConfig>(raw) }.getOrNull()
        } ?: SerialConfig()
    }

    val resetStrategyFlow: Flow<ResetStrategy> = context.toolkitDataStore.data.map { prefs ->
        prefs[KEY_RESET_STRATEGY]?.let { raw ->
            runCatching { ResetStrategy.valueOf(raw) }.getOrNull()
        } ?: ResetStrategy.AUTO
    }

    val resetTimingsFlow: Flow<ResetTimings> = context.toolkitDataStore.data.map { prefs ->
        ResetTimings(
            enLowDelayMs = prefs[KEY_EN_DELAY_MS] ?: 100L,
            gpio0LowDelayMs = prefs[KEY_GPIO0_DELAY_MS] ?: 50L,
            nativeResetHoldMs = prefs[KEY_NATIVE_HOLD_MS] ?: 50L,
            reenumerationTimeoutMs = prefs[KEY_REENUM_TIMEOUT_MS] ?: 5000L,
        )
    }

    val forceNoStubFlow: Flow<Boolean> = context.toolkitDataStore.data.map { prefs ->
        prefs[KEY_FORCE_NO_STUB] ?: false
    }

    val appLanguageFlow: Flow<String> = context.toolkitDataStore.data.map { prefs ->
        prefs[KEY_APP_LANGUAGE] ?: "system"
    }

    val themeModeFlow: Flow<String> = context.toolkitDataStore.data.map { prefs ->
        prefs[KEY_THEME_MODE] ?: "system"
    }

    val updateApiUrlFlow: Flow<String> = context.toolkitDataStore.data.map { prefs ->
        prefs[KEY_UPDATE_API_URL] ?: ""
    }

    val quickCommandsFlow: Flow<List<QuickCommand>> = context.toolkitDataStore.data.map { prefs ->
        prefs[KEY_QUICK_COMMANDS]?.let { raw ->
            runCatching { json.decodeFromString<List<QuickCommand>>(raw) }.getOrNull()
        } ?: defaultQuickCommands()
    }

    suspend fun saveSerialConfig(config: SerialConfig) {
        context.toolkitDataStore.edit { prefs ->
            prefs[KEY_SERIAL_CONFIG] = json.encodeToString(config)
        }
    }

    suspend fun saveResetSettings(strategy: ResetStrategy, timings: ResetTimings) {
        context.toolkitDataStore.edit { prefs ->
            prefs[KEY_RESET_STRATEGY] = strategy.name
            prefs[KEY_EN_DELAY_MS] = timings.enLowDelayMs
            prefs[KEY_GPIO0_DELAY_MS] = timings.gpio0LowDelayMs
            prefs[KEY_NATIVE_HOLD_MS] = timings.nativeResetHoldMs
            prefs[KEY_REENUM_TIMEOUT_MS] = timings.reenumerationTimeoutMs
        }
    }

    suspend fun saveForceNoStub(forceNoStub: Boolean) {
        context.toolkitDataStore.edit { prefs ->
            prefs[KEY_FORCE_NO_STUB] = forceNoStub
        }
    }

    val pairedClientsFlow: Flow<List<StoredPairedClient>> = context.toolkitDataStore.data.map { prefs ->
        prefs[KEY_PAIRED_CLIENTS]?.let { raw ->
            runCatching { json.decodeFromString<List<StoredPairedClient>>(raw) }.getOrNull()
        } ?: emptyList()
    }

    val tailnetConfigFlow: Flow<TailnetTunnelConfig> = context.toolkitDataStore.data.map { prefs ->
        prefs[KEY_TAILNET_CONFIG]?.let { raw ->
            runCatching { json.decodeFromString<TailnetTunnelConfig>(raw) }.getOrNull()
        } ?: TailnetTunnelConfig()
    }

    val cloudflaredConfigFlow: Flow<CloudflaredTunnelConfig> = context.toolkitDataStore.data.map { prefs ->
        prefs[KEY_CLOUDFLARED_CONFIG]?.let { raw ->
            runCatching { json.decodeFromString<CloudflaredTunnelConfig>(raw) }.getOrNull()
        } ?: CloudflaredTunnelConfig()
    }

    val reverseSshConfigFlow: Flow<ReverseSshTunnelConfig> = context.toolkitDataStore.data.map { prefs ->
        prefs[KEY_REVERSE_SSH_CONFIG]?.let { raw ->
            runCatching { json.decodeFromString<ReverseSshTunnelConfig>(raw) }.getOrNull()
        } ?: ReverseSshTunnelConfig()
    }

    val lastActiveRemotesRawFlow: Flow<String?> = context.toolkitDataStore.data.map { prefs ->
        prefs[KEY_LAST_ACTIVE_REMOTES]
    }

    suspend fun saveLastActiveRemotes(channels: Set<String>) {
        val normalized = channels
            .map { it.trim().lowercase() }
            .filter { it == "tailnet" || it == "cloudflared" || it == "ssh" }
            .toSortedSet()
            .joinToString(",")
        context.toolkitDataStore.edit { prefs ->
            prefs[KEY_LAST_ACTIVE_REMOTES] = normalized
        }
    }

    suspend fun saveTailnetConfig(config: TailnetTunnelConfig) {
        context.toolkitDataStore.edit { prefs ->
            prefs[KEY_TAILNET_CONFIG] = json.encodeToString(config)
        }
    }

    suspend fun saveCloudflaredConfig(config: CloudflaredTunnelConfig) {
        context.toolkitDataStore.edit { prefs ->
            prefs[KEY_CLOUDFLARED_CONFIG] = json.encodeToString(config)
        }
    }

    suspend fun saveReverseSshConfig(config: ReverseSshTunnelConfig) {
        context.toolkitDataStore.edit { prefs ->
            prefs[KEY_REVERSE_SSH_CONFIG] = json.encodeToString(config)
        }
    }

    suspend fun getOrCreateNodeId(): String {
        val current = context.toolkitDataStore.data.first()[KEY_NODE_ID]
        if (!current.isNullOrBlank()) return current
        val generated = UUID.randomUUID().toString()
        context.toolkitDataStore.edit { prefs ->
            prefs[KEY_NODE_ID] = generated
        }
        return generated
    }

    suspend fun savePairedClients(clients: List<StoredPairedClient>) {
        context.toolkitDataStore.edit { prefs ->
            prefs[KEY_PAIRED_CLIENTS] = json.encodeToString(clients)
        }
    }

    suspend fun saveQuickCommands(commands: List<QuickCommand>) {
        context.toolkitDataStore.edit { prefs ->
            prefs[KEY_QUICK_COMMANDS] = json.encodeToString(commands)
        }
    }

    suspend fun saveAppLanguage(language: String) {
        context.toolkitDataStore.edit { prefs ->
            prefs[KEY_APP_LANGUAGE] = language
        }
    }

    suspend fun saveThemeMode(themeMode: String) {
        context.toolkitDataStore.edit { prefs ->
            prefs[KEY_THEME_MODE] = themeMode
        }
    }

    suspend fun saveUpdateApiUrl(apiUrl: String) {
        context.toolkitDataStore.edit { prefs ->
            prefs[KEY_UPDATE_API_URL] = apiUrl.trim()
        }
    }

    companion object {
        private val KEY_SERIAL_CONFIG = stringPreferencesKey("serial_config_json")
        private val KEY_RESET_STRATEGY = stringPreferencesKey("reset_strategy")
        private val KEY_EN_DELAY_MS = longPreferencesKey("en_delay_ms")
        private val KEY_GPIO0_DELAY_MS = longPreferencesKey("gpio0_delay_ms")
        private val KEY_NATIVE_HOLD_MS = longPreferencesKey("native_hold_ms")
        private val KEY_REENUM_TIMEOUT_MS = longPreferencesKey("reenum_timeout_ms")
        private val KEY_FORCE_NO_STUB = booleanPreferencesKey("force_no_stub")
        private val KEY_QUICK_COMMANDS = stringPreferencesKey("quick_commands_json")
        private val KEY_NODE_ID = stringPreferencesKey("bridge_node_id")
        private val KEY_PAIRED_CLIENTS = stringPreferencesKey("bridge_paired_clients_json")
        private val KEY_TAILNET_CONFIG = stringPreferencesKey("tunnel_tailnet_json")
        private val KEY_CLOUDFLARED_CONFIG = stringPreferencesKey("tunnel_cloudflared_json")
        private val KEY_REVERSE_SSH_CONFIG = stringPreferencesKey("tunnel_reverse_ssh_json")
        private val KEY_LAST_ACTIVE_REMOTES = stringPreferencesKey("bridge_last_active_remotes_csv")
        private val KEY_APP_LANGUAGE = stringPreferencesKey("app_language")
        private val KEY_THEME_MODE = stringPreferencesKey("app_theme_mode")
        private val KEY_UPDATE_API_URL = stringPreferencesKey("app_update_api_url")

        fun defaultQuickCommands(): List<QuickCommand> = listOf(
            QuickCommand(
                id = "preset_at",
                name = "AT 测试",
                isBinaryFrame = false,
                textPayload = "AT",
            ),
            QuickCommand(
                id = "preset_modbus_read",
                name = "Modbus 读寄存器",
                isBinaryFrame = true,
                frameSpec = BinaryFrameSpec(
                    headerHex = "01 03",
                    payloadText = "00 00 00 02",
                    payloadIsHex = true,
                    checksumAlgorithm = ChecksumAlgorithm.CRC16_MODBUS,
                    checksumScope = ChecksumScope.HEADER_AND_PAYLOAD,
                ),
            ),
        )
    }
}
