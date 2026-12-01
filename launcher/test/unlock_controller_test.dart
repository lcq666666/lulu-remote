// SPDX-License-Identifier: GPL-3.0-only

import 'package:flutter_secure_storage/flutter_secure_storage.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:lulu_remote/services/secure_store.dart';
import 'package:lulu_remote/services/unlock_controller.dart';

void main() {
  group('UnlockController safety & state machine', () {
    test('skips injection when host desktop is already unlocked', () async {
      final events = <String>[];
      final controller = UnlockController(
        readSecret: () async => 'secret-pin',
        sendWakeKey: () async => events.add('wake'),
        sendSecretText: (s) async => events.add('text:$s'),
        sendSubmitKey: () async => events.add('enter'),
        checkLocked: () async => false,
        wakeDelay: Duration.zero,
        submitDelay: Duration.zero,
        verifyDelay: Duration.zero,
      );

      final outcome = await controller.attemptUnlock(automatic: true);
      expect(outcome, UnlockOutcome.alreadyUnlocked);
      expect(events, isEmpty);
      expect(controller.hasAutoAttempted, isFalse);
    });

    test('auto-unlocks once on locked screen and enforces single-attempt cap',
        () async {
      final events = <String>[];
      var locked = true;
      final controller = UnlockController(
        readSecret: () async => 'MyLabPass!23',
        sendWakeKey: () async => events.add('wake'),
        sendSecretText: (s) async => events.add('text:${s.length}'),
        sendSubmitKey: () async {
          events.add('enter');
          locked = false;
        },
        checkLocked: () async => locked,
        wakeDelay: Duration.zero,
        submitDelay: Duration.zero,
        verifyDelay: Duration.zero,
      );

      final first = await controller.attemptUnlock(automatic: true);
      expect(first, UnlockOutcome.succeeded);
      expect(events, ['wake', 'text:12', 'enter']);
      expect(controller.hasAutoAttempted, isTrue);

      // Even if re-locked, automatic unlock must NOT fire a second time in the same session.
      locked = true;
      events.clear();
      final second = await controller.attemptUnlock(automatic: true);
      expect(second, UnlockOutcome.skippedAlreadyAttempted);
      expect(events, isEmpty);
    });

    test('falls back to manual if password does not unlock host', () async {
      final events = <String>[];
      final controller = UnlockController(
        readSecret: () async => 'wrong-pass',
        sendWakeKey: () async => events.add('wake'),
        sendSecretText: (_) async => events.add('text'),
        sendSubmitKey: () async => events.add('enter'),
        checkLocked: () async => true,
        wakeDelay: Duration.zero,
        submitDelay: Duration.zero,
        verifyDelay: Duration.zero,
      );

      final outcome = await controller.attemptUnlock(automatic: true);
      expect(outcome, UnlockOutcome.failedFallbackManual);
      expect(events, ['wake', 'text', 'enter']);

      // Second auto attempt refused to avoid Windows account lockout.
      expect(
        await controller.attemptUnlock(automatic: true),
        UnlockOutcome.skippedAlreadyAttempted,
      );

      // Resetting for a new session allows one fresh attempt again.
      controller.resetSession();
      expect(controller.hasAutoAttempted, isFalse);
    });

    test('returns missingSecret cleanly when no credential is saved', () async {
      final controller = UnlockController(
        readSecret: () async => null,
        sendWakeKey: () async {},
        sendSecretText: (_) async {},
        sendSubmitKey: () async {},
        checkLocked: () async => true,
        wakeDelay: Duration.zero,
        submitDelay: Duration.zero,
        verifyDelay: Duration.zero,
      );
      expect(
        await controller.attemptUnlock(automatic: false),
        UnlockOutcome.missingSecret,
      );
    });
  });

  group('SecureStore unlock credential isolation', () {
    test('stores, reads, and wipes unlock secret on device delete', () async {
      final memory = <String, String>{};
      final store = SecureStore(storage: _MemorySecureStorage(memory));

      expect(await store.readUnlockSecret('dev-1'), isNull);
      await store.writeUnlockSecret('dev-1', '123456');
      await store.writeUnlockSecret('dev-2', 'abcdef');
      expect(await store.readUnlockSecret('dev-1'), '123456');
      expect(await store.readUnlockSecret('dev-2'), 'abcdef');

      await store.deleteDeviceSecrets('dev-1');
      expect(await store.readUnlockSecret('dev-1'), isNull);
      expect(await store.readUnlockSecret('dev-2'), 'abcdef');

      await store.deleteUnlockSecret('dev-2');
      expect(await store.readUnlockSecret('dev-2'), isNull);
    });
  });
}

class _MemorySecureStorage extends FlutterSecureStorage {
  const _MemorySecureStorage(this._data);
  final Map<String, String> _data;

  @override
  Future<String?> read({
    required String key,
    IOSOptions? iOptions,
    AndroidOptions? aOptions,
    LinuxOptions? lOptions,
    WebOptions? webOptions,
    MacOsOptions? mOptions,
    WindowsOptions? wOptions,
  }) async =>
      _data[key];

  @override
  Future<void> write({
    required String key,
    required String? value,
    IOSOptions? iOptions,
    AndroidOptions? aOptions,
    LinuxOptions? lOptions,
    WebOptions? webOptions,
    MacOsOptions? mOptions,
    WindowsOptions? wOptions,
  }) async {
    if (value == null) {
      _data.remove(key);
    } else {
      _data[key] = value;
    }
  }

  @override
  Future<void> delete({
    required String key,
    IOSOptions? iOptions,
    AndroidOptions? aOptions,
    LinuxOptions? lOptions,
    WebOptions? webOptions,
    MacOsOptions? mOptions,
    WindowsOptions? wOptions,
  }) async {
    _data.remove(key);
  }
}
