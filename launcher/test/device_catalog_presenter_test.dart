// SPDX-License-Identifier: GPL-3.0-only

import 'package:flutter_test/flutter_test.dart';
import 'package:lulu_remote/models/device.dart';
import 'package:lulu_remote/services/device_catalog_presenter.dart';
import 'package:lulu_remote/services/mesh_status_service.dart';

void main() {
  test('partitions devices into online and offline groups sorted by favorite and recency', () {
    final d1 = Device(
      id: '1',
      name: 'Alpha',
      meshAddress: '100.65.1.1',
      lastConnectedAt: DateTime(2026, 12, 1, 8),
    );
    final d2 = Device(
      id: '2',
      name: 'Beta',
      meshAddress: '100.65.1.2',
      favorite: true,
      lastConnectedAt: DateTime(2026, 11, 30, 8),
    );
    final d3 = Device(
      id: '3',
      name: 'Gamma',
      meshAddress: '100.65.1.3',
      lastConnectedAt: DateTime(2026, 12, 2, 9),
    );
    final d4 = Device(
      id: '4',
      name: 'Delta',
      meshAddress: '100.65.1.4',
    );

    final partitions = DeviceCatalogPresenter.partition(
      [d1, d2, d3, d4],
      const {
        '1': HostStatus.online,
        '2': HostStatus.online,
        '3': HostStatus.offline,
        '4': HostStatus.unreachable,
      },
    );

    expect(partitions.online.map((d) => d.id).toList(), ['2', '1']);
    expect(partitions.offline.map((d) => d.id).toList(), ['3', '4']);
    expect(DeviceCatalogPresenter.favoriteDevices([d1, d2, d3, d4]).map((d) => d.id).toList(), ['2']);
    expect(DeviceCatalogPresenter.recentDevices([d1, d2, d3, d4]).map((d) => d.id).toList(), ['3', '1', '2']);
  });

  test('parseQuickConnectInput normalizes IP, ports, and warns on Sunshine web port', () {
    final bare = DeviceCatalogPresenter.parseQuickConnectInput('  100.65.15.92 ');
    expect(bare, isNotNull);
    expect(bare!.host, '100.65.15.92');
    expect(bare.sunshinePort, 47989);
    expect(bare.portWarning, isNull);

    final webPort = DeviceCatalogPresenter.parseQuickConnectInput('https://100.65.15.92:47990/');
    expect(webPort, isNotNull);
    expect(webPort!.host, '100.65.15.92');
    expect(webPort.sunshinePort, 47989);
    expect(webPort.portWarning, contains('47989'));

    final customPort = DeviceCatalogPresenter.parseQuickConnectInput('192.168.1.20:48000');
    expect(customPort, isNotNull);
    expect(customPort!.sunshinePort, 48000);
    expect(customPort.portWarning, isNull);

    expect(DeviceCatalogPresenter.parseQuickConnectInput('   '), isNull);
    expect(DeviceCatalogPresenter.parseQuickConnectInput('bad host name'), isNull);
    expect(DeviceCatalogPresenter.parseQuickConnectInput('100.65.15.92:99999'), isNull);
  });
}
