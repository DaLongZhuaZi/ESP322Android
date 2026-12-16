package serialbridge

import (
	"bufio"
	"context"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"net"
	"sync"
	"time"

	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/i18n"
)

// Telnet / RFC 2217 协议控制字节与子命令定义。
const (
	telnetIAC  byte = 255
	telnetDONT byte = 254
	telnetDO   byte = 253
	telnetWONT byte = 252
	telnetWILL byte = 251
	telnetSB   byte = 250
	telnetSE   byte = 240

	optBinary  byte = 0
	optSGA     byte = 3
	optComPort byte = 44

	comSetBaudRate  byte = 1
	comSetDataSize  byte = 2
	comSetParity    byte = 3
	comSetStopSize  byte = 4
	comSetControl   byte = 5
	comFlowSuspend  byte = 10
	comFlowResume   byte = 11
	comPurgeData    byte = 12
	comServerOffset byte = 100
)

// StreamSession 抽象远端串口会话，便于单元测试隔离 WebSocket。
type StreamSession interface {
	Send(data []byte) error
	SetControl(baudRate *int, dtr *bool, rts *bool) error
	Close() error
}

// StreamOpener 在客户端接入（或 PTY 启动）时打开串口传输会话。
type StreamOpener func(ctx context.Context, baud int, onRx func([]byte)) (StreamSession, error)

// RFC2217Server 在本地 TCP 地址提供兼容 esptool/pyserial/idf_monitor 的 RFC 2217 服务。
type RFC2217Server struct {
	Addr        string
	DefaultBaud int
	Opener      StreamOpener
	Logf        func(string, ...any)
	OnEvent     func(BridgeEvent)

	mu       sync.Mutex
	listener net.Listener
}

// ListenAndServe 开始监听并循环服务 TCP 客户端直到 ctx 取消。
func (s *RFC2217Server) ListenAndServe(ctx context.Context) error {
	ln, err := net.Listen("tcp", s.Addr)
	if err != nil {
		return fmt.Errorf("listen %s: %w", s.Addr, err)
	}
	s.mu.Lock()
	s.listener = ln
	s.mu.Unlock()

	bound := ln.Addr().String()
	s.emit(BridgeEvent{
		Kind:    EventRFCListen,
		Addr:    bound,
		Message: i18n.T("cli.serial_bridge.rfc_listen", bound),
	})

	go func() {
		<-ctx.Done()
		_ = ln.Close()
	}()

	for {
		conn, err := ln.Accept()
		if err != nil {
			if ctx.Err() != nil || errors.Is(err, net.ErrClosed) {
				return nil
			}
			return err
		}
		// 单串口硬件独占：按顺序服务连接（新连接等待前一个断开或顺序复用）
		s.serveConn(ctx, conn)
	}
}

// BoundAddr 返回实际绑定的监听地址（支持 :0 随机端口）。
func (s *RFC2217Server) BoundAddr() string {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.listener == nil {
		return ""
	}
	return s.listener.Addr().String()
}

func (s *RFC2217Server) emit(ev BridgeEvent) {
	if ev.Time.IsZero() {
		ev.Time = time.Now()
	}
	if s.OnEvent != nil {
		s.OnEvent(ev)
	}
	if s.Logf != nil && ev.Message != "" {
		s.Logf("%s", ev.Message)
	}
}

func (s *RFC2217Server) serveConn(parentCtx context.Context, conn net.Conn) {
	peer := ""
	if conn.RemoteAddr() != nil {
		peer = conn.RemoteAddr().String()
	}
	defer conn.Close()
	connCtx, cancelConn := context.WithCancel(parentCtx)
	defer cancelConn()

	var writeMu sync.Mutex
	writeRaw := func(data []byte) error {
		writeMu.Lock()
		defer writeMu.Unlock()
		_, err := conn.Write(data)
		return err
	}

	baud := s.DefaultBaud
	if baud <= 0 {
		baud = 115200
	}

	session, err := s.Opener(connCtx, baud, func(rx []byte) {
		escaped := escapeTelnetIAC(rx)
		_ = writeRaw(escaped)
		if len(rx) > 0 {
			s.emit(BridgeEvent{Kind: EventTraffic, RxDelta: int64(len(rx))})
		}
	})
	if err != nil {
		s.emit(BridgeEvent{
			Kind:    EventError,
			Peer:    peer,
			Message: i18n.T("cli.serial_bridge.rfc_open_err", err),
		})
		return
	}
	defer func() {
		_ = session.Close()
		s.emit(BridgeEvent{
			Kind:    EventRFCClose,
			Peer:    peer,
			Message: i18n.T("cli.serial_bridge.rfc_peer_closed", peer),
		})
	}()

	s.emit(BridgeEvent{
		Kind:     EventRFCConnect,
		Peer:     peer,
		BaudRate: baud,
		Message:  i18n.T("cli.serial_bridge.rfc_peer_connected", peer),
	})

	// 主动声明支持 Binary / Suppress Go Ahead / COM-PORT-OPTION
	_ = writeRaw([]byte{
		telnetIAC, telnetWILL, optBinary,
		telnetIAC, telnetDO, optBinary,
		telnetIAC, telnetWILL, optSGA,
		telnetIAC, telnetDO, optSGA,
		telnetIAC, telnetWILL, optComPort,
	})

	state := &comPortState{
		baudRate: uint32(baud),
		dataSize: 8,
		parity:   1, // NONE
		stopSize: 1, // 1 stop bit
		control:  0,
	}

	reader := bufio.NewReader(conn)
	const (
		stData = iota
		stIAC
		stVerb
		stSB
		stSBIAC
	)
	parseState := stData
	var verb byte
	var sbBuf []byte
	var txBatch []byte

	flushTX := func() error {
		if len(txBatch) == 0 {
			return nil
		}
		n := int64(len(txBatch))
		err := session.Send(txBatch)
		txBatch = txBatch[:0]
		if err == nil && n > 0 {
			s.emit(BridgeEvent{Kind: EventTraffic, TxDelta: n})
		}
		return err
	}

	repliedDo := make(map[byte]bool)
	repliedWill := make(map[byte]bool)

	for {
		b, err := reader.ReadByte()
		if err != nil {
			_ = flushTX()
			if !errors.Is(err, io.EOF) && connCtx.Err() == nil {
				s.emit(BridgeEvent{
					Kind:    EventWarn,
					Peer:    peer,
					Message: i18n.T("cli.serial_bridge.rfc_read_end", err),
				})
			}
			return
		}

		switch parseState {
		case stData:
			if b == telnetIAC {
				if err := flushTX(); err != nil {
					return
				}
				parseState = stIAC
			} else {
				txBatch = append(txBatch, b)
				// 缓冲区内仍有普通可读字节时尽量合批发送，降低 WS 帧碎片
				if reader.Buffered() == 0 {
					if err := flushTX(); err != nil {
						return
					}
				}
			}
		case stIAC:
			switch b {
			case telnetIAC:
				txBatch = append(txBatch, telnetIAC)
				parseState = stData
				if reader.Buffered() == 0 {
					if err := flushTX(); err != nil {
						return
					}
				}
			case telnetDO, telnetDONT, telnetWILL, telnetWONT:
				verb = b
				parseState = stVerb
			case telnetSB:
				sbBuf = sbBuf[:0]
				parseState = stSB
			default:
				parseState = stData
			}
		case stVerb:
			opt := b
			switch verb {
			case telnetDO:
				if (opt == optBinary || opt == optSGA || opt == optComPort) && !repliedDo[opt] {
					repliedDo[opt] = true
					_ = writeRaw([]byte{telnetIAC, telnetWILL, opt})
				} else if opt != optBinary && opt != optSGA && opt != optComPort {
					_ = writeRaw([]byte{telnetIAC, telnetWONT, opt})
				}
			case telnetWILL:
				if (opt == optBinary || opt == optSGA || opt == optComPort) && !repliedWill[opt] {
					repliedWill[opt] = true
					_ = writeRaw([]byte{telnetIAC, telnetDO, opt})
				} else if opt != optBinary && opt != optSGA && opt != optComPort {
					_ = writeRaw([]byte{telnetIAC, telnetDONT, opt})
				}
			}
			parseState = stData
		case stSB:
			if b == telnetIAC {
				parseState = stSBIAC
			} else if len(sbBuf) < 64 {
				sbBuf = append(sbBuf, b)
			}
		case stSBIAC:
			if b == telnetIAC {
				if len(sbBuf) < 64 {
					sbBuf = append(sbBuf, telnetIAC)
				}
				parseState = stSB
			} else if b == telnetSE {
				reply := s.handleComPortSubneg(sbBuf, state, session)
				if len(reply) > 0 {
					_ = writeRaw(reply)
				}
				parseState = stData
			} else {
				parseState = stData
			}
		}
	}
}

type comPortState struct {
	baudRate uint32
	dataSize byte
	parity   byte
	stopSize byte
	control  byte
}

func (s *RFC2217Server) handleComPortSubneg(sb []byte, st *comPortState, session StreamSession) []byte {
	if len(sb) < 2 || sb[0] != optComPort {
		return nil
	}
	cmd := sb[1]
	val := sb[2:]

	switch cmd {
	case comSetBaudRate:
		if len(val) >= 4 {
			reqBaud := binary.BigEndian.Uint32(val[:4])
			if reqBaud > 0 {
				st.baudRate = reqBaud
				bInt := int(reqBaud)
				_ = session.SetControl(&bInt, nil, nil)
				s.emit(BridgeEvent{
					Kind:     EventControl,
					BaudRate: bInt,
					Message:  i18n.T("cli.serial_bridge.rfc_baud_changed", bInt),
				})
			}
		}
		var respVal [4]byte
		binary.BigEndian.PutUint32(respVal[:], st.baudRate)
		return buildSubnegReply(cmd+comServerOffset, respVal[:])

	case comSetDataSize:
		if len(val) >= 1 && val[0] > 0 {
			st.dataSize = val[0]
		}
		return buildSubnegReply(cmd+comServerOffset, []byte{st.dataSize})

	case comSetParity:
		if len(val) >= 1 && val[0] > 0 {
			st.parity = val[0]
		}
		return buildSubnegReply(cmd+comServerOffset, []byte{st.parity})

	case comSetStopSize:
		if len(val) >= 1 && val[0] > 0 {
			st.stopSize = val[0]
		}
		return buildSubnegReply(cmd+comServerOffset, []byte{st.stopSize})

	case comSetControl:
		if len(val) >= 1 {
			c := val[0]
			if c > 0 {
				st.control = c
			}
			var dtrPtr, rtsPtr *bool
			t := true
			f := false
			switch c {
			case 8:
				dtrPtr = &t
			case 9:
				dtrPtr = &f
			case 11:
				rtsPtr = &t
			case 12:
				rtsPtr = &f
			}
			if dtrPtr != nil || rtsPtr != nil {
				_ = session.SetControl(nil, dtrPtr, rtsPtr)
				sigName := "DTR"
				sigVal := false
				if dtrPtr != nil {
					sigName = "DTR"
					sigVal = *dtrPtr
				} else if rtsPtr != nil {
					sigName = "RTS"
					sigVal = *rtsPtr
				}
				s.emit(BridgeEvent{
					Kind:    EventControl,
					DTR:     dtrPtr,
					RTS:     rtsPtr,
					Message: i18n.T("cli.serial_bridge.rfc_ctrl_changed", sigName, sigVal),
				})
			}
		}
		return buildSubnegReply(cmd+comServerOffset, []byte{st.control})

	case comPurgeData, comFlowSuspend, comFlowResume:
		var ack []byte
		if len(val) >= 1 {
			ack = []byte{val[0]}
		}
		return buildSubnegReply(cmd+comServerOffset, ack)
	}
	return nil
}

func buildSubnegReply(cmd byte, value []byte) []byte {
	out := make([]byte, 0, 6+len(value)*2)
	out = append(out, telnetIAC, telnetSB, optComPort, cmd)
	out = append(out, escapeTelnetIAC(value)...)
	out = append(out, telnetIAC, telnetSE)
	return out
}

func escapeTelnetIAC(raw []byte) []byte {
	hasIAC := false
	for _, b := range raw {
		if b == telnetIAC {
			hasIAC = true
			break
		}
	}
	if !hasIAC {
		return raw
	}
	out := make([]byte, 0, len(raw)+4)
	for _, b := range raw {
		out = append(out, b)
		if b == telnetIAC {
			out = append(out, telnetIAC)
		}
	}
	return out
}
