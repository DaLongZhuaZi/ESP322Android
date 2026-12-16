package tui

import (
	"context"
	"fmt"
	"strings"
	"time"

	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/i18n"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/serialbridge"
	"github.com/charmbracelet/bubbles/viewport"
	tea "github.com/charmbracelet/bubbletea"
	"github.com/charmbracelet/lipgloss"
)

// BridgeViewConfig 配置独立运行的串口桥接全屏控制台页面。
type BridgeViewConfig struct {
	NodeName    string
	Channel     string
	DeviceID    int
	DefaultBaud int
	RFC2217Addr string
	PTYPath     string
	Cancel      context.CancelFunc
}

type bridgeEventMsg struct {
	ev serialbridge.BridgeEvent
	ok bool
}

type bridgeTickMsg time.Time
type bridgeCtxDoneMsg struct{}

type bridgeModel struct {
	ctx    context.Context
	cfg    BridgeViewConfig
	events <-chan serialbridge.BridgeEvent

	width   int
	height  int
	started time.Time

	rfcListening bool
	rfcBoundAddr string
	rfcPeer      string
	ptyReady     bool
	ptyLink      string
	ptySlave     string
	baudRate     int
	dtr          *bool
	rts          *bool
	txBytes      int64
	rxBytes      int64

	autoScroll bool
	exiting    bool
	vp         viewport.Model
	logs       []string
}

func newBridgeModel(ctx context.Context, cfg BridgeViewConfig, events <-chan serialbridge.BridgeEvent) *bridgeModel {
	baud := cfg.DefaultBaud
	if baud <= 0 {
		baud = 115200
	}
	vp := viewport.New(76, 12)
	m := &bridgeModel{
		ctx:          ctx,
		cfg:          cfg,
		events:       events,
		started:      time.Now(),
		rfcBoundAddr: cfg.RFC2217Addr,
		ptyLink:      cfg.PTYPath,
		baudRate:     baud,
		autoScroll:   true,
		vp:           vp,
	}
	m.appendLog("INFO", i18n.T("cli.serial_bridge.connected", cfg.NodeName, cfg.Channel, cfg.DeviceID))
	if cfg.RFC2217Addr != "" {
		m.appendLog("TIP", i18n.T("tui.bridge.guide_rfc", cfg.RFC2217Addr, cfg.RFC2217Addr))
	}
	if cfg.PTYPath != "" {
		m.appendLog("TIP", i18n.T("tui.bridge.guide_pty", baud, cfg.PTYPath))
	}
	return m
}

func (m *bridgeModel) Init() tea.Cmd {
	return tea.Batch(
		listenBridgeEventCmd(m.events),
		tickBridgeCmd(),
		waitBridgeCtxCmd(m.ctx),
	)
}

func listenBridgeEventCmd(ch <-chan serialbridge.BridgeEvent) tea.Cmd {
	if ch == nil {
		return nil
	}
	return func() tea.Msg {
		ev, ok := <-ch
		return bridgeEventMsg{ev: ev, ok: ok}
	}
}

func tickBridgeCmd() tea.Cmd {
	return tea.Tick(time.Second, func(t time.Time) tea.Msg {
		return bridgeTickMsg(t)
	})
}

func waitBridgeCtxCmd(ctx context.Context) tea.Cmd {
	if ctx == nil {
		return nil
	}
	return func() tea.Msg {
		<-ctx.Done()
		return bridgeCtxDoneMsg{}
	}
}

func (m *bridgeModel) appendLog(level string, text string) {
	if strings.TrimSpace(text) == "" {
		return
	}
	ts := time.Now().Format("15:04:05")
	line := fmt.Sprintf("[%s] [%s] %s", ts, level, text)
	m.logs = append(m.logs, line)
	const maxBridgeLogLines = 800
	if len(m.logs) > maxBridgeLogLines {
		m.logs = m.logs[len(m.logs)-maxBridgeLogLines:]
	}
	m.refreshViewport()
}

func (m *bridgeModel) refreshViewport() {
	styled := make([]string, 0, len(m.logs))
	for _, l := range m.logs {
		switch {
		case strings.Contains(l, "[ERR]"):
			styled = append(styled, statusErrStyle.Render(l))
		case strings.Contains(l, "[WARN]"):
			styled = append(styled, statusWarnStyle.Render(l))
		case strings.Contains(l, "[TIP]"):
			styled = append(styled, selectedRowStyle.Render(l))
		default:
			styled = append(styled, l)
		}
	}
	m.vp.SetContent(strings.Join(styled, "\n"))
	if m.autoScroll {
		m.vp.GotoBottom()
	}
}

func (m *bridgeModel) resizeViewport() {
	w := m.width
	h := m.height
	if w <= 0 {
		w = 88
	}
	if h <= 0 {
		h = 26
	}
	innerW := w - 6
	if innerW < 24 {
		innerW = 24
	}
	// 顶部 1 行 + 状态卡约 6 行 + 底部 1 行 + 边框约 3 行
	vpH := h - 11
	if vpH < 4 {
		vpH = 4
	}
	m.vp.Width = innerW
	m.vp.Height = vpH
}

func (m *bridgeModel) Update(msg tea.Msg) (tea.Model, tea.Cmd) {
	switch msg := msg.(type) {
	case tea.WindowSizeMsg:
		m.width = msg.Width
		m.height = msg.Height
		m.resizeViewport()
		m.refreshViewport()
		return m, nil

	case bridgeTickMsg:
		return m, tickBridgeCmd()

	case bridgeCtxDoneMsg:
		m.exiting = true
		return m, tea.Quit

	case bridgeEventMsg:
		if !msg.ok {
			return m, tea.Quit
		}
		ev := msg.ev
		switch ev.Kind {
		case serialbridge.EventRFCListen:
			m.rfcListening = true
			if ev.Addr != "" {
				m.rfcBoundAddr = ev.Addr
			}
			m.appendLog("INFO", ev.Message)
		case serialbridge.EventRFCConnect:
			m.rfcPeer = ev.Peer
			if ev.BaudRate > 0 {
				m.baudRate = ev.BaudRate
			}
			m.appendLog("INFO", ev.Message)
		case serialbridge.EventRFCClose:
			m.rfcPeer = ""
			m.appendLog("WARN", ev.Message)
		case serialbridge.EventPTYReady:
			m.ptyReady = true
			if ev.PTYLink != "" {
				m.ptyLink = ev.PTYLink
			}
			if ev.PTYSlave != "" {
				m.ptySlave = ev.PTYSlave
			}
			if ev.BaudRate > 0 {
				m.baudRate = ev.BaudRate
			}
			m.appendLog("INFO", ev.Message)
		case serialbridge.EventControl:
			if ev.BaudRate > 0 {
				m.baudRate = ev.BaudRate
			}
			if ev.DTR != nil {
				v := *ev.DTR
				m.dtr = &v
			}
			if ev.RTS != nil {
				v := *ev.RTS
				m.rts = &v
			}
			m.appendLog("INFO", ev.Message)
		case serialbridge.EventTraffic:
			m.txBytes += ev.TxDelta
			m.rxBytes += ev.RxDelta
		case serialbridge.EventError:
			m.appendLog("ERR", ev.Message)
		case serialbridge.EventWarn:
			m.appendLog("WARN", ev.Message)
		default:
			m.appendLog("INFO", ev.Message)
		}
		return m, listenBridgeEventCmd(m.events)

	case tea.KeyMsg:
		switch msg.String() {
		case "q", "ctrl+c":
			m.exiting = true
			m.appendLog("WARN", i18n.T("tui.bridge.exiting"))
			if m.cfg.Cancel != nil {
				m.cfg.Cancel()
			}
			return m, tea.Quit
		case "c":
			m.logs = nil
			m.appendLog("INFO", i18n.T("tui.bridge.cleared"))
			return m, nil
		case "a":
			m.autoScroll = !m.autoScroll
			if m.autoScroll {
				m.vp.GotoBottom()
			}
			return m, nil
		case "l":
			i18n.Toggle()
			return m, nil
		}
		var cmd tea.Cmd
		m.vp, cmd = m.vp.Update(msg)
		return m, cmd
	}
	return m, nil
}

func (m *bridgeModel) View() string {
	w := m.width
	if w <= 0 {
		w = 88
	}
	header := headerStyle.Width(w).Render(
		i18n.T("tui.bridge.header", m.cfg.NodeName, m.cfg.Channel, m.cfg.DeviceID, i18n.Current()),
	)

	// RFC 2217 状态
	rfcVal := labelMutedStyle.Render(i18n.T("tui.bridge.status_off"))
	if m.cfg.RFC2217Addr != "" {
		switch {
		case m.rfcPeer != "":
			rfcVal = statusSuccessStyle.Render("rfc2217://" + m.rfcBoundAddr + " · " + i18n.T("tui.bridge.status_connected", m.rfcPeer))
		case m.rfcListening:
			rfcVal = statusSuccessStyle.Render("rfc2217://" + m.rfcBoundAddr + " · " + i18n.T("tui.bridge.status_listening"))
		default:
			rfcVal = statusWarnStyle.Render("rfc2217://" + m.rfcBoundAddr)
		}
	}

	// PTY 状态
	ptyVal := labelMutedStyle.Render(i18n.T("tui.bridge.status_off"))
	if m.cfg.PTYPath != "" {
		if m.ptyReady {
			target := m.ptySlave
			if target == "" {
				target = "pts"
			}
			shown := m.ptyLink
			if shown == "" {
				shown = target
			}
			ptyVal = statusSuccessStyle.Render(shown + " · " + i18n.T("tui.bridge.status_ready", target))
		} else {
			ptyVal = statusWarnStyle.Render(m.cfg.PTYPath)
		}
	}

	dtrTxt := "-"
	if m.dtr != nil {
		if *m.dtr {
			dtrTxt = "HIGH"
		} else {
			dtrTxt = "LOW"
		}
	}
	rtsTxt := "-"
	if m.rts != nil {
		if *m.rts {
			rtsTxt = "HIGH"
		} else {
			rtsTxt = "LOW"
		}
	}

	uptime := time.Since(m.started).Truncate(time.Second)
	statusCard := panelStyle.Width(w - 2).Render(strings.Join([]string{
		fmt.Sprintf("%-13s %s", i18n.T("tui.bridge.label_rfc2217"), rfcVal),
		fmt.Sprintf("%-13s %s", i18n.T("tui.bridge.label_pty"), ptyVal),
		fmt.Sprintf(
			"%-13s %d bps    %s DTR=%s RTS=%s",
			i18n.T("tui.bridge.label_baud"),
			m.baudRate,
			i18n.T("tui.bridge.label_pins"),
			dtrTxt,
			rtsTxt,
		),
		fmt.Sprintf(
			"%-13s TX %s / RX %s    %s %s",
			i18n.T("tui.bridge.label_traffic"),
			formatByteCount(m.txBytes),
			formatByteCount(m.rxBytes),
			i18n.T("tui.bridge.label_uptime"),
			uptime,
		),
	}, "\n"))

	logBox := panelStyle.Width(w - 2).Render(
		selectedRowStyle.Render(i18n.T("tui.bridge.logs_title")) + "\n" + m.vp.View(),
	)

	autoFlag := i18n.T("tui.bridge.autoscroll_off")
	if m.autoScroll {
		autoFlag = i18n.T("tui.bridge.autoscroll_on")
	}
	footerText := i18n.T("tui.bridge.footer", autoFlag)
	if m.exiting {
		footerText = statusWarnStyle.Render(i18n.T("tui.bridge.exiting"))
	} else {
		footerText = footerStyle.Width(w).Render(footerText)
	}

	return lipgloss.JoinVertical(lipgloss.Left, header, statusCard, logBox, footerText)
}

func formatByteCount(n int64) string {
	switch {
	case n >= 1024*1024:
		return fmt.Sprintf("%.2f MiB", float64(n)/(1024*1024))
	case n >= 1024:
		return fmt.Sprintf("%.1f KiB", float64(n)/1024)
	default:
		return fmt.Sprintf("%d B", n)
	}
}

// RunSerialBridgeUI 启动独立的 serial-bridge 全屏控制台页面直到退出或 ctx 取消。
func RunSerialBridgeUI(ctx context.Context, cfg BridgeViewConfig, events <-chan serialbridge.BridgeEvent) error {
	m := newBridgeModel(ctx, cfg, events)
	p := tea.NewProgram(m, tea.WithAltScreen(), tea.WithMouseCellMotion())
	_, err := p.Run()
	return err
}
