package transport

import (
	"fmt"
	"strings"

	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/config"
)

type ResolvedEndpoint struct {
	Channel string
	BaseURL string
}

// ResolveEndpoint 按 adb -> lan -> tailnet -> cloudflared -> ssh 优先级挑选可用通道。
func ResolveEndpoint(profile config.NodeProfile, via string) (ResolvedEndpoint, error) {
	mode := strings.ToLower(strings.TrimSpace(via))
	if mode == "" || mode == "auto" {
		// 优先尝试本地 ADB 转发
		if adbList, err := DiscoverADB(); err == nil && len(adbList) > 0 {
			serial := pickADBSerial(profile, adbList)
			if url, err := SetupADBForward(serial, 48321); err == nil {
				return ResolvedEndpoint{Channel: "adb", BaseURL: url}, nil
			}
		}
		for _, ch := range []string{"lan", "tailnet", "cloudflared", "ssh"} {
			if ep := strings.TrimSpace(profile.Endpoints[ch]); ep != "" {
				return ResolvedEndpoint{Channel: ch, BaseURL: ep}, nil
			}
		}
		if ep := strings.TrimSpace(profile.Endpoints["adb"]); ep != "" {
			return ResolvedEndpoint{Channel: "adb", BaseURL: ep}, nil
		}
		return ResolvedEndpoint{}, fmt.Errorf("节点 %s 没有可用的连接端点", profile.Name)
	}

	if mode == "adb" {
		serial := strings.TrimSpace(profile.ADBSerial)
		if serial == "" {
			adbList, err := DiscoverADB()
			if err != nil {
				return ResolvedEndpoint{}, fmt.Errorf("枚举 ADB 设备失败: %w", err)
			}
			if len(adbList) == 0 {
				return ResolvedEndpoint{}, fmt.Errorf("未检测到在线 ADB 设备，无法建立 --via adb 转发")
			}
			serial = pickADBSerial(profile, adbList)
		}
		url, err := SetupADBForward(serial, 48321)
		if err != nil {
			return ResolvedEndpoint{}, err
		}
		return ResolvedEndpoint{Channel: "adb", BaseURL: url}, nil
	}

	ep := strings.TrimSpace(profile.Endpoints[mode])
	if ep == "" {
		return ResolvedEndpoint{}, fmt.Errorf("节点 %s 未配置 %s 通道端点", profile.Name, mode)
	}
	return ResolvedEndpoint{Channel: mode, BaseURL: ep}, nil
}

func pickADBSerial(profile config.NodeProfile, list []ADBDevice) string {
	if s := strings.TrimSpace(profile.ADBSerial); s != "" {
		return s
	}
	for _, dev := range list {
		if dev.Model != "" && profile.Name != "" && strings.EqualFold(dev.Model, profile.Name) {
			return dev.Serial
		}
	}
	return list[0].Serial
}
