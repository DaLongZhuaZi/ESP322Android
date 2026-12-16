package tui

import (
	"context"
	"strings"
	"testing"

	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/i18n"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/serialbridge"
	tea "github.com/charmbracelet/bubbletea"
)

func TestSerialBridgeViewEventsAndLanguageToggle(t *testing.T) {
	i18n.SetLang(i18n.LangZH)
	defer i18n.SetLang(i18n.LangZH)

	cancelled := false
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	ch := make(chan serialbridge.BridgeEvent, 16)
	m := newBridgeModel(ctx, BridgeViewConfig{
		NodeName:    "2405CPX3DC",
		Channel:     "local",
		DeviceID:    1002,
		DefaultBaud: 115200,
		RFC2217Addr: "127.0.0.1:4000",
		PTYPath:     "~/ttyESP0",
		Cancel: func() {
			cancelled = true
			cancel()
		},
	}, ch)

	// 模拟窗口尺寸与监听/连接/控制/流量事件
	_, _ = m.Update(tea.WindowSizeMsg{Width: 100, Height: 30})
	_, _ = m.Update(bridgeEventMsg{ok: true, ev: serialbridge.BridgeEvent{
		Kind:    serialbridge.EventRFCListen,
		Addr:    "127.0.0.1:4000",
		Message: "RFC 2217 listening",
	}})
	_, _ = m.Update(bridgeEventMsg{ok: true, ev: serialbridge.BridgeEvent{
		Kind:     serialbridge.EventPTYReady,
		PTYLink:  "/data/user/ttyESP0",
		PTYSlave: "/dev/pts/3",
		BaudRate: 115200,
		Message:  "PTY ready",
	}})
	dtrVal := false
	rtsVal := true
	_, _ = m.Update(bridgeEventMsg{ok: true, ev: serialbridge.BridgeEvent{
		Kind:     serialbridge.EventControl,
		BaudRate: 921600,
		DTR:      &dtrVal,
		RTS:      &rtsVal,
		Message:  "Baud changed",
	}})
	_, _ = m.Update(bridgeEventMsg{ok: true, ev: serialbridge.BridgeEvent{
		Kind:    serialbridge.EventTraffic,
		TxDelta: 2048,
		RxDelta: 512,
	}})

	viewZH := m.View()
	if !strings.Contains(viewZH, "921600 bps") || !strings.Contains(viewZH, "DTR=LOW") || !strings.Contains(viewZH, "RTS=HIGH") {
		t.Fatalf("状态面板未正确渲染控制参数:\n%s", viewZH)
	}
	if !strings.Contains(viewZH, "2.0 KiB") || !strings.Contains(viewZH, "512 B") || !strings.Contains(viewZH, "/dev/pts/3") {
		t.Fatalf("状态面板未正确渲染流量或 PTY 目标:\n%s", viewZH)
	}
	if !strings.Contains(viewZH, "安全退出释放租约") {
		t.Fatalf("中文底栏退出提示缺失:\n%s", viewZH)
	}

	// 按 l 切换为英文
	_, _ = m.Update(tea.KeyMsg{Type: tea.KeyRunes, Runes: []rune{'l'}})
	viewEN := m.View()
	if !strings.Contains(viewEN, "Exit & Release Lease") || !strings.Contains(viewEN, "ESPBridge Serial Bridge") {
		t.Fatalf("切换英文视图失败:\n%s", viewEN)
	}

	// 按 c 清空日志
	_, _ = m.Update(tea.KeyMsg{Type: tea.KeyRunes, Runes: []rune{'c'}})
	if len(m.logs) != 1 || !strings.Contains(m.logs[0], "Log cleared") {
		t.Fatalf("清空日志状态异常: %+v", m.logs)
	}

	// 按 q 触发 Cancel 与退出
	_, cmd := m.Update(tea.KeyMsg{Type: tea.KeyRunes, Runes: []rune{'q'}})
	if !cancelled {
		t.Fatalf("期望按 q 调用 Cancel 回调释放设备租约")
	}
	if cmd == nil {
		t.Fatalf("期望返回 tea.Quit 命令")
	}
}
