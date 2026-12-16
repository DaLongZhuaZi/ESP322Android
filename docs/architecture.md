# Android C2C 直连 ESP32 硬件转接节点与桌面 Agent CLI 架构规格书（v3.0）

> **文档说明**：本文档为项目升级后的正式系统架构规格书（Spec v3.0），面向后续编码研发、跨端协议对齐与工程初始化。在 v2.0 纯 Kotlin 烧录与通信底座基础上，全面纳入**深度软件设置兼容**、**Android 远程硬件转接网关（Hardware Bridge）**、**跨平台桌面 Agent CLI（`espbridge`）**以及**内置加密隧道与私有网络接入**方案，所有技术选型、接口规范与合规红线均已锁定。

---

## 1. 项目定位与已锁定的核心架构决策

构建一套免 Root、跨端协同的软硬件系统：**Android C2C 直连 ESP32 全能工具箱 + 内置加密隧道的无线/远程硬件转接节点 + 面向桌面端 AI Agent 的零依赖跨平台 CLI 客户端**。手机端既可独立完成本地刷写与调试，也可作为“硬件转接器”将连接的 ESP32 设备安全暴露给 Windows / Linux / macOS 桌面端开发者及 AI Agent 远程操控。

### 核心决策锁定表

| 决策维度 | 最终锁定方案 | 核心理由与工程收益 |
| :--- | :--- | :--- |
| **刷写引擎路线** | **纯 Kotlin 实现 SLIP + ROM/Stub 压缩刷写** | 内置官方 `esp-flasher-stub`（烧录桩程序）JSON 资产，零 NDK/JNI 烧录维护成本；原生适配 Kotlin Coroutines（协程）取消与原生 USB 重枚举续接。 |
| **目标硬件范围** | **全系列 ESP32（ESP32 / S2 / S3 / C3 / C6 / H2）** | 同时覆盖外置 USB-UART 桥接芯片（CP210x / CH34x / CH9102 / FT232 等）与乐鑫原生 USB-Serial/JTAG / USB-OTG CDC（通信设备类）。 |
| **深度软件兼容** | **`esptool` 全量参数 + `flasher_args.json` + 全功能串口配置** | 支持 ESP-IDF 构建产物一键解析、Bootloader 镜像头参数修补、设备维护工具及全量串口物理/流控/ANSI/独立 DTR-RTS 控制。 |
| **桌面 / 本机 Agent 入口** | **Go 单文件跨平台 CLI + 原生 Android `/mcp`** | Windows / Linux / macOS 与 Termux 零外部依赖；CLI 支持 `--json` / `--ndjson`、`serial-bridge`（RFC 2217 + PTY）及 `espbridge mcp`；Android 网关同时直接开放 Streamable HTTP `/mcp` 与 `/v1/cli/*` 离线分发。 |
| **内置加密隧道** | **全套内置，免装独立 Tailscale App，默认主攻 `arm64-v8a`** | 集成 `tsnet`（Tailscale 官方 Tailnet + 自建 Headscale 私有网络，纯用户态不占 VPN 槽位）、`cloudflared`（命名/临时隧道）、LAN TLS/mDNS、ADB 端口转发及反向 SSH；原生库主攻 `arm64-v8a` 控制 APK 体积。 |
| **零信任安全模型** | **配对 Token + 证书 Pinning + 权限分级 + 租赁锁** | 首次配对签发 256-bit Bearer Token（不记名令牌）与自签名 TLS 指纹钉扎；支持只读/刷写权限隔离与设备独占租约。 |
| **研发环境基线** | **JDK 21 / SDK 35 / NDK 28.2 / Go 1.27.4 / ADB** | 实测本机环境：JDK `OpenJDK 21.0.8`（`F:\AndroidStudio\jbr`）、Android SDK `D:\Android\Sdk`（`android-34/35/36`、`build-tools 35.0.0/36.0.0`）、Go `1.27.4`、ADB 就绪；Android 设定 `minSdk = 24`、`compileSdk = 35`、`targetSdk = 35`。 |

---

## 2. 全栈技术选型与依赖基线

### 2.1 Android App 技术栈（Kotlin）
* **构建系统**：Gradle Kotlin DSL (`build.gradle.kts`) + Version Catalog (`gradle/libs.versions.toml`) + AGP（Android Gradle Plugin）8.x + Kotlin 2.x。
* **UI 与状态管理**：Jetpack Compose (Material 3) + Navigation Compose + Kotlin Coroutines + `StateFlow` / `SharedFlow`。
* **USB 串口驱动**：`com.github.mik3y:usb-serial-for-android:v3.12.0`（JitPack），搭配自定义 `ProbeTable`（探测表）。
* **序列化与持久化**：`kotlinx.serialization`（解析 Stub JSON、ESP-IDF `flasher_args.json` 及远程 API 载荷）+ Jetpack DataStore Preferences。
* **嵌入式远控服务与本地发现**：**Ktor Server CIO**（轻量级纯 Kotlin 异步 HTTP/WebSocket 引擎，仅绑定本地环回或 TLS 端口）+ Android `NsdManager`（mDNS 局域网服务广播）。
* **压缩与校验**：Android/JDK 内置 `java.util.zip.Deflater` 与 `java.security.MessageDigest`（支持 MD5 与 SHA-256）。
* **依赖管理**：轻量级手动依赖容器 `AppContainer`，保持低构建开销与清晰接口替换能力。

### 2.2 Android 嵌入式隧道引擎（Go -> AAR / `jniLibs`）
* **`tunnel-go`（AAR 静态绑定库）**：基于 `tailscale.com/tsnet`（gVisor 纯用户态网络栈）、`golang.org/x/crypto/ssh`（反向 SSH 客户端）及自定义 Android 沙箱 DNS 转发代理，使用 `gomobile bind -target=android/arm64` 编译导出 `tunnel-core.aar` 供 Android `:core:tunnel` 调用。
* **`cloudflared`（独立可执行原语托管）**：将官方 Linux `arm64` 编译产物重命名为 `libcloudflared.so`，放入 `android/app/src/main/jniLibs/arm64-v8a/`，配合 `useLegacyPackaging = true` 与 `android:extractNativeLibs="true"` 解包至只读可执行目录运行，完全合法满足 Android 10+ W^X（写异或执行）安全策略。

### 2.3 桌面端 CLI 客户端（Go 单二进制 `espbridge`）
* **语言与框架**：Go 1.27+、`spf13/cobra`（多级子命令树）。
* **网络与流式传输**：标准库 `net/http` + `crypto/tls`（自定义 SHA-256 证书指纹校验器）、WebSocket 客户端（如 `nhooyr.io/websocket` 或 `gorilla/websocket`）及跨平台 mDNS 发现库。
* **Agent 适配层**：全局 `--json` / `--ndjson`（逐行 JSON 流）输出渲染器、标准化退出码枚举、以及基于标准输入输出（stdio）的极薄 `espbridge mcp` 子命令适配器。

---

## 3. Monorepo 全景架构与目录规划

### 3.1 端到端系统拓扑图

```text
+-----------------------------------------------------------------------------+
|                    桌面端 (Windows / Linux / macOS)                           |
|   [AI Agent / 脚本 / 开发者]  <--->  [espbridge CLI] (含 --json / stdio MCP)   |
+-------------------------------------+---------------------------------------+
                                      |  REST + WebSocket + Bearer Token + TLS
        +-----------------------------+-----------------------------+
        |             |               |             |               |
   [ADB Forward]  [LAN TLS]    [Tailnet/Headscale] [Cloudflared] [反向 SSH]
    (USB/无线)    (mDNS直连)    (tsnet 端到端加密)  (ZeroTrust)  (自有跳板机)
        |             |               |             |               |
        +-----------------------------+-----------------------------+
                                      v
+-----------------------------------------------------------------------------+
|                Android 设备 (免 Root 硬件转接节点 / 本地工作台)                 |
|                                                                             |
|  [:core:tunnel]  统一加密接入层 (Ingress Adapters) + tunnel-core.aar / .so     |
|        |  转发至 127.0.0.1                                                    |
|        v                                                                    |
|  [:core:bridge]  Ktor CIO 网关 + 零信任鉴权 + 设备租赁锁 + SHA256 固件缓存        |
|        |                                                                    |
|        +------------------------+------------------------+                  |
|        v                        v                        v                  |
|  [:core:protocol]         [:core:terminal]         [:app UI & FGS]          |
|  (纯 Kotlin 烧录引擎)      (环形缓冲/ANSI/CRC帧)     (本地交互与双模式前台保活)   |
|        +------------------------+------------------------+                  |
|                                 |  独占互斥 I/O 调度                           |
|                                 v                                           |
|                           [:core:usb]                                       |
|           (usb-serial-for-android / 3套复位策略 / 原生USB重枚举续接)           |
+---------------------------------+-------------------------------------------+
                                  |  USB-C to USB-C (C2C) 线缆
                                  v
+-----------------------------------------------------------------------------+
|                ESP32 全系列目标板 (ESP32 / S2 / S3 / C3 / C6 / H2)             |
+-----------------------------------------------------------------------------+
```

### 3.2 Monorepo 目录结构

```text
ESP322Android/
├── android_c2c_esp32_app.md              # 本文档：v3.0 正式系统架构规格书
├── docs/                                 # 远控 OpenAPI / WS 事件规范与配对 URI 规范
├── tunnel-go/                            # [Go 模块] 嵌入式隧道引擎，产出 tunnel-core.aar
│   ├── go.mod
│   ├── tsnet/                            # tsnet 封装（Tailscale & Headscale 自定义 ControlURL）
│   ├── sshrev/                           # 反向 SSH 隧道与断线重连管理
│   ├── dnsproxy/                         # Android 沙箱本地 DNS 转发代理（服务 tsnet/cloudflared）
│   └── tlsutil/                          # 自签名 ECDSA 证书与指纹生成
├── cli/                                  # [Go 模块] 桌面端跨平台单文件 CLI（espbridge）
│   ├── go.mod
│   ├── cmd/                              # cobra 命令树（discover/pair/flash/monitor/send/mcp...）
│   ├── internal/
│   │   ├── client/                       # REST + WebSocket 客户端与 TLS 指纹校验（含串口 DTR/RTS/波特率控制）
│   │   ├── transport/                    # 多通道自动路由器（local / ADB / LAN / Tailnet / CF / SSH）
│   │   ├── serialbridge/                 # RFC 2217 (Telnet Option 44) 与 Linux/Android PTY 伪终端串口桥
│   │   ├── idf/                          # ESP-IDF flasher_args.json 解析与分片上传器
│   │   └── mcp/                          # Streamable HTTP 与 stdio MCP Server 映射层
└── android/                              # [Android Gradle 多模块工程根目录]
    ├── gradle/libs.versions.toml
    ├── settings.gradle.kts               # :app, :core:protocol, :core:usb, :core:terminal, :core:bridge, :core:tunnel
    ├── build.gradle.kts
    ├── core/
    │   ├── protocol/                     # [纯 Kotlin/JVM] 零 Android 依赖：SLIP、芯片表、Stub、镜像头修补、状态机
    │   ├── usb/                          # [Android Lib] 热插拔、ProbeTable、显式授权、3套复位、重枚举续接
    │   ├── terminal/                     # [Kotlin/Android] 环形缓冲、50ms节流、ANSI着色/剥离、二进制帧+CRC
    │   ├── bridge/                       # [Android Lib] Ktor CIO 网关、SHA256 固件仓、租赁锁、配对与 Token 管理
    │   └── tunnel/                       # [Android Lib] 封装 tunnel-core.aar、libcloudflared.so 托管与 NsdManager
    └── app/                              # [Android App] Compose 5 大页面、AppContainer、BridgeDaemonService
        └── src/main/
            ├── AndroidManifest.xml
            ├── assets/docs/              # 内置 SKILL.md、本机 MCP、Termux 与 API v1 离线文档资产
            ├── assets/stubs/             # esp32*.json 官方 Stub 资产
            ├── jniLibs/arm64-v8a/        # libtunneld.so、libcloudflared.so 与离线分发 libespbridge.so
            └── res/xml/device_filter.xml # 十进制 VID/PID 自动唤醒表
```

---

## 4. Android 端深度软件设置兼容规范

为覆盖开发者的真实工程工作流，Android 端在硬件识别之外必须全面兼容乐鑫生态软件参数与各类串口工具配置：

### 4.1 `esptool` 级全量烧录参数与构建产物兼容
1. **ESP-IDF `flasher_args.json` 一键导入**：支持直接选取或由桌面 CLI 同步 `flasher_args.json`（及 PlatformIO/Arduino 导出目录），自动解析 `extra_esptool_args.chip`、`flash_settings`（`flash_mode`、`flash_freq`、`flash_size`）、`flash_files`（多偏移地址映射表）、`before`、`after` 与 `stub` 参数。
2. **全量核心烧录参数控制**：
   * `flash_mode`：`keep`、`qio`、`qout`、`dio`、`dout`
   * `flash_freq`：`keep`、`80m`、`40m`、`26m`、`20m`
   * `flash_size`：`detect`（自动探测 Flash 容量）、`keep`、`256KB`、`512KB`、`1MB`、`2MB`、`4MB`、`8MB`、`16MB`、`32MB`、`64MB`、`128MB`
   * 复位前后行为：`before`（`default_reset` / `usb_reset` / `no_reset`）、`after`（`hard_reset` / `no_reset` / `no_reset_stub`）
   * 擦除模式：按写区域擦除、全片擦除（`erase-all`）或独立擦除指定区域。
3. **Bootloader 镜像头修补（Image Header Patching）**：当用户将 `flash_mode`、`flash_freq` 或 `flash_size` 设为非 `keep` 且烧录地址匹配芯片的 Bootloader 起始偏移（`0x1000` 或 `0x0`）时，`:core:protocol` 在发送前自动修改映像字节偏移 `0x02`（SPI 模式）与 `0x03`（SPI 容量/频率高四位与低四位），并按乐鑫映像格式重算 XOR 校验和与可选 SHA256 摘要，避免镜像头参数与开发板 SPI Flash 硬件不匹配导致反复重启。
4. **设备软件维护工具集**：
   * 读取芯片 MAC 地址、Flash JEDEC 制造商/容量 ID（`READ_FLASH_ID`）与 `GET_SECURITY_INFO` 安全熔丝状态（Secure Boot、Flash 加密、JTAG 禁用状态）。
   * 读取并可视化解析片内分区表（默认 `0x8000`，魔数 `0xAA50`），支持**一键擦除指定分区**（例如清除 `nvs` 配网信息或切换 `otadata`）。
   * 支持 `READ_FLASH`（`0xD2`）任意起始偏移与长度的 Flash 数据转储（Dump）导出为 `.bin`。

### 4.2 专业串口软件参数与终端配置 Profile
1. **完整物理与流控参数**：
   * 波特率：预设覆盖 `9600`、`74880`（ROM 启动异常日志常见波特率）、`115200`、`230400`、`460800`、`921600`、`1500000`、`2000000` 及任意自定义正整数输入。
   * 数据位：`5` / `6` / `7` / `8`；停止位：`1` / `1.5` / `2`；校验位：`None` / `Odd` / `Even` / `Mark` / `Space`。
   * 软件与硬件流控：`None`、`RTS/CTS`、`DTR/DSR`、`XON/XOFF`。
2. **编码、终端渲染与硬件控制线**：
   * 行尾换行符：`LF (\n)`、`CR (\r)`、`CRLF (\r\n)`、`None`。
   * 字符集与显示：`UTF-8`、`GBK`、`ISO-8859-1`、`HEX`。
   * **ANSI/VT100 彩色转义支持**：精准渲染 ESP-IDF `ESP_LOGE/W/I/D` 彩色终端输出，并支持一键剥离 ANSI 控制符用于纯文本搜索与导出。
   * **独立 DTR / RTS 实时电平开关**：在串口终端工具栏提供独立的 DTR、RTS 拨动开关与当前状态指示（部分 ESP32-S3 / C3 原生 USB-CDC 固件只有在主机拉高 DTR 后才允许向串口输出日志）。
3. **场景配置 Profile（预设方案）**：内置 `ESP-IDF 默认`、`Arduino S3 原生 USB (DTR ON)`、`AT 指令调试`、`二进制/Modbus 协议` 4 套预设，支持用户新建与 JSON 导入导出。

---

## 5. 全系列 ESP32 芯片矩阵与纯 Kotlin 协议栈设计（`:core:protocol`）

### 5.1 全系列 ESP32 芯片支持矩阵

`:core:protocol` **零 `android.*` 依赖**，通过不可变配置表 `EspChipSpec` 驱动芯片差异化逻辑（后续扩展 C2/C5/P4 只需追加表项与对应 Stub JSON）：

| 芯片型号 | CPU 架构 | 识别机制与特征值 | 默认 Bootloader 偏移 | 内置 Stub 文件 | 支持的 USB 传输通道 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **ESP32** | Xtensa LX6 | `READ_REG(0x40001000)` -> Magic `0x00F01D83` | `0x1000` | `esp32.json` | 外置 USB-UART 桥接 |
| **ESP32-S2** | Xtensa LX7 | `READ_REG(0x40001000)` -> Magic `0x000007C6`（兼容 `GET_SECURITY_INFO`） | `0x1000` | `esp32s2.json` | 外置 UART / 原生 USB-OTG |
| **ESP32-S3** | Xtensa LX7 | `GET_SECURITY_INFO`（Chip ID `9`）优先 + Magic 兜底 | `0x0` | `esp32s3.json` | 外置 UART / 原生 USB-Serial-JTAG / USB-OTG |
| **ESP32-C3** | RISC-V | `GET_SECURITY_INFO`（Chip ID `5`）优先 + Magic `0x6921506F` / `0x1B31506F` | `0x0` | `esp32c3.json` | 外置 UART / 原生 USB-Serial-JTAG |
| **ESP32-C6** | RISC-V | `GET_SECURITY_INFO`（Chip ID `13`） | `0x0` | `esp32c6.json` | 外置 UART / 原生 USB-Serial-JTAG |
| **ESP32-H2** | RISC-V | `GET_SECURITY_INFO`（Chip ID `16`） | `0x0` | `esp32h2.json` | 外置 UART / 原生 USB-Serial-JTAG |

### 5.2 两段式芯片识别、SLIP 指令集与增强状态机
* **两段式识别**：先发 `GET_SECURITY_INFO (0x14)` 读取硬件 `Chip_ID` 与安全标志（兼容 Secure Download Mode）；若目标芯片不支持该命令则回退 `READ_REG (0x0A)` 读取 `0x40001000` 处的 `CHIP_DETECT_MAGIC_VALUE`。
* **SLIP（串行线路网际协议）封包**：帧首尾定界符 `0xC0`，载荷中 `0xC0` 转义为 `0xDB 0xDC`，`0xDB` 转义为 `0xDB 0xDD`。
* **核心指令集**：
  * 同步与检测：`SYNC (0x08)`、`READ_REG (0x0A)`、`GET_SECURITY_INFO (0x14)`、`CHANGE_BAUDRATE (0x0F)`
  * Stub 上传：`MEM_BEGIN (0x05)`、`MEM_DATA (0x07)`、`MEM_END (0x06)`
  * Flash 配置与读取：`SPI_ATTACH (0x0D)`、`SPI_SET_PARAMS (0x0B)`、`SPI_FLASH_MD5 (0x13)`、`READ_FLASH (0xD2)`
  * 擦除与烧录：`ERASE_FLASH (0xD0)`、`ERASE_REGION (0xD1)`、`FLASH_DEFL_BEGIN/DATA/END (0x10/0x11/0x12)`、`FLASH_BEGIN/DATA/END (0x02/0x03/0x04)`
* **Stub 模式与降级**：默认加载官方 Stub JSON 启用高速率与 Deflate 压缩烧录；若用户开启 `--no-stub` 或目标芯片处于 Secure Download Mode，自动降级为 ROM 非压缩直写模式。
* **状态机流转**：
  `IDLE -> CONNECTING -> RESETTING_TO_BOOTLOADER -> WAITING_REENUMERATION -> SYNCING -> DETECTING_CHIP -> UPLOADING_STUB -> CHANGING_BAUDRATE -> ATTACHING_FLASH -> ERASING -> FLASHING (0~100%) -> VERIFYING_MD5 -> HARD_RESET -> SUCCESS / CANCELLED / ERROR`

---

## 6. USB 驱动层、复位策略与 Android 14/15 合规规范（`:core:usb`）

### 6.1 `res/xml/device_filter.xml` 十进制 VID/PID 规范表
> **硬性规范**：Android 解析 `device_filter.xml` 中的 `vendor-id` 与 `product-id` **仅接受十进制整数**，直接写 `0x` 十六进制会导致自动唤醒完全失效。

| 芯片厂商 / 系列 | VID（十六进制 / 十进制） | PID（十六进制 / 十进制） | 目标驱动类 |
| :--- | :--- | :--- | :--- |
| **Silicon Labs** (CP2102/2104/2105/2108) | `0x10C4` / **`4292`** | `0xEA60` / **`60000`**, `0xEA70` / **`60016`**, `0xEA71` / **`60017`** | `Cp21xxSerialDriver` |
| **WCH 沁恒** (CH340/341/CH9102/CH343) | `0x1A86` / **`6790`** | `0x7523` / **`29987`**, `0x5523` / **`21795`**, `0x55D4` / **`21972`**, `0x55D3` / **`21971`** | `Ch34xSerialDriver` / `CdcAcmSerialDriver` |
| **FTDI** (FT232R/FT2232/FT231X) | `0x0403` / **`1027`** | `0x6001` / **`24577`**, `0x6010` / **`24592`**, `0x6015` / **`24597`** | `FtdiSerialDriver` |
| **Espressif 乐鑫原生 USB** (S2/S3/C3/C6/H2) | `0x303A` / **`12346`** | `0x1001` / **`4097`** (JTAG/Serial), `0x0002` / **`2`** (S2 ROM), `0x0009` / **`9`** (S3 ROM) | `CdcAcmSerialDriver` |

* **自定义 `ProbeTable`**：显式将 `0x303A:0x1001/0x0002/0x0009` 绑定至 `CdcAcmSerialDriver`，并补充 CH9102 (`0x1A86:0x55D4`)、CH343 (`0x1A86:0x55D3`) 驱动映射。

### 6.2 三套 `ResetStrategy` 与原生 USB 重枚举续接
1. **外置 UART 桥双三极管策略（`default_reset`）**：`DTR=false, RTS=true`（延时可配，默认 `100ms`）-> `DTR=true, RTS=false`（延时可配，默认 `50ms`）-> `DTR=false, RTS=false`。
2. **原生 USB-Serial/JTAG 策略（`usb_reset`）**：`RTS=false, DTR=true`（置位下载标志）-> `RTS=true, DTR=false`（触发片内复位，保持 `50ms`）-> `RTS=false, DTR=false`。
3. **手动按 BOOT 键模式（`no_reset` / 手动引导）**：跳过控制线翻转，引导按住 BOOT 点按 RST 同步握手。
* **`ReenumerationHandler`（原生 USB 重枚举续接）**：监听 ESP32-S2/S3 原生 USB 切入下载模式或硬复位时的总线断连，在 `5000ms` 窗口内自动等待同 `VID (0x303A)` 重新上线、重开或补申请 USB 权限并无缝续接。

### 6.3 Android 14/15 多类型前台服务与权限红线
1. **`AndroidManifest.xml` 必备配置**：
   * `<uses-feature android:name="android.hardware.usb.host" android:required="false" />`
   * 权限：`INTERNET`、`ACCESS_NETWORK_STATE`、`FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_CONNECTED_DEVICE`、`FOREGROUND_SERVICE_DATA_SYNC`、`WAKE_LOCK`、`POST_NOTIFICATIONS`。
   * 服务：`<service android:name=".service.BridgeDaemonService" android:foregroundServiceType="connectedDevice|dataSync" android:exported="false" />`。
2. **动态 FGS 类型校验铁律（防 `SecurityException`）**：
   * 当手机仅启动远程转接与加密隧道待命、尚未插入或授权 USB 设备时，调用 `ServiceCompat.startForeground(...)` **仅传入 `FOREGROUND_SERVICE_TYPE_DATA_SYNC`**；
   * 一旦获得 USB 权限并打开 `UsbDeviceConnection`，动态更新传入 `FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or FOREGROUND_SERVICE_TYPE_DATA_SYNC`；
   * 通知栏常驻“一键急停所有远程连接与刷写”操作按钮。
3. **显式 `PendingIntent` 与 I/O 互斥**：`UsbManager.requestPermission()` 必须传入设置 `setPackage(packageName)` 的显式 `Intent` + `PendingIntent.FLAG_MUTABLE`；本地刷写、本地终端与远程 Bridge 统一由 `UsbSerialTransport` 独占锁调度，不可并发读写同一端口。

---

## 7. Android 硬件转接网关（`:core:bridge`）与远控 API 规范

### 7.1 远控转接核心设计原则
1. **先传后刷（Store-and-Flash）**：桌面端通过内容寻址（SHA-256）将 `.bin` 固件或分片预先上传至 Android 端本地高速缓存并校验 SHA-256；已存在同哈希固件（如多次迭代仅修改 `app.bin`，`bootloader.bin` 未变）可通过 `HEAD /v1/blobs/{sha256}` 秒级跳过上传。真正进入烧录阶段时完全由 Android 本地高速读写 USB，彻底隔离无线网络抖动或隧道断流导致变砖的风险。
2. **设备租赁锁（Device Lease）**：任何桌面端或本地发起的独占操作（刷写、擦除、写串口、复位）必须先申请带 TTL（如 `60s`，支持心跳续约）的设备租约，防止多 Agent 并发写冲突或与手机本地操作打架；支持携带 `force=true` 显式抢占。

### 7.2 REST + WebSocket v1 核心接口规范

所有路由均位于本地 `Ktor CIO` 网关（默认监听 `127.0.0.1:48321`），除 `/v1/health` 外均须校验 `Authorization: Bearer <token>`：

| 方法与路径 | 用途说明 | 所需权限 |
| :--- | :--- | :--- |
| `GET /v1/health` | 健康检查（返回节点状态与 API 版本） | 公开（仅返回非敏感心跳） |
| `GET /v1/node` | 查询转接节点信息（手机型号、电量、OTG/隧道在线状态、活动任务） | `monitor-only`+ |
| `GET /v1/devices` | 列出当前 USB 连接的 ESP32 串口设备（含 `deviceId`、VID/PID、驱动、租约占用者） | `monitor-only`+ |
| `POST /v1/devices/{id}/lease` / `DELETE ...` | 申请、心跳续期或主动释放设备独占租约 | `full-control` |
| `POST /v1/devices/{id}/probe` | 探测芯片型号、MAC、Flash JEDEC ID/容量及 `GET_SECURITY_INFO` | `full-control` |
| `GET /v1/devices/{id}/partitions` | 读取并解析设备 `0x8000` 分区表 | `full-control` |
| `HEAD / PUT /v1/blobs/{sha256}` | 固件 Blob 存在性探测与流式上传（服务端强制校验 SHA-256） | `full-control` |
| `POST /v1/devices/{id}/flash` | 提交多分区刷写任务（引用已上传 `sha256`、目标偏移与全套 `esptool` 参数），返回 `jobId` | `full-control` |
| `GET / DELETE /v1/jobs/{jobId}` | 查询刷写/转储任务最新状态，或安全中止任务 | `full-control` |
| `WS /v1/jobs/{jobId}/events` | 实时推送任务状态机流转、百分比、KB/s 速率与最终 MD5 结果（JSON 帧） | `monitor-only`+ |
| `WS /v1/devices/{id}/serial` | 双向实时串口终端流（支持查询参数配置波特率、流控、DTR/RTS 控制及心跳） | 读：`monitor-only`+ / 写：`full-control` |
| `POST /v1/devices/{id}/reset` | 远程执行 `default_reset` / `usb_reset` / `hard_reset` 或单独切换 DTR/RTS | `full-control` |
| `POST /v1/devices/{id}/erase` | 远程擦除全片或指定分区（如 `nvs`） | `full-control` |
| `POST /v1/devices/{id}/dump` | 远程读取指定区间 Flash 并生成可下载 Blob | `full-control` |

---

## 8. 跨平台桌面端 CLI（`espbridge`）与 Agent 适配规范

### 8.1 Agent-First 设计规范
* **非交互式保证**：所有子命令在缺少必需参数时直接报错退出，绝不进入阻塞等待人工输入的交互式提示；所有长耗时任务均支持 `--timeout` 参数强制收口。
* **机器可读输出**：全局支持 `--json`（单次操作结构化 JSON 结果）与 `--ndjson`（进度事件、串口日志每行一个 JSON 对象），方便桌面端 AI Agent 实时解析状态而无需用正则抓取人类可读文本。
* **标准化退出码**：

| 退出码 | 语义定义 | Agent 推荐处理策略 |
| :--- | :--- | :--- |
| `0` | 执行成功 | 读取 JSON 结果进入下一步 |
| `2` | CLI 参数或配置文件错误 | 修正命令参数后重试 |
| `10` | 目标节点不可达或隧道连接失败 | 触发节点诊断 / 切换备选隧道通道 |
| `11` | Bearer Token 鉴权失败或权限不足 | 提示用户重新配对或授予 `full-control` |
| `20` | Android 端未连接 ESP32 或未授 USB 权限 | 提示检查 C2C 线缆或点击手机端授权弹窗 |
| `21` | 目标设备租约正被其他客户端/本地占用 | 等待释放或显式带 `--force` 抢占 |
| `30` | 进入 Bootloader 复位或 `SYNC` 握手失败 | 切换 `--before` 策略或提示手动 BOOT |
| `31` | 固件写入、擦除或 MD5 校验失败 | 检查供电/降波特率（如 `460800`）后重刷 |
| `32` | 串口期望匹配或任务执行超时 | 根据已收集的日志上下文诊断固件异常 |

### 8.2 核心命令树与典型 Agent 调用示例

1. **发现、配对与多节点路由**：
   * `espbridge discover --json`（自动扫描本机 ADB 设备 + 局域网 mDNS `_espbridge._tcp`）
   * `espbridge pair <espbridge://...> [--name my-phone]`（保存节点多通道端点、TLS 指纹与 Bearer Token 至本地安全配置）
   * `espbridge nodes list|status|use <name>`（连接路由按优先级自动降级：`ADB Forward` -> `LAN TLS` -> `Tailnet/Headscale` -> `Cloudflared` -> `反向 SSH`，也支持 `--via` 强制指定通道）
2. **设备查询与 Flash 维护**：
   * `espbridge devices --json` / `espbridge info --json` / `espbridge partitions --json`
   * `espbridge erase --partition nvs --json` / `espbridge dump-flash --offset 0x10000 --size 0x40000 -o dump.bin`
   * `espbridge reset --mode usb_reset`
3. **固件刷写（原生兼容 ESP-IDF 与自定义参数）**：
   * `espbridge flash --idf-build ./build --baud 921600 --verify --ndjson`（自动读取 `flasher_args.json` 并仅差异上传变更分区）
   * `espbridge flash --chip esp32s3 --flash-mode dio --flash-freq 80m --flash-size 8MB --before usb_reset 0x0 bootloader.bin 0x8000 partition-table.bin 0x10000 app.bin --ndjson`
4. **Agent 专属非阻塞串口闭环调试**：
   * `espbridge monitor --baud 115200 --timeout 15s --until-regex "WiFi connected|Guru Meditation Error" --lines 300 --json`（收集启动日志直到命中成功关键字、崩溃标志或超时即刻返回，绝不无限挂死）
   * `espbridge send --hex "AA550102" --crc crc16-modbus --expect-regex "ACK" --timeout 3s --json`
5. **内置 MCP 桥接子命令**：
   * `espbridge mcp`：作为标准 stdio MCP Server 启动，将 `list_devices`、`probe_chip`、`flash_idf_build`、`flash_bins`、`read_serial_until`、`send_serial_frame`、`erase_partition`、`reset_device` 直接暴露给桌面端 AI IDE / Agent（如 Claude / Cursor / Antigravity），底层完全复用同一套客户端逻辑。

---

## 9. 内置加密隧道与私有网络架构（`:core:tunnel` & `tunnel-go`）

所有远程通信均通过 **Ingress Adapter（加密接入适配器）** 架构实现：Android 本地 `Ktor Bridge` 仅监听 `127.0.0.1:48321`（绝不裸奔暴露 HTTP 到公网），5 类接入通道均强制加密且经过 Bearer Token 鉴权。

### 9.1 内置 Tailnet / Headscale 私有网络（`tsnet` AAR）
* **无独立 App、无 VPN 冲突**：通过 `tunnel-go` 引入 `tailscale.com/tsnet`，运行于 gVisor 纯用户态 `netstack`。**手机端无需安装官方 Tailscale App，不会弹出系统 VPN 授权框，也不占用系统唯一 VPN 槽位**。
* **完整支持官方 Tailscale 与自建 Headscale**：
  * `AuthKey` 静默无头登录或生成浏览器授权 URL 扫码登录；
  * 支持配置自定义 `ControlURL`（如 `https://hs.example.com`）直接加入用户自建 **Headscale** 私有网络；
  * 在 Tailnet 内暴露稳定节点域名（如 `espbridge-pixel8.<tailnet>.ts.net`）及 TLS 端口，直接享受 WireGuard 端到端加密与 Tailscale ACL 访问控制。
* **Android 10+ 沙箱专项适配（必做）**：
  1. 状态持久化路径严格指向 `context.filesDir.resolve("tsnet")`，保存节点私钥与状态。
  2. Kotlin 侧利用 `ConnectivityManager.NetworkCallback` 实时监听手机 Wi-Fi/蜂窝网络切换，获取当前活跃链路的系统 DNS 服务器列表并同步至 `tunnel-go`，注入 Go 全局自定义 `net.Resolver`（辅以可配置的 `1.1.1.1` / `223.5.5.5` 或 DoH 兜底），彻底解决 Android 无 `/etc/resolv.conf` 导致域名解析失败的问题。
  3. 对 Go 运行时在 Android 沙箱下可能触发的 `netlinkrib: permission denied` 异常进行接口监听降级与屏蔽处理，改由 Android 侧事件主动触发 `tsnet` 重连刷新。

### 9.2 内置 Cloudflare Tunnel（`cloudflared`）
* **Android 10+ W^X 合规托管**：以 `jniLibs/arm64-v8a/libcloudflared.so` 打包，由 `:core:tunnel` 通过 `ProcessBuilder` 在 `nativeLibraryDir` 启动，结合 `tunnel-go` 暴露的本地环回 DNS 转发端口解决 Go 二进制在 Android 上直连 `[::1]:53` 解析失败的问题。
* **双模式支持**：
  * **Named Tunnel（私有正式域）**：填入用户自有 Cloudflare Tunnel Token，绑定私有域名（如 `esp32.lab.example.com`），支持与 Cloudflare Access Service Token 叠加保护。
  * **Quick Tunnel（临时应急穿透）**：零配置一键拉起 `*.trycloudflare.com` 临时 HTTPS/WSS 通道；**强制要求启用一次性高强度随机 Bearer Token，并在空闲或关闭界面后自动销毁进程**。

### 9.3 三种本地/自有私有网络直连通道
1. **LAN TLS 1.3 + mDNS/NSD**：本地自动生成 ECDSA P-256 自签名证书并通过 `NsdManager` 广播 `_espbridge._tcp`，配对二维码内嵌证书 SHA-256 指纹供桌面 CLI 做 TLS Pinning，防止局域网中间人劫持。
2. **ADB USB / 无线调试端口转发**：桌面端 `espbridge` 自动检测已连接的 ADB 设备并执行 `adb forward tcp:<local> tcp:48321`，零网络环境依赖、零延迟，最适合开发机旁直连场景。
3. **内置反向 SSH 隧道（自有 VPS / 内网跳板机）**：基于 `tunnel-go` 的 `golang.org/x/crypto/ssh` 实现纯用户态反向端口转发（等价 `ssh -N -R`），无需安装 Termux；支持 Ed25519 私钥认证、服务器主机公钥指纹校验与指数退避断线重连。

### 9.4 零信任双层安全机制
* **配对协议 URI**：手机端生成时效 5 分钟的一次性配对二维码或可复制 URI（格式：`espbridge://pair?v=1&nodeId=...&endpoints=...&certSha256=...&pairCode=...`）。
* **多客户端独立 Token 与权限分级**：CLI 首次交换换取独立签发的 256-bit Bearer Token；Android 端支持按设备分配 `monitor-only`（只看串口和状态）或 `full-control`（允许刷写/擦除/复位），可随时在手机端查看在线会话并一键吊销任意客户端或开启“高危刷写需手机弹窗确认”。

---

## 10. Android UI 交互架构与硬件/系统兜底清单

### 10.1 5 大顶层导航页面（`:app`）
1. **连接与诊断页**：USB 设备状态卡片、实时链路体检（Host 支持/授权/电量预警）、国产 ROM（OPPO/vivo/一加/小米/华为）OTG 设置跳转与降级图文引导、C2C 硬件排查清单。
2. **固件刷写页**：单文件 Merged `.bin` / 多分区 / 一键导入 ESP-IDF `flasher_args.json`；完整 `esptool` 烧录参数、设备维护面板（读芯片信息/分区表/擦除分区/Flash Dump）；刷写状态机与进度控制。
3. **串口终端页**：5000 行 / 2MB 环形缓冲 + `50ms` 节流渲染、ANSI 彩色日志与剥离、完整串口参数与配置 Profile、独立 DTR/RTS 电平开关、自定义二进制帧构建与 CRC 自动计算、SAF 导出。
4. **远程转接与隧道页（新增核心页）**：
   * 转接守护开关（启动 `BridgeDaemonService`）与实时状态横幅；
   * 5 大隧道（Tailnet/Headscale、Cloudflared、LAN TLS、ADB 提示、反向 SSH）独立配置卡片与实时运行状态/公网或私有地址展示；
   * 一键生成配对二维码 / 复制配对 URI；
   * 已授权客户端列表、当前设备租赁锁占用状态与一键吊销/急停控制。
5. **设置页**：默认串口与烧录配置、复位策略与时序微调（EN/GPIO0 毫秒数）、全局安全策略（远程刷写确认、Token 超时、高波特率默认策略）、电池优化白名单引导。

### 10.2 硬件边界与系统兼容兜底清单

| 类别 | 已知限制 | 软件层兜底方案 |
| :--- | :--- | :--- |
| **物理层：CC 下拉电阻缺失** | 部分廉价开发板未焊 $5.1\text{ k}\Omega$ 下拉电阻，C2C 直连无供电无枚举。 | 诊断向导提示改用“USB-A 转 C 线 + OTG 转接头”绕过验证。 |
| **物理层：纯充电 C2C 线** | 缺 D+/D- 数据线，无法枚举串口。 | 诊断向导提供数据线对比排查引导。 |
| **物理层：供电过流瓶颈** | ESP32 峰值电流 $300\text{mA}\sim 500\text{mA}$，手机低电量易断开。 | 低于 15% 电量主动预警，建议断开外设或独立供电。 |
| **系统层：国产 ROM OTG 限制** | OPPO / vivo / 一加等默认关闭 OTG 且 10 分钟自动关闭。 | 一键跳转 OTG 设置页，失败则降级展示图文步骤。 |
| **系统层：长连保活与杀后台** | 远程转接节点常驻运行，国产 ROM 后台限制极严。 | 启动合规范型 `BridgeDaemonService` + `PARTIAL_WAKE_LOCK` + 引导用户将 App 加入“忽略电池优化/允许后台高耗电”白名单。 |

---

## 11. 分阶段研发路线图与验收标准（Phase 0 ~ Phase 6）

### Phase 0：Monorepo 工程底座搭建
* **任务内容**：初始化 `android/`（6 模块 Gradle 配置与 `libs.versions.toml`）、`tunnel-go/` 与 `cli/` 骨架；完成 Android Compose 5 页面导航骨架、`AppContainer` 及 `AndroidManifest.xml` / `device_filter.xml` 基础声明。
* **验收标准**：`./gradlew :app:assembleDebug`、`go build ./...`（`cli` 与 `tunnel-go`）均可无报错编译通过。

### Phase 1：USB 通信闭环与全量串口软件兼容
* **任务内容**：实现 `:core:usb`（热插拔、显式权限、自定义 `ProbeTable`、串口物理/流控参数、独立 DTR/RTS 切换、I/O 互斥锁）与 `:core:terminal`（环形缓冲、`50ms` 节流、ANSI 着色/剥离、二进制帧 + CRC、配置 Profile），联调手机端连接与终端页。
* **验收标准**：C2C 直连外置串口与原生 USB 开发板，`921600bps` 连续打印 ANSI 彩色日志流畅不丢包；拉高/拉低 DTR 可正确控制 S3/C3 原生 CDC 日志输出。

### Phase 2：纯 Kotlin 烧录协议栈、参数兼容与单元测试
* **任务内容**：完成 `:core:protocol` 全协议实现（SLIP、两段式芯片识别、Stub JSON 解析、Deflate 压缩烧录、`--no-stub` 降级、`flasher_args.json` 解析、Bootloader 镜像头参数修补、MD5 校验与维护指令），编写 Mock `SerialTransport` 单元测试集。
* **验收标准**：`./gradlew :core:protocol:test` 全量通过，覆盖 6 款芯片识别、镜像头修补字节校验、SLIP 转义及异常取消路径。

### Phase 3：Android 真机刷写闭环与维护工具
* **任务内容**：打通 `FlasherViewModel`、`ResetStrategy`（含原生 USB `ReenumerationHandler`）、多分区/IDF 导入、设备维护工具（读分区表/擦除指定分区/Dump Flash）及合规双态前台服务保活。
* **验收标准**：真机完成单文件、多分区及 `flasher_args.json` 导入刷写并通过 MD5 校验；刷写中途息屏不中断。

### Phase 4：Android Bridge 网关与桌面 `espbridge` CLI（首批本地通道）
* **任务内容**：实现 `:core:bridge`（Ktor CIO、Store-and-Flash SHA-256 仓库、租赁锁、配对与 Token 鉴权、NsdManager 广播）与 Go `cli`（ADB 转发、LAN TLS 指纹校验、`--json`/`--ndjson`、标准退出码及 `espbridge mcp` 子命令）。
* **验收标准**：桌面端 AI Agent 或命令行通过 `espbridge` 经 ADB / LAN TLS 远程探测芯片、导入 `./build` 自动刷写 ESP32 并以 `monitor --until-regex` 闭环读取启动结果。

### Phase 5：内置加密隧道全家桶（`tsnet` / `cloudflared` / 反向 SSH）
* **任务内容**：构建 `tunnel-go`（`tsnet` Tailnet/Headscale + Android 沙箱 DNS 代理 + 反向 SSH）编译产出 `tunnel-core.aar`；集成 `arm64-v8a/libcloudflared.so`（Named/Quick Tunnel）；联调“远程转接与隧道页”与桌面 CLI 多通道自动切换。
* **验收标准**：手机未安装 Tailscale App 且不弹系统 VPN 弹窗前提下成功加入 Tailnet/Headscale 私有网络；桌面端跨越公网/异地网络经 `tsnet` 或 `cloudflared` 稳定完成远控刷写与串口调试。

### Phase 6：诊断完善、国产 ROM 适配与全链路回归
* **任务内容**：完善诊断向导、国产 ROM OTG 与后台白名单跳转降级、设置页调优；执行“多品牌手机 × 全系列 ESP32 开发板 × 5 大传输通道”真机回归矩阵。
* **验收标准**：覆盖至少 2 个主流手机品牌与多款主流板型（CP2102 / CH340 / CH9102 / ESP32-S3 原生 USB / ESP32-C3）完成本地与远程 Agent 操控全流程验收。
