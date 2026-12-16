# 更新日志（Changelog）

本项目遵循语义化版本规范（Semantic Versioning）。

---

## [0.4.0-alpha] - 2026-12-16

### 新增与完善（Added）
- **Android 原生内置 MCP 与抗挂死会话治理**：
  - Android 端内置 `/mcp` Streamable HTTP（Model Context Protocol，模型上下文协议）服务，暴露 **10 个硬件工具**、**3 个资源**与 **2 个 Prompts**，支持本机持久 Token 鉴权。
  - 隧道页新增「本机 MCP」双分页抽屉：**本地 Agent** 分页直接生成带鉴权与调用指引的提示词，**Termux** 分页展示 `espbridge` 离线安装与参数用法。
  - 加固 MCP 会话生命周期：支持签发 `Mcp-Session-Id`、`DELETE /mcp` 主动取消在途硬件操作并立即释放租约、`202` 响应显式返回 `Content-Length: 0`、全量硬件调用超时护栏与 Ktor CIO 空闲连接自动回收，防止异常断连后端口挂死。
- **Termux / Linux 离线 CLI 分发与通用串口桥**：
  - APK 内置静态编译的 `arm64-v8a` 版 `libespbridge.so`，通过 `/v1/cli/binary` 与 `/v1/cli/install.sh` 支持 Termux 及同机 Linux 容器完全离线一键安装 `espbridge`。
  - 新增 `local` 本机回环通道与 `pair-local` 免手工配对流程。
  - 新增跨平台 `espbridge serial-bridge`（RFC 2217 网络串口 + Linux/Termux 无 Root PTY 虚拟串口），配备 Bubble Tea 全屏交互控制台（实时串口收发日志与退出提示）及全 CLI 中英双语 `i18n`。
- **全页面极简 UI/UX 重构与自动化联动**：
  - 重构隧道、连接、刷写、终端与设置页信息架构，状态标识更直观；已配置过的隧道重新打开编辑面板时正确回显历史配置。
  - 连接页在检测到 USB 设备后自动连接（多设备时弹窗询问）；刷写页在设备就绪后自动探测芯片；App 启动后自动恢复上次成功的隧道（首次启动默认开启本地隧道）。
  - 完成 Tailnet / Cloudflare 免配置与反向 SSH 联调修复，支持本地/远程通道自动切换与手机端联动。
- **内置离线文档与 Skills 阅读器及滑动性能优化**：
  - 新增「文档与 Skills」页面（`Agent Skill`、`本机 MCP`、`Termux`、`API 规范` 4 分区），支持一键代入本机 Token、原文/排版视图切换与代码片段复制。
  - 重构 `DocsScreen` 渲染管线（隔离无关状态订阅、后台异步预构建 `AnnotatedString`、按行虚拟化长表格、移除列表内逐项 `SelectionContainer`），真机实测滑动 `Janky frames` 从 `6.74%` 降至 `0.10%`（99th 帧耗时 `109ms -> 17ms`）。

---

## [0.3.0-alpha] - 2026-12-14

### 新增与完善（Added）
- **开源治理与工程基线**：新增 `LICENSE` (Apache-2.0)、`THIRD_PARTY_NOTICES.md`、`SECURITY.md`、`CONTRIBUTING.md`、`Makefile`、`.github/workflows/ci.yml` 与 `release.yml`；归档架构设计书至 `docs/architecture.md`，补全 5 平台（Windows / Linux / macOS）构建脚本。
- **Android 端全面升级**：
  - 全页面中英文双语即时切换（`跟随系统 / 简体中文 / English`）与外观主题切换（`跟随系统 / 浅色 / 深色`）。
  - 顶部全局状态摘要条 + 一键直达连接/隧道页 + 全局 `Snackbar` 反馈提示。
  - 「隧道」页新增高清配对二维码（基于 ZXing）直观展示，配合一键复制 URI。
  - 「设置」页默认折叠高级复位时序参数；新增版本检查更新、脱敏系统诊断报告复制与开源许可声明弹窗。
  - 补全 `:core:usb`、`:core:tunnel`、`:app` 单元测试并清理历史占位死代码。
- **桌面端 TUI、i18n 与运维能力**：
  - 新增纯 Go Bubble Tea 工作台（`espbridge tui`）：涵盖节点设备、实时双向串口、固件刷写台与分区维护四大面板，支持鼠标点选/滚轮、刷写前二次确认弹窗、编辑态快捷键提示及 `L` 键中英文热切换。
  - 全局 `--lang (zh-CN|en-US)` 与 `espbridge lang` 持久化配置，双语词典全覆盖并修复 `PrintLine` 二次格式化隐患。
  - 新增 `espbridge doctor`（全链路体检）、`espbridge update`（基于 Release `SHA256SUMS.txt` 验签自更新）与 `espbridge completion`（Shell 自动补全）。
- **多 Agent 生态深度集成**：
  - MCP Server 升级至 **14 个工具**（新增 `list_nodes`、`discover_nodes`、`node_status`、`dump_flash`、`erase_flash`、`flash_and_monitor`）、完整 `ToolAnnotations`、3 个 `Resources`（`espbridge://nodes` Token 脱敏）与 3 个 `Prompts`。
  - 支持 `--http` 启动 **Streamable HTTP**（`/mcp` + `/health`），强制本地 `Origin`/`Host` 安全校验防 DNS Rebinding 与可选 Bearer 鉴权。
  - 新增 `espbridge agent install/uninstall/status/export`，支持 `antigravity`、`claude-code`、`cursor`、`codex`、`gemini-cli`、`vscode`、`windsurf` 与 `all`，并自包含打包 Antigravity 插件与跨 Agent `SKILL.md`。

### 修复（Fixed）
- 修复 `--no-stub` 在默认 `--flash-size detect` 下写入超过 `4 MB` 偏移时未调用 `spiSetParams` 报错 `0x06` 的问题。
- 修复 MCP `flash_bins` 未路由与 `FlashOptions` 枚举大小写不一致导致的 `400` 校验错误。

---

## [0.2.0-alpha] - 2026-12-13
- 完成 USB 异步预挂读队列泵（`readQueue(32)`）、`android_dns_init` 解决 Android 无 `/etc/resolv.conf` 导致 `cloudflared` 域名解析失败问题、LAN TLS 1.3 + mDNS 发现及 ESP32-C3 真机全栈联调。

## [0.1.0-alpha] - 2026-12-12
- 初始版本：Android C2C 协议栈、串口终端、Ktor 转接网关与 Go 桌面端 CLI 基础架构。
