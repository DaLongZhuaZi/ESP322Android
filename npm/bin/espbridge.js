#!/usr/bin/env node
"use strict";

const { spawnSync } = require("node:child_process");
const fs = require("node:fs");
const path = require("node:path");
const { ensureBinary, resolveAsset } = require("../scripts/install");

async function main() {
  let binPath = process.env.ESPBRIDGE_BINARY_PATH;
  if (!binPath) {
    const { localName } = resolveAsset(process.platform, process.arch);
    const candidate = path.join(__dirname, "..", "vendor", localName);
    binPath = fs.existsSync(candidate) ? candidate : await ensureBinary();
  }

  const res = spawnSync(binPath, process.argv.slice(2), {
    stdio: "inherit",
    windowsHide: false,
  });

  if (res.error) {
    process.stderr.write(`[espbridge] failed to launch binary: ${res.error.message}\n`);
    process.exit(1);
  }
  if (res.signal) {
    process.kill(process.pid, res.signal);
    return;
  }
  process.exit(res.status === null ? 1 : res.status);
}

main().catch((err) => {
  process.stderr.write(`[espbridge] ${err.message}\n`);
  process.exit(1);
});
