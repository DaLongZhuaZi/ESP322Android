package tui

import (
	"context"
	"errors"
	"fmt"
	"net/url"
	"os"
	"strings"
	"time"

	"github.com/charmbracelet/bubbles/textinput"
	tea "github.com/charmbracelet/bubbletea"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/client"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/config"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/i18n"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/transport"
)

type discoverResultMsg struct {
	adb []transport.ADBDevice
	lan []transport.MDNSService
}

type nodeRefreshResultMsg struct {
	channel  string
	nodeInfo *client.NodeInfo
	devices  []client.DeviceInfo
	err      error
}

type probeResultMsg struct {
	probe *client.ProbeResponse
	err   error
}

type pairDoneMsg struct {
	cfg      *config.Config
	nodeName string
	scope    string
	err      error
}

func discoverCmd() tea.Cmd {
	return func() tea.Msg {
		adbDevs, _ := transport.DiscoverADB()
		lanSvcs, _ := transport.DiscoverLAN(900 * time.Millisecond)
		return discoverResultMsg{adb: adbDevs, lan: lanSvcs}
	}
}

func (m AppModel) refreshNodeAndDevicesCmd() tea.Cmd {
	return func() tea.Msg {
		ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
		defer cancel()
		cli, _, ep, err := m.connectClient(10 * time.Second)
		if err != nil {
			return nodeRefreshResultMsg{err: err}
		}
		info, err := cli.NodeInfo(ctx)
		if err != nil {
			return nodeRefreshResultMsg{err: err}
		}
		devs, err := cli.ListDevices(ctx)
		if err != nil {
			return nodeRefreshResultMsg{channel: ep.Channel, nodeInfo: info, err: err}
		}
		return nodeRefreshResultMsg{channel: ep.Channel, nodeInfo: info, devices: devs}
	}
}

func (m AppModel) probeChipCmd() tea.Cmd {
	return func() tea.Msg {
		ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
		defer cancel()
		cli, _, _, err := m.connectClient(20 * time.Second)
		if err != nil {
			return probeResultMsg{err: err}
		}
		devID := m.activeDeviceID()
		if devID == 0 {
			return probeResultMsg{err: errors.New(i18n.T("cli.err.no_usb_device"))}
		}
		if _, err := cli.AcquireLease(ctx, devID, 45, false); err != nil {
			return probeResultMsg{err: err}
		}
		defer func() { _ = cli.ReleaseLease(context.Background(), devID) }()
		res, err := cli.ProbeDevice(ctx, devID)
		return probeResultMsg{probe: res, err: err}
	}
}

func pairURICmd(rawURI string, via string) tea.Cmd {
	return func() tea.Msg {
		u, err := url.Parse(strings.TrimSpace(rawURI))
		if err != nil || u.Scheme != "espbridge" || u.Host != "pair" {
			return pairDoneMsg{err: errors.New(i18n.T("cli.pair.err.invalid_uri"))}
		}
		q := u.Query()
		pairCode := q.Get("pairCode")
		certSha := q.Get("certSha256")
		nodeName := q.Get("name")
		if pairCode == "" {
			return pairDoneMsg{err: errors.New(i18n.T("cli.pair.err.missing_code"))}
		}
		epMap := map[string]string{}
		var candidates []string
		for _, item := range strings.Split(q.Get("endpoints"), ",") {
			item = strings.TrimSpace(item)
			if k, v, ok := strings.Cut(item, "="); ok {
				epMap[strings.ToLower(k)] = v
				if !strings.EqualFold(k, "adb") {
					candidates = append(candidates, v)
				}
			}
		}
		if _, ok := epMap["adb"]; ok {
			if adbList, err := transport.DiscoverADB(); err == nil && len(adbList) > 0 {
				if fwd, err := transport.SetupADBForward(adbList[0].Serial, 48321); err == nil {
					candidates = append([]string{fwd}, candidates...)
				}
			}
		}
		host, _ := os.Hostname()
		if host == "" {
			host = "espbridge-tui"
		}
		ctx, cancel := context.WithTimeout(context.Background(), 12*time.Second)
		defer cancel()
		var exchanged *client.PairExchangeResponse
		var lastErr error
		for _, base := range candidates {
			pin := ""
			if strings.HasPrefix(base, "https://") && base == epMap["lan"] {
				pin = certSha
			}
			cli := client.New(base, "", pin, 12*time.Second)
			resp, err := cli.PairExchange(ctx, client.PairExchangeRequest{
				PairCode:       pairCode,
				ClientName:     host,
				RequestedScope: "full-control",
			})
			if err == nil {
				exchanged = resp
				break
			}
			lastErr = err
		}
		if exchanged == nil {
			if lastErr == nil {
				lastErr = errors.New(i18n.T("cli.pair.err.no_endpoint"))
			}
			return pairDoneMsg{err: lastErr}
		}
		cfg, err := config.Load()
		if err != nil {
			return pairDoneMsg{err: err}
		}
		key := exchanged.NodeName
		if key == "" {
			key = nodeName
		}
		if key == "" {
			key = exchanged.NodeID
		}
		cfg.Nodes[key] = config.NodeProfile{
			NodeID:     exchanged.NodeID,
			Name:       key,
			Token:      exchanged.Token,
			Scope:      exchanged.Scope,
			CertSHA256: certSha,
			Endpoints:  epMap,
		}
		if cfg.DefaultNode == "" {
			cfg.DefaultNode = key
		}
		if err := config.Save(cfg); err != nil {
			return pairDoneMsg{err: err}
		}
		_ = via
		return pairDoneMsg{cfg: cfg, nodeName: key, scope: exchanged.Scope}
	}
}

func (m *AppModel) handlePairInputKey(msg tea.KeyMsg) tea.Cmd {
	switch msg.String() {
	case "esc":
		m.pairingMode = false
		m.pairInput.Blur()
		return nil
	case "enter":
		val := strings.TrimSpace(m.pairInput.Value())
		m.pairInput.SetValue("")
		m.pairInput.Blur()
		m.busy = true
		return pairURICmd(val, m.via)
	}
	var cmd tea.Cmd
	m.pairInput, cmd = m.pairInput.Update(msg)
	return cmd
}

func (m *AppModel) updateNodesTab(msg tea.KeyMsg) tea.Cmd {
	switch msg.String() {
	case "up", "k":
		if m.selectedNode > 0 {
			m.selectedNode--
		}
	case "down", "j":
		if m.selectedNode+1 < len(m.nodeKeys) {
			m.selectedNode++
		}
	case "enter":
		if name := m.activeNodeName(); name != "" {
			m.cfg.DefaultNode = name
			_ = config.Save(m.cfg)
			m.busy = true
			return m.refreshNodeAndDevicesCmd()
		}
	case "r":
		m.busy = true
		m.statusMsg = i18n.T("tui.nodes.scanning")
		return tea.Batch(discoverCmd(), m.refreshNodeAndDevicesCmd())
	case "i":
		m.busy = true
		return m.probeChipCmd()
	case "p":
		m.pairingMode = true
		m.pairInput.Focus()
		return textinput.Blink
	}
	return nil
}

func (m *AppModel) viewNodesTab() string {
	var b strings.Builder

	b.WriteString(selectedRowStyle.Render(i18n.T("tui.nodes.paired")) + "\n")
	if len(m.nodeKeys) == 0 {
		b.WriteString("  " + labelMutedStyle.Render(i18n.T("cli.err.no_paired_node")) + "\n")
	} else {
		for idx, k := range m.nodeKeys {
			n := m.cfg.Nodes[k]
			prefix := "  "
			if idx == m.selectedNode {
				prefix = "> "
			}
			line := fmt.Sprintf("%s%-14s scope=%-12s lan=%s", prefix, k, n.Scope, n.Endpoints["lan"])
			if idx == m.selectedNode {
				b.WriteString(selectedRowStyle.Render(line) + "\n")
			} else {
				b.WriteString(line + "\n")
			}
		}
	}

	b.WriteString("\n" + selectedRowStyle.Render(i18n.T("tui.nodes.devices")) + "\n")
	if m.nodeInfo != nil {
		b.WriteString(fmt.Sprintf("  %s | %d%% | USB Host=%v\n", m.nodeInfo.NodeName, m.nodeInfo.BatteryPercent, m.nodeInfo.USBHostSupported))
	}
	if len(m.devices) == 0 {
		b.WriteString("  " + labelMutedStyle.Render(i18n.T("tui.status.none")) + "\n")
	} else {
		for _, d := range m.devices {
			name := d.DriverName
			if d.ProductName != nil && *d.ProductName != "" {
				name = *d.ProductName
			}
			b.WriteString(fmt.Sprintf("  - id=%d %s:%s %s (perm=%v, conn=%v)\n", d.DeviceID, d.VendorIDHex, d.ProductIDHex, name, d.HasPermission, d.IsConnected))
		}
	}
	if m.probe != nil {
		b.WriteString(statusSuccessStyle.Render(fmt.Sprintf("  -> %s (%s) | SecureBoot=%v FlashEnc=%v JTAGDisabled=%v\n",
			m.probe.Chip, m.probe.Architecture, m.probe.SecureBoot, m.probe.FlashEncryption, m.probe.JTAGDisabled)))
	}

	b.WriteString("\n" + selectedRowStyle.Render(i18n.T("tui.nodes.discovered")) + "\n")
	for _, a := range m.discoveredADB {
		b.WriteString(fmt.Sprintf("  [ADB] %s (%s)\n", a.Serial, a.Model))
	}
	for _, s := range m.discoveredLAN {
		b.WriteString(fmt.Sprintf("  [LAN] %s -> %s\n", s.Instance, s.Endpoint))
	}

	if m.pairingMode {
		b.WriteString("\n" + statusWarnStyle.Render(i18n.T("tui.nodes.pair_prompt")) + "\n")
		b.WriteString("  " + m.pairInput.View() + "\n")
	}

	b.WriteString("\n" + labelMutedStyle.Render(
		i18n.T("tui.nodes.btn_scan")+"  "+i18n.T("tui.nodes.btn_probe")+"  "+i18n.T("tui.nodes.btn_pair"),
	))
	return b.String()
}
