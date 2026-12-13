package exitcode

import (
	"errors"
	"testing"
)

func TestCodedErrorFormatting(t *testing.T) {
	err := New(NoUsbDevice, "未检测到已授权的 ESP32 USB 设备", "请检查 C2C 线缆或点击手机端授权弹窗")
	var coded *CodedError
	if !errors.As(err, &coded) {
		t.Fatal("无法断言为 CodedError")
	}
	if coded.Code != 20 {
		t.Fatalf("期望退出码 20，实际 %d", coded.Code)
	}
}
