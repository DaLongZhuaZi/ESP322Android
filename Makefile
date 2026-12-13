.PHONY: all test test-go test-android vet build-cli build-android sync-skills clean

all: build-cli build-android checksums

test: test-go test-android

vet:
	cd cli && go vet ./...
	cd tunnel-go && go vet ./...

test-go:
	cd cli && go test -count=1 ./...
	cd tunnel-go && go test -count=1 ./...

test-android:
	cd android && ./gradlew :core:protocol:test :core:terminal:test :core:usb:testDebugUnitTest :core:tunnel:testDebugUnitTest :core:bridge:testDebugUnitTest :app:testDebugUnitTest --no-daemon

build-cli:
	mkdir -p dist
	cd cli && CGO_ENABLED=0 GOOS=windows GOARCH=amd64 go build -trimpath -ldflags="-s -w" -o ../dist/espbridge-windows-amd64.exe ./cmd/espbridge
	cd cli && CGO_ENABLED=0 GOOS=linux   GOARCH=amd64 go build -trimpath -ldflags="-s -w" -o ../dist/espbridge-linux-amd64 ./cmd/espbridge
	cd cli && CGO_ENABLED=0 GOOS=linux   GOARCH=arm64 go build -trimpath -ldflags="-s -w" -o ../dist/espbridge-linux-arm64 ./cmd/espbridge
	cd cli && CGO_ENABLED=0 GOOS=darwin  GOARCH=amd64 go build -trimpath -ldflags="-s -w" -o ../dist/espbridge-darwin-amd64 ./cmd/espbridge
	cd cli && CGO_ENABLED=0 GOOS=darwin  GOARCH=arm64 go build -trimpath -ldflags="-s -w" -o ../dist/espbridge-darwin-arm64 ./cmd/espbridge

build-android:
	cd android && ./gradlew :app:assembleDebug --no-daemon
	mkdir -p dist && cp android/app/build/outputs/apk/debug/app-debug.apk dist/esp32-toolkit-debug.apk

checksums:
	cd dist && sha256sum esp* > SHA256SUMS.txt

sync-skills:
	cd cli && go run ./cmd/espbridge agent export --format skill -o ../.agents/skills/espbridge/SKILL.md
	cd cli && go run ./cmd/espbridge agent export --format skill -o ../agent-integrations/antigravity-plugin/skills/espbridge/SKILL.md

clean:
	rm -rf dist
