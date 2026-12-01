// SPDX-License-Identifier: GPL-3.0-only

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:lulu_remote/models/device.dart';
import 'package:lulu_remote/services/windows_capsule_controller.dart';
import 'package:lulu_remote/widgets/windows_session_capsule.dart';

void main() {
  group('WindowsCapsuleController & WindowsSessionCapsule', () {
    test('manages session enter, compact toggle, telemetry, and exit cleanup',
        () async {
      final modeCalls = <(bool, bool)>[];
      final controller = WindowsCapsuleController(
        applyWindowMode: (enabled, compact) async =>
            modeCalls.add((enabled, compact)),
      );
      addTearDown(controller.dispose);

      final host = Device(
        id: 'pc-win',
        name: 'Workstation',
        meshAddress: '100.64.0.10',
      );
      await controller.enterSession(host, hasControlCode: true);
      expect(controller.value.isActive, isTrue);
      expect(controller.value.compact, isFalse);
      expect(modeCalls.last, (true, false));

      await controller.toggleCompact();
      expect(controller.value.compact, isTrue);
      expect(modeCalls.last, (true, true));

      controller.updatePrivacy(true);
      controller.updateTelemetry(cpuPercent: 42);
      expect(controller.value.privacyActive, isTrue);
      expect(controller.value.hostCpuPercent, 42);

      await controller.exitSession();
      expect(controller.value.isActive, isFalse);
      expect(modeCalls.last, (false, false));
    });

    testWidgets('renders expanded and compact collaboration capsule states',
        (tester) async {
      var privacyTapped = false;
      final device = Device(
        id: 'pc-1',
        name: 'Lab PC',
        meshAddress: '192.168.1.50',
      );

      await tester.pumpWidget(
        MaterialApp(
          home: Scaffold(
            body: WindowsSessionCapsule(
              state: WindowsCapsuleState(
                activeDevice: device,
                hasControlCode: true,
                hostCpuPercent: 28,
              ),
              onToggleCompact: () {},
              onTogglePrivacy: () => privacyTapped = true,
              onAdaptiveResolution: () {},
              onOpenFiles: () {},
              onSyncClipboard: () {},
              onSendSas: () {},
              onLockHost: () {},
              onRestoreMainWindow: () {},
            ),
          ),
        ),
      );

      expect(find.textContaining('Lab PC'), findsOneWidget);
      expect(find.textContaining('CPU 28%'), findsOneWidget);
      await tester.tap(find.byTooltip('开启防窥屏'));
      expect(privacyTapped, isTrue);
    });
  });
}
