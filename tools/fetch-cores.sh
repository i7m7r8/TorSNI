#!/usr/bin/env bash
# Fetch pinned native TUN core into app/libs/ with SHA-256 verification.
# Tor itself comes from Guardian Project tor-android (Maven, pinned in
# gradle/libs.versions.toml) — latest stable Tor, no other proxy core.
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p app/libs keystore
fetch() { # url file sha256
  if [ -f "app/libs/$2" ] && echo "$3  app/libs/$2" | sha256sum -c - >/dev/null 2>&1; then
    echo "cached OK: $2"; return
  fi
  echo "downloading $2"
  curl -fL --retry 3 -o "app/libs/$2.tmp" "$1"
  echo "$3  app/libs/$2.tmp" | sha256sum -c -
  mv "app/libs/$2.tmp" "app/libs/$2"
}
# heiher/hev-socks5-tunnel 2.21.0 (all 4 ABIs): TUN -> Tor SOCKS + mapdns
fetch "https://github.com/heiher/hev-socks5-tunnel/releases/download/2.21.0/hev-socks5-tunnel.aar" \
  hev-socks5-tunnel.aar 1bbdf035cf1185bcff63a3c8396b4949cff8cf385023d3f4d16dff786902ad34
if [ ! -f keystore/torsni-release.jks ]; then
  base64 -d keystore/torsni-release.jks.b64 > keystore/torsni-release.jks
fi
ls -lh app/libs/ keystore/torsni-release.jks
