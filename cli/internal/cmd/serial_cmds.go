package cmd

import (
	"context"
	"io"
	"os"
	"os/signal"
	"strings"
	"sync"
	"syscall"
	"time"

	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/checksum"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/client"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/exitcode"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/i18n"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/idf"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/serialbridge"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/tui"
	"github.com/mattn/go-isatty"
	"github.com/spf13/cobra"
)

func newEraseCmd(opts *GlobalOptions, out io.Writer) *cobra.Command {
	var all bool
	var partition string
	var offsetStr string
	var sizeStr string
	var force bool

	cmd := &cobra.Command{
		Use:   "erase",
		Short: i18n.T("cli.erase.short"),
		RunE: func(cmd *cobra.Command, args []string) error {
			var offPtr, sizePtr *int64
			if offsetStr != "" && sizeStr != "" {
				off, err := idf.ParseOffset(offsetStr)
				if err != nil {
					return renderErr(opts, out, exitcode.New(exitcode.InvalidArgs, i18n.T("cli.flash.err.bad_offset", offsetStr), ""))
				}
				sz, err := idf.ParseOffset(sizeStr)
				if err != nil {
					return renderErr(opts, out, exitcode.New(exitcode.InvalidArgs, i18n.T("cli.erase.err.bad_size", sizeStr), ""))
				}
				offPtr = &off
				sizePtr = &sz
			} else if !all && partition == "" {
				return renderErr(opts, out, exitcode.New(exitcode.InvalidArgs, i18n.T("cli.erase.err.no_target"), ""))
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
			if _, err := cli.AcquireLease(ctx, devID, 90, force); err != nil {
				return renderErr(opts, out, err)
			}
			defer func() { _ = cli.ReleaseLease(context.Background(), devID) }()

			if err := cli.EraseDevice(ctx, devID, all, partition, offPtr, sizePtr); err != nil {
				return renderErr(opts, out, err)
			}
			if opts.JSON || opts.NDJSON {
				return opts.writer(out).PrintJSON(map[string]any{"erased": true})
			}
			opts.writer(out).PrintLine(i18n.T("cli.erase.done"))
			return nil
		},
	}
	cmd.Flags().BoolVar(&all, "all", false, i18n.T("cli.erase.flag.all"))
	cmd.Flags().StringVar(&partition, "partition", "", i18n.T("cli.erase.flag.partition"))
	cmd.Flags().StringVar(&offsetStr, "offset", "", i18n.T("cli.erase.flag.offset"))
	cmd.Flags().StringVar(&sizeStr, "size", "", i18n.T("cli.erase.flag.size"))
	cmd.Flags().BoolVar(&force, "force", false, i18n.T("cli.erase.flag.force"))
	return cmd
}

func newDumpFlashCmd(opts *GlobalOptions, out io.Writer) *cobra.Command {
	var offsetStr string
	var sizeStr string
	var outFile string
	var force bool

	cmd := &cobra.Command{
		Use:   "dump-flash",
		Short: i18n.T("cli.dump.short"),
		RunE: func(cmd *cobra.Command, args []string) error {
			off, err := idf.ParseOffset(offsetStr)
			if err != nil {
				return renderErr(opts, out, exitcode.New(exitcode.InvalidArgs, i18n.T("cli.flash.err.bad_offset", offsetStr), ""))
			}
			sz, err := idf.ParseOffset(sizeStr)
			if err != nil {
				return renderErr(opts, out, exitcode.New(exitcode.InvalidArgs, i18n.T("cli.erase.err.bad_size", sizeStr), ""))
			}
			if outFile == "" {
				return renderErr(opts, out, exitcode.New(exitcode.InvalidArgs, i18n.T("cli.dump.err.no_output"), ""))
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
			if _, err := cli.AcquireLease(ctx, devID, 90, force); err != nil {
				return renderErr(opts, out, err)
			}
			defer func() { _ = cli.ReleaseLease(context.Background(), devID) }()

			bytes, err := cli.DumpFlash(ctx, devID, off, sz)
			if err != nil {
				return renderErr(opts, out, err)
			}
			if err := os.WriteFile(outFile, bytes, 0o644); err != nil {
				return renderErr(opts, out, err)
			}
			if opts.JSON || opts.NDJSON {
				return opts.writer(out).PrintJSON(map[string]any{"file": outFile, "size": len(bytes)})
			}
			opts.writer(out).PrintLine(i18n.T("cli.dump.done", len(bytes), outFile))
			return nil
		},
	}
	cmd.Flags().StringVar(&offsetStr, "offset", "0x9000", i18n.T("cli.dump.flag.offset"))
	cmd.Flags().StringVar(&sizeStr, "size", "0x6000", i18n.T("cli.dump.flag.size"))
	cmd.Flags().StringVarP(&outFile, "output", "o", "", i18n.T("cli.dump.flag.output"))
	cmd.Flags().BoolVar(&force, "force", false, i18n.T("cli.erase.flag.force"))
	return cmd
}

func newResetCmd(opts *GlobalOptions, out io.Writer) *cobra.Command {
	var mode string
	var force bool
	cmd := &cobra.Command{
		Use:   "reset",
		Short: i18n.T("cli.reset.short"),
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
			if _, err := cli.AcquireLease(ctx, devID, 30, force); err != nil {
				return renderErr(opts, out, err)
			}
			defer func() { _ = cli.ReleaseLease(context.Background(), devID) }()

			if err := cli.ResetDevice(ctx, devID, mode, nil, nil); err != nil {
				return renderErr(opts, out, err)
			}
			if opts.JSON || opts.NDJSON {
				return opts.writer(out).PrintJSON(map[string]any{"ok": true, "mode": mode})
			}
			opts.writer(out).PrintLine(i18n.T("cli.reset.done", mode))
			return nil
		},
	}
	cmd.Flags().StringVar(&mode, "mode", "hard_reset", i18n.T("cli.reset.flag.mode"))
	cmd.Flags().BoolVar(&force, "force", false, i18n.T("cli.erase.flag.force"))
	return cmd
}

func newMonitorCmd(opts *GlobalOptions, out io.Writer) *cobra.Command {
	var baud int
	var untilRegex string
	var maxLines int

	cmd := &cobra.Command{
		Use:   "monitor",
		Short: i18n.T("cli.monitor.short"),
		RunE: func(cmd *cobra.Command, args []string) error {
			ctx, cancel := context.WithTimeout(context.Background(), opts.Timeout+2*time.Second)
			defer cancel()
			cli, _, _, err := opts.connect(ctx)
			if err != nil {
				return renderErr(opts, out, err)
			}
			devID, err := opts.resolveDeviceID(ctx, cli)
			if err != nil {
				return renderErr(opts, out, err)
			}
			w := opts.writer(out)
			res, err := cli.MonitorSerial(ctx, devID, baud, untilRegex, maxLines, opts.Timeout, func(line string) {
				if opts.NDJSON {
					_ = w.PrintJSON(map[string]any{"type": "rx", "line": line})
				} else if !opts.JSON {
					w.PrintLine("%s", line)
				}
			})
			if err != nil {
				return renderErr(opts, out, err)
			}
			if opts.JSON {
				return w.PrintJSON(res)
			}
			return nil
		},
	}
	cmd.Flags().IntVar(&baud, "baud", 115200, i18n.T("cli.monitor.flag.baud"))
	cmd.Flags().StringVar(&untilRegex, "until-regex", "", i18n.T("cli.monitor.flag.until_regex"))
	cmd.Flags().IntVar(&maxLines, "lines", 300, i18n.T("cli.monitor.flag.lines"))
	return cmd
}

func newSendCmd(opts *GlobalOptions, out io.Writer) *cobra.Command {
	var baud int
	var text string
	var hexStr string
	var headerHex string
	var tailHex string
	var crcAlg string
	var expectRegex string

	cmd := &cobra.Command{
		Use:   "send",
		Short: i18n.T("cli.send.short"),
		RunE: func(cmd *cobra.Command, args []string) error {
			var frame []byte
			if headerHex != "" {
				h, err := checksum.ParseHex(headerHex)
				if err != nil {
					return renderErr(opts, out, exitcode.New(exitcode.InvalidArgs, err.Error(), ""))
				}
				frame = append(frame, h...)
			}
			if hexStr != "" {
				p, err := checksum.ParseHex(hexStr)
				if err != nil {
					return renderErr(opts, out, exitcode.New(exitcode.InvalidArgs, err.Error(), ""))
				}
				frame = append(frame, p...)
			} else if text != "" {
				frame = append(frame, []byte(text)...)
			} else {
				return renderErr(opts, out, exitcode.New(exitcode.InvalidArgs, i18n.T("cli.send.err.no_payload"), ""))
			}

			if crcAlg != "" && crcAlg != "none" {
				cBytes, err := checksum.Compute(crcAlg, frame)
				if err != nil {
					return renderErr(opts, out, exitcode.New(exitcode.InvalidArgs, err.Error(), ""))
				}
				frame = append(frame, cBytes...)
			}
			if tailHex != "" {
				t, err := checksum.ParseHex(tailHex)
				if err != nil {
					return renderErr(opts, out, exitcode.New(exitcode.InvalidArgs, err.Error(), ""))
				}
				frame = append(frame, t...)
			}

			ctx, cancel := context.WithTimeout(context.Background(), opts.Timeout+2*time.Second)
			defer cancel()
			cli, _, _, err := opts.connect(ctx)
			if err != nil {
				return renderErr(opts, out, err)
			}
			devID, err := opts.resolveDeviceID(ctx, cli)
			if err != nil {
				return renderErr(opts, out, err)
			}
			res, err := cli.SendAndExpect(ctx, devID, baud, frame, expectRegex, opts.Timeout)
			if err != nil {
				return renderErr(opts, out, err)
			}
			if opts.JSON || opts.NDJSON {
				return opts.writer(out).PrintJSON(res)
			}
			opts.writer(out).PrintLine(i18n.T("cli.send.done", len(frame), res.Reason))
			return nil
		},
	}
	cmd.Flags().IntVar(&baud, "baud", 115200, i18n.T("cli.send.flag.baud"))
	cmd.Flags().StringVar(&text, "text", "", i18n.T("cli.send.flag.text"))
	cmd.Flags().StringVar(&hexStr, "hex", "", i18n.T("cli.send.flag.hex"))
	cmd.Flags().StringVar(&headerHex, "header", "", i18n.T("cli.send.flag.header"))
	cmd.Flags().StringVar(&tailHex, "tail", "", i18n.T("cli.send.flag.tail"))
	cmd.Flags().StringVar(&crcAlg, "crc", "none", i18n.T("cli.send.flag.crc"))
	cmd.Flags().StringVar(&expectRegex, "expect-regex", "", i18n.T("cli.send.flag.expect_regex"))
	return cmd
}

type bridgedSerialSession struct {
	sess   *client.SerialSession
	stop   context.CancelFunc
	onStop func()
}

func (b *bridgedSerialSession) Send(data []byte) error {
	return b.sess.Send(data)
}

func (b *bridgedSerialSession) SetControl(baudRate *int, dtr *bool, rts *bool) error {
	return b.sess.SetControl(baudRate, dtr, rts)
}

func (b *bridgedSerialSession) Close() error {
	b.stop()
	err := b.sess.Close()
	if b.onStop != nil {
		b.onStop()
	}
	return err
}

func newSerialBridgeCmd(opts *GlobalOptions, out io.Writer) *cobra.Command {
	var rfc2217Addr string
	var ptyPath string
	var baud int
	var force bool
	var noTUI bool

	cmd := &cobra.Command{
		Use:   "serial-bridge",
		Short: i18n.T("cli.serial_bridge.short"),
		RunE: func(cmd *cobra.Command, args []string) error {
			rfc2217Addr = strings.TrimSpace(rfc2217Addr)
			ptyPath = strings.TrimSpace(ptyPath)
			if rfc2217Addr == "" && ptyPath == "" {
				rfc2217Addr = "127.0.0.1:4000"
			}

			initCtx, initCancel := context.WithTimeout(context.Background(), opts.Timeout)
			cli, prof, ep, err := opts.connect(initCtx)
			if err != nil {
				initCancel()
				return renderErr(opts, out, err)
			}
			devID, err := opts.resolveDeviceID(initCtx, cli)
			initCancel()
			if err != nil {
				return renderErr(opts, out, err)
			}

			w := opts.writer(out)
			useTUI := !noTUI && !opts.JSON && !opts.NDJSON && !opts.Quiet &&
				isatty.IsTerminal(os.Stdout.Fd()) && isatty.IsTerminal(os.Stdin.Fd())

			opener := func(opCtx context.Context, reqBaud int, onRx func([]byte)) (serialbridge.StreamSession, error) {
				if _, err := cli.AcquireLease(opCtx, devID, 300, force); err != nil {
					return nil, err
				}
				sess, err := cli.OpenSerialSession(opCtx, devID, reqBaud)
				if err != nil {
					_ = cli.ReleaseLease(context.Background(), devID)
					return nil, err
				}
				hbCtx, hbCancel := context.WithCancel(opCtx)
				go func() {
					_ = sess.ReadLoop(hbCtx, onRx)
				}()
				go func() {
					ticker := time.NewTicker(120 * time.Second)
					defer ticker.Stop()
					for {
						select {
						case <-hbCtx.Done():
							return
						case <-ticker.C:
							_ctx, _c := context.WithTimeout(context.Background(), 5*time.Second)
							_, _ = cli.AcquireLease(_ctx, devID, 300, false)
							_c()
						}
					}
				}()
				return &bridgedSerialSession{
					sess: sess,
					stop: hbCancel,
					onStop: func() {
						_ctx, _c := context.WithTimeout(context.Background(), 2*time.Second)
						_ = cli.ReleaseLease(_ctx, devID)
						_c()
					},
				}, nil
			}

			sigCtx, stopSig := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
			defer stopSig()

			var eventCh chan serialbridge.BridgeEvent
			var printMu sync.Mutex
			onEvent := func(ev serialbridge.BridgeEvent) {
				if useTUI {
					select {
					case eventCh <- ev:
					default:
					}
					return
				}
				if ev.Kind == serialbridge.EventTraffic {
					return
				}
				printMu.Lock()
				defer printMu.Unlock()
				if opts.NDJSON {
					_ = w.PrintJSON(ev)
				} else if !opts.Quiet && !opts.JSON && ev.Message != "" {
					w.PrintLine("%s", ev.Message)
				}
			}

			if useTUI {
				eventCh = make(chan serialbridge.BridgeEvent, 128)
			} else if opts.NDJSON {
				_ = w.PrintJSON(serialbridge.BridgeEvent{
					Time:    time.Now(),
					Kind:    serialbridge.EventInfo,
					Message: i18n.T("cli.serial_bridge.connected", prof.Name, ep.Channel, devID),
				})
			} else if !opts.Quiet && !opts.JSON {
				w.PrintLine(i18n.T("cli.serial_bridge.connected", prof.Name, ep.Channel, devID))
				w.PrintLine(i18n.T("cli.serial_bridge.exit_hint"))
			}

			var wg sync.WaitGroup
			errCh := make(chan error, 2)

			if rfc2217Addr != "" {
				srv := &serialbridge.RFC2217Server{
					Addr:        rfc2217Addr,
					DefaultBaud: baud,
					Opener:      opener,
					OnEvent:     onEvent,
				}
				wg.Add(1)
				go func() {
					defer wg.Done()
					if err := srv.ListenAndServe(sigCtx); err != nil {
						errCh <- err
						stopSig()
					}
				}()
			}

			if ptyPath != "" {
				ptyBridge := &serialbridge.PTYBridge{
					LinkPath:    ptyPath,
					DefaultBaud: baud,
					Opener:      opener,
					OnEvent:     onEvent,
				}
				wg.Add(1)
				go func() {
					defer wg.Done()
					if err := ptyBridge.Run(sigCtx); err != nil {
						errCh <- err
						stopSig()
					}
				}()
			}

			if useTUI {
				uiErr := tui.RunSerialBridgeUI(sigCtx, tui.BridgeViewConfig{
					NodeName:    prof.Name,
					Channel:     ep.Channel,
					DeviceID:    devID,
					DefaultBaud: baud,
					RFC2217Addr: rfc2217Addr,
					PTYPath:     ptyPath,
					Cancel:      stopSig,
				}, eventCh)
				stopSig()
				wg.Wait()
				close(errCh)
				for runErr := range errCh {
					if runErr != nil {
						return renderErr(opts, out, runErr)
					}
				}
				if uiErr != nil {
					return renderErr(opts, out, uiErr)
				}
				return nil
			}

			wg.Wait()
			close(errCh)
			for runErr := range errCh {
				if runErr != nil {
					return renderErr(opts, out, runErr)
				}
			}
			return nil
		},
	}

	cmd.Flags().StringVar(&rfc2217Addr, "rfc2217", "", i18n.T("cli.serial_bridge.flag.rfc2217"))
	cmd.Flags().StringVar(&ptyPath, "pty", "", i18n.T("cli.serial_bridge.flag.pty"))
	cmd.Flags().IntVar(&baud, "baud", 115200, i18n.T("cli.serial_bridge.flag.baud"))
	cmd.Flags().BoolVar(&force, "force", false, i18n.T("cli.serial_bridge.flag.force"))
	cmd.Flags().BoolVar(&noTUI, "no-tui", false, i18n.T("cli.serial_bridge.flag.no_tui"))
	return cmd
}
