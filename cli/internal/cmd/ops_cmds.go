package cmd

import (
	"context"
	"fmt"
	"io"
	"strings"
	"time"

	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/agent"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/config"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/exitcode"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/i18n"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/transport"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/updater"
	"github.com/spf13/cobra"
)

type doctorCheckItem struct {
	Name   string `json:"name"`
	Status string `json:"status"` // "ok" | "warn" | "fail"
	Detail string `json:"detail"`
	Hint   string `json:"hint,omitempty"`
}

func newDoctorCmd(opts *GlobalOptions, out io.Writer) *cobra.Command {
	return &cobra.Command{
		Use:   "doctor",
		Short: i18n.T("cli.doctor.short"),
		RunE: func(cmd *cobra.Command, args []string) error {
			var checks []doctorCheckItem
			add := func(name, status, detail, hint string) {
				checks = append(checks, doctorCheckItem{Name: name, Status: status, Detail: detail, Hint: hint})
			}

			// 1. 本地配置文件检查
			cfgPath, _ := config.ConfigPath()
			cfg, cfgErr := config.Load()
			if cfgErr != nil {
				add("config", "fail", cfgErr.Error(), "检查 config.json JSON 语法或 ESPBRIDGE_CONFIG 路径")
			} else if len(cfg.Nodes) == 0 {
				add("config", "warn", fmt.Sprintf("%s (0 nodes)", cfgPath), "请执行 `espbridge pair <uri>` 配对手机节点")
			} else {
				add("config", "ok", fmt.Sprintf("%s (%d nodes, default=%s)", cfgPath, len(cfg.Nodes), cfg.DefaultNode), "")
			}

			// 2. 本地 ADB 检测
			adbDevs, adbErr := transport.DiscoverADB()
			if adbErr != nil {
				add("adb", "warn", adbErr.Error(), "若仅用局域网 LAN / Cloudflared 可忽略；否则请安装并配置 adb 到 PATH")
			} else if len(adbDevs) == 0 {
				add("adb", "warn", "0 online adb devices", "如需走 ADB 通道，请连接 USB 或执行 `adb connect <ip:port>`")
			} else {
				add("adb", "ok", fmt.Sprintf("%d adb device(s) ready", len(adbDevs)), "")
			}

			// 3. LAN mDNS 检测
			lanSvcs, lanErr := transport.DiscoverLAN(900 * time.Millisecond)
			if lanErr != nil {
				add("mdns", "warn", lanErr.Error(), "检查电脑与手机是否在同一局域网且开放 UDP 5353")
			} else if len(lanSvcs) == 0 {
				add("mdns", "warn", "no _espbridge._tcp discovered", "请确认手机端已启动「转接网关」并启用 LAN TLS 1.3")
			} else {
				add("mdns", "ok", fmt.Sprintf("found %s -> %s", lanSvcs[0].Instance, lanSvcs[0].Endpoint), "")
			}

			// 4. 默认节点连通性与 USB ESP32 检查
			ctx, cancel := context.WithTimeout(context.Background(), 12*time.Second)
			defer cancel()
			cli, prof, ep, connErr := opts.connect(ctx)
			if connErr != nil {
				add("node_connection", "fail", connErr.Error(), "请尝试指定 `--via adb` / `--via lan` 或重新配对")
			} else {
				if info, err := cli.NodeInfo(ctx); err != nil {
					add("node_connection", "fail", err.Error(), "检查手机端转接网关开关、Token 是否被吊销或证书指纹是否变更")
				} else {
					add("node_connection", "ok", fmt.Sprintf("%s via %s (battery %d%%, usbHost=%v)", info.NodeName, ep.Channel, info.BatteryPercent, info.USBHostSupported), "")
				}
				if devs, err := cli.ListDevices(ctx); err != nil {
					add("usb_devices", "warn", err.Error(), "")
				} else if len(devs) == 0 {
					add("usb_devices", "warn", "no ESP32 USB serial connected on "+prof.Name, "检查 C2C 数据线或手机端 OTG 开关")
				} else {
					d := devs[0]
					if !d.HasPermission {
						add("usb_devices", "warn", fmt.Sprintf("id=%d %s:%s permission=false", d.DeviceID, d.VendorIDHex, d.ProductIDHex), "请在手机屏幕上手动点击允许 USB 权限弹窗")
					} else {
						add("usb_devices", "ok", fmt.Sprintf("id=%d %s:%s connected=%v permission=true", d.DeviceID, d.VendorIDHex, d.ProductIDHex, d.IsConnected), "")
					}
				}
			}

			// 5. Agent 注册汇总
			if stList, err := agent.InspectStatus("user", "", ""); err == nil {
				var regTargets []string
				for _, s := range stList {
					if s.Registered {
						regTargets = append(regTargets, s.Target)
					}
				}
				if len(regTargets) == 0 {
					add("agent_integrations", "warn", "none registered yet", "运行 `espbridge agent install antigravity` 或 `all` 一键接入")
				} else {
					add("agent_integrations", "ok", "registered: "+strings.Join(regTargets, ", "), "")
				}
			}

			summaryFail := 0
			for _, c := range checks {
				if c.Status == "fail" {
					summaryFail++
				}
			}

			w := opts.writer(out)
			if opts.JSON || opts.NDJSON {
				return w.PrintJSON(map[string]any{
					"ok":     summaryFail == 0,
					"checks": checks,
				})
			}
			for _, c := range checks {
				badge := "[OK]  "
				if c.Status == "warn" {
					badge = "[WARN]"
				} else if c.Status == "fail" {
					badge = "[FAIL]"
				}
				w.PrintLine("%s %-18s %s", badge, c.Name, c.Detail)
				if c.Hint != "" {
					w.PrintLine("       -> %s", c.Hint)
				}
			}
			return nil
		},
	}
}

func newUpdateCmd(opts *GlobalOptions, out io.Writer) *cobra.Command {
	var checkOnly bool
	var applyNow bool
	var apiURL string

	cmd := &cobra.Command{
		Use:   "update",
		Short: i18n.T("cli.update.short"),
		RunE: func(cmd *cobra.Command, args []string) error {
			ctx, cancel := context.WithTimeout(context.Background(), opts.Timeout)
			defer cancel()

			info, err := updater.CheckLatest(ctx, nil, Version, apiURL)
			if err != nil {
				return renderErr(opts, out, exitcode.New(exitcode.NodeUnreachable, err.Error(), "可设置 --api-url 或检查访问 GitHub Releases 网络连通性"))
			}

			w := opts.writer(out)
			if !applyNow || checkOnly || !info.HasUpdate {
				if opts.JSON || opts.NDJSON {
					return w.PrintJSON(info)
				}
				if !info.HasUpdate {
					w.PrintLine(i18n.T("cli.update.up_to_date", info.CurrentVersion))
				} else {
					w.PrintLine(i18n.T("cli.update.available", info.CurrentVersion, info.LatestVersion, info.ReleaseURL))
				}
				return nil
			}

			hash, err := updater.ApplyUpdate(ctx, nil, info, "")
			if err != nil {
				return renderErr(opts, out, exitcode.New(exitcode.FlashVerifyFailed, err.Error(), ""))
			}
			if opts.JSON || opts.NDJSON {
				return w.PrintJSON(map[string]any{
					"updated":       true,
					"latestVersion": info.LatestVersion,
					"sha256":        hash,
				})
			}
			w.PrintLine(i18n.T("cli.update.applied", info.LatestVersion, hash))
			return nil
		},
	}
	cmd.Flags().BoolVar(&checkOnly, "check", false, i18n.T("cli.update.flag.check"))
	cmd.Flags().BoolVar(&applyNow, "apply", false, i18n.T("cli.update.flag.apply"))
	cmd.Flags().StringVar(&apiURL, "api-url", "", i18n.T("cli.update.flag.api"))
	return cmd
}

func newCompletionCmd(root *cobra.Command, out io.Writer) *cobra.Command {
	return &cobra.Command{
		Use:       "completion [bash|zsh|fish|powershell]",
		Short:     i18n.T("cli.completion.short"),
		Args:      cobra.ExactArgs(1),
		ValidArgs: []string{"bash", "zsh", "fish", "powershell"},
		RunE: func(cmd *cobra.Command, args []string) error {
			switch strings.ToLower(strings.TrimSpace(args[0])) {
			case "bash":
				return root.GenBashCompletionV2(out, true)
			case "zsh":
				return root.GenZshCompletion(out)
			case "fish":
				return root.GenFishCompletion(out, true)
			case "powershell", "pwsh":
				return root.GenPowerShellCompletionWithDesc(out)
			default:
				return exitcode.New(exitcode.InvalidArgs, "unsupported shell: "+args[0], "use bash|zsh|fish|powershell")
			}
		},
	}
}
