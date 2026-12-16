$ErrorActionPreference = "Stop"

$root = Split-Path -Parent $PSScriptRoot
$distDir = Join-Path $root "dist"

if (-not $env:JAVA_HOME) {
    $candidates = @(
        "F:\AndroidStudio\jbr",
        "$env:ProgramFiles\Android\Android Studio\jbr",
        "$env:LOCALAPPDATA\Programs\Android Studio\jbr"
    )
    foreach ($c in $candidates) {
        if (Test-Path (Join-Path $c "bin\java.exe")) {
            $env:JAVA_HOME = $c
            $env:PATH = (Join-Path $c "bin") + ";" + $env:PATH
            break
        }
    }
}

if (Test-Path $distDir) {
    Remove-Item -Recurse -Force $distDir
}
New-Item -ItemType Directory -Force -Path $distDir | Out-Null

# 1. 确保 Android 内置隧道二进制就绪
$tunnelBin = Join-Path $root "android\app\src\main\jniLibs\arm64-v8a\libtunneld.so"
$cfBin = Join-Path $root "android\app\src\main\jniLibs\arm64-v8a\libcloudflared.so"
if (-not (Test-Path $tunnelBin) -or -not (Test-Path $cfBin)) {
    Write-Output ">>> 检测到缺失嵌入式隧道二进制，正在自动构建与拉取..."
    & (Join-Path $PSScriptRoot "build_tunnel_bins.ps1")
}

# 2. 交叉编译桌面端 espbridge CLI（Windows / Linux / macOS 共 5 个平台目标）
Write-Output ">>> 编译跨平台 espbridge CLI..."
Push-Location (Join-Path $root "cli")
$targets = @(
    @{ goos = "windows"; goarch = "amd64"; out = "espbridge-windows-amd64.exe" },
    @{ goos = "linux";   goarch = "amd64"; out = "espbridge-linux-amd64" },
    @{ goos = "linux";   goarch = "arm64"; out = "espbridge-linux-arm64" },
    @{ goos = "darwin";  goarch = "amd64"; out = "espbridge-darwin-amd64" },
    @{ goos = "darwin";  goarch = "arm64"; out = "espbridge-darwin-arm64" }
)
foreach ($t in $targets) {
    $env:GOOS = $t.goos
    $env:GOARCH = $t.goarch
    $env:CGO_ENABLED = "0"
    $outPath = Join-Path $distDir $t.out
    Write-Output "    -> $($t.out)"
    go build -trimpath -ldflags="-s -w" -o $outPath ./cmd/espbridge
    if ($LASTEXITCODE -ne 0) { throw "编译 $($t.out) 失败" }
}
Remove-Item Env:GOOS, Env:GOARCH, Env:CGO_ENABLED -ErrorAction SilentlyContinue
Pop-Location

# 同步 linux/arm64 CLI 二进制到 Android jniLibs 以供离线 /v1/cli/binary 分发
$jniDir = Join-Path $root "android\app\src\main\jniLibs\arm64-v8a"
New-Item -ItemType Directory -Force -Path $jniDir | Out-Null
Copy-Item -Force (Join-Path $distDir "espbridge-linux-arm64") (Join-Path $jniDir "libespbridge.so")

# 3. 编译 Android Debug APK
Write-Output ">>> 编译 Android Debug APK..."
Push-Location (Join-Path $root "android")
& .\gradlew.bat :app:assembleDebug --no-daemon
if ($LASTEXITCODE -ne 0) { throw "Android APK 构建失败" }
$apkSrc = Join-Path $root "android\app\build\outputs\apk\debug\app-debug.apk"
Copy-Item -Force $apkSrc (Join-Path $distDir "esp32-toolkit-debug.apk")
Pop-Location

# 4. 生成 UTF-8 无 BOM SHA256SUMS.txt
Write-Output ">>> 生成 SHA-256 校验清单..."
$sumLines = Get-ChildItem $distDir -File | Sort-Object Name | ForEach-Object {
    $hash = (Get-FileHash -Path $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
    "$hash  $($_.Name)"
}
[System.IO.File]::WriteAllLines((Join-Path $distDir "SHA256SUMS.txt"), $sumLines, (New-Object System.Text.UTF8Encoding($false)))

Write-Output "=== 构建完成，产物位于 $distDir ==="
Get-ChildItem $distDir | Select-Object Name, Length
