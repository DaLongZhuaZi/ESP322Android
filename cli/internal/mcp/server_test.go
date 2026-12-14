package mcp

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"

	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/config"
)

func TestMCPInitializeAndToolsList(t *testing.T) {
	input := strings.Join([]string{
		`{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26"}}`,
		`{"jsonrpc":"2.0","method":"notifications/initialized"}`,
		`{"jsonrpc":"2.0","id":2,"method":"tools/list","params":{}}`,
		`{"jsonrpc":"2.0","id":3,"method":"resources/list","params":{}}`,
		`{"jsonrpc":"2.0","id":4,"method":"prompts/list","params":{}}`,
		`{"jsonrpc":"2.0","id":5,"method":"prompts/get","params":{"name":"flash-and-debug","arguments":{"buildDir":"./build"}}}`,
	}, "\n") + "\n"

	var out bytes.Buffer
	if err := ServeStdio(strings.NewReader(input), &out, "", "auto"); err != nil {
		t.Fatalf("ServeStdio 执行失败: %v", err)
	}

	lines := strings.Split(strings.TrimSpace(out.String()), "\n")
	if len(lines) != 5 {
		t.Fatalf("期望收到 5 条 JSON-RPC 响应（notification 无回复），实际 %d 条: %s", len(lines), out.String())
	}

	var listResp struct {
		ID     int `json:"id"`
		Result struct {
			Tools []ToolDefinition `json:"tools"`
		} `json:"result"`
	}
	if err := json.Unmarshal([]byte(lines[1]), &listResp); err != nil {
		t.Fatalf("解析 tools/list 响应失败: %v", err)
	}
	if len(listResp.Result.Tools) != 14 {
		t.Fatalf("期望暴露 14 个 MCP 工具，实际 %d", len(listResp.Result.Tools))
	}

	seen := map[string]ToolDefinition{}
	for _, tool := range listResp.Result.Tools {
		seen[tool.Name] = tool
	}
	for _, want := range []string{"list_nodes", "discover_nodes", "node_status", "dump_flash", "erase_flash", "flash_and_monitor"} {
		if _, ok := seen[want]; !ok {
			t.Fatalf("缺少工具 %s", want)
		}
	}
	if !seen["list_nodes"].Annotations.ReadOnlyHint || seen["list_nodes"].Annotations.DestructiveHint {
		t.Fatalf("list_nodes 注解应为只读非破坏性: %+v", seen["list_nodes"].Annotations)
	}
	if !seen["erase_flash"].Annotations.DestructiveHint {
		t.Fatalf("erase_flash 注解应为破坏性: %+v", seen["erase_flash"].Annotations)
	}
}

func TestEraseAllRequiresExplicitConfirmAndResourceMask(t *testing.T) {
	cfgPath := filepath.Join(t.TempDir(), "cfg.json")
	t.Setenv("ESPBRIDGE_CONFIG", cfgPath)
	err := config.Save(&config.Config{
		DefaultNode: "Phone1",
		Nodes: map[string]config.NodeProfile{
			"Phone1": {
				NodeID: "n-1",
				Name:   "Phone1",
				Token:  "esp_tok_1234567890abcdef",
				Scope:  "full-control",
				Endpoints: map[string]string{
					"lan": "https://192.168.1.2:48322",
				},
			},
		},
	})
	if err != nil {
		t.Fatalf("写入临时配置失败: %v", err)
	}

	text, isErr := executeTool("erase_flash", map[string]any{"eraseAll": true}, "", "auto")
	if !isErr || !strings.Contains(text, "confirmEraseAll") {
		t.Fatalf("未确认全片擦除应被安全拦截: isErr=%v text=%s", isErr, text)
	}

	resText, err := readMCPResource("espbridge://nodes", "", "auto")
	if err != nil {
		t.Fatalf("读取 espbridge://nodes 失败: %v", err)
	}
	if strings.Contains(resText, "1234567890abcdef") {
		t.Fatalf("espbridge://nodes 不应泄露完整 Token: %s", resText)
	}
	if !strings.Contains(resText, "esp_tok_1234...") {
		t.Fatalf("espbridge://nodes 应包含脱敏前缀: %s", resText)
	}
}

func TestStreamableHTTPHandler(t *testing.T) {
	srv := httptest.NewServer(NewHTTPHandler("", "auto"))
	defer srv.Close()

	hResp, err := http.Get(srv.URL + "/health")
	if err != nil {
		t.Fatalf("GET /health 失败: %v", err)
	}
	hResp.Body.Close()
	if hResp.StatusCode != http.StatusOK {
		t.Fatalf("期望 200，实际 %d", hResp.StatusCode)
	}

	reqBody := `{"jsonrpc":"2.0","id":10,"method":"tools/list","params":{}}`
	mResp, err := http.Post(srv.URL+"/mcp", "application/json", strings.NewReader(reqBody))
	if err != nil {
		t.Fatalf("POST /mcp 失败: %v", err)
	}
	defer mResp.Body.Close()
	if mResp.StatusCode != http.StatusOK {
		t.Fatalf("期望 200，实际 %d", mResp.StatusCode)
	}
	var decoded struct {
		ID     int `json:"id"`
		Result struct {
			Tools []ToolDefinition `json:"tools"`
		} `json:"result"`
	}
	if err := json.NewDecoder(mResp.Body).Decode(&decoded); err != nil {
		t.Fatalf("解析 /mcp 响应失败: %v", err)
	}
	if decoded.ID != 10 || len(decoded.Result.Tools) != 14 {
		t.Fatalf("Streamable HTTP 工具列表异常: id=%d count=%d", decoded.ID, len(decoded.Result.Tools))
	}

	// 验证恶意 Origin 防护 (403)
	evilReq, _ := http.NewRequest(http.MethodPost, srv.URL+"/mcp", strings.NewReader(reqBody))
	evilReq.Header.Set("Content-Type", "application/json")
	evilReq.Header.Set("Origin", "https://evil.example.com")
	evilResp, err := http.DefaultClient.Do(evilReq)
	if err != nil {
		t.Fatal(err)
	}
	evilResp.Body.Close()
	if evilResp.StatusCode != http.StatusForbidden {
		t.Fatalf("恶意 Origin 应被拦截返回 403，实际 %d", evilResp.StatusCode)
	}

	// 验证合法 localhost Origin 放行 (200)
	localReq, _ := http.NewRequest(http.MethodPost, srv.URL+"/mcp", strings.NewReader(reqBody))
	localReq.Header.Set("Content-Type", "application/json")
	localReq.Header.Set("Origin", "http://localhost:3000")
	localResp, err := http.DefaultClient.Do(localReq)
	if err != nil {
		t.Fatal(err)
	}
	localResp.Body.Close()
	if localResp.StatusCode != http.StatusOK {
		t.Fatalf("本地 localhost Origin 应放行返回 200，实际 %d", localResp.StatusCode)
	}

	// 验证 ESPBRIDGE_MCP_TOKEN Bearer 鉴权
	t.Setenv("ESPBRIDGE_MCP_TOKEN", "secret-token-xyz")
	unauthResp, err := http.Post(srv.URL+"/mcp", "application/json", strings.NewReader(reqBody))
	if err != nil {
		t.Fatal(err)
	}
	unauthResp.Body.Close()
	if unauthResp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("启用 Token 后未鉴权请求应返回 401，实际 %d", unauthResp.StatusCode)
	}

	authReq, _ := http.NewRequest(http.MethodPost, srv.URL+"/mcp", strings.NewReader(reqBody))
	authReq.Header.Set("Content-Type", "application/json")
	authReq.Header.Set("Authorization", "Bearer secret-token-xyz")
	authResp, err := http.DefaultClient.Do(authReq)
	if err != nil {
		t.Fatal(err)
	}
	authResp.Body.Close()
	if authResp.StatusCode != http.StatusOK {
		t.Fatalf("携带有效 Bearer Token 应返回 200，实际 %d", authResp.StatusCode)
	}
}
