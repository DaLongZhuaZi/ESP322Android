package config

import (
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"strings"

	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/i18n"
)

// NodeProfile 保存已配对的 Android 转接节点凭据与多通道端点。
type NodeProfile struct {
	NodeID       string            `json:"nodeId"`
	Name         string            `json:"name"`
	Token        string            `json:"token"`
	Scope        string            `json:"scope"`
	CertSHA256   string            `json:"certSha256,omitempty"`
	ADBSerial    string            `json:"adbSerial,omitempty"`
	LastChannel  string            `json:"lastChannel,omitempty"`
	LastSyncedAt int64             `json:"lastSyncedAt,omitempty"`
	Endpoints    map[string]string `json:"endpoints"`
}

type Config struct {
	DefaultNode string                 `json:"defaultNode,omitempty"`
	Language    string                 `json:"language,omitempty"`
	Nodes       map[string]NodeProfile `json:"nodes"`
}

func ConfigPath() (string, error) {
	if override := strings.TrimSpace(os.Getenv("ESPBRIDGE_CONFIG")); override != "" {
		return override, nil
	}
	home, err := os.UserHomeDir()
	if err != nil {
		return "", err
	}
	return filepath.Join(home, ".espbridge", "config.json"), nil
}

func Load() (*Config, error) {
	path, err := ConfigPath()
	if err != nil {
		return nil, err
	}
	data, err := os.ReadFile(path)
	if err != nil {
		if errors.Is(err, os.ErrNotExist) {
			return &Config{Nodes: make(map[string]NodeProfile)}, nil
		}
		return nil, err
	}
	var cfg Config
	if err := json.Unmarshal(data, &cfg); err != nil {
		return nil, err
	}
	if cfg.Nodes == nil {
		cfg.Nodes = make(map[string]NodeProfile)
	}
	return &cfg, nil
}

func Save(cfg *Config) error {
	path, err := ConfigPath()
	if err != nil {
		return err
	}
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		return err
	}
	raw, err := json.MarshalIndent(cfg, "", "  ")
	if err != nil {
		return err
	}
	return os.WriteFile(path, raw, 0o600)
}

func (c *Config) ResolveNode(explicit string) (NodeProfile, error) {
	key := strings.TrimSpace(explicit)
	if key == "" {
		key = c.DefaultNode
	}
	if key == "" && len(c.Nodes) == 1 {
		for _, v := range c.Nodes {
			return v, nil
		}
	}
	if key != "" {
		if prof, ok := c.Nodes[key]; ok {
			return prof, nil
		}
		for _, v := range c.Nodes {
			if strings.EqualFold(v.NodeID, key) || strings.EqualFold(v.Name, key) {
				return v, nil
			}
		}
	}
	return NodeProfile{}, errors.New(i18n.T("cli.err.no_paired_node"))
}
