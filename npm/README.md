# `@dalongzhuazi/espbridge`

面向 AI Agent（MCP）与 Node.js 开发者的 **ESP322Android** 零依赖桌面薄壳分发包：无需预先下载安装包，首次执行即按当前系统架构（Windows / Linux / macOS）从官方 GitHub Release 拉取原生 Go 二进制，并**强制校验 `SHA256SUMS.txt`**。

## 快速使用（AI Agent / MCP）

在任意支持 MCP 的客户端（Antigravity / Cursor / Claude Code / Codex / Windsurf）配置中直接填写：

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

## 全局安装 CLI / TUI

```bash
npm install -g @dalongzhuazi/espbridge
espbridge doctor
espbridge tui
```

完整文档与 Android APK 下载见主仓库：<https://github.com/DaLongZhuaZi/ESP322Android>
