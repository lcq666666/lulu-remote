// SPDX-License-Identifier: GPL-3.0-only

import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:lulu_remote/services/builtin_mesh_service.dart';

void main() {
  final binding = TestWidgetsFlutterBinding.ensureInitialized();
  final messenger = binding.defaultBinaryMessenger;
  const channel = MethodChannel('lulu.remote/mesh');

  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  test('validates Headscale control URLs and pre-auth keys', () {
    expect(BuiltInMeshService.validateControlUrl(''), isNull);
    expect(
      BuiltInMeshService.validateControlUrl('https://hs.lab.edu.cn:8080'),
      isNull,
    );
    expect(
      BuiltInMeshService.validateControlUrl('http://10.0.0.1:8080'),
      isNull,
    );
    expect(BuiltInMeshService.validateControlUrl('ftp://bad.host'), isNotNull);
    expect(BuiltInMeshService.validateControlUrl('not-a-url'), isNotNull);

    expect(BuiltInMeshService.validateAuthKey(''), isNull);
    expect(
      BuiltInMeshService.validateAuthKey('tskey-auth-k1234567890-abcdef'),
      isNull,
    );
    expect(BuiltInMeshService.validateAuthKey('short'), isNotNull);
    expect(
      BuiltInMeshService.validateAuthKey('tskey-auth has space'),
      isNotNull,
    );
  });

  test('parses running mesh status and sorts online Windows peers first',
      () async {
    messenger.setMockMethodCallHandler(channel, (call) async {
      expect(call.method, 'status');
      return {
        'available': true,
        'backendState': 'Running',
        'vpnActive': true,
        'selfIp': '100.64.1.5',
        'selfHostname': 'android-phone',
        'tailnetName': 'lab.ts.net',
        'authUrl': '',
        'controlUrl': '',
        'peers': [
          {
            'hostname': 'offline-win',
            'dnsName': 'offline-win.lab.ts.net.',
            'ip': '100.64.1.10',
            'online': false,
            'os': 'windows',
          },
          {
            'hostname': 'online-linux',
            'dnsName': 'online-linux.lab.ts.net.',
            'ip': '100.64.1.11',
            'online': true,
            'os': 'linux',
          },
          {
            'hostname': 'lab-gpu-win',
            'dnsName': 'lab-gpu-win.lab.ts.net.',
            'ip': '100.64.1.12',
            'online': true,
            'os': 'windows',
          },
        ],
      };
    });

    final service = BuiltInMeshService(isAndroidOverride: true);
    final status = await service.status();
    expect(status.available, isTrue);
    expect(status.isConnected, isTrue);
    expect(status.selfIp, '100.64.1.5');
    expect(status.statusLabel, '已连接');

    final sorted = status.sortedPeers;
    expect(sorted.map((p) => p.hostname), [
      'lab-gpu-win',
      'online-linux',
      'offline-win',
    ]);
  });

  test('connect forwards controlUrl and authKey and rejects invalid inputs',
      () async {
    Map<Object?, Object?>? sentArgs;
    messenger.setMockMethodCallHandler(channel, (call) async {
      expect(call.method, 'connect');
      sentArgs = call.arguments as Map<Object?, Object?>?;
      return {
        'available': true,
        'backendState': 'NeedsLogin',
        'vpnActive': true,
        'authUrl': 'https://hs.lab.edu.cn/register/xyz',
        'controlUrl': 'https://hs.lab.edu.cn',
      };
    });

    final service = BuiltInMeshService(isAndroidOverride: true);
    await expectLater(
      () => service.connect(controlUrl: 'invalid-url'),
      throwsA(isA<FormatException>()),
    );
    await expectLater(
      () => service.connect(authKey: 'too short'),
      throwsA(isA<FormatException>()),
    );

    final status = await service.connect(
      controlUrl: 'https://hs.lab.edu.cn',
      authKey: 'tskey-auth-1234567890abcd',
    );
    expect(sentArgs?['controlUrl'], 'https://hs.lab.edu.cn');
    expect(sentArgs?['authKey'], 'tskey-auth-1234567890abcd');
    expect(status.needsLogin, isTrue);
    expect(status.authUrl, 'https://hs.lab.edu.cn/register/xyz');
  });

  test('non-Android platform reports unavailable without invoking channel',
      () async {
    var called = false;
    messenger.setMockMethodCallHandler(channel, (_) async {
      called = true;
      return null;
    });
    final service = BuiltInMeshService(isAndroidOverride: false);
    final status = await service.status();
    expect(status.available, isFalse);
    expect(called, isFalse);
  });
}
