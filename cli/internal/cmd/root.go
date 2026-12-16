package cmd

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net/url"
	"os"
	"runtime"
	"strconv"
	"strings"
	"time"

	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/client"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/config"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/exitcode"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/i18n"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/mcp"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/output"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/transport"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/tui"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/updater"
	"github.com/spf13/cobra"
)

const Version = "0.4.0-alpha"

type GlobalOptions struct {
	JSON    bool
	NDJSON  bool
	Node    string
	Device  string
	Timeout time.Duration
	Via     string
	Quiet   bool
	Lang    string
}

func (o *GlobalOptions) outputMode() output.Mode {
	if o.NDJSON {
		return output.ModeNDJSON
	}
	if o.JSON {
		return output.ModeJSON
	}
	return output.ModeText
}

func (o *GlobalOptions) writer(out io.Writer) *output.Writer {
	return &output.Writer{Out: out, Mode: o.outputMode()}
}

func (o *GlobalOptions) connect(ctx context.Context) (*client.Client, config.NodeProfile, transport.ResolvedEndpoint, error) {
	return transport.ConnectAndSync(ctx, nil, o.Node, transport.ConnectOptions{
		Via:            o.Via,
		RequestTimeout: o.Timeout,
	})
}

func (o *GlobalOptions) resolveDeviceID(ctx context.Context, cli *client.Client) (int, error) {
	if strings.TrimSpace(o.Device) != "" {
		id, err := strconv.Atoi(strings.TrimSpace(o.Device))
		if err != nil {
			return 0, exitcode.New(exitcode.InvalidArgs, i18n.T("cli.err.device_int"), "")
		}
		return id, nil
	}
	devs, err := cli.ListDevices(ctx)
	if err != nil {
		return 0, err
	}
	if len(devs) == 0 {
		return 0, exitcode.New(exitcode.NoUsbDevice, i18n.T("cli.err.no_usb_device"), i18n.T("cli.err.no_usb_hint"))
	}
	return devs[0].DeviceID, nil
}

func renderErr(opts *GlobalOptions, out io.Writer, err error) error {
	if err != nil && (opts.JSON || opts.NDJSON) {
		var coded *exitcode.CodedError
		if errors.As(err, &coded) {
			_ = opts.writer(out).PrintJSON(coded)
		} else {
			_ = opts.writer(out).PrintJSON(exitcode.New(exitcode.InvalidArgs, err.Error(), ""))
		}
	}
	return err
}

func extractLangFlag(args []string) string {
	for i := 0; i < len(args); i++ {
		a := strings.TrimSpace(args[i])
		if strings.HasPrefix(a, "--lang=") {
			return strings.TrimPrefix(a, "--lang=")
		}
		if a == "--lang" && i+1 < len(args) {
			return args[i+1]
		}
	}
	return ""
}

func NewRootCmd(out io.Writer, errOut io.Writer) *cobra.Command {
	return NewRootCmdWithArgs(out, errOut, os.Args[1:])
}

func NewRootCmdWithArgs(out io.Writer, errOut io.Writer, rawArgs []string) *cobra.Command {
	cfgLang := ""
	if cfg, err := config.Load(); err == nil {
		cfgLang = cfg.Language
	}
	i18n.SetLang(i18n.Resolve(extractLangFlag(rawArgs), cfgLang))

	opts := &GlobalOptions{}

	rootCmd := &cobra.Command{
		Use:           "espbridge",
		Short:         i18n.T("cli.root.short"),
		SilenceUsage:  true,
		SilenceErrors: true,
		PersistentPreRunE: func(cmd *cobra.Command, args []string) error {
			if strings.TrimSpace(opts.Lang) != "" {
				if !i18n.SetLang(opts.Lang) {
					return renderErr(opts, out, exitcode.New(exitcode.InvalidArgs, i18n.T("cli.lang.err.unsupported", opts.Lang), ""))
				}
			}
			return nil
		},
	}
	rootCmd.SetOut(out)
	rootCmd.SetErr(errOut)

	pf := rootCmd.PersistentFlags()
	pf.BoolVar(&opts.JSON, "json", false, i18n.T("cli.flag.json"))
	pf.BoolVar(&opts.NDJSON, "ndjson", false, i18n.T("cli.flag.ndjson"))
	pf.StringVar(&opts.Node, "node", "", i18n.T("cli.flag.node"))
	pf.StringVar(&opts.Device, "device", "", i18n.T("cli.flag.device"))
	pf.DurationVar(&opts.Timeout, "timeout", 30*time.Second, i18n.T("cli.flag.timeout"))
	pf.StringVar(&opts.Via, "via", "auto", i18n.T("cli.flag.via"))
	pf.BoolVar(&opts.Quiet, "quiet", false, i18n.T("cli.flag.quiet"))
	pf.StringVar(&opts.Lang, "lang", "", i18n.T("cli.flag.lang"))

	rootCmd.AddCommand(
		newVersionCmd(opts, out),
		newDiscoverCmd(opts, out),
		newPairCmd(opts, out),
		newPairLocalCmd(opts, out),
		newNodesCmd(opts, out),
		newDevicesCmd(opts, out),
		newInfoCmd(opts, out),
		newPartitionsCmd(opts, out),
		newFlashCmd(opts, out),
		newEraseCmd(opts, out),
		newDumpFlashCmd(opts, out),
		newResetCmd(opts, out),
		newMonitorCmd(opts, out),
		newSendCmd(opts, out),
		newSerialBridgeCmd(opts, out),
		newMcpCmd(opts),
		newLangCmd(opts, out),
		newAgentCmd(opts, out),
		newTuiCmd(opts, out),
		newDoctorCmd(opts, out),
		newUpdateCmd(opts, out),
		newCompletionCmd(rootCmd, out),
	)

	return rootCmd
}

func newVersionCmd(opts *GlobalOptions, out io.Writer) *cobra.Command {
	var checkUpdate bool
	cmd := &cobra.Command{
		Use:   "version",
		Short: i18n.T("cli.version.short"),
		RunE: func(cmd *cobra.Command, args []string) error {
			w := opts.writer(out)
			payload := map[string]any{
				"name":    "espbridge",
				"version": Version,
				"os":      runtime.GOOS,
				"arch":    runtime.GOARCH,
				"go":      runtime.Version(),
				"lang":    i18n.Current(),
			}
			if checkUpdate {
				ctx, cancel := context.WithTimeout(context.Background(), opts.Timeout)
				defer cancel()
				if info, err := updater.CheckLatest(ctx, nil, Version, ""); err == nil {
					payload["update"] = info
				} else {
					payload["updateError"] = err.Error()
				}
			}
			if opts.JSON || opts.NDJSON {
				return w.PrintJSON(payload)
			}
			w.PrintLine("espbridge %s (%s/%s)", Version, runtime.GOOS, runtime.GOARCH)
			if info, ok := payload["update"].(*updater.UpdateInfo); ok {
				if info.HasUpdate {
					w.PrintLine(i18n.T("cli.update.available", info.CurrentVersion, info.LatestVersion, info.ReleaseURL))
				} else {
					w.PrintLine(i18n.T("cli.update.up_to_date", info.CurrentVersion))
				}
			}
			return nil
		},
	}
	cmd.Flags().BoolVar(&checkUpdate, "check-update", false, i18n.T("cli.version.flag.check_update"))
	return cmd
}

func newDiscoverCmd(opts *GlobalOptions, out io.Writer) *cobra.Command {
	return &cobra.Command{
		Use:   "discover",
		Short: i18n.T("cli.discover.short"),
		RunE: func(cmd *cobra.Command, args []string) error {
			adbDevs, adbErr := transport.DiscoverADB()
			lanSvcs, lanErr := transport.DiscoverLAN(1200 * time.Millisecond)

			payload := map[string]any{
				"adb": adbDevs,
				"lan": lanSvcs,
			}
			if adbErr != nil {
				payload["adbError"] = adbErr.Error()
			}
			if lanErr != nil {
				payload["lanError"] = lanErr.Error()
			}

			w := opts.writer(out)
			if opts.JSON || opts.NDJSON {
				return w.PrintJSON(payload)
			}
			w.PrintLine(i18n.T("cli.discover.adb_header", len(adbDevs)))
			for _, d := range adbDevs {
				w.PrintLine("  - %s (%s)", d.Serial, d.Model)
			}
			w.PrintLine(i18n.T("cli.discover.lan_header", len(lanSvcs)))
			for _, s := range lanSvcs {
				w.PrintLine("  - %s -> %s", s.Instance, s.Endpoint)
			}
			return nil
		},
	}
}

func newPairCmd(opts *GlobalOptions, out io.Writer) *cobra.Command {
	var alias string
	var scope string
	var viaPair string

	cmd := &cobra.Command{
		Use:   "pair <espbridge://...>",
		Short: i18n.T("cli.pair.short"),
		Args:  cobra.ExactArgs(1),
		RunE: func(cmd *cobra.Command, args []string) error {
			u, err := url.Parse(strings.TrimSpace(args[0]))
			if err != nil || u.Scheme != "espbridge" || u.Host != "pair" {
				return renderErr(opts, out, exitcode.New(exitcode.InvalidArgs, i18n.T("cli.pair.err.invalid_uri"), ""))
			}
			q := u.Query()
			pairCode := q.Get("pairCode")
			certSha := q.Get("certSha256")
			nodeName := q.Get("name")
			endpointsRaw := strings.Split(q.Get("endpoints"), ",")
			if pairCode == "" {
				return renderErr(opts, out, exitcode.New(exitcode.InvalidArgs, i18n.T("cli.pair.err.missing_code"), ""))
			}

			epMap, candidateURLs := parseTaggedEndpoints(endpointsRaw, viaPair)
			// 若发现本机有 ADB 且包含 adb 端点，优先尝试建立临时转发用于免网络快速配对
			if _, hasADB := epMap["adb"]; hasADB {
				if adbList, err := transport.DiscoverADB(); err == nil && len(adbList) > 0 {
					if fwd, err := transport.SetupADBForward(adbList[0].Serial, 48321); err == nil {
						candidateURLs = append([]string{fwd}, candidateURLs...)
					}
				}
			}

			hostName, _ := os.Hostname()
			if hostName == "" {
				hostName = "desktop-cli"
			}

			ctx, cancel := context.WithTimeout(context.Background(), opts.Timeout)
			defer cancel()

			var exchanged *client.PairExchangeResponse
			var lastErr error
			for _, base := range candidateURLs {
				pin := ""
				if strings.HasPrefix(base, "https://") && base == epMap["lan"] {
					pin = certSha
				}
				cli := client.New(base, "", pin, opts.Timeout)
				resp, err := cli.PairExchange(ctx, client.PairExchangeRequest{
					PairCode:       pairCode,
					ClientName:     hostName,
					RequestedScope: scope,
				})
				if err == nil {
					exchanged = resp
					break
				}
				lastErr = err
			}
			if exchanged == nil {
				if lastErr == nil {
					lastErr = exitcode.New(exitcode.NodeUnreachable, i18n.T("cli.pair.err.no_endpoint"), "")
				}
				return renderErr(opts, out, lastErr)
			}

			cfg, err := config.Load()
			if err != nil {
				return renderErr(opts, out, err)
			}
			key := strings.TrimSpace(alias)
			if key == "" {
				key = exchanged.NodeName
			}
			if key == "" {
				key = nodeName
			}
			if key == "" {
				key = exchanged.NodeID
			}
			cfg.Nodes[key] = config.NodeProfile{
				NodeID:       exchanged.NodeID,
				Name:         key,
				Token:        exchanged.Token,
				Scope:        exchanged.Scope,
				CertSHA256:   certSha,
				LastSyncedAt: time.Now().UnixMilli(),
				Endpoints:    epMap,
			}
			if cfg.DefaultNode == "" {
				cfg.DefaultNode = key
			}
			if err := config.Save(cfg); err != nil {
				return renderErr(opts, out, err)
			}

			w := opts.writer(out)
			if opts.JSON || opts.NDJSON {
				return w.PrintJSON(map[string]any{
					"paired":  true,
					"nodeKey": key,
					"nodeId":  exchanged.NodeID,
					"scope":   exchanged.Scope,
				})
			}
			w.PrintLine(i18n.T("cli.pair.ok", key, exchanged.Scope))
			return nil
		},
	}
	cmd.Flags().StringVar(&alias, "name", "", i18n.T("cli.pair.flag.name"))
	cmd.Flags().StringVar(&scope, "scope", "full-control", i18n.T("cli.pair.flag.scope"))
	cmd.Flags().StringVar(&viaPair, "endpoint", "", i18n.T("cli.pair.flag.endpoint"))
	return cmd
}

func newNodesCmd(opts *GlobalOptions, out io.Writer) *cobra.Command {
	nodesCmd := &cobra.Command{
		Use:   "nodes",
		Short: i18n.T("cli.nodes.short"),
	}
	nodesCmd.AddCommand(
		&cobra.Command{
			Use:   "list",
			Short: i18n.T("cli.nodes.list.short"),
			RunE: func(cmd *cobra.Command, args []string) error {
				cfg, err := config.Load()
				if err != nil {
					return renderErr(opts, out, err)
				}
				w := opts.writer(out)
				if opts.JSON || opts.NDJSON {
					return w.PrintJSON(cfg)
				}
				w.PrintLine(i18n.T("cli.nodes.list.default", cfg.DefaultNode))
				for k, v := range cfg.Nodes {
					w.PrintLine("- %s (%s) scope=%s endpoints=%v", k, v.NodeID, v.Scope, v.Endpoints)
				}
				return nil
			},
		},
		&cobra.Command{
			Use:   "use <nodeName>",
			Short: i18n.T("cli.nodes.use.short"),
			Args:  cobra.ExactArgs(1),
			RunE: func(cmd *cobra.Command, args []string) error {
				cfg, err := config.Load()
				if err != nil {
					return renderErr(opts, out, err)
				}
				prof, err := cfg.ResolveNode(args[0])
				if err != nil {
					return renderErr(opts, out, exitcode.New(exitcode.InvalidArgs, err.Error(), ""))
				}
				cfg.DefaultNode = prof.Name
				if err := config.Save(cfg); err != nil {
					return renderErr(opts, out, err)
				}
				if opts.JSON || opts.NDJSON {
					return opts.writer(out).PrintJSON(map[string]any{"defaultNode": prof.Name})
				}
				opts.writer(out).PrintLine(i18n.T("cli.nodes.use.ok", prof.Name))
				return nil
			},
		},
		&cobra.Command{
			Use:   "status",
			Short: i18n.T("cli.nodes.status.short"),
			RunE: func(cmd *cobra.Command, args []string) error {
				ctx, cancel := context.WithTimeout(context.Background(), opts.Timeout)
				defer cancel()
				cli, _, ep, err := opts.connect(ctx)
				if err != nil {
					return renderErr(opts, out, err)
				}
				info, err := cli.NodeInfo(ctx)
				if err != nil {
					return renderErr(opts, out, err)
				}
				if opts.JSON || opts.NDJSON {
					return opts.writer(out).PrintJSON(map[string]any{"channel": ep.Channel, "node": info})
				}
				opts.writer(out).PrintLine(i18n.T("cli.nodes.status.ok", ep.Channel, info.NodeName, info.BatteryPercent, info.ConnectedDeviceCount))
				return nil
			},
		},
		newNodesSetEndpointCmd(opts, out),
		newNodesSyncCmd(opts, out),
	)
	return nodesCmd
}

func newNodesSetEndpointCmd(opts *GlobalOptions, out io.Writer) *cobra.Command {
	var viaChannel string
	var endpointURL string

	cmd := &cobra.Command{
		Use:   "set-endpoint <nodeName>",
		Short: i18n.T("cli.nodes.set_endpoint.short"),
		Args:  cobra.ExactArgs(1),
		RunE: func(cmd *cobra.Command, args []string) error {
			if viaChannel == "" || endpointURL == "" {
				return renderErr(opts, out, exitcode.New(exitcode.InvalidArgs, i18n.T("cli.nodes.set_endpoint.err_args"), ""))
			}
			cfg, err := config.Load()
			if err != nil {
				return renderErr(opts, out, err)
			}
			prof, err := cfg.ResolveNode(args[0])
			if err != nil {
				return renderErr(opts, out, exitcode.New(exitcode.InvalidArgs, err.Error(), ""))
			}
			if prof.Endpoints == nil {
				prof.Endpoints = make(map[string]string)
			}
			prof.Endpoints[strings.ToLower(strings.TrimSpace(viaChannel))] = strings.TrimSpace(endpointURL)
			cfg.Nodes[prof.Name] = prof
			if err := config.Save(cfg); err != nil {
				return renderErr(opts, out, err)
			}
			if opts.JSON || opts.NDJSON {
				return opts.writer(out).PrintJSON(prof)
			}
			opts.writer(out).PrintLine(i18n.T("cli.nodes.set_endpoint.ok", prof.Name, viaChannel, endpointURL))
			return nil
		},
	}
	cmd.Flags().StringVar(&viaChannel, "via", "", i18n.T("cli.nodes.set_endpoint.flag.via"))
	cmd.Flags().StringVar(&endpointURL, "url", "", i18n.T("cli.nodes.set_endpoint.flag.url"))
	return cmd
}

func newNodesSyncCmd(opts *GlobalOptions, out io.Writer) *cobra.Command {
	return &cobra.Command{
		Use:   "sync [nodeName]",
		Short: "Sync latest node endpoints from Android bridge",
		Args:  cobra.MaximumNArgs(1),
		RunE: func(cmd *cobra.Command, args []string) error {
			target := opts.Node
			if len(args) > 0 && strings.TrimSpace(args[0]) != "" {
				target = strings.TrimSpace(args[0])
			}
			ctx, cancel := context.WithTimeout(context.Background(), opts.Timeout)
			defer cancel()
			_, prof, ep, err := transport.ConnectAndSync(ctx, nil, target, transport.ConnectOptions{
				Via:            opts.Via,
				RequestTimeout: opts.Timeout,
				ForceSync:      true,
			})
			if err != nil {
				return renderErr(opts, out, err)
			}
			if opts.JSON || opts.NDJSON {
				return opts.writer(out).PrintJSON(map[string]any{
					"synced":  true,
					"channel": ep.Channel,
					"baseUrl": ep.BaseURL,
					"node":    prof,
				})
			}
			opts.writer(out).PrintLine(i18n.T("cli.nodes.synced", ep.Channel, prof.Name, len(prof.Endpoints)))
			return nil
		},
	}
}

func parseTaggedEndpoints(endpointsRaw []string, explicitOverride string) (map[string]string, []string) {
	epMap := make(map[string]string)
	var candidates []string
	if strings.TrimSpace(explicitOverride) != "" {
		candidates = append(candidates, strings.TrimSpace(explicitOverride))
	}
	for _, rawEp := range endpointsRaw {
		ep := strings.TrimSpace(rawEp)
		if ep == "" {
			continue
		}
		if k, v, found := strings.Cut(ep, "="); found && !strings.Contains(k, "://") {
			channel := strings.ToLower(strings.TrimSpace(k))
			target := strings.TrimSpace(v)
			if target != "" {
				epMap[channel] = target
				if channel != "adb" {
					candidates = append(candidates, target)
				}
			}
			continue
		}
		if strings.HasPrefix(ep, "https://") {
			epMap["lan"] = ep
			candidates = append(candidates, ep)
		} else if strings.HasPrefix(ep, "http://127.0.0.1") {
			epMap["adb"] = ep
		}
	}
	return epMap, candidates
}

func newMcpCmd(opts *GlobalOptions) *cobra.Command {
	var httpAddr string
	cmd := &cobra.Command{
		Use:   "mcp",
		Short: i18n.T("cli.mcp.short"),
		RunE: func(cmd *cobra.Command, args []string) error {
			if strings.TrimSpace(httpAddr) != "" {
				return mcp.ServeHTTP(strings.TrimSpace(httpAddr), opts.Node, opts.Via)
			}
			return mcp.ServeStdio(os.Stdin, os.Stdout, opts.Node, opts.Via)
		},
	}
	cmd.Flags().StringVar(&httpAddr, "http", "", i18n.T("cli.mcp.flag.http"))
	return cmd
}

func newLangCmd(opts *GlobalOptions, out io.Writer) *cobra.Command {
	return &cobra.Command{
		Use:   "lang [zh-CN|en-US]",
		Short: i18n.T("cli.lang.short"),
		Args:  cobra.MaximumNArgs(1),
		RunE: func(cmd *cobra.Command, args []string) error {
			w := opts.writer(out)
			if len(args) == 0 {
				if opts.JSON || opts.NDJSON {
					return w.PrintJSON(map[string]any{
						"language":  i18n.Current(),
						"supported": i18n.Supported(),
					})
				}
				w.PrintLine(i18n.T("cli.lang.current", i18n.Current(), strings.Join(i18n.Supported(), ", ")))
				return nil
			}
			norm := i18n.Normalize(args[0])
			if norm == "" {
				return renderErr(opts, out, exitcode.New(exitcode.InvalidArgs, i18n.T("cli.lang.err.unsupported", args[0]), ""))
			}
			cfg, err := config.Load()
			if err != nil {
				return renderErr(opts, out, err)
			}
			cfg.Language = norm
			if err := config.Save(cfg); err != nil {
				return renderErr(opts, out, err)
			}
			i18n.SetLang(norm)
			if opts.JSON || opts.NDJSON {
				return w.PrintJSON(map[string]any{"language": norm, "saved": true})
			}
			w.PrintLine(i18n.T("cli.lang.updated", norm))
			return nil
		},
	}
}

func newTuiCmd(opts *GlobalOptions, out io.Writer) *cobra.Command {
	return &cobra.Command{
		Use:   "tui",
		Short: i18n.T("cli.tui.short"),
		RunE: func(cmd *cobra.Command, args []string) error {
			if err := tui.Run(opts.Via, opts.Node); err != nil {
				return renderErr(opts, out, err)
			}
			return nil
		},
	}
}

func newPairLocalCmd(opts *GlobalOptions, out io.Writer) *cobra.Command {
	var token string
	var baseURL string
	var alias string
	var setDefault bool

	cmd := &cobra.Command{
		Use:   "pair-local",
		Short: i18n.T("cli.pair_local.short"),
		RunE: func(cmd *cobra.Command, args []string) error {
			tok := strings.TrimSpace(token)
			if tok == "" {
				tok = strings.TrimSpace(os.Getenv("ESPBRIDGE_TOKEN"))
			}
			if tok == "" {
				return renderErr(opts, out, exitcode.New(exitcode.InvalidArgs, i18n.T("cli.pair_local.err.no_token"), ""))
			}
			targetURL := strings.TrimRight(strings.TrimSpace(baseURL), "/")
			if targetURL == "" {
				targetURL = "http://127.0.0.1:48321"
			}

			ctx, cancel := context.WithTimeout(context.Background(), opts.Timeout)
			defer cancel()
			cli := client.New(targetURL, tok, "", opts.Timeout).WithChannel("local")
			info, err := cli.NodeInfo(ctx)
			if err != nil {
				return renderErr(opts, out, err)
			}

			cfg, err := config.Load()
			if err != nil {
				return renderErr(opts, out, err)
			}
			key := strings.TrimSpace(alias)
			if key == "" {
				key = strings.TrimSpace(info.NodeName)
			}
			if key == "" {
				key = "local"
			}
			epMap := map[string]string{
				"local": targetURL,
			}
			for _, ch := range []string{"lan", "tailnet", "cloudflared", "ssh"} {
				if ep := strings.TrimSpace(info.ActiveEndpoints[ch]); ep != "" {
					epMap[ch] = ep
				}
			}

			cfg.Nodes[key] = config.NodeProfile{
				NodeID:       info.NodeID,
				Name:         key,
				Token:        tok,
				Scope:        "full-control",
				LastChannel:  "local",
				LastSyncedAt: time.Now().UnixMilli(),
				Endpoints:    epMap,
			}
			if setDefault || cfg.DefaultNode == "" {
				cfg.DefaultNode = key
			}
			if err := config.Save(cfg); err != nil {
				return renderErr(opts, out, err)
			}

			w := opts.writer(out)
			if opts.JSON || opts.NDJSON {
				return w.PrintJSON(map[string]any{
					"paired":  true,
					"channel": "local",
					"node":    key,
					"nodeId":  info.NodeID,
					"url":     targetURL,
				})
			}
			w.PrintLine(i18n.T("cli.pair_local.done", key, info.NodeID, targetURL))
			return nil
		},
	}
	cmd.Flags().StringVar(&token, "token", "", i18n.T("cli.pair_local.flag.token"))
	cmd.Flags().StringVar(&baseURL, "url", "http://127.0.0.1:48321", i18n.T("cli.pair_local.flag.url"))
	cmd.Flags().StringVar(&alias, "alias", "", i18n.T("cli.pair_local.flag.alias"))
	cmd.Flags().BoolVar(&setDefault, "default", true, i18n.T("cli.pair_local.flag.default"))
	return cmd
}

func Execute() int {
	rootCmd := NewRootCmd(os.Stdout, os.Stderr)
	if err := rootCmd.Execute(); err != nil {
		var coded *exitcode.CodedError
		if errors.As(err, &coded) {
			if len(os.Args) > 0 {
				fmt.Fprintln(os.Stderr, coded.Error())
			}
			return coded.Code
		}
		fmt.Fprintln(os.Stderr, err.Error())
		return exitcode.InvalidArgs
	}
	return exitcode.OK
}
