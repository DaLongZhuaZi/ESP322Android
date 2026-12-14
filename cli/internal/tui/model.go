package tui

import (
	"context"
	"fmt"
	"os"
	"strings"
	"time"

	"github.com/charmbracelet/bubbles/progress"
	"github.com/charmbracelet/bubbles/textinput"
	"github.com/charmbracelet/bubbles/viewport"
	tea "github.com/charmbracelet/bubbletea"
	"github.com/charmbracelet/lipgloss"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/client"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/config"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/exitcode"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/i18n"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/transport"
	"github.com/mattn/go-isatty"
)

type TabID int

const (
	TabNodes TabID = iota
	TabSerial
	TabFlash
	TabMaint
)

type AppModel struct {
	via       string
	initNode  string
	width     int
	height    int
	activeTab TabID
	showHelp  bool
	busy      bool
	statusMsg string
	errMsg    string

	cfg          *config.Config
	nodeKeys     []string
	selectedNode int
	channel      string
	nodeInfo     *client.NodeInfo
	devices      []client.DeviceInfo
	selectedDev  int
	probe        *client.ProbeResponse

	discoveredADB []transport.ADBDevice
	discoveredLAN []transport.MDNSService

	pairingMode bool
	pairInput   textinput.Model

	// Tab 2: 实时串口状态
	serialViewport viewport.Model
	serialLines    []string
	serialRawBuf   strings.Builder
	serialAutoScr  bool
	serialHexMode  bool
	serialCRCIdx   int
	serialEditing  bool
	serialFilterOn bool
	serialFilter   string
	serialInput    textinput.Model
	serialFilterIn textinput.Model
	serialSession  *client.SerialSession
	serialCancel   context.CancelFunc
	serialRxCh     chan string
	serialErrCh    chan error
	serialActive   bool

	// Tab 3: 固件刷写状态
	flashModeIDF  bool
	flashFocus    int // 0=path, 1=baud, 2=stub, 3=compress, 4=afterReset
	flashPathIn   textinput.Model
	flashBaudIdx  int
	flashUseStub  bool
	flashCompress bool
	flashAfterIdx int
	flashRunning      bool
	confirmFlashModal bool
	flashRegionCount  int
	flashProgress     progress.Model
	flashLastSt   *client.FlashJobStatus
	flashEvtCh    chan flashEventMsg

	// Tab 4: 分区表与维护状态
	partitions        []client.PartitionEntry
	selectedPart      int
	confirmEraseModal bool
}

// NewModel 初始化 ESPBridge TUI 状态机，不执行阻塞网络 IO（首屏后由 Init 异步加载）。
func NewModel(via string, node string) AppModel {
	if strings.TrimSpace(via) == "" {
		via = "auto"
	}
	cfg, err := config.Load()
	if err != nil {
		cfg = &config.Config{Nodes: map[string]config.NodeProfile{}}
	}

	pairIn := textinput.New()
	pairIn.Placeholder = "espbridge://pair?v=1&..."
	pairIn.CharLimit = 1024

	serIn := textinput.New()
	serIn.Placeholder = i18n.T("tui.serial.input_placeholder")
	serIn.CharLimit = 1024

	fltIn := textinput.New()
	fltIn.Placeholder = i18n.T("tui.serial.filter_placeholder")
	fltIn.CharLimit = 256

	flashIn := textinput.New()
	flashIn.Placeholder = "./build  or  0x10000 app.bin"
	flashIn.CharLimit = 1024

	prog := progress.New(progress.WithDefaultGradient())

	m := AppModel{
		via:            via,
		initNode:       node,
		width:          100,
		height:         30,
		cfg:            cfg,
		pairInput:      pairIn,
		serialViewport: viewport.New(94, 14),
		serialAutoScr:  true,
		serialInput:    serIn,
		serialFilterIn: fltIn,
		flashModeIDF:   true,
		flashPathIn:    flashIn,
		flashBaudIdx:   2, // 921600
		flashUseStub:   true,
		flashCompress:  true,
		flashAfterIdx:  0, // hard_reset
		flashProgress:  prog,
	}
	m.syncNodeKeys()
	return m
}

func (m *AppModel) syncNodeKeys() {
	m.nodeKeys = m.nodeKeys[:0]
	for k := range m.cfg.Nodes {
		m.nodeKeys = append(m.nodeKeys, k)
	}
	// 稳定排序并锁定默认/指定节点位置
	for i := 0; i < len(m.nodeKeys); i++ {
		for j := i + 1; j < len(m.nodeKeys); j++ {
			if m.nodeKeys[j] < m.nodeKeys[i] {
				m.nodeKeys[i], m.nodeKeys[j] = m.nodeKeys[j], m.nodeKeys[i]
			}
		}
	}
	target := strings.TrimSpace(m.initNode)
	if target == "" {
		target = m.cfg.DefaultNode
	}
	for i, k := range m.nodeKeys {
		if strings.EqualFold(k, target) || strings.EqualFold(m.cfg.Nodes[k].NodeID, target) {
			m.selectedNode = i
			return
		}
	}
}

func (m *AppModel) activeNodeName() string {
	if len(m.nodeKeys) > 0 && m.selectedNode >= 0 && m.selectedNode < len(m.nodeKeys) {
		return m.nodeKeys[m.selectedNode]
	}
	return m.initNode
}

func (m *AppModel) activeDeviceID() int {
	if len(m.devices) > 0 && m.selectedDev >= 0 && m.selectedDev < len(m.devices) {
		return m.devices[m.selectedDev].DeviceID
	}
	return 0
}

func (m *AppModel) connectClient(timeout time.Duration) (*client.Client, config.NodeProfile, transport.ResolvedEndpoint, error) {
	prof, err := m.cfg.ResolveNode(m.activeNodeName())
	if err != nil {
		return nil, config.NodeProfile{}, transport.ResolvedEndpoint{}, err
	}
	ep, err := transport.ResolveEndpoint(prof, m.via)
	if err != nil {
		return nil, config.NodeProfile{}, transport.ResolvedEndpoint{}, err
	}
	pin := ""
	if ep.Channel == "lan" {
		pin = prof.CertSHA256
	}
	return client.New(ep.BaseURL, prof.Token, pin, timeout), prof, ep, nil
}

func (m AppModel) Init() tea.Cmd {
	if len(m.nodeKeys) == 0 {
		return discoverCmd()
	}
	return tea.Batch(discoverCmd(), m.refreshNodeAndDevicesCmd())
}

func (m AppModel) Update(msg tea.Msg) (tea.Model, tea.Cmd) {
	switch msg := msg.(type) {
	case tea.WindowSizeMsg:
		m.width = maxInt(msg.Width, 60)
		m.height = maxInt(msg.Height, 18)
		m.serialViewport.Width = maxInt(m.width-6, 40)
		m.serialViewport.Height = maxInt(m.height-14, 6)
		m.flashProgress.Width = maxInt(m.width-14, 24)
		return m, nil

	case tea.KeyMsg:
		k := msg.String()
		if k == "ctrl+c" {
			m.cleanup()
			return m, tea.Quit
		}
		if m.showHelp {
			if k == "?" || k == "esc" || k == "q" || k == "enter" {
				m.showHelp = false
			}
			return m, nil
		}
		if m.confirmEraseModal {
			cmd := m.handleEraseConfirmKey(msg)
			return m, cmd
		}
		if m.confirmFlashModal {
			cmd := m.handleFlashConfirmKey(msg)
			return m, cmd
		}
		if m.pairingMode {
			cmd := m.handlePairInputKey(msg)
			return m, cmd
		}
		if m.isTextEditing() {
			cmd := m.handleActiveTabKey(msg)
			return m, cmd
		}

		// 全局无焦点输入快捷键
		switch k {
		case "q":
			m.cleanup()
			return m, tea.Quit
		case "?":
			m.showHelp = true
			return m, nil
		case "L":
			next := i18n.Toggle()
			m.cfg.Language = next
			_ = config.Save(m.cfg)
			m.serialInput.Placeholder = i18n.T("tui.serial.input_placeholder")
			m.serialFilterIn.Placeholder = i18n.T("tui.serial.filter_placeholder")
			m.statusMsg = fmt.Sprintf("%s: %s", i18n.T("tui.status.lang"), next)
			return m, nil
		case "1":
			m.activeTab = TabNodes
			return m, nil
		case "2":
			m.activeTab = TabSerial
			return m, nil
		case "3":
			m.activeTab = TabFlash
			return m, nil
		case "4":
			m.activeTab = TabMaint
			return m, nil
		case "tab":
			m.activeTab = TabID((int(m.activeTab) + 1) % 4)
			return m, nil
		case "shift+tab":
			m.activeTab = TabID((int(m.activeTab) + 3) % 4)
			return m, nil
		}
		cmd := m.handleActiveTabKey(msg)
		return m, cmd

	case tea.MouseMsg:
		if msg.Action == tea.MouseActionPress && msg.Button == tea.MouseButtonLeft && msg.Y == 1 {
			m.selectTabByX(msg.X)
			return m, nil
		}
		switch msg.Button {
		case tea.MouseButtonWheelUp:
			switch m.activeTab {
			case TabNodes:
				if m.selectedNode > 0 {
					m.selectedNode--
				}
			case TabSerial:
				m.serialViewport.ScrollUp(3)
			case TabMaint:
				if m.selectedPart > 0 {
					m.selectedPart--
				}
			}
			return m, nil
		case tea.MouseButtonWheelDown:
			switch m.activeTab {
			case TabNodes:
				if m.selectedNode+1 < len(m.nodeKeys) {
					m.selectedNode++
				}
			case TabSerial:
				m.serialViewport.ScrollDown(3)
			case TabMaint:
				if m.selectedPart+1 < len(m.partitions) {
					m.selectedPart++
				}
			}
			return m, nil
		}
		return m, nil

	case discoverResultMsg:
		m.busy = false
		m.discoveredADB = msg.adb
		m.discoveredLAN = msg.lan
		return m, nil

	case nodeRefreshResultMsg:
		m.busy = false
		if msg.err != nil {
			m.errMsg = msg.err.Error()
		} else {
			m.errMsg = ""
			m.channel = msg.channel
			m.nodeInfo = msg.nodeInfo
			m.devices = msg.devices
			if m.selectedDev >= len(m.devices) {
				m.selectedDev = 0
			}
		}
		return m, nil

	case probeResultMsg:
		m.busy = false
		if msg.err != nil {
			m.errMsg = msg.err.Error()
		} else {
			m.errMsg = ""
			m.probe = msg.probe
			m.statusMsg = fmt.Sprintf("%s (%s)", msg.probe.Chip, msg.probe.Architecture)
		}
		return m, nil

	case pairDoneMsg:
		m.busy = false
		m.pairingMode = false
		if msg.err != nil {
			m.errMsg = msg.err.Error()
			return m, nil
		}
		m.cfg = msg.cfg
		m.syncNodeKeys()
		m.errMsg = ""
		m.statusMsg = i18n.T("cli.pair.ok", msg.nodeName, msg.scope)
		return m, m.refreshNodeAndDevicesCmd()

	case serialConnectedMsg:
		m.serialActive = true
		m.serialSession = msg.session
		m.serialCancel = msg.cancel
		m.serialRxCh = msg.rxCh
		m.serialErrCh = msg.errCh
		m.errMsg = ""
		return m, waitSerialRxCmd(msg.rxCh, msg.errCh)

	case serialChunkMsg:
		m.appendSerialChunk(msg.text)
		return m, waitSerialRxCmd(m.serialRxCh, m.serialErrCh)

	case serialClosedMsg:
		m.stopSerialSession()
		if msg.err != nil {
			m.errMsg = msg.err.Error()
		}
		return m, nil

	case serialSendDoneMsg:
		if msg.err != nil {
			m.errMsg = msg.err.Error()
		} else if msg.echo != "" {
			m.appendSerialLine("[TX] " + msg.echo)
		}
		return m, nil

	case flashEventMsg:
		if msg.err != nil {
			m.flashRunning = false
			m.errMsg = msg.err.Error()
			return m, nil
		}
		m.flashLastSt = &msg.status
		if msg.status.Done {
			m.flashRunning = false
			if msg.status.Success {
				m.errMsg = ""
				m.statusMsg = msg.status.Message
			} else {
				m.errMsg = msg.status.Message
			}
			return m, nil
		}
		return m, waitFlashEventCmd(m.flashEvtCh)

	case partitionsResultMsg:
		m.busy = false
		if msg.err != nil {
			m.errMsg = msg.err.Error()
		} else {
			m.errMsg = ""
			m.partitions = msg.parts
			m.selectedPart = 0
		}
		return m, nil

	case maintActionDoneMsg:
		m.busy = false
		if msg.err != nil {
			m.errMsg = msg.err.Error()
		} else {
			m.errMsg = ""
			m.statusMsg = msg.message
			if msg.reloadPartitions {
				return m, m.readPartitionsCmd()
			}
		}
		return m, nil
	}

	return m, nil
}

func (m *AppModel) isTextEditing() bool {
	if m.activeTab == TabSerial && (m.serialEditing || m.serialFilterOn) {
		return true
	}
	if m.activeTab == TabFlash && m.flashFocus == 0 && m.flashPathIn.Focused() {
		return true
	}
	return false
}

func (m *AppModel) handleActiveTabKey(msg tea.KeyMsg) tea.Cmd {
	switch m.activeTab {
	case TabNodes:
		return m.updateNodesTab(msg)
	case TabSerial:
		return m.updateSerialTab(msg)
	case TabFlash:
		return m.updateFlashTab(msg)
	case TabMaint:
		return m.updateMaintTab(msg)
	default:
		return nil
	}
}

func (m *AppModel) selectTabByX(x int) {
	tabNames := []string{
		i18n.T("tui.tab.nodes"),
		i18n.T("tui.tab.serial"),
		i18n.T("tui.tab.flash"),
		i18n.T("tui.tab.maint"),
	}
	curX := 0
	for idx, name := range tabNames {
		w := lipgloss.Width(inactiveTabStyle.Render(name))
		if x >= curX && x < curX+w {
			m.activeTab = TabID(idx)
			return
		}
		curX += w
	}
}

func (m *AppModel) cleanup() {
	m.stopSerialSession()
}

func (m AppModel) View() string {
	nodeLabel := m.activeNodeName()
	if nodeLabel == "" {
		nodeLabel = i18n.T("tui.status.unpaired")
	}
	chLabel := m.channel
	if chLabel == "" {
		chLabel = "-"
	}
	devLabel := i18n.T("tui.status.none")
	if devID := m.activeDeviceID(); devID > 0 {
		devLabel = fmt.Sprintf("#%d", devID)
	}
	chipLabel := "-"
	if m.probe != nil {
		chipLabel = m.probe.Chip
	}

	topBar := headerStyle.Width(m.width).Render(fmt.Sprintf(
		" %s | %s: %s (%s) | %s: %s | %s: %s | %s: %s ",
		i18n.T("tui.app.title"),
		i18n.T("tui.status.node"), nodeLabel, chLabel,
		i18n.T("tui.status.device"), devLabel,
		i18n.T("tui.status.chip"), chipLabel,
		i18n.T("tui.status.lang"), i18n.Current(),
	))

	tabNames := []string{
		i18n.T("tui.tab.nodes"),
		i18n.T("tui.tab.serial"),
		i18n.T("tui.tab.flash"),
		i18n.T("tui.tab.maint"),
	}
	var tabs []string
	for idx, name := range tabNames {
		if TabID(idx) == m.activeTab {
			tabs = append(tabs, activeTabStyle.Render(name))
		} else {
			tabs = append(tabs, inactiveTabStyle.Render(name))
		}
	}
	tabBar := lipgloss.JoinHorizontal(lipgloss.Top, tabs...)

	var body string
	switch m.activeTab {
	case TabNodes:
		body = m.viewNodesTab()
	case TabSerial:
		body = m.viewSerialTab()
	case TabFlash:
		body = m.viewFlashTab()
	case TabMaint:
		body = m.viewMaintTab()
	}

	if m.showHelp {
		body = modalBoxStyle.Width(minInt(76, m.width-6)).Render(
			statusSuccessStyle.Render(i18n.T("tui.help.title")) + "\n\n" + i18n.T("tui.help.body"),
		)
	} else if m.confirmEraseModal && len(m.partitions) > 0 && m.selectedPart < len(m.partitions) {
		p := m.partitions[m.selectedPart]
		body = dangerModalStyle.Width(minInt(78, m.width-6)).Render(
			statusErrStyle.Render(i18n.T("tui.maint.confirm_title")) + "\n\n" +
				i18n.T("tui.maint.confirm_body", p.Label, p.Offset, p.Size/1024),
		)
	} else if m.confirmFlashModal {
		body = modalBoxStyle.Width(minInt(78, m.width-6)).Render(
			statusWarnStyle.Render(i18n.T("tui.flash.confirm_title")) + "\n\n" +
				i18n.T("tui.flash.confirm_body", m.flashRegionCount, flashBaudOptions[m.flashBaudIdx], flashAfterOptions[m.flashAfterIdx]),
		)
	}

	bodyBox := panelStyle.Width(maxInt(m.width-2, 40)).Height(maxInt(m.height-6, 10)).Render(body)

	statusLine := ""
	if m.isTextEditing() || m.pairingMode {
		statusLine = statusWarnStyle.Render(i18n.T("tui.footer.editing"))
	} else if m.errMsg != "" {
		statusLine = statusErrStyle.Render("ERR: " + m.errMsg)
	} else if m.statusMsg != "" {
		statusLine = statusSuccessStyle.Render(m.statusMsg)
	} else {
		statusLine = i18n.T("tui.footer.hint")
	}
	footer := footerStyle.Width(m.width).Render(statusLine)

	return lipgloss.JoinVertical(lipgloss.Left, topBar, tabBar, bodyBox, footer)
}

// Run 检查终端 TTY 能力并启动全屏交互式 TUI 工作台（含鼠标点选与滚轮支持）。
func Run(via string, node string) error {
	inTTY := isatty.IsTerminal(os.Stdin.Fd()) || isatty.IsCygwinTerminal(os.Stdin.Fd())
	outTTY := isatty.IsTerminal(os.Stdout.Fd()) || isatty.IsCygwinTerminal(os.Stdout.Fd())
	if !inTTY || !outTTY {
		return exitcode.New(exitcode.InvalidArgs, i18n.T("cli.tui.err.not_tty"), "")
	}
	prog := tea.NewProgram(NewModel(via, node), tea.WithAltScreen(), tea.WithMouseCellMotion())
	_, err := prog.Run()
	return err
}

func maxInt(a, b int) int {
	if a > b {
		return a
	}
	return b
}

func minInt(a, b int) int {
	if a < b {
		return a
	}
	return b
}
