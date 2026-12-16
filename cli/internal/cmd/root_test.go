package cmd

import (
	"bytes"
	"encoding/json"
	"path/filepath"
	"strings"
	"testing"
)

func TestVersionJSONOutput(t *testing.T) {
	var stdout, stderr bytes.Buffer
	root := NewRootCmd(&stdout, &stderr)
	root.SetArgs([]string{"version", "--json"})

	if err := root.Execute(); err != nil {
		t.Fatalf("执行 version --json 失败: %v", err)
	}

	var decoded map[string]any
	if err := json.Unmarshal(stdout.Bytes(), &decoded); err != nil {
		t.Fatalf("输出不是合法 JSON: %s, err=%v", stdout.String(), err)
	}
	if decoded["name"] != "espbridge" {
		t.Fatalf("期望 name=espbridge，实际=%v", decoded["name"])
	}
	if decoded["version"] != Version {
		t.Fatalf("期望 version=%s，实际=%v", Version, decoded["version"])
	}
}

func TestHelpAndLangSwitching(t *testing.T) {
	t.Setenv("ESPBRIDGE_CONFIG", filepath.Join(t.TempDir(), "cfg.json"))

	var outEN, errEN bytes.Buffer
	rootEN := NewRootCmdWithArgs(&outEN, &errEN, []string{"--lang", "en-US", "--help"})
	rootEN.SetArgs([]string{"--lang", "en-US", "--help"})
	if err := rootEN.Execute(); err != nil {
		t.Fatalf("英文 help 执行失败: %v", err)
	}
	if !strings.Contains(outEN.String(), "Cross-platform Agent CLI") {
		t.Fatalf("期望英文 Help 文案，实际=%s", outEN.String())
	}

	var outSave, errSave bytes.Buffer
	rootSave := NewRootCmdWithArgs(&outSave, &errSave, []string{"lang", "en-US"})
	rootSave.SetArgs([]string{"lang", "en-US", "--json"})
	if err := rootSave.Execute(); err != nil {
		t.Fatalf("保存语言配置失败: %v", err)
	}
	if !strings.Contains(outSave.String(), `"en-US"`) {
		t.Fatalf("期望返回 en-US，实际=%s", outSave.String())
	}

	var outZH, errZH bytes.Buffer
	rootZH := NewRootCmdWithArgs(&outZH, &errZH, []string{"--lang", "zh-CN", "--help"})
	rootZH.SetArgs([]string{"--lang", "zh-CN", "--help"})
	if err := rootZH.Execute(); err != nil {
		t.Fatalf("中文 help 执行失败: %v", err)
	}
	if !strings.Contains(outZH.String(), "跨平台 Agent CLI") {
		t.Fatalf("期望中文 Help 文案，实际=%s", outZH.String())
	}
}

func TestParseTaggedEndpoints(t *testing.T) {
	raw := []string{
		"adb=http://127.0.0.1:48321",
		"lan=https://192.168.1.50:48322",
		"tailnet=http://espbridge.tailnet.ts.net:48321",
		"cloudflared=https://demo.trycloudflare.com",
	}
	epMap, candidates := parseTaggedEndpoints(raw, "")
	if epMap["lan"] != "https://192.168.1.50:48322" {
		t.Fatalf("lan 解析错误: %+v", epMap)
	}
	if epMap["tailnet"] != "http://espbridge.tailnet.ts.net:48321" {
		t.Fatalf("tailnet 解析错误: %+v", epMap)
	}
	if epMap["cloudflared"] != "https://demo.trycloudflare.com" {
		t.Fatalf("cloudflared 解析错误: %+v", epMap)
	}
	if len(candidates) != 3 {
		t.Fatalf("期望 3 个网络候选端点（不含 adb 环回），实际 %v", candidates)
	}
}

func TestSubcommandsEnglishHelpHasNoChinese(t *testing.T) {
	t.Setenv("ESPBRIDGE_CONFIG", filepath.Join(t.TempDir(), "cfg.json"))
	for _, sub := range []string{"serial-bridge", "pair-local"} {
		var stdout, stderr bytes.Buffer
		root := NewRootCmdWithArgs(&stdout, &stderr, []string{"--lang", "en-US", sub, "--help"})
		root.SetArgs([]string{"--lang", "en-US", sub, "--help"})
		if err := root.Execute(); err != nil {
			t.Fatalf("执行 %s --help 失败: %v", sub, err)
		}
		helpOut := stdout.String()
		for _, r := range helpOut {
			if r >= 0x4E00 && r <= 0x9FFF {
				t.Fatalf("%s --lang en-US --help 仍残留中文字符 %q:\n%s", sub, r, helpOut)
			}
		}
	}
}
