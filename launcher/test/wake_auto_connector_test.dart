// SPDX-License-Identifier: GPL-3.0-only

import 'package:flutter_test/flutter_test.dart';
import 'package:lulu_remote/services/host_control_service.dart';
import 'package:lulu_remote/services/wake_auto_connector.dart';

void main() {
  group('WakeAutoConnector', () {
    test('sends wake packet and resolves onlineReady once host responds',
        () async {
      var wakeSent = 0;
      var checks = 0;
      var ticks = 0;
      final connector = WakeAutoConnector(
        sendWake: () async => wakeSent++,
        isOnline: () async {
          checks++;
          return checks >= 3;
        },
        pollInterval: const Duration(milliseconds: 5),
        timeout: const Duration(seconds: 2),
      );

      final outcome = await connector.wakeAndWait(onTick: (_) => ticks++);
      expect(outcome, WakeAutoConnectOutcome.onlineReady);
      expect(wakeSent, 1);
      expect(checks, 3);
      expect(ticks, 2);
    });

    test('times out cleanly if host stays offline', () async {
      final connector = WakeAutoConnector(
        sendWake: () async {},
        isOnline: () async => false,
        pollInterval: const Duration(milliseconds: 5),
        timeout: const Duration(milliseconds: 25),
      );

      final outcome = await connector.wakeAndWait();
      expect(outcome, WakeAutoConnectOutcome.timedOut);
    });

    test('supports user cancellation while waiting for boot', () async {
      late WakeAutoConnector connector;
      connector = WakeAutoConnector(
        sendWake: () async {},
        isOnline: () async => false,
        pollInterval: const Duration(milliseconds: 10),
        timeout: const Duration(seconds: 5),
      );

      final outcome = await connector.wakeAndWait(
        onTick: (_) => connector.cancel(),
      );
      expect(outcome, WakeAutoConnectOutcome.cancelled);
    });
  });

  group('DisplayRestoreWatcher', () {
    test('restores displays only on confirmed active -> idle transition',
        () async {
      var restores = 0;
      final watcher = DisplayRestoreWatcher(restore: () async => restores++);

      // Idle or unknown before any stream does not trigger restore.
      await watcher.onSessionSample(false);
      await watcher.onSessionSample(null);
      expect(restores, 0);

      // Active -> unknown does not trigger restore.
      await watcher.onSessionSample(true);
      await watcher.onSessionSample(null);
      expect(restores, 0);

      // Confirmed active -> idle triggers exactly once.
      await watcher.onSessionSample(false);
      await watcher.onSessionSample(false);
      expect(restores, 1);
    });
  });
}
