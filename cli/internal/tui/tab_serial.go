package tui

import (
	"context"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"time"

	"github.com/charmbracelet/bubbles/textinput"
	tea "github.com/charmbracelet/bubbletea"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/checksum"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/client"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/i18n"
)

var serialCRCOptions = []string{"none", "crc16-modbus", "crc8", "xor", "sum8"}

type serialConnectedMsg struct {
	session *client.SerialSession
	cancel  context.CancelFunc
	rxCh    chan string
	errCh   chan error
}

type serialChunkMsg struct {
	text string
}

type serialClosedMsg struct {
	err error
}

type serialSendDoneMsg struct {
	echo string
	err  error
}

func (m AppModel) connectSerialCmd(baud int) tea.Cmd {
	return func() tea.Msg {
		dialCtx, dialCancel := context.WithTimeout(context.Background(), 12*time.Second)
		defer dialCancel()
		cli, _, _, err := m.connectClient(15 * time.Second)
		if err != nil {
			return serialClosedMsg{err: err}
		}
		devID := m.activeDeviceID()
		if devID == 0 {
			devs, err := cli.ListDevices(dialCtx)
			if err != nil || len(devs) == 0 {
				return serialClosedMsg{err: errors.New(i18n.T("cli.err.no_usb_device"))}
			}
			devID = devs[0].DeviceID
		}
		sess, err := cli.OpenSerialSession(dialCtx, devID, baud)
		if err != nil {
			return serialClosedMsg{err: err}
		}
		runCtx, runCancel := context.WithCancel(context.Background())
		rxCh := make(chan string, 128)
		errCh := make(chan error, 1)
		go func() {
			readErr := sess.ReadLoop(runCtx, func(raw []byte) {
				rxCh <- string(raw)
			})
			errCh <- readErr
			close(rxCh)
		}()
		return serialConnectedMsg{session: sess, cancel: runCancel, rxCh: rxCh, errCh: errCh}
	}
}

func waitSerialRxCmd(rxCh <-chan string, errCh <-chan error) tea.Cmd {
	if rxCh == nil {
		return nil
	}
	return func() tea.Msg {
		chunk, ok := <-rxCh
		if !ok {
			var err error
			if errCh != nil {
				select {
				case err = <-errCh:
				default:
				}
			}
			return serialClosedMsg{err: err}
		}
		return serialChunkMsg{text: chunk}
	}
}

func (m *AppModel) stopSerialSession() {
	if m.serialCancel != nil {
		m.serialCancel()
		m.serialCancel = nil
	}
	if m.serialSession != nil {
		_ = m.serialSession.Close()
		m.serialSession = nil
	}
	m.serialActive = false
	m.serialRxCh = nil
	m.serialErrCh = nil
}

func (m *AppModel) appendSerialChunk(chunk string) {
	m.serialRawBuf.WriteString(strings.ReplaceAll(chunk, "\r\n", "\n"))
	full := m.serialRawBuf.String()
	for {
		idx := strings.IndexByte(full, '\n')
		if idx < 0 {
			break
		}
		m.serialLines = append(m.serialLines, full[:idx])
		full = full[idx+1:]
	}
	m.serialRawBuf.Reset()
	m.serialRawBuf.WriteString(full)
	if len(m.serialLines) > 2000 {
		m.serialLines = m.serialLines[len(m.serialLines)-2000:]
	}
	m.syncSerialViewport()
}

func (m *AppModel) appendSerialLine(line string) {
	m.serialLines = append(m.serialLines, line)
	if len(m.serialLines) > 2000 {
		m.serialLines = m.serialLines[len(m.serialLines)-2000:]
	}
	m.syncSerialViewport()
}

func (m *AppModel) syncSerialViewport() {
	var re *regexp.Regexp
	if m.serialFilter != "" {
		re, _ = regexp.Compile("(?i)" + m.serialFilter)
	}
	var out []string
	for _, ln := range m.serialLines {
		if m.serialFilter != "" {
			if re != nil && !re.MatchString(ln) {
				continue
			}
			if re == nil && !strings.Contains(strings.ToLower(ln), strings.ToLower(m.serialFilter)) {
				continue
			}
		}
		out = append(out, styleSerialLine(ln))
	}
	m.serialViewport.SetContent(strings.Join(out, "\n"))
	if m.serialAutoScr {
		m.serialViewport.GotoBottom()
	}
}

func (m AppModel) sendSerialPayloadCmd(rawInput string) tea.Cmd {
	sess := m.serialSession
	hexMode := m.serialHexMode
	crcAlg := serialCRCOptions[m.serialCRCIdx]

	return func() tea.Msg {
		if sess == nil {
			return serialSendDoneMsg{err: errors.New(i18n.T("tui.serial.disconnected"))}
		}
		var payload []byte
		var err error
		if hexMode {
			payload, err = checksum.ParseHex(rawInput)
			if err != nil {
				return serialSendDoneMsg{err: err}
			}
		} else {
			payload = []byte(rawInput + "\r\n")
		}
		if crcAlg != "" && crcAlg != "none" {
			cBytes, err := checksum.Compute(crcAlg, payload)
			if err != nil {
				return serialSendDoneMsg{err: err}
			}
			payload = append(payload, cBytes...)
		}
		if err := sess.Send(payload); err != nil {
			return serialSendDoneMsg{err: err}
		}
		echo := rawInput
		if hexMode {
			echo = checksum.FormatHex(payload)
		}
		return serialSendDoneMsg{echo: echo}
	}
}

func (m AppModel) hardResetFromSerialCmd() tea.Cmd {
	return func() tea.Msg {
		ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
		defer cancel()
		cli, _, _, err := m.connectClient(15 * time.Second)
		if err != nil {
			return maintActionDoneMsg{err: err}
		}
		devID := m.activeDeviceID()
		if devID == 0 {
			return maintActionDoneMsg{err: errors.New(i18n.T("cli.err.no_usb_device"))}
		}
		if _, err := cli.AcquireLease(ctx, devID, 20, true); err != nil {
			return maintActionDoneMsg{err: err}
		}
		defer func() { _ = cli.ReleaseLease(context.Background(), devID) }()
		if err := cli.ResetDevice(ctx, devID, "hard_reset", nil, nil); err != nil {
			return maintActionDoneMsg{err: err}
		}
		return maintActionDoneMsg{message: i18n.T("cli.reset.done", "hard_reset")}
	}
}

func (m *AppModel) updateSerialTab(msg tea.KeyMsg) tea.Cmd {
	k := msg.String()

	if m.serialFilterOn {
		switch k {
		case "esc":
			m.serialFilterOn = false
			m.serialFilterIn.Blur()
			return nil
		case "enter":
			m.serialFilter = strings.TrimSpace(m.serialFilterIn.Value())
			m.serialFilterOn = false
			m.serialFilterIn.Blur()
			m.syncSerialViewport()
			return nil
		}
		var cmd tea.Cmd
		m.serialFilterIn, cmd = m.serialFilterIn.Update(msg)
		return cmd
	}

	if m.serialEditing {
		switch k {
		case "esc":
			m.serialEditing = false
			m.serialInput.Blur()
			return nil
		case "enter":
			val := m.serialInput.Value()
			if strings.TrimSpace(val) == "" {
				return nil
			}
			m.serialInput.SetValue("")
			return m.sendSerialPayloadCmd(val)
		}
		var cmd tea.Cmd
		m.serialInput, cmd = m.serialInput.Update(msg)
		return cmd
	}

	switch k {
	case "c":
		if m.serialActive {
			m.stopSerialSession()
			m.statusMsg = i18n.T("tui.serial.disconnected")
			return nil
		}
		m.statusMsg = i18n.T("tui.serial.connected", 115200)
		return m.connectSerialCmd(115200)
	case " ":
		m.serialAutoScr = !m.serialAutoScr
		return nil
	case "m":
		m.serialHexMode = !m.serialHexMode
		return nil
	case "k":
		m.serialCRCIdx = (m.serialCRCIdx + 1) % len(serialCRCOptions)
		return nil
	case "x":
		return m.hardResetFromSerialCmd()
	case "f":
		m.serialFilterOn = true
		m.serialFilterIn.Focus()
		return textinput.Blink
	case "s":
		outPath := filepath.Join(os.TempDir(), fmt.Sprintf("espbridge_serial_%d.log", time.Now().Unix()))
		content := strings.Join(m.serialLines, "\n") + "\n"
		if err := os.WriteFile(outPath, []byte(content), 0o644); err != nil {
			m.errMsg = err.Error()
		} else {
			m.errMsg = ""
			m.statusMsg = i18n.T("tui.serial.exported", outPath)
		}
		return nil
	case "enter", "i":
		m.serialEditing = true
		m.serialInput.Focus()
		return textinput.Blink
	default:
		var cmd tea.Cmd
		m.serialViewport, cmd = m.serialViewport.Update(msg)
		return cmd
	}
}

func (m *AppModel) viewSerialTab() string {
	connBadge := statusErrStyle.Render(i18n.T("tui.serial.disconnected"))
	if m.serialActive {
		connBadge = statusSuccessStyle.Render(i18n.T("tui.serial.connected", 115200))
	}
	scrollBadge := i18n.T("tui.serial.scrolling")
	if !m.serialAutoScr {
		scrollBadge = statusWarnStyle.Render(i18n.T("tui.serial.paused"))
	}
	modeBadge := i18n.T("tui.serial.mode_text")
	if m.serialHexMode {
		modeBadge = i18n.T("tui.serial.mode_hex")
	}

	var b strings.Builder
	b.WriteString(fmt.Sprintf("%s  |  %s  |  %s  |  %s",
		selectedRowStyle.Render(i18n.T("tui.serial.title")),
		connBadge, scrollBadge, modeBadge,
	))
	if m.serialFilter != "" {
		b.WriteString(fmt.Sprintf("  |  filter=%q", m.serialFilter))
	}
	b.WriteString("\n")
	b.WriteString(m.serialViewport.View() + "\n")
	if m.serialFilterOn {
		b.WriteString(statusWarnStyle.Render("Filter: ") + m.serialFilterIn.View() + "\n")
	} else {
		prefix := "TX> "
		if m.serialEditing {
			prefix = statusSuccessStyle.Render("TX*> ")
		}
		b.WriteString(prefix + m.serialInput.View() + "\n")
	}
	b.WriteString(labelMutedStyle.Render(i18n.T("tui.serial.controls", serialCRCOptions[m.serialCRCIdx])))
	return b.String()
}
