---
name: espbridge
description: >-
  Control, monitor serial logs, inspect/erase partitions, and flash ESP32 boards
  (ESP32/S2/S3/C3/C6/H2) remotely via an Android USB-OTG (C2C) bridge node.
  通过 Android USB-OTG (C2C) 转接节点远程操控、串口监控、分区维护与刷写 ESP32 开发板。
  Activate when the user wants to probe an ESP32 chip, read or send serial logs/HEX frames,
  read/dump/erase Flash partitions, or flash ESP-IDF / bin firmware.
---

# ESPBridge 硬件操控技能指南 / Hardware Bridge Skill

你正在操作 `espbridge`——一个将 Android 手机作为 USB-C 转接节点（支持 ADB / LAN TLS 1.3 / Tailnet / Cloudflared / 反向 SSH）来控制、监听和烧录 ESP32 系列芯片的跨平台硬件桥接工具。

## 1. 调用优先级（MCP 优先，CLI 回退）

1. **优先调用 MCP 工具**（若环境已挂载 `espbridge` MCP Server）：
   - 节点与只读感知：`list_nodes` → `discover_nodes` → `node_status` → `list_devices` → `probe_chip` → `read_partitions`
   - 串口收发：`read_serial_until`、`send_serial_frame`（支持文本与 `xor`/`sum8`/`crc8`/`crc16-modbus` HEX 校验帧）
   - **闭环调试首选 `flash_and_monitor`**：单次调用即可刷写 `buildDir` 或 `files`、执行复位并自动抓取启动串口日志，避免多轮轮询。
   - 转储与写擦：`dump_flash`、`flash_idf_build`、`flash_bins`、`erase_flash`、`reset_device`
   - 遇到节点/环境异常：建议用户在终端运行 `espbridge doctor --json` 一键诊断全部链路。
2. **回退使用结构化 CLI**（若当前 Agent 未配置 MCP，则通过终端调用 `espbridge`）：
   - 一律追加 `--json`（最终结果）或 `--ndjson`（实时进度与串口流）解析输出，使用标准化退出码判断错误。
   - 常用通道切换：`--via auto`（自动按 `lan -> tailnet -> cloudflared -> ssh -> adb` 择优），本地调试可用 `--via adb` 或 `--via lan`。

## 2. 高频 MCP 调用示例（JSON-RPC 参数参考）

- **探测设备并读取分区**：
  `{"name": "probe_chip", "arguments": {}}` / `{"name": "read_partitions", "arguments": {}}`
- **一键刷写 ESP-IDF 并自动捕获启动日志**：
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
- **安全备份特定分区（如 `otadata`）**：
  `{"name": "dump_flash", "arguments": {"offset": "0x410000", "size": "0x2000", "outputPath": "./otadata_backup.bin"}}`

## 3. 安全护栏与硬件约定（必须遵守）

- **刷写/擦除前备份**：修改未知开发板、`nvs` 或 `otadata` 前，先通过 `read_partitions` 获取精确偏移与大小，并用 `dump_flash` 备份到本地；未经用户明确授权，绝不覆盖 `0x0` (Bootloader) 与 `0x8000` (分区表)，全片擦除必须同时传 `eraseAll: true` 与 `confirmEraseAll: true`。
- **租约与锁冲突**：Android 端通过独占租约保证同一时间仅有一个刷写/维护任务。若遇 `DEVICE_LOCKED`，仅在用户明确要求抢占时传 `force: true`（`--force`）。
- **Android 系统弹窗边界**：若 `list_devices` 返回 `hasPermission: false`，**严禁**尝试自动化绕过或自动点击手机系统 USB 弹窗，请提示用户在手机屏幕上手动点选授权后重试。
- **原生 USB 芯片多次写入注意**：对于 `ESP32-C3` / `S3` 等原生 USB-JTAG 芯片，连续刷写多个独立命令时优先传 `afterReset: "no_reset"` 避免中途重枚举，全部写完后再调一次 `reset_device`（`{"mode":"hard_reset"}`）。

## 4. 标准化 CLI 退出码参考

| 退出码 | 含义 |
| :--- | :--- |
| `0` | 执行成功 |
| `2` | 参数、偏移或本地配置错误 |
| `10` | Android 节点不可达或隧道未连接 |
| `11` | Token 鉴权失败或仅具备 `monitor-only` 只读权限 |
| `20` | 未检测到 ESP32 USB 设备或手机尚未授予 USB 权限 |
| `21` | 目标设备正被其他租约锁定 |
| `30` | 自动复位进入 Bootloader 或 `SYNC` 握手失败 |
| `31` | Flash 写入、擦除或 MD5 校验失败 |
| `32` | 串口期望正则匹配或命令执行超时 |
