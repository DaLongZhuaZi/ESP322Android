"use strict";

const assert = require("node:assert/strict");
const crypto = require("node:crypto");
const fs = require("node:fs");
const http = require("node:http");
const os = require("node:os");
const path = require("node:path");
const test = require("node:test");

const {
  resolveAsset,
  parseChecksum,
  ensureBinary,
  resolveReleaseTag,
} = require("../scripts/install");

test("resolveAsset maps all 5 supported platform/arch pairs", () => {
  assert.deepEqual(resolveAsset("win32", "x64"), {
    assetName: "espbridge-windows-amd64.exe",
    localName: "espbridge.exe",
  });
  assert.deepEqual(resolveAsset("linux", "x64"), {
    assetName: "espbridge-linux-amd64",
    localName: "espbridge",
  });
  assert.deepEqual(resolveAsset("linux", "arm64"), {
    assetName: "espbridge-linux-arm64",
    localName: "espbridge",
  });
  assert.deepEqual(resolveAsset("darwin", "x64"), {
    assetName: "espbridge-darwin-amd64",
    localName: "espbridge",
  });
  assert.deepEqual(resolveAsset("darwin", "arm64"), {
    assetName: "espbridge-darwin-arm64",
    localName: "espbridge",
  });
});

test("resolveReleaseTag maps npm pre-release version cleanly", () => {
  assert.equal(resolveReleaseTag("0.3.0-alpha.0"), "v0.3.0-alpha");
  assert.equal(resolveReleaseTag("0.4.0"), "v0.4.0");
});

test("parseChecksum matches expected asset line", () => {
  const txt = [
    "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa  other-file",
    "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb  espbridge-linux-amd64",
  ].join("\n");
  assert.equal(
    parseChecksum(txt, "espbridge-linux-amd64"),
    "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
  );
});

test("ensureBinary verifies SHA-256 and rejects tampered payloads", async () => {
  const payload = Buffer.from("MOCK_GO_BINARY_ESPBRIDGE_V030");
  const validHash = crypto.createHash("sha256").update(payload).digest("hex");
  const { assetName } = resolveAsset(process.platform, process.arch);

  let tamperHash = false;
  const server = http.createServer((req, res) => {
    if (req.url === "/SHA256SUMS.txt") {
      const h = tamperHash ? "0".repeat(64) : validHash;
      res.writeHead(200, { "Content-Type": "text/plain" });
      res.end(`${h}  ${assetName}\n`);
      return;
    }
    if (req.url === `/${assetName}`) {
      res.writeHead(200, { "Content-Type": "application/octet-stream" });
      res.end(payload);
      return;
    }
    res.writeHead(404);
    res.end();
  });

  await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  const addr = server.address();
  const baseUrl = `http://127.0.0.1:${addr.port}`;
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), "espbridge-npm-test-"));

  try {
    // 1. 哈希篡改时必须拒绝落地
    tamperHash = true;
    await assert.rejects(
      ensureBinary({ baseUrl, vendorDir: tmpDir, force: true }),
      /SHA-256 verification failed/
    );

    // 2. 合法摘要应校验通过并保存至本地
    tamperHash = false;
    const savedPath = await ensureBinary({ baseUrl, vendorDir: tmpDir, force: true });
    assert.equal(fs.existsSync(savedPath), true);
    assert.deepEqual(fs.readFileSync(savedPath), payload);
  } finally {
    server.close();
    fs.rmSync(tmpDir, { recursive: true, force: true });
  }
});
