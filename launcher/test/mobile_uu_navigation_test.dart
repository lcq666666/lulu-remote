// SPDX-License-Identifier: GPL-3.0-only

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:lulu_remote/app.dart';
import 'package:lulu_remote/models/device.dart';
import 'package:lulu_remote/services/device_catalog_presenter.dart';
import 'package:lulu_remote/services/mesh_status_service.dart';
import 'package:lulu_remote/services/sunshine_session_client.dart';
import 'package:lulu_remote/screens/device_detail_screen.dart';
import 'package:lulu_remote/widgets/mobile_device_tile.dart';
import 'package:lulu_remote/widgets/quick_connect_tab.dart';

void main() {
  testWidgets('MobileDeviceTile renders compact online row without overflow',
      (tester) async {
    await tester.binding.setSurfaceSize(const Size(360, 640));
    addTearDown(() => tester.binding.setSurfaceSize(null));

    var tapped = false;
    final device = Device(
      id: 'pc-1',
      name: 'CHIQIANG-PC',
      meshAddress: '100.65.15.92',
      paired: true,
      favorite: true,
    );

    await tester.pumpWidget(MaterialApp(
      theme: LuluTheme.lightTheme,
      home: Scaffold(
        body: Padding(
          padding: const EdgeInsets.all(16),
          child: MobileDeviceTile(
            device: device,
            status: HostStatus.online,
            responseTime: const Duration(milliseconds: 18),
            onTap: () => tapped = true,
          ),
        ),
      ),
    ));

    expect(find.text('CHIQIANG-PC'), findsOneWidget);
    expect(find.text('在线'), findsOneWidget);
    expect(find.textContaining('18 ms'), findsOneWidget);
    await tester.tap(find.byType(MobileDeviceTile));
    expect(tapped, isTrue);
    expect(tester.takeException(), isNull);
  });

  testWidgets('DeviceDetailScreen exposes 进入桌面, 4-bar tools, and Sunshine Quick Launch',
      (tester) async {
    await tester.binding.setSurfaceSize(const Size(390, 844));
    addTearDown(() => tester.binding.setSurfaceSize(null));

    var connected = false;
    var watched = false;
    var browsedFiles = false;
    var openedHostControl = false;
    SunshineAppEntry? launchedApp;

    final device = Device(
      id: 'pc-1',
      name: 'CHIQIANG-PC',
      meshAddress: '100.65.15.92',
      paired: true,
    );

    await tester.pumpWidget(MaterialApp(
      theme: LuluTheme.lightTheme,
      home: DeviceDetailScreen(
        device: device,
        status: HostStatus.online,
        responseTime: const Duration(milliseconds: 14),
        onConnect: () async => connected = true,
        onWatchOnly: () async => watched = true,
        onBrowseFiles: () async => browsedFiles = true,
        onHostControl: () async => openedHostControl = true,
        onManageUnlock: () async {},
        onTransfer: () async {},
        onEdit: () async => null,
        onDelete: () async => false,
        onToggleFavorite: (fav) async => device.copyWith(favorite: fav),
        onFetchApps: (_) async => const [
          SunshineAppEntry(id: 1, title: 'Desktop'),
          SunshineAppEntry(id: 2, title: 'Steam'),
        ],
        onLaunchApp: (app) async => launchedApp = app,
      ),
    ));
    await tester.pumpAndSettle();

    expect(find.text('进入桌面'), findsOneWidget);
    expect(find.text('文件传输'), findsOneWidget);
    expect(find.text('观看模式'), findsOneWidget);
    expect(find.text('主机控制'), findsOneWidget);
    expect(find.text('更多'), findsOneWidget);
    expect(find.text('Steam'), findsOneWidget);

    await tester.tap(find.text('进入桌面'));
    await tester.pumpAndSettle();
    expect(connected, isTrue);

    await tester.tap(find.text('文件传输'));
    await tester.pumpAndSettle();
    expect(browsedFiles, isTrue);

    await tester.tap(find.text('观看模式'));
    await tester.pumpAndSettle();
    expect(watched, isTrue);

    await tester.tap(find.text('主机控制'));
    await tester.pumpAndSettle();
    expect(openedHostControl, isTrue);

    await tester.tap(find.text('Steam'));
    await tester.pumpAndSettle();
    expect(launchedApp?.id, 2);
    expect(tester.takeException(), isNull);
  });

  testWidgets('QuickConnectTab submits parsed host and toggles 最近连接 / 收藏设备',
      (tester) async {
    await tester.binding.setSurfaceSize(const Size(390, 844));
    addTearDown(() => tester.binding.setSurfaceSize(null));

    QuickConnectTarget? submitted;
    final favDevice = Device(
      id: 'fav-1',
      name: 'Lab-Workstation',
      meshAddress: '100.65.15.92',
      paired: true,
      favorite: true,
      lastConnectedAt: DateTime(2026, 12, 2, 8),
    );

    await tester.pumpWidget(MaterialApp(
      theme: LuluTheme.lightTheme,
      home: Scaffold(
        body: QuickConnectTab(
          devices: [favDevice],
          statuses: const {'fav-1': HostStatus.online},
          responseTimes: const {'fav-1': Duration(milliseconds: 12)},
          previews: const {},
          connectingId: null,
          onQuickConnect: (target) => submitted = target,
          onOpenDevice: (_) {},
        ),
      ),
    ));

    await tester.enterText(find.byType(TextField), '100.65.15.92:47990');
    await tester.pump();
    await tester.tap(find.text('开始远控'));
    await tester.pump();

    expect(submitted, isNotNull);
    expect(submitted!.host, '100.65.15.92');
    expect(submitted!.sunshinePort, 47989);
    expect(submitted!.portWarning, isNotNull);

    await tester.tap(find.text('收藏设备'));
    await tester.pump();
    expect(find.text('Lab-Workstation'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });
}
