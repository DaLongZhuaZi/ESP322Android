#!/usr/bin/env bash
# ESPBridge Linux / macOS 一键验签安装脚本
# 用法: curl -fsSL https://raw.githubusercontent.com/DaLongZhuaZi/ESP322Android/main/scripts/install.sh | sh
set -euo pipefail

REPO="${ESPBRIDGE_REPO:-DaLongZhuaZi/ESP322Android}"
VERSION="${ESPBRIDGE_VERSION:-latest}"
INSTALL_DIR="${ESPBRIDGE_INSTALL_DIR:-$HOME/.local/bin}"

OS_RAW="$(uname -s | tr '[:upper:]' '[:lower:]')"
ARCH_RAW="$(uname -m)"

case "$OS_RAW" in
  linux*)  GOOS="linux" ;;
  darwin*) GOOS="darwin" ;;
  *)
    echo "错误: 不支持的操作系统 $OS_RAW" >&2
    exit 1
    ;;
esac

case "$ARCH_RAW" in
  x86_64|amd64)  GOARCH="amd64" ;;
  aarch64|arm64) GOARCH="arm64" ;;
  *)
    echo "错误: 不支持的 CPU 架构 $ARCH_RAW" >&2
    exit 1
    ;;
esac

ASSET_NAME="espbridge-${GOOS}-${GOARCH}"
if [ "$VERSION" = "latest" ]; then
  API_URL="https://api.github.com/repos/${REPO}/releases/latest"
else
  case "$VERSION" in
    v*) TAG="$VERSION" ;;
    *)  TAG="v${VERSION}" ;;
  esac
  API_URL="https://api.github.com/repos/${REPO}/releases/tags/${TAG}"
fi

echo ">>> 正在查询发布版本: $API_URL"
RELEASE_JSON="$(curl -fsSL -H 'Accept: application/vnd.github+json' "$API_URL")"

TAG_NAME="$(printf '%s' "$RELEASE_JSON" | sed -n 's/.*"tag_name"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' | head -n1)"
BIN_URL="$(printf '%s' "$RELEASE_JSON" | grep -oE "https://[^\"]*/${ASSET_NAME}" | head -n1 || true)"
SUM_URL="$(printf '%s' "$RELEASE_JSON" | grep -oE 'https://[^"]*/SHA256SUMS\.txt' | head -n1 || true)"

if [ -z "$BIN_URL" ] || [ -z "$SUM_URL" ]; then
  echo "错误: Release ${TAG_NAME:-unknown} 缺少 ${ASSET_NAME} 或 SHA256SUMS.txt" >&2
  exit 1
fi

TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

echo ">>> 下载校验清单 SHA256SUMS.txt..."
curl -fsSL "$SUM_URL" -o "$TMP_DIR/SHA256SUMS.txt"

EXPECTED_HASH="$(awk -v name="$ASSET_NAME" '{ gsub(/^\*/, "", $2); if ($2 == name) { print tolower($1); exit } }' "$TMP_DIR/SHA256SUMS.txt")"
if [ -z "$EXPECTED_HASH" ]; then
  echo "错误: SHA256SUMS.txt 未包含 ${ASSET_NAME}" >&2
  exit 1
fi

echo ">>> 下载 ${TAG_NAME} (${ASSET_NAME})..."
curl -fsSL "$BIN_URL" -o "$TMP_DIR/$ASSET_NAME"

if command -v sha256sum >/dev/null 2>&1; then
  ACTUAL_HASH="$(sha256sum "$TMP_DIR/$ASSET_NAME" | awk '{print tolower($1)}')"
elif command -v shasum >/dev/null 2>&1; then
  ACTUAL_HASH="$(shasum -a 256 "$TMP_DIR/$ASSET_NAME" | awk '{print tolower($1)}')"
else
  echo "错误: 找不到 sha256sum 或 shasum，无法校验完整性" >&2
  exit 1
fi

if [ "$ACTUAL_HASH" != "$EXPECTED_HASH" ]; then
  echo "错误: SHA-256 校验失败! 期望=$EXPECTED_HASH 实际=$ACTUAL_HASH" >&2
  exit 1
fi
echo ">>> SHA-256 校验通过: $ACTUAL_HASH"

mkdir -p "$INSTALL_DIR"
chmod +x "$TMP_DIR/$ASSET_NAME"
mv -f "$TMP_DIR/$ASSET_NAME" "$INSTALL_DIR/espbridge"

echo ""
echo "安装成功! 路径: $INSTALL_DIR/espbridge"
case ":${PATH}:" in
  *":${INSTALL_DIR}:"*) ;;
  *)
    echo "提示: 请将以下语句加入 ~/.bashrc 或 ~/.zshrc:"
    echo "  export PATH=\"${INSTALL_DIR}:\$PATH\""
    ;;
esac
echo "常用命令:"
echo "  espbridge doctor                   # 体检连接、ADB、mDNS 与 USB 权限"
echo "  espbridge tui                      # 启动交互式桌面终端工作台"
echo "  espbridge agent install antigravity # 一键注册到 AI Agent MCP"
