package serialbridge

import "time"

// EventKind 描述串口桥接器运行期产生的结构化事件类型。
type EventKind string

const (
	EventInfo       EventKind = "info"
	EventWarn       EventKind = "warn"
	EventError      EventKind = "error"
	EventRFCListen  EventKind = "rfc_listen"
	EventRFCConnect EventKind = "rfc_connect"
	EventRFCClose   EventKind = "rfc_close"
	EventPTYReady   EventKind = "pty_ready"
	EventControl    EventKind = "control"
	EventTraffic    EventKind = "traffic"
)

// BridgeEvent 携带事件分类、可选实时状态增量与面向用户的文本消息。
type BridgeEvent struct {
	Time     time.Time `json:"time"`
	Kind     EventKind `json:"kind"`
	Message  string    `json:"message,omitempty"`
	Addr     string    `json:"addr,omitempty"`
	Peer     string    `json:"peer,omitempty"`
	PTYLink  string    `json:"ptyLink,omitempty"`
	PTYSlave string    `json:"ptySlave,omitempty"`
	BaudRate int       `json:"baudRate,omitempty"`
	DTR      *bool     `json:"dtr,omitempty"`
	RTS      *bool     `json:"rts,omitempty"`
	TxDelta  int64     `json:"txDelta,omitempty"`
	RxDelta  int64     `json:"rxDelta,omitempty"`
}
