package tui

import (
	"context"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"time"

	"github.com/charmbracelet/bubbles/textinput"
	tea "github.com/charmbracelet/bubbletea"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/client"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/i18n"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/idf"
)

var (
	flashBaudOptions  = []int{115200, 460800, 921600, 1500000}
	flashAfterOptions = []string{"hard_reset", "no_reset", "no_reset_stub"}
)

type flashEventMsg struct {
	status client.FlashJobStatus
	err    error
}

func (m *AppModel) resolveFlashRegions() ([]idf.FlashFile, *idf.Manifest, error) {
	raw := strings.TrimSpace(m.flashPathIn.Value())
	if raw == "" {
		return nil, nil, errors.New(i18n.T("cli.flash.err.no_files"))
	}
	if m.flashModeIDF {
		manifest, err := idf.ParseBuildDir(raw)
		if err != nil {
			return nil, nil, err
		}
		return manifest.Files, manifest, nil
	}
	parts := strings.Fields(raw)
	if len(parts)%2 != 0 {
		return nil, nil, errors.New(i18n.T("cli.flash.err.no_files"))
	}
	var out []idf.FlashFile
	for i := 0; i < len(parts); i += 2 {
		off, err := idf.ParseOffset(parts[i])
		if err != nil {
			return nil, nil, errors.New(i18n.T("cli.flash.err.bad_offset", parts[i]))
		}
		out = append(out, idf.FlashFile{
			Offset: off,
			Path:   parts[i+1],
			Label:  filepath.Base(parts[i+1]),
		})
	}
	return out, nil, nil
}

func (m *AppModel) startFlashCmd() tea.Cmd {
	regions, _, err := m.resolveFlashRegions()
	if err != nil {
		return func() tea.Msg { return flashEventMsg{err: err} }
	}
	baud := flashBaudOptions[m.flashBaudIdx]
	useStub := m.flashUseStub
	compress := m.flashCompress
	afterMode := strings.ToUpper(flashAfterOptions[m.flashAfterIdx])
	evtCh := make(chan flashEventMsg, 32)
	m.flashEvtCh = evtCh
	m.flashRunning = true

	go func() {
		defer close(evtCh)
		ctx, cancel := context.WithTimeout(context.Background(), 180*time.Second)
		defer cancel()

		cli, _, _, err := m.connectClient(60 * time.Second)
		if err != nil {
			evtCh <- flashEventMsg{err: err}
			return
		}
		devID := m.activeDeviceID()
		if devID == 0 {
			devs, err := cli.ListDevices(ctx)
			if err != nil || len(devs) == 0 {
				evtCh <- flashEventMsg{err: errors.New(i18n.T("cli.err.no_usb_device"))}
				return
			}
			devID = devs[0].DeviceID
		}
		if _, err := cli.AcquireLease(ctx, devID, 180, false); err != nil {
			evtCh <- flashEventMsg{err: err}
			return
		}
		defer func() { _ = cli.ReleaseLease(context.Background(), devID) }()

		var refs []client.FlashRegionRef
		for _, r := range regions {
			raw, err := os.ReadFile(r.Path)
			if err != nil {
				evtCh <- flashEventMsg{err: err}
				return
			}
			sha, _, err := cli.UploadBlobIfNeeded(ctx, raw)
			if err != nil {
				evtCh <- flashEventMsg{err: err}
				return
			}
			refs = append(refs, client.FlashRegionRef{Offset: r.Offset, SHA256: sha, Label: r.Label})
		}

		jobID, err := cli.StartFlashJob(ctx, devID, client.FlashJobRequest{
			Regions: refs,
			Options: client.FlashOptions{
				BaudRate:    baud,
				FlashMode:   "KEEP",
				FlashFreq:   "KEEP",
				FlashSize:   "detect",
				BeforeReset: "DEFAULT_RESET",
				AfterReset:  afterMode,
				UseStub:     useStub,
				Compress:    compress,
				VerifyMD5:   true,
			},
		})
		if err != nil {
			evtCh <- flashEventMsg{err: err}
			return
		}

		finalSt, err := cli.StreamJobEvents(ctx, jobID, func(st client.FlashJobStatus) {
			evtCh <- flashEventMsg{status: st}
		})
		if err != nil {
			evtCh <- flashEventMsg{err: err}
			return
		}
		if finalSt != nil {
			evtCh <- flashEventMsg{status: *finalSt}
		}
	}()

	return waitFlashEventCmd(evtCh)
}

func waitFlashEventCmd(ch <-chan flashEventMsg) tea.Cmd {
	if ch == nil {
		return nil
	}
	return func() tea.Msg {
		msg, ok := <-ch
		if !ok {
			return flashEventMsg{status: client.FlashJobStatus{Done: true}}
		}
		return msg
	}
}

func (m *AppModel) handleFlashConfirmKey(msg tea.KeyMsg) tea.Cmd {
	switch strings.ToLower(msg.String()) {
	case "y":
		m.confirmFlashModal = false
		return m.startFlashCmd()
	case "n", "esc":
		m.confirmFlashModal = false
		return nil
	}
	return nil
}

func (m *AppModel) triggerFlashConfirm() {
	regions, _, err := m.resolveFlashRegions()
	if err != nil {
		m.errMsg = err.Error()
		return
	}
	m.errMsg = ""
	m.flashRegionCount = len(regions)
	m.confirmFlashModal = true
}

func (m *AppModel) updateFlashTab(msg tea.KeyMsg) tea.Cmd {
	k := msg.String()
	if m.flashFocus == 0 && m.flashPathIn.Focused() {
		switch k {
		case "esc":
			m.flashPathIn.Blur()
			return nil
		case "down":
			m.flashPathIn.Blur()
			m.flashFocus = 1
			return nil
		case "enter":
			m.flashPathIn.Blur()
			if m.flashRunning {
				return nil
			}
			m.triggerFlashConfirm()
			return nil
		}
		var cmd tea.Cmd
		m.flashPathIn, cmd = m.flashPathIn.Update(msg)
		return cmd
	}

	switch k {
	case "up":
		if m.flashFocus > 0 {
			m.flashFocus--
		}
		if m.flashFocus == 0 {
			m.flashPathIn.Focus()
			return textinput.Blink
		}
	case "down":
		m.flashFocus = (m.flashFocus + 1) % 5
		if m.flashFocus == 0 {
			m.flashPathIn.Focus()
			return textinput.Blink
		}
	case "m":
		m.flashModeIDF = !m.flashModeIDF
	case " ":
		switch m.flashFocus {
		case 1:
			m.flashBaudIdx = (m.flashBaudIdx + 1) % len(flashBaudOptions)
		case 2:
			m.flashUseStub = !m.flashUseStub
		case 3:
			m.flashCompress = !m.flashCompress
		case 4:
			m.flashAfterIdx = (m.flashAfterIdx + 1) % len(flashAfterOptions)
		}
	case "enter":
		if m.flashFocus == 0 {
			m.flashPathIn.Focus()
			return textinput.Blink
		}
		if !m.flashRunning {
			m.triggerFlashConfirm()
		}
	}
	return nil
}

func (m *AppModel) viewFlashTab() string {
	var b strings.Builder
	modeTxt := i18n.T("tui.flash.mode_bin")
	if m.flashModeIDF {
		modeTxt = i18n.T("tui.flash.mode_idf")
	}
	b.WriteString(selectedRowStyle.Render(i18n.T("tui.flash.title")) + "  |  " + modeTxt + "\n\n")

	focusMark := func(idx int) string {
		if m.flashFocus == idx {
			return "> "
		}
		return "  "
	}

	b.WriteString(focusMark(0) + i18n.T("tui.flash.path_label") + "\n")
	b.WriteString("  " + m.flashPathIn.View() + "\n\n")
	b.WriteString(fmt.Sprintf("%s%s: %d\n", focusMark(1), i18n.T("tui.flash.baud"), flashBaudOptions[m.flashBaudIdx]))
	b.WriteString(fmt.Sprintf("%s%s: %v\n", focusMark(2), i18n.T("tui.flash.stub"), m.flashUseStub))
	b.WriteString(fmt.Sprintf("%s%s: %v\n", focusMark(3), i18n.T("tui.flash.compress"), m.flashCompress))
	b.WriteString(fmt.Sprintf("%s%s: %s\n", focusMark(4), i18n.T("tui.flash.after"), flashAfterOptions[m.flashAfterIdx]))

	if regions, _, err := m.resolveFlashRegions(); err == nil && len(regions) > 0 {
		b.WriteString("\n" + selectedRowStyle.Render(i18n.T("tui.flash.regions_preview", len(regions))) + "\n")
		for _, r := range regions {
			b.WriteString(fmt.Sprintf("  - 0x%06X  %s (%s)\n", r.Offset, r.Label, r.Path))
		}
	}

	b.WriteString("\n")
	if m.flashRunning && m.flashLastSt != nil {
		pct := m.flashLastSt.ProgressPercent / 100.0
		b.WriteString(m.flashProgress.ViewAs(pct) + fmt.Sprintf("  %s (%.1f KB/s)\n", m.flashLastSt.Message, m.flashLastSt.SpeedKBps))
	} else if m.flashRunning {
		b.WriteString(statusWarnStyle.Render(i18n.T("tui.flash.running")) + "\n")
	} else {
		b.WriteString(labelMutedStyle.Render(i18n.T("tui.flash.idle")) + "\n")
	}

	b.WriteString("\n" + labelMutedStyle.Render(i18n.T("tui.flash.controls")))
	return b.String()
}
