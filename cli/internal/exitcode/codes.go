// Package exitcode 定义 espbridge CLI 面向 AI Agent 的标准化退出码。
package exitcode

import "fmt"

const (
	OK                = 0
	InvalidArgs       = 2
	NodeUnreachable   = 10
	AuthFailed        = 11
	NoUsbDevice       = 20
	DeviceLocked      = 21
	ResetSyncFailed   = 30
	FlashVerifyFailed = 31
	Timeout           = 32
)

// CodedError 携带可映射到进程退出码的错误。
type CodedError struct {
	Code    int    `json:"code"`
	Message string `json:"error"`
	Hint    string `json:"hint,omitempty"`
}

func (e *CodedError) Error() string {
	if e.Hint != "" {
		return fmt.Sprintf("[exit=%d] %s (%s)", e.Code, e.Message, e.Hint)
	}
	return fmt.Sprintf("[exit=%d] %s", e.Code, e.Message)
}

func New(code int, msg string, hint string) *CodedError {
	return &CodedError{
		Code:    code,
		Message: msg,
		Hint:    hint,
	}
}
