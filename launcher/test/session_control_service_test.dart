// SPDX-License-Identifier: GPL-3.0-only

import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:lulu_remote/services/file_transfer_service.dart';
import 'package:lulu_remote/services/session_control_service.dart';

void main() {
  group('SessionControlServer & SessionControlClient', () {
    test('authenticates lockstate query and immediate lock via HMAC challenge',
        () async {
      final code = newTransferCode();
      var locked = true;
      var lockCalls = 0;
      final serverHandler = SessionControlServer(
        code: code,
        readLockState: () async => HostSessionLockState(
          locked: locked,
          autoLockOnDisconnect: true,
          streaming: true,
        ),
        lockNow: () async {
          lockCalls++;
          locked = true;
          return true;
        },
      );

      final httpServer = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
      addTearDown(() => httpServer.close(force: true));
      httpServer.listen((req) {
        if (SessionControlServer.handles(req.uri.path)) {
          serverHandler.handle(req);
        } else {
          req.response.statusCode = HttpStatus.notFound;
          req.response.close();
        }
      });

      final baseUri = Uri.http('127.0.0.1:${httpServer.port}');
      const client = SessionControlClient();

      final state = await client.fetchLockState(baseUri, code);
      expect(state.locked, isTrue);
      expect(state.autoLockOnDisconnect, isTrue);
      expect(state.streaming, isTrue);

      locked = false;
      await client.lockNow(baseUri, code);
      expect(lockCalls, 1);
      expect(locked, isTrue);

      final wrongCode = newTransferCode();
      await expectLater(
        client.fetchLockState(baseUri, wrongCode),
        throwsA(isA<FileTransferFailure>()),
      );
      await expectLater(
        client.lockNow(baseUri, wrongCode),
        throwsA(isA<FileTransferFailure>()),
      );

      serverHandler.enabled = false;
      await expectLater(
        client.fetchLockState(baseUri, code),
        throwsA(isA<FileTransferFailure>()),
      );
    });
  });
}
