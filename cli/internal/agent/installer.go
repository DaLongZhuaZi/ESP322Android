// Package agent 提供将 espbridge MCP 与跨平台 Skill 自动集成至主流 AI Agent 的能力。
package agent

import (
	"embed"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"

	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/mcp"
)

//go:embed templates/SKILL.md
var templateFS embed.FS

// SkillMarkdown 返回内嵌的标准跨 Agent SKILL.md 原文。
func SkillMarkdown() string {
	b, err := templateFS.ReadFile("templates/SKILL.md")
	if err != nil {
		return ""
	}
	return string(b)
}

// SupportedTargets 返回支持的桌面端 AI Agent 标识列表。
func SupportedTargets() []string {
	return []string{"antigravity", "claude-code", "cursor", "codex", "gemini-cli", "vscode", "windsurf"}
}

type InstallOptions struct {
	Target     string
	Scope      string // "user" 或 "project"
	BinaryPath string
	Via        string
	Node       string
	WithSkill  bool
	DryRun     bool
	HomeDir    string
	ProjectDir string
}

type InstallResult struct {
	Target      string `json:"target"`
	Scope       string `json:"scope"`
	ConfigPath  string `json:"configPath"`
	SkillPath   string `json:"skillPath,omitempty"`
	BackupPath  string `json:"backupPath,omitempty"`
	Written     bool   `json:"written"`
	DryRun      bool   `json:"dryRun"`
	PreviewBody string `json:"previewBody,omitempty"`
}

type StatusEntry struct {
	Target          string `json:"target"`
	Scope           string `json:"scope"`
	ConfigPath      string `json:"configPath"`
	ConfigExists    bool   `json:"configExists"`
	Registered      bool   `json:"registered"`
	ConfiguredCmd   string `json:"configuredCommand,omitempty"`
	CommandValid    bool   `json:"commandValid"`
	SkillPath       string `json:"skillPath,omitempty"`
	SkillInstalled  bool   `json:"skillInstalled"`
}

type targetSpec struct {
	Target           string
	Format           string // "json" | "toml"
	RootKey          string // 例如 "mcpServers" 或 "servers"
	IncludeTypeStdio bool
	UserConfigPath   func(home string) string
	ProjConfigPath   func(proj string) string
	UserSkillPath    func(home string) string
	ProjSkillPath    func(proj string) string
}

func resolveDirs(homeDir, projectDir string) (string, string, error) {
	h := strings.TrimSpace(homeDir)
	if h == "" {
		var err error
		h, err = os.UserHomeDir()
		if err != nil {
			return "", "", err
		}
	}
	p := strings.TrimSpace(projectDir)
	if p == "" {
		var err error
		p, err = os.Getwd()
		if err != nil {
			return "", "", err
		}
	}
	return h, p, nil
}

func specFor(target string) (targetSpec, error) {
	switch strings.ToLower(strings.TrimSpace(target)) {
	case "antigravity":
		return targetSpec{
			Target:         "antigravity",
			Format:         "json",
			RootKey:        "mcpServers",
			UserConfigPath: func(h string) string { return filepath.Join(h, ".gemini", "config", "mcp_config.json") },
			ProjConfigPath: func(p string) string { return filepath.Join(p, ".agents", "mcp_config.json") },
			UserSkillPath:  func(h string) string { return filepath.Join(h, ".gemini", "skills", "espbridge", "SKILL.md") },
			ProjSkillPath:  func(p string) string { return filepath.Join(p, ".agents", "skills", "espbridge", "SKILL.md") },
		}, nil
	case "claude-code", "claude":
		return targetSpec{
			Target:         "claude-code",
			Format:         "json",
			RootKey:        "mcpServers",
			UserConfigPath: func(h string) string { return filepath.Join(h, ".claude.json") },
			ProjConfigPath: func(p string) string { return filepath.Join(p, ".mcp.json") },
			UserSkillPath:  func(h string) string { return filepath.Join(h, ".claude", "skills", "espbridge", "SKILL.md") },
			ProjSkillPath:  func(p string) string { return filepath.Join(p, ".claude", "skills", "espbridge", "SKILL.md") },
		}, nil
	case "cursor":
		return targetSpec{
			Target:         "cursor",
			Format:         "json",
			RootKey:        "mcpServers",
			UserConfigPath: func(h string) string { return filepath.Join(h, ".cursor", "mcp.json") },
			ProjConfigPath: func(p string) string { return filepath.Join(p, ".cursor", "mcp.json") },
			UserSkillPath:  func(h string) string { return filepath.Join(h, ".cursor", "rules", "espbridge.mdc") },
			ProjSkillPath:  func(p string) string { return filepath.Join(p, ".cursor", "rules", "espbridge.mdc") },
		}, nil
	case "codex":
		return targetSpec{
			Target:         "codex",
			Format:         "toml",
			RootKey:        "mcp_servers",
			UserConfigPath: func(h string) string { return filepath.Join(h, ".codex", "config.toml") },
			ProjConfigPath: func(p string) string { return filepath.Join(p, ".codex", "config.toml") },
			UserSkillPath:  func(h string) string { return filepath.Join(h, ".codex", "skills", "espbridge", "SKILL.md") },
			ProjSkillPath:  func(p string) string { return filepath.Join(p, ".agents", "skills", "espbridge", "SKILL.md") },
		}, nil
	case "gemini-cli", "gemini":
		return targetSpec{
			Target:         "gemini-cli",
			Format:         "json",
			RootKey:        "mcpServers",
			UserConfigPath: func(h string) string { return filepath.Join(h, ".gemini", "settings.json") },
			ProjConfigPath: func(p string) string { return filepath.Join(p, ".gemini", "settings.json") },
			UserSkillPath:  func(h string) string { return filepath.Join(h, ".gemini", "skills", "espbridge", "SKILL.md") },
			ProjSkillPath:  func(p string) string { return filepath.Join(p, ".gemini", "skills", "espbridge", "SKILL.md") },
		}, nil
	case "vscode":
		return targetSpec{
			Target:           "vscode",
			Format:           "json",
			RootKey:          "servers",
			IncludeTypeStdio: true,
			UserConfigPath:   func(h string) string { return filepath.Join(h, ".vscode", "mcp.json") },
			ProjConfigPath:   func(p string) string { return filepath.Join(p, ".vscode", "mcp.json") },
		}, nil
	case "windsurf":
		return targetSpec{
			Target:         "windsurf",
			Format:         "json",
			RootKey:        "mcpServers",
			UserConfigPath: func(h string) string { return filepath.Join(h, ".codeium", "windsurf", "mcp_config.json") },
			ProjConfigPath: func(p string) string { return filepath.Join(p, ".windsurf", "mcp.json") },
		}, nil
	default:
		return targetSpec{}, fmt.Errorf("未知 Agent 目标 %q，可选值: %s, all", target, strings.Join(SupportedTargets(), ", "))
	}
}

func resolveBinary(explicit string) (string, error) {
	if s := strings.TrimSpace(explicit); s != "" {
		return s, nil
	}
	exe, err := os.Executable()
	if err != nil {
		return "espbridge", nil
	}
	if resolved, err := filepath.EvalSymlinks(exe); err == nil {
		return resolved, nil
	}
	return exe, nil
}

func buildMCPArgs(via, node string) []string {
	args := []string{"mcp"}
	if strings.TrimSpace(via) != "" && via != "auto" {
		args = append(args, "--via", strings.TrimSpace(via))
	}
	if strings.TrimSpace(node) != "" {
		args = append(args, "--node", strings.TrimSpace(node))
	}
	return args
}

// Install 将 espbridge MCP 服务与可选 SKILL.md 合并写入目标 AI Agent 配置目录。
func Install(opts InstallOptions) ([]InstallResult, error) {
	home, proj, err := resolveDirs(opts.HomeDir, opts.ProjectDir)
	if err != nil {
		return nil, err
	}
	scope := strings.ToLower(strings.TrimSpace(opts.Scope))
	if scope == "" {
		scope = "user"
	}
	if scope != "user" && scope != "project" {
		return nil, fmt.Errorf("无效 scope %q，仅支持 user 或 project", opts.Scope)
	}
	binPath, err := resolveBinary(opts.BinaryPath)
	if err != nil {
		return nil, err
	}

	targets := []string{opts.Target}
	if strings.EqualFold(strings.TrimSpace(opts.Target), "all") {
		targets = SupportedTargets()
	}

	mcpArgs := buildMCPArgs(opts.Via, opts.Node)
	results := make([]InstallResult, 0, len(targets))

	for _, t := range targets {
		spec, err := specFor(t)
		if err != nil {
			return nil, err
		}
		cfgPath := spec.UserConfigPath(home)
		var skillPath string
		if scope == "project" {
			cfgPath = spec.ProjConfigPath(proj)
			if spec.ProjSkillPath != nil {
				skillPath = spec.ProjSkillPath(proj)
			}
		} else if spec.UserSkillPath != nil {
			skillPath = spec.UserSkillPath(home)
		}

		res := InstallResult{
			Target:     spec.Target,
			Scope:      scope,
			ConfigPath: cfgPath,
			DryRun:     opts.DryRun,
		}
		if opts.WithSkill && skillPath != "" {
			res.SkillPath = skillPath
		}

		var rendered string
		if spec.Format == "toml" {
			existing, _ := os.ReadFile(cfgPath)
			rendered = upsertCodexTOML(string(existing), binPath, mcpArgs)
		} else {
			existing, err := os.ReadFile(cfgPath)
			if err != nil && !errors.Is(err, os.ErrNotExist) {
				return nil, fmt.Errorf("读取 %s 失败: %w", cfgPath, err)
			}
			merged, err := mergeJSONConfig(existing, spec.RootKey, spec.IncludeTypeStdio, binPath, mcpArgs)
			if err != nil {
				return nil, fmt.Errorf("合并 %s 失败: %w", cfgPath, err)
			}
			rendered = merged
		}

		if opts.DryRun {
			res.PreviewBody = rendered
			results = append(results, res)
			continue
		}

		if bak, err := writeWithBackup(cfgPath, []byte(rendered)); err != nil {
			return nil, err
		} else {
			res.BackupPath = bak
		}
		res.Written = true

		if opts.WithSkill && skillPath != "" {
			if err := os.MkdirAll(filepath.Dir(skillPath), 0o755); err != nil {
				return nil, err
			}
			if err := os.WriteFile(skillPath, []byte(SkillMarkdown()), 0o644); err != nil {
				return nil, err
			}
		}
		results = append(results, res)
	}
	return results, nil
}

// Uninstall 从指定 Agent 配置中安全移除 espbridge 注册，不影响其他已有配置项。
func Uninstall(target, scope, homeDir, projectDir string) ([]InstallResult, error) {
	home, proj, err := resolveDirs(homeDir, projectDir)
	if err != nil {
		return nil, err
	}
	sc := strings.ToLower(strings.TrimSpace(scope))
	if sc == "" {
		sc = "user"
	}
	targets := []string{target}
	if strings.EqualFold(strings.TrimSpace(target), "all") {
		targets = SupportedTargets()
	}

	results := make([]InstallResult, 0, len(targets))
	for _, t := range targets {
		spec, err := specFor(t)
		if err != nil {
			return nil, err
		}
		cfgPath := spec.UserConfigPath(home)
		var skillPath string
		if sc == "project" {
			cfgPath = spec.ProjConfigPath(proj)
			if spec.ProjSkillPath != nil {
				skillPath = spec.ProjSkillPath(proj)
			}
		} else if spec.UserSkillPath != nil {
			skillPath = spec.UserSkillPath(home)
		}

		res := InstallResult{Target: spec.Target, Scope: sc, ConfigPath: cfgPath}
		raw, err := os.ReadFile(cfgPath)
		if err == nil {
			var updated string
			if spec.Format == "toml" {
				updated = removeCodexTOML(string(raw))
			} else {
				updated, err = removeJSONConfig(raw, spec.RootKey)
				if err != nil {
					return nil, err
				}
			}
			if bak, err := writeWithBackup(cfgPath, []byte(updated)); err == nil {
				res.BackupPath = bak
				res.Written = true
			}
		}
		if skillPath != "" {
			if _, statErr := os.Stat(skillPath); statErr == nil {
				_ = os.Remove(skillPath)
				res.SkillPath = skillPath
			}
		}
		results = append(results, res)
	}
	return results, nil
}

// InspectStatus 扫描本机全部 AI Agent 的注册与二进制可用性状态。
func InspectStatus(scope, homeDir, projectDir string) ([]StatusEntry, error) {
	home, proj, err := resolveDirs(homeDir, projectDir)
	if err != nil {
		return nil, err
	}
	sc := strings.ToLower(strings.TrimSpace(scope))
	if sc == "" {
		sc = "user"
	}

	out := make([]StatusEntry, 0, len(SupportedTargets()))
	for _, t := range SupportedTargets() {
		spec, _ := specFor(t)
		cfgPath := spec.UserConfigPath(home)
		var skillPath string
		if sc == "project" {
			cfgPath = spec.ProjConfigPath(proj)
			if spec.ProjSkillPath != nil {
				skillPath = spec.ProjSkillPath(proj)
			}
		} else if spec.UserSkillPath != nil {
			skillPath = spec.UserSkillPath(home)
		}

		entry := StatusEntry{
			Target:     spec.Target,
			Scope:      sc,
			ConfigPath: cfgPath,
			SkillPath:  skillPath,
		}
		if raw, err := os.ReadFile(cfgPath); err == nil {
			entry.ConfigExists = true
			if spec.Format == "toml" {
				entry.Registered, entry.ConfiguredCmd = inspectCodexTOML(string(raw))
			} else {
				entry.Registered, entry.ConfiguredCmd = inspectJSONConfig(raw, spec.RootKey)
			}
			if entry.ConfiguredCmd != "" {
				if _, statErr := os.Stat(entry.ConfiguredCmd); statErr == nil {
					entry.CommandValid = true
				}
			}
		}
		if skillPath != "" {
			if _, err := os.Stat(skillPath); err == nil {
				entry.SkillInstalled = true
			}
		}
		out = append(out, entry)
	}
	return out, nil
}

// Export 导出标准集成格式（mcp-json / openai-tools / anthropic-tools / skill）。
func Export(format, binaryPath, via, node string) (string, error) {
	bin, _ := resolveBinary(binaryPath)
	args := buildMCPArgs(via, node)

	switch strings.ToLower(strings.TrimSpace(format)) {
	case "mcp-json":
		doc := map[string]any{
			"mcpServers": map[string]any{
				"espbridge": map[string]any{
					"command": bin,
					"args":    args,
				},
			},
		}
		b, err := json.MarshalIndent(doc, "", "  ")
		return string(b) + "\n", err

	case "openai-tools":
		tools := mcp.ToolDefinitions()
		out := make([]map[string]any, 0, len(tools))
		for _, t := range tools {
			out = append(out, map[string]any{
				"type": "function",
				"function": map[string]any{
					"name":        t.Name,
					"description": t.Description,
					"parameters":  t.InputSchema,
				},
			})
		}
		b, err := json.MarshalIndent(out, "", "  ")
		return string(b) + "\n", err

	case "anthropic-tools":
		tools := mcp.ToolDefinitions()
		out := make([]map[string]any, 0, len(tools))
		for _, t := range tools {
			out = append(out, map[string]any{
				"name":         t.Name,
				"description":  t.Description,
				"input_schema": t.InputSchema,
			})
		}
		b, err := json.MarshalIndent(out, "", "  ")
		return string(b) + "\n", err

	case "skill":
		return SkillMarkdown(), nil

	default:
		return "", fmt.Errorf("未知导出格式 %q，可选值: mcp-json, openai-tools, anthropic-tools, skill", format)
	}
}

func mergeJSONConfig(existing []byte, rootKey string, includeType bool, binPath string, mcpArgs []string) (string, error) {
	doc := map[string]any{}
	trimmed := strings.TrimSpace(string(existing))
	if trimmed != "" {
		if err := json.Unmarshal([]byte(trimmed), &doc); err != nil {
			return "", err
		}
	}
	servers, ok := doc[rootKey].(map[string]any)
	if !ok || servers == nil {
		servers = map[string]any{}
	}
	entry := map[string]any{
		"command": binPath,
		"args":    mcpArgs,
	}
	if includeType {
		entry["type"] = "stdio"
	}
	servers["espbridge"] = entry
	doc[rootKey] = servers

	b, err := json.MarshalIndent(doc, "", "  ")
	if err != nil {
		return "", err
	}
	return string(b) + "\n", nil
}

func removeJSONConfig(existing []byte, rootKey string) (string, error) {
	doc := map[string]any{}
	trimmed := strings.TrimSpace(string(existing))
	if trimmed == "" {
		return "", nil
	}
	if err := json.Unmarshal([]byte(trimmed), &doc); err != nil {
		return "", err
	}
	if servers, ok := doc[rootKey].(map[string]any); ok && servers != nil {
		delete(servers, "espbridge")
		doc[rootKey] = servers
	}
	b, err := json.MarshalIndent(doc, "", "  ")
	if err != nil {
		return "", err
	}
	return string(b) + "\n", nil
}

func inspectJSONConfig(raw []byte, rootKey string) (bool, string) {
	var doc map[string]any
	if err := json.Unmarshal(raw, &doc); err != nil {
		return false, ""
	}
	servers, ok := doc[rootKey].(map[string]any)
	if !ok || servers == nil {
		return false, ""
	}
	entry, ok := servers["espbridge"].(map[string]any)
	if !ok || entry == nil {
		return false, ""
	}
	cmd, _ := entry["command"].(string)
	return true, cmd
}

func upsertCodexTOML(existing string, binPath string, mcpArgs []string) string {
	clean := removeCodexTOML(existing)
	quotedArgs := make([]string, len(mcpArgs))
	for i, a := range mcpArgs {
		b, _ := json.Marshal(a)
		quotedArgs[i] = string(b)
	}
	quotedCmd, _ := json.Marshal(binPath)
	block := fmt.Sprintf("[mcp_servers.espbridge]\ncommand = %s\nargs = [%s]\n", string(quotedCmd), strings.Join(quotedArgs, ", "))
	if strings.TrimSpace(clean) == "" {
		return block
	}
	if !strings.HasSuffix(clean, "\n") {
		clean += "\n"
	}
	return clean + "\n" + block
}

func removeCodexTOML(existing string) string {
	lines := strings.Split(strings.ReplaceAll(existing, "\r\n", "\n"), "\n")
	var out []string
	skipping := false
	for _, line := range lines {
		trimmed := strings.TrimSpace(line)
		if strings.HasPrefix(trimmed, "[") && strings.HasSuffix(trimmed, "]") {
			if trimmed == "[mcp_servers.espbridge]" || strings.HasPrefix(trimmed, "[mcp_servers.espbridge.") {
				skipping = true
				continue
			}
			skipping = false
		}
		if !skipping {
			out = append(out, line)
		}
	}
	return strings.TrimRight(strings.Join(out, "\n"), "\n") + "\n"
}

func inspectCodexTOML(existing string) (bool, string) {
	lines := strings.Split(strings.ReplaceAll(existing, "\r\n", "\n"), "\n")
	inSection := false
	for _, line := range lines {
		trimmed := strings.TrimSpace(line)
		if strings.HasPrefix(trimmed, "[") && strings.HasSuffix(trimmed, "]") {
			inSection = trimmed == "[mcp_servers.espbridge]"
			continue
		}
		if inSection && strings.HasPrefix(trimmed, "command") {
			if _, rhs, ok := strings.Cut(trimmed, "="); ok {
				var cmd string
				if err := json.Unmarshal([]byte(strings.TrimSpace(rhs)), &cmd); err == nil {
					return true, cmd
				}
				return true, strings.Trim(strings.TrimSpace(rhs), `"'`)
			}
			return true, ""
		}
	}
	return false, ""
}

func writeWithBackup(path string, content []byte) (string, error) {
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		return "", err
	}
	bakPath := ""
	if prev, err := os.ReadFile(path); err == nil {
		bakPath = path + ".bak"
		if err := os.WriteFile(bakPath, prev, 0o600); err != nil {
			return "", err
		}
	}
	if err := os.WriteFile(path, content, 0o644); err != nil {
		return "", err
	}
	return bakPath, nil
}
