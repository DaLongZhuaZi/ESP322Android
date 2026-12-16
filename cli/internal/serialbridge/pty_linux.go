//go:build linux || android

package serialbridge

import (
	"context"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"syscall"
	"time"

	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/i18n"
	"golang.org/x/sys/unix"
)

// PTYBridge 在无需 Root 的 /dev/ptmx 伪终端与远端 ESP32 串口之间双向转发字节流。
type PTYBridge struct {
	LinkPath    string
	DefaultBaud int
	Opener      StreamOpener
	Logf        func(string, ...any)
	OnEvent     func(BridgeEvent)
}

func (p *PTYBridge) emit(ev BridgeEvent) {
	if ev.Time.IsZero() {
		ev.Time = time.Now()
	}
	if p.OnEvent != nil {
		p.OnEvent(ev)
	}
	if p.Logf != nil && ev.Message != "" {
		p.Logf("%s", ev.Message)
	}
}

// Run 创建 PTY、建立可选符号链接，并持续桥接直到 ctx 取消。
func (p *PTYBridge) Run(ctx context.Context) error {
	masterFile, err := os.OpenFile("/dev/ptmx", os.O_RDWR, 0)
	if err != nil {
		return fmt.Errorf("%s", i18n.T("cli.serial_bridge.pty_err_open", err))
	}
	defer masterFile.Close()

	masterFD := int(masterFile.Fd())
	if err := unix.IoctlSetPointerInt(masterFD, unix.TIOCSPTLCK, 0); err != nil {
		return fmt.Errorf("%s", i18n.T("cli.serial_bridge.pty_err_unlock", err))
	}
	ptyNum, err := unix.IoctlGetUint32(masterFD, unix.TIOCGPTN)
	if err != nil {
		return fmt.Errorf("%s", i18n.T("cli.serial_bridge.pty_err_num", err))
	}
	slavePath := fmt.Sprintf("/dev/pts/%d", ptyNum)

	// 保持一个只读/写从端句柄防止外部串口工具断开时导致 master Read 触发 EIO 退出
	slaveKeepOpen, err := os.OpenFile(slavePath, os.O_RDWR|syscall.O_NOCTTY, 0)
	if err != nil {
		return fmt.Errorf("%s", i18n.T("cli.serial_bridge.pty_err_slave", slavePath, err))
	}
	defer slaveKeepOpen.Close()

	if err := configureRawTermios(int(slaveKeepOpen.Fd())); err != nil {
		return fmt.Errorf("%s", i18n.T("cli.serial_bridge.pty_err_raw", err))
	}

	var createdLink string
	if p.LinkPath != "" {
		expanded := expandHome(p.LinkPath)
		if mkErr := os.MkdirAll(filepath.Dir(expanded), 0o755); mkErr != nil {
			return fmt.Errorf("%s", i18n.T("cli.serial_bridge.pty_err_mkdir", mkErr))
		}
		_ = os.Remove(expanded)
		if symErr := os.Symlink(slavePath, expanded); symErr != nil {
			return fmt.Errorf("%s", i18n.T("cli.serial_bridge.pty_err_symlink", expanded, slavePath, symErr))
		}
		createdLink = expanded
		defer func() { _ = os.Remove(createdLink) }()
	}

	baud := p.DefaultBaud
	if baud <= 0 {
		baud = 115200
	}

	session, err := p.Opener(ctx, baud, func(rx []byte) {
		n, _ := masterFile.Write(rx)
		if n > 0 {
			p.emit(BridgeEvent{Kind: EventTraffic, RxDelta: int64(n)})
		}
	})
	if err != nil {
		return err
	}
	defer func() { _ = session.Close() }()

	if createdLink != "" {
		p.emit(BridgeEvent{
			Kind:     EventPTYReady,
			PTYLink:  createdLink,
			PTYSlave: slavePath,
			BaudRate: baud,
			Message:  i18n.T("cli.serial_bridge.pty_ready_link", createdLink, slavePath),
		})
	} else {
		p.emit(BridgeEvent{
			Kind:     EventPTYReady,
			PTYSlave: slavePath,
			BaudRate: baud,
			Message:  i18n.T("cli.serial_bridge.pty_ready_plain", slavePath),
		})
	}

	go func() {
		<-ctx.Done()
		_ = masterFile.Close()
	}()

	buf := make([]byte, 4096)
	for {
		n, readErr := masterFile.Read(buf)
		if n > 0 {
			chunk := make([]byte, n)
			copy(chunk, buf[:n])
			if sendErr := session.Send(chunk); sendErr != nil {
				return sendErr
			}
			p.emit(BridgeEvent{Kind: EventTraffic, TxDelta: int64(n)})
		}
		if readErr != nil {
			if ctx.Err() != nil || errors.Is(readErr, os.ErrClosed) {
				return nil
			}
			return readErr
		}
	}
}

func configureRawTermios(fd int) error {
	t, err := unix.IoctlGetTermios(fd, unix.TCGETS)
	if err != nil {
		return err
	}
	t.Iflag &^= unix.IGNBRK | unix.BRKINT | unix.PARMRK | unix.ISTRIP | unix.INLCR | unix.IGNCR | unix.ICRNL | unix.IXON | unix.IXOFF | unix.IXANY
	t.Oflag &^= unix.OPOST
	t.Lflag &^= unix.ECHO | unix.ECHONL | unix.ICANON | unix.ISIG | unix.IEXTEN
	t.Cflag &^= unix.CSIZE | unix.PARENB
	t.Cflag |= unix.CS8 | unix.CREAD | unix.CLOCAL
	t.Cc[unix.VMIN] = 1
	t.Cc[unix.VTIME] = 0
	return unix.IoctlSetTermios(fd, unix.TCSETS, t)
}

func expandHome(path string) string {
	if len(path) >= 2 && path[:2] == "~/" {
		if home, err := os.UserHomeDir(); err == nil && home != "" {
			return filepath.Join(home, path[2:])
		}
	}
	return path
}
