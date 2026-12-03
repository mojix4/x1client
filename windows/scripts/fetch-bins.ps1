# Downloads the Windows binaries X1 bundles into windows/resources/windows, each checked by its pinned sha256
# (scripts/bins.lock). Run on Windows (CI: windows-latest). Usage: pwsh windows/scripts/fetch-bins.ps1
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$lock = @{}
Get-Content (Join-Path $PSScriptRoot 'bins.lock') | Where-Object { $_ -match '^\s*[A-Z0-9_]+=' } | ForEach-Object {
  $k, $v = $_ -split '=', 2; $lock[$k.Trim()] = $v.Trim()
}
$out = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\resources\windows'))
$tmp = Join-Path ([IO.Path]::GetTempPath()) 'x1-bins'
New-Item -ItemType Directory -Force $out, $tmp | Out-Null

function Get-Pinned($url, $file, $sha) {
  $path = Join-Path $tmp $file
  if (-not (Test-Path $path) -or (Get-FileHash $path -Algorithm SHA256).Hash -ne $sha.ToUpper()) {
    Write-Host "download $url"
    Invoke-WebRequest -Uri $url -OutFile $path -UseBasicParsing
  }
  $got = (Get-FileHash $path -Algorithm SHA256).Hash
  if ($got -ne $sha.ToUpper()) { throw "sha256 mismatch for $file`: $got (expected $sha)" }
  return $path
}

# Xray-core
$xz = Get-Pinned "https://github.com/XTLS/Xray-core/releases/download/$($lock.XRAY_VERSION)/Xray-windows-64.zip" "Xray-windows-64-$($lock.XRAY_VERSION).zip" $lock.XRAY_ZIP_SHA256
$xd = Join-Path $tmp 'xray'
if (Test-Path $xd) { Remove-Item -Recurse -Force $xd }
Expand-Archive -Path $xz -DestinationPath $xd
foreach ($f in 'xray.exe', 'wintun.dll', 'geoip.dat', 'geosite.dat') { Copy-Item (Join-Path $xd $f) $out -Force }
Copy-Item (Join-Path $xd 'LICENSE') (Join-Path $out 'LICENSE-Xray.txt') -Force
Copy-Item (Join-Path $xd 'LICENSE-Wintun') (Join-Path $out 'LICENSE-Wintun.txt') -Force

# WireGuard for Windows: an administrative install of the MSI just unpacks its files
$wm = Get-Pinned "https://download.wireguard.com/windows-client/wireguard-amd64-$($lock.WIREGUARD_VERSION).msi" "wireguard-amd64-$($lock.WIREGUARD_VERSION).msi" $lock.WIREGUARD_MSI_SHA256
$wd = Join-Path $tmp 'wg'
if (Test-Path $wd) { Remove-Item -Recurse -Force $wd }
$p = Start-Process msiexec.exe -ArgumentList '/a', "`"$wm`"", '/qn', "TARGETDIR=`"$wd`"" -Wait -PassThru
if ($p.ExitCode -ne 0) { throw "msiexec /a failed: $($p.ExitCode)" }
foreach ($f in 'wireguard.exe', 'wg.exe') {
  $src = Get-ChildItem -Path $wd -Recurse -Filter $f | Select-Object -First 1
  if (-not $src) { throw "$f not found in the WireGuard MSI" }
  $sig = Get-AuthenticodeSignature $src.FullName
  if ($sig.Status -ne 'Valid') { throw "$f signature: $($sig.Status)" }
  Copy-Item $src.FullName $out -Force
}
Set-Content -Path (Join-Path $out 'VERSIONS.txt') -Value "Xray-core $($lock.XRAY_VERSION)`r`nWireGuard for Windows $($lock.WIREGUARD_VERSION)"
Get-ChildItem $out | Format-Table Name, Length
