// Package tui 提供基于 Bubble Tea 的纯 Go 跨平台 ESPBridge 交互式终端工作台。
package tui

import (
	"strings"

	"github.com/charmbracelet/lipgloss"
)

var (
	colorAccent  = lipgloss.Color("39")
	colorActive  = lipgloss.Color("86")
	colorMuted   = lipgloss.Color("243")
	colorWarn    = lipgloss.Color("214")
	colorDanger  = lipgloss.Color("196")
	colorSuccess = lipgloss.Color("42")
	colorBorder  = lipgloss.Color("238")

	headerStyle = lipgloss.NewStyle().
			Bold(true).
			Foreground(lipgloss.Color("230")).
			Background(lipgloss.Color("24")).
			Padding(0, 1)

	activeTabStyle = lipgloss.NewStyle().
			Bold(true).
			Foreground(lipgloss.Color("230")).
			Background(colorAccent).
			Padding(0, 2)

	inactiveTabStyle = lipgloss.NewStyle().
				Foreground(lipgloss.Color("250")).
				Background(lipgloss.Color("236")).
				Padding(0, 2)

	panelStyle = lipgloss.NewStyle().
			Border(lipgloss.RoundedBorder()).
			BorderForeground(colorBorder).
			Padding(0, 1)

	footerStyle = lipgloss.NewStyle().
			Foreground(colorMuted).
			Padding(0, 1)

	statusSuccessStyle = lipgloss.NewStyle().Foreground(colorSuccess).Bold(true)
	statusErrStyle     = lipgloss.NewStyle().Foreground(colorDanger).Bold(true)
	statusWarnStyle    = lipgloss.NewStyle().Foreground(colorWarn).Bold(true)
	labelMutedStyle    = lipgloss.NewStyle().Foreground(colorMuted)
	selectedRowStyle   = lipgloss.NewStyle().Foreground(colorActive).Bold(true)

	modalBoxStyle = lipgloss.NewStyle().
			Border(lipgloss.DoubleBorder()).
			BorderForeground(colorAccent).
			Padding(1, 2)

	dangerModalStyle = lipgloss.NewStyle().
				Border(lipgloss.DoubleBorder()).
				BorderForeground(colorDanger).
				Padding(1, 2)
)

// styleSerialLine 对标准 ESP-IDF 日志（E / W / I / D）及 TX 行着色显示。
func styleSerialLine(line string) string {
	trimmed := strings.TrimSpace(line)
	switch {
	case strings.HasPrefix(trimmed, "[TX]"):
		return lipgloss.NewStyle().Foreground(colorAccent).Render(line)
	case strings.HasPrefix(trimmed, "E (") || strings.Contains(trimmed, "Guru Meditation") || strings.Contains(trimmed, "Backtrace"):
		return lipgloss.NewStyle().Foreground(colorDanger).Render(line)
	case strings.HasPrefix(trimmed, "W ("):
		return lipgloss.NewStyle().Foreground(colorWarn).Render(line)
	case strings.HasPrefix(trimmed, "I ("):
		return lipgloss.NewStyle().Foreground(colorSuccess).Render(line)
	case strings.HasPrefix(trimmed, "D ("):
		return lipgloss.NewStyle().Foreground(colorMuted).Render(line)
	default:
		return line
	}
}
