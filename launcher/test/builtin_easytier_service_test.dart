// SPDX-License-Identifier: GPL-3.0-only

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:lulu_remote/models/device.dart';
import 'package:lulu_remote/services/builtin_easytier_service.dart';
import 'package:lulu_remote/services/secure_store.dart';
import 'package:lulu_remote/widgets/builtin_easytier_card.dart';
import 'package:shared_preferences/shared_preferences.dart';

class _FakeSecureStore extends SecureStore {
  String? _easyTierSecret;

  @override
  Future<String?> readEasyTierSecret() async => _easyTierSecret;

  @override
  Future<void> writeEasyTierSecret(String value) async {
    _easyTierSecret = value;
  }

  @override
  Future<void> deleteEasyTierSecret() async {
    _easyTierSecret = null;
  }
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('BuiltInEasyTierService unit tests', () {
    test('NetworkKind.detect classifies 10.126.x.x as easytier without breaking 10.x natpierce', () {
      expect(NetworkKind.detect('10.126.126.1'), NetworkKind.easytier);
      expect(NetworkKind.detect('10.126.0.5'), NetworkKind.easytier);
      expect(NetworkKind.detect('10.147.20.5'), NetworkKind.natpierce);
      expect(NetworkKind.easytier.label, contains('EasyTier'));
    });

    test('validates room names and custom peer URIs', () {
      expect(BuiltInEasyTierService.validateNetworkName('a'), isNotNull);
      expect(BuiltInEasyTierService.validateNetworkName('has space'), isNotNull);
      expect(BuiltInEasyTierService.validateNetworkName('qiangge-home'), isNull);

      expect(BuiltInEasyTierService.validateCustomPeers(''), isNull);
      expect(
        BuiltInEasyTierService.validateCustomPeers(
          'wss://ouret.ccwu.cc, tcp://public.easytier.top:11010, 47.96.1.2:11010',
        ),
        isNull,
      );
      expect(
        BuiltInEasyTierService.normalizePeers('47.96.1.2:11010, udp://1.2.3.4:11010'),
        ['tcp://47.96.1.2:11010', 'udp://1.2.3.4:11010'],
      );
      expect(
        BuiltInEasyTierService.validateCustomPeers('http://bad.example.com:80'),
        isNotNull,
      );
    });

    test('builds EasyTier TOML with deterministic 10.126/16 IP, wss default and P2P flags', () {
      final toml = BuiltInEasyTierService.buildToml(
        networkName: 'qiangge-home',
        networkSecret: 'pass"123',
        hostname: 'chiqiangli',
      );
      expect(toml, contains('network_name = "qiangge-home"'));
      expect(toml, contains(r'network_secret = "pass\"123"'));
      expect(RegExp(r'ipv4 = "10\.126\.\d+\.\d+/16"').hasMatch(toml), isTrue);
      expect(toml, contains('dhcp = false'));
      expect(toml, contains('uri = "wss://ouret.ccwu.cc"'));
      expect(toml, contains('latency_first = true'));
      expect(toml, contains('bind_device = false'));
      expect(toml, contains('disable_ipv6 = false'));
      expect(toml, contains('disable_sym_hole_punching = false'));
      expect(toml, contains('mtu = 1360'));
    });

    test('quotes Windows config paths containing spaces for PowerShell Start-Process', () {
      final cmd = BuiltInEasyTierService.buildWindowsElevatedLaunchCommand(
        corePath: r'C:\Program Files\LULU Remote\vendor\easytier\easytier-core.exe',
        configPath: r'C:\Users\alice\AppData\Local\LULU Remote\easytier\lulu_easytier.toml',
        workingDirectory: r'C:\Program Files\LULU Remote\vendor\easytier',
      );
      expect(
        cmd,
        contains(
          r'''-ArgumentList '-c "C:\Users\alice\AppData\Local\LULU Remote\easytier\lulu_easytier.toml"' ''',
        ),
      );
      expect(cmd, contains('-Verb RunAs'));
    });

    test('parses Windows easytier-cli JSON node + peer outputs cleanly', () {
      const nodeJson = '{"hostname":"chiqiangli","ipv4_addr":"10.126.42.1/16","config":"network_name = \\"qiangge-home\\"\\n"}';
      const peerJson = '['
          '{"hostname":"easytier-cf-relay","ipv4":"","cost":"p2p","lat_ms":"480.0","tunnel_proto":"wss"},'
          '{"hostname":"xiaomi-14","ipv4":"10.126.42.2","cost":"p2p","lat_ms":"16.4","tunnel_proto":"udp,udp6"},'
          '{"hostname":"office-pc","ipv4":"10.126.42.3","cost":"relay(2)","lat_ms":"47.2","tunnel_proto":"tcp"}'
          ']';

      final status = BuiltInEasyTierService.parseWindowsCliOutputs(
        nodeJson: nodeJson,
        peerJson: peerJson,
      );
      expect(status.available, isTrue);
      expect(status.isConnected, isTrue);
      expect(status.selfIp, '10.126.42.1');
      expect(status.networkName, 'qiangge-home');
      expect(status.sortedPeers.length, 2);
      expect(status.sortedPeers.first.hostname, 'xiaomi-14');
      expect(status.sortedPeers.first.direct, isTrue);
      expect(status.sortedPeers.first.latencyMs, 16);
      expect(status.sortedPeers.first.routeBadge, 'P2P 直连 · 16ms');
      expect(status.sortedPeers.last.direct, isFalse);
      expect(status.sortedPeers.last.routeBadge, '国内中继 · 47ms');
    });

    test('Android MethodChannel connect stores secret ONLY in SecureStore', () async {
      SharedPreferences.setMockInitialValues({});
      final fakeSecure = _FakeSecureStore();
      const channel = MethodChannel('lulu.remote/easytier_test_channel');
      final calls = <MethodCall>[];

      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(channel, (call) async {
        calls.add(call);
        if (call.method == 'connect') {
          return <String, Object?>{
            'available': true,
            'running': true,
            'vpnActive': true,
            'selfIp': '10.126.126.2',
            'selfHostname': 'xiaomi-14',
            'networkName': 'qiangge-home',
            'peers': [
              {
                'hostname': 'chiqiangli',
                'ip': '10.126.126.1',
                'direct': true,
                'cost': 1,
                'latencyMs': 19,
                'tunnelProto': 'udp',
              },
            ],
          };
        }
        return <String, Object?>{'available': true, 'running': false, 'vpnActive': false};
      });
      addTearDown(() {
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
            .setMockMethodCallHandler(channel, null);
      });

      final service = BuiltInEasyTierService(
        channel: channel,
        secureStore: fakeSecure,
        isAndroidOverride: true,
        isWindowsOverride: false,
      );

      final result = await service.connect(
        networkName: 'qiangge-home',
        networkSecret: 'topSecret999',
      );
      expect(result.isConnected, isTrue);
      expect(result.selfIp, '10.126.126.2');
      expect(result.peers.single.hostname, 'chiqiangli');
      expect(await fakeSecure.readEasyTierSecret(), 'topSecret999');

      // Verify SharedPreferences holds room name but NEVER the secret
      final prefs = await SharedPreferences.getInstance();
      expect(prefs.getString('easytier_room_name'), 'qiangge-home');
      for (final key in prefs.getKeys()) {
        expect(prefs.get(key).toString(), isNot(contains('topSecret999')));
      }
      expect(calls.single.method, 'connect');
    });
  });

  group('BuiltInEasyTierCard widget tests', () {
    testWidgets('connects room and renders P2P peer with 1-tap add button',
        (tester) async {
      SharedPreferences.setMockInitialValues({});
      final fakeSecure = _FakeSecureStore();
      const channel = MethodChannel('lulu.remote/easytier_widget_test');

      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(channel, (call) async {
        if (call.method == 'status') {
          return <String, Object?>{
            'available': true,
            'running': false,
            'vpnActive': false,
          };
        }
        if (call.method == 'connect') {
          return <String, Object?>{
            'available': true,
            'running': true,
            'vpnActive': true,
            'selfIp': '10.126.126.2',
            'networkName': 'qiangge-home',
            'peers': [
              {
                'hostname': 'chiqiangli',
                'ip': '10.126.126.1',
                'direct': true,
                'cost': 1,
                'latencyMs': 18,
                'tunnelProto': 'udp',
              },
            ],
          };
        }
        return <String, Object?>{'available': true, 'running': false, 'vpnActive': false};
      });
      addTearDown(() {
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
            .setMockMethodCallHandler(channel, null);
      });

      BuiltInEasyTierPeer? addedPeer;
      final service = BuiltInEasyTierService(
        channel: channel,
        secureStore: fakeSecure,
        isAndroidOverride: true,
        isWindowsOverride: false,
      );

      await tester.pumpWidget(
        MaterialApp(
          theme: ThemeData.dark(),
          home: Scaffold(
            body: SingleChildScrollView(
              child: BuiltInEasyTierCard(
                service: service,
                onAddPeer: (peer) async => addedPeer = peer,
              ),
            ),
          ),
        ),
      );
      await tester.pumpAndSettle();

      expect(find.textContaining('EasyTier'), findsWidgets);
      await tester.enterText(find.byType(TextField).at(0), 'qiangge-home');
      await tester.enterText(find.byType(TextField).at(1), 'secret1234');
      await tester.tap(find.text('开启极速组网'));
      await tester.pumpAndSettle();

      expect(find.text('10.126.126.2'), findsOneWidget);
      expect(find.text('chiqiangli'), findsOneWidget);
      expect(find.textContaining('P2P 直连 · 18ms'), findsOneWidget);

      await tester.tap(find.text('添加'));
      await tester.pumpAndSettle();
      expect(addedPeer?.ip, '10.126.126.1');
    });
  });
}
