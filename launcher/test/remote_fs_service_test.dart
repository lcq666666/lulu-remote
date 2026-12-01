// SPDX-License-Identifier: GPL-3.0-only

import 'dart:async';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:lulu_remote/services/file_transfer_service.dart';
import 'package:lulu_remote/services/remote_fs_service.dart';

void main() {
  group('RemoteFsServer path safety & bidirectional streaming', () {
    test('rejects unsafe path segments and traversal sequences', () {
      expect(isSafeFsSegment('report.pdf'), isTrue);
      expect(isSafeFsSegment('..'), isFalse);
      expect(isSafeFsSegment('CON'), isFalse);
      expect(isSafeFsSegment('a/b'), isFalse);
      expect(isSafeFsSegment('a\\b'), isFalse);
      expect(parseSafeRelativePath('docs/2026'), ['docs', '2026']);
      expect(parseSafeRelativePath('../secret'), isNull);
      expect(parseSafeRelativePath('/etc/passwd'), isNull);
      expect(parseSafeRelativePath('a/../../b'), isNull);
    });

    test('supports roots, list, mkdir, streaming upload/download, and blocks traversal',
        () async {
      final rootDir = await Directory.systemTemp.createTemp('lulu_fs_root_');
      final clientDir = await Directory.systemTemp.createTemp('lulu_fs_client_');
      addTearDown(() async {
        if (await rootDir.exists()) await rootDir.delete(recursive: true);
        if (await clientDir.exists()) await clientDir.delete(recursive: true);
      });

      final code = newTransferCode();
      final server = RemoteFsServer(
        code: code,
        roots: {
          'receive': (label: 'LULU 接收', directory: rootDir),
        },
      );

      final httpServer = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
      addTearDown(() => httpServer.close(force: true));
      httpServer.listen((req) {
        if (RemoteFsServer.handles(req.uri.path)) {
          server.handle(req);
        } else {
          req.response.statusCode = HttpStatus.notFound;
          req.response.close();
        }
      });

      final baseUri = Uri.http('127.0.0.1:${httpServer.port}');
      const client = RemoteFsClient();

      final roots = await client.listRoots(baseUri, code);
      expect(roots.length, 1);
      expect(roots.first.id, 'receive');

      await client.createDirectory(
        baseUri,
        code,
        rootId: 'receive',
        relativePath: '',
        name: 'lab-data',
      );

      final srcFile = File('${clientDir.path}${Platform.pathSeparator}sample.bin');
      final payload = List<int>.generate(65536, (i) => i % 251);
      await srcFile.writeAsBytes(payload);

      var uploadedBytes = 0;
      await client.uploadFile(
        baseUri,
        code,
        rootId: 'receive',
        relativeDir: 'lab-data',
        source: srcFile,
        onProgress: (sent, _) => uploadedBytes = sent,
      );
      expect(uploadedBytes, payload.length);

      final entries = await client.listDirectory(
        baseUri,
        code,
        rootId: 'receive',
        relativePath: 'lab-data',
      );
      expect(entries.length, 1);
      expect(entries.first.name, 'sample.bin');
      expect(entries.first.size, payload.length);

      final downloaded =
          File('${clientDir.path}${Platform.pathSeparator}downloaded.bin');
      await client.downloadFile(
        baseUri,
        code,
        rootId: 'receive',
        relativePath: 'lab-data/sample.bin',
        destination: downloaded,
      );
      expect(await downloaded.readAsBytes(), payload);

      // Traversal rejected
      await expectLater(
        client.listDirectory(
          baseUri,
          code,
          rootId: 'receive',
          relativePath: '../',
        ),
        throwsA(isA<FileTransferFailure>()),
      );

      // Wrong code rejected
      await expectLater(
        client.listRoots(baseUri, newTransferCode()),
        throwsA(isA<FileTransferFailure>()),
      );
    });
  });

  group('FileTransferQueue', () {
    test('respects concurrency limit, tracks progress, and cancels cleanly',
        () async {
      final queue = FileTransferQueue(maxConcurrent: 1);
      addTearDown(queue.dispose);

      final gate = Completer<void>();
      final id1 = queue.enqueue(
        direction: TransferDirection.upload,
        fileName: 'a.zip',
        totalBytes: 100,
        run: (onProgress, isCancelled) async {
          onProgress(50, 100);
          await gate.future;
          onProgress(100, 100);
        },
      );
      final id2 = queue.enqueue(
        direction: TransferDirection.download,
        fileName: 'b.zip',
        totalBytes: 200,
        run: (onProgress, isCancelled) async {
          if (isCancelled()) throw const TransferCancelledException();
          onProgress(200, 200);
        },
      );

      await Future<void>.delayed(const Duration(milliseconds: 10));
      expect(queue.tasks.value[0].status, TransferTaskStatus.running);
      expect(queue.tasks.value[0].progress, closeTo(0.5, 0.01));
      expect(queue.tasks.value[1].status, TransferTaskStatus.queued);

      queue.cancel(id2);
      gate.complete();
      await Future<void>.delayed(const Duration(milliseconds: 20));

      final t1 = queue.tasks.value.firstWhere((t) => t.id == id1);
      final t2 = queue.tasks.value.firstWhere((t) => t.id == id2);
      expect(t1.status, TransferTaskStatus.completed);
      expect(t2.status, TransferTaskStatus.cancelled);

      queue.clearFinished();
      expect(queue.tasks.value, isEmpty);
    });
  });
}
