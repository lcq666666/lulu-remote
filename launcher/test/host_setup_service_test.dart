// SPDX-License-Identifier: GPL-3.0-only

import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:lulu_remote/services/host_setup_service.dart';

void main() {
  final binding = TestWidgetsFlutterBinding.ensureInitialized();
  final messenger = binding.defaultBinaryMessenger;
  const channel = MethodChannel('lulu.remote/launch');
  final service = HostSetupService();

  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  test('Android checks verify built-in Moonlight stream engine and mesh without Play Store requirement',
      () async {
    var meshConnected = false;
    var easyTierConnected = false;
    messenger.setMockMethodCallHandler(channel, (call) async {
      expect(call.method, 'androidConnectionApps');
      expect(call.arguments, isNull);
      return {
        'builtinStream': true,
        'builtinEasyTier': true,
        'builtinEasyTierConnected': easyTierConnected,
        'builtinEasyTierIp': easyTierConnected ? '10.126.126.2' : '',
        'builtinMesh': true,
        'builtinMeshConnected': meshConnected,
        'builtinMeshIp': meshConnected ? '100.64.0.8' : '',
        'tailscale': false,
        'zerotier': false,
        'natpierce': false,
      };
    });

    final before = await service.runAndroidChecks();
    expect(before.length, 4);
    expect(before[0].ok, isTrue);
    expect(before[0].optional, isFalse);
    expect(before[0].detail, contains('无需额外安装外部 Moonlight'));
    expect(before[0].fixUrl, isNull);

    expect(before[1].ok, isTrue);
    expect(before[1].optional, isTrue);
    expect(before[1].detail, contains('EasyTier'));

    expect(before[2].ok, isTrue);
    expect(before[2].optional, isTrue);
    expect(before[2].detail, contains('无需应用商店'));

    // External overlay apps are strictly optional and use direct browser download URLs (not market://).
    expect(before[3].ok, isFalse);
    expect(before[3].optional, isTrue);
    expect(before[3].fixUrl?.scheme, 'https');

    easyTierConnected = true;
    meshConnected = true;
    final after = await service.runAndroidChecks();
    expect(after[1].detail, contains('10.126.126.2'));
    expect(after[2].detail, contains('100.64.0.8'));
  });

  test('Android checks report unknown gracefully when native handler is missing or fails',
      () async {
    expect(
      (await service.runAndroidChecks()).map((c) => c.ok),
      [null, null, null, null],
    );
    messenger.setMockMethodCallHandler(channel, (_) async {
      throw PlatformException(code: 'probe_failed');
    });
    expect(
      (await service.runAndroidChecks()).map((c) => c.ok),
      [null, null, null, null],
    );
  });

  test('Android checks recognize installed external overlay apps as optional bonus',
      () async {
    messenger.setMockMethodCallHandler(
      channel,
      (_) async => {
        'builtinStream': true,
        'builtinEasyTier': true,
        'builtinMesh': true,
        'tailscale': false,
        'zerotier': true,
        'natpierce': true,
      },
    );
    final rows = await service.runAndroidChecks();
    expect(rows[3].ok, isTrue);
    expect(rows[3].detail, contains('ZeroTier'));
    expect(rows[3].detail, contains('皎月连'));
  });
}
