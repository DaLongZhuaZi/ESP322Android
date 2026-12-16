// Package tunnelcore 统一管理 Android 沙箱下的本地 DNS 注入、tsnet Tailnet/Headscale 与反向 SSH 隧道。
package tunnelcore

import (
	"encoding/json"
	"strings"

	"github.com/esp32android/toolkit/tunnel-go/pkg/dnsfix"
	"github.com/esp32android/toolkit/tunnel-go/pkg/netif"
	"github.com/esp32android/toolkit/tunnel-go/pkg/sshrev"
	"github.com/esp32android/toolkit/tunnel-go/pkg/tsbridge"
)

const version = "0.2.0-alpha"

func Version() string {
	return version
}

type StatusSnapshot struct {
	Version         string          `json:"version"`
	StateDir        string          `json:"stateDir"`
	LocalBridgeAddr string          `json:"localBridgeAddr"`
	DNSServers      []string        `json:"dnsServers"`
	InterfaceCount  int             `json:"interfaceCount"`
	Tailnet         tsbridge.Status `json:"tailnet"`
	SSH             sshrev.Status   `json:"ssh"`
}

type Controller struct {
	stateDir        string
	localBridgeAddr string
	tsMgr           *tsbridge.Manager
	sshMgr          *sshrev.Manager
}

func NewController(stateDir string, localBridgeAddr string) *Controller {
	if strings.TrimSpace(localBridgeAddr) == "" {
		localBridgeAddr = "127.0.0.1:48321"
	}
	dnsfix.InstallDefaultResolver()
	netif.Install()
	return &Controller{
		stateDir:        stateDir,
		localBridgeAddr: localBridgeAddr,
		tsMgr:           tsbridge.NewManager(),
		sshMgr:          sshrev.NewManager(),
	}
}

func (c *Controller) SetSystemDNS(dnsServersCSV string) {
	dnsfix.SetServers(dnsServersCSV)
}

// SetNetworkInterfaces 接收来自 Android ConnectivityManager 的网卡快照。
func (c *Controller) SetNetworkInterfaces(rawJSON string) error {
	var specs []netif.InterfaceSpec
	if err := json.Unmarshal([]byte(rawJSON), &specs); err != nil {
		return err
	}
	netif.SetInterfaces(specs)
	return nil
}

func (c *Controller) StartTailnet(configJSON string) error {
	var cfg tsbridge.Config
	if err := json.Unmarshal([]byte(configJSON), &cfg); err != nil {
		return err
	}
	if strings.TrimSpace(cfg.StateDir) == "" {
		cfg.StateDir = c.stateDir
	}
	if strings.TrimSpace(cfg.TargetAddr) == "" {
		cfg.TargetAddr = c.localBridgeAddr
	}
	return c.tsMgr.Start(cfg)
}

func (c *Controller) StopTailnet() error {
	return c.tsMgr.Stop()
}

func (c *Controller) StartReverseSSH(configJSON string) error {
	var cfg sshrev.Config
	if err := json.Unmarshal([]byte(configJSON), &cfg); err != nil {
		return err
	}
	if strings.TrimSpace(cfg.TargetAddr) == "" {
		cfg.TargetAddr = c.localBridgeAddr
	}
	return c.sshMgr.Start(cfg)
}

func (c *Controller) StopReverseSSH() error {
	return c.sshMgr.Stop()
}

func (c *Controller) Status() StatusSnapshot {
	return StatusSnapshot{
		Version:         version,
		StateDir:        c.stateDir,
		LocalBridgeAddr: c.localBridgeAddr,
		DNSServers:      dnsfix.GetServers(),
		InterfaceCount:  netif.Count(),
		Tailnet:         c.tsMgr.Status(),
		SSH:             c.sshMgr.Status(),
	}
}

func (c *Controller) StatusJSON() string {
	raw, _ := json.Marshal(c.Status())
	return string(raw)
}

func (c *Controller) StopAll() error {
	err1 := c.tsMgr.Stop()
	err2 := c.sshMgr.Stop()
	if err1 != nil {
		return err1
	}
	return err2
}
