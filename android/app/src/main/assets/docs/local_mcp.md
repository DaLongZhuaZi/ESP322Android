# Android 本机 MCP 接入指南（DSH Go / Termux / 同机 Agent）

> EspBridge App 在本机 `127.0.0.1:48321/mcp` 原生实现 **MCP Streamable HTTP** 服务端，同机 App 与 Linux 容器无需 Root 与跨应用文件读取权限即可直接操控手机 OTG 连接的 ESP32。

## 1. 标准 MCP 客户端配置

适用于 **DSH Go**、**Termux 内的 Claude Code / OpenCode / Gemini CLI / Codex** 以及远程通过 Tailnet / Cloudflare 接入的 HTTP MCP 客户端：

```json
{
  "mcpServers": {
    "espbridge-android": {
      "type": "http",
      "url": "http://127.0.0.1:48321/mcp",
      "headers": {
        "Authorization": "Bearer <YOUR_TOKEN>"
      }
    }
  }
}
```

## 2. 常见 `curl` 握手与探活验证

```bash
# 1) MCP 初始化握手 (200 OK)
curl -sS -X POST "http://127.0.0.1:48321/mcp" \
  -H "Authorization: Bearer <YOUR_TOKEN>" \
  -H "Content-Type: application/json" \
  -d '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26"}}'

# 2) 发送客户端就绪通知 (202 Accepted)
curl -i -sS -X POST "http://127.0.0.1:48321/mcp" \
  -H "Authorization: Bearer <YOUR_TOKEN>" \
  -H "Content-Type: application/json" \
  -d '{"jsonrpc":"2.0","method":"notifications/initialized"}'

# 3) 列出 10 个硬件工具
curl -sS -X POST "http://127.0.0.1:48321/mcp" \
  -H "Authorization: Bearer <YOUR_TOKEN>" \
  -H "Content-Type: application/json" \
  -d '{"jsonrpc":"2.0","id":2,"method":"tools/list","params":{}}'
```

## 3. 暴露的 10 个原生工具速查

- **只读与诊断（`monitor-only` 即可）**
  - `node_status`：查询手机节点型号、电量、活跃通道与接入设备数
  - `list_devices`：列出手机 USB-OTG 芯片、授权状态与租约占用情况
  - `probe_chip`：探测目标 ESP32 芯片型号、架构、Stub 状态与 eFuse 安全位
  - `read_partitions`：读取并解析 `0x8000` 分区表
  - `read_serial_until`：按超时、最大字节或关键词捕获串口输出（支持 `untilPattern`）
- **控制与烧录（需 `full-control` 权限）**
  - `send_serial_frame`：发送文本、HEX 或带 `crc16-modbus` / `crc8` / `xor` / `sum8` 的二进制协议帧，支持 `readAfterMs` 发后即收
  - `reset_device`：执行 `hard_reset` / `bootloader` 或自定义 DTR/RTS 电平复位
  - `dump_flash`：读取任意偏移与长度的 Flash 数据并内联返回 `dataBase64` 与 `sha256`（单次上限 1 MiB）
  - `erase_flash`：按分区名或偏移区间擦除 Flash；全片擦除（`eraseAll=true`）强制要求传 `confirm=true`
  - `flash_blobs`：免跨应用路径依赖，通过 `regions[].dataBase64` 直接上传并烧录固件

## 4. Base64 直传烧录与二进制帧示例

```json
{
  "jsonrpc": "2.0",
  "id": 10,
  "method": "tools/call",
  "params": {
    "name": "flash_blobs",
    "arguments": {
      "regions": [
        {
          "offset": "0x10000",
          "dataBase64": "<BASE64_ENCODED_APP_BIN>",
          "label": "app"
        }
      ],
      "baudRate": 921600,
      "afterReset": "hard_reset"
    }
  }
}
```

```json
{
  "jsonrpc": "2.0",
  "id": 11,
  "method": "tools/call",
  "params": {
    "name": "send_serial_frame",
    "arguments": {
      "mode": "binary_frame",
      "headerHex": "01 03",
      "payloadText": "00 00 00 02",
      "checksumAlgorithm": "crc16-modbus",
      "readAfterMs": 200
    }
  }
}
```
