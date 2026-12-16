# ESP322Android — Android C2C 直连 ESP32 工具箱与跨平台 AI Agent 硬件桥

[![License](https://img.shields.io/badge/License-Apache--2.0-blue.svg)](LICENSE)

免 Root 在主流 Android 手机上通过 **USB-C to USB-C (C2C)** 线缆直连 ESP32 全系列开发板，同时将手机变为**内置加密隧道的远程硬件转接节点**；配套 Windows / Linux / macOS 零依赖桌面客户端 `espbridge`（支持 **CLI**、**Bubble Tea TUI 终端工作台**、中英双语 `i18n`、**14 工具 MCP Server** 与 **7 大桌面 Agent 一键注册**），让开发者与 AI Agent 安全、可靠地远程调试、诊断与烧录 ESP32。

> 架构与接口文档：[docs/architecture.md](docs/architecture.md) · [docs/bridge-api-v1.md](docs/bridge-api-v1.md) · 安全策略：[SECURITY.md](SECURITY.md) · 第三方许可说明：[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)

---

## 核心特性

1. **全系列 ESP32 C2C 刷写与维护（纯 Kotlin 协议栈）**
   * 覆盖 `ESP32`、`ESP32-S2`、`ESP32-S3`、`ESP32-C3`、`ESP32-C6`、`ESP32-H2`，兼容外置串口桥（CP210x / CH34x / CH9102 / FT232）与乐鑫原生 USB-Serial/JTAG。
   * 内置 `esp-flasher-stub` JSON 资产，支持 Zlib 压缩传输、Secure Download Mode 自动降级、ROM `--no-stub` 超 `4 MB` 偏移自动扩容、ESP-IDF `flasher_args.json` 导入及 Bootloader 镜像头修补。
   * 设备维护能力：安全熔丝状态探测、`0x8000` 分区表解析、二次确认单分区擦除与任意区间 Flash 转储。
   * Android 端原生支持中英文即时切换、深浅色外观切换、顶部全局状态栏、插线自动检测连接与自动探测芯片、开机自动续启上次隧道、配对二维码展示、脱敏系统诊断报告、版本更新检查，以及内置「文档与 Agent Skills」离线阅读/一键复制中心。
2. **全软件设置兼容的专业串口终端**
   * 支持 `74880` ~ `2000000` 波特率、数据位/停止位/校验位/流控（RTS-CTS / DTR-DSR / XON-XOFF）、DTR/RTS 实时控制、ANSI/VT100 渲染、5000 行环形缓冲。
   * 内置自定义 HEX 二进制帧构建器（帧头 + Payload + `CRC16-Modbus` / `CRC8` / `XOR` / `SUM8` + 帧尾）、快捷指令与定时发送。
3. **跨平台桌面端 `espbridge`：CLI + Bubble Tea TUI + i18n + 自更新**
   * 单文件零 CGO 二进制，全面支持 Windows (`amd64`)、Linux (`amd64`/`arm64`)、macOS (`amd64`/`arm64`)。
   * **交互式 TUI 工作台（`espbridge tui`）**：节点管理、双向实时着色串口、固件刷写台（带二次确认）与分区维护四大面板，支持鼠标点选/滚轮与 `L` 键中英文热切换。
   * **全链路运维工具**：`espbridge doctor` 一键全检排障、`espbridge update` 基于 `SHA256SUMS.txt` 验签自更新、`espbridge completion` 生成 Shell 自动补全、`espbridge lang` 持久化切换 `zh-CN` / `en-US`。
4. **双端 AI Agent 与 Android 本机生态（MCP + Termux 离线 CLI + 串口桥）**
   * **桌面端 MCP 服务端（14 工具）**：同时支持 `stdio` 与 `--http`（Streamable HTTP，含本地 `Origin`/`Host` 防 DNS Rebinding 校验与可选 Bearer 鉴权）：
     - **14 个带行为注解（`ToolAnnotations`）的工具**：`list_nodes`、`discover_nodes`、`node_status`、`list_devices`、`probe_chip`、`read_partitions`、`read_serial_until`、`dump_flash`、`send_serial_frame`、`reset_device`、`flash_bins`、`flash_idf_build`、`erase_flash`（全片擦除强制二次确认标志），以及闭环神器 **`flash_and_monitor`**。
     - **3 个 Resources**：`espbridge://nodes`（Token 脱敏）、`espbridge://devices`、`espbridge://device/partitions`。
     - **3 个 Prompts**：`flash-and-debug`、`diagnose-boot-crash`、`backup-partition`。
   * **Android 原生内置 `/mcp`（10 工具）**：同机 DSH Go、Termux、proot Linux 容器与远程 HTTP Agent 可免 Root 直接接入 `http://127.0.0.1:48321/mcp`（或远程隧道 `/mcp`）；`flash_blobs` 支持 `regions[].dataBase64` 直传刷写，`dump_flash` 内联返回 Base64，彻底绕开 Android 跨应用存储路径限制。
   * **Android 离线原生 CLI 分发与串口桥**：APK 内嵌静态 `linux/arm64` `espbridge`（`/v1/cli/binary` & `/v1/cli/install.sh`），支持 Termux 一条命令离线部署并绑定 `local` 本机通道；内置 `espbridge serial-bridge` 可同时暴露 RFC 2217 TCP 服务与无 Root `/dev/ptmx` PTY 虚拟串口（支持 `esptool.py` / `idf.py` / `picocom`）。
   * **一键注册到主流 Agent**：`espbridge agent install <antigravity|claude-code|cursor|codex|gemini-cli|vscode|windsurf|all>` 自动写入配置（带 `.bak` 备份）与跨 Agent 通用 `SKILL.md`；支持 `espbridge agent export --format <mcp-json|openai-tools|anthropic-tools|skill>`。
5. **免装独立 App 的 6 大直连与加密隧道**
   * **本机回环 `local`**、**ADB 端口转发**、**LAN TLS 1.3 + mDNS**（SHA-256 指纹 Pinning）、**内置 Tailnet / Headscale (`tsnet`)**、**内置 Cloudflare Tunnel (`cloudflared`)** 与 **内置反向 SSH 隧道**，并在客户端与手机端自动优先本地/故障切换远程。

---

## Monorepo 目录结构

```text
ESP322Android/
├── android/                  # Android 多模块 Gradle 工程 (:app, :core:protocol/usb/terminal/bridge/tunnel)
├── tunnel-go/                # Go 嵌入式加密隧道守护引擎 (tsnet + 反向 SSH + DNS 代理 -> libtunneld.so)
├── cli/                      # Go 桌面端 CLI、Bubble Tea TUI、MCP Server 与 Agent 安装器
├── agent-integrations/       # 自包含 Antigravity 官方插件模板 (含 skills/espbridge 与 mcp_config.json)
├── .agents/skills/espbridge/ # 工作区级跨 Agent 发现技能 (SKILL.md)
├── .github/workflows/        # CI 自动化测试与 Tag 跨平台 Release 流水线
├── scripts/                  # build_all.ps1 / build_all.sh / build_tunnel_bins.ps1 构建脚本
├── docs/                     # architecture.md 架构文档 & bridge-api-v1.md 协议规范
├── LICENSE                   # Apache License 2.0
├── THIRD_PARTY_NOTICES.md    # 第三方开源组件与 Stub GPL-2.0 合规声明
└── SECURITY.md               # 安全架构与漏洞私密披露指南
```

---

## 快速安装与构建

### 1. 桌面端一键安装（免编译、自动校验 SHA-256）

* **Windows (PowerShell)**：
  ```powershell
  irm https://raw.githubusercontent.com/DaLongZhuaZi/ESP322Android/main/scripts/install.ps1 | iex
  ```
* **Windows (Scoop)**：
  ```powershell
  scoop bucket add espbridge https://github.com/DaLongZhuaZi/ESP322Android
  scoop install espbridge
  ```
* **Linux / macOS**：
  ```bash
  curl -fsSL https://raw.githubusercontent.com/DaLongZhuaZi/ESP322Android/main/scripts/install.sh | sh
  ```
* **AI Agent / MCP 零预装通道（npm / npx，需 Node.js >= 18）**：
  ```json
  {
    "mcpServers": {
      "espbridge": {
        "command": "npx",
        "args": ["-y", "@dalongzhuazi/espbridge", "mcp"]
      }
    }
  }
  ```
* **Go 开发者源码安装**：
  ```bash
  go install github.com/DaLongZhuaZi/ESP322Android/cli/cmd/espbridge@latest
  ```

### 2. Android 端 APK 安装

从 [GitHub Releases](https://github.com/DaLongZhuaZi/ESP322Android/releases) 下载对应版本的 APK 并安装：
```bash
adb install -r esp32-toolkit-release.apk   # 或未签名测试版 esp32-toolkit-debug.apk
```
> **CI 正式签名说明**：在仓库 `Settings -> Secrets and variables -> Actions` 中配置 `ANDROID_KEYSTORE_BASE64`、`ANDROID_KEYSTORE_PASSWORD`、`ANDROID_KEY_ALIAS`、`ANDROID_KEY_PASSWORD` 后，发布流水线将自动启用 R8 混淆裁剪并产出正式签名 Release APK；配置 `NPM_TOKEN` 将同步自动发布 `@dalongzhuazi/espbridge`。

### 3. 本地源码全量构建
```powershell
# Windows (生成 5 平台 CLI + Android APK + SHA256SUMS.txt 至 dist/)
.\scripts\build_all.ps1
```
```bash
# Linux / macOS
./scripts/build_all.sh
# 或使用 Makefile
make all
```

---

## 桌面端 `espbridge` 速查

### 1. 节点配对与连通诊断
```bash
# 扫描本地 ADB 设备与局域网 mDNS 节点
espbridge discover --json

# 扫码或粘贴手机端配对 URI（自动存储多通道端点与 TLS 指纹）
espbridge pair "espbridge://pair?v=1&..." --name my-phone

# 运行一站式环境体检（ADB / mDNS / 节点健康 / USB 权限 / Agent 注册）
espbridge doctor

# 启动交互式 TUI 终端工作台（支持中英文热切换与鼠标）
espbridge tui
```

### 2. ESP-IDF 刷写、擦除与闭环监听
```bash
espbridge flash --idf-build ./build --baud 921600 --verify --ndjson
espbridge monitor --baud 115200 --timeout 15s --until-regex "WiFi connected|Guru Meditation" --json
espbridge erase --partition nvs --json
```

### 3. 一键接入桌面 AI Agent（无需手写 JSON）
```bash
# 自动注册到指定 Agent（支持 antigravity/claude-code/cursor/codex/gemini-cli/vscode/windsurf/all）
espbridge agent install antigravity

# 查看全部 Agent 接入状态
espbridge agent status

# 启动 MCP Streamable HTTP（带 Origin 安全守卫，可配 ESPBRIDGE_MCP_TOKEN）
espbridge mcp --http 127.0.0.1:48329
```

如需手动配置 MCP（请使用实际的 `espbridge` 可执行文件路径）：
```json
{
  "mcpServers": {
    "espbridge": {
      "command": "espbridge",
      "args": ["mcp"]
    }
  }
}
```

### 4. Android 本机 Termux / 虚拟串口桥（`local` / `serial-bridge`）
```bash
# Termux 内从本机网关离线安装原生 arm64 espbridge 并自动完成 pair-local 绑定
curl -fsSL -H "Authorization: Bearer <TOKEN>" http://127.0.0.1:48321/v1/cli/install.sh | sh

# 免配置文件环境变量直连本机网关
ESPBRIDGE_TOKEN=<TOKEN> espbridge --via local info --json

# 暴露无 Root PTY 虚拟串口与 RFC 2217 服务给 esptool.py / idf.py / picocom
espbridge serial-bridge --pty ~/ttyESP0 --rfc2217 127.0.0.1:4000
```

### 5. 更新与语言切换
```bash
espbridge lang en-US          # 切换并保存显示语言 (zh-CN / en-US)
espbridge update --check      # 检查最新版本并验证 SHA-256
espbridge completion zsh      # 生成 Shell 自动补全脚本
```

---

## 常见问题排查（C2C 硬件与国产 ROM）

* **插线无反应**：确认非纯充电 C2C 线，或开发板 Type-C 口是否缺失 $5.1\text{ k}\Omega$ CC1/CC2 下拉电阻（可用 A-to-C 线 + OTG 转接头验证）。
* **OPPO / vivo / 一加 / Realme**：系统默认关闭 OTG 且 10 分钟空闲自动关断，可在 App「连接与诊断」页一键跳转系统设置开启。
* **ESP32-S3 / C3 原生 USB 无日志输出**：在「终端」页或 `espbridge tui` 中开启 **DTR** 信号。
* **后台隧道被杀**：前往 App「设置」页打开系统电池优化白名单。

---

## 开源许可与合规提示

本项目自有代码采用 [Apache License 2.0](LICENSE) 开源；嵌入的乐鑫官方 `esptool` Flasher Stub JSON 资产涉及 `GPL-2.0-or-later` 许可边界，二次分发前请务必阅读 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。欢迎通过 [CONTRIBUTING.md](CONTRIBUTING.md) 参与贡献。
