// SPDX-License-Identifier: GPL-3.0-only

import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';

import 'package:crypto/crypto.dart';
import 'package:flutter/foundation.dart';

import 'file_transfer_service.dart';

const _fsChallengePath = '/v1/fs/challenge';
const _fsRootsPath = '/v1/fs/roots';
const _fsListPath = '/v1/fs/list';
const _fsDownloadPath = '/v1/fs/download';
const _fsUploadPath = '/v1/fs/upload';
const _fsMkdirPath = '/v1/fs/mkdir';

final _fsNoncePattern = RegExp(r'^[A-Za-z0-9_-]{43}$');
const _fsTimeout = Duration(seconds: 8);
const _fsStreamTimeout = Duration(minutes: 30);

final _windowsReservedNames = RegExp(
  r'^(con|prn|aux|nul|com[1-9]|lpt[1-9])(\..*)?$',
  caseSensitive: false,
);

String _fsProof(String key, List<String> fields) =>
    Hmac(sha256, base64Url.decode('$key='))
        .convert(utf8.encode(jsonEncode(['qg-fs-v1', ...fields])))
        .toString();

bool _fsMatches(String? value, String wanted) {
  if (value == null || value.length != wanted.length) return false;
  var diff = 0;
  for (var i = 0; i < wanted.length; i++) {
    diff |= value.codeUnitAt(i) ^ wanted.codeUnitAt(i);
  }
  return diff == 0;
}

/// Validates a single directory/file segment name (prevents traversal,
/// control characters, and Windows reserved device filenames).
bool isSafeFsSegment(String segment) {
  if (segment.isEmpty || segment == '.' || segment == '..') return false;
  if (segment.length > 200) return false;
  if (segment.endsWith('.') || segment.endsWith(' ')) return false;
  if (segment.contains('/') ||
      segment.contains('\\') ||
      segment.contains(':') ||
      segment.contains('\u0000')) {
    return false;
  }
  for (final unit in segment.codeUnits) {
    if (unit < 0x20 || '<>"|?*'.contains(String.fromCharCode(unit))) {
      return false;
    }
  }
  if (_windowsReservedNames.hasMatch(segment)) return false;
  return true;
}

/// Splits and validates a relative POSIX-style path (`a/b/c`).
/// Returns `null` if any segment is unsafe or attempts traversal.
List<String>? parseSafeRelativePath(String raw) {
  final trimmed = raw.trim();
  if (trimmed.isEmpty || trimmed == '/') return const [];
  if (trimmed.startsWith('/') ||
      trimmed.startsWith('\\') ||
      trimmed.contains('\\') ||
      trimmed.contains(':')) {
    return null;
  }
  final parts = trimmed.split('/').where((s) => s.isNotEmpty).toList();
  for (final part in parts) {
    if (!isSafeFsSegment(part)) return null;
  }
  return parts;
}

class RemoteFsRoot {
  const RemoteFsRoot({
    required this.id,
    required this.label,
    required this.path,
  });

  factory RemoteFsRoot.fromJson(Map<String, dynamic> json) => RemoteFsRoot(
        id: json['id'] as String? ?? '',
        label: json['label'] as String? ?? '',
        path: json['path'] as String? ?? '',
      );

  final String id;
  final String label;
  final String path;

  Map<String, dynamic> toJson() => {'id': id, 'label': label, 'path': path};
}

class RemoteFsEntry {
  const RemoteFsEntry({
    required this.name,
    required this.isDir,
    required this.size,
    required this.modifiedAt,
  });

  factory RemoteFsEntry.fromJson(Map<String, dynamic> json) => RemoteFsEntry(
        name: json['name'] as String? ?? '',
        isDir: json['isDir'] as bool? ?? false,
        size: (json['size'] as num?)?.toInt() ?? 0,
        modifiedAt: json['modifiedAt'] == null
            ? null
            : DateTime.tryParse(json['modifiedAt'] as String),
      );

  final String name;
  final bool isDir;
  final int size;
  final DateTime? modifiedAt;

  Map<String, dynamic> toJson() => {
        'name': name,
        'isDir': isDir,
        'size': size,
        'modifiedAt': modifiedAt?.toIso8601String(),
      };
}

/// Host-side sandboxed bidirectional file browser & streaming transfer server
/// running on TCP 47995 (`qg-fs-v1`).
class RemoteFsServer {
  RemoteFsServer({
    required this.code,
    required Map<String, ({String label, Directory directory})> roots,
  }) : _roots = Map.unmodifiable(roots);

  final String code;
  final Map<String, ({String label, Directory directory})> _roots;
  bool enabled = true;
  final _challenges = <String, DateTime>{};
  final _activeParts = <File>{};

  static bool handles(String path) => const {
        _fsChallengePath,
        _fsRootsPath,
        _fsListPath,
        _fsDownloadPath,
        _fsUploadPath,
        _fsMkdirPath,
      }.contains(path);

  Future<void> disable() async {
    enabled = false;
    final parts = _activeParts.toList();
    _activeParts.clear();
    for (final part in parts) {
      try {
        if (await part.exists()) await part.delete();
      } on FileSystemException {
        // Best-effort cleanup.
      }
    }
  }

  Future<void> handle(HttpRequest request) async {
    final reply = request.response;
    reply.persistentConnection = false;
    reply.headers.set(HttpHeaders.cacheControlHeader, 'no-store');
    try {
      if (!enabled) {
        reply.statusCode = HttpStatus.forbidden;
        return;
      }
      final token = request.headers.value('x-qg-fs-nonce') ?? '';
      final proof = request.headers.value('x-qg-fs-proof');
      if (!_fsNoncePattern.hasMatch(token)) {
        reply.statusCode = HttpStatus.unauthorized;
        return;
      }
      final path = request.uri.path;
      if (request.method == 'GET' && path == _fsChallengePath) {
        if (!_fsMatches(proof, _fsProof(code, ['hello', token]))) {
          reply.statusCode = HttpStatus.unauthorized;
          return;
        }
        final now = DateTime.now();
        _challenges.removeWhere((_, expires) => !now.isBefore(expires));
        if (_challenges.length >= 64) {
          reply.statusCode = HttpStatus.tooManyRequests;
          return;
        }
        final challenge = newTransferCode();
        _challenges[challenge] = now.add(const Duration(seconds: 30));
        reply.headers.contentType = ContentType.json;
        reply.write(jsonEncode({
          'challenge': challenge,
          'proof': _fsProof(code, ['ready', token, challenge]),
        }));
        return;
      }

      if (!_consumeChallenge(token, proof, '${request.method}:$path')) {
        reply.statusCode = HttpStatus.unauthorized;
        return;
      }

      switch ((request.method, path)) {
        case ('GET', _fsRootsPath):
          reply.headers.contentType = ContentType.json;
          final items = <Map<String, dynamic>>[];
          for (final entry in _roots.entries) {
            if (await entry.value.directory.exists()) {
              items.add(RemoteFsRoot(
                id: entry.key,
                label: entry.value.label,
                path: entry.value.directory.path,
              ).toJson());
            }
          }
          reply.write(jsonEncode({
            'roots': items,
            'proof': _fsProof(code, ['ok', token, path]),
          }));
        case ('GET', _fsListPath):
          await _handleList(request, reply, token);
        case ('GET', _fsDownloadPath):
          await _handleDownload(request, reply, token);
        case ('POST', _fsUploadPath):
          await _handleUpload(request, reply, token);
        case ('POST', _fsMkdirPath):
          await _handleMkdir(request, reply, token);
        default:
          reply.statusCode = HttpStatus.badRequest;
      }
    } on Exception {
      if (reply.statusCode == HttpStatus.ok) {
        reply.statusCode = HttpStatus.badRequest;
      }
    } finally {
      try {
        await reply.close();
      } on IOException {
        // Ignore broken pipe on cancelled transfer.
      }
    }
  }

  Future<void> _handleList(
    HttpRequest request,
    HttpResponse reply,
    String token,
  ) async {
    final resolved = await _resolveInsideRoot(
      rootId: request.uri.queryParameters['root'] ?? '',
      relativePath: request.uri.queryParameters['path'] ?? '',
      mustExist: true,
    );
    if (resolved == null) {
      reply.statusCode = HttpStatus.forbidden;
      return;
    }
    final dir = Directory(resolved.targetPath);
    if (!await dir.exists()) {
      reply.statusCode = HttpStatus.notFound;
      return;
    }
    final entries = <RemoteFsEntry>[];
    await for (final entity in dir.list(followLinks: false)) {
      final stat = await entity.stat();
      if (stat.type == FileSystemEntityType.link) continue;
      final name = _baseName(entity.path);
      if (name.isEmpty) continue;
      entries.add(RemoteFsEntry(
        name: name,
        isDir: stat.type == FileSystemEntityType.directory,
        size: stat.type == FileSystemEntityType.file ? stat.size : 0,
        modifiedAt: stat.modified,
      ));
    }
    entries.sort((a, b) {
      if (a.isDir != b.isDir) return a.isDir ? -1 : 1;
      return a.name.toLowerCase().compareTo(b.name.toLowerCase());
    });
    reply.headers.contentType = ContentType.json;
    reply.write(jsonEncode({
      'entries': [for (final e in entries) e.toJson()],
      'proof': _fsProof(code, ['ok', token, _fsListPath]),
    }));
  }

  Future<void> _handleDownload(
    HttpRequest request,
    HttpResponse reply,
    String token,
  ) async {
    final resolved = await _resolveInsideRoot(
      rootId: request.uri.queryParameters['root'] ?? '',
      relativePath: request.uri.queryParameters['path'] ?? '',
      mustExist: true,
    );
    if (resolved == null) {
      reply.statusCode = HttpStatus.forbidden;
      return;
    }
    final file = File(resolved.targetPath);
    final stat = await file.stat();
    if (stat.type != FileSystemEntityType.file) {
      reply.statusCode = HttpStatus.notFound;
      return;
    }
    reply.headers.contentType = ContentType.binary;
    reply.contentLength = stat.size;
    reply.headers.set('x-qg-fs-proof', _fsProof(code, ['ok', token, _fsDownloadPath]));
    await reply.addStream(file.openRead());
  }

  Future<void> _handleUpload(
    HttpRequest request,
    HttpResponse reply,
    String token,
  ) async {
    final rootId = request.uri.queryParameters['root'] ?? '';
    final relDir = request.uri.queryParameters['path'] ?? '';
    final fileName = request.uri.queryParameters['name'] ?? '';
    if (!isSafeFsSegment(fileName)) {
      reply.statusCode = HttpStatus.badRequest;
      return;
    }
    final resolved = await _resolveInsideRoot(
      rootId: rootId,
      relativePath: relDir,
      mustExist: true,
    );
    if (resolved == null) {
      reply.statusCode = HttpStatus.forbidden;
      return;
    }
    final parentDir = Directory(resolved.targetPath);
    if (!await parentDir.exists()) {
      reply.statusCode = HttpStatus.notFound;
      return;
    }
    final targetPath = '${parentDir.path}${Platform.pathSeparator}$fileName';
    if (!_isPathInside(resolved.canonicalRoot, targetPath)) {
      reply.statusCode = HttpStatus.forbidden;
      return;
    }
    final partFile = File(
        '${parentDir.path}${Platform.pathSeparator}.lulu-${DateTime.now().microsecondsSinceEpoch}.part');
    _activeParts.add(partFile);
    IOSink? sink;
    var written = 0;
    try {
      sink = partFile.openWrite();
      await for (final chunk in request) {
        if (!enabled) throw const FileSystemException('Disabled');
        sink.add(chunk);
        written += chunk.length;
      }
      await sink.flush();
      await sink.close();
      sink = null;
      final dest = File(targetPath);
      if (await dest.exists()) await dest.delete();
      await partFile.rename(targetPath);
      _activeParts.remove(partFile);
      reply.headers.contentType = ContentType.json;
      reply.statusCode = HttpStatus.created;
      reply.write(jsonEncode({
        'ok': true,
        'name': fileName,
        'bytes': written,
        'proof': _fsProof(code, ['ok', token, _fsUploadPath]),
      }));
    } catch (_) {
      try {
        await sink?.close();
      } on IOException {
        // Ignore close error.
      }
      _activeParts.remove(partFile);
      try {
        if (await partFile.exists()) await partFile.delete();
      } on FileSystemException {
        // Ignore cleanup error.
      }
      reply.statusCode = HttpStatus.internalServerError;
    }
  }

  Future<void> _handleMkdir(
    HttpRequest request,
    HttpResponse reply,
    String token,
  ) async {
    final builder = BytesBuilder(copy: false);
    await for (final chunk in request) {
      if (builder.length + chunk.length > 8192) {
        reply.statusCode = HttpStatus.requestEntityTooLarge;
        return;
      }
      builder.add(chunk);
    }
    final decoded = jsonDecode(utf8.decode(builder.takeBytes()));
    if (decoded is! Map<String, dynamic>) {
      reply.statusCode = HttpStatus.badRequest;
      return;
    }
    final rootId = decoded['root'] as String? ?? '';
    final relDir = decoded['path'] as String? ?? '';
    final name = (decoded['name'] as String? ?? '').trim();
    if (!isSafeFsSegment(name)) {
      reply.statusCode = HttpStatus.badRequest;
      return;
    }
    final resolved = await _resolveInsideRoot(
      rootId: rootId,
      relativePath: relDir,
      mustExist: true,
    );
    if (resolved == null) {
      reply.statusCode = HttpStatus.forbidden;
      return;
    }
    final newDir =
        Directory('${resolved.targetPath}${Platform.pathSeparator}$name');
    if (!_isPathInside(resolved.canonicalRoot, newDir.path)) {
      reply.statusCode = HttpStatus.forbidden;
      return;
    }
    await newDir.create(recursive: false);
    reply.headers.contentType = ContentType.json;
    reply.statusCode = HttpStatus.created;
    reply.write(jsonEncode({
      'ok': true,
      'name': name,
      'proof': _fsProof(code, ['ok', token, _fsMkdirPath]),
    }));
  }

  bool _consumeChallenge(String token, String? proof, String action) {
    final expires = _challenges[token];
    if (expires == null ||
        !DateTime.now().isBefore(expires) ||
        !_fsMatches(proof, _fsProof(code, [action, token]))) {
      return false;
    }
    _challenges.remove(token);
    return true;
  }

  Future<({String canonicalRoot, String targetPath})?> _resolveInsideRoot({
    required String rootId,
    required String relativePath,
    required bool mustExist,
  }) async {
    final rootEntry = _roots[rootId];
    if (rootEntry == null || !await rootEntry.directory.exists()) return null;
    final segments = parseSafeRelativePath(relativePath);
    if (segments == null) return null;

    final canonicalRoot = rootEntry.directory.resolveSymbolicLinksSync();
    var current = canonicalRoot;
    for (final seg in segments) {
      current = '$current${Platform.pathSeparator}$seg';
    }
    if (mustExist) {
      final type = FileSystemEntity.typeSync(current, followLinks: false);
      if (type == FileSystemEntityType.notFound ||
          type == FileSystemEntityType.link) {
        return null;
      }
      final resolvedTarget = type == FileSystemEntityType.directory
          ? Directory(current).resolveSymbolicLinksSync()
          : File(current).resolveSymbolicLinksSync();
      if (!_isPathInside(canonicalRoot, resolvedTarget)) return null;
      return (canonicalRoot: canonicalRoot, targetPath: resolvedTarget);
    }
    if (!_isPathInside(canonicalRoot, current)) return null;
    return (canonicalRoot: canonicalRoot, targetPath: current);
  }

  bool _isPathInside(String root, String candidate) {
    final sep = Platform.pathSeparator;
    final normRoot = root.endsWith(sep) ? root.substring(0, root.length - 1) : root;
    final normCand = candidate.endsWith(sep)
        ? candidate.substring(0, candidate.length - 1)
        : candidate;
    if (Platform.isWindows) {
      final r = normRoot.toLowerCase();
      final c = normCand.toLowerCase();
      return c == r || c.startsWith('$r$sep');
    }
    return normCand == normRoot || normCand.startsWith('$normRoot$sep');
  }

  String _baseName(String path) {
    final parts = path.split(RegExp(r'[/\\]')).where((p) => p.isNotEmpty).toList();
    return parts.isEmpty ? '' : parts.last;
  }
}

/// Controller-side client for [RemoteFsServer].
class RemoteFsClient {
  const RemoteFsClient();

  Future<List<RemoteFsRoot>> listRoots(Uri baseUri, String code) async {
    final json = await _callJson(baseUri, code, 'GET', _fsRootsPath);
    return [
      for (final item in (json['roots'] as List? ?? const []))
        if (item is Map) RemoteFsRoot.fromJson(Map<String, dynamic>.from(item)),
    ];
  }

  Future<List<RemoteFsEntry>> listDirectory(
    Uri baseUri,
    String code, {
    required String rootId,
    String relativePath = '',
  }) async {
    final json = await _callJson(
      baseUri,
      code,
      'GET',
      _fsListPath,
      query: {'root': rootId, 'path': relativePath},
    );
    return [
      for (final item in (json['entries'] as List? ?? const []))
        if (item is Map)
          RemoteFsEntry.fromJson(Map<String, dynamic>.from(item)),
    ];
  }

  Future<void> createDirectory(
    Uri baseUri,
    String code, {
    required String rootId,
    required String relativePath,
    required String name,
  }) async {
    await _callJson(
      baseUri,
      code,
      'POST',
      _fsMkdirPath,
      body: {'root': rootId, 'path': relativePath, 'name': name},
    );
  }

  Future<void> downloadFile(
    Uri baseUri,
    String code, {
    required String rootId,
    required String relativePath,
    required File destination,
    void Function(int received, int total)? onProgress,
    bool Function()? isCancelled,
  }) async {
    if (!validTransferCode(code)) {
      throw const FileTransferFailure('请核对文件传输接收码。');
    }
    final client = HttpClient()
      ..connectionTimeout = _fsTimeout
      ..findProxy = (_) => 'DIRECT';
    final part = File('${destination.path}.lulu-part');
    IOSink? sink;
    try {
      final challenge = await _fetchChallenge(client, baseUri, code);
      final uri = baseUri.replace(
        path: _fsDownloadPath,
        queryParameters: {'root': rootId, 'path': relativePath},
      );
      final req = await client.getUrl(uri).timeout(_fsTimeout);
      req.followRedirects = false;
      req.headers
        ..set('x-qg-fs-nonce', challenge)
        ..set('x-qg-fs-proof', _fsProof(code, ['GET:$_fsDownloadPath', challenge]));
      final res = await req.close().timeout(_fsTimeout);
      if (res.statusCode != HttpStatus.ok) {
        throw FileTransferFailure('下载失败（HTTP ${res.statusCode}）。');
      }
      final proof = res.headers.value('x-qg-fs-proof');
      if (!_fsMatches(proof, _fsProof(code, ['ok', challenge, _fsDownloadPath]))) {
        throw const FileTransferFailure('下载响应签名校验失败。');
      }
      final total = res.contentLength > 0 ? res.contentLength : 0;
      await destination.parent.create(recursive: true);
      sink = part.openWrite();
      var received = 0;
      await for (final chunk in res.timeout(_fsStreamTimeout)) {
        if (isCancelled?.call() == true) {
          throw const TransferCancelledException();
        }
        sink.add(chunk);
        received += chunk.length;
        onProgress?.call(received, total);
      }
      await sink.flush();
      await sink.close();
      sink = null;
      if (await destination.exists()) await destination.delete();
      await part.rename(destination.path);
    } catch (_) {
      try {
        await sink?.close();
      } on IOException {
        // Ignore.
      }
      try {
        if (await part.exists()) await part.delete();
      } on FileSystemException {
        // Ignore.
      }
      rethrow;
    } finally {
      client.close(force: true);
    }
  }

  Future<void> uploadFile(
    Uri baseUri,
    String code, {
    required String rootId,
    required String relativeDir,
    required File source,
    String? remoteName,
    void Function(int sent, int total)? onProgress,
    bool Function()? isCancelled,
  }) async {
    if (!validTransferCode(code)) {
      throw const FileTransferFailure('请核对文件传输接收码。');
    }
    final name = remoteName ??
        source.path.split(RegExp(r'[/\\]')).where((p) => p.isNotEmpty).last;
    if (!isSafeFsSegment(name)) {
      throw const FileTransferFailure('文件名包含不支持的字符。');
    }
    final total = await source.length();
    final client = HttpClient()
      ..connectionTimeout = _fsTimeout
      ..findProxy = (_) => 'DIRECT';
    try {
      final challenge = await _fetchChallenge(client, baseUri, code);
      final uri = baseUri.replace(
        path: _fsUploadPath,
        queryParameters: {'root': rootId, 'path': relativeDir, 'name': name},
      );
      final req = await client.postUrl(uri).timeout(_fsTimeout);
      req.followRedirects = false;
      req.contentLength = total;
      req.headers
        ..contentType = ContentType.binary
        ..set('x-qg-fs-nonce', challenge)
        ..set('x-qg-fs-proof', _fsProof(code, ['POST:$_fsUploadPath', challenge]));
      var sent = 0;
      await for (final chunk in source.openRead()) {
        if (isCancelled?.call() == true) {
          req.abort();
          throw const TransferCancelledException();
        }
        req.add(chunk);
        sent += chunk.length;
        onProgress?.call(sent, total);
      }
      final res = await req.close().timeout(_fsStreamTimeout);
      final raw = await res.transform(utf8.decoder).join().timeout(_fsTimeout);
      if (res.statusCode < 200 || res.statusCode >= 300) {
        throw FileTransferFailure('上传失败（HTTP ${res.statusCode}）。');
      }
      final decoded = jsonDecode(raw);
      final proof = decoded is Map ? decoded['proof'] as String? : null;
      if (!_fsMatches(proof, _fsProof(code, ['ok', challenge, _fsUploadPath]))) {
        throw const FileTransferFailure('上传响应签名校验失败。');
      }
    } finally {
      client.close(force: true);
    }
  }

  Future<Map<String, dynamic>> _callJson(
    Uri baseUri,
    String code,
    String method,
    String path, {
    Map<String, String>? query,
    Map<String, dynamic>? body,
  }) async {
    if (!validTransferCode(code)) {
      throw const FileTransferFailure('请核对文件传输接收码。');
    }
    final client = HttpClient()
      ..connectionTimeout = _fsTimeout
      ..findProxy = (_) => 'DIRECT';
    try {
      final challenge = await _fetchChallenge(client, baseUri, code);
      final uri = baseUri.replace(path: path, queryParameters: query);
      final req = method == 'GET'
          ? await client.getUrl(uri).timeout(_fsTimeout)
          : await client.postUrl(uri).timeout(_fsTimeout);
      req.followRedirects = false;
      req.headers
        ..set('x-qg-fs-nonce', challenge)
        ..set('x-qg-fs-proof', _fsProof(code, ['$method:$path', challenge]));
      if (method == 'POST') {
        final payload = utf8.encode(jsonEncode(body ?? const <String, dynamic>{}));
        req.headers.contentType = ContentType.json;
        req.contentLength = payload.length;
        req.add(payload);
      }
      final res = await req.close().timeout(_fsTimeout);
      final raw = await res.transform(utf8.decoder).join().timeout(_fsTimeout);
      if (res.statusCode == HttpStatus.forbidden) {
        throw const FileTransferFailure('路径超出允许范围或对方未开启文件服务。');
      }
      if (res.statusCode == HttpStatus.unauthorized) {
        throw const FileTransferFailure('文件接收码不正确。');
      }
      if (res.statusCode < 200 || res.statusCode >= 300) {
        throw FileTransferFailure('文件操作失败（HTTP ${res.statusCode}）。');
      }
      final decoded = jsonDecode(raw);
      if (decoded is! Map<String, dynamic>) {
        throw const FileTransferFailure('主机返回的文件响应无效。');
      }
      final proof = decoded['proof'] as String?;
      if (!_fsMatches(proof, _fsProof(code, ['ok', challenge, path]))) {
        throw const FileTransferFailure('主机文件响应签名校验失败。');
      }
      return decoded;
    } finally {
      client.close(force: true);
    }
  }

  Future<String> _fetchChallenge(
    HttpClient client,
    Uri baseUri,
    String code,
  ) async {
    final hello = newTransferCode();
    final req = await client
        .getUrl(baseUri.replace(path: _fsChallengePath))
        .timeout(_fsTimeout);
    req.followRedirects = false;
    req.headers
      ..set('x-qg-fs-nonce', hello)
      ..set('x-qg-fs-proof', _fsProof(code, ['hello', hello]));
    final res = await req.close().timeout(_fsTimeout);
    if (res.statusCode != HttpStatus.ok) {
      throw FileTransferFailure('文件服务鉴权失败（HTTP ${res.statusCode}）。');
    }
    final raw = await res.transform(utf8.decoder).join().timeout(_fsTimeout);
    final decoded = jsonDecode(raw);
    if (decoded is! Map<String, dynamic>) {
      throw const FileTransferFailure('文件挑战响应无效。');
    }
    final challenge = decoded['challenge'] as String? ?? '';
    final proof = decoded['proof'] as String?;
    if (!_fsNoncePattern.hasMatch(challenge) ||
        !_fsMatches(proof, _fsProof(code, ['ready', hello, challenge]))) {
      throw const FileTransferFailure('文件挑战签名校验失败。');
    }
    return challenge;
  }
}

class TransferCancelledException implements Exception {
  const TransferCancelledException();
}

enum TransferDirection { upload, download }

enum TransferTaskStatus { queued, running, completed, cancelled, failed }

class TransferTask {
  const TransferTask({
    required this.id,
    required this.direction,
    required this.fileName,
    required this.totalBytes,
    required this.transferredBytes,
    required this.status,
    this.error,
  });

  final String id;
  final TransferDirection direction;
  final String fileName;
  final int totalBytes;
  final int transferredBytes;
  final TransferTaskStatus status;
  final String? error;

  double get progress =>
      totalBytes > 0 ? (transferredBytes / totalBytes).clamp(0.0, 1.0) : 0.0;

  TransferTask copyWith({
    int? totalBytes,
    int? transferredBytes,
    TransferTaskStatus? status,
    String? error,
  }) =>
      TransferTask(
        id: id,
        direction: direction,
        fileName: fileName,
        totalBytes: totalBytes ?? this.totalBytes,
        transferredBytes: transferredBytes ?? this.transferredBytes,
        status: status ?? this.status,
        error: error ?? this.error,
      );
}

typedef TransferRunner = Future<void> Function(
  void Function(int transferred, int total) onProgress,
  bool Function() isCancelled,
);

/// Concurrency-limited bidirectional transfer queue with live progress & cancel.
class FileTransferQueue {
  FileTransferQueue({this.maxConcurrent = 2});

  final int maxConcurrent;
  final _tasks = ValueNotifier<List<TransferTask>>(const []);
  final _runners = <String, TransferRunner>{};
  final _cancelled = <String>{};
  int _activeCount = 0;
  int _seq = 0;

  ValueListenable<List<TransferTask>> get tasks => _tasks;

  String enqueue({
    required TransferDirection direction,
    required String fileName,
    required int totalBytes,
    required TransferRunner run,
  }) {
    final id = 'tx-${++_seq}';
    _runners[id] = run;
    _tasks.value = [
      ..._tasks.value,
      TransferTask(
        id: id,
        direction: direction,
        fileName: fileName,
        totalBytes: totalBytes,
        transferredBytes: 0,
        status: TransferTaskStatus.queued,
      ),
    ];
    _pump();
    return id;
  }

  void cancel(String id) {
    _cancelled.add(id);
    _runners.remove(id);
    _updateTask(
      id,
      (t) => t.status == TransferTaskStatus.completed
          ? t
          : t.copyWith(status: TransferTaskStatus.cancelled),
    );
  }

  void clearFinished() {
    _tasks.value = _tasks.value
        .where((t) =>
            t.status == TransferTaskStatus.queued ||
            t.status == TransferTaskStatus.running)
        .toList();
  }

  void dispose() {
    for (final task in _tasks.value) {
      _cancelled.add(task.id);
    }
    _runners.clear();
    _tasks.dispose();
  }

  void _pump() {
    while (_activeCount < maxConcurrent) {
      final next = _tasks.value
          .where((t) => t.status == TransferTaskStatus.queued)
          .firstOrNull;
      if (next == null) break;
      final runner = _runners.remove(next.id);
      if (runner == null) {
        _updateTask(
            next.id, (t) => t.copyWith(status: TransferTaskStatus.cancelled));
        continue;
      }
      _activeCount++;
      _updateTask(
          next.id, (t) => t.copyWith(status: TransferTaskStatus.running));
      unawaited(_execute(next.id, runner));
    }
  }

  Future<void> _execute(String id, TransferRunner runner) async {
    try {
      await runner(
        (transferred, total) {
          if (_cancelled.contains(id)) return;
          _updateTask(
            id,
            (t) => t.copyWith(
              transferredBytes: transferred,
              totalBytes: total > 0 ? total : t.totalBytes,
            ),
          );
        },
        () => _cancelled.contains(id),
      );
      if (_cancelled.contains(id)) {
        _updateTask(
            id, (t) => t.copyWith(status: TransferTaskStatus.cancelled));
      } else {
        _updateTask(
          id,
          (t) => t.copyWith(
            transferredBytes: t.totalBytes > 0 ? t.totalBytes : t.transferredBytes,
            status: TransferTaskStatus.completed,
          ),
        );
      }
    } on TransferCancelledException {
      _updateTask(id, (t) => t.copyWith(status: TransferTaskStatus.cancelled));
    } on Exception catch (e) {
      _updateTask(
        id,
        (t) => t.copyWith(status: TransferTaskStatus.failed, error: '$e'),
      );
    } finally {
      _activeCount--;
      _pump();
    }
  }

  void _updateTask(String id, TransferTask Function(TransferTask) transform) {
    _tasks.value = [
      for (final task in _tasks.value)
        if (task.id == id) transform(task) else task,
    ];
  }
}
