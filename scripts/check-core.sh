#!/usr/bin/env bash
# Fails when the vendored tirgum-core files differ from core.lock (someone edited them by hand).
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
cd "$here"
grep -E '^[0-9a-f]{64}  ' app/src/main/assets/tirgum-core/core.lock | sha256sum -c -
