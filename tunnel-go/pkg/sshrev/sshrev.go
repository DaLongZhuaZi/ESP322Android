// Package sshrev 基于 golang.org/x/crypto/ssh 实现免 Termux 纯用户态反向 SSH 隧道。
package sshrev

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"net"
	"strings"
	"sync"
	"time"

	"golang.org/x/crypto/ssh"
)

type Config struct {
	ServerAddr     string `json:"serverAddr"`
	User           string `json:"user"`
	PrivateKeyPEM  string `json:"privateKeyPem"`
	Password       string `json:"password"`
	HostKeySHA256  string `json:"hostKeySha256"`
	RemoteBindAddr string `json:"remoteBindAddr"`
	TargetAddr     string `json:"targetAddr"`
}

type Status struct {
	Running               bool   `json:"running"`
	Connected             bool   `json:"connected"`
	ServerAddr            string `json:"serverAddr,omitempty"`
	RemoteBindAddr        string `json:"remoteBindAddr,omitempty"`
	RemoteHostFingerprint string `json:"remoteHostFingerprint,omitempty"`
	LastError             string `json:"lastError,omitempty"`
}

type Manager struct {
	mu     sync.RWMutex
	cancel context.CancelFunc
	client *ssh.Client
	status Status
}

func NewManager() *Manager {
	return &Manager{}
}

func (m *Manager) Status() Status {
	m.mu.RLock()
	defer m.mu.RUnlock()
	return m.status
}

func (m *Manager) Start(cfg Config) error {
	if strings.TrimSpace(cfg.ServerAddr) == "" || strings.TrimSpace(cfg.User) == "" {
		return errors.New("反向 SSH 必须指定 serverAddr 与 user")
	}
	if strings.TrimSpace(cfg.RemoteBindAddr) == "" {
		cfg.RemoteBindAddr = "127.0.0.1:48321"
	}
	if strings.TrimSpace(cfg.TargetAddr) == "" {
		cfg.TargetAddr = "127.0.0.1:48321"
	}

	var authMethods []ssh.AuthMethod
	if strings.TrimSpace(cfg.PrivateKeyPEM) != "" {
		signer, err := ssh.ParsePrivateKey([]byte(cfg.PrivateKeyPEM))
		if err != nil {
			return fmt.Errorf("解析 SSH 私钥失败: %w", err)
		}
		authMethods = append(authMethods, ssh.PublicKeys(signer))
	}
	if cfg.Password != "" {
		authMethods = append(authMethods, ssh.Password(cfg.Password))
	}
	if len(authMethods) == 0 {
		return errors.New("请提供 SSH 私钥 (privateKeyPem) 或密码")
	}

	_ = m.Stop()
	ctx, cancel := context.WithCancel(context.Background())

	m.mu.Lock()
	m.cancel = cancel
	m.status = Status{
		Running:        true,
		Connected:      false,
		ServerAddr:     cfg.ServerAddr,
		RemoteBindAddr: cfg.RemoteBindAddr,
	}
	m.mu.Unlock()

	go m.reconnectLoop(ctx, cfg, authMethods)
	return nil
}

func (m *Manager) Stop() error {
	m.mu.Lock()
	cancel := m.cancel
	cli := m.client
	m.cancel = nil
	m.client = nil
	m.status = Status{}
	m.mu.Unlock()

	if cancel != nil {
		cancel()
	}
	if cli != nil {
		return cli.Close()
	}
	return nil
}

func (m *Manager) reconnectLoop(ctx context.Context, cfg Config, authMethods []ssh.AuthMethod) {
	backoff := 2 * time.Second
	for {
		select {
		case <-ctx.Done():
			return
		default:
		}

		err := m.runSingleSession(ctx, cfg, authMethods)
		if ctx.Err() != nil {
			return
		}

		m.mu.Lock()
		m.status.Connected = false
		if err != nil {
			m.status.LastError = err.Error()
		}
		m.mu.Unlock()

		// 主机指纹不匹配属于致命安全错误，停止自动重试
		if err != nil && strings.Contains(err.Error(), "主机密钥指纹不匹配") {
			m.mu.Lock()
			m.status.Running = false
			m.mu.Unlock()
			return
		}

		select {
		case <-ctx.Done():
			return
		case <-time.After(backoff):
			if backoff < 30*time.Second {
				backoff *= 2
			}
		}
	}
}

func (m *Manager) runSingleSession(ctx context.Context, cfg Config, authMethods []ssh.AuthMethod) error {
	expectedPin := strings.TrimSpace(cfg.HostKeySHA256)
	sshCfg := &ssh.ClientConfig{
		User:    cfg.User,
		Auth:    authMethods,
		Timeout: 10 * time.Second,
		HostKeyCallback: func(_ string, _ net.Addr, key ssh.PublicKey) error {
			stdFp := ssh.FingerprintSHA256(key)
			rawSum := sha256.Sum256(key.Marshal())
			hexFp := hex.EncodeToString(rawSum[:])

			m.mu.Lock()
			m.status.RemoteHostFingerprint = stdFp
			m.mu.Unlock()

			if expectedPin == "" {
				return nil
			}
			cleanPin := strings.TrimPrefix(expectedPin, "SHA256:")
			cleanStd := strings.TrimPrefix(stdFp, "SHA256:")
			if cleanPin == cleanStd || strings.EqualFold(expectedPin, hexFp) {
				return nil
			}
			return fmt.Errorf("SSH 主机密钥指纹不匹配: 期望 %s, 实际 %s", expectedPin, stdFp)
		},
	}

	cli, err := ssh.Dial("tcp", cfg.ServerAddr, sshCfg)
	if err != nil {
		return err
	}

	ln, err := cli.Listen("tcp", cfg.RemoteBindAddr)
	if err != nil {
		_ = cli.Close()
		return err
	}

	m.mu.Lock()
	m.client = cli
	m.status.Connected = true
	m.status.LastError = ""
	m.mu.Unlock()

	keepAliveDone := make(chan struct{})
	go func() {
		ticker := time.NewTicker(20 * time.Second)
		defer ticker.Stop()
		for {
			select {
			case <-ctx.Done():
				_ = ln.Close()
				_ = cli.Close()
				return
			case <-keepAliveDone:
				return
			case <-ticker.C:
				_, _, err := cli.SendRequest("keepalive@openssh.com", true, nil)
				if err != nil {
					_ = ln.Close()
					_ = cli.Close()
					return
				}
			}
		}
	}()

	defer func() {
		close(keepAliveDone)
		_ = ln.Close()
		_ = cli.Close()
		m.mu.Lock()
		if m.client == cli {
			m.client = nil
			m.status.Connected = false
		}
		m.mu.Unlock()
	}()

	for {
		remoteConn, err := ln.Accept()
		if err != nil {
			return err
		}
		go proxyBidirectional(remoteConn, cfg.TargetAddr)
	}
}

func proxyBidirectional(inbound net.Conn, targetAddr string) {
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
