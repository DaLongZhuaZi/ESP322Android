package mcp

import (
	"bufio"
	"encoding/json"
	"fmt"
	"io"
	"strings"

	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/config"
)

const ServerVersion = "0.4.0-alpha"

type rpcRequest struct {
	JSONRPC string          `json:"jsonrpc"`
	ID      json.RawMessage `json:"id,omitempty"`
	Method  string          `json:"method"`
	Params  json.RawMessage `json:"params,omitempty"`
}

type rpcResponse struct {
	JSONRPC string          `json:"jsonrpc"`
	ID      json.RawMessage `json:"id,omitempty"`
	Result  any             `json:"result,omitempty"`
	Error   *rpcError       `json:"error,omitempty"`
}

type rpcError struct {
	Code    int    `json:"code"`
	Message string `json:"message"`
}

type toolCallParams struct {
	Name      string         `json:"name"`
	Arguments map[string]any `json:"arguments"`
}

// ServeStdio 启动标准 JSON-RPC 2.0 over stdio MCP Server，将 Android 硬件桥接能力暴露给 AI Agent。
func ServeStdio(in io.Reader, out io.Writer, defaultNode string, via string) error {
	scanner := bufio.NewScanner(in)
	scanner.Buffer(make([]byte, 0, 64*1024), 4*1024*1024)
	enc := json.NewEncoder(out)

	for scanner.Scan() {
		line := scanner.Bytes()
		if len(line) == 0 {
			continue
		}
		var req rpcRequest
		if err := json.Unmarshal(line, &req); err != nil {
			_ = enc.Encode(rpcResponse{
				JSONRPC: "2.0",
				Error:   &rpcError{Code: -32700, Message: "JSON 解析失败"},
			})
			continue
		}
		if len(req.ID) == 0 || string(req.ID) == "null" {
			continue
		}

		resp := handleRPC(req, defaultNode, via)
		if err := enc.Encode(resp); err != nil {
			return err
		}
	}
	return scanner.Err()
}

func handleRPC(req rpcRequest, defaultNode string, via string) rpcResponse {
	switch req.Method {
	case "initialize":
		protoVer := "2024-11-05"
		var initParams struct {
			ProtocolVersion string `json:"protocolVersion"`
		}
		if len(req.Params) > 0 && json.Unmarshal(req.Params, &initParams) == nil {
			if initParams.ProtocolVersion == "2025-03-26" || initParams.ProtocolVersion == "2024-11-05" {
				protoVer = initParams.ProtocolVersion
			}
		}
		return rpcResponse{
			JSONRPC: "2.0",
			ID:      req.ID,
			Result: map[string]any{
				"protocolVersion": protoVer,
				"capabilities": map[string]any{
					"tools":     map[string]any{},
					"resources": map[string]any{},
					"prompts":   map[string]any{},
				},
				"serverInfo": map[string]any{
					"name":    "espbridge",
					"version": ServerVersion,
				},
			},
		}

	case "ping":
		return rpcResponse{JSONRPC: "2.0", ID: req.ID, Result: map[string]any{}}

	case "tools/list":
		return rpcResponse{
			JSONRPC: "2.0",
			ID:      req.ID,
			Result:  map[string]any{"tools": ToolDefinitions()},
		}

	case "tools/call":
		var params toolCallParams
		if err := json.Unmarshal(req.Params, &params); err != nil {
			return rpcResponse{
				JSONRPC: "2.0",
				ID:      req.ID,
				Error:   &rpcError{Code: -32602, Message: "无效 tools/call 参数"},
			}
		}
		resText, isErr := executeTool(params.Name, params.Arguments, defaultNode, via)
		return rpcResponse{
			JSONRPC: "2.0",
			ID:      req.ID,
			Result: map[string]any{
				"content": []map[string]any{
					{"type": "text", "text": resText},
				},
				"isError": isErr,
			},
		}

	case "resources/list":
		return rpcResponse{
			JSONRPC: "2.0",
			ID:      req.ID,
			Result: map[string]any{
				"resources": []map[string]any{
					{
						"uri":         "espbridge://nodes",
						"name":        "已配对 Android 节点列表",
						"description": "本机已保存的 Android 转接节点与通道地址（Token 已脱敏）",
						"mimeType":    "application/json",
					},
					{
						"uri":         "espbridge://devices",
						"name":        "当前节点 ESP32 USB 设备",
						"description": "目标 Android 节点上已识别的串口设备列表",
						"mimeType":    "application/json",
					},
					{
						"uri":         "espbridge://device/partitions",
						"name":        "片内 Flash 分区表",
						"description": "默认 ESP32 设备 0x8000 分区布局",
						"mimeType":    "application/json",
					},
				},
			},
		}

	case "resources/read":
		var params struct {
			URI string `json:"uri"`
		}
		if err := json.Unmarshal(req.Params, &params); err != nil || strings.TrimSpace(params.URI) == "" {
			return rpcResponse{
				JSONRPC: "2.0",
				ID:      req.ID,
				Error:   &rpcError{Code: -32602, Message: "无效 resources/read 参数，需要 uri"},
			}
		}
		text, err := readMCPResource(params.URI, defaultNode, via)
		if err != nil {
			return rpcResponse{
				JSONRPC: "2.0",
				ID:      req.ID,
				Error:   &rpcError{Code: -32002, Message: err.Error()},
			}
		}
		return rpcResponse{
			JSONRPC: "2.0",
			ID:      req.ID,
			Result: map[string]any{
				"contents": []map[string]any{
					{
						"uri":      params.URI,
						"mimeType": "application/json",
						"text":     text,
					},
				},
			},
		}

	case "prompts/list":
		return rpcResponse{
			JSONRPC: "2.0",
			ID:      req.ID,
			Result: map[string]any{
				"prompts": promptDefinitions(),
			},
		}

	case "prompts/get":
		var params struct {
			Name      string         `json:"name"`
			Arguments map[string]any `json:"arguments"`
		}
		if err := json.Unmarshal(req.Params, &params); err != nil || strings.TrimSpace(params.Name) == "" {
			return rpcResponse{
				JSONRPC: "2.0",
				ID:      req.ID,
				Error:   &rpcError{Code: -32602, Message: "无效 prompts/get 参数，需要 name"},
			}
		}
		res, ok := buildPrompt(params.Name, params.Arguments)
		if !ok {
			return rpcResponse{
				JSONRPC: "2.0",
				ID:      req.ID,
				Error:   &rpcError{Code: -32602, Message: "未知提示词模板: " + params.Name},
			}
		}
		return rpcResponse{JSONRPC: "2.0", ID: req.ID, Result: res}

	default:
		return rpcResponse{
			JSONRPC: "2.0",
			ID:      req.ID,
			Error:   &rpcError{Code: -32601, Message: "不支持的 MCP 方法: " + req.Method},
		}
	}
}

func readMCPResource(uri string, defaultNode string, via string) (string, error) {
	switch uri {
	case "espbridge://nodes":
		cfg, err := config.Load()
		if err != nil {
			return "", err
		}
		b, _ := json.MarshalIndent(sanitizedConfigSnapshot(cfg), "", "  ")
		return string(b), nil
	case "espbridge://devices":
		text, isErr := executeTool("list_devices", map[string]any{}, defaultNode, via)
		if isErr {
			return "", fmt.Errorf("%s", text)
		}
		return text, nil
	case "espbridge://device/partitions":
		text, isErr := executeTool("read_partitions", map[string]any{}, defaultNode, via)
		if isErr {
			return "", fmt.Errorf("%s", text)
		}
		return text, nil
	default:
		return "", fmt.Errorf("未知资源 URI: %s", uri)
	}
}

func promptDefinitions() []map[string]any {
	return []map[string]any{
		{
			"name":        "flash-and-debug",
			"description": "标准 ESP-IDF 刷写并验证启动串口日志闭环模板",
			"arguments": []map[string]any{
				{"name": "buildDir", "description": "ESP-IDF build 目录路径", "required": true},
				{"name": "untilRegex", "description": "期望匹配的启动成功正则", "required": false},
			},
		},
		{
			"name":        "diagnose-boot-crash",
			"description": "捕获并分析 ESP32 重启环路 / Guru Meditation / Brownout 异常",
			"arguments": []map[string]any{
				{"name": "timeoutSec", "description": "抓包监听时长（秒）", "required": false},
			},
		},
		{
			"name":        "backup-partition",
			"description": "在执行破坏性写擦前安全读取分区表并备份指定分区到本机",
			"arguments": []map[string]any{
				{"name": "partition", "description": "待备份分区名（如 nvs / otadata）", "required": true},
			},
		},
	}
}

func buildPrompt(name string, args map[string]any) (map[string]any, bool) {
	strArg := func(k, fallback string) string {
		if v, ok := args[k].(string); ok && strings.TrimSpace(v) != "" {
			return strings.TrimSpace(v)
		}
		return fallback
	}
	switch name {
	case "flash-and-debug":
		buildDir := strArg("buildDir", "<ESP-IDF buildDir>")
		regex := strArg("untilRegex", "app_main|wifi|GOT_IP|ready")
		msg := fmt.Sprintf(
			"请按顺序执行以下 ESP32 闭环调试步骤：\n"+
				"1. 先调用 `list_devices` 确认目标 USB 设备已连接且有权限；\n"+
				"2. 调用 `probe_chip` 核对目标芯片型号与熔丝状态；\n"+
				"3. 调用 `flash_and_monitor`（参数 buildDir=%q, untilRegex=%q, monitorTimeoutSec=15），一次性完成刷写、硬复位并捕获串口启动日志；\n"+
				"4. 若日志中出现 Panic / Guru Meditation / Backtrace，请结合源码定位并汇报。",
			buildDir, regex,
		)
		return map[string]any{
			"description": "ESP-IDF 一键刷写与启动日志闭环调试",
			"messages": []map[string]any{
				{"role": "user", "content": map[string]any{"type": "text", "text": msg}},
			},
		}, true

	case "diagnose-boot-crash":
		sec := strArg("timeoutSec", "12")
		msg := fmt.Sprintf(
			"请诊断当前 ESP32 的启动/运行异常：\n"+
				"1. 调用 `list_devices` 与 `node_status` 确认链路与手机电量稳定；\n"+
				"2. 调用 `read_serial_until`（untilRegex=\"Guru Meditation|Brownout|Backtrace|assert failed|rst:\", timeoutSec=%s）并结合 `reset_device`（mode=\"hard_reset\"）抓取完整复位堆栈；\n"+
				"3. 调用 `read_partitions` 确认是否存在 OTA/NVS 分区错位或损坏，给出修复建议。",
			sec,
		)
		return map[string]any{
			"description": "ESP32 启动崩溃诊断工作流",
			"messages": []map[string]any{
				{"role": "user", "content": map[string]any{"type": "text", "text": msg}},
			},
		}, true

	case "backup-partition":
		part := strArg("partition", "nvs")
		msg := fmt.Sprintf(
			"请安全备份 ESP32 分区 %q：\n"+
				"1. 调用 `read_partitions` 查找分区 %q 对应的 `offset` 与 `size`（十六进制或字节数）；\n"+
				"2. 调用 `dump_flash` 转储该精确区间到本地文件，并向用户汇报保存路径与 SHA-256 校验码。",
			part, part,
		)
		return map[string]any{
			"description": "危险写擦前安全备份指定分区",
			"messages": []map[string]any{
				{"role": "user", "content": map[string]any{"type": "text", "text": msg}},
			},
		}, true
	default:
		return nil, false
	}
}
