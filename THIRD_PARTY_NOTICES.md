# 第三方组件与开源许可声明（Third-Party Notices）

本项目主体源码以 **Apache License 2.0** 发布（见根目录 [LICENSE](LICENSE)），同时集成或链接了以下优秀的开源组件。二次分发二进制产物（如 Android APK 或预编译桌面 CLI）时，请注意遵守各组件对应许可证条款。

---

## 一、 需重点关注的特殊许可证资产（Copyleft 边界提示）

### 1. Espressif `esptool` / `esp-flasher-stub` JSON 资产
- **仓库位置**：`android/app/src/main/assets/stubs/*.json`（覆盖 `esp32` / `esp32s2` / `esp32s3` / `esp32c3` / `esp32c6` / `esp32h2`）
- **上游来源**：Espressif Systems `esptool` (`https://github.com/espressif/esptool`)
- **许可证**：**GPL-2.0-or-later**
- **合规指引**：
  1. 本仓库纯 Kotlin 刷写引擎（`:core:protocol`）通过独立读取上述 Stub JSON 字节码资产并按乐鑫公开 SLIP Bootloader 协议上传至 ESP32 SRAM 执行，主应用代码本身未链接任何 GPL C/Python 源码。
  2. 如果您的商业或闭源衍生发行版需要避免任何 GPL-2.0 传播边界风险，可在打包前移除 `assets/stubs/*.json`（本工具箱已支持自动降级为 ROM Bootloader `--no-stub` 模式烧录），或改为由用户首次运行时按需下载，亦可遵循 GPL-2.0 条款随发行包提供对应 Stub 源码与声明。

---

## 二、 桌面端（Go `cli/`）第三方依赖

| 组件名称 | 用途 | 许可证 |
| :--- | :--- | :--- |
| `github.com/spf13/cobra` | 命令行解析与 Shell 自动补全 | Apache-2.0 |
| `github.com/gorilla/websocket` | 双向串口及任务进度 WebSocket 客户端 | BSD-2-Clause |
| `github.com/charmbracelet/bubbletea` | 纯 Go TUI 状态机框架 | MIT |
| `github.com/charmbracelet/lipgloss` | 终端样式与自适应布局引擎 | MIT |
| `github.com/charmbracelet/bubbles` | TUI 输入框、进度条与视口组件 | MIT |
| `github.com/mattn/go-isatty` | 跨平台交互式终端（TTY）检测 | MIT |

---

## 三、 Android 端（`android/`）第三方依赖

| 组件名称 | 用途 | 许可证 |
| :--- | :--- | :--- |
| `com.github.mik3y:usb-serial-for-android` | Android USB Host 免 Root 串口驱动 | MIT |
| `io.ktor:ktor-server-*` | 嵌入式 HTTP/WebSocket 转接网关服务端 | Apache-2.0 |
| `org.jetbrains.kotlinx:*` | 协程与 `kotlinx.serialization` JSON 编解码 | Apache-2.0 |
| `androidx.*` (Compose / Navigation / DataStore) | Jetpack Material 3 界面与持久化存储 | Apache-2.0 |
| `com.google.zxing:core` | 配对二维码本地纯 Java 矩阵编码 | Apache-2.0 |

---

## 四、 嵌入式隧道二进制引擎（`tunnel-go/` 与 `jniLibs/`）

| 组件名称 | 用途 | 许可证 |
| :--- | :--- | :--- |
| `tailscale.com/tsnet` | 纯用户态 gVisor Tailnet/Headscale 节点接入 | BSD-3-Clause |
| `golang.org/x/crypto` | 纯 Go 反向 SSH 隧道与 Ed25519 密钥校验 | BSD-3-Clause |
| `github.com/cloudflare/cloudflared` (`libcloudflared.so`) | Cloudflare Quick / Named Tunnel 隧道客户端 | Apache-2.0 |
