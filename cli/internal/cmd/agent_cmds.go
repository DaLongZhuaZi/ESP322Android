package cmd

import (
	"io"
	"os"
	"strings"

	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/agent"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/exitcode"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/i18n"
	"github.com/spf13/cobra"
)

func newAgentCmd(opts *GlobalOptions, out io.Writer) *cobra.Command {
	agentCmd := &cobra.Command{
		Use:   "agent",
		Short: i18n.T("cli.agent.short"),
	}

	var installScope string
	var withSkill bool
	var dryRun bool
	installCmd := &cobra.Command{
		Use:   "install <" + strings.Join(agent.SupportedTargets(), "|") + "|all>",
		Short: i18n.T("cli.agent.install.short"),
		Args:  cobra.ExactArgs(1),
		RunE: func(cmd *cobra.Command, args []string) error {
			res, err := agent.Install(agent.InstallOptions{
				Target:    args[0],
				Scope:     installScope,
				Via:       opts.Via,
				Node:      opts.Node,
				WithSkill: withSkill,
				DryRun:    dryRun,
			})
			if err != nil {
				return renderErr(opts, out, exitcode.New(exitcode.InvalidArgs, err.Error(), ""))
			}
			w := opts.writer(out)
			if opts.JSON || opts.NDJSON {
				return w.PrintJSON(res)
			}
			for _, r := range res {
				if r.DryRun {
					w.PrintLine(i18n.T("cli.agent.install.dry_run", r.Target, r.ConfigPath))
					w.PrintLine("%s", r.PreviewBody)
				} else {
					w.PrintLine(i18n.T("cli.agent.install.ok", r.Target, r.Scope, r.ConfigPath))
				}
			}
			return nil
		},
	}
	installCmd.Flags().StringVar(&installScope, "scope", "user", i18n.T("cli.agent.flag.scope"))
	installCmd.Flags().BoolVar(&withSkill, "with-skill", true, i18n.T("cli.agent.flag.with_skill"))
	installCmd.Flags().BoolVar(&dryRun, "dry-run", false, i18n.T("cli.agent.flag.dry_run"))

	var uninstallScope string
	uninstallCmd := &cobra.Command{
		Use:   "uninstall <" + strings.Join(agent.SupportedTargets(), "|") + "|all>",
		Short: i18n.T("cli.agent.uninstall.short"),
		Args:  cobra.ExactArgs(1),
		RunE: func(cmd *cobra.Command, args []string) error {
			res, err := agent.Uninstall(args[0], uninstallScope, "", "")
			if err != nil {
				return renderErr(opts, out, exitcode.New(exitcode.InvalidArgs, err.Error(), ""))
			}
			w := opts.writer(out)
			if opts.JSON || opts.NDJSON {
				return w.PrintJSON(res)
			}
			for _, r := range res {
				w.PrintLine(i18n.T("cli.agent.uninstall.ok", r.Target, r.Scope))
			}
			return nil
		},
	}
	uninstallCmd.Flags().StringVar(&uninstallScope, "scope", "user", i18n.T("cli.agent.flag.scope"))

	var statusScope string
	statusCmd := &cobra.Command{
		Use:   "status",
		Short: i18n.T("cli.agent.status.short"),
		RunE: func(cmd *cobra.Command, args []string) error {
			list, err := agent.InspectStatus(statusScope, "", "")
			if err != nil {
				return renderErr(opts, out, err)
			}
			w := opts.writer(out)
			if opts.JSON || opts.NDJSON {
				return w.PrintJSON(list)
			}
			for _, item := range list {
				w.PrintLine("%-12s scope=%-7s registered=%-5v skill=%-5v path=%s", item.Target, item.Scope, item.Registered, item.SkillInstalled, item.ConfigPath)
			}
			return nil
		},
	}
	statusCmd.Flags().StringVar(&statusScope, "scope", "user", i18n.T("cli.agent.flag.scope"))

	var format string
	var outFile string
	exportCmd := &cobra.Command{
		Use:   "export",
		Short: i18n.T("cli.agent.export.short"),
		RunE: func(cmd *cobra.Command, args []string) error {
			content, err := agent.Export(format, "", opts.Via, opts.Node)
			if err != nil {
				return renderErr(opts, out, exitcode.New(exitcode.InvalidArgs, err.Error(), ""))
			}
			if strings.TrimSpace(outFile) != "" {
				if err := os.WriteFile(outFile, []byte(content), 0o644); err != nil {
					return renderErr(opts, out, err)
				}
				if opts.JSON || opts.NDJSON {
					return opts.writer(out).PrintJSON(map[string]any{"file": outFile, "format": format, "bytes": len(content)})
				}
				opts.writer(out).PrintLine("%s -> %s", format, outFile)
				return nil
			}
			_, err = io.WriteString(out, content)
			return err
		},
	}
	exportCmd.Flags().StringVar(&format, "format", "mcp-json", i18n.T("cli.agent.flag.format"))
	exportCmd.Flags().StringVarP(&outFile, "output", "o", "", i18n.T("cli.agent.flag.output"))

	agentCmd.AddCommand(installCmd, uninstallCmd, statusCmd, exportCmd)
	return agentCmd
}
