// SPDX-License-Identifier: GPL-3.0-only

import 'package:flutter_test/flutter_test.dart';
import 'package:lulu_remote/models/device.dart';
import 'package:lulu_remote/services/endpoint_selector.dart';

void main() {
  group('Device multi-endpoint & NetworkKind detection', () {
    test('detects LAN, Tailscale, and NatPierce addresses accurately', () {
      expect(NetworkKind.detect('192.168.1.20'), NetworkKind.lan);
      expect(NetworkKind.detect('172.16.4.8'), NetworkKind.lan);
      expect(NetworkKind.detect('100.100.10.2'), NetworkKind.tailscale);
      expect(NetworkKind.detect('10.147.20.5'), NetworkKind.natpierce);
      expect(NetworkKind.detect('8.8.8.8'), isNull);
    });

    test('serializes alternateAddresses and deduplicates candidates', () {
      final device = Device(
        id: 'pc-1',
        name: 'Lab PC',
        meshAddress: '100.64.0.10',
        alternateAddresses: const ['192.168.1.50', '100.64.0.10', ' 10.10.0.5 '],
        autoUnlockEnabled: true,
      );
      final roundTrip = Device.fromJson(device.toJson());
      expect(roundTrip.autoUnlockEnabled, isTrue);
      expect(roundTrip.candidateAddresses, [
        '100.64.0.10',
        '192.168.1.50',
        '10.10.0.5',
      ]);
    });
  });

  group('EndpointSelector', () {
    test('picks lowest-RTT reachable route and prefers LAN on close ties', () async {
      final device = Device(
        id: 'pc-lab',
        name: 'Lab Workstation',
        meshAddress: '100.64.1.8',
        network: NetworkKind.tailscale,
        alternateAddresses: const ['192.168.1.88', '10.147.18.9'],
      );
      final latencies = <String, Duration?>{
        '100.64.1.8': const Duration(milliseconds: 14),
        '192.168.1.88': const Duration(milliseconds: 18),
        '10.147.18.9': const Duration(milliseconds: 42),
      };
      final selector = EndpointSelector(
        probe: (addr, port, timeout) async => latencies[addr],
      );
      final selection = await selector.selectBest(device);
      expect(selection, isNotNull);
      // 18ms LAN - 8ms bonus = 10ms effective < 14ms Tailscale
      expect(selection!.best.address, '192.168.1.88');
      expect(selection.best.network, NetworkKind.lan);

      final resolved = selection.applyTo(device);
      expect(resolved.meshAddress, '192.168.1.88');
      expect(resolved.network, NetworkKind.lan);
    });

    test('falls back cleanly to Tailscale when LAN is unreachable away from home', () async {
      final device = Device(
        id: 'pc-home',
        name: 'Home PC',
        meshAddress: '192.168.1.25',
        network: NetworkKind.lan,
        alternateAddresses: const ['100.90.1.5', '10.20.0.4'],
      );
      final latencies = <String, Duration?>{
        '192.168.1.25': null,
        '100.90.1.5': const Duration(milliseconds: 22),
        '10.20.0.4': const Duration(milliseconds: 35),
      };
      final selector = EndpointSelector(
        probe: (addr, port, timeout) async => latencies[addr],
      );
      final selection = await selector.selectBest(device);
      expect(selection, isNotNull);
      expect(selection!.best.address, '100.90.1.5');
      expect(selection.best.network, NetworkKind.tailscale);
    });

    test('returns null when every candidate endpoint is offline', () async {
      final device = Device(
        id: 'pc-off',
        name: 'Offline PC',
        meshAddress: '100.64.0.99',
        alternateAddresses: const ['192.168.1.99'],
      );
      final selector = EndpointSelector(
        probe: (addr, port, timeout) async => null,
      );
      expect(await selector.selectBest(device), isNull);
    });
  });
}
