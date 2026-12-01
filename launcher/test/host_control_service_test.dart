// SPDX-License-Identifier: GPL-3.0-only

import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:lulu_remote/services/adaptive_resolution_planner.dart';
import 'package:lulu_remote/services/file_transfer_service.dart';
import 'package:lulu_remote/services/host_control_service.dart';
import 'package:lulu_remote/services/privacy_screen_service.dart';

void main() {
  group('HostControlServer & HostControlClient (TCP 47995)', () {
    test('handles displays, privacy, opt-in clipboard, hardware, SAS, and MACs',
        () async {
      final code = newTransferCode();
      var currentW = 2560;
      var currentH = 1440;
      var currentHz = 144;
      var hasSnapshot = false;
      var privacyActive = false;
      var dismissedByHost = true;
      var privacyMode = PrivacyMode.black;
      var clipboardEnabled = false;
      var clipboardText = 'initial-host-text';
      var sasCalls = 0;

      final server = HostControlServer(
        code: code,
        listDisplays: () async => HostDisplaysResponse(
          displays: [
            HostDisplayInfo(
              deviceName: r'\\.\DISPLAY1',
              friendlyName: 'Lab 4K Display',
              primary: true,
              isVirtual: false,
              currentWidth: currentW,
              currentHeight: currentH,
              currentHz: currentHz,
              supportedModes: const [
                DisplayMode(width: 1920, height: 1080, refreshHz: 60),
                DisplayMode(width: 2400, height: 1080, refreshHz: 60),
                DisplayMode(width: 2560, height: 1440, refreshHz: 144),
              ],
            ),
          ],
          hasSavedSnapshot: hasSnapshot,
        ),
        setResolution: (dev, w, h, hz) async {
          if (dev != r'\\.\DISPLAY1') return false;
          currentW = w;
          currentH = h;
          currentHz = hz;
          hasSnapshot = true;
          return true;
        },
        restoreDisplays: () async {
          currentW = 2560;
          currentH = 1440;
          currentHz = 144;
          hasSnapshot = false;
          return true;
        },
        readPrivacyStatus: () async => HostPrivacyStatus(
          active: privacyActive,
          dismissedByHost: dismissedByHost,
          mode: privacyMode,
          streaming: true,
        ),
        setPrivacyEnabled: (enabled, mode) async {
          privacyActive = enabled;
          dismissedByHost = !enabled;
          if (mode != null) privacyMode = mode;
          return true;
        },
        isClipboardEnabled: () async => clipboardEnabled,
        readClipboardText: () async => clipboardText,
        writeClipboardText: (text) async => clipboardText = text,
        readHardwareTelemetry: () async => const HostHardwareTelemetry(
          cpuPercent: 34,
          memoryUsedMb: 12400,
          memoryTotalMb: 32768,
          gpuName: 'NVIDIA GeForce RTX 4070',
          uptimeSeconds: 7200,
        ),
        triggerSas: () async {
          sasCalls++;
          return true;
        },
        listWiredMacs: () async => const [
          HostWiredMac(name: '以太网', mac: 'AA:BB:CC:DD:EE:FF'),
        ],
      );

      final httpServer = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
      addTearDown(() => httpServer.close(force: true));
      httpServer.listen((req) {
        if (HostControlServer.handles(req.uri.path)) {
          server.handle(req);
        } else {
          req.response.statusCode = HttpStatus.notFound;
          req.response.close();
        }
      });

      final baseUri = Uri.http('127.0.0.1:${httpServer.port}');
      const client = HostControlClient();

      // 1. Displays & adaptive switch + restore
      final before = await client.fetchDisplays(baseUri, code);
      expect(before.displays.length, 1);
      expect(before.hasSavedSnapshot, isFalse);

      final okSwitch = await client.setDisplayResolution(
        baseUri,
        code,
        deviceName: r'\\.\DISPLAY1',
        width: 2400,
        height: 1080,
        refreshHz: 60,
      );
      expect(okSwitch, isTrue);
      expect(currentW, 2400);
      expect(hasSnapshot, isTrue);

      expect(await client.restoreDisplays(baseUri, code), isTrue);
      expect(currentW, 2560);
      expect(hasSnapshot, isFalse);

      // 2. Bidirectional privacy screen (including re-lock after host dismissal)
      final p0 = await client.fetchPrivacyStatus(baseUri, code);
      expect(p0.active, isFalse);
      expect(p0.dismissedByHost, isTrue);

      final p1 = await client.setPrivacyEnabled(
        baseUri,
        code,
        enabled: true,
        mode: PrivacyMode.black,
      );
      expect(p1.active, isTrue);
      expect(p1.dismissedByHost, isFalse);

      // 3. Opt-in clipboard (403 when disabled, round-trip when enabled, size cap)
      await expectLater(
        client.pullClipboard(baseUri, code),
        throwsA(isA<FileTransferFailure>()),
      );
      clipboardEnabled = true;
      expect(await client.pullClipboard(baseUri, code), 'initial-host-text');
      await client.pushClipboard(baseUri, code, '你好，强哥远程剪贴板！');
      expect(clipboardText, '你好，强哥远程剪贴板！');
      await expectLater(
        client.pushClipboard(baseUri, code, 'a' * (maxClipboardUtf8Bytes + 1)),
        throwsA(isA<FileTransferFailure>()),
      );

      // 4. Hardware telemetry, SAS, and wired MAC discovery
      final hw = await client.fetchHardware(baseUri, code);
      expect(hw.cpuPercent, 34);
      expect(hw.memoryTotalMb, 32768);
      expect(hw.gpuName, contains('RTX 4070'));

      expect(await client.sendSas(baseUri, code), isTrue);
      expect(sasCalls, 1);

      final macs = await client.fetchWiredMacs(baseUri, code);
      expect(macs.length, 1);
      expect(macs.first.mac, 'AA:BB:CC:DD:EE:FF');

      // 5. Wrong auth code rejected cleanly
      final wrongCode = newTransferCode();
      await expectLater(
        client.fetchHardware(baseUri, wrongCode),
        throwsA(isA<FileTransferFailure>()),
      );
    });
  });
}
