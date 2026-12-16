package com.esp32android.toolkit.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.esp32android.toolkit.core.terminal.DisplayEncoding
import com.esp32android.toolkit.core.terminal.FlowControlOption
import com.esp32android.toolkit.core.terminal.LineEndingOption
import com.esp32android.toolkit.core.terminal.ParityOption
import com.esp32android.toolkit.core.terminal.SerialConfig
import com.esp32android.toolkit.core.terminal.StopBitsOption
import com.esp32android.toolkit.core.terminal.TerminalProfile

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SerialConfigSheetContent(
    initialConfig: SerialConfig,
    profiles: List<TerminalProfile>,
    onApplyProfile: (TerminalProfile) -> Unit,
    onConfirm: (SerialConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by remember(initialConfig) { mutableStateOf(initialConfig) }
    var customBaudText by remember(initialConfig.baudRate) {
        mutableStateOf(initialConfig.baudRate.toString())
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "串口参数与预设",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )

        Text("快速预设", style = MaterialTheme.typography.labelMedium)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            profiles.forEach { profile ->
                FilterChip(
                    selected = false,
                    onClick = {
                        onApplyProfile(profile)
                        onDismiss()
                    },
                    label = { Text(profile.name) },
                )
            }
        }

        OutlinedTextField(
            value = customBaudText,
            onValueChange = { input ->
                customBaudText = input.filter { it.isDigit() }
                customBaudText.toIntOrNull()?.takeIf { it > 0 }?.let {
                    draft = draft.copy(baudRate = it)
                }
            },
            label = { Text("自定义波特率 (bps)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        Text("数据位", style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(5, 6, 7, 8).forEach { bits ->
                FilterChip(
                    selected = draft.dataBits == bits,
                    onClick = { draft = draft.copy(dataBits = bits) },
                    label = { Text("${bits}bit") },
                )
            }
        }

        Text("停止位", style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            StopBitsOption.entries.forEach { sb ->
                val title = when (sb) {
                    StopBitsOption.ONE -> "1"
                    StopBitsOption.ONE_POINT_FIVE -> "1.5"
                    StopBitsOption.TWO -> "2"
                }
                FilterChip(
                    selected = draft.stopBits == sb,
                    onClick = { draft = draft.copy(stopBits = sb) },
                    label = { Text(title) },
                )
            }
        }

        Text("校验位", style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ParityOption.entries.forEach { p ->
                FilterChip(
                    selected = draft.parity == p,
                    onClick = { draft = draft.copy(parity = p) },
                    label = { Text(p.name) },
                )
            }
        }

        Text("流控模式", style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FlowControlOption.entries.forEach { fc ->
                FilterChip(
                    selected = draft.flowControl == fc,
                    onClick = { draft = draft.copy(flowControl = fc) },
                    label = { Text(fc.name) },
                )
            }
        }

        Text("行尾换行符", style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            LineEndingOption.entries.forEach { le ->
                FilterChip(
                    selected = draft.lineEnding == le,
                    onClick = { draft = draft.copy(lineEnding = le) },
                    label = { Text(le.name) },
                )
            }
        }

        Text("编码 / 视图", style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            DisplayEncoding.entries.forEach { enc ->
                FilterChip(
                    selected = draft.encoding == enc,
                    onClick = { draft = draft.copy(encoding = enc) },
                    label = { Text(enc.name) },
                )
            }
        }

        HorizontalDivider()

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("ANSI 彩色解析", style = MaterialTheme.typography.bodyMedium)
            Switch(
                checked = draft.ansiColorEnabled,
                onCheckedChange = { draft = draft.copy(ansiColorEnabled = it) },
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("本地发送回显", style = MaterialTheme.typography.bodyMedium)
            Switch(
                checked = draft.localEcho,
                onCheckedChange = { draft = draft.copy(localEcho = it) },
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("连接时默认拉高 DTR", style = MaterialTheme.typography.bodyMedium)
            Switch(
                checked = draft.initialDtr,
                onCheckedChange = { draft = draft.copy(initialDtr = it) },
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onDismiss,
                modifier = Modifier.weight(1f),
            ) {
                Text("取消")
            }
            Button(
                onClick = { onConfirm(draft) },
                modifier = Modifier.weight(1f),
            ) {
                Text("应用配置")
            }
        }
    }
}

@Composable
fun SaveQuickCommandDialog(
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("保存为快捷指令") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("指令名称（如：查询版本）") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name) }) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}
