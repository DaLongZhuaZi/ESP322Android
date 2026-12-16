$ErrorActionPreference = "Stop"

$root = Split-Path -Parent $PSScriptRoot
$jniDir = Join-Path $root "android\app\src\main\jniLibs\arm64-v8a"
New-Item -ItemType Directory -Force -Path $jniDir | Out-Null

Write-Output "=== 编译 tunneld (linux/arm64) ==="
Push-Location (Join-Path $root "tunnel-go")
$goTmp = Join-Path $root ".tmp-go-build"
New-Item -ItemType Directory -Force -Path $goTmp | Out-Null
try {
    $env:GOTMPDIR = $goTmp
    $env:GOOS = "linux"
    $env:GOARCH = "arm64"
    $env:CGO_ENABLED = "0"
    go build -trimpath -ldflags="-s -w" -o (Join-Path $jniDir "libtunneld.so") ./cmd/tunneld
    if ($LASTEXITCODE -ne 0) { throw "编译 libtunneld.so 失败" }
} finally {
    Remove-Item Env:GOTMPDIR, Env:GOOS, Env:GOARCH, Env:CGO_ENABLED -ErrorAction SilentlyContinue
    Remove-Item -Recurse -Force $goTmp -ErrorAction SilentlyContinue
    Pop-Location
}

Write-Output "=== 编译 espbridge CLI (linux/arm64) 供离线分发 ==="
Push-Location (Join-Path $root "cli")
try {
    $env:GOOS = "linux"
    $env:GOARCH = "arm64"
    $env:CGO_ENABLED = "0"
    go build -trimpath -ldflags="-s -w" -o (Join-Path $jniDir "libespbridge.so") ./cmd/espbridge
    if ($LASTEXITCODE -ne 0) { throw "编译 libespbridge.so 失败" }
} finally {
    Remove-Item Env:GOOS, Env:GOARCH, Env:CGO_ENABLED -ErrorAction SilentlyContinue
    Pop-Location
}

$cfTarget = Join-Path $jniDir "libcloudflared.so"
$cfBuildDir = Join-Path $env:TEMP "cloudflared-android-build"
if ($args -contains "-RebuildCloudflared" -or -not (Test-Path $cfTarget)) {
    Write-Output "=== 从官方源码交叉编译带 Android DNS 修复的 cloudflared (linux/arm64) ==="
    if (Test-Path $cfBuildDir) { Remove-Item -Recurse -Force $cfBuildDir }
    git clone --depth 1 https://github.com/cloudflare/cloudflared.git $cfBuildDir
    if ($LASTEXITCODE -ne 0) { throw "git clone cloudflared 失败" }

    $patchFile = Join-Path $cfBuildDir "cmd\cloudflared\android_dns_init.go"
@'
package main

import (
	"context"
	"net"
	"os"
	"strings"
	"time"
)

func init() {
	raw := strings.TrimSpace(os.Getenv("ESPBRIDGE_DNS_SERVERS"))
	if raw == "" {
		raw = "223.5.5.5,1.1.1.1,8.8.8.8"
	}
	var servers []string
	for _, part := range strings.Split(raw, ",") {
		s := strings.TrimSpace(part)
		if s == "" {
			continue
		}
		if _, _, err := net.SplitHostPort(s); err != nil {
			s = net.JoinHostPort(s, "53")
		}
		servers = append(servers, s)
	}
	if len(servers) == 0 {
		servers = []string{"223.5.5.5:53", "1.1.1.1:53", "8.8.8.8:53"}
	}

	net.DefaultResolver = &net.Resolver{
		PreferGo: true,
		Dial: func(ctx context.Context, network, _ string) (net.Conn, error) {
			var lastErr error
			dialer := &net.Dialer{Timeout: 3 * time.Second}
			for _, srv := range servers {
				conn, err := dialer.DialContext(ctx, network, srv)
				if err == nil {
					return conn, nil
				}
				lastErr = err
			}
			return nil, lastErr
		},
	}
}
'@ | Set-Content -Path $patchFile -Encoding UTF8

    Push-Location $cfBuildDir
    $env:GOOS = "linux"
    $env:GOARCH = "arm64"
    $env:CGO_ENABLED = "0"
    go build -trimpath -ldflags="-s -w" -o $cfTarget ./cmd/cloudflared
    $code = $LASTEXITCODE
    Remove-Item Env:GOOS, Env:GOARCH, Env:CGO_ENABLED -ErrorAction SilentlyContinue
    Pop-Location
    if ($code -ne 0) { throw "编译 libcloudflared.so 失败" }
}

Get-ChildItem $jniDir | Select-Object Name, Length
