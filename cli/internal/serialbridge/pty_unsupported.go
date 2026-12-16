//go:build !linux && !android

package serialbridge

import (
	"context"
	"errors"
	"runtime"

	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/i18n"
)

// PTYBridge 在非 Linux/Android 平台上不可用，引导使用 RFC 2217 串口协议。
type PTYBridge struct {
	LinkPath    string
	DefaultBaud int
	Opener      StreamOpener
	Logf        func(string, ...any)
	OnEvent     func(BridgeEvent)
}

// Run 返回当前平台不支持 /dev/ptmx PTY 的说明。
func (p *PTYBridge) Run(context.Context) error {
	return errors.New(i18n.T("cli.serial_bridge.pty_err_unsupported", runtime.GOOS))
}
