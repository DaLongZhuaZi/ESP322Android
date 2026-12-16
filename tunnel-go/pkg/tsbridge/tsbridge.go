// Package tsbridge 基于 tailscale.com/tsnet 内嵌纯用户态 Tailnet / Headscale 节点。
// 无需安装独立 Tailscale App，也不占用 Android 系统 VPN 槽位。
package tsbridge

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"tailscale.com/tsnet"
)

type Config struct {
	StateDir   string `json:"stateDir"`
	Hostname   string `json:"hostname"`
	ControlURL string `json:"controlUrl"`
	AuthKey    string `json:"authKey"`
	ListenPort int    `json:"listenPort"`
	TargetAddr string `json:"targetAddr"`
	Ephemeral  bool   `json:"ephemeral"`
}

type Status struct {
	Running      bool     `json:"running"`
	BackendState string   `json:"backendState"`
	AuthURL      string   `json:"authUrl,omitempty"`
	DNSName      string   `json:"dnsName,omitempty"`
	TailscaleIPs []string `json:"tailscaleIps,omitempty"`
	Endpoint     string   `json:"endpoint,omitempty"`
	ControlURL   string   `json:"controlUrl,omitempty"`
	LastError    string   `json:"lastError,omitempty"`
}

type Manager struct {
	mu       sync.RWMutex
	server   *tsnet.Server
	listener net.Listener
	cancel   context.CancelFunc
	status   Status
	cfg      Config
}

func NewManager() *Manager {
	return &Manager{
		status: Status{BackendState: "Stopped"},
	}
}

func (m *Manager) Status() Status {
	m.mu.RLock()
	defer m.mu.RUnlock()
	st := m.status
	if len(m.status.TailscaleIPs) > 0 {
		st.TailscaleIPs = append([]string(nil), m.status.TailscaleIPs...)
	}
	return st
}

func (m *Manager) Start(cfg Config) error {
	if strings.TrimSpace(cfg.Hostname) == "" {
		return errors.New("tailnet hostname 不能为空")
	}
	if strings.TrimSpace(cfg.StateDir) == "" {
		return errors.New("stateDir 不能为空")
	}
	if cfg.ListenPort <= 0 {
		cfg.ListenPort = 48321
	}
	if strings.TrimSpace(cfg.TargetAddr) == "" {
		cfg.TargetAddr = "127.0.0.1:48321"
	}
	if strings.TrimSpace(cfg.ControlURL) == "" {
		cfg.ControlURL = "https://controlplane.tailscale.com"
	}

	_ = m.Stop()

	statePath := filepath.Join(cfg.StateDir, "tsnet")
	if err := os.MkdirAll(statePath, 0o700); err != nil {
		return err
	}

	srv := &tsnet.Server{
		Dir:        statePath,
		Hostname:   cfg.Hostname,
		ControlURL: cfg.ControlURL,
		AuthKey:    cfg.AuthKey,
		Ephemeral:  cfg.Ephemeral,
	}

	ctx, cancel := context.WithCancel(context.Background())

	m.mu.Lock()
	m.server = srv
	m.cancel = cancel
	m.cfg = cfg
	m.status = Status{
		Running:      true,
		BackendState: "Starting",
		ControlURL:   cfg.ControlURL,
	}
	m.mu.Unlock()

	go m.serveLoop(ctx, srv, cfg)
	go m.pollStatusLoop(ctx, srv, cfg)
	return nil
}

func (m *Manager) Stop() error {
	m.mu.Lock()
	cancel := m.cancel
	ln := m.listener
	srv := m.server
	m.cancel = nil
	m.listener = nil
	m.server = nil
	m.status = Status{BackendState: "Stopped"}
	m.mu.Unlock()

	if cancel != nil {
		cancel()
	}
	if ln != nil {
		_ = ln.Close()
	}
	if srv != nil {
		return srv.Close()
	}
	return nil
}

func (m *Manager) serveLoop(ctx context.Context, srv *tsnet.Server, cfg Config) {
	ln, err := srv.Listen("tcp", fmt.Sprintf(":%d", cfg.ListenPort))
	if err != nil {
		m.mu.Lock()
		m.status.LastError = fmt.Sprintf("tsnet 监听失败: %v", err)
		m.status.BackendState = "Error"
		m.status.Running = false
		m.mu.Unlock()
		return
	}

	m.mu.Lock()
	if m.server == srv {
		m.listener = ln
	} else {
		_ = ln.Close()
		m.mu.Unlock()
		return
	}
	m.mu.Unlock()

	for {
		conn, err := ln.Accept()
		if err != nil {
			select {
			case <-ctx.Done():
				return
			default:
				m.mu.Lock()
				m.status.LastError = err.Error()
				m.mu.Unlock()
				return
			}
		}
		go proxyTCP(conn, cfg.TargetAddr)
	}
}

func (m *Manager) pollStatusLoop(ctx context.Context, srv *tsnet.Server, cfg Config) {
	ticker := time.NewTicker(1500 * time.Millisecond)
	defer ticker.Stop()

	for {
		m.refreshOnce(ctx, srv, cfg)
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
		}
	}
}

func (m *Manager) refreshOnce(ctx context.Context, srv *tsnet.Server, cfg Config) {
	lc, err := srv.LocalClient()
	if err != nil {
		return
	}
	stCtx, cancel := context.WithTimeout(ctx, 2*time.Second)
	defer cancel()
	st, err := lc.StatusWithoutPeers(stCtx)
	if err != nil {
		return
	}

	var ips []string
	for _, ip := range st.TailscaleIPs {
		ips = append(ips, ip.String())
	}
	dnsName := ""
	if st.Self != nil {
		dnsName = strings.TrimSuffix(st.Self.DNSName, ".")
	}
	endpoint := ""
	if dnsName != "" {
		endpoint = fmt.Sprintf("http://%s:%d", dnsName, cfg.ListenPort)
	} else if len(ips) > 0 {
		endpoint = fmt.Sprintf("http://%s:%d", ips[0], cfg.ListenPort)
	}

	m.mu.Lock()
	defer m.mu.Unlock()
	if m.server != srv {
		return
	}
	m.status.BackendState = st.BackendState
	m.status.AuthURL = st.AuthURL
	m.status.DNSName = dnsName
	m.status.TailscaleIPs = ips
	m.status.Endpoint = endpoint
	m.status.Running = true
	if st.BackendState == "Running" || st.BackendState == "NeedsLogin" {
		m.status.LastError = ""
	}
}

func proxyTCP(inbound net.Conn, targetAddr string) {
	defer inbound.Close()
	outbound, err := net.DialTimeout("tcp", targetAddr, 5*time.Second)
	if err != nil {
		return
	}
	defer outbound.Close()

	done := make(chan struct{}, 2)
	go func() {
		_, _ = io.Copy(outbound, inbound)
		done <- struct{}{}
	}()
	go func() {
		_, _ = io.Copy(inbound, outbound)
		done <- struct{}{}
	}()
	<-done
}
