# ESPBridge Windows 一键验签安装脚本
# 用法: irm https://raw.githubusercontent.com/DaLongZhuaZi/ESP322Android/main/scripts/install.ps1 | iex
$ErrorActionPreference = "Stop"
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

$Repo = if ($env:ESPBRIDGE_REPO) { $env:ESPBRIDGE_REPO } else { "DaLongZhuaZi/ESP322Android" }
$Version = if ($env:ESPBRIDGE_VERSION) { $env:ESPBRIDGE_VERSION } else { "latest" }
$InstallDir = if ($env:ESPBRIDGE_INSTALL_DIR) { $env:ESPBRIDGE_INSTALL_DIR } else { Join-Path $env:LOCALAPPDATA "espbridge\bin" }

if ($env:PROCESSOR_ARCHITECTURE -ne "AMD64" -and $env:PROCESSOR_ARCHITEW6432 -ne "AMD64") {
    Write-Warning "当前架构为 $($env:PROCESSOR_ARCHITECTURE)，将使用 windows-amd64 二进制运行。"
}

$AssetName = "espbridge-windows-amd64.exe"
$ApiUrl = if ($Version -eq "latest") {
    "https://api.github.com/repos/$Repo/releases/latest"
} else {
    $Tag = if ($Version.StartsWith("v")) { $Version } else { "v$Version" }
    "https://api.github.com/repos/$Repo/releases/tags/$Tag"
}

Write-Host ">>> 正在查询发布版本: $ApiUrl" -ForegroundColor Cyan
$Headers = @{ "Accept" = "application/vnd.github+json"; "User-Agent" = "espbridge-installer" }
$Release = Invoke-RestMethod -Uri $ApiUrl -Headers $Headers

$BinAsset = $Release.assets | Where-Object { $_.name -eq $AssetName } | Select-Object -First 1
$SumAsset = $Release.assets | Where-Object { $_.name -eq "SHA256SUMS.txt" } | Select-Object -First 1
if (-not $BinAsset) { throw "Release $($Release.tag_name) 中未找到资产 $AssetName" }
if (-not $SumAsset) { throw "Release $($Release.tag_name) 缺少 SHA256SUMS.txt，中止安装以保障供应链安全" }

$TmpDir = Join-Path ([System.IO.Path]::GetTempPath()) ("espbridge-install-" + [Guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Force -Path $TmpDir | Out-Null

try {
    $TmpSums = Join-Path $TmpDir "SHA256SUMS.txt"
    $TmpBin = Join-Path $TmpDir $AssetName

    Write-Host ">>> 下载校验清单 SHA256SUMS.txt..." -ForegroundColor Cyan
    Invoke-WebRequest -Uri $SumAsset.browser_download_url -OutFile $TmpSums -UseBasicParsing

    $ExpectedHash = $null
    foreach ($Line in (Get-Content $TmpSums)) {
        if ($Line -match "^\s*([0-9a-fA-F]{64})\s+\*?(.+?)\s*$") {
            if ($Matches[2] -eq $AssetName) {
                $ExpectedHash = $Matches[1].ToLowerInvariant()
                break
            }
        }
    }
    if (-not $ExpectedHash) { throw "SHA256SUMS.txt 中未包含 $AssetName 的摘要条目" }

    Write-Host ">>> 下载 $($Release.tag_name) ($AssetName)..." -ForegroundColor Cyan
    Invoke-WebRequest -Uri $BinAsset.browser_download_url -OutFile $TmpBin -UseBasicParsing

    $ActualHash = (Get-FileHash -Path $TmpBin -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($ActualHash -ne $ExpectedHash) {
        throw "SHA-256 校验失败! 期望=$ExpectedHash 实际=$ActualHash"
    }
    Write-Host ">>> SHA-256 校验通过: $ActualHash" -ForegroundColor Green

    New-Item -ItemType Directory -Force -Path $InstallDir | Out-Null
    $TargetExe = Join-Path $InstallDir "espbridge.exe"
    $OldExe = "$TargetExe.old"
    if (Test-Path $OldExe) { Remove-Item -Force $OldExe -ErrorAction SilentlyContinue }
    if (Test-Path $TargetExe) {
        try {
            Move-Item -Force $TargetExe $OldExe
        } catch {
            throw "无法替换正在运行中的 $TargetExe，请关闭后重试。"
        }
    }
    Move-Item -Force $TmpBin $TargetExe

    # 自动将安装目录写入当前用户的 PATH 环境变量（去重）
    $UserPath = [Environment]::GetEnvironmentVariable("Path", "User")
    $Parts = @()
    if ($UserPath) { $Parts = $UserPath -split ';' | Where-Object { $_ -ne '' } }
    if ($Parts -notcontains $InstallDir) {
        $NewUserPath = (($Parts + $InstallDir) -join ';')
        [Environment]::SetEnvironmentVariable("Path", $NewUserPath, "User")
        Write-Host ">>> 已将 $InstallDir 添加到用户 PATH 环境变量" -ForegroundColor Green
    }
    if (($env:PATH -split ';') -notcontains $InstallDir) {
        $env:PATH = "$InstallDir;$env:PATH"
    }

    Write-Host ""
    Write-Host "安装成功! 已安装路径: $TargetExe" -ForegroundColor Green
    Write-Host "常用命令:"
    Write-Host "  espbridge doctor                   # 体检连接、ADB、mDNS 与 USB 权限"
    Write-Host "  espbridge tui                      # 启动交互式桌面终端工作台"
    Write-Host "  espbridge agent install antigravity # 一键注册到 AI Agent MCP"
} finally {
    if (Test-Path $TmpDir) { Remove-Item -Recurse -Force $TmpDir -ErrorAction SilentlyContinue }
}
