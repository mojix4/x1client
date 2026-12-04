#!/usr/bin/env bash
# Downloads 2dust/AndroidLibXrayLite (Xray-core for Android) into app/libs.
# The aar is ~62 MB, too big for git; local builds and CI both run this first.
# It also carries geoip.dat / geosite.dat (Loyalsoldier, with geoip:ir and
# geosite:category-ir) as assets; X1 copies them into Xray's asset dir (app_xray)
# on first run and after each update, since Xray opens them by path.
# 0.4.3 routes Iran by geoip:ir only; checked for v26.12.2: its "ir" list has
# 2080 IPv4 CIDRs (~10.96M addresses), within 0.3% of Chocolate4U/Iran-v2ray-rules,
# so no separate geoip.dat is fetched.
set -euo pipefail
VER="${LIBV2RAY_VERSION:-v26.12.2}"
SHA="${LIBV2RAY_SHA256:-dbee918663f4f84d647de39858a0432af0d0f06de8df52145fe4c60e5fd2d9c2}"
cd "$(dirname "$0")/.."
OUT=app/libs/libv2ray.aar
mkdir -p app/libs
if [ -f "$OUT" ] && echo "$SHA  $OUT" | sha256sum -c --quiet - 2>/dev/null; then
  echo "libv2ray.aar $VER already here"; exit 0
fi
curl -fsSL --retry 3 -o "$OUT.tmp" "https://github.com/2dust/AndroidLibXrayLite/releases/download/$VER/libv2ray.aar"
if [ -n "$SHA" ]; then echo "$SHA  $OUT.tmp" | sha256sum -c -; fi
mv "$OUT.tmp" "$OUT"
echo "libv2ray.aar $VER downloaded"
