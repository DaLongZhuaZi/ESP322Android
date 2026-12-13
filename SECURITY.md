# 安全策略与漏洞披露指南（Security Policy）

ESP322Android 涉及桌面端到 Android 端硬件串口、固件刷写以及加密隧道传输，项目将**默认安全（Secure by Default）**作为最高设计准则。

---

## 1. 安全架构与内置防护

1. **最小监听面与凭证隔离**
   - Android Ktor 转接网关默认仅绑定 `127.0.0.1:48321` 环回端口；局域网访问必须经过 `AndroidKeyStore` 动态签发的 **TLS 1.3** 代理（`48322`），客户端强制校验证书 **SHA-256 指纹 Pinning**。
   - 一次性配对码（`pairCode`）默认 **5 分钟失效**，兑换后的 Bearer Token 按客户端粒度持久化并支持权限降级（`monitor-only` 只读 vs `full-control` 全权控制）与即时吊销。
   - MCP 资源 `espbridge://nodes` 仅返回脱敏后的 `tokenMask` 前缀，不向 AI Agent 上下文暴露完整凭证。
2. **本地 MCP Streamable HTTP 防 DNS Rebinding 护栏**
   - `espbridge mcp --http` 默认仅建议绑定环回地址（如 `127.0.0.1:48329`）。
   - 服务端默认校验 `Origin` 与 `Host` 请求头，拦截非本地来源的浏览器跨站/DNS Rebinding 探测（返回 `403 Forbidden`），并支持通过环境变量 `ESPBRIDGE_MCP_TOKEN` 强制启用 Bearer 鉴权。
3. **高危硬件写擦防误操作保护**
   - App 端、TUI 端执行分区擦除或刷写均需二次模态确认。
   - MCP 工具 `erase_flash` 在 `eraseAll=true` 时强制要求显式传入 `confirmEraseAll=true`，避免模型幻觉误触发全片擦除。
4. **供应链完整性**
   - 官方打包脚本与 CI 发布流水线产出全部桌面客户端与 APK 的 `SHA256SUMS.txt` 清单；CLI 自更新工具 `espbridge update` 在替换可执行文件前强制比对 SHA-256，校验失败立即中止。

---

## 2. 安全漏洞上报方式

如果您发现以下任一安全隐患：
- Token 鉴权绕过、越权（`monitor-only` 执行控制接口）或 TLS Pinning 失效；
- MCP Server 本地接口跨站请求、命令注入或路径穿越风险；
- 任意未授权擦写/刷写硬件的安全缺陷。

请**勿**直接提交包含 PoC 的公开 Issue。请通过仓库维护者的 **GitHub Security Advisories（Private Vulnerability Reporting）** 或联系项目维护团队私密提交复现步骤、受影响版本与修复建议。我们承诺在收到报告后 48 小时内确认响应并在发布补丁时予以致谢。
