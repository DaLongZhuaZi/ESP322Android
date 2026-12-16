// Package dnsfix 解决 Android 无根环境下 Go 二进制缺少 /etc/resolv.conf 导致的域名解析失败问题。
package dnsfix

import (
	"context"
	"net"
	"strings"
	"sync"
	"time"

	"tailscale.com/net/dnscache"
)

var (
	mu      sync.RWMutex
	servers = []string{"1.1.1.1:53", "223.5.5.5:53", "8.8.8.8:53"}
)

// SetServers 接收逗号分隔的 DNS IP（可由 Android ConnectivityManager 实时同步）。
func SetServers(csv string) {
	parts := strings.Split(csv, ",")
	cleaned := make([]string, 0, len(parts))
	for _, raw := range parts {
		s := strings.TrimSpace(raw)
		if s == "" {
			continue
		}
		if _, _, err := net.SplitHostPort(s); err != nil {
			s = net.JoinHostPort(s, "53")
		}
		cleaned = append(cleaned, s)
	}
	if len(cleaned) == 0 {
		return
	}
	mu.Lock()
	servers = cleaned
	mu.Unlock()
}

func GetServers() []string {
	mu.RLock()
	defer mu.RUnlock()
	out := make([]string, len(servers))
	copy(out, servers)
	return out
}

// InstallDefaultResolver 将 Go 全局默认解析器替换为 PreferGo 模式并轮询配置的上游 DNS，
// 同时同步覆盖 Tailscale dnscache 的 Forward 解析器，彻底绕过 Android 缺失 /etc/resolv.conf 的限制。
func InstallDefaultResolver() {
	r := &net.Resolver{
		PreferGo: true,
		Dial: func(ctx context.Context, network, _ string) (net.Conn, error) {
			list := GetServers()
			var lastErr error
			dialer := &net.Dialer{Timeout: 3 * time.Second}
			for _, srv := range list {
				conn, err := dialer.DialContext(ctx, network, srv)
				if err == nil {
					return conn, nil
				}
				lastErr = err
			}
			if lastErr != nil {
				return nil, lastErr
			}
			return dialer.DialContext(ctx, network, "1.1.1.1:53")
		},
	}
	net.DefaultResolver = r
	dnscache.Get().Forward = r
}

// StartLocalUDPForwarder 在环回地址开启轻量 UDP DNS 转发器，供子进程（如 cloudflared）使用。
func StartLocalUDPForwarder(listenAddr string) (string, func(), error) {
	if strings.TrimSpace(listenAddr) == "" {
		listenAddr = "127.0.0.1:0"
	}
	pc, err := net.ListenPacket("udp4", listenAddr)
	if err != nil {
		return "", nil, err
	}
	done := make(chan struct{})
	go func() {
		buf := make([]byte, 4096)
		for {
			n, clientAddr, err := pc.ReadFrom(buf)
			if err != nil {
				select {
				case <-done:
					return
				default:
					continue
				}
			}
			pkt := append([]byte(nil), buf[:n]...)
			go forwardDNSPacket(pc, clientAddr, pkt)
		}
	}()
	stop := func() {
		close(done)
		_ = pc.Close()
	}
	return pc.LocalAddr().String(), stop, nil
}

func forwardDNSPacket(pc net.PacketConn, clientAddr net.Addr, pkt []byte) {
	for _, srv := range GetServers() {
		upstream, err := net.DialTimeout("udp4", srv, 2*time.Second)
		if err != nil {
			continue
		}
		_ = upstream.SetDeadline(time.Now().Add(3 * time.Second))
		if _, err := upstream.Write(pkt); err != nil {
			_ = upstream.Close()
			continue
		}
		resp := make([]byte, 4096)
		rn, err := upstream.Read(resp)
		_ = upstream.Close()
		if err == nil && rn > 0 {
			_, _ = pc.WriteTo(resp[:rn], clientAddr)
			return
		}
	}
}
