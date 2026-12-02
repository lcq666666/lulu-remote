// SPDX-License-Identifier: GPL-3.0-only

import 'dart:io';

/// Detects active Windows proxy TUN adapters (Clash Verge / Mihomo / sing-box /
/// v2rayN) that hijack Tailscale UDP hole-punching and force 300-2000ms DERP
/// relays, and generates safe non-destructive bypass rules that never modify
/// the user's proxy nodes or subscriptions.
class ProxyBypassHelper {
  static const List<String> _tunSignatureTokens = [
    'mihomo',
    'meta tunnel',
    'clash',
    'sing-box',
    'singbox',
    'nekoray',
    'v2ray',
    'flclash',
  ];

  /// Pure parser: returns matched proxy TUN adapter names from `Get-NetAdapter`
  /// or `ipconfig` text output.
  static List<String> detectProxyTunAdapters(String rawOutput) {
    final matches = <String>[];
    for (final line in rawOutput.split(RegExp(r'\r?\n'))) {
      final trimmed = line.trim();
      if (trimmed.isEmpty) continue;
      final lower = trimmed.toLowerCase();
      if (lower.contains('tailscale')) continue;
      if (_tunSignatureTokens.any(lower.contains)) {
        matches.add(trimmed);
      }
    }
    return matches;
  }

  /// Queries active Windows network adapters for proxy TUN interfaces.
  static Future<List<String>> detectActiveWindowsTunAdapters() async {
    if (!Platform.isWindows) return const [];
    try {
      final res = await Process.run(
        'powershell',
        [
          '-NoProfile',
          '-Command',
          'Get-NetAdapter | Where-Object { \$_.Status -eq "Up" } | ForEach-Object { "\$(\$_.Name) (\$(\$_.InterfaceDescription))" }',
        ],
      ).timeout(const Duration(seconds: 4));
      if (res.exitCode != 0) return const [];
      return detectProxyTunAdapters('${res.stdout}');
    } on Object {
      return const [];
    }
  }

  /// Clash Verge Rev / Mihomo Global Extension Script (JavaScript) that
  /// cleanly bypasses Tailscale & Sunshine without touching any user nodes.
  static String generateClashVergeExtensionScript() => '''
// LULU Remote（强哥远程）防代理 TUN 劫持脚本
// 用法：Clash Verge -> 订阅 -> 全局扩展脚本（Merge/Script）粘贴保存即可，不改动任何代理节点
function main(config) {
  config.tun = config.tun || {};
  const exclude = new Set(config.tun["route-exclude-address"] || []);
  exclude.add("100.64.0.0/10");
  exclude.add("192.168.0.0/16");
  exclude.add("10.0.0.0/8");
  exclude.add("172.16.0.0/12");
  config.tun["route-exclude-address"] = Array.from(exclude);

  const bypassRules = [
    "PROCESS-NAME,tailscaled.exe,DIRECT",
    "PROCESS-NAME,tailscale-ipn.exe,DIRECT",
    "PROCESS-NAME,sunshine.exe,DIRECT",
    "IP-CIDR,100.64.0.0/10,DIRECT,no-resolve"
  ];
  const existing = Array.isArray(config.rules) ? config.rules : [];
  config.rules = [
    ...bypassRules.filter((r) => !existing.includes(r)),
    ...existing
  ];
  return config;
}
''';
}
