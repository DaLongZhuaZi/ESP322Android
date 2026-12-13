#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DIST="$ROOT/dist"

rm -rf "$DIST"
mkdir -p "$DIST"

echo ">>> 编译 5 平台 espbridge CLI..."
pushd "$ROOT/cli" >/dev/null
for target in "windows/amd64/.exe" "linux/amd64/" "linux/arm64/" "darwin/amd64/" "darwin/arm64/"; do
  IFS="/" read -r goos goarch ext <<< "$target"
  out="espbridge-${goos}-${goarch}${ext}"
  echo "    -> $out"
  CGO_ENABLED=0 GOOS="$goos" GOARCH="$goarch" go build -trimpath -ldflags="-s -w" -o "$DIST/$out" ./cmd/espbridge
done
popd >/dev/null

echo ">>> 编译 Android Debug APK..."
pushd "$ROOT/android" >/dev/null
chmod +x ./gradlew
./gradlew :app:assembleDebug --no-daemon
cp "app/build/outputs/apk/debug/app-debug.apk" "$DIST/esp32-toolkit-debug.apk"
popd >/dev/null

echo ">>> 生成 SHA256SUMS.txt..."
(
  cd "$DIST"
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum * > SHA256SUMS.txt
  else
    shasum -a 256 * > SHA256SUMS.txt
  fi
)

echo "=== 构建完成，产物位于 $DIST ==="
ls -lh "$DIST"
