package updater

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"testing"
)

func TestCompareSemver(t *testing.T) {
	if CompareSemver("0.3.0-alpha", "0.3.0") >= 0 {
		t.Fatalf("正式版 0.3.0 应大于 0.3.0-alpha")
	}
	if CompareSemver("0.3.0-alpha", "0.4.0-alpha") >= 0 {
		t.Fatalf("0.4.0-alpha 应大于 0.3.0-alpha")
	}
	if CompareSemver("v0.3.0-alpha", "0.3.0-alpha") != 0 {
		t.Fatalf("带 v 前缀同版本应相等")
	}
}

func TestCheckLatestAndApplyUpdateWithChecksumGuard(t *testing.T) {
	newPayload := []byte("MOCK_NEW_ESPBRIDGE_BINARY_V040")
	sum := sha256.Sum256(newPayload)
	validSumHex := hex.EncodeToString(sum[:])
	assetName := ExpectedAssetName(runtime.GOOS, runtime.GOARCH)

	serveCorruptHash := false
	var srv *httptest.Server
	srv = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/latest":
			_ = json.NewEncoder(w).Encode(map[string]any{
				"tag_name": "v0.4.0",
				"html_url": "https://example.com/releases/v0.4.0",
				"body":     "Mock release notes",
				"assets": []map[string]string{
					{"name": assetName, "browser_download_url": srv.URL + "/bin"},
					{"name": "SHA256SUMS.txt", "browser_download_url": srv.URL + "/sums"},
				},
			})
		case "/bin":
			_, _ = w.Write(newPayload)
		case "/sums":
			h := validSumHex
			if serveCorruptHash {
				h = strings.Repeat("0", 64)
			}
			_, _ = fmt.Fprintf(w, "%s  %s\n", h, assetName)
		default:
			http.NotFound(w, r)
		}
	}))
	defer srv.Close()

	ctx := context.Background()
	info, err := CheckLatest(ctx, srv.Client(), "0.3.0-alpha", srv.URL+"/latest")
	if err != nil {
		t.Fatalf("CheckLatest 失败: %v", err)
	}
	if !info.HasUpdate || info.LatestVersion != "0.4.0" || info.DownloadURL == "" {
		t.Fatalf("UpdateInfo 异常: %+v", info)
	}

	exePath := filepath.Join(t.TempDir(), "espbridge_test.exe")
	if err := os.WriteFile(exePath, []byte("OLD_BINARY"), 0o755); err != nil {
		t.Fatal(err)
	}

	// 1. 哈希篡改时应拒绝替换
	serveCorruptHash = true
	if _, err := ApplyUpdate(ctx, srv.Client(), info, exePath); err == nil {
		t.Fatalf("SHA-256 不匹配时必须中止更新")
	}

	// 2. 正常校验替换成功
	serveCorruptHash = false
	gotHash, err := ApplyUpdate(ctx, srv.Client(), info, exePath)
	if err != nil {
		t.Fatalf("ApplyUpdate 失败: %v", err)
	}
	if gotHash != validSumHex {
		t.Fatalf("期望 hash=%s, 实际=%s", validSumHex, gotHash)
	}
	updated, err := os.ReadFile(exePath)
	if err != nil || string(updated) != string(newPayload) {
		t.Fatalf("替换后的文件内容异常: got=%q err=%v", string(updated), err)
	}
}
