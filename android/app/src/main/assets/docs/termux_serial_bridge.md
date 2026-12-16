# Termux / Linux 容器一键部署与通用串口桥

> Android APK 内已静态打包完整的 `linux/arm64` 原生 `espbridge` 可执行文件。在 Termux、proot-distro 容器或任何同机 Linux 环境下，均可在完全断网的条件下完成安装与直连。

## 1. 一键离线安装与自动绑定

在 Termux 中执行以下任意命令（默认使用本机持久 Token，并在本机 `127.0.0.1:48321` 拉取二进制）：

```bash
curl -fsSL -H "Authorization: Bearer <YOUR_TOKEN>" http://127.0.0.1:48321/v1/cli/install.sh | sh
```

如果 `$HOME/.local/bin` 不在 `PATH` 中（非 Termux 的标准 Linux 容器），安装后可运行：

```bash
export PATH="$HOME/.local/bin:$PATH"
```

## 2. 本机直连与环境变量免配置模式

安装脚本会自动执行 `pair-local` 将节点写入 `~/.espbridge/config.json`。后续所有操作优先通过回环通道 `local` 与手机硬件通信：

```bash
# 显式使用 local 通道或依赖 auto 最高优先级自动命中
espbridge --via local devices --json
espbridge --via local info --json
espbridge monitor --baud 115200

# 如在临时容器 / CI 中不想写入配置文件，可直接注入环境变量：
export ESPBRIDGE_TOKEN="<YOUR_TOKEN>"
export ESPBRIDGE_URL="http://127.0.0.1:48321"
espbridge --via local info --json
```

## 3. `serial-bridge`：暴露 RFC 2217 与无 Root PTY 虚拟串口

对于只认串口路径或网络串口协议的第三方软件（如 `esptool.py`、`idf.py`、Arduino CLI、`picocom`、`minicom`、`pyserial`），使用 `serial-bridge` 将手机上的 USB 串口透明桥接出来：

```bash
# 同时创建无 Root 伪终端软链 ~/ttyESP0，并监听 RFC 2217 TCP 端口
espbridge serial-bridge --pty ~/ttyESP0 --rfc2217 127.0.0.1:4000 --baud 115200
```

随后在其他终端或工具中直接连接即可（自动支持波特率动态切换及 DTR/RTS 复位进 Bootloader）：

```bash
# 使用 esptool.py / idf.py 通过 RFC 2217 读取芯片信息或烧录
esptool.py --port rfc2217://127.0.0.1:4000 chip_id
idf.py -p rfc2217://127.0.0.1:4000 flash monitor

# 使用传统串口终端连接 PTY 虚拟串口设备
picocom -b 115200 ~/ttyESP0
```

> **提示**：Windows 环境暂不支持 Linux `/dev/ptmx`，请直接使用 `--rfc2217 127.0.0.1:4000`。如遇 Windows 保留端口冲突，可改用其他端口（如 `127.0.0.1:24000`）。
