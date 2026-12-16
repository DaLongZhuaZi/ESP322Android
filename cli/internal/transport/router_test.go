package transport

import (
	"context"
	"errors"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/client"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/config"
)

func testConfigWithProfile(p config.NodeProfile) *config.Config {
	return &config.Config{
		DefaultNode: "phone",
		Nodes: map[string]config.NodeProfile{
			"phone": p,
		},
	}
}

func TestAutoFailoverSkipsStaleLanAndPicksTailnet(t *testing.T) {
	prof := config.NodeProfile{
		NodeID:     "node-1",
		Name:       "2405CPX3DC",
		Token:      "tok-1",
		CertSHA256: "abc",
		Endpoints: map[string]string{
			"lan":         "https://192.168.1.99:48322",
			"tailnet":     "https://espbridge-android.tail.ts.net",
			"cloudflared": "https://quick.trycloudflare.com",
		},
	}
	cfg := testConfigWithProfile(prof)

	var savedCount atomic.Int32
	deps := ResolverDeps{
		DiscoverADB: func() ([]ADBDevice, error) { return nil, nil },
		DiscoverLAN: func(time.Duration) ([]MDNSService, error) { return nil, nil },
		ProbeHealth: func(ctx context.Context, baseURL, token, cert, ch string) (*client.HealthResponse, error) {
			if ch == "tailnet" {
				return &client.HealthResponse{Status: "ok", APIVersion: "v1", NodeID: "node-1", NodeName: "2405CPX3DC"}, nil
			}
			if ch == "cloudflared" {
				time.Sleep(150 * time.Millisecond)
				return &client.HealthResponse{Status: "ok", APIVersion: "v1", NodeID: "node-1"}, nil
			}
			return nil, errors.New("timeout")
		},
		FetchNodeInfo: func(ctx context.Context, cli *client.Client) (*client.NodeInfo, error) {
			if cli.Channel != "tailnet" {
				t.Fatalf("期望 Client 附带通道 tailnet, 实际 %s", cli.Channel)
			}
			return &client.NodeInfo{
				NodeID:   "node-1",
				NodeName: "2405CPX3DC",
				ActiveEndpoints: map[string]string{
					"tailnet": "https://espbridge-android.tail.ts.net",
				},
			}, nil
		},
		SaveConfig: func(*config.Config) error {
			savedCount.Add(1)
			return nil
		},
	}

	cli, updated, ep, err := ConnectAndSyncWithDeps(context.Background(), cfg, "phone", ConnectOptions{
		Via:          "auto",
		ProbeTimeout: 300 * time.Millisecond,
	}, deps)
	if err != nil {
		t.Fatalf("ConnectAndSyncWithDeps 失败: %v", err)
	}
	if ep.Channel != "tailnet" {
		t.Fatalf("期望切换到 tailnet, 实际 %s", ep.Channel)
	}
	if cli.Channel != "tailnet" {
		t.Fatalf("期望 cli.Channel=tailnet, 实际 %s", cli.Channel)
	}
	if updated.LastChannel != "tailnet" {
		t.Fatalf("期望更新 LastChannel=tailnet, 实际 %s", updated.LastChannel)
	}
	if savedCount.Load() == 0 {
		t.Fatalf("期望触发配置持久化")
	}
}

func TestAutoSkipsMismatchedNodeIdAndUsesMdnsFreshLan(t *testing.T) {
	prof := config.NodeProfile{
		NodeID:     "node-target",
		Name:       "MyPhone",
		Token:      "tok",
		CertSHA256: "deadbeef",
		Endpoints: map[string]string{
			"lan": "https://192.168.5.10:48322", // 旧 IP 不可达
		},
	}
	cfg := testConfigWithProfile(prof)

	var removedMu sync.Mutex
	var removedForwards []string

	deps := ResolverDeps{
		DiscoverADB: func() ([]ADBDevice, error) {
			return []ADBDevice{{Serial: "other-adb-serial", State: "device"}}, nil
		},
		SetupADBForward: func(serial string, port int) (string, error) {
			return "http://127.0.0.1:59999", nil
		},
		RemoveADBForward: func(serial, baseURL string) {
			removedMu.Lock()
			defer removedMu.Unlock()
			removedForwards = append(removedForwards, serial+"->"+baseURL)
		},
		DiscoverLAN: func(time.Duration) ([]MDNSService, error) {
			return []MDNSService{
				{
					Instance:   "wrong-phone",
					Endpoint:   "https://192.168.5.88:48322",
					Attributes: map[string]string{"nodeId": "node-other"},
				},
				{
					Instance:   "right-phone",
					Endpoint:   "https://192.168.5.110:48322",
					Attributes: map[string]string{"nodeId": "node-target"},
				},
			}, nil
		},
		ProbeHealth: func(ctx context.Context, baseURL, token, cert, ch string) (*client.HealthResponse, error) {
			switch baseURL {
			case "http://127.0.0.1:59999":
				// 模拟 ADB 连着另一台手机
				return &client.HealthResponse{Status: "ok", APIVersion: "v1", NodeID: "node-other"}, nil
			case "https://192.168.5.110:48322":
				return &client.HealthResponse{Status: "ok", APIVersion: "v1", NodeID: "node-target"}, nil
			default:
				return nil, errors.New("unreachable")
			}
		},
		FetchNodeInfo: func(ctx context.Context, cli *client.Client) (*client.NodeInfo, error) {
			return &client.NodeInfo{
				NodeID:   "node-target",
				NodeName: "MyPhone",
				ActiveEndpoints: map[string]string{
					"lan":     "https://192.168.5.110:48322",
					"tailnet": "https://myphone.tail.ts.net",
				},
			}, nil
		},
		SaveConfig: func(*config.Config) error { return nil },
	}

	_, updated, ep, err := ConnectAndSyncWithDeps(context.Background(), cfg, "phone", ConnectOptions{
		Via:          "auto",
		ProbeTimeout: 400 * time.Millisecond,
	}, deps)
	if err != nil {
		t.Fatalf("预期 mDNS 刷新 LAN 成功, 但失败: %v", err)
	}
	if ep.Channel != "lan" || ep.BaseURL != "https://192.168.5.110:48322" {
		t.Fatalf("期望命中 mDNS 刷新后的 LAN 端点, 实际 %+v", ep)
	}
	if updated.Endpoints["lan"] != "https://192.168.5.110:48322" {
		t.Fatalf("期望回写更新 LAN 端点, 实际 %v", updated.Endpoints)
	}
	if updated.Endpoints["tailnet"] != "https://myphone.tail.ts.net" {
		t.Fatalf("期望从 /v1/node 静默合并 tailnet 端点, 实际 %v", updated.Endpoints)
	}

	removedMu.Lock()
	defer removedMu.Unlock()
	if len(removedForwards) != 1 || removedForwards[0] != "other-adb-serial->http://127.0.0.1:59999" {
		t.Fatalf("期望清理不匹配设备的 ADB forward 端口, 实际 %v", removedForwards)
	}
}

func TestAutoRemoteRacePicksCloudflaredWhenTailnetDead(t *testing.T) {
	prof := config.NodeProfile{
		NodeID: "node-1",
		Name:   "Phone",
		Endpoints: map[string]string{
			"tailnet":     "https://dead.tail.ts.net",
			"cloudflared": "https://alive.trycloudflare.com",
		},
	}
	cfg := testConfigWithProfile(prof)

	deps := ResolverDeps{
		DiscoverADB: func() ([]ADBDevice, error) { return nil, nil },
		DiscoverLAN: func(time.Duration) ([]MDNSService, error) { return nil, nil },
		ProbeHealth: func(ctx context.Context, baseURL, token, cert, ch string) (*client.HealthResponse, error) {
			if ch == "cloudflared" {
				return &client.HealthResponse{Status: "ok", APIVersion: "v1", NodeID: "node-1"}, nil
			}
			<-ctx.Done()
			return nil, ctx.Err()
		},
		FetchNodeInfo: func(context.Context, *client.Client) (*client.NodeInfo, error) {
			return &client.NodeInfo{
				NodeID:          "node-1",
				ActiveEndpoints: map[string]string{"cloudflared": "https://alive.trycloudflare.com"},
			}, nil
		},
		SaveConfig: func(*config.Config) error { return nil },
	}

	start := time.Now()
	_, _, ep, err := ConnectAndSyncWithDeps(context.Background(), cfg, "phone", ConnectOptions{
		Via:          "auto",
		ProbeTimeout: 400 * time.Millisecond,
	}, deps)
	elapsed := time.Since(start)
	if err != nil {
		t.Fatalf("预期切换 cloudflared 成功, 失败: %v", err)
	}
	if ep.Channel != "cloudflared" {
		t.Fatalf("期望 cloudflared, 实际 %s", ep.Channel)
	}
	if elapsed > 1200*time.Millisecond {
		t.Fatalf("竞速回退耗时过长: %v", elapsed)
	}
}

func TestExplicitViaDoesNotFallback(t *testing.T) {
	prof := config.NodeProfile{
		NodeID: "node-1",
		Name:   "Phone",
		Endpoints: map[string]string{
			"tailnet": "https://alive.tail.ts.net",
		},
	}
	cfg := testConfigWithProfile(prof)
	deps := ResolverDeps{
		DiscoverADB: func() ([]ADBDevice, error) { return nil, nil },
		DiscoverLAN: func(time.Duration) ([]MDNSService, error) { return nil, nil },
	}
	if _, _, _, err := ConnectAndSyncWithDeps(context.Background(), cfg, "phone", ConnectOptions{
		Via:          "adb",
		ProbeTimeout: 200 * time.Millisecond,
	}, deps); err == nil {
		t.Fatalf("显式 --via adb 不可用时绝不能静默降级")
	}
}

func TestLocalLayerPrefersADBOverLanGraceWindow(t *testing.T) {
	prof := config.NodeProfile{
		NodeID:    "node-1",
		Name:      "Phone",
		ADBSerial: "serial-1",
		Endpoints: map[string]string{
			"lan": "https://192.168.5.110:48322",
		},
	}
	cfg := testConfigWithProfile(prof)
	deps := ResolverDeps{
		DiscoverADB: func() ([]ADBDevice, error) {
			return []ADBDevice{{Serial: "serial-1", State: "device"}}, nil
		},
		SetupADBForward: func(serial string, port int) (string, error) {
			time.Sleep(40 * time.Millisecond) // 比 LAN 稍慢但落在 120ms 优先宽限窗内
			return "http://127.0.0.1:50001", nil
		},
		DiscoverLAN: func(time.Duration) ([]MDNSService, error) { return nil, nil },
		ProbeHealth: func(ctx context.Context, baseURL, token, cert, ch string) (*client.HealthResponse, error) {
			return &client.HealthResponse{Status: "ok", APIVersion: "v1", NodeID: "node-1"}, nil
		},
		FetchNodeInfo: func(context.Context, *client.Client) (*client.NodeInfo, error) {
			return &client.NodeInfo{NodeID: "node-1", ActiveEndpoints: map[string]string{"lan": "https://192.168.5.110:48322"}}, nil
		},
		SaveConfig: func(*config.Config) error { return nil },
	}

	_, updated, ep, err := ConnectAndSyncWithDeps(context.Background(), cfg, "phone", ConnectOptions{
		Via:          "auto",
		ProbeTimeout: 400 * time.Millisecond,
	}, deps)
	if err != nil {
		t.Fatalf("ConnectAndSyncWithDeps 失败: %v", err)
	}
	if ep.Channel != "adb" || updated.ADBSerial != "serial-1" {
		t.Fatalf("期望优先选中 ADB, 实际 ep=%+v serial=%s", ep, updated.ADBSerial)
	}
}

func TestSyncMergesNewRemoteAndRemovesStoppedCloudflared(t *testing.T) {
	prof := config.NodeProfile{
		NodeID:     "node-1",
		Name:       "OldName",
		CertSHA256: "deadbeef",
		Endpoints: map[string]string{
			"lan":         "https://192.168.5.110:48322",
			"cloudflared": "https://stale-quick.trycloudflare.com",
		},
	}
	cfg := testConfigWithProfile(prof)

	deps := ResolverDeps{
		ProbeHealth: func(context.Context, string, string, string, string) (*client.HealthResponse, error) {
			return &client.HealthResponse{Status: "ok", APIVersion: "v1", NodeID: "node-1"}, nil
		},
		FetchNodeInfo: func(context.Context, *client.Client) (*client.NodeInfo, error) {
			return &client.NodeInfo{
				NodeID:   "node-1",
				NodeName: "RenamedPhone",
				ActiveEndpoints: map[string]string{
					"adb":     "http://127.0.0.1:48321",
					"lan":     "https://192.168.5.110:48322",
					"tailnet": "https://renamed.tail.ts.net:48321",
				},
			}, nil
		},
		SaveConfig: func(*config.Config) error { return nil },
	}

	_, updated, _, err := ConnectAndSyncWithDeps(context.Background(), cfg, "phone", ConnectOptions{
		Via:       "lan",
		ForceSync: true,
	}, deps)
	if err != nil {
		t.Fatalf("ForceSync 失败: %v", err)
	}
	if updated.Name != "RenamedPhone" {
		t.Fatalf("期望同步更新节点名, 实际 %s", updated.Name)
	}
	if updated.Endpoints["tailnet"] != "https://renamed.tail.ts.net:48321" {
		t.Fatalf("期望同步新增 tailnet 端点, 实际 %v", updated.Endpoints)
	}
	if _, stillHasOldCf := updated.Endpoints["cloudflared"]; stillHasOldCf {
		t.Fatalf("期望清理已停止的旧 cloudflared Quick 端点, 实际 %v", updated.Endpoints)
	}
	if updated.LastSyncedAt == 0 {
		t.Fatalf("期望更新 LastSyncedAt")
	}
}

func TestViaLocalChannelAndAutoPreferLocal(t *testing.T) {
	prof := config.NodeProfile{
		NodeID: "node-local-1",
		Name:   "2405CPX3DC",
		Token:  "esp_tok_local",
		Endpoints: map[string]string{
			"local":   "http://127.0.0.1:48321",
			"tailnet": "https://espbridge-android.tail.ts.net",
		},
	}
	cfg := testConfigWithProfile(prof)

	deps := ResolverDeps{
		ProbeHealth: func(ctx context.Context, baseURL, token, cert, ch string) (*client.HealthResponse, error) {
			if ch == "local" && baseURL == "http://127.0.0.1:48321" {
				return &client.HealthResponse{Status: "ok", APIVersion: "v1", NodeID: "node-local-1"}, nil
			}
			return nil, errors.New("unexpected channel: " + ch)
		},
		FetchNodeInfo: func(ctx context.Context, cli *client.Client) (*client.NodeInfo, error) {
			return &client.NodeInfo{
				NodeID:   "node-local-1",
				NodeName: "2405CPX3DC",
				ActiveEndpoints: map[string]string{
					"tailnet": "https://espbridge-android.tail.ts.net",
				},
			}, nil
		},
		SaveConfig: func(*config.Config) error { return nil },
	}

	cli, updated, ep, err := ConnectAndSyncWithDeps(context.Background(), cfg, "phone", ConnectOptions{
		Via:          "auto",
		ProbeTimeout: 300 * time.Millisecond,
	}, deps)
	if err != nil {
		t.Fatalf("auto 优选 local 失败: %v", err)
	}
	if ep.Channel != "local" || cli.Channel != "local" || updated.Endpoints["local"] != "http://127.0.0.1:48321" {
		t.Fatalf("期望命中 local 通道并保留端点, ep=%+v endpoints=%v", ep, updated.Endpoints)
	}

	// 验证显式 --via local 与环境变量 ESPBRIDGE_TOKEN 免配置连接
	t.Setenv("ESPBRIDGE_TOKEN", "esp_tok_env_demo")
	t.Setenv("ESPBRIDGE_URL", "http://127.0.0.1:48321")
	emptyCfg := &config.Config{Nodes: map[string]config.NodeProfile{}}
	envCli, _, envEp, err := ConnectAndSyncWithDeps(context.Background(), emptyCfg, "", ConnectOptions{
		Via:          "local",
		ProbeTimeout: 300 * time.Millisecond,
	}, deps)
	if err != nil {
		t.Fatalf("ESPBRIDGE_TOKEN 直连失败: %v", err)
	}
	if envCli.Token != "esp_tok_env_demo" || envEp.Channel != "local" {
		t.Fatalf("环境变量直连结果异常: token=%s ep=%+v", envCli.Token, envEp)
	}
}
