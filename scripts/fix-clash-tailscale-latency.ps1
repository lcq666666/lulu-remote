# SPDX-License-Identifier: GPL-3.0-only
# LULU Remote (强哥远程) — Windows 延迟与 Clash TUN 劫持一键诊断脚本
# 只读检测本机 Tailscale 通道、活跃代理 TUN 网卡，并输出防劫持配置方案（不修改任何代理订阅或私钥）

$ErrorActionPreference = "Continue"

Write-Host "=================================================" -ForegroundColor Cyan
Write-Host "  LULU Remote 网络延迟 / Clash TUN 冲突诊断工具" -ForegroundColor Cyan
Write-Host "=================================================" -ForegroundColor Cyan

$adapters = Get-NetAdapter | Where-Object { $_.Status -eq 'Up' }
$tunHits = $adapters | Where-Object {
    ($_.Name -match 'Mihomo|Clash|sing-box|FlClash|v2ray|Meta') -or
    ($_.InterfaceDescription -match 'Meta Tunnel|Clash|sing-box|Wintun')
} | Where-Object { $_.Name -notmatch 'Tailscale' }

Write-Host "`n[1/3] 活跃代理 TUN 虚拟网卡检测：" -ForegroundColor Yellow
if ($tunHits) {
    $tunHits | Select-Object Name, InterfaceDescription | Format-Table -AutoSize
    Write-Host ">>> 检测到代理 TUN 模式正在运行！默认会劫持 Tailscale UDP 打洞，导致被迫走 300-2000ms 海外 DERP 中继。" -ForegroundColor Red
} else {
    Write-Host "未检测到冲突的代理 TUN 网卡。" -ForegroundColor Green
}

Write-Host "`n[2/3] Tailscale 节点与中继状态：" -ForegroundColor Yellow
$ts = Get-Command tailscale -ErrorAction SilentlyContinue | Select-Object -ExpandProperty Source
if (-not $ts -and (Test-Path "C:\Program Files\Tailscale\tailscale.exe")) {
    $ts = "C:\Program Files\Tailscale\tailscale.exe"
}
if ($ts) {
    & $ts status
} else {
    Write-Host "本机未找到 tailscale.exe。" -ForegroundColor DarkYellow
}

Write-Host "`n[3/3] 本机物理局域网 IPv4（手机同 Wi-Fi 下可自动 3-10ms 直连）：" -ForegroundColor Yellow
Get-NetIPAddress -AddressFamily IPv4 |
    Where-Object { $_.IPAddress -notlike '127.*' -and $_.IPAddress -notlike '169.254.*' -and $_.InterfaceAlias -notmatch 'Mihomo|vEthernet|Tailscale' } |
    Select-Object InterfaceAlias, IPAddress | Format-Table -AutoSize

Write-Host "`n================ 推荐放行方案 ================" -ForegroundColor Cyan
Write-Host "在 Clash Verge -> 订阅 -> 全局扩展脚本 中粘贴以下内容并保存（不改动任何节点）："
Write-Host @'

function main(config) {
  config.tun = config.tun || {};
  const exclude = new Set(config.tun["route-exclude-address"] || []);
  ["100.64.0.0/10", "192.168.0.0/16", "10.0.0.0/8", "172.16.0.0/12"].forEach(c => exclude.add(c));
  config.tun["route-exclude-address"] = Array.from(exclude);

  const bypass = [
    "PROCESS-NAME,tailscaled.exe,DIRECT",
    "PROCESS-NAME,tailscale-ipn.exe,DIRECT",
    "PROCESS-NAME,sunshine.exe,DIRECT",
    "IP-CIDR,100.64.0.0/10,DIRECT,no-resolve"
  ];
  const rules = Array.isArray(config.rules) ? config.rules : [];
  config.rules = [...bypass.filter(r => !rules.includes(r)), ...rules];
  return config;
}
'@ -ForegroundColor Gray
