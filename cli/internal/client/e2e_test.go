package client

import (
	"context"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/checksum"
	"github.com/DaLongZhuaZi/ESP322Android/cli/internal/exitcode"
	"github.com/gorilla/websocket"
)

func TestTLSBridgeEndToEndFlow(t *testing.T) {
	blobs := make(map[string][]byte)
	const validPairCode = "pair_secret_123"
	const issuedToken = "esp_tok_test_999"
	leasedBy := ""

	upgrader := websocket.Upgrader{}
	mux := http.NewServeMux()

	mux.HandleFunc("/v1/pair/exchange", func(w http.ResponseWriter, r *http.Request) {
		var req PairExchangeRequest
		_ = json.NewDecoder(r.Body).Decode(&req)
		if req.PairCode != validPairCode {
			w.WriteHeader(http.StatusUnauthorized)
			_ = json.NewEncoder(w).Encode(APIError{Code: "UNAUTHORIZED", Message: "invalid code"})
			return
		}
		_ = json.NewEncoder(w).Encode(PairExchangeResponse{
			ClientID: "cli-1",
			Token:    issuedToken,
			Scope:    "full-control",
			NodeID:   "node-1",
			NodeName: "Pixel8",
		})
	})

	requireAuth := func(r *http.Request) bool {
		return r.Header.Get("Authorization") == "Bearer "+issuedToken
	}

	mux.HandleFunc("/v1/devices", func(w http.ResponseWriter, r *http.Request) {
		if !requireAuth(r) {
			w.WriteHeader(http.StatusUnauthorized)
			return
		}
		prod := "ESP32-S3"
		_ = json.NewEncoder(w).Encode([]DeviceInfo{{
			DeviceID: 1, VendorID: 0x303A, ProductID: 0x1001,
			VendorIDHex: "0x303A", ProductIDHex: "0x1001",
			ProductName: &prod, DriverName: "CdcAcmSerialDriver", HasPermission: true, IsConnected: true,
		}})
	})

	mux.HandleFunc("/v1/devices/1/lease", func(w http.ResponseWriter, r *http.Request) {
		if !requireAuth(r) {
			w.WriteHeader(http.StatusUnauthorized)
			return
		}
		if r.Method == http.MethodDelete {
			leasedBy = ""
			_ = json.NewEncoder(w).Encode(map[string]bool{"released": true})
			return
		}
		var body struct {
			Force bool `json:"force"`
		}
		_ = json.NewDecoder(r.Body).Decode(&body)
		if leasedBy != "" && leasedBy != "cli-1" && !body.Force {
			w.WriteHeader(http.StatusConflict)
			_ = json.NewEncoder(w).Encode(APIError{Code: "DEVICE_LOCKED", Message: "locked by other"})
			return
		}
		leasedBy = "cli-1"
		_ = json.NewEncoder(w).Encode(LeaseResponse{DeviceID: 1, OwnerClientID: "cli-1", OwnerName: "pc", ExpiresAtMs: time.Now().Add(time.Minute).UnixMilli()})
	})

	mux.HandleFunc("/v1/blobs/", func(w http.ResponseWriter, r *http.Request) {
		if !requireAuth(r) {
			w.WriteHeader(http.StatusUnauthorized)
			return
		}
		sha := strings.TrimPrefix(r.URL.Path, "/v1/blobs/")
		switch r.Method {
		case http.MethodHead:
			if _, ok := blobs[sha]; ok {
				w.WriteHeader(http.StatusOK)
			} else {
				w.WriteHeader(http.StatusNotFound)
			}
		case http.MethodPut:
			var buf [4096]byte
			n, _ := r.Body.Read(buf[:])
			blobs[sha] = append([]byte(nil), buf[:n]...)
			w.WriteHeader(http.StatusCreated)
		}
	})

	mux.HandleFunc("/v1/devices/1/flash", func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusAccepted)
		_ = json.NewEncoder(w).Encode(map[string]string{"jobId": "job-42"})
	})

	mux.HandleFunc("/v1/jobs/job-42/events", func(w http.ResponseWriter, r *http.Request) {
		conn, err := upgrader.Upgrade(w, r, nil)
		if err != nil {
			return
		}
		defer conn.Close()
		_ = conn.WriteJSON(FlashJobStatus{JobID: "job-42", Phase: "FLASHING", ProgressPercent: 50, Done: false})
		_ = conn.WriteJSON(FlashJobStatus{JobID: "job-42", Phase: "SUCCESS", ProgressPercent: 100, Done: true, Success: true})
	})

	mux.HandleFunc("/v1/devices/1/serial", func(w http.ResponseWriter, r *http.Request) {
		conn, err := upgrader.Upgrade(w, r, nil)
		if err != nil {
			return
		}
		defer conn.Close()
		_ = conn.WriteJSON(SerialWsFrame{
			Type:       "rx",
			DataBase64: base64.StdEncoding.EncodeToString([]byte("boot...\nWiFi connected\n")),
		})
		for {
			var in SerialWsFrame
			if err := conn.ReadJSON(&in); err != nil {
				return
			}
			if in.Type == "tx" {
				_ = conn.WriteJSON(SerialWsFrame{
					Type:       "rx",
					DataBase64: base64.StdEncoding.EncodeToString([]byte("ACK:OK\n")),
				})
			}
		}
	})

	srv := httptest.NewTLSServer(mux)
	defer srv.Close()

	certSum := sha256.Sum256(srv.Certificate().Raw)
	certHex := hex.EncodeToString(certSum[:])
	ctx := context.Background()

	// 1. 错误指纹必须拒绝连接
	badPinClient := New(srv.URL, "", strings.Repeat("0", 64), 5*time.Second)
	if _, err := badPinClient.PairExchange(ctx, PairExchangeRequest{PairCode: validPairCode}); err == nil {
		t.Fatal("错误证书指纹应当拒绝 TLS 连接")
	}

	// 2. 正确指纹配对换 Token
	cli := New(srv.URL, "", certHex, 5*time.Second)
	pairResp, err := cli.PairExchange(ctx, PairExchangeRequest{PairCode: validPairCode, ClientName: "test-pc"})
	if err != nil {
		t.Fatalf("配对失败: %v", err)
	}
	cli.Token = pairResp.Token

	// 3. 验证 409 租约冲突精准映射为 ExitCode 21 (DeviceLocked)
	leasedBy = "other-agent"
	_, err = cli.AcquireLease(ctx, 1, 60, false)
	var coded *exitcode.CodedError
	if !errors.As(err, &coded) || coded.Code != exitcode.DeviceLocked {
		t.Fatalf("期望 ExitCode=21, 实际=%v", err)
	}
	if _, err := cli.AcquireLease(ctx, 1, 60, true); err != nil {
		t.Fatalf("force 抢占租约失败: %v", err)
	}

	// 4. Store-and-Flash 去重秒传与事件流
	fw := []byte("fake-esp32s3-firmware-image")
	sha1, hit1, err := cli.UploadBlobIfNeeded(ctx, fw)
	if err != nil || hit1 {
		t.Fatalf("首次上传期望 hit=false, err=%v, hit=%v", err, hit1)
	}
	sha2, hit2, err := cli.UploadBlobIfNeeded(ctx, fw)
	if err != nil || !hit2 || sha1 != sha2 {
		t.Fatalf("二次上传期望秒传命中 hit=true, err=%v", err)
	}

	jobID, err := cli.StartFlashJob(ctx, 1, FlashJobRequest{
		Regions: []FlashRegionRef{{Offset: 0x10000, SHA256: sha1, Label: "app.bin"}},
	})
	if err != nil {
		t.Fatalf("发起刷写失败: %v", err)
	}
	finalSt, err := cli.StreamJobEvents(ctx, jobID, nil)
	if err != nil || !finalSt.Success {
		t.Fatalf("期望刷写成功，实际 err=%v, st=%+v", err, finalSt)
	}

	// 5. Monitor 与 SendAndExpect 闭环
	mon, err := cli.MonitorSerial(ctx, 1, 115200, "WiFi connected", 50, 2*time.Second, nil)
	if err != nil || !mon.Matched {
		t.Fatalf("Monitor 正则命中失败: err=%v, mon=%+v", err, mon)
	}

	frame, _ := checksum.ParseHex("AA 55 01 02")
	crc, _ := checksum.Compute("crc16-modbus", frame)
	sendRes, err := cli.SendAndExpect(ctx, 1, 115200, append(frame, crc...), "ACK:OK", 2*time.Second)
	if err != nil || !sendRes.Matched {
		t.Fatalf("SendAndExpect 闭环失败: err=%v, res=%+v", err, sendRes)
	}
}
