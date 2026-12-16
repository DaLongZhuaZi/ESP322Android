package main

import (
	"encoding/json"
	"flag"
	"io"
	"log"
	"net/http"
	"os"
	"os/signal"
	"syscall"

	"github.com/esp32android/toolkit/tunnel-go/pkg/dnsfix"
	"github.com/esp32android/toolkit/tunnel-go/pkg/netif"
	"github.com/esp32android/toolkit/tunnel-go/pkg/tunnelcore"
)

func main() {
	listenAddr := flag.String("listen", "127.0.0.1:48329", "本地 HTTP 控制面监听地址")
	stateDir := flag.String("state", "", "应用内部持久化状态目录")
	targetAddr := flag.String("target", "127.0.0.1:48321", "本地 Ktor Bridge 转发目标地址")
	token := flag.String("token", "", "本地控制面访问令牌 (X-Tunnel-Token)")
	flag.Parse()

	if *stateDir == "" {
		log.Fatal("必须通过 -state 指定可写的应用私有目录")
	}

	dnsfix.InstallDefaultResolver()
	netif.Install()
	ctrl := tunnelcore.NewController(*stateDir, *targetAddr)

	mux := http.NewServeMux()
	authWrap := func(h http.HandlerFunc) http.HandlerFunc {
		return func(w http.ResponseWriter, r *http.Request) {
			if *token != "" && r.Header.Get("X-Tunnel-Token") != *token {
				w.WriteHeader(http.StatusUnauthorized)
				_, _ = w.Write([]byte(`{"error":"unauthorized"}`))
				return
			}
			w.Header().Set("Content-Type", "application/json")
			h(w, r)
		}
	}

	mux.HandleFunc("/status", authWrap(func(w http.ResponseWriter, r *http.Request) {
		_, _ = w.Write([]byte(ctrl.StatusJSON()))
	}))

	mux.HandleFunc("/dns", authWrap(func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPost {
			w.WriteHeader(http.StatusMethodNotAllowed)
			return
		}
		var req struct {
			Servers string `json:"servers"`
		}
		if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
			w.WriteHeader(http.StatusBadRequest)
			_, _ = w.Write([]byte(`{"error":"invalid json"}`))
			return
		}
		ctrl.SetSystemDNS(req.Servers)
		_, _ = w.Write([]byte(`{"ok":true}`))
	}))

	mux.HandleFunc("/interfaces", authWrap(func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPost {
			w.WriteHeader(http.StatusMethodNotAllowed)
			return
		}
		body, err := io.ReadAll(r.Body)
		if err != nil {
			w.WriteHeader(http.StatusBadRequest)
			_, _ = w.Write([]byte(`{"error":"read body failed"}`))
			return
		}
		if err := ctrl.SetNetworkInterfaces(string(body)); err != nil {
			w.WriteHeader(http.StatusBadRequest)
			_ = json.NewEncoder(w).Encode(map[string]string{"error": err.Error()})
			return
		}
		_, _ = w.Write([]byte(`{"ok":true}`))
	}))

	mux.HandleFunc("/tailnet/start", authWrap(func(w http.ResponseWriter, r *http.Request) {
		body, _ := io.ReadAll(r.Body)
		if err := ctrl.StartTailnet(string(body)); err != nil {
			w.WriteHeader(http.StatusBadRequest)
			_ = json.NewEncoder(w).Encode(map[string]string{"error": err.Error()})
			return
		}
		_, _ = w.Write([]byte(`{"ok":true}`))
	}))

	mux.HandleFunc("/tailnet/stop", authWrap(func(w http.ResponseWriter, r *http.Request) {
		_ = ctrl.StopTailnet()
		_, _ = w.Write([]byte(`{"ok":true}`))
	}))

	mux.HandleFunc("/ssh/start", authWrap(func(w http.ResponseWriter, r *http.Request) {
		body, _ := io.ReadAll(r.Body)
		if err := ctrl.StartReverseSSH(string(body)); err != nil {
			w.WriteHeader(http.StatusBadRequest)
			_ = json.NewEncoder(w).Encode(map[string]string{"error": err.Error()})
			return
		}
		_, _ = w.Write([]byte(`{"ok":true}`))
	}))

	mux.HandleFunc("/ssh/stop", authWrap(func(w http.ResponseWriter, r *http.Request) {
		_ = ctrl.StopReverseSSH()
		_, _ = w.Write([]byte(`{"ok":true}`))
	}))

	mux.HandleFunc("/stop-all", authWrap(func(w http.ResponseWriter, r *http.Request) {
		_ = ctrl.StopAll()
		_, _ = w.Write([]byte(`{"ok":true}`))
	}))

	srv := &http.Server{
		Addr:    *listenAddr,
		Handler: mux,
	}

	go func() {
		sigCh := make(chan os.Signal, 1)
		signal.Notify(sigCh, syscall.SIGINT, syscall.SIGTERM)
		<-sigCh
		_ = ctrl.StopAll()
		_ = srv.Close()
	}()

	log.Printf("tunneld listening on %s -> target %s", *listenAddr, *targetAddr)
	if err := srv.ListenAndServe(); err != nil && err != http.ErrServerClosed {
		log.Fatalf("tunneld 退出: %v", err)
	}
}
