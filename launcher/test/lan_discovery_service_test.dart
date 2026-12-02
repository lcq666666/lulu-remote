// SPDX-License-Identifier: GPL-3.0-only

import 'package:flutter_test/flutter_test.dart';
import 'package:lulu_remote/models/device.dart';
import 'package:lulu_remote/services/lan_discovery_service.dart';

void main() {
  test('merges matching LAN Sunshine IP into candidateAddresses by hostname', () {
    final device = Device(
      id: 'pc-1',
      name: 'CHIQIANG-PC',
      meshAddress: '100.65.153.92',
    );
    final updated = LanDiscoveryService.mergeDiscoveredCandidates(
      device,
      const [
        LanDiscoveredHost(name: 'OTHER-PC', host: '192.168.124.20', port: 47989),
        LanDiscoveredHost(name: 'chiqiang-pc', host: '192.168.124.9', port: 47989),
      ],
    );
    expect(updated.alternateAddresses, contains('192.168.124.9'));
    expect(updated.alternateAddresses, isNot(contains('192.168.124.20')));
    expect(updated.candidateAddresses, ['100.65.153.92', '192.168.124.9']);
  });

  test('includes sole LAN Sunshine host as candidate when user gave custom alias', () {
    final device = Device(
      id: 'pc-2',
      name: '我的台式机',
      meshAddress: '100.65.153.92',
    );
    final updated = LanDiscoveryService.mergeDiscoveredCandidates(
      device,
      const [
        LanDiscoveredHost(name: 'DESKTOP-XYZ', host: '10.138.195.208', port: 47989),
      ],
    );
    expect(updated.alternateAddresses, ['10.138.195.208']);
  });
}
