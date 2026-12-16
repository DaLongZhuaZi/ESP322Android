package transport

import (
	"context"
	"errors"
	"fmt"
	"os"
	"strings"
	"sync"
	"time"

	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/client"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/config"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/exitcode"
)

const (
	defaultLocalProbeTimeout  = 1200 * time.Millisecond
	defaultRemoteProbeTimeout = 2500 * time.Millisecond
	defaultSyncInterval       = 60 * time.Second
	defaultSyncTimeout        = 1500 * time.Millisecond
)

type ResolvedEndpoint struct {
	Channel   string
	BaseURL   string
	ADBSerial string
}

type ConnectOptions struct {
	Via            string
	RequestTimeout time.Duration
	ProbeTimeout   time.Duration
	ForceSync      bool
	SkipSync       bool
}

type ResolverDeps struct {
	DiscoverADB      func() ([]ADBDevice, error)
	SetupADBForward  func(serial string, remotePort int) (string, error)
	RemoveADBForward func(serial string, baseURL string)
	DiscoverLAN      func(timeout time.Duration) ([]MDNSService, error)
	ProbeHealth      func(ctx context.Context, baseURL string, token string, certSHA256 string, channel string) (*client.HealthResponse, error)
	FetchNodeInfo    func(ctx context.Context, cli *client.Client) (*client.NodeInfo, error)
	SaveConfig       func(*config.Config) error
	Now              func() time.Time
}

func defaultDeps() ResolverDeps {
	return ResolverDeps{
		DiscoverADB:      DiscoverADB,
		SetupADBForward:  SetupADBForward,
		RemoveADBForward: RemoveADBForward,
		DiscoverLAN:      DiscoverLAN,
		ProbeHealth: func(ctx context.Context, baseURL string, token string, certSHA256 string, channel string) (*client.HealthResponse, error) {
			pin := ""
			if channel == "lan" {
				pin = certSHA256
			}
			probeCli := client.New(baseURL, token, pin, 1200*time.Millisecond).WithChannel(channel)
			return probeCli.Health(ctx)
		},
		FetchNodeInfo: func(ctx context.Context, cli *client.Client) (*client.NodeInfo, error) {
			return cli.NodeInfo(ctx)
		},
		SaveConfig: config.Save,
		Now:        time.Now,
	}
}

func (d *ResolverDeps) normalize() {
	def := defaultDeps()
	if d.DiscoverADB == nil {
		d.DiscoverADB = def.DiscoverADB
	}
	if d.SetupADBForward == nil {
		d.SetupADBForward = def.SetupADBForward
	}
	if d.RemoveADBForward == nil {
		d.RemoveADBForward = def.RemoveADBForward
	}
	if d.DiscoverLAN == nil {
		d.DiscoverLAN = def.DiscoverLAN
	}
	if d.ProbeHealth == nil {
		d.ProbeHealth = def.ProbeHealth
	}
	if d.FetchNodeInfo == nil {
		d.FetchNodeInfo = def.FetchNodeInfo
	}
	if d.SaveConfig == nil {
		d.SaveConfig = def.SaveConfig
	}
	if d.Now == nil {
		d.Now = def.Now
	}
}

// ResolveEndpoint 按本地优先（adb/lan/mDNS 并发健康探测）-> 远程竞速（tailnet/cloudflared/ssh）自动选路，
// 或者严格按 --via 指定通道连接。
func ResolveEndpoint(profile config.NodeProfile, via string) (ResolvedEndpoint, error) {
	return resolveEndpointWithDeps(context.Background(), profile, via, defaultLocalProbeTimeout, defaultDeps())
}

// ConnectAndSync 建立到目标节点的连接：在 --via auto 下完成分层自动 Failover 与 mDNS 校正，
// 并按需静默调用 /v1/node 同步最新端点、lastChannel 与 adbSerial 写入本地配置。
func ConnectAndSync(
	ctx context.Context,
	cfg *config.Config,
	nodeKey string,
	opts ConnectOptions,
) (*client.Client, config.NodeProfile, ResolvedEndpoint, error) {
	return ConnectAndSyncWithDeps(ctx, cfg, nodeKey, opts, defaultDeps())
}

func ConnectAndSyncWithDeps(
	ctx context.Context,
	cfg *config.Config,
	nodeKey string,
	opts ConnectOptions,
	deps ResolverDeps,
) (*client.Client, config.NodeProfile, ResolvedEndpoint, error) {
	deps.normalize()
	if cfg == nil {
		loaded, err := config.Load()
		if err != nil {
			return nil, config.NodeProfile{}, ResolvedEndpoint{}, err
		}
		cfg = loaded
	}

	prof, resolvedKey, err := resolveNodeWithKey(cfg, nodeKey)
	if err != nil {
		if envTok := strings.TrimSpace(os.Getenv("ESPBRIDGE_TOKEN")); envTok != "" && strings.TrimSpace(nodeKey) == "" {
			localURL := strings.TrimSpace(os.Getenv("ESPBRIDGE_URL"))
			if localURL == "" {
				localURL = "http://127.0.0.1:48321"
			}
			prof = config.NodeProfile{
				Name:      "local-env",
				Token:     envTok,
				Endpoints: map[string]string{"local": localURL},
			}
			resolvedKey = ""
		} else {
			return nil, config.NodeProfile{}, ResolvedEndpoint{}, exitcode.New(exitcode.NodeUnreachable, err.Error(), "")
		}
	}

	probeTimeout := opts.ProbeTimeout
	if probeTimeout <= 0 {
		probeTimeout = defaultLocalProbeTimeout
	}
	ep, err := resolveEndpointWithDeps(ctx, prof, opts.Via, probeTimeout, deps)
	if err != nil {
		return nil, config.NodeProfile{}, ResolvedEndpoint{}, exitcode.New(exitcode.NodeUnreachable, err.Error(), "")
	}

	reqTimeout := opts.RequestTimeout
	if reqTimeout <= 0 {
		reqTimeout = 30 * time.Second
	}
	pin := ""
	if ep.Channel == "lan" {
		pin = prof.CertSHA256
	}
	cli := client.New(ep.BaseURL, prof.Token, pin, reqTimeout).WithChannel(ep.Channel)

	nowMs := deps.Now().UnixMilli()
	dirty := false

	if ep.Channel == "adb" && ep.ADBSerial != "" && ep.ADBSerial != prof.ADBSerial {
		prof.ADBSerial = ep.ADBSerial
		dirty = true
	}
	if ep.Channel == "lan" && ep.BaseURL != "" && ep.BaseURL != strings.TrimSpace(prof.Endpoints["lan"]) {
		if prof.Endpoints == nil {
			prof.Endpoints = map[string]string{}
		}
		prof.Endpoints["lan"] = ep.BaseURL
		dirty = true
	}

	channelSwitched := ep.Channel != "" && ep.Channel != prof.LastChannel
	stale := prof.LastSyncedAt <= 0 || (nowMs-prof.LastSyncedAt) >= defaultSyncInterval.Milliseconds()
	shouldSync := !opts.SkipSync && (opts.ForceSync || channelSwitched || dirty || stale)

	if shouldSync {
		syncTimeout := defaultSyncTimeout
		if opts.ForceSync && reqTimeout > syncTimeout {
			syncTimeout = reqTimeout
		}
		syncCtx, cancel := context.WithTimeout(ctx, syncTimeout)
		info, syncErr := deps.FetchNodeInfo(syncCtx, cli)
		cancel()
		if syncErr != nil {
			if opts.ForceSync {
				return nil, prof, ep, syncErr
			}
		} else if info != nil {
			if mergeNodeInfo(&prof, info, ep, nowMs) {
				dirty = true
			}
		}
	}

	if ep.Channel != "" && ep.Channel != prof.LastChannel {
		prof.LastChannel = ep.Channel
		dirty = true
	}

	if dirty && resolvedKey != "" {
		if cfg.Nodes == nil {
			cfg.Nodes = map[string]config.NodeProfile{}
		}
		cfg.Nodes[resolvedKey] = prof
		if saveErr := deps.SaveConfig(cfg); saveErr != nil && opts.ForceSync {
			return nil, prof, ep, saveErr
		}
	}

	return cli, prof, ep, nil
}

func resolveNodeWithKey(cfg *config.Config, keyOrName string) (config.NodeProfile, string, error) {
	prof, err := cfg.ResolveNode(keyOrName)
	if err != nil {
		return config.NodeProfile{}, "", err
	}
	target := strings.TrimSpace(keyOrName)
	if target == "" {
		target = cfg.DefaultNode
	}
	if _, ok := cfg.Nodes[target]; ok {
		return prof, target, nil
	}
	for k, n := range cfg.Nodes {
		if n.NodeID == prof.NodeID || strings.EqualFold(n.Name, prof.Name) {
			return prof, k, nil
		}
	}
	return prof, "", nil
}

func mergeNodeInfo(prof *config.NodeProfile, info *client.NodeInfo, currentEp ResolvedEndpoint, nowMs int64) bool {
	changed := false
	if strings.TrimSpace(info.NodeName) != "" && info.NodeName != prof.Name {
		prof.Name = info.NodeName
		changed = true
	}
	if prof.Endpoints == nil {
		prof.Endpoints = map[string]string{}
	}

	for _, ch := range []string{"lan", "tailnet", "cloudflared", "ssh"} {
		remoteVal := strings.TrimSpace(info.ActiveEndpoints[ch])
		if remoteVal != "" {
			if prof.Endpoints[ch] != remoteVal {
				prof.Endpoints[ch] = remoteVal
				changed = true
			}
		} else if ch == currentEp.Channel && currentEp.BaseURL != "" {
			if prof.Endpoints[ch] != currentEp.BaseURL {
				prof.Endpoints[ch] = currentEp.BaseURL
				changed = true
			}
		} else if _, exists := prof.Endpoints[ch]; exists {
			delete(prof.Endpoints, ch)
			changed = true
		}
	}

	if adbEP := strings.TrimSpace(info.ActiveEndpoints["adb"]); adbEP != "" && prof.Endpoints["adb"] != adbEP {
		prof.Endpoints["adb"] = adbEP
		changed = true
	}

	if prof.LastSyncedAt != nowMs {
		prof.LastSyncedAt = nowMs
		changed = true
	}
	return changed
}

func resolveEndpointWithDeps(
	ctx context.Context,
	profile config.NodeProfile,
	via string,
	localTimeout time.Duration,
	deps ResolverDeps,
) (ResolvedEndpoint, error) {
	deps.normalize()
	if localTimeout <= 0 {
		localTimeout = defaultLocalProbeTimeout
	}
	mode := strings.ToLower(strings.TrimSpace(via))
	if mode != "" && mode != "auto" {
		return resolveExplicitChannel(ctx, profile, mode, localTimeout, deps)
	}

	// 第 0 层：若已显式配置本机直连（local），优先回环探活（适用于 Termux / 手机本机环境）
	if localEP := strings.TrimSpace(profile.Endpoints["local"]); localEP != "" {
		pCtx, cancel := context.WithTimeout(ctx, minDuration(localTimeout, 800*time.Millisecond))
		health, hErr := deps.ProbeHealth(pCtx, localEP, profile.Token, "", "local")
		cancel()
		if hErr == nil && healthMatchesNode(profile.NodeID, health) {
			return ResolvedEndpoint{Channel: "local", BaseURL: localEP}, nil
		}
	}

	// 第 1 层：本地优先并发探测（ADB + 缓存 LAN + mDNS 动态校正）
	if ep, ok := probeLocalLayer(ctx, profile, localTimeout, deps); ok {
		return ep, nil
	}

	// 第 2 层：远程竞速回退（tailnet -> cloudflared -> ssh）
	remoteTimeout := defaultRemoteProbeTimeout
	if localTimeout*2 > remoteTimeout {
		remoteTimeout = localTimeout * 2
	}
	if ep, ok := probeRemoteLayer(ctx, profile, remoteTimeout, deps); ok {
		return ep, nil
	}

	return ResolvedEndpoint{}, buildUnreachableSummary(profile)
}

func resolveExplicitChannel(
	ctx context.Context,
	profile config.NodeProfile,
	mode string,
	probeTimeout time.Duration,
	deps ResolverDeps,
) (ResolvedEndpoint, error) {
	if mode == "local" {
		ep := strings.TrimSpace(profile.Endpoints["local"])
		if ep == "" {
			ep = strings.TrimSpace(os.Getenv("ESPBRIDGE_URL"))
		}
		if ep == "" {
			ep = "http://127.0.0.1:48321"
		}
		pCtx, cancel := context.WithTimeout(ctx, probeTimeout)
		health, hErr := deps.ProbeHealth(pCtx, ep, profile.Token, "", "local")
		cancel()
		if hErr != nil {
			return ResolvedEndpoint{}, fmt.Errorf("本机转接通道 %s 不可达: %w", ep, hErr)
		}
		if !healthMatchesNode(profile.NodeID, health) {
			return ResolvedEndpoint{}, fmt.Errorf("本机转接通道 %s nodeId 不匹配", ep)
		}
		return ResolvedEndpoint{Channel: "local", BaseURL: ep}, nil
	}

	if mode == "adb" {
		adbList, err := deps.DiscoverADB()
		if err != nil {
			return ResolvedEndpoint{}, fmt.Errorf("枚举 ADB 设备失败: %w", err)
		}
		if len(adbList) == 0 {
			return ResolvedEndpoint{}, fmt.Errorf("未检测到在线 ADB 设备，无法建立 --via adb 转发")
		}
		ordered := orderADBDevices(profile, adbList)
		for _, dev := range ordered {
			url, err := deps.SetupADBForward(dev.Serial, 48321)
			if err != nil {
				continue
			}
			pCtx, cancel := context.WithTimeout(ctx, probeTimeout)
			health, hErr := deps.ProbeHealth(pCtx, url, profile.Token, "", "adb")
			cancel()
			if hErr == nil && healthMatchesNode(profile.NodeID, health) {
				return ResolvedEndpoint{Channel: "adb", BaseURL: url, ADBSerial: dev.Serial}, nil
			}
			deps.RemoveADBForward(dev.Serial, url)
		}
		return ResolvedEndpoint{}, fmt.Errorf("节点 %s 的 ADB 通道不可达（端口未就绪或 nodeId 不匹配）", profile.Name)
	}

	ep := strings.TrimSpace(profile.Endpoints[mode])
	if mode == "lan" && ep == "" {
		// 指定 --via lan 但配置缺失时尝试实时 mDNS 查找
		services, err := deps.DiscoverLAN(minDuration(probeTimeout, 900*time.Millisecond))
		if err == nil {
			for _, s := range services {
				if s.Endpoint == "" || !mdnsAttrMatches(profile.NodeID, s.Attributes) {
					continue
				}
				return ResolvedEndpoint{Channel: "lan", BaseURL: s.Endpoint}, nil
			}
		}
	}
	if ep == "" {
		return ResolvedEndpoint{}, fmt.Errorf("节点 %s 未配置 %s 通道端点", profile.Name, mode)
	}
	return ResolvedEndpoint{Channel: mode, BaseURL: ep}, nil
}

func probeLocalLayer(
	parentCtx context.Context,
	profile config.NodeProfile,
	timeout time.Duration,
	deps ResolverDeps,
) (ResolvedEndpoint, bool) {
	layerCtx, cancelLayer := context.WithTimeout(parentCtx, timeout)
	defer cancelLayer()

	adbCh := make(chan ResolvedEndpoint, 1)
	lanCh := make(chan ResolvedEndpoint, 1)

	var wg sync.WaitGroup
	wg.Add(2)

	// 协程 A：探测本地 ADB
	go func() {
		defer wg.Done()
		adbList, err := deps.DiscoverADB()
		if err != nil || len(adbList) == 0 {
			return
		}
		for _, dev := range orderADBDevices(profile, adbList) {
			if layerCtx.Err() != nil {
				return
			}
			url, err := deps.SetupADBForward(dev.Serial, 48321)
			if err != nil {
				continue
			}
			health, err := deps.ProbeHealth(layerCtx, url, profile.Token, "", "adb")
			if err == nil && healthMatchesNode(profile.NodeID, health) {
				select {
				case adbCh <- ResolvedEndpoint{Channel: "adb", BaseURL: url, ADBSerial: dev.Serial}:
				default:
					deps.RemoveADBForward(dev.Serial, url)
				}
				return
			}
			deps.RemoveADBForward(dev.Serial, url)
		}
	}()

	// 协程 B：并发探测缓存 LAN + mDNS 发现的 LAN
	go func() {
		defer wg.Done()
		var lanUrls []string
		seen := map[string]struct{}{}
		addCandidate := func(u string) {
			u = strings.TrimRight(strings.TrimSpace(u), "/")
			if u == "" {
				return
			}
			if _, ok := seen[u]; ok {
				return
			}
			seen[u] = struct{}{}
			lanUrls = append(lanUrls, u)
		}
		addCandidate(profile.Endpoints["lan"])

		mdnsWindow := minDuration(timeout*3/4, 900*time.Millisecond)
		if services, err := deps.DiscoverLAN(mdnsWindow); err == nil {
			for _, s := range services {
				if mdnsAttrMatches(profile.NodeID, s.Attributes) {
					addCandidate(s.Endpoint)
				}
			}
		}
		if len(lanUrls) == 0 {
			return
		}

		innerCtx, cancelInner := context.WithCancel(layerCtx)
		defer cancelInner()
		hitCh := make(chan ResolvedEndpoint, len(lanUrls))
		var innerWg sync.WaitGroup
		for _, u := range lanUrls {
			targetURL := u
			innerWg.Add(1)
			go func() {
				defer innerWg.Done()
				health, err := deps.ProbeHealth(innerCtx, targetURL, profile.Token, profile.CertSHA256, "lan")
				if err == nil && healthMatchesNode(profile.NodeID, health) {
					select {
					case hitCh <- ResolvedEndpoint{Channel: "lan", BaseURL: targetURL}:
					default:
					}
				}
			}()
		}
		go func() {
			innerWg.Wait()
			close(hitCh)
		}()
		if res, ok := <-hitCh; ok {
			cancelInner()
			lanCh <- res
		}
	}()

	doneCh := make(chan struct{})
	go func() {
		wg.Wait()
		close(doneCh)
	}()

	var lanWinner *ResolvedEndpoint
	var graceTimer *time.Timer
	var graceC <-chan time.Time

	for {
		select {
		case ep := <-adbCh:
			if graceTimer != nil {
				graceTimer.Stop()
			}
			cancelLayer()
			return ep, true
		case ep := <-lanCh:
			if lanWinner == nil {
				copyEp := ep
				lanWinner = &copyEp
				// 若 LAN 先于 ADB 连通，短等 ADB 120ms，避免双连接时丢失有线优先权
				graceTimer = time.NewTimer(120 * time.Millisecond)
				graceC = graceTimer.C
			}
		case <-graceC:
			cancelLayer()
			if lanWinner != nil {
				return *lanWinner, true
			}
			return ResolvedEndpoint{}, false
		case <-doneCh:
			if graceTimer != nil {
				graceTimer.Stop()
			}
			select {
			case ep := <-adbCh:
				return ep, true
			default:
			}
			if lanWinner != nil {
				return *lanWinner, true
			}
			select {
			case ep := <-lanCh:
				return ep, true
			default:
				return ResolvedEndpoint{}, false
			}
		case <-layerCtx.Done():
			if graceTimer != nil {
				graceTimer.Stop()
			}
			select {
			case ep := <-adbCh:
				return ep, true
			default:
			}
			if lanWinner != nil {
				return *lanWinner, true
			}
			return ResolvedEndpoint{}, false
		}
	}
}

func probeRemoteLayer(
	parentCtx context.Context,
	profile config.NodeProfile,
	timeout time.Duration,
	deps ResolverDeps,
) (ResolvedEndpoint, bool) {
	type remoteCandidate struct {
		priority int
		channel  string
		url      string
	}
	order := []string{"tailnet", "cloudflared", "ssh"}
	var candidates []remoteCandidate
	for idx, ch := range order {
		u := strings.TrimSpace(profile.Endpoints[ch])
		if u != "" {
			candidates = append(candidates, remoteCandidate{priority: idx, channel: ch, url: u})
		}
	}
	if len(candidates) == 0 {
		return ResolvedEndpoint{}, false
	}

	layerCtx, cancelLayer := context.WithTimeout(parentCtx, timeout)
	defer cancelLayer()

	type probeResult struct {
		priority int
		ep       ResolvedEndpoint
	}
	resCh := make(chan probeResult, len(candidates))
	var wg sync.WaitGroup
	for _, c := range candidates {
		cand := c
		wg.Add(1)
		go func() {
			defer wg.Done()
			health, err := deps.ProbeHealth(layerCtx, cand.url, profile.Token, "", cand.channel)
			if err == nil && healthMatchesNode(profile.NodeID, health) {
				resCh <- probeResult{
					priority: cand.priority,
					ep:       ResolvedEndpoint{Channel: cand.channel, BaseURL: cand.url},
				}
			}
		}()
	}

	allDone := make(chan struct{})
	go func() {
		wg.Wait()
		close(allDone)
		close(resCh)
	}()

	var best *probeResult
	var graceTimer *time.Timer
	var graceC <-chan time.Time

	topPriority := candidates[0].priority

	for {
		select {
		case r, ok := <-resCh:
			if !ok {
				if graceTimer != nil {
					graceTimer.Stop()
				}
				if best != nil {
					return best.ep, true
				}
				return ResolvedEndpoint{}, false
			}
			if best == nil || r.priority < best.priority {
				copyR := r
				best = &copyR
			}
			if best.priority == topPriority {
				if graceTimer != nil {
					graceTimer.Stop()
				}
				cancelLayer()
				return best.ep, true
			}
			if graceTimer == nil {
				// 较低优先级远程先连上时，给更高优先级远程留 250ms 竞速窗口
				graceTimer = time.NewTimer(250 * time.Millisecond)
				graceC = graceTimer.C
			}
		case <-graceC:
			cancelLayer()
			if best != nil {
				return best.ep, true
			}
			return ResolvedEndpoint{}, false
		case <-allDone:
			if graceTimer != nil {
				graceTimer.Stop()
			}
			if best != nil {
				return best.ep, true
			}
			return ResolvedEndpoint{}, false
		case <-layerCtx.Done():
			if graceTimer != nil {
				graceTimer.Stop()
			}
			if best != nil {
				return best.ep, true
			}
			return ResolvedEndpoint{}, false
		}
	}
}

func orderADBDevices(profile config.NodeProfile, list []ADBDevice) []ADBDevice {
	var ordered []ADBDevice
	used := map[string]bool{}
	add := func(d ADBDevice) {
		if !used[d.Serial] {
			used[d.Serial] = true
			ordered = append(ordered, d)
		}
	}
	if pref := strings.TrimSpace(profile.ADBSerial); pref != "" {
		for _, d := range list {
			if d.Serial == pref {
				add(d)
			}
		}
	}
	for _, d := range list {
		if d.Model != "" && profile.Name != "" && strings.EqualFold(d.Model, profile.Name) {
			add(d)
		}
	}
	for _, d := range list {
		add(d)
	}
	return ordered
}

func healthMatchesNode(expectedNodeID string, health *client.HealthResponse) bool {
	if health == nil {
		return false
	}
	if !strings.EqualFold(strings.TrimSpace(health.Status), "ok") && strings.TrimSpace(health.Status) != "" {
		return false
	}
	exp := strings.TrimSpace(expectedNodeID)
	act := strings.TrimSpace(health.NodeID)
	if exp != "" && act != "" && !strings.EqualFold(exp, act) {
		return false
	}
	return true
}

func mdnsAttrMatches(expectedNodeID string, attrs map[string]string) bool {
	exp := strings.TrimSpace(expectedNodeID)
	act := strings.TrimSpace(attrs["nodeId"])
	if exp != "" && act != "" && !strings.EqualFold(exp, act) {
		return false
	}
	return true
}

func buildUnreachableSummary(profile config.NodeProfile) error {
	var tried []string
	tried = append(tried, "adb", "lan(mDNS)")
	for _, ch := range []string{"tailnet", "cloudflared", "ssh"} {
		if strings.TrimSpace(profile.Endpoints[ch]) != "" {
			tried = append(tried, ch)
		}
	}
	if len(tried) == 2 {
		return fmt.Errorf(
			"节点 %s 本地通道 (%s) 均不可达，且尚未配置远程隧道端点。请在手机端开启 Tailnet / Cloudflare 后先通过局域网执行 espbridge nodes sync 同步端点",
			profile.Name,
			strings.Join(tried, ", "),
		)
	}
	return fmt.Errorf(
		"节点 %s 的全部通道 (%s) 均不可达。请检查手机网关是否开启或网络隧道状态",
		profile.Name,
		strings.Join(tried, " -> "),
	)
}

func minDuration(a, b time.Duration) time.Duration {
	if a < b {
		return a
	}
	return b
}

// Unused error sentinel check helper kept for callers inspecting failures.
var ErrNoReachableChannel = errors.New("no reachable channel")
