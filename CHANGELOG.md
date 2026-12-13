# 更新日志（Changelog）

本项目遵循语义化版本规范（Semantic Versioning）。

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
