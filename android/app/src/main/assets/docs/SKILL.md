---
name: espbridge
description: >-
  Control, monitor serial logs, inspect/erase partitions, and flash ESP32 boards
  (ESP32/S2/S3/C3/C6/H2) remotely via an Android USB-OTG (C2C) bridge node or
  directly on-device via Android built-in Streamable HTTP MCP (/mcp) & Termux CLI.
  通过 Android USB-OTG (C2C) 转接节点远程或本机操控、串口监控、分区维护与刷写 ESP32 开发板。
  Activate when the user wants to probe an ESP32 chip, read or send serial logs/HEX frames,
  read/dump/erase Flash partitions, bridge serial via RFC2217/PTY, or flash ESP-IDF / bin firmware.
---

# ESPBridge 硬件操控技能指南 / Hardware Bridge Skill

你正在操作 `espbridge`——一个将 Android 手机作为 USB-C 转接节点（支持本机回环 `local` / ADB / LAN TLS 1.3 / Tailnet / Cloudflared / 反向 SSH）来控制、监听和烧录 ESP32 系列芯片的跨平台硬件桥接工具。

## 1. 两类 MCP 接入形态与调用优先级

根据当前运行环境（桌面端 vs Android 手机本机 DSH Go / Termux / Linux 容器）选择对应的 MCP 入口：

1. **桌面端 MCP Server（`espbridge mcp`，14 个工具，支持 stdio 与 `--http`）**：
   - 节点与只读感知：`list_nodes` → `discover_nodes` → `node_status` → `list_devices` → `probe_chip` → `read_partitions`
   - 串口收发：`read_serial_until`、`send_serial_frame`（支持文本与 `xor`/`sum8`/`crc8`/`crc16-modbus` HEX 校验帧）
   - **闭环调试首选 `flash_and_monitor`**：单次调用即可从本地路径刷写 `buildDir` 或 `files`、执行复位并自动抓取启动串口日志，避免多轮轮询。
   - 转储与写擦：`dump_flash`、`flash_idf_build`、`flash_bins`、`erase_flash`、`reset_device`
   - 遇到节点/环境异常：建议在终端运行 `espbridge doctor --json` 一键诊断全部链路。

2. **Android 原生内置 MCP（`http://127.0.0.1:48321/mcp` 或隧道公网地址 + `/mcp`，10 个工具，Streamable HTTP）**：
   - **专为手机本机 DSH Go、Termux、proot Linux 容器与远程 HTTP Agent 设计**，无需 Root 与跨 App 外部存储路径权限（Token 请在手机端「隧道 -> 本机 MCP」获取）。
   - 支持 **10 个工具**（单设备接入时可省略 `deviceId` 自动选取）：`node_status`、`list_devices`、`probe_chip`、`read_partitions`、`read_serial_until`、`send_serial_frame`（支持 `readAfterMs` 发送后立即回读）、`reset_device`、`dump_flash`（直接返回 Base64 + SHA-256，上限 1 MiB）、`erase_flash`（全片擦除强制 `confirm: true`）以及 **`flash_blobs`**（通过 `regions[].dataBase64` 直传固件字节，无需跨沙箱文件路径）。
   - 支持 **3 项动态资源**：`espbridge://node`、`espbridge://devices`、`espbridge://guide`，以及 `diagnose-device` / `safe-flash` 两个 Prompts。

3. **回退使用结构化 CLI**（若当前 Agent 未挂载 MCP）：
   - 一律追加 `--json`（最终结果）或 `--ndjson`（实时进度与串口流）解析输出，使用标准化退出码判断错误。
   - 路由优先级：`--via auto` 按 `local -> adb / lan(mDNS) -> tailnet / cloudflared / ssh` 择优；强制指定通道可用 `--via local` / `--via adb` / `--via lan` / `--via tailnet` / `--via cloudflared` / `--via ssh`。

## 2. Android 本机 Termux / Linux 快速部署与虚拟串口桥

Android APK 已内置静态编译的 `linux/arm64` 原生 `espbridge`（免联网离线分发）：

* **Termux / 同机 Linux 一键离线部署**：
  ```bash
  curl -fsSL -H "Authorization: Bearer <YOUR_TOKEN>" http://127.0.0.1:48321/v1/cli/install.sh | sh
  ```
  脚本会自动将 `espbridge` 安装至 `$PREFIX/bin` 或 `~/.local/bin` 并完成 `pair-local` 绑定。
* **环境变量免配置直连（容器 / CI 常用）**：
  ```bash
  export ESPBRIDGE_TOKEN="<YOUR_TOKEN>"
  export ESPBRIDGE_URL="http://127.0.0.1:48321"
  espbridge --via local devices --json
  ```
* **通用串口桥接器 `serial-bridge`（兼容 `esptool.py` / `idf.py` / `picocom`）**：
  ```bash
  # 在 Termux / Linux 中同时暴露无 Root PTY 虚拟串口与 RFC 2217 TCP 服务
  espbridge serial-bridge --pty ~/ttyESP0 --rfc2217 127.0.0.1:4000

  # 传统工具直接连接：
  esptool.py --port rfc2217://127.0.0.1:4000 chip_id
  picocom -b 115200 ~/ttyESP0
  ```

## 3. 高频 MCP 调用示例（JSON-RPC 参数参考）

- **探测设备并读取分区**：
  `{"name": "probe_chip", "arguments": {}}` / `{"name": "read_partitions", "arguments": {}}`
- **桌面端 MCP 一键刷写 ESP-IDF 并捕获启动日志**：
  ```json
  {
    "name": "flash_and_monitor",
    "arguments": {
      "buildDir": "./build",
      "afterReset": "hard_reset",
      "resetWaitMs": 1500,
      "untilRegex": "app_main|GOT_IP|ready|Guru Meditation|Backtrace",
      "monitorTimeoutSec": 15,
      "monitorLines": 120
    }
  }
  ```
- **Android 原生 `/mcp` 免路径 Base64 直传刷写**：
  ```json
  {
    "name": "flash_blobs",
    "arguments": {
      "regions": [
        { "offset": "0x10000", "dataBase64": "<BASE64_FIRMWARE>", "label": "app" }
      ],
      "baudRate": 921600,
      "afterReset": "hard_reset"
    }
  }
  ```
- **发送带 CRC16-Modbus 校验的二进制帧并立即回读响应**：
  ```json
  {
    "name": "send_serial_frame",
    "arguments": {
      "mode": "binary_frame",
      "headerHex": "01 03",
      "payloadText": "00 00 00 02",
      "checksumAlgorithm": "crc16-modbus",
      "readAfterMs": 200
    }
  }
  ```

## 4. 安全护栏与硬件约定（必须遵守）

- **刷写/擦除前备份**：修改未知开发板、`nvs` 或 `otadata` 前，先通过 `read_partitions` 获取精确偏移与大小，并用 `dump_flash` 备份；未经用户明确授权，绝不覆盖 `0x0` (Bootloader) 与 `0x8000` (分区表)，全片擦除必须同时传 `eraseAll: true` 与 `confirm: true`（或 `confirmEraseAll: true`）。
- **租约与锁冲突**：Android 端通过独占租约保证同一时间仅有一个刷写/维护任务。若遇 `DEVICE_LOCKED`，仅在用户明确要求抢占时传 `force: true`（`--force`）。
- **Android 系统弹窗边界**：若 `list_devices` 返回 `hasPermission: false`，**严禁**尝试自动化绕过或自动点击手机系统 USB 弹窗，请提示用户在手机屏幕上手动点选授权后重试。
- **原生 USB 芯片多次写入注意**：对于 `ESP32-C3` / `S3` 等原生 USB-JTAG 芯片，连续刷写多个独立命令时优先传 `afterReset: "no_reset"` 避免中途重枚举，全部写完后再调一次 `reset_device`（`{"mode":"hard_reset"}`）。

## 5. 标准化 CLI 退出码参考

| 退出码 | 含义 |
| :--- | :--- |
| `0` | 执行成功 |
| `2` | 参数、偏移或本地配置错误 |
| `10` | Android 节点不可达或隧道未连接 |
| `11` | Bearer Token 鉴权失败或仅具备 `monitor-only` 只读权限 |
| `20` | 未检测到 ESP32 USB 设备或手机尚未授予 USB 权限 |
| `21` | 目标设备正被其他租约锁定 |
| `30` | 自动复位进入 Bootloader 或 `SYNC` 握手失败 |
| `31` | Flash 写入、擦除或 MD5 校验失败 |
| `32` | 串口期望正则匹配或命令执行超时 |
