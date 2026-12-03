Bundled Windows binaries go here (not in git). `scripts/fetch-bins.ps1` (CI) or `scripts/fetch-bins.sh`
downloads them, each checked by the sha256 in `scripts/bins.lock`:

- `xray.exe`, `wintun.dll`, `geoip.dat`, `geosite.dat` — Xray-core Windows release
- `wireguard.exe`, `wg.exe` — WireGuard for Windows (from the signed MSI)
