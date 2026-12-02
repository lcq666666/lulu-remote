// SPDX-License-Identifier: GPL-3.0-only

import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:lulu_remote/models/device.dart';
import 'package:lulu_remote/services/file_transfer_host.dart';
import 'package:lulu_remote/services/host_control_service.dart';
import 'package:lulu_remote/services/mic_passthrough_service.dart';
import 'package:lulu_remote/services/power_service.dart';
import 'package:lulu_remote/services/remote_preview_store.dart';
import 'package:shared_preferences/shared_preferences.dart';

void main() {
  group('v0.4 security & privacy invariants', () {
    test('Device.toJson never includes secret credential fields', () {
      final device = Device(
        id: 'lab-pc-01',
        name: 'Lab Workstation',
        meshAddress: '100.64.0.10',
        network: NetworkKind.tailscale,
        alternateAddresses: const ['192.168.1.50', '10.10.0.8'],
        wakeMac: 'AA:BB:CC:DD:EE:FF',
        wakeRelayAddress: '100.64.0.11',
        group: '课题组',
        nickname: 'A100 节点',
        paired: true,
        autoUnlockEnabled: true,
      );

      final json = device.toJson();
      final forbiddenKeyFragments = [
        'password',
        'secret',
        'token',
        'private',
        'key',
        'cert',
        'code',
        'pin',
      ];
      for (final key in json.keys) {
        final lower = key.toLowerCase();
        for (final forbidden in forbiddenKeyFragments) {
          expect(
            lower.contains(forbidden),
            isFalse,
            reason: 'Device.toJson() must not serialize secret-like key "$key"',
          );
        }
      }
      expect(json['autoUnlockEnabled'], isTrue);
    });

    test('All sensitive host & privacy toggles default to disabled (opt-in)',
        () async {
      SharedPreferences.setMockInitialValues({});

      expect(await FileTransferHost.instance.isEnabled(), isFalse);
      expect(await PowerAccess.instance.isEnabled(), isFalse);
      expect(await ClipboardAccess.instance.isEnabled(), isFalse);
      expect(await MicAccess.instance.isEnabled(), isFalse);
      expect(await RemotePreviewStore().isEnabled(), isFalse);
    });

    test('TCP 47995 private IPv4 boundary rejects public/loopback/link-local',
        () {
      const allowed = [
        '10.0.0.1',
        '10.255.255.254',
        '172.16.0.1',
        '172.31.255.254',
        '192.168.0.1',
        '192.168.255.254',
        '100.64.0.1',
        '100.127.255.254',
      ];
      for (final ip in allowed) {
        expect(isPrivateTransferAddress(ip), isTrue, reason: 'Expected $ip allowed');
      }

      const rejected = [
        '1.1.1.1',
        '8.8.8.8',
        '127.0.0.1',
        '0.0.0.0',
        '169.254.1.1',
        '172.15.255.255',
        '172.32.0.1',
        '100.63.255.255',
        '100.128.0.1',
        '::1',
        'fe80::1',
        'not-an-ip',
        '',
      ];
      for (final ip in rejected) {
        expect(isPrivateTransferAddress(ip), isFalse, reason: 'Expected $ip rejected');
      }
    });

    test('Sensitive credential storage keys are confined to SecureStore', () {
      final libDir = Directory('lib');
      expect(libDir.existsSync(), isTrue);

      const secretKeys = [
        'unlock_secret',
        'easytier_secret',
        'sunshine_password',
        'client_key_pem',
        'client_key_json',
        'activation_token',
        'host_transfer_code',
        'host_power_code',
        'host_wake_relay_code',
      ];

      final dartFiles = libDir
          .listSync(recursive: true)
          .whereType<File>()
          .where((f) => f.path.endsWith('.dart'));

      for (final file in dartFiles) {
        final normalizedPath = file.path.replaceAll('\\', '/');
        if (normalizedPath.endsWith('services/secure_store.dart')) continue;
        final content = file.readAsStringSync();
        for (final key in secretKeys) {
          expect(
            content.contains("'$key'") || content.contains('"$key"'),
            isFalse,
            reason:
                'Secret key "$key" must only be referenced inside SecureStore, found in $normalizedPath',
          );
        }
      }
    });

    test('AndroidManifest preserves non-backup and non-exported stream rules',
        () {
      final manifestFile =
          File('android/app/src/main/AndroidManifest.xml');
      expect(manifestFile.existsSync(), isTrue);
      final xml = manifestFile.readAsStringSync();

      expect(xml, contains('android:allowBackup="false"'));
      expect(xml, contains('android:fullBackupContent="false"'));
      expect(
        xml,
        contains('android:dataExtractionRules="@xml/device_data_rules"'),
      );
      expect(
        RegExp(
          r'<activity[^>]*android:name="\.stream\.StreamActivity"[^>]*android:exported="false"',
          dotAll: true,
        ).hasMatch(xml),
        isTrue,
        reason: 'StreamActivity must remain android:exported="false"',
      );
      expect(
        RegExp(
          r'<service[^>]*android:name="\.stream\.StreamForegroundService"[^>]*android:exported="false"',
          dotAll: true,
        ).hasMatch(xml),
        isTrue,
        reason: 'StreamForegroundService must remain android:exported="false"',
      );
      expect(
        RegExp(
          r'<service[^>]*android:name="\.mesh\.LuluMeshVpnService"[^>]*android:exported="false"[^>]*android:process=":mesh"[^>]*android:permission="android\.permission\.BIND_VPN_SERVICE"',
          dotAll: true,
        ).hasMatch(xml),
        isTrue,
        reason:
            'LuluMeshVpnService must remain non-exported, isolated in :mesh, and protected by BIND_VPN_SERVICE',
      );
      expect(
        RegExp(
          r'<service[^>]*android:name="\.mesh\.LuluEasyTierVpnService"[^>]*android:exported="false"[^>]*android:process=":easytier"[^>]*android:permission="android\.permission\.BIND_VPN_SERVICE"',
          dotAll: true,
        ).hasMatch(xml),
        isTrue,
        reason:
            'LuluEasyTierVpnService must remain non-exported, isolated in :easytier, and protected by BIND_VPN_SERVICE',
      );
      final proguard = File('android/app/proguard-rules.pro');
      expect(proguard.existsSync(), isTrue);
      final rules = proguard.readAsStringSync();
      expect(rules, contains('com.lulu.remote.stream.MoonlightBridge'));
      expect(rules, contains('libtailscale.**'));
      expect(rules, contains('go.**'));
      expect(rules, contains('com.easytier.jni.**'));
    });

    test('pubspec.yaml version conforms to CI installer and release schema',
        () {
      final pubspec = File('pubspec.yaml').readAsStringSync();
      final match = RegExp(
        r'^version: ([0-9]+\.[0-9]+\.[0-9]+(?:-[a-z0-9.]+)?)\+(\d+)\r?$',
        multiLine: true,
      ).firstMatch(pubspec);
      expect(match, isNotNull,
          reason: 'pubspec.yaml version must match CI release regex');
    });
  });
}
