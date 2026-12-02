# SPDX-License-Identifier: GPL-3.0-only
<#
.SYNOPSIS
  Download (if missing, SHA-256 verified) and launch EasyTier v2.6.4 on Windows
  for LULU Remote ("强哥远程") ultra-low-latency China P2P / relay mesh.

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File scripts\start-windows-easytier.ps1 -RoomName qiangge-home -RoomSecret mySecret123
#>
[CmdletBinding()]
param(
    [string]$RoomName = "",
    [string]$RoomSecret = "",
    [string]$Hostname = $env:COMPUTERNAME,
    [string[]]$Peers = @(
        "wss://ouret.ccwu.cc",
        "tcp://public.easytier.top:11010",
        "udp://public.easytier.top:11010"
    ),
    [switch]$Stop
)

$ErrorActionPreference = "Stop"

$EasyTierVersion = "v2.6.4"
$AssetName = "easytier-windows-x86_64-$EasyTierVersion.zip"
$DownloadUrl = "https://github.com/EasyTier/EasyTier/releases/download/$EasyTierVersion/$AssetName"
$ExpectedSha256 = "27af91e270e554709b048bd32327fefd2dfce5062ae1e8701af7550c6f525f84"

$InstallDir = Join-Path $env:LOCALAPPDATA "LULU Remote\easytier"
$CoreExe = Join-Path $InstallDir "easytier-core.exe"
$CliExe = Join-Path $InstallDir "easytier-cli.exe"
$ConfigPath = Join-Path $InstallDir "lulu_easytier.toml"

if ($Stop) {
    Get-Process -Name "easytier-core" -ErrorAction SilentlyContinue | Stop-Process -Force
    if (Test-Path $ConfigPath) { Remove-Item $ConfigPath -Force -ErrorAction SilentlyContinue }
    Write-Host "[OK] Stopped easytier-core." -ForegroundColor Green
    exit 0
}

# Require Administrator to create the WinTun virtual NIC cleanly on Windows
$principal = New-Object Security.Principal.WindowsPrincipal([Security.Principal.WindowsIdentity]::GetCurrent())
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    Write-Host "[INFO] Requesting Administrator privilege for WinTun adapter..." -ForegroundColor Yellow
    $argList = @(
        "-NoProfile", "-ExecutionPolicy", "Bypass",
        "-File", "`"$PSCommandPath`""
    )
    if ($RoomName) { $argList += @("-RoomName", "`"$RoomName`"") }
    if ($RoomSecret) { $argList += @("-RoomSecret", "`"$RoomSecret`"") }
    if ($Hostname) { $argList += @("-Hostname", "`"$Hostname`"") }
    Start-Process powershell -Verb RunAs -ArgumentList $argList
    exit 0
}

if (-not $RoomName) {
    $RoomName = (Read-Host "Enter EasyTier Room Name (same as phone, e.g. qiangge-home)").Trim()
}
if (-not $RoomName -or $RoomName.Length -lt 2) {
    throw "RoomName must be at least 2 characters."
}
if (-not $RoomSecret) {
    $sec = Read-Host "Enter EasyTier Room Password (same as phone)" -AsSecureString
    $bstr = [System.Runtime.InteropServices.Marshal]::SecureStringToBSTR($sec)
    try {
        $RoomSecret = [System.Runtime.InteropServices.Marshal]::PtrToStringAuto($bstr).Trim()
    } finally {
        [System.Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr)
    }
}

New-Item -ItemType Directory -Force -Path $InstallDir | Out-Null

if (-not (Test-Path $CoreExe) -or -not (Test-Path $CliExe)) {
    $ZipPath = Join-Path $InstallDir $AssetName
    Write-Host "[1/3] Downloading EasyTier $EasyTierVersion ($AssetName)..." -ForegroundColor Cyan
    [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
    Invoke-WebRequest -Uri $DownloadUrl -OutFile $ZipPath -UseBasicParsing

    $ActualHash = (Get-FileHash -Path $ZipPath -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($ActualHash -ne $ExpectedSha256) {
        Remove-Item $ZipPath -Force -ErrorAction SilentlyContinue
        throw "SHA-256 mismatch for $AssetName! Expected $ExpectedSha256, got $ActualHash"
    }
    Write-Host "[OK] SHA-256 verified: $ActualHash" -ForegroundColor Green

    $ExtractTmp = Join-Path $InstallDir "_extract"
    if (Test-Path $ExtractTmp) { Remove-Item $ExtractTmp -Recurse -Force }
    Expand-Archive -Path $ZipPath -DestinationPath $ExtractTmp -Force

    Get-ChildItem -Path $ExtractTmp -Recurse -File | Where-Object {
        $_.Name -in @("easytier-core.exe", "easytier-cli.exe", "wintun.dll", "Packet.dll", "WinDivert64.sys", "LICENSE")
    } | ForEach-Object {
        Copy-Item $_.FullName -Destination (Join-Path $InstallDir $_.Name) -Force
    }
    Remove-Item $ExtractTmp -Recurse -Force -ErrorAction SilentlyContinue
    Remove-Item $ZipPath -Force -ErrorAction SilentlyContinue
}

# Stop any previous instance
Get-Process -Name "easytier-core" -ErrorAction SilentlyContinue | Stop-Process -Force
Start-Sleep -Milliseconds 400

function Escape-Toml([string]$s) {
    $e = $s.Replace('\', '\\').Replace('"', '\"')
    return "`"$e`""
}

$seedBytes = [System.Text.Encoding]::UTF8.GetBytes("windows:$Hostname`:$RoomName")
[uint32]$h = 2166136261
foreach ($b in $seedBytes) {
    $h = $h -bxor $b
    $h = [uint32](([uint64]$h * 16777619) -band 0xFFFFFFFF)
}
$oct3 = (($h -shr 8) % 254) + 1
$oct4 = ($h % 252) + 2
$AssignedCidr = "10.126.$oct3.$oct4/16"

$PeerBlocks = ($Peers | ForEach-Object { "[[peer]]`nuri = $(Escape-Toml $_)`n" }) -join "`n"
$Toml = @"
instance_name = "lulu_easytier"
hostname = $(Escape-Toml $Hostname)
ipv4 = "$AssignedCidr"
dhcp = false
listeners = [
  "udp://0.0.0.0:11010",
  "tcp://0.0.0.0:11010",
]

[network_identity]
network_name = $(Escape-Toml $RoomName)
network_secret = $(Escape-Toml $RoomSecret)

$PeerBlocks
[flags]
latency_first = true
bind_device = false
disable_ipv6 = false
disable_p2p = false
disable_udp_hole_punching = false
disable_sym_hole_punching = false
enable_kcp_proxy = false
enable_quic_proxy = false
multi_thread = true
mtu = 1360
"@

[System.IO.File]::WriteAllText($ConfigPath, $Toml, [System.Text.UTF8Encoding]::new($false))

Write-Host "[2/3] Starting easytier-core (Room: $RoomName)..." -ForegroundColor Cyan
Start-Process -FilePath $CoreExe -ArgumentList @("-c", $ConfigPath) -WorkingDirectory $InstallDir -WindowStyle Minimized

Write-Host "[3/3] Waiting for EasyTier virtual IP..." -ForegroundColor Cyan
for ($i = 0; $i -lt 20; $i++) {
    Start-Sleep -Milliseconds 600
    try {
        $out = & $CliExe --output json node 2>$null
        if ($LASTEXITCODE -eq 0 -and $out) {
            $node = $out | ConvertFrom-Json
            $ip = ($node.ipv4_addr -split "/")[0]
            if ($ip) {
                Write-Host ""
                Write-Host "====================================================" -ForegroundColor Green
                Write-Host " EasyTier Ready!  Room: $RoomName" -ForegroundColor Green
                Write-Host " This PC Virtual IP: $ip" -ForegroundColor Green
                Write-Host "====================================================" -ForegroundColor Green
                Write-Host ""
                & $CliExe peer
                exit 0
            }
        }
    } catch {}
}

Write-Host "[WARN] easytier-core is running, run '& `"$CliExe`" peer' in a few seconds to inspect peers." -ForegroundColor Yellow
