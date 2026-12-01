// SPDX-License-Identifier: GPL-3.0-only

import 'dart:math';

import 'package:flutter_secure_storage/flutter_secure_storage.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:lulu_remote/models/device.dart';
import 'package:lulu_remote/models/quality_preset.dart';
import 'package:lulu_remote/services/sunshine_session_client.dart';
import 'package:xml/xml.dart';

void main() {
  final device = Device(
    id: 'host-1',
    name: 'LAB-PC',
    meshAddress: '100.64.1.10',
    appName: 'Desktop',
  );

  setUp(() {
    FlutterSecureStorage.setMockInitialValues({
      'lulu_client_cert_pem': 'dummy-cert',
      'lulu_client_key_pem': 'dummy-key',
      'lulu_uniqueid': '0123456789abcdef',
      'lulu_host-1_server_cert_hex': '3082010a',
    });
  });

  test('prompts for pairing when stored identity or server cert is missing',
      () async {
    FlutterSecureStorage.setMockInitialValues({});
    final client = SunshineSessionClient();
    await expectLater(
      client.startOrResume(device: device, preset: QualityPreset.office1080),
      throwsA(isA<SunshineSessionException>()
          .having((e) => e.needsPairing, 'needsPairing', isTrue)),
    );
  });

  test('resolves applist and calls /launch with extra query params', () async {
    final visited = <Uri>[];
    final client = SunshineSessionClient(random: Random(42));
    final session = await client.startOrResume(
      device: device,
      preset: QualityPreset.office1080,
      extraQueryParameters: '&corever=1&foo=bar',
      plainFetcherOverride: (uri) async {
        visited.add(uri);
        return XmlDocument.parse(
            '<root status_code="200"><HttpsPort>47984</HttpsPort></root>');
      },
      tlsFetcherOverride: (uri) async {
        visited.add(uri);
        if (uri.path == '/serverinfo') {
          return XmlDocument.parse(
            '<root status_code="200">'
            '<PairStatus>1</PairStatus>'
            '<appversion>7.1.431.-1</appversion>'
            '<GfeVersion>3.23.0.74</GfeVersion>'
            '<ServerCodecModeSupport>257</ServerCodecModeSupport>'
            '<currentgame>0</currentgame>'
            '</root>',
          );
        }
        if (uri.path == '/applist') {
          return XmlDocument.parse(
            '<root status_code="200">'
            '<App><AppTitle>Steam</AppTitle><ID>100</ID></App>'
            '<App><AppTitle>Desktop</AppTitle><ID>881448767</ID></App>'
            '</root>',
          );
        }
        if (uri.path == '/launch') {
          return XmlDocument.parse(
            '<root status_code="200">'
            '<sessionUrl0>rtsp://100.64.1.10:48010</sessionUrl0>'
            '</root>',
          );
        }
        fail('Unexpected path: ${uri.path}');
      },
    );

    expect(session.appId, 881448767);
    expect(session.resumed, isFalse);
    expect(session.appVersion, '7.1.431.-1');
    expect(session.rtspSessionUrl, 'rtsp://100.64.1.10:48010');
    expect(session.serverCodecModeSupport, 257);
    expect(session.riKeyHex.length, 32);

    final launchUri = visited.last;
    expect(launchUri.path, '/launch');
    expect(launchUri.queryParameters['appid'], '881448767');
    expect(launchUri.queryParameters['mode'], '1920x1080x60');
    expect(launchUri.queryParameters['corever'], '1');
    expect(launchUri.queryParameters['foo'], 'bar');
  });

  test('calls /resume when target app is already running on host', () async {
    final launchedPaths = <String>[];
    final pairedDevice = device.copyWith(paired: true, appId: 881448767);
    final client = SunshineSessionClient(random: Random(7));
    final session = await client.startOrResume(
      device: pairedDevice,
      preset: QualityPreset.smooth720,
      plainFetcherOverride: (_) async => XmlDocument.parse(
          '<root status_code="200"><HttpsPort>47984</HttpsPort></root>'),
      tlsFetcherOverride: (uri) async {
        launchedPaths.add(uri.path);
        if (uri.path == '/serverinfo') {
          return XmlDocument.parse(
            '<root status_code="200">'
            '<PairStatus>1</PairStatus>'
            '<appversion>7.1.431.-1</appversion>'
            '<currentgame>881448767</currentgame>'
            '</root>',
          );
        }
        return XmlDocument.parse(
          '<root status_code="200">'
          '<sessionUrl0>rtsp://100.64.1.10:48010</sessionUrl0>'
          '</root>',
        );
      },
    );

    expect(session.resumed, isTrue);
    expect(launchedPaths, ['/serverinfo', '/resume']);
  });

  test('rejects unpaired host status with needsPairing flag', () async {
    final client = SunshineSessionClient();
    await expectLater(
      client.startOrResume(
        device: device,
        preset: QualityPreset.office1080,
        plainFetcherOverride: (_) async => XmlDocument.parse(
            '<root status_code="200"><HttpsPort>47984</HttpsPort></root>'),
        tlsFetcherOverride: (_) async => XmlDocument.parse(
            '<root status_code="200"><PairStatus>0</PairStatus></root>'),
      ),
      throwsA(isA<SunshineSessionException>()
          .having((e) => e.needsPairing, 'needsPairing', isTrue)),
    );
  });
}
