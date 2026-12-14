package mcp

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/checksum"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/client"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/config"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/idf"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/transport"
)

// ToolAnnotations 描述 MCP 工具的行为提示，供 Agent 客户端决定自动放行或二次确认。
type ToolAnnotations struct {
	Title           string `json:"title,omitempty"`
	ReadOnlyHint    bool   `json:"readOnlyHint"`
	DestructiveHint bool   `json:"destructiveHint"`
	IdempotentHint  bool   `json:"idempotentHint"`
	OpenWorldHint   bool   `json:"openWorldHint"`
}

// ToolDefinition 定义标准 MCP 工具元数据，同时供 agent export 导出为其他协议格式。
type ToolDefinition struct {
	Name        string          `json:"name"`
	Description string          `json:"description"`
	InputSchema map[string]any  `json:"inputSchema"`
	Annotations ToolAnnotations `json:"annotations"`
}

// ToolDefinitions 返回完整的 14 个 ESPBridge MCP 工具定义。
func ToolDefinitions() []ToolDefinition {
	obj := func(props map[string]any, req []string) map[string]any {
		if props == nil {
			props = map[string]any{}
		}
		res := map[string]any{
			"type":       "object",
			"properties": props,
		}
		if len(req) > 0 {
			res["required"] = req
		}
		return res
	}
	ro := func(title string) ToolAnnotations {
		return ToolAnnotations{Title: title, ReadOnlyHint: true, DestructiveHint: false, IdempotentHint: true, OpenWorldHint: false}
	}
	wr := func(title string, destructive bool, idempotent bool) ToolAnnotations {
		return ToolAnnotations{Title: title, ReadOnlyHint: false, DestructiveHint: destructive, IdempotentHint: idempotent, OpenWorldHint: false}
	}

	return []ToolDefinition{
		{
			Name:        "list_nodes",
			Description: "List paired Android bridge nodes and endpoints (tokens masked) / 列出已配对的 Android 转接节点与通道（Token 已脱敏）",
			InputSchema: obj(nil, nil),
			Annotations: ro("List Paired Nodes"),
		},
		{
			Name:        "discover_nodes",
			Description: "Discover local ADB Android devices and LAN mDNS (_espbridge._tcp) nodes / 扫描本地 ADB 设备与局域网 mDNS 节点",
			InputSchema: obj(map[string]any{
				"timeoutMs": map[string]any{"type": "integer", "description": "mDNS scan timeout in milliseconds (default 1200)"},
			}, nil),
			Annotations: ro("Discover ADB & LAN Nodes"),
		},
		{
			Name:        "node_status",
			Description: "Query Android node health, battery level, USB Host support, and attached device count / 查询节点硬件与连通状态",
			InputSchema: obj(map[string]any{
				"node": map[string]any{"type": "string", "description": "Optional target node name or ID"},
			}, nil),
			Annotations: ro("Query Android Node Status"),
		},
		{
			Name:        "list_devices",
			Description: "List ESP32 USB serial devices attached to the Android node with VID/PID and permission state / 列出已连 ESP32 设备",
			InputSchema: obj(map[string]any{
				"node": map[string]any{"type": "string", "description": "Optional target node name or ID"},
			}, nil),
			Annotations: ro("List USB Serial Devices"),
		},
		{
			Name:        "probe_chip",
			Description: "Probe target ESP32 chip model, architecture, and eFuse security flags / 探测芯片型号与安全熔丝状态",
			InputSchema: obj(map[string]any{
				"deviceId": map[string]any{"type": "integer", "description": "Optional ESP32 USB deviceId"},
				"force":    map[string]any{"type": "boolean", "description": "Forcefully take over active device lease"},
			}, nil),
			Annotations: ro("Probe ESP32 Chip"),
		},
		{
			Name:        "read_partitions",
			Description: "Read and parse the on-chip 0x8000 Flash partition table (nvs/otadata/app) / 读取片内 0x8000 分区表",
			InputSchema: obj(map[string]any{
				"deviceId": map[string]any{"type": "integer", "description": "Optional ESP32 USB deviceId"},
				"force":    map[string]any{"type": "boolean", "description": "Forcefully take over active device lease"},
			}, nil),
			Annotations: ro("Read Partition Table"),
		},
		{
			Name:        "read_serial_until",
			Description: "Non-blocking serial log monitor until regex matches, maxLines reached, or timeout / 非阻塞串口监听匹配",
			InputSchema: obj(map[string]any{
				"deviceId":   map[string]any{"type": "integer"},
				"baudRate":   map[string]any{"type": "integer", "description": "Serial baud rate (default 115200)"},
				"untilRegex": map[string]any{"type": "string", "description": "Stop immediately when a line matches this regex"},
				"maxLines":   map[string]any{"type": "integer", "description": "Maximum lines to collect (default 300)"},
				"timeoutSec": map[string]any{"type": "integer", "description": "Timeout in seconds (default 10)"},
			}, nil),
			Annotations: ro("Monitor Serial Output"),
		},
		{
			Name:        "dump_flash",
			Description: "Read a Flash offset/size range to a local file and return size and SHA-256 / 转储 Flash 区间到本地并校验哈希",
			InputSchema: obj(map[string]any{
				"deviceId":   map[string]any{"type": "integer"},
				"offset":     map[string]any{"type": "string", "description": "Start hex/decimal offset (e.g. 0x410000)"},
				"size":       map[string]any{"type": "string", "description": "Byte length to read (e.g. 0x2000)"},
				"outputPath": map[string]any{"type": "string", "description": "Optional local output path (defaults to temp dir)"},
				"force":      map[string]any{"type": "boolean"},
			}, []string{"offset", "size"}),
			Annotations: ro("Dump Flash Region"),
		},
		{
			Name:        "send_serial_frame",
			Description: "Send text or HEX frame (with optional xor/sum8/crc8/crc16-modbus) and optionally match reply / 发送串口文本或 CRC HEX 帧",
			InputSchema: obj(map[string]any{
				"deviceId":    map[string]any{"type": "integer"},
				"baudRate":    map[string]any{"type": "integer", "description": "Serial baud rate (default 115200)"},
				"text":        map[string]any{"type": "string", "description": "Text payload (mutually exclusive with hex)"},
				"hex":         map[string]any{"type": "string", "description": "Hex payload string (e.g. AA5501)"},
				"crc":         map[string]any{"type": "string", "enum": []string{"none", "xor", "sum8", "crc8", "crc16-modbus"}},
				"expectRegex": map[string]any{"type": "string", "description": "Optional response regex to wait for"},
				"timeoutSec":  map[string]any{"type": "integer", "description": "Wait timeout in seconds (default 3)"},
			}, nil),
			Annotations: wr("Send Serial Frame", false, false),
		},
		{
			Name:        "reset_device",
			Description: "Reset the target ESP32 chip (hard_reset / default_reset / usb_reset) / 远程复位 ESP32",
			InputSchema: obj(map[string]any{
				"deviceId": map[string]any{"type": "integer"},
				"mode":     map[string]any{"type": "string", "enum": []string{"hard_reset", "default_reset", "usb_reset"}},
				"force":    map[string]any{"type": "boolean"},
			}, nil),
			Annotations: wr("Reset ESP32 Device", false, true),
		},
		{
			Name:        "flash_bins",
			Description: "Flash binary files at explicit offsets (files items: {offset, path} or 'offset:path') / 按偏移刷写多分区二进制",
			InputSchema: obj(map[string]any{
				"deviceId":    map[string]any{"type": "integer"},
				"files":       map[string]any{"type": "array", "description": "List of {offset, path} or 'offset:path' items"},
				"baudRate":    map[string]any{"type": "integer", "description": "Flashing baud rate (default 921600)"},
				"flashMode":   map[string]any{"type": "string", "enum": []string{"keep", "qio", "qout", "dio", "dout"}},
				"flashFreq":   map[string]any{"type": "string", "enum": []string{"keep", "80m", "40m", "26m", "20m"}},
				"flashSize":   map[string]any{"type": "string", "description": "Flash size (detect|keep|4MB|8MB|16MB...)"},
				"beforeReset": map[string]any{"type": "string", "enum": []string{"default_reset", "usb_reset", "no_reset"}},
				"afterReset":  map[string]any{"type": "string", "enum": []string{"hard_reset", "no_reset", "no_reset_stub"}},
				"useStub":     map[string]any{"type": "boolean", "description": "Upload RAM flasher stub (default true)"},
				"compress":    map[string]any{"type": "boolean", "description": "Use zlib compression (default true)"},
				"verifyMd5":   map[string]any{"type": "boolean", "description": "Verify MD5 after write (default true)"},
				"force":       map[string]any{"type": "boolean"},
			}, []string{"files"}),
			Annotations: wr("Flash Binary Images", true, true),
		},
		{
			Name:        "flash_idf_build",
			Description: "Parse an ESP-IDF build directory (flasher_args.json) and flash all partitions / 解析并刷写 ESP-IDF 构建目录",
			InputSchema: obj(map[string]any{
				"deviceId":   map[string]any{"type": "integer"},
				"buildDir":   map[string]any{"type": "string", "description": "Path to ESP-IDF build directory containing flasher_args.json"},
				"baudRate":   map[string]any{"type": "integer"},
				"afterReset": map[string]any{"type": "string", "enum": []string{"hard_reset", "no_reset", "no_reset_stub"}},
				"useStub":    map[string]any{"type": "boolean"},
				"compress":   map[string]any{"type": "boolean"},
				"force":      map[string]any{"type": "boolean"},
			}, []string{"buildDir"}),
			Annotations: wr("Flash ESP-IDF Build", true, true),
		},
		{
			Name:        "erase_flash",
			Description: "Erase a named partition, offset+size range, or entire flash (requires confirmEraseAll=true) / 擦除分区或 Flash",
			InputSchema: obj(map[string]any{
				"deviceId":        map[string]any{"type": "integer"},
				"partition":       map[string]any{"type": "string", "description": "Partition label (e.g. otadata, nvs)"},
				"offset":          map[string]any{"type": "string", "description": "Hex/decimal start offset (e.g. 0x410000)"},
				"size":            map[string]any{"type": "string", "description": "Byte length to erase (e.g. 0x2000)"},
				"eraseAll":        map[string]any{"type": "boolean", "description": "Erase entire flash chip"},
				"confirmEraseAll": map[string]any{"type": "boolean", "description": "Safety guard: must be true when eraseAll=true"},
				"force":           map[string]any{"type": "boolean"},
			}, nil),
			Annotations: wr("Erase Flash Region", true, true),
		},
		{
			Name:        "flash_and_monitor",
			Description: "Closed-loop tool: flash firmware (buildDir or files), reset, and capture boot serial logs / 刷写并自动捕获启动日志",
			InputSchema: obj(map[string]any{
				"deviceId":          map[string]any{"type": "integer"},
				"buildDir":          map[string]any{"type": "string", "description": "ESP-IDF build directory (either buildDir or files)"},
				"files":             map[string]any{"type": "array", "description": "Custom flash entries (either files or buildDir)"},
				"baudRate":          map[string]any{"type": "integer", "description": "Flashing baud rate (default 921600)"},
				"serialBaud":        map[string]any{"type": "integer", "description": "Monitor baud rate (default 115200)"},
				"afterReset":        map[string]any{"type": "string", "enum": []string{"hard_reset", "no_reset", "no_reset_stub"}},
				"resetWaitMs":       map[string]any{"type": "integer", "description": "Milliseconds to wait after reset before monitoring (default 1500)"},
				"untilRegex":        map[string]any{"type": "string", "description": "Regex to stop serial monitoring when matched"},
				"monitorTimeoutSec": map[string]any{"type": "integer", "description": "Monitor timeout in seconds (default 15)"},
				"monitorLines":      map[string]any{"type": "integer", "description": "Max serial lines to capture (default 120)"},
				"force":             map[string]any{"type": "boolean"},
			}, nil),
			Annotations: wr("Flash and Monitor Boot Logs", true, false),
		},
	}
}

func connectClient(defaultNode string, via string, overrideNode string, timeout time.Duration) (*client.Client, config.NodeProfile, transport.ResolvedEndpoint, error) {
	cfg, err := config.Load()
	if err != nil {
		return nil, config.NodeProfile{}, transport.ResolvedEndpoint{}, err
	}
	target := strings.TrimSpace(overrideNode)
	if target == "" {
		target = defaultNode
	}
	prof, err := cfg.ResolveNode(target)
	if err != nil {
		return nil, config.NodeProfile{}, transport.ResolvedEndpoint{}, err
	}
	ep, err := transport.ResolveEndpoint(prof, via)
	if err != nil {
		return nil, config.NodeProfile{}, transport.ResolvedEndpoint{}, err
	}
	pin := ""
	if ep.Channel == "lan" {
		pin = prof.CertSHA256
	}
	if timeout <= 0 {
		timeout = 60 * time.Second
	}
	return client.New(ep.BaseURL, prof.Token, pin, timeout), prof, ep, nil
}

func resolveDevice(ctx context.Context, cli *client.Client, args map[string]any) (int, error) {
	if v, ok := args["deviceId"].(float64); ok && v > 0 {
		return int(v), nil
	}
	devs, err := cli.ListDevices(ctx)
	if err != nil {
		return 0, err
	}
	if len(devs) == 0 {
		return 0, fmt.Errorf("未检测到连接的 ESP32 设备")
	}
	return devs[0].DeviceID, nil
}

func executeTool(name string, args map[string]any, defaultNode string, via string) (string, bool) {
	if args == nil {
		args = map[string]any{}
	}
	ctx, cancel := context.WithTimeout(context.Background(), 150*time.Second)
	defer cancel()

	toJSON := func(v any) (string, bool) {
		b, _ := json.MarshalIndent(v, "", "  ")
		return string(b), false
	}
	nodeOverride, _ := args["node"].(string)
	force, _ := args["force"].(bool)

	switch name {
	case "list_nodes":
		cfg, err := config.Load()
		if err != nil {
			return err.Error(), true
		}
		return toJSON(sanitizedConfigSnapshot(cfg))

	case "discover_nodes":
		timeoutMs := 1200
		if v, ok := args["timeoutMs"].(float64); ok && v > 0 {
			timeoutMs = int(v)
		}
		adbDevs, adbErr := transport.DiscoverADB()
		lanSvcs, lanErr := transport.DiscoverLAN(time.Duration(timeoutMs) * time.Millisecond)
		payload := map[string]any{
			"adb": adbDevs,
			"lan": lanSvcs,
		}
		if adbErr != nil {
			payload["adbError"] = adbErr.Error()
		}
		if lanErr != nil {
			payload["lanError"] = lanErr.Error()
		}
		return toJSON(payload)

	case "node_status":
		cli, _, ep, err := connectClient(defaultNode, via, nodeOverride, 15*time.Second)
		if err != nil {
			return err.Error(), true
		}
		info, err := cli.NodeInfo(ctx)
		if err != nil {
			return err.Error(), true
		}
		return toJSON(map[string]any{"channel": ep.Channel, "node": info})

	case "list_devices":
		cli, _, _, err := connectClient(defaultNode, via, nodeOverride, 30*time.Second)
		if err != nil {
			return err.Error(), true
		}
		devs, err := cli.ListDevices(ctx)
		if err != nil {
			return err.Error(), true
		}
		return toJSON(devs)

	case "probe_chip":
		cli, _, _, err := connectClient(defaultNode, via, nodeOverride, 60*time.Second)
		if err != nil {
			return err.Error(), true
		}
		devID, err := resolveDevice(ctx, cli, args)
		if err != nil {
			return err.Error(), true
		}
		if _, err := cli.AcquireLease(ctx, devID, 60, force); err != nil {
			return err.Error(), true
		}
		defer func() { _ = cli.ReleaseLease(context.Background(), devID) }()
		res, err := cli.ProbeDevice(ctx, devID)
		if err != nil {
			return err.Error(), true
		}
		return toJSON(res)

	case "read_partitions":
		cli, _, _, err := connectClient(defaultNode, via, nodeOverride, 60*time.Second)
		if err != nil {
			return err.Error(), true
		}
		devID, err := resolveDevice(ctx, cli, args)
		if err != nil {
			return err.Error(), true
		}
		if _, err := cli.AcquireLease(ctx, devID, 60, force); err != nil {
			return err.Error(), true
		}
		defer func() { _ = cli.ReleaseLease(context.Background(), devID) }()
		res, err := cli.ReadPartitions(ctx, devID)
		if err != nil {
			return err.Error(), true
		}
		return toJSON(res)

	case "read_serial_until":
		cli, _, _, err := connectClient(defaultNode, via, nodeOverride, 60*time.Second)
		if err != nil {
			return err.Error(), true
		}
		devID, err := resolveDevice(ctx, cli, args)
		if err != nil {
			return err.Error(), true
		}
		baud := 115200
		if b, ok := args["baudRate"].(float64); ok && b > 0 {
			baud = int(b)
		}
		until, _ := args["untilRegex"].(string)
		maxLines := 300
		if m, ok := args["maxLines"].(float64); ok && m > 0 {
			maxLines = int(m)
		}
		sec := 10
		if s, ok := args["timeoutSec"].(float64); ok && s > 0 {
			sec = int(s)
		}
		res, err := cli.MonitorSerial(ctx, devID, baud, until, maxLines, time.Duration(sec)*time.Second, nil)
		if err != nil {
			return err.Error(), true
		}
		return toJSON(res)

	case "dump_flash":
		offRaw, _ := args["offset"].(string)
		sizeRaw, _ := args["size"].(string)
		off, err := idf.ParseOffset(offRaw)
		if err != nil {
			return fmt.Sprintf("非法 offset: %v", err), true
		}
		sz, err := idf.ParseOffset(sizeRaw)
		if err != nil || sz <= 0 {
			return fmt.Sprintf("非法 size: %s", sizeRaw), true
		}
		cli, _, _, err := connectClient(defaultNode, via, nodeOverride, 90*time.Second)
		if err != nil {
			return err.Error(), true
		}
		devID, err := resolveDevice(ctx, cli, args)
		if err != nil {
			return err.Error(), true
		}
		if _, err := cli.AcquireLease(ctx, devID, 90, force); err != nil {
			return err.Error(), true
		}
		defer func() { _ = cli.ReleaseLease(context.Background(), devID) }()

		data, err := cli.DumpFlash(ctx, devID, off, sz)
		if err != nil {
			return err.Error(), true
		}
		outPath, _ := args["outputPath"].(string)
		outPath = strings.TrimSpace(outPath)
		if outPath == "" {
			outPath = filepath.Join(os.TempDir(), fmt.Sprintf("espbridge_dump_0x%x_%d.bin", off, time.Now().UnixMilli()))
		}
		if err := os.MkdirAll(filepath.Dir(outPath), 0o755); err != nil {
			return err.Error(), true
		}
		if err := os.WriteFile(outPath, data, 0o644); err != nil {
			return err.Error(), true
		}
		sum := sha256.Sum256(data)
		return toJSON(map[string]any{
			"outputPath": outPath,
			"offset":     fmt.Sprintf("0x%X", off),
			"size":       len(data),
			"sha256":     hex.EncodeToString(sum[:]),
		})

	case "send_serial_frame":
		cli, _, _, err := connectClient(defaultNode, via, nodeOverride, 30*time.Second)
		if err != nil {
			return err.Error(), true
		}
		devID, err := resolveDevice(ctx, cli, args)
		if err != nil {
			return err.Error(), true
		}
		baud := 115200
		if b, ok := args["baudRate"].(float64); ok && b > 0 {
			baud = int(b)
		}
		var payload []byte
		if hexStr, ok := args["hex"].(string); ok && strings.TrimSpace(hexStr) != "" {
			payload, err = checksum.ParseHex(hexStr)
			if err != nil {
				return err.Error(), true
			}
		} else if txt, ok := args["text"].(string); ok && txt != "" {
			payload = []byte(txt)
		} else {
			return "请指定 text 或 hex 载荷", true
		}
		if crcAlg, ok := args["crc"].(string); ok && crcAlg != "" && crcAlg != "none" {
			cBytes, err := checksum.Compute(crcAlg, payload)
			if err != nil {
				return err.Error(), true
			}
			payload = append(payload, cBytes...)
		}
		expect, _ := args["expectRegex"].(string)
		sec := 3
		if s, ok := args["timeoutSec"].(float64); ok && s > 0 {
			sec = int(s)
		}
		res, err := cli.SendAndExpect(ctx, devID, baud, payload, expect, time.Duration(sec)*time.Second)
		if err != nil {
			return err.Error(), true
		}
		return toJSON(res)

	case "reset_device":
		cli, _, _, err := connectClient(defaultNode, via, nodeOverride, 30*time.Second)
		if err != nil {
			return err.Error(), true
		}
		devID, err := resolveDevice(ctx, cli, args)
		if err != nil {
			return err.Error(), true
		}
		if _, err := cli.AcquireLease(ctx, devID, 30, force); err != nil {
			return err.Error(), true
		}
		defer func() { _ = cli.ReleaseLease(context.Background(), devID) }()

		mode, _ := args["mode"].(string)
		if mode == "" {
			mode = "hard_reset"
		}
		if err := cli.ResetDevice(ctx, devID, mode, nil, nil); err != nil {
			return err.Error(), true
		}
		return `{"ok":true}`, false

	case "flash_bins":
		inputs, err := parseMCPFlashFiles(args["files"])
		if err != nil {
			return err.Error(), true
		}
		st, errMsg := runMCPFlash(ctx, defaultNode, via, args, inputs, client.FlashOptions{})
		if errMsg != "" {
			return errMsg, true
		}
		return toJSON(st)

	case "flash_idf_build":
		buildDir, _ := args["buildDir"].(string)
		inputs, idfOpts, err := loadIDFInputs(buildDir)
		if err != nil {
			return err.Error(), true
		}
		st, errMsg := runMCPFlash(ctx, defaultNode, via, args, inputs, idfOpts)
		if errMsg != "" {
			return errMsg, true
		}
		return toJSON(st)

	case "erase_flash":
		eraseAll, _ := args["eraseAll"].(bool)
		confirmAll, _ := args["confirmEraseAll"].(bool)
		partition, _ := args["partition"].(string)
		partition = strings.TrimSpace(partition)
		offStr, _ := args["offset"].(string)
		sizeStr, _ := args["size"].(string)

		if eraseAll && !confirmAll {
			return "安全保护拦截：执行全片擦除 (eraseAll=true) 必须显式传入 confirmEraseAll=true", true
		}
		var offPtr, sizePtr *int64
		if strings.TrimSpace(offStr) != "" || strings.TrimSpace(sizeStr) != "" {
			off, err := idf.ParseOffset(offStr)
			if err != nil {
				return fmt.Sprintf("非法 offset: %v", err), true
			}
			sz, err := idf.ParseOffset(sizeStr)
			if err != nil || sz <= 0 {
				return fmt.Sprintf("非法 size: %s", sizeStr), true
			}
			offPtr = &off
			sizePtr = &sz
		} else if !eraseAll && partition == "" {
			return "请指定 partition、offset+size 或 eraseAll+confirmEraseAll", true
		}

		cli, _, _, err := connectClient(defaultNode, via, nodeOverride, 90*time.Second)
		if err != nil {
			return err.Error(), true
		}
		devID, err := resolveDevice(ctx, cli, args)
		if err != nil {
			return err.Error(), true
		}
		if _, err := cli.AcquireLease(ctx, devID, 90, force); err != nil {
			return err.Error(), true
		}
		defer func() { _ = cli.ReleaseLease(context.Background(), devID) }()

		if err := cli.EraseDevice(ctx, devID, eraseAll, partition, offPtr, sizePtr); err != nil {
			return err.Error(), true
		}
		return toJSON(map[string]any{"erased": true, "partition": partition, "eraseAll": eraseAll})

	case "flash_and_monitor":
		buildDir, _ := args["buildDir"].(string)
		var inputs []mcpFlashFile
		var baseOpts client.FlashOptions
		var err error
		if strings.TrimSpace(buildDir) != "" {
			inputs, baseOpts, err = loadIDFInputs(buildDir)
			if err != nil {
				return err.Error(), true
			}
		} else if args["files"] != nil {
			inputs, err = parseMCPFlashFiles(args["files"])
			if err != nil {
				return err.Error(), true
			}
		} else {
			return "请提供 buildDir 或 files 之一", true
		}

		st, errMsg := runMCPFlash(ctx, defaultNode, via, args, inputs, baseOpts)
		if errMsg != "" {
			return errMsg, true
		}

		waitMs := 1500
		if w, ok := args["resetWaitMs"].(float64); ok && w >= 0 {
			waitMs = int(w)
		}
		if waitMs > 0 {
			time.Sleep(time.Duration(waitMs) * time.Millisecond)
		}

		serialBaud := 115200
		if b, ok := args["serialBaud"].(float64); ok && b > 0 {
			serialBaud = int(b)
		}
		until, _ := args["untilRegex"].(string)
		monSec := 15
		if s, ok := args["monitorTimeoutSec"].(float64); ok && s > 0 {
			monSec = int(s)
		}
		monLines := 120
		if l, ok := args["monitorLines"].(float64); ok && l > 0 {
			monLines = int(l)
		}

		cli, _, _, err := connectClient(defaultNode, via, nodeOverride, 60*time.Second)
		if err != nil {
			return toJSON(map[string]any{"flash": st, "monitorError": err.Error()})
		}
		devID, err := resolveDevice(ctx, cli, args)
		if err != nil {
			return toJSON(map[string]any{"flash": st, "monitorError": err.Error()})
		}
		monRes, monErr := cli.MonitorSerial(ctx, devID, serialBaud, until, monLines, time.Duration(monSec)*time.Second, nil)
		out := map[string]any{"flash": st, "monitor": monRes}
		if monErr != nil {
			out["monitorError"] = monErr.Error()
		}
		return toJSON(out)

	default:
		return "未知工具: " + name, true
	}
}

type mcpFlashFile struct {
	Offset int64
	Path   string
}

func loadIDFInputs(buildDir string) ([]mcpFlashFile, client.FlashOptions, error) {
	manifest, err := idf.ParseBuildDir(buildDir)
	if err != nil {
		return nil, client.FlashOptions{}, err
	}
	inputs := make([]mcpFlashFile, 0, len(manifest.Files))
	for _, f := range manifest.Files {
		inputs = append(inputs, mcpFlashFile{Offset: f.Offset, Path: f.Path})
	}
	opts := client.FlashOptions{
		FlashMode:   strings.ToUpper(manifest.Settings.FlashMode),
		FlashFreq:   mapMCPFreqEnum(manifest.Settings.FlashFreq),
		FlashSize:   manifest.Settings.FlashSize,
		BeforeReset: strings.ToUpper(manifest.Extra.Before),
		AfterReset:  strings.ToUpper(manifest.Extra.After),
		UseStub:     true,
		Compress:    true,
		VerifyMD5:   true,
	}
	if manifest.Extra.Stub != nil {
		opts.UseStub = *manifest.Extra.Stub
	}
	return inputs, opts, nil
}

func parseMCPFlashFiles(raw any) ([]mcpFlashFile, error) {
	items, ok := raw.([]any)
	if !ok || len(items) == 0 {
		return nil, fmt.Errorf("files 参数必须是非空数组")
	}
	parseOffset := func(v any) (int64, error) {
		switch t := v.(type) {
		case float64:
			if t < 0 {
				return 0, fmt.Errorf("offset 不能为负数")
			}
			return int64(t), nil
		case string:
			val, err := strconv.ParseInt(strings.TrimSpace(t), 0, 64)
			if err != nil || val < 0 {
				return 0, fmt.Errorf("无效偏移量: %q", t)
			}
			return val, nil
		default:
			return 0, fmt.Errorf("缺少合法 offset 字段")
		}
	}

	out := make([]mcpFlashFile, 0, len(items))
	for _, item := range items {
		switch elem := item.(type) {
		case map[string]any:
			off, err := parseOffset(elem["offset"])
			if err != nil {
				return nil, err
			}
			path, _ := elem["path"].(string)
			path = strings.TrimSpace(path)
			if path == "" {
				return nil, fmt.Errorf("file 对象缺少 path 字段")
			}
			out = append(out, mcpFlashFile{Offset: off, Path: path})
		case string:
			idx := strings.IndexByte(elem, ':')
			if idx <= 0 || idx >= len(elem)-1 {
				return nil, fmt.Errorf("无效刷写条目 %q，格式应为 offset:path", elem)
			}
			off, err := parseOffset(elem[:idx])
			if err != nil {
				return nil, err
			}
			out = append(out, mcpFlashFile{Offset: off, Path: strings.TrimSpace(elem[idx+1:])})
		default:
			return nil, fmt.Errorf("不支持的 files 元素类型")
		}
	}
	return out, nil
}

func runMCPFlash(
	ctx context.Context,
	defaultNode string,
	via string,
	args map[string]any,
	inputs []mcpFlashFile,
	base client.FlashOptions,
) (*client.FlashJobStatus, string) {
	opts := base
	if opts.BaudRate == 0 {
		opts.BaudRate = 921600
	}
	if opts.FlashMode == "" {
		opts.FlashMode = "KEEP"
	}
	if opts.FlashFreq == "" {
		opts.FlashFreq = "KEEP"
	}
	if opts.FlashSize == "" {
		opts.FlashSize = "detect"
	}
	if opts.BeforeReset == "" {
		opts.BeforeReset = "DEFAULT_RESET"
	}
	if opts.AfterReset == "" {
		opts.AfterReset = "HARD_RESET"
	}
	// 默认开启 Stub/Compress/Verify（除非 base 是明确从 manifest 覆盖且 False）
	if _, hasStubArg := args["useStub"]; hasStubArg {
		if b, ok := args["useStub"].(bool); ok {
			opts.UseStub = b
		}
	} else if base.FlashMode == "" {
		opts.UseStub = true
	}
	if _, hasCompArg := args["compress"]; hasCompArg {
		if b, ok := args["compress"].(bool); ok {
			opts.Compress = b
		}
	} else if base.FlashMode == "" {
		opts.Compress = true
	}
	if _, hasVerArg := args["verifyMd5"]; hasVerArg {
		if b, ok := args["verifyMd5"].(bool); ok {
			opts.VerifyMD5 = b
		}
	} else if base.FlashMode == "" {
		opts.VerifyMD5 = true
	}

	if b, ok := args["baudRate"].(float64); ok && b > 0 {
		opts.BaudRate = int(b)
	}
	if fm, ok := args["flashMode"].(string); ok && strings.TrimSpace(fm) != "" {
		opts.FlashMode = strings.ToUpper(strings.TrimSpace(fm))
	}
	if ff, ok := args["flashFreq"].(string); ok && strings.TrimSpace(ff) != "" {
		opts.FlashFreq = mapMCPFreqEnum(ff)
	}
	if fs, ok := args["flashSize"].(string); ok && strings.TrimSpace(fs) != "" {
		opts.FlashSize = strings.TrimSpace(fs)
	}
	if br, ok := args["beforeReset"].(string); ok && strings.TrimSpace(br) != "" {
		opts.BeforeReset = strings.ToUpper(strings.TrimSpace(br))
	}
	if ar, ok := args["afterReset"].(string); ok && strings.TrimSpace(ar) != "" {
		switch ar {
		case "hard_reset", "no_reset", "no_reset_stub":
			opts.AfterReset = strings.ToUpper(ar)
		default:
			return nil, fmt.Sprintf("不支持的 afterReset 模式: %s", ar)
		}
	}

	nodeOverride, _ := args["node"].(string)
	force, _ := args["force"].(bool)
	cli, _, _, err := connectClient(defaultNode, via, nodeOverride, 120*time.Second)
	if err != nil {
		return nil, err.Error()
	}
	devID, err := resolveDevice(ctx, cli, args)
	if err != nil {
		return nil, err.Error()
	}
	if _, err := cli.AcquireLease(ctx, devID, 150, force); err != nil {
		return nil, err.Error()
	}
	defer func() { _ = cli.ReleaseLease(context.Background(), devID) }()

	refs := make([]client.FlashRegionRef, 0, len(inputs))
	for _, f := range inputs {
		raw, err := os.ReadFile(f.Path)
		if err != nil {
			return nil, err.Error()
		}
		sha, _, err := cli.UploadBlobIfNeeded(ctx, raw)
		if err != nil {
			return nil, err.Error()
		}
		refs = append(refs, client.FlashRegionRef{Offset: f.Offset, SHA256: sha, Label: filepath.Base(f.Path)})
	}

	jobID, err := cli.StartFlashJob(ctx, devID, client.FlashJobRequest{
		Regions: refs,
		Options: opts,
	})
	if err != nil {
		return nil, err.Error()
	}
	finalSt, err := cli.StreamJobEvents(ctx, jobID, nil)
	if err != nil {
		return nil, err.Error()
	}
	return finalSt, ""
}

func mapMCPFreqEnum(raw string) string {
	switch strings.ToLower(strings.TrimSpace(raw)) {
	case "80m":
		return "FREQ_80M"
	case "40m":
		return "FREQ_40M"
	case "26m":
		return "FREQ_26M"
	case "20m":
		return "FREQ_20M"
	default:
		return "KEEP"
	}
}

func sanitizedConfigSnapshot(cfg *config.Config) map[string]any {
	nodes := make([]map[string]any, 0, len(cfg.Nodes))
	for k, n := range cfg.Nodes {
		maskedTok := ""
		if len(n.Token) > 12 {
			maskedTok = n.Token[:12] + "..."
		} else if n.Token != "" {
			maskedTok = "***"
		}
		nodes = append(nodes, map[string]any{
			"key":        k,
			"nodeId":     n.NodeID,
			"name":       n.Name,
			"scope":      n.Scope,
			"tokenMask":  maskedTok,
			"certSha256": n.CertSHA256,
			"endpoints":  n.Endpoints,
		})
	}
	return map[string]any{
		"defaultNode": cfg.DefaultNode,
		"language":    cfg.Language,
		"nodes":       nodes,
	}
}
