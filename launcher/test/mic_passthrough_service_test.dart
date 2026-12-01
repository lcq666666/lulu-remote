// SPDX-License-Identifier: GPL-3.0-only

import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';

import 'package:flutter_test/flutter_test.dart';
import 'package:lulu_remote/services/file_transfer_service.dart';
import 'package:lulu_remote/services/mic_passthrough_service.dart';

void main() {
  group('MicPacketHeader & MicPassthroughServer (TCP 47995)', () {
    test('encodes and decodes 14-byte LMIC Opus packet headers accurately', () {
      const header = MicPacketHeader(
        sequence: 1024,
        timestampMs: 55000,
        payloadLength: 4,
      );
      final encoded = header.encode(Uint8List.fromList([1, 2, 3, 4]));
      expect(encoded.length, MicPacketHeader.headerBytes + 4);
      final decoded = MicPacketHeader.decode(encoded);
      expect(decoded, isNotNull);
      expect(decoded!.sequence, 1024);
      expect(decoded.timestampMs, 55000);
      expect(decoded.payloadLength, 4);

      encoded[0] = 0;
      expect(MicPacketHeader.decode(encoded), isNull);
    });

    test('negotiates ephemeral mic ingest socket, authenticates stream, and counts frames',
        () async {
      final code = newTransferCode();
      var micEnabled = false;
      final receivedFrames = <int>[];

      final server = MicPassthroughServer(
        code: code,
        isMicEnabled: () async => micEnabled,
        listAudioOutputs: () async => const [
          HostAudioOutputDevice(id: 0, name: 'Speakers (Realtek)', isVirtual: false),
          HostAudioOutputDevice(
            id: 1,
            name: 'CABLE Input (VB-Audio Virtual Cable)',
            isVirtual: true,
          ),
        ],
        onOpusFrame: (header, payload) => receivedFrames.add(header.sequence),
      );
      addTearDown(server.disable);

      final httpServer = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
      addTearDown(() => httpServer.close(force: true));
      httpServer.listen((req) {
        if (MicPassthroughServer.handles(req.uri.path)) {
          server.handle(req);
        } else {
          req.response.statusCode = HttpStatus.notFound;
          req.response.close();
        }
      });

      final baseUri = Uri.http('127.0.0.1:${httpServer.port}');
      const client = MicPassthroughClient();

      // Opt-in disabled -> status reports disabled & virtual cable detected, start returns 403
      final statusOff = await client.fetchStatus(baseUri, code);
      expect(statusOff.enabled, isFalse);
      expect(statusOff.virtualCableDetected, isTrue);
      expect(statusOff.selectedDevice, contains('VB-Audio'));
      await expectLater(
        client.startSession(baseUri, code),
        throwsA(isA<FileTransferFailure>()),
      );

      // Enable opt-in -> start session -> stream 2 LMIC Opus frames over TCP
      micEnabled = true;
      final grant = await client.startSession(baseUri, code);
      expect(grant.port, greaterThan(0));
      expect(grant.token.length, 43);
      expect(grant.virtualCableDetected, isTrue);

      final socket = await Socket.connect(InternetAddress.loopbackIPv4, grant.port);
      socket.add(utf8.encode('AUTH ${grant.token}\n'));
      socket.add(
        const MicPacketHeader(sequence: 1, timestampMs: 20, payloadLength: 3)
            .encode(Uint8List.fromList([0xAA, 0xBB, 0xCC])),
      );
      socket.add(
        const MicPacketHeader(sequence: 2, timestampMs: 40, payloadLength: 2)
            .encode(Uint8List.fromList([0xDD, 0xEE])),
      );
      await socket.flush();
      await Future<void>.delayed(const Duration(milliseconds: 50));
      await socket.close();

      expect(receivedFrames, [1, 2]);
      expect(server.receivedPackets, 2);

      await client.stopSession(baseUri, code);
      expect(server.hasActiveSession, isFalse);
    });
  });
}
