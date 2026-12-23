#!/usr/bin/env bash
set -euo pipefail
archive="$RUNNER_TEMP/oras.tar.gz"
curl -fsSL --retry 3 --max-time 120 -o "$archive" \
  https://github.com/oras-project/oras/releases/download/v1.3.0/oras_1.3.0_linux_amd64.tar.gz
echo "6cdc692f929100feb08aa8de584d02f7bcc30ec7d88bc2adc2054d782db57c64  $archive" | sha256sum -c -
mkdir -p "$RUNNER_TEMP/oras-bin"
tar -xzf "$archive" -C "$RUNNER_TEMP/oras-bin" oras
echo "$RUNNER_TEMP/oras-bin" >> "$GITHUB_PATH"
