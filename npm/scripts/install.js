#!/usr/bin/env node
"use strict";

const crypto = require("node:crypto");
const fs = require("node:fs");
const http = require("node:http");
const https = require("node:https");
const path = require("node:path");

const pkg = require("../package.json");

// 将 npm 版本（例如 0.3.0-alpha.0）映射回 GitHub Release tag（例如 v0.3.0-alpha）
function resolveReleaseTag(versionStr) {
  if (process.env.ESPBRIDGE_RELEASE_TAG) {
    return process.env.ESPBRIDGE_RELEASE_TAG.trim();
  }
  const clean = String(versionStr || pkg.version).replace(/^v/, "");
  const normalized = clean.replace(/-(alpha|beta|rc)\.\d+$/, "-$1");
  return `v${normalized}`;
}

function resolveAsset(platform = process.platform, arch = process.arch) {
  let goos = "";
  let goarch = "";
  let ext = "";

  switch (platform) {
    case "win32":
      goos = "windows";
      ext = ".exe";
      break;
    case "linux":
      goos = "linux";
      break;
    case "darwin":
      goos = "darwin";
      break;
    default:
      throw new Error(`Unsupported platform: ${platform}`);
  }

  switch (arch) {
    case "x64":
      goarch = "amd64";
      break;
    case "arm64":
      goarch = "arm64";
      break;
    default:
      throw new Error(`Unsupported architecture: ${arch}`);
  }

  return {
    assetName: `espbridge-${goos}-${goarch}${ext}`,
    localName: platform === "win32" ? "espbridge.exe" : "espbridge",
  };
}

function parseChecksum(sumsText, assetName) {
  const lines = String(sumsText || "").split(/\r?\n/);
  for (const raw of lines) {
    const m = raw.trim().match(/^([0-9a-fA-F]{64})\s+\*?(.+)$/);
    if (m && m[2].trim() === assetName) {
      return m[1].toLowerCase();
    }
  }
  throw new Error(`SHA256SUMS.txt does not contain checksum for ${assetName}`);
}

function downloadBuffer(targetUrl, redirectsLeft = 5) {
  return new Promise((resolve, reject) => {
    const client = targetUrl.startsWith("https:") ? https : http;
    const req = client.get(
      targetUrl,
      { headers: { "User-Agent": `espbridge-npm/${pkg.version}` } },
      (res) => {
        if (
          res.statusCode >= 300 &&
          res.statusCode < 400 &&
          res.headers.location &&
          redirectsLeft > 0
        ) {
          res.resume();
          const nextUrl = new URL(res.headers.location, targetUrl).toString();
          resolve(downloadBuffer(nextUrl, redirectsLeft - 1));
          return;
        }
        if (res.statusCode < 200 || res.statusCode >= 300) {
          res.resume();
          reject(new Error(`HTTP ${res.statusCode} while fetching ${targetUrl}`));
          return;
        }
        const chunks = [];
        res.on("data", (c) => chunks.push(c));
        res.on("end", () => resolve(Buffer.concat(chunks)));
        res.on("error", reject);
      }
    );
    req.on("error", reject);
    req.setTimeout(60000, () => {
      req.destroy(new Error(`Request timed out: ${targetUrl}`));
    });
  });
}

async function ensureBinary(options = {}) {
  const platform = options.platform || process.platform;
  const arch = options.arch || process.arch;
  const vendorDir = options.vendorDir || path.join(__dirname, "..", "vendor");
  const { assetName, localName } = resolveAsset(platform, arch);
  const binPath = path.join(vendorDir, localName);

  if (!options.force && fs.existsSync(binPath)) {
    return binPath;
  }

  const tag = options.tag || resolveReleaseTag(pkg.version);
  const baseUrl = (
    options.baseUrl ||
    process.env.ESPBRIDGE_RELEASE_BASE_URL ||
    `https://github.com/DaLongZhuaZi/ESP322Android/releases/download/${tag}`
  ).replace(/\/+$/, "");

  const sumsUrl = `${baseUrl}/SHA256SUMS.txt`;
  const binUrl = `${baseUrl}/${assetName}`;

  // 所有日志一律写到 stderr，避免干扰 MCP stdio JSON-RPC 通道
  process.stderr.write(`[espbridge] downloading checksums from ${sumsUrl}\n`);
  const sumsBuf = await downloadBuffer(sumsUrl);
  const expectedHash = parseChecksum(sumsBuf.toString("utf8"), assetName);

  process.stderr.write(`[espbridge] downloading ${assetName} from ${binUrl}\n`);
  const binBuf = await downloadBuffer(binUrl);
  const actualHash = crypto.createHash("sha256").update(binBuf).digest("hex").toLowerCase();

  if (actualHash !== expectedHash) {
    throw new Error(
      `SHA-256 verification failed for ${assetName}: expected ${expectedHash}, got ${actualHash}`
    );
  }

  fs.mkdirSync(vendorDir, { recursive: true });
  const tmpPath = `${binPath}.tmp-${process.pid}`;
  fs.writeFileSync(tmpPath, binBuf, { mode: 0o755 });
  if (platform !== "win32") {
    fs.chmodSync(tmpPath, 0o755);
  }
  fs.renameSync(tmpPath, binPath);
  process.stderr.write(`[espbridge] verified (${actualHash.slice(0, 12)}...) -> ${binPath}\n`);
  return binPath;
}

module.exports = {
  resolveReleaseTag,
  resolveAsset,
  parseChecksum,
  ensureBinary,
};

if (require.main === module) {
  if (process.env.ESPBRIDGE_SKIP_DOWNLOAD === "1") {
    process.exit(0);
  }
  ensureBinary().catch((err) => {
    process.stderr.write(`[espbridge] postinstall warning: ${err.message}\n`);
    // 仅警告不阻塞 npm install，待用户首次运行 bin/espbridge.js 时可按需重试
    process.exit(0);
  });
}
