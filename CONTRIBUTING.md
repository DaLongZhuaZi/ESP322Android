# 贡献指南（Contributing）

感谢您考虑为 **ESP322Android** 贡献代码、文档、新芯片适配器或 AI Agent 集成方案！

---

## 1. 环境准备

- **Android 端**：JDK 21（Android Studio 内置 JBR 或 Temurin 21）、Android SDK Platform 35、`adb`
- **桌面端 / 隧道引擎**：Go `1.24+`（纯 Go，无需 CGO）
- **跨平台一键构建**：Windows PowerShell 5.1+/7+ 或 macOS/Linux Bash + `make`

---

## 2. 本地测试与构建命令

在提交 PR 前，请务必确保以下全部测试与构建检查通过：

```bash
# 1. Go 桌面端全量静态检查与无缓存单元测试
cd cli
go vet ./...
go test -count=1 ./...

# 2. Go 嵌入式隧道引擎测试
cd ../tunnel-go
go vet ./...
go test -count=1 ./...

# 3. Android 全模块单元测试与 Debug APK 构建
cd ../android
./gradlew :core:protocol:test :core:terminal:test :core:usb:testDebugUnitTest :core:tunnel:testDebugUnitTest :core:bridge:testDebugUnitTest :app:testDebugUnitTest :app:assembleDebug --no-daemon
```

如需构建全部平台产物（Windows / Linux / macOS + APK + `SHA256SUMS.txt`）：
- Windows：`.\scripts\build_all.ps1`
- macOS / Linux：`./scripts/build_all.sh` 或 `make all`

---

## 3. 代码规范与提交约定

1. **纯 Go 零 CGO 原则**：`cli/` 与桌面端发布严禁引入 CGO 依赖，保证 5 平台静态交叉编译开箱可用。
2. **双语对齐原则**：
   - 新增 CLI 文案须同步写入 `cli/internal/i18n/locales/zh-CN.json` 与 `en-US.json`（`i18n_test.go` 会自动校验两份词典键集完全一致）。
   - 新增 Android UI 文案须同时在 `AppStrings.kt`（`ZhStrings` / `EnStrings`）中定义并补充单元测试。
3. **Commit 风格**：推荐使用 Conventional Commits（例如 `feat(mcp): ...`、`fix(usb): ...`、`docs: ...`、`test: ...`）。
4. **真机硬件测试提示**：涉及协议层或 USB 层的变更，请尽量附带真实 ESP32 开发板验证说明，严禁仅靠 Mock 宣称通过真机实测。
