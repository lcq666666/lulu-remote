// SPDX-License-Identifier: GPL-3.0-only

import 'package:flutter_test/flutter_test.dart';
import 'package:lulu_remote/services/proxy_bypass_helper.dart';

void main() {
  test('detectProxyTunAdapters flags Mihomo/Clash TUN while ignoring Tailscale', () {
    const sample = '''
Mihomo (Meta Tunnel)
Tailscale (Tailscale Tunnel)
WLAN (MediaTek Wi-Fi 6)
Clash (Clash Tunnel)
''';
    final hits = ProxyBypassHelper.detectProxyTunAdapters(sample);
    expect(hits, ['Mihomo (Meta Tunnel)', 'Clash (Clash Tunnel)']);
  });

  test('generateClashVergeExtensionScript includes Tailscale & Sunshine DIRECT rules', () {
    final script = ProxyBypassHelper.generateClashVergeExtensionScript();
    expect(script, contains('100.64.0.0/10'));
    expect(script, contains('PROCESS-NAME,tailscaled.exe,DIRECT'));
    expect(script, contains('PROCESS-NAME,sunshine.exe,DIRECT'));
    expect(script, contains('function main(config)'));
  });
}
