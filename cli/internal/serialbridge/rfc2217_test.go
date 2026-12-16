package serialbridge

import (
	"bytes"
	"context"
	"encoding/binary"
	"io"
	"net"
	"sync"
	"testing"
	"time"
)

type fakeSerialSession struct {
	mu      sync.Mutex
	sent    [][]byte
	bauds   []int
	dtrs    []bool
	rtss    []bool
	closed  bool
	onRx    func([]byte)
	ctrlCh  chan struct{}
}

func newFakeSerialSession(onRx func([]byte)) *fakeSerialSession {
	return &fakeSerialSession{
		onRx:   onRx,
		ctrlCh: make(chan struct{}, 16),
	}
}

func (f *fakeSerialSession) Send(data []byte) error {
	cp := make([]byte, len(data))
	copy(cp, data)
	f.mu.Lock()
	f.sent = append(f.sent, cp)
	f.mu.Unlock()
	return nil
}

func (f *fakeSerialSession) SetControl(baudRate *int, dtr *bool, rts *bool) error {
	f.mu.Lock()
	if baudRate != nil {
		f.bauds = append(f.bauds, *baudRate)
	}
	if dtr != nil {
		f.dtrs = append(f.dtrs, *dtr)
	}
	if rts != nil {
		f.rtss = append(f.rtss, *rts)
	}
	f.mu.Unlock()
	select {
	case f.ctrlCh <- struct{}{}:
	default:
	}
	return nil
}

func (f *fakeSerialSession) Close() error {
	f.mu.Lock()
	f.closed = true
	f.mu.Unlock()
	return nil
}

func TestRFC2217NegotiationControlAndBinaryPassThrough(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	var session *fakeSerialSession
	sessionReady := make(chan struct{})

	srv := &RFC2217Server{
		Addr:        "127.0.0.1:0",
		DefaultBaud: 115200,
		Opener: func(_ context.Context, baud int, onRx func([]byte)) (StreamSession, error) {
			session = newFakeSerialSession(onRx)
			close(sessionReady)
			return session, nil
		},
	}

	errCh := make(chan error, 1)
	go func() {
		errCh <- srv.ListenAndServe(ctx)
	}()

	// 等待 listener 就绪
	var addr string
	for i := 0; i < 40; i++ {
		if addr = srv.BoundAddr(); addr != "" {
			break
		}
		time.Sleep(15 * time.Millisecond)
	}
	if addr == "" {
		t.Fatalf("RFC 2217 服务端未能绑定端口")
	}

	conn, err := net.DialTimeout("tcp", addr, 2*time.Second)
	if err != nil {
		t.Fatalf("连接 RFC 2217 失败: %v", err)
	}
	defer conn.Close()
	<-sessionReady

	// 1. 读取初始 Telnet 协商序言（15 字节）
	preamble := make([]byte, 15)
	_ = conn.SetReadDeadline(time.Now().Add(2 * time.Second))
	if _, err := io.ReadFull(conn, preamble); err != nil {
		t.Fatalf("读取 Telnet 协商序言失败: %v", err)
	}
	if preamble[0] != telnetIAC || preamble[2] != optBinary {
		t.Fatalf("意外的 Telnet 协商序言: %x", preamble)
	}

	// 2. 发送 SET-BAUDRATE (921600) 并验证回包 101 + 921600
	var baudBuf [4]byte
	binary.BigEndian.PutUint32(baudBuf[:], 921600)
	baudReq := append([]byte{telnetIAC, telnetSB, optComPort, comSetBaudRate}, baudBuf[:]...)
	baudReq = append(baudReq, telnetIAC, telnetSE)
	if _, err := conn.Write(baudReq); err != nil {
		t.Fatalf("写入 SET-BAUDRATE 失败: %v", err)
	}

	respBaud := make([]byte, 10)
	if _, err := io.ReadFull(conn, respBaud); err != nil {
		t.Fatalf("读取 SET-BAUDRATE 响应失败: %v", err)
	}
	if respBaud[3] != comSetBaudRate+comServerOffset || binary.BigEndian.Uint32(respBaud[4:8]) != 921600 {
		t.Fatalf("SET-BAUDRATE 响应异常: %x", respBaud)
	}

	// 3. 发送 SET-CONTROL (DTR=false -> 9, RTS=true -> 11)
	ctrlReq := []byte{
		telnetIAC, telnetSB, optComPort, comSetControl, 9, telnetIAC, telnetSE,
		telnetIAC, telnetSB, optComPort, comSetControl, 11, telnetIAC, telnetSE,
	}
	if _, err := conn.Write(ctrlReq); err != nil {
		t.Fatalf("写入 SET-CONTROL 失败: %v", err)
	}
	respCtrl := make([]byte, 14)
	if _, err := io.ReadFull(conn, respCtrl); err != nil {
		t.Fatalf("读取 SET-CONTROL 响应失败: %v", err)
	}
	if respCtrl[3] != 105 || respCtrl[4] != 9 || respCtrl[10] != 105 || respCtrl[11] != 11 {
		t.Fatalf("SET-CONTROL 响应异常: %x", respCtrl)
	}

	// 4. 验证 IAC (0xFF) 双向透传转义
	if _, err := conn.Write([]byte{'A', telnetIAC, telnetIAC, 'B'}); err != nil {
		t.Fatalf("写入 TX 数据失败: %v", err)
	}
	deadline := time.Now().Add(2 * time.Second)
	for {
		session.mu.Lock()
		joined := bytes.Join(session.sent, nil)
		bauds := append([]int(nil), session.bauds...)
		dtrs := append([]bool(nil), session.dtrs...)
		rtss := append([]bool(nil), session.rtss...)
		session.mu.Unlock()
		if bytes.Equal(joined, []byte{'A', 0xFF, 'B'}) && len(bauds) == 1 && bauds[0] == 921600 && len(dtrs) == 1 && !dtrs[0] && len(rtss) == 1 && rtss[0] {
			break
		}
		if time.Now().After(deadline) {
			t.Fatalf("串口侧状态未匹配: sent=%x bauds=%v dtrs=%v rtss=%v", joined, bauds, dtrs, rtss)
		}
		time.Sleep(15 * time.Millisecond)
	}

	// 5. 串口 RX 含 0xFF 必须双写转义给 TCP 客户端
	session.onRx([]byte{0x01, 0xFF, 0x02})
	rxWire := make([]byte, 4)
	if _, err := io.ReadFull(conn, rxWire); err != nil {
		t.Fatalf("读取转义后 RX 数据失败: %v", err)
	}
	if !bytes.Equal(rxWire, []byte{0x01, 0xFF, 0xFF, 0x02}) {
		t.Fatalf("RX 0xFF 转义失败: %x", rxWire)
	}
}
