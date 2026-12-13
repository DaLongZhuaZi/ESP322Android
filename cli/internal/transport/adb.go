package transport

import (
	"bytes"
	"fmt"
	"os/exec"
	"strings"
)

type ADBDevice struct {
	Serial string `json:"serial"`
	State  string `json:"state"`
	Model  string `json:"model,omitempty"`
}

func DiscoverADB() ([]ADBDevice, error) {
	cmd := exec.Command("adb", "devices", "-l")
	out, err := cmd.Output()
	if err != nil {
		return nil, err
	}
	lines := strings.Split(string(out), "\n")
	var list []ADBDevice
	for _, line := range lines {
		line = strings.TrimSpace(line)
		if line == "" || strings.HasPrefix(line, "List of devices") {
			continue
		}
		fields := strings.Fields(line)
		if len(fields) < 2 || fields[1] != "device" {
			continue
		}
		dev := ADBDevice{Serial: fields[0], State: fields[1]}
		for _, f := range fields[2:] {
			if strings.HasPrefix(f, "model:") {
				dev.Model = strings.TrimPrefix(f, "model:")
			}
		}
		list = append(list, dev)
	}
	return list, nil
}

// SetupADBForward 建立随机本地端口到手机 48321 的 ADB 端口转发。
func SetupADBForward(serial string, remotePort int) (string, error) {
	args := make([]string, 0, 6)
	if strings.TrimSpace(serial) != "" {
		args = append(args, "-s", serial)
	}
	args = append(args, "forward", "tcp:0", fmt.Sprintf("tcp:%d", remotePort))
	out, err := exec.Command("adb", args...).CombinedOutput()
	if err != nil {
		return "", fmt.Errorf("adb forward 失败: %w (%s)", err, strings.TrimSpace(string(out)))
	}
	localPort := strings.TrimSpace(string(bytes.TrimSpace(out)))
	return fmt.Sprintf("http://127.0.0.1:%s", localPort), nil
}
