#!/usr/bin/env bash
# Same as fetch-bins.ps1, for building on Linux/macOS (local portable zip).
# Needs curl, unzip, sha256sum and, for WireGuard, msiextract (msitools) or python3+olefile and cabextract.
set -euo pipefail
cd "$(dirname "$0")"
eval "$(grep -E '^[A-Z0-9_]+=' bins.lock)"
OUT=../resources/windows
TMP=${TMPDIR:-/tmp}/x1-bins
mkdir -p "$OUT" "$TMP"

pinned() { # url file sha
  local f="$TMP/$2"
  if [ ! -f "$f" ] || ! echo "$3  $f" | sha256sum -c --quiet - 2>/dev/null; then
    echo "download $1"; curl -fsSL --retry 3 -o "$f.part" "$1"; mv "$f.part" "$f"
  fi
  echo "$3  $f" | sha256sum -c --quiet -
  echo "$f"
}

XZ=$(pinned "https://github.com/XTLS/Xray-core/releases/download/$XRAY_VERSION/Xray-windows-64.zip" "Xray-windows-64-$XRAY_VERSION.zip" "$XRAY_ZIP_SHA256" | tail -1)
rm -rf "$TMP/xray" && mkdir -p "$TMP/xray" && unzip -q -o "$XZ" -d "$TMP/xray"
cp "$TMP/xray/"{xray.exe,wintun.dll,geoip.dat,geosite.dat} "$OUT/"
cp "$TMP/xray/LICENSE" "$OUT/LICENSE-Xray.txt"; cp "$TMP/xray/LICENSE-Wintun" "$OUT/LICENSE-Wintun.txt"

WM=$(pinned "https://download.wireguard.com/windows-client/wireguard-amd64-$WIREGUARD_VERSION.msi" "wireguard-amd64-$WIREGUARD_VERSION.msi" "$WIREGUARD_MSI_SHA256" | tail -1)
rm -rf "$TMP/wg" && mkdir -p "$TMP/wg"
if command -v msiextract >/dev/null; then
  (cd "$TMP/wg" && msiextract "$WM" >/dev/null)
else
  python3 - "$WM" "$TMP/wg/wg.cab" <<'PY'
import sys, olefile
o = olefile.OleFileIO(sys.argv[1])
best = max(o.listdir(), key=lambda e: o.get_size('/'.join(e)))
open(sys.argv[2], 'wb').write(o.openstream(best).read())
PY
  cabextract -q -d "$TMP/wg" "$TMP/wg/wg.cab"
fi
for f in wireguard.exe wg.exe; do
  src=$(find "$TMP/wg" -iname "$f" | head -1)
  [ -n "$src" ] || { echo "$f not found in the WireGuard MSI"; exit 1; }
  cp "$src" "$OUT/$f"
done
printf 'Xray-core %s\r\nWireGuard for Windows %s\r\n' "$XRAY_VERSION" "$WIREGUARD_VERSION" > "$OUT/VERSIONS.txt"
ls -la "$OUT"
