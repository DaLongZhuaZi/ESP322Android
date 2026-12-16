// Package netif 为 Android 11+ 沙箱注入由系统 ConnectivityManager 采集的网卡与地址列表，
// 通过 netmon.RegisterInterfaceGetter 绕过 SELinux 对 NETLINK_ROUTE 的 permission denied 限制。
package netif

import (
	"net"
	"strings"
	"sync"

	"tailscale.com/net/netmon"
	"tailscale.com/net/netns"
)

// InterfaceSpec 描述由 Android 宿主机传入的单张网络接口及其 IP/CIDR 地址。
type InterfaceSpec struct {
	Name     string   `json:"name"`
	Index    int      `json:"index,omitempty"`
	Up       bool     `json:"up"`
	Loopback bool     `json:"loopback"`
	Addrs    []string `json:"addrs"`
}

var (
	mu        sync.RWMutex
	stored    []InterfaceSpec
	hasStored bool
)

// Install 向 tailscale netmon 注册网卡枚举回调并关闭 netns 的内核 socket 绑定，
// 防止纯用户态 tsnet 在无默认路由表权限时将外网连接误绑到 lo 回环口。应在 tsnet.Server 启动前调用。
func Install() {
	netns.SetEnabled(false)
	netmon.RegisterInterfaceGetter(getInterfaces)
}

// SetInterfaces 更新由 Android 同步的网卡快照；传空切片仍保留安全兜底逻辑。
func SetInterfaces(specs []InterfaceSpec) {
	copied := make([]InterfaceSpec, 0, len(specs))
	for _, sp := range specs {
		name := strings.TrimSpace(sp.Name)
		if name == "" {
			continue
		}
		addrs := make([]string, 0, len(sp.Addrs))
		for _, a := range sp.Addrs {
			if t := strings.TrimSpace(a); t != "" {
				addrs = append(addrs, t)
			}
		}
		copied = append(copied, InterfaceSpec{
			Name:     name,
			Index:    sp.Index,
			Up:       sp.Up,
			Loopback: sp.Loopback,
			Addrs:    addrs,
		})
	}

	mu.Lock()
	stored = copied
	hasStored = true
	mu.Unlock()
}

// Count 返回当前缓存的宿主机注入网卡数量（不含自动兜底回环）。
func Count() int {
	mu.RLock()
	defer mu.RUnlock()
	if !hasStored {
		return 0
	}
	return len(stored)
}

func getInterfaces() ([]netmon.Interface, error) {
	mu.RLock()
	ok := hasStored
	var specs []InterfaceSpec
	if ok && len(stored) > 0 {
		specs = append([]InterfaceSpec(nil), stored...)
	}
	mu.RUnlock()

	if ok && len(specs) > 0 {
		return convertSpecs(specs), nil
	}

	// 尚未收到宿主机注入列表时，先尝试原生查询；失败则平稳回退至回环兜底，永不返回 error。
	ifs, err := net.Interfaces()
	if err == nil && len(ifs) > 0 {
		ret := make([]netmon.Interface, len(ifs))
		for i := range ifs {
			ret[i] = netmon.Interface{Interface: &ifs[i]}
		}
		return ret, nil
	}
	return fallbackLoopbackOnly(), nil
}

func convertSpecs(specs []InterfaceSpec) []netmon.Interface {
	out := make([]netmon.Interface, 0, len(specs)+1)
	hasLoopback := false

	for i, sp := range specs {
		isLo := sp.Loopback || sp.Name == "lo"
		if isLo {
			hasLoopback = true
		}
		idx := sp.Index
		if idx <= 0 {
			idx = i + 1
		}
		flags := net.FlagMulticast | net.FlagBroadcast
		if isLo {
			flags = net.FlagLoopback
		}
		if sp.Up {
			flags |= net.FlagUp
		}

		altAddrs := make([]net.Addr, 0, len(sp.Addrs))
		for _, raw := range sp.Addrs {
			if ipNet := parseAddrOrCIDR(raw); ipNet != nil {
				altAddrs = append(altAddrs, ipNet)
			}
		}

		out = append(out, netmon.Interface{
			Interface: &net.Interface{
				Index: idx,
				MTU:   1500,
				Name:  sp.Name,
				Flags: flags,
			},
			AltAddrs: altAddrs,
		})
	}

	if !hasLoopback {
		out = append(out, buildLoopbackInterface(len(out)+1))
	}
	return out
}

func fallbackLoopbackOnly() []netmon.Interface {
	return []netmon.Interface{buildLoopbackInterface(1)}
}

func buildLoopbackInterface(idx int) netmon.Interface {
	return netmon.Interface{
		Interface: &net.Interface{
			Index: idx,
			MTU:   65536,
			Name:  "lo",
			Flags: net.FlagUp | net.FlagLoopback,
		},
		AltAddrs: []net.Addr{
			parseAddrOrCIDR("127.0.0.1/8"),
			parseAddrOrCIDR("::1/128"),
		},
	}
}

func parseAddrOrCIDR(raw string) *net.IPNet {
	s := strings.TrimSpace(raw)
	if s == "" {
		return nil
	}
	if strings.Contains(s, "/") {
		ip, ipNet, err := net.ParseCIDR(s)
		if err != nil {
			return nil
		}
		return &net.IPNet{IP: ip, Mask: ipNet.Mask}
	}
	ip := net.ParseIP(s)
	if ip == nil {
		return nil
	}
	if v4 := ip.To4(); v4 != nil {
		return &net.IPNet{IP: v4, Mask: net.CIDRMask(32, 32)}
	}
	return &net.IPNet{IP: ip, Mask: net.CIDRMask(128, 128)}
}
