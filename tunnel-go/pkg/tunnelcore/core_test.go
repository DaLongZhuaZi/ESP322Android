package tunnelcore

import (
	"encoding/json"
	"testing"
)

func TestControllerStatusAndDNS(t *testing.T) {
	ctrl := NewController(t.TempDir(), "")
	ctrl.SetSystemDNS("192.168.1.1, 8.8.8.8")

	var snap StatusSnapshot
	if err := json.Unmarshal([]byte(ctrl.StatusJSON()), &snap); err != nil {
		t.Fatalf("解析状态 JSON 失败: %v", err)
	}
	if len(snap.DNSServers) != 2 || snap.DNSServers[0] != "192.168.1.1:53" {
		t.Fatalf("DNS 规范化更新失败: %v", snap.DNSServers)
	}
	if snap.Tailnet.BackendState != "Stopped" || snap.SSH.Running {
		t.Fatalf("初始状态应为停止，实际: %+v", snap)
	}
	if err := ctrl.StopAll(); err != nil {
		t.Fatalf("StopAll 失败: %v", err)
	}
}
