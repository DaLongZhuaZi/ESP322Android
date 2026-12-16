# Android 硬件转接网关 API v1 速查规范

> 本文件作为 `android/:core:bridge` 与 `cli/` 跨端协议对齐的速查基准，完整架构设计见 [architecture.md](architecture.md)。

## 1. 配对 URI 与一次性交换协议

```text
espbridge://pair?v=1&nodeId=<uuid>&name=<url-encoded>&endpoints=<csv>&certSha256=<hex>&pairCode=<one-time-code>
```

* 时效性：一次性 `pairCode` 默认有效期为 5 分钟。
* 鉴权方式：除 `GET /v1/health` 与 `POST /v1/pair/exchange` 外，其余接口均须携带 `Authorization: Bearer <token>`。

### `POST /v1/pair/exchange`
- **请求体**：
```json
{
  "pairCode": "1345f3681f3c0b1e15e909889cc1c756",
  "clientName": "desktop-cli",
  "requestedScope": "full-control"
}
```
- **响应体 (`200 OK`)**：
```json
{
  "clientId": "766a2674-de8c-4d52-aeea-b9d48331400e",
  "token": "esp_tok_...",
  "scope": "full-control",
  "nodeId": "c700141f-9bf3-46c6-a3b5-3f7ed6986e0a",
  "nodeName": "2405CPX3DC"
}
```

## 2. REST + WebSocket v1 路由清单

默认本地监听地址：`127.0.0.1:48321`（仅经加密隧道或 ADB 转发接入），局域网 TLS 1.3 代理默认端口 `48322`。

| 方法与路径 | 说明 | 所需权限 |
| :--- | :--- | :--- |
| `GET /v1/health` | 健康检查（节点状态、API 版本） | 公开 |
| `POST /v1/pair/exchange` | 使用一次性 `pairCode` 兑换长效 Bearer Token | `pairCode` |
| `GET /v1/node` | 查询手机节点状态（型号、电量、隧道状态、活动任务） | `monitor-only`+ |
| `GET /v1/devices` | 列出当前已连接的 ESP32 串口设备与租约状态 | `monitor-only`+ |
| `POST /v1/devices/{id}/lease` | 申请或续期设备独占租约（支持 `force=true`） | `full-control` |
| `DELETE /v1/devices/{id}/lease` | 主动释放设备独占租约 | `full-control` |
| `POST /v1/devices/{id}/probe` | 探测芯片型号、MAC、Flash JEDEC ID 及安全熔丝信息 | `full-control` |
| `GET /v1/devices/{id}/partitions` | 读取并解析 `0x8000` 分区表 | `full-control` |
| `HEAD / PUT / GET /v1/blobs/{sha256}` | 固件 Blob 秒传探测、内容寻址流式上传与 Dump 结果下载 | `full-control`（`GET` 同租约读） |
| `POST /v1/devices/{id}/flash` | 提交多分区刷写任务（引用已上传 `sha256`） | `full-control` |
| `GET / DELETE /v1/jobs/{jobId}` | 查询或安全中止任务 | `full-control` |
| `WS /v1/jobs/{jobId}/events` | 实时推送状态机流转、百分比、速率与校验结果 | `monitor-only`+ |
| `WS /v1/devices/{id}/serial` | 双向实时串口流（支持 `baudRate`、流控、DTR/RTS 参数） | 读：`monitor-only`+ / 写：`full-control` |
| `POST /v1/devices/{id}/reset` | 执行 `default_reset` / `usb_reset` / `hard_reset` 或 DTR/RTS 切换 | `full-control` |
| `POST /v1/devices/{id}/erase` | 擦除全片或指定分区（如 `nvs`）或区间（`offset`+`size`） | `full-control` |
| `POST /v1/devices/{id}/dump` | 转储指定区间 Flash 数据并生成可下载 Blob（返回 `sha256` 与 `size`） | `full-control` |
| `OPTIONS / GET / POST / DELETE /mcp` | Android 原生 MCP Streamable HTTP 端点（支持 `Mcp-Session-Id` 会话管理与 `DELETE /mcp` 主动终止在途调用并释锁；10 工具 / 3 资源 / 2 Prompts；`GET` 固定返回 `405`；强制 Origin 白名单与 Bearer 鉴权；通知返回 `202`） | `monitor-only`+（写操作需 `full-control`） |
| `GET /v1/cli/binary` | 离线下载内置 `linux/arm64` 原生 `espbridge` 可执行文件（APK 内嵌 `libespbridge.so`） | `monitor-only`+ |
| `GET /v1/cli/install.sh` | 动态生成带当前 Bearer Token 的 Termux / Linux 一键安装与 `pair-local` 绑定脚本 | `monitor-only`+ |

> **接入通道标识头 `X-EspBridge-Channel`**：客户端可选携带 `adb`、`lan`、`tailnet`、`cloudflared`、`ssh`、`local`、`cli-local`、`mcp-local` 或 `mcp`，Android 端会在主界面「最近接入」卡片中实时联动显示当前客户端与接入通道。

## 3. 标准错误响应体

所有非 2xx 接口返回统一 JSON 错误对象：

```json
{
  "code": "FORBIDDEN",
  "message": "当前客户端权限不足 (monitor-only)"
}
```

常见 `code` 枚举：`UNAUTHORIZED` (`401`)、`FORBIDDEN` (`403`)、`BAD_REQUEST` (`400`)、`NO_DEVICE` (`404`)、`DEVICE_LOCKED` (`409`)。

## 4. `espbridge` CLI 标准化退出码

| 退出码 | 语义定义 |
| :--- | :--- |
| `0` | 执行成功 |
| `2` | CLI 参数或配置错误 |
| `10` | 目标节点不可达或隧道连接失败 |
| `11` | Bearer Token 鉴权失败或权限不足 |
| `20` | Android 端未连接 ESP32 或未获 USB 权限 |
| `21` | 目标设备租约正被其他客户端或本地占用 |
| `30` | 进入 Bootloader 复位或 `SYNC` 握手失败 |
| `31` | 固件写入、擦除或 MD5 校验失败 |
| `32` | 串口匹配等待或任务执行超时 |
