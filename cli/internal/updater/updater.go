// Package updater 提供基于 Release API 与 SHA256SUMS.txt 验签的桌面端自更新能力。
package updater

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
	"time"
)

// DefaultReleaseAPIURL 为官方 GitHub Releases 最新版本检查接口（支持环境变量 ESPBRIDGE_UPDATE_API 覆盖）。
const DefaultReleaseAPIURL = "https://api.github.com/repos/DaLongZhuaZi/ESP322Android/releases/latest"

type ReleaseAsset struct {
	Name        string `json:"name"`
	DownloadURL string `json:"browser_download_url"`
}

type githubRelease struct {
	TagName string         `json:"tag_name"`
	HTMLURL string         `json:"html_url"`
	Body    string         `json:"body"`
	Assets  []ReleaseAsset `json:"assets"`
}

type UpdateInfo struct {
	CurrentVersion string `json:"currentVersion"`
	LatestVersion  string `json:"latestVersion"`
	HasUpdate      bool   `json:"hasUpdate"`
	AssetName      string `json:"assetName,omitempty"`
	DownloadURL    string `json:"downloadUrl,omitempty"`
	ChecksumsURL   string `json:"checksumsUrl,omitempty"`
	ReleaseURL     string `json:"releaseUrl,omitempty"`
	Notes          string `json:"notes,omitempty"`
}

// ExpectedAssetName 返回当前操作系统与架构对应的发布二进制名称。
func ExpectedAssetName(goos, goarch string) string {
	ext := ""
	if goos == "windows" {
		ext = ".exe"
	}
	return fmt.Sprintf("espbridge-%s-%s%s", goos, goarch, ext)
}

// CompareSemver 对比两个版本号（支持 v 前缀和 -alpha/-beta 后缀），返回 -1 / 0 / 1。
func CompareSemver(a, b string) int {
	pa, preA := splitSemver(a)
	pb, preB := splitSemver(b)
	for i := 0; i < 3; i++ {
		if pa[i] < pb[i] {
			return -1
		}
		if pa[i] > pb[i] {
			return 1
		}
	}
	if preA == preB {
		return 0
	}
	if preA == "" {
		return 1
	}
	if preB == "" {
		return -1
	}
	if preA < preB {
		return -1
	}
	return 1
}

func splitSemver(v string) ([3]int, string) {
	s := strings.TrimPrefix(strings.TrimSpace(v), "v")
	pre := ""
	if idx := strings.IndexByte(s, '-'); idx >= 0 {
		pre = s[idx+1:]
		s = s[:idx]
	}
	var nums [3]int
	parts := strings.Split(s, ".")
	for i := 0; i < len(parts) && i < 3; i++ {
		n, _ := strconv.Atoi(parts[i])
		nums[i] = n
	}
	return nums, pre
}

// ResolveAPIURL 返回有效的更新接口 URL（优先显式参数 -> ESPBRIDGE_UPDATE_API -> 官方默认）。
func ResolveAPIURL(explicit string) string {
	if s := strings.TrimSpace(explicit); s != "" {
		return s
	}
	if env := strings.TrimSpace(os.Getenv("ESPBRIDGE_UPDATE_API")); env != "" {
		return env
	}
	return DefaultReleaseAPIURL
}

// CheckLatest 查询远端最新 Release 并与当前版本比较。
func CheckLatest(ctx context.Context, httpClient *http.Client, currentVersion string, apiURL string) (*UpdateInfo, error) {
	if httpClient == nil {
		httpClient = &http.Client{Timeout: 15 * time.Second}
	}
	targetURL := ResolveAPIURL(apiURL)
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, targetURL, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Accept", "application/vnd.github+json")
	req.Header.Set("User-Agent", "espbridge/"+currentVersion)

	resp, err := httpClient.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()

	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		raw, _ := io.ReadAll(io.LimitReader(resp.Body, 1024))
		return nil, fmt.Errorf("检查更新失败 HTTP %d: %s", resp.StatusCode, strings.TrimSpace(string(raw)))
	}

	var rel githubRelease
	if err := json.NewDecoder(resp.Body).Decode(&rel); err != nil {
		return nil, fmt.Errorf("解析 Release 元数据失败: %w", err)
	}

	latest := strings.TrimPrefix(strings.TrimSpace(rel.TagName), "v")
	wantAsset := ExpectedAssetName(runtime.GOOS, runtime.GOARCH)
	info := &UpdateInfo{
		CurrentVersion: strings.TrimPrefix(strings.TrimSpace(currentVersion), "v"),
		LatestVersion:  latest,
		HasUpdate:      CompareSemver(currentVersion, latest) < 0,
		AssetName:      wantAsset,
		ReleaseURL:     rel.HTMLURL,
		Notes:          rel.Body,
	}
	for _, a := range rel.Assets {
		if a.Name == wantAsset {
			info.DownloadURL = a.DownloadURL
		}
		if a.Name == "SHA256SUMS.txt" {
			info.ChecksumsURL = a.DownloadURL
		}
	}
	return info, nil
}

// ParseChecksumForAsset 从 SHA256SUMS.txt 中提取目标资产文件的十六进制 SHA-256。
func ParseChecksumForAsset(sumsContent string, assetName string) (string, error) {
	for _, rawLine := range strings.Split(strings.ReplaceAll(sumsContent, "\r\n", "\n"), "\n") {
		fields := strings.Fields(strings.TrimSpace(rawLine))
		if len(fields) >= 2 && strings.TrimPrefix(fields[1], "*") == assetName {
			return strings.ToLower(fields[0]), nil
		}
	}
	return "", fmt.Errorf("SHA256SUMS.txt 未包含目标文件 %s", assetName)
}

// ApplyUpdate 下载新版二进制并强制核验 SHA-256 哈希，确认无误后原子替换当前可执行文件。
func ApplyUpdate(ctx context.Context, httpClient *http.Client, info *UpdateInfo, targetExePath string) (string, error) {
	if info == nil || info.DownloadURL == "" {
		return "", fmt.Errorf("当前平台 (%s/%s) 无可下载更新资产", runtime.GOOS, runtime.GOARCH)
	}
	if info.ChecksumsURL == "" {
		return "", fmt.Errorf("Release 缺少 SHA256SUMS.txt，拒绝未经校验的自更新")
	}
	if httpClient == nil {
		httpClient = &http.Client{Timeout: 120 * time.Second}
	}

	sumsBytes, err := downloadBytes(ctx, httpClient, info.ChecksumsURL, 1024*1024)
	if err != nil {
		return "", fmt.Errorf("下载 SHA256SUMS.txt 失败: %w", err)
	}
	expectedHash, err := ParseChecksumForAsset(string(sumsBytes), info.AssetName)
	if err != nil {
		return "", err
	}

	binBytes, err := downloadBytes(ctx, httpClient, info.DownloadURL, 128*1024*1024)
	if err != nil {
		return "", fmt.Errorf("下载更新包失败: %w", err)
	}
	actualSum := sha256.Sum256(binBytes)
	actualHash := hex.EncodeToString(actualSum[:])
	if !strings.EqualFold(actualHash, expectedHash) {
		return "", fmt.Errorf("SHA-256 校验失败: 期望 %s, 实际 %s", expectedHash, actualHash)
	}

	if strings.TrimSpace(targetExePath) == "" {
		exe, err := os.Executable()
		if err != nil {
			return "", err
		}
		targetExePath = exe
	}

	dir := filepath.Dir(targetExePath)
	tmpFile, err := os.CreateTemp(dir, "espbridge-update-*.tmp")
	if err != nil {
		return "", err
	}
	tmpPath := tmpFile.Name()
	cleanupTmp := true
	defer func() {
		if cleanupTmp {
			_ = os.Remove(tmpPath)
		}
	}()

	if _, err := tmpFile.Write(binBytes); err != nil {
		_ = tmpFile.Close()
		return "", err
	}
	if err := tmpFile.Close(); err != nil {
		return "", err
	}
	_ = os.Chmod(tmpPath, 0o755)

	// Windows 不允许覆盖正在运行的 exe，需先将旧文件改名为 .old
	if runtime.GOOS == "windows" {
		oldPath := targetExePath + ".old"
		_ = os.Remove(oldPath)
		if _, err := os.Stat(targetExePath); err == nil {
			if err := os.Rename(targetExePath, oldPath); err != nil {
				return "", fmt.Errorf("重命名旧版本失败: %w", err)
			}
		}
	}
	if err := os.Rename(tmpPath, targetExePath); err != nil {
		return "", fmt.Errorf("替换可执行文件失败: %w", err)
	}
	cleanupTmp = false
	return actualHash, nil
}

func downloadBytes(ctx context.Context, c *http.Client, targetURL string, maxBytes int64) ([]byte, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, targetURL, nil)
	if err != nil {
		return nil, err
	}
	resp, err := c.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return nil, fmt.Errorf("HTTP %d", resp.StatusCode)
	}
	return io.ReadAll(io.LimitReader(resp.Body, maxBytes))
}
