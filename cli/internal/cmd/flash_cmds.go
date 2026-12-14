package cmd

import (
	"context"
	"io"
	"os"
	"path/filepath"
	"strings"

	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/client"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/exitcode"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/i18n"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/idf"
	"github.com/spf13/cobra"
)

func newDevicesCmd(opts *GlobalOptions, out io.Writer) *cobra.Command {
	return &cobra.Command{
		Use:   "devices",
		Short: i18n.T("cli.devices.short"),
		RunE: func(cmd *cobra.Command, args []string) error {
			ctx, cancel := context.WithTimeout(context.Background(), opts.Timeout)
			defer cancel()
			cli, _, _, err := opts.connect(ctx)
			if err != nil {
				return renderErr(opts, out, err)
			}
			devs, err := cli.ListDevices(ctx)
			if err != nil {
				return renderErr(opts, out, err)
			}
			w := opts.writer(out)
			if opts.JSON || opts.NDJSON {
				return w.PrintJSON(devs)
			}
			for _, d := range devs {
				name := d.DriverName
				if d.ProductName != nil && *d.ProductName != "" {
					name = *d.ProductName
				}
				w.PrintLine(i18n.T("cli.devices.line", d.DeviceID, d.VendorIDHex, d.ProductIDHex, name, d.HasPermission, d.IsConnected))
			}
			return nil
		},
	}
}

func newInfoCmd(opts *GlobalOptions, out io.Writer) *cobra.Command {
	var force bool
	cmd := &cobra.Command{
		Use:   "info",
		Short: i18n.T("cli.info.short"),
		RunE: func(cmd *cobra.Command, args []string) error {
			ctx, cancel := context.WithTimeout(context.Background(), opts.Timeout)
			defer cancel()
			cli, _, _, err := opts.connect(ctx)
			if err != nil {
				return renderErr(opts, out, err)
			}
			devID, err := opts.resolveDeviceID(ctx, cli)
			if err != nil {
				return renderErr(opts, out, err)
			}
			if _, err := cli.AcquireLease(ctx, devID, 60, force); err != nil {
				return renderErr(opts, out, err)
			}
			defer func() { _ = cli.ReleaseLease(context.Background(), devID) }()

			probe, err := cli.ProbeDevice(ctx, devID)
			if err != nil {
				return renderErr(opts, out, err)
			}
			if opts.JSON || opts.NDJSON {
				return opts.writer(out).PrintJSON(probe)
			}
			opts.writer(out).PrintLine(i18n.T("cli.info.line", probe.Chip, probe.Architecture, probe.InStubMode))
			return nil
		},
	}
	cmd.Flags().BoolVar(&force, "force", false, i18n.T("cli.info.flag.force"))
	return cmd
}

func newPartitionsCmd(opts *GlobalOptions, out io.Writer) *cobra.Command {
	var force bool
	cmd := &cobra.Command{
		Use:   "partitions",
		Short: i18n.T("cli.partitions.short"),
		RunE: func(cmd *cobra.Command, args []string) error {
			ctx, cancel := context.WithTimeout(context.Background(), opts.Timeout)
			defer cancel()
			cli, _, _, err := opts.connect(ctx)
			if err != nil {
				return renderErr(opts, out, err)
			}
			devID, err := opts.resolveDeviceID(ctx, cli)
			if err != nil {
				return renderErr(opts, out, err)
			}
			if _, err := cli.AcquireLease(ctx, devID, 60, force); err != nil {
				return renderErr(opts, out, err)
			}
			defer func() { _ = cli.ReleaseLease(context.Background(), devID) }()

			parts, err := cli.ReadPartitions(ctx, devID)
			if err != nil {
				return renderErr(opts, out, err)
			}
			if opts.JSON || opts.NDJSON {
				return opts.writer(out).PrintJSON(parts)
			}
			for _, p := range parts {
				opts.writer(out).PrintLine("%-14s %s/%-8s 0x%06X  %d KB", p.Label, p.TypeName, p.SubtypeName, p.Offset, p.Size/1024)
			}
			return nil
		},
	}
	cmd.Flags().BoolVar(&force, "force", false, i18n.T("cli.partitions.flag.force"))
	return cmd
}

func newFlashCmd(opts *GlobalOptions, out io.Writer) *cobra.Command {
	var idfBuild string
	var baud int
	var flashMode string
	var flashFreq string
	var flashSize string
	var before string
	var after string
	var noStub bool
	var noCompress bool
	var verify bool
	var eraseAll bool
	var force bool

	cmd := &cobra.Command{
		Use:   "flash [--idf-build <dir> | <offset> <file>...]",
		Short: i18n.T("cli.flash.short"),
		RunE: func(cmd *cobra.Command, args []string) error {
			var regions []idf.FlashFile
			var resolvedMode, resolvedFreq, resolvedSize, resolvedBefore, resolvedAfter string
			resolvedMode, resolvedFreq, resolvedSize = flashMode, flashFreq, flashSize
			resolvedBefore, resolvedAfter = before, after
			useStub := !noStub

			if strings.TrimSpace(idfBuild) != "" {
				m, err := idf.ParseBuildDir(idfBuild)
				if err != nil {
					return renderErr(opts, out, exitcode.New(exitcode.InvalidArgs, err.Error(), ""))
				}
				regions = m.Files
				if !cmd.Flags().Changed("flash-mode") && m.Settings.FlashMode != "" {
					resolvedMode = m.Settings.FlashMode
				}
				if !cmd.Flags().Changed("flash-freq") && m.Settings.FlashFreq != "" {
					resolvedFreq = m.Settings.FlashFreq
				}
				if !cmd.Flags().Changed("flash-size") && m.Settings.FlashSize != "" {
					resolvedSize = m.Settings.FlashSize
				}
				if !cmd.Flags().Changed("before") && m.Extra.Before != "" {
					resolvedBefore = m.Extra.Before
				}
				if !cmd.Flags().Changed("after") && m.Extra.After != "" {
					resolvedAfter = m.Extra.After
				}
				if !cmd.Flags().Changed("no-stub") && m.Extra.Stub != nil {
					useStub = *m.Extra.Stub
				}
			} else {
				if len(args) == 0 || len(args)%2 != 0 {
					return renderErr(opts, out, exitcode.New(exitcode.InvalidArgs, i18n.T("cli.flash.err.no_files"), ""))
				}
				for i := 0; i < len(args); i += 2 {
					off, err := idf.ParseOffset(args[i])
					if err != nil {
						return renderErr(opts, out, exitcode.New(exitcode.InvalidArgs, i18n.T("cli.flash.err.bad_offset", args[i]), ""))
					}
					regions = append(regions, idf.FlashFile{
						Offset: off,
						Path:   args[i+1],
						Label:  filepath.Base(args[i+1]),
					})
				}
			}

			ctx, cancel := context.WithTimeout(context.Background(), opts.Timeout)
			defer cancel()
			cli, _, _, err := opts.connect(ctx)
			if err != nil {
				return renderErr(opts, out, err)
			}
			devID, err := opts.resolveDeviceID(ctx, cli)
			if err != nil {
				return renderErr(opts, out, err)
			}
			if _, err := cli.AcquireLease(ctx, devID, 180, force); err != nil {
				return renderErr(opts, out, err)
			}
			defer func() { _ = cli.ReleaseLease(context.Background(), devID) }()

			w := opts.writer(out)
			var refs []client.FlashRegionRef
			for _, r := range regions {
				raw, err := os.ReadFile(r.Path)
				if err != nil {
					return renderErr(opts, out, exitcode.New(exitcode.InvalidArgs, i18n.T("cli.flash.err.read_file", err.Error()), ""))
				}
				sha, hit, err := cli.UploadBlobIfNeeded(ctx, raw)
				if err != nil {
					return renderErr(opts, out, err)
				}
				if opts.NDJSON {
					_ = w.PrintJSON(map[string]any{"event": "blob_ready", "label": r.Label, "sha256": sha, "cacheHit": hit})
				} else if !opts.JSON {
					w.PrintLine(i18n.T("cli.flash.blob_ready", r.Label, r.Offset, len(raw), hit))
				}
				refs = append(refs, client.FlashRegionRef{Offset: r.Offset, SHA256: sha, Label: r.Label})
			}

			jobID, err := cli.StartFlashJob(ctx, devID, client.FlashJobRequest{
				Regions: refs,
				Options: client.FlashOptions{
					BaudRate:    baud,
					FlashMode:   strings.ToUpper(resolvedMode),
					FlashFreq:   mapFreqEnum(resolvedFreq),
					FlashSize:   resolvedSize,
					BeforeReset: strings.ToUpper(resolvedBefore),
					AfterReset:  strings.ToUpper(resolvedAfter),
					UseStub:     useStub,
					Compress:    !noCompress,
					VerifyMD5:   verify,
					EraseAll:    eraseAll,
				},
			})
			if err != nil {
				return renderErr(opts, out, err)
			}

			finalSt, err := cli.StreamJobEvents(ctx, jobID, func(st client.FlashJobStatus) {
				if opts.NDJSON {
					_ = w.PrintJSON(st)
				} else if !opts.JSON && !opts.Quiet {
					w.PrintLine("[%s] %.1f%% %s", st.Phase, st.ProgressPercent, st.Message)
				}
			})
			if err != nil {
				return renderErr(opts, out, err)
			}
			if opts.JSON {
				return w.PrintJSON(finalSt)
			}
			return nil
		},
	}

	cmd.Flags().StringVar(&idfBuild, "idf-build", "", i18n.T("cli.flash.flag.idf_build"))
	cmd.Flags().IntVar(&baud, "baud", 921600, i18n.T("cli.flash.flag.baud"))
	cmd.Flags().StringVar(&flashMode, "flash-mode", "keep", i18n.T("cli.flash.flag.flash_mode"))
	cmd.Flags().StringVar(&flashFreq, "flash-freq", "keep", i18n.T("cli.flash.flag.flash_freq"))
	cmd.Flags().StringVar(&flashSize, "flash-size", "detect", i18n.T("cli.flash.flag.flash_size"))
	cmd.Flags().StringVar(&before, "before", "default_reset", i18n.T("cli.flash.flag.before"))
	cmd.Flags().StringVar(&after, "after", "hard_reset", i18n.T("cli.flash.flag.after"))
	cmd.Flags().BoolVar(&noStub, "no-stub", false, i18n.T("cli.flash.flag.no_stub"))
	cmd.Flags().BoolVar(&noCompress, "no-compress", false, i18n.T("cli.flash.flag.no_compress"))
	cmd.Flags().BoolVar(&verify, "verify", true, i18n.T("cli.flash.flag.verify"))
	cmd.Flags().BoolVar(&eraseAll, "erase-all", false, i18n.T("cli.flash.flag.erase_all"))
	cmd.Flags().BoolVar(&force, "force", false, i18n.T("cli.flash.flag.force"))
	return cmd
}

func mapFreqEnum(raw string) string {
	switch strings.ToLower(strings.TrimSpace(raw)) {
	case "80m":
		return "FREQ_80M"
	case "40m":
		return "FREQ_40M"
	case "26m":
		return "FREQ_26M"
	case "20m":
		return "FREQ_20M"
	default:
		return "KEEP"
	}
}
