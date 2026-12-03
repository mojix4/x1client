#!/usr/bin/env bash
# Builds X1-windows-<version>-portable.zip on Linux, without Windows: the app jars, a Windows Java
# runtime made by jlink from a Windows JDK's jmods (it must be the SAME JDK version as the jlink
# that runs it), the bundled binaries (scripts/fetch-bins.sh) and an X1.cmd launcher.
# CI builds the real thing on Windows (X1.exe launcher + MSI); this is the fallback.
#   WIN_JDK_ZIP=/path/OpenJDK17U-jdk_x64_windows_hotspot_<same version>.zip  scripts/make-portable.sh <out.zip>
set -euo pipefail
OUT=$(realpath -m "${1:?out zip}")
cd "$(dirname "$0")/.."
: "${WIN_JDK_ZIP:?set WIN_JDK_ZIP}"
VER=$(sed -n 's/.*?: "\([0-9.]*\)".*/\1/p' build.gradle.kts | head -1)
[ -f resources/windows/xray.exe ] || scripts/fetch-bins.sh
[ -d build/portable/app ] || { echo "run: gradle portableLibs"; exit 1; }
W=build/portable/win-jdk
if [ ! -d "$W/jmods" ]; then
  rm -rf "$W" && mkdir -p "$W"
  unzip -q "$WIN_JDK_ZIP" -d "$W.tmp" && mv "$W.tmp"/*/* "$W/" && rm -rf "$W.tmp"
fi
R=build/portable/X1
rm -rf "$R" && mkdir -p "$R"
jlink --module-path "$W/jmods" \
  --add-modules java.base,java.desktop,java.logging,java.naming,java.management,java.prefs,java.datatransfer,jdk.crypto.ec,jdk.unsupported,jdk.localedata,jdk.charsets,jdk.zipfs,jdk.accessibility \
  --strip-java-debug-attributes --no-header-files --no-man-pages --compress=2 --output "$R/runtime"
cp -r build/portable/app "$R/app"
mkdir -p "$R/bin" && cp resources/windows/* "$R/bin/"
cp icons/x1.ico "$R/"
cat > "$R/X1.cmd" <<'CMD'
@echo off
rem X1 portable: asks for administrator rights through UAC by itself.
start "" "%~dp0runtime\bin\javaw.exe" -Dfile.encoding=UTF-8 -Xmx256m "-Dx1.bin=%~dp0bin" "-Dx1.launcher=%~f0" -cp "%~dp0app\*" app.xo.win.MainKt %*
CMD
sed -i 's/$/\r/' "$R/X1.cmd"
cat > "$R/README.txt" <<TXT
X1 $VER for Windows (portable)

Run X1.cmd. Windows asks for administrator rights (needed to change DNS, create the VPN adapter
and run WireGuard). Data: %APPDATA%\\X1. State to undo after a crash: %ProgramData%\\X1.
Bundled: $(tr -d '\r' < resources/windows/VERSIONS.txt | paste -sd ', ').
TXT
sed -i 's/$/\r/' "$R/README.txt"
mkdir -p "$(dirname "$OUT")"
rm -f "$OUT"
(cd build/portable && zip -q -r -9 "$OUT" X1)
ls -la "$OUT"
