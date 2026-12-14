package tui

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"time"

	tea "github.com/charmbracelet/bubbletea"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/client"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/i18n"
)

type partitionsResultMsg struct {
	parts []client.PartitionEntry
	err   error
}

type maintActionDoneMsg struct {
	message          string
	reloadPartitions bool
	err              error
}

func (m AppModel) readPartitionsCmd() tea.Cmd {
	return func() tea.Msg {
		ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
		defer cancel()
		cli, _, _, err := m.connectClient(20 * time.Second)
		if err != nil {
			return partitionsResultMsg{err: err}
		}
		devID := m.activeDeviceID()
		if devID == 0 {
			return partitionsResultMsg{err: errors.New(i18n.T("cli.err.no_usb_device"))}
		}
		if _, err := cli.AcquireLease(ctx, devID, 45, false); err != nil {
			return partitionsResultMsg{err: err}
		}
		defer func() { _ = cli.ReleaseLease(context.Background(), devID) }()
		parts, err := cli.ReadPartitions(ctx, devID)
		return partitionsResultMsg{parts: parts, err: err}
	}
}

func (m AppModel) dumpPartitionCmd(part client.PartitionEntry) tea.Cmd {
	return func() tea.Msg {
		ctx, cancel := context.WithTimeout(context.Background(), 90*time.Second)
		defer cancel()
		cli, _, _, err := m.connectClient(90 * time.Second)
		if err != nil {
			return maintActionDoneMsg{err: err}
		}
		devID := m.activeDeviceID()
		if devID == 0 {
			return maintActionDoneMsg{err: errors.New(i18n.T("cli.err.no_usb_device"))}
		}
		if _, err := cli.AcquireLease(ctx, devID, 90, false); err != nil {
			return maintActionDoneMsg{err: err}
		}
		defer func() { _ = cli.ReleaseLease(context.Background(), devID) }()
		data, err := cli.DumpFlash(ctx, devID, part.Offset, part.Size)
		if err != nil {
			return maintActionDoneMsg{err: err}
		}
		outPath := filepath.Join(os.TempDir(), fmt.Sprintf("espbridge_%s_0x%x.bin", part.Label, part.Offset))
		if err := os.WriteFile(outPath, data, 0o644); err != nil {
			return maintActionDoneMsg{err: err}
		}
		sum := sha256.Sum256(data)
		return maintActionDoneMsg{
			message: i18n.T("tui.maint.dump_done", outPath, len(data), hex.EncodeToString(sum[:])[:16]+"..."),
		}
	}
}

func (m AppModel) erasePartitionCmd(part client.PartitionEntry) tea.Cmd {
	return func() tea.Msg {
		ctx, cancel := context.WithTimeout(context.Background(), 60*time.Second)
		defer cancel()
		cli, _, _, err := m.connectClient(60 * time.Second)
		if err != nil {
			return maintActionDoneMsg{err: err}
		}
		devID := m.activeDeviceID()
		if devID == 0 {
			return maintActionDoneMsg{err: errors.New(i18n.T("cli.err.no_usb_device"))}
		}
		if _, err := cli.AcquireLease(ctx, devID, 60, false); err != nil {
			return maintActionDoneMsg{err: err}
		}
		defer func() { _ = cli.ReleaseLease(context.Background(), devID) }()
		if err := cli.EraseDevice(ctx, devID, false, part.Label, nil, nil); err != nil {
			return maintActionDoneMsg{err: err}
		}
		return maintActionDoneMsg{
			message:          i18n.T("cli.erase.done") + ": " + part.Label,
			reloadPartitions: true,
		}
	}
}

func (m *AppModel) handleEraseConfirmKey(msg tea.KeyMsg) tea.Cmd {
	switch strings.ToLower(msg.String()) {
	case "y":
		m.confirmEraseModal = false
		if len(m.partitions) > 0 && m.selectedPart < len(m.partitions) {
			part := m.partitions[m.selectedPart]
			m.busy = true
			m.statusMsg = i18n.T("tui.maint.erasing", part.Label)
			return m.erasePartitionCmd(part)
		}
		return nil
	case "n", "esc":
		m.confirmEraseModal = false
		return nil
	}
	return nil
}

func (m *AppModel) updateMaintTab(msg tea.KeyMsg) tea.Cmd {
	switch msg.String() {
	case "up", "k":
		if m.selectedPart > 0 {
			m.selectedPart--
		}
	case "down", "j":
		if m.selectedPart+1 < len(m.partitions) {
			m.selectedPart++
		}
	case "r":
		m.busy = true
		return m.readPartitionsCmd()
	case "d":
		if len(m.partitions) > 0 && m.selectedPart < len(m.partitions) {
			p := m.partitions[m.selectedPart]
			m.busy = true
			m.statusMsg = i18n.T("tui.maint.dumping", p.Label)
			return m.dumpPartitionCmd(p)
		}
	case "e":
		if len(m.partitions) > 0 && m.selectedPart < len(m.partitions) {
			m.confirmEraseModal = true
		}
	}
	return nil
}

func (m *AppModel) viewMaintTab() string {
	var b strings.Builder
	b.WriteString(selectedRowStyle.Render(i18n.T("tui.maint.title")) + "\n\n")
	if len(m.partitions) == 0 {
		b.WriteString("  " + labelMutedStyle.Render(i18n.T("tui.maint.empty")) + "\n")
	} else {
		for idx, p := range m.partitions {
			prefix := "  "
			if idx == m.selectedPart {
				prefix = "> "
			}
			line := fmt.Sprintf("%s%-14s %-6s/%-8s offset=0x%06X  size=%d KB",
				prefix, p.Label, p.TypeName, p.SubtypeName, p.Offset, p.Size/1024)
			if idx == m.selectedPart {
				b.WriteString(selectedRowStyle.Render(line) + "\n")
			} else {
				b.WriteString(line + "\n")
			}
		}
	}
	b.WriteString("\n" + labelMutedStyle.Render(i18n.T("tui.maint.controls")))
	return b.String()
}
