package agent

import (
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestJSONInstallPreserveAndUninstall(t *testing.T) {
	home := t.TempDir()
	proj := t.TempDir()

	// 预先写入已有其他 MCP Server，验证不会破坏原有内容
	antigravityCfg := filepath.Join(home, ".gemini", "config", "mcp_config.json")
	if err := os.MkdirAll(filepath.Dir(antigravityCfg), 0o755); err != nil {
		t.Fatal(err)
	}
	orig := `{"mcpServers":{"other-tool":{"command":"node","args":["index.js"]}},"customFlag":true}`
	if err := os.WriteFile(antigravityCfg, []byte(orig), 0o644); err != nil {
		t.Fatal(err)
	}

	res, err := Install(InstallOptions{
		Target:     "antigravity",
		Scope:      "user",
		BinaryPath: `C:\bin\espbridge.exe`,
		Via:        "lan",
		WithSkill:  true,
		HomeDir:    home,
		ProjectDir: proj,
	})
	if err != nil {
		t.Fatalf("Install 失败: %v", err)
	}
	if len(res) != 1 || !res[0].Written || res[0].BackupPath == "" {
		t.Fatalf("安装结果异常: %+v", res)
	}

	raw, err := os.ReadFile(antigravityCfg)
	if err != nil {
		t.Fatal(err)
	}
	var doc map[string]any
	if err := json.Unmarshal(raw, &doc); err != nil {
		t.Fatal(err)
	}
	if doc["customFlag"] != true {
		t.Fatalf("原有字段 customFlag 丢失: %s", string(raw))
	}
	servers := doc["mcpServers"].(map[string]any)
	if _, ok := servers["other-tool"]; !ok {
		t.Fatalf("原有 other-tool 丢失")
	}
	if _, ok := servers["espbridge"]; !ok {
		t.Fatalf("未写入 espbridge 条目")
	}
	if _, err := os.Stat(res[0].SkillPath); err != nil {
		t.Fatalf("未写出 SKILL.md: %v", err)
	}

	statuses, err := InspectStatus("user", home, proj)
	if err != nil {
		t.Fatal(err)
	}
	found := false
	for _, st := range statuses {
		if st.Target == "antigravity" {
			found = true
			if !st.Registered || !st.SkillInstalled {
				t.Fatalf("status 未识别注册或 Skill: %+v", st)
			}
		}
	}
	if !found {
		t.Fatalf("status 结果缺少 antigravity")
	}

	if _, err := Uninstall("antigravity", "user", home, proj); err != nil {
		t.Fatalf("Uninstall 失败: %v", err)
	}
	afterRaw, _ := os.ReadFile(antigravityCfg)
	if strings.Contains(string(afterRaw), `"espbridge"`) || !strings.Contains(string(afterRaw), `"other-tool"`) {
		t.Fatalf("卸载后配置异常: %s", string(afterRaw))
	}
}

func TestCodexTOMLUpsertAndUninstall(t *testing.T) {
	home := t.TempDir()
	proj := t.TempDir()

	codexCfg := filepath.Join(home, ".codex", "config.toml")
	if err := os.MkdirAll(filepath.Dir(codexCfg), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(codexCfg, []byte("model = \"gpt-5\"\n\n[mcp_servers.context7]\ncommand = \"npx\"\n"), 0o644); err != nil {
		t.Fatal(err)
	}

	if _, err := Install(InstallOptions{
		Target:     "codex",
		Scope:      "user",
		BinaryPath: "/usr/local/bin/espbridge",
		Via:        "auto",
		WithSkill:  true,
		HomeDir:    home,
		ProjectDir: proj,
	}); err != nil {
		t.Fatalf("Codex Install 失败: %v", err)
	}

	raw, _ := os.ReadFile(codexCfg)
	s := string(raw)
	if !strings.Contains(s, `model = "gpt-5"`) || !strings.Contains(s, `[mcp_servers.context7]`) || !strings.Contains(s, `[mcp_servers.espbridge]`) {
		t.Fatalf("Codex TOML 合并结果异常:\n%s", s)
	}

	reg, cmd := inspectCodexTOML(s)
	if !reg || cmd != "/usr/local/bin/espbridge" {
		t.Fatalf("Codex 状态解析失败: reg=%v cmd=%q", reg, cmd)
	}

	if _, err := Uninstall("codex", "user", home, proj); err != nil {
		t.Fatal(err)
	}
	after, _ := os.ReadFile(codexCfg)
	if strings.Contains(string(after), "espbridge") || !strings.Contains(string(after), "context7") {
		t.Fatalf("Codex 卸载异常:\n%s", string(after))
	}
}

func TestExports(t *testing.T) {
	for _, fmtName := range []string{"mcp-json", "openai-tools", "anthropic-tools", "skill"} {
		out, err := Export(fmtName, "/usr/bin/espbridge", "lan", "Node1")
		if err != nil {
			t.Fatalf("Export(%s) 失败: %v", fmtName, err)
		}
		if strings.TrimSpace(out) == "" {
			t.Fatalf("Export(%s) 输出为空", fmtName)
		}
		if fmtName == "openai-tools" && !strings.Contains(out, `"flash_and_monitor"`) {
			t.Fatalf("openai-tools 缺少 flash_and_monitor")
		}
		if fmtName == "anthropic-tools" && !strings.Contains(out, `"input_schema"`) {
			t.Fatalf("anthropic-tools 缺少 input_schema")
		}
		if fmtName == "skill" && !strings.Contains(out, "name: espbridge") {
			t.Fatalf("skill 缺少 frontmatter")
		}
	}
}
