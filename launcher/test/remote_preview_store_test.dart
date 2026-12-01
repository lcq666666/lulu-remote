// SPDX-License-Identifier: GPL-3.0-only

import 'dart:io';
import 'dart:typed_data';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:lulu_remote/app.dart';
import 'package:lulu_remote/models/device.dart';
import 'package:lulu_remote/services/mesh_status_service.dart';
import 'package:lulu_remote/services/remote_preview_store.dart';
import 'package:lulu_remote/widgets/device_card.dart';
import 'package:lulu_remote/widgets/lulu_ui.dart';
import 'package:shared_preferences/shared_preferences.dart';

// Minimal valid 1x1 transparent PNG.
final _samplePng = Uint8List.fromList([
  0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D,
  0x49, 0x48, 0x44, 0x52, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
  0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, 0xC4, 0x89, 0x00, 0x00, 0x00,
  0x0A, 0x49, 0x44, 0x41, 0x54, 0x78, 0x9C, 0x63, 0x00, 0x01, 0x00, 0x00,
  0x05, 0x00, 0x01, 0x0D, 0x0A, 0x2D, 0xB4, 0x00, 0x00, 0x00, 0x00, 0x49,
  0x45, 0x4E, 0x44, 0xAE, 0x42, 0x60, 0x82,
]);

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  late Directory tempDir;

  setUp(() {
    SharedPreferences.setMockInitialValues({});
    tempDir = Directory.systemTemp.createTempSync('lulu-preview-test-');
  });

  tearDown(() {
    if (tempDir.existsSync()) {
      tempDir.deleteSync(recursive: true);
    }
  });

  test('preview saving defaults to off and rejects writes until enabled',
      () async {
    final store = RemotePreviewStore(directory: tempDir);
    expect(await store.isEnabled(), isFalse);
    expect(await store.savePreview('pc-1', _samplePng), isFalse);
    expect(await store.loadPreview('pc-1'), isNull);
  });

  test('saves, loads, isolates ids, rejects invalid images and clears on off',
      () async {
    final store = RemotePreviewStore(directory: tempDir);
    await store.setEnabled(true);
    expect(await store.isEnabled(), isTrue);

    expect(
        await store.savePreview('pc-1', Uint8List.fromList([1, 2, 3, 4])),
        isFalse);
    expect(
        await store.savePreview(
            'pc-1', Uint8List(RemotePreviewStore.maxPreviewBytes + 1)),
        isFalse);

    expect(await store.savePreview('../escape/pc-1', _samplePng), isTrue);
    expect(await store.savePreview('pc-2', _samplePng), isTrue);

    final loaded = await store.loadAll(['../escape/pc-1', 'pc-2', 'missing']);
    expect(loaded.keys, unorderedEquals(['../escape/pc-1', 'pc-2']));
    expect(loaded['../escape/pc-1']!.parent.path, tempDir.path);

    await store.deletePreview('pc-2');
    expect(await store.loadPreview('pc-2'), isNull);
    expect(await store.loadPreview('../escape/pc-1'), isNotNull);

    await store.setEnabled(false);
    expect(await store.loadPreview('../escape/pc-1'), isNull);
    expect(tempDir.listSync(), isEmpty);
  });

  testWidgets('visual 16:9 device card renders preview, group badge and status',
      (tester) async {
    final file = File('${tempDir.path}${Platform.pathSeparator}card.png')
      ..writeAsBytesSync(_samplePng);
    final device = Device(
      id: 'lab-1',
      name: 'LAB-PC',
      nickname: '实验台主力机',
      group: '实验室',
      meshAddress: '100.64.1.10',
      paired: true,
    );
    await tester.pumpWidget(MaterialApp(
      theme: LuluTheme.lightTheme,
      home: Scaffold(
        body: SizedBox(
          width: 340,
          child: DeviceCard(
            device: device,
            status: HostStatus.online,
            responseTime: const Duration(milliseconds: 14),
            previewFile: file,
            connecting: false,
            onConnect: () {},
          ),
        ),
      ),
    ));

    expect(find.text('实验台主力机'), findsOneWidget);
    expect(find.text('实验室'), findsOneWidget);
    expect(find.text('14 ms'), findsOneWidget);
    expect(find.byType(Image), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets('LuluSegmentedControl forwards selection changes', (tester) async {
    var selected = 'a';
    await tester.pumpWidget(MaterialApp(
      theme: LuluTheme.lightTheme,
      home: StatefulBuilder(
        builder: (context, setState) => Scaffold(
          body: LuluSegmentedControl<String>(
            options: const [
              LuluSegmentedOption(value: 'a', label: '流畅'),
              LuluSegmentedOption(value: 'b', label: '高清'),
            ],
            selected: selected,
            onSelected: (value) => setState(() => selected = value),
          ),
        ),
      ),
    ));

    await tester.tap(find.text('高清'));
    await tester.pumpAndSettle();
    expect(selected, 'b');
    expect(tester.takeException(), isNull);
  });
}
