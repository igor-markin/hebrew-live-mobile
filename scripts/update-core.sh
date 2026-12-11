#!/usr/bin/env bash
# Copies the shared term dictionary and its Kotlin reader from a checkout of igor-markin/tirgum-core
# and writes app/src/main/assets/tirgum-core/core.lock (commit and SHA-256 of each file).
# Usage: scripts/update-core.sh /path/to/tirgum-core
set -euo pipefail
src="${1:?path to a tirgum-core checkout}"
here="$(cd "$(dirname "$0")/.." && pwd)"
kt="$here/app/src/main/java/tirgum/core/TirgumCore.kt"
tsv="$here/app/src/main/assets/tirgum-core/terms.tsv"
cp "$src/kotlin/TirgumCore.kt" "$kt"
cp "$src/dict/terms.tsv" "$tsv"
{
  echo "# Copied by scripts/update-core.sh from igor-markin/tirgum-core. Do not edit the two files by hand."
  echo "commit $(git -C "$src" rev-parse HEAD)"
  echo "$(sha256sum "$kt" | cut -d' ' -f1)  app/src/main/java/tirgum/core/TirgumCore.kt"
  echo "$(sha256sum "$tsv" | cut -d' ' -f1)  app/src/main/assets/tirgum-core/terms.tsv"
} > "$here/app/src/main/assets/tirgum-core/core.lock"
echo "updated from $(git -C "$src" rev-parse --short HEAD)"
