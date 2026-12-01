// SPDX-License-Identifier: GPL-3.0-only

import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:crypto/crypto.dart';
import 'package:flutter/services.dart';

import 'auto_lock_service.dart';
import 'file_transfer_service.dart';

const _sessionChallengePath = '/v1/session/challenge';
const _sessionLockStatePath = '/v1/session/lockstate';
const _sessionLockPath = '/v1/session/lock';
final _sessionNoncePattern = RegExp(r'^[A-Za-z0-9_-]{43}$');
const _sessionTimeout = Duration(seconds: 4);

String _sessionProof(String key, List<String> fields) =>
    Hmac(sha256, base64Url.decode('$key='))
        .convert(utf8.encode(jsonEncode(['qg-session-v1', ...fields])))
        .toString();

bool _sessionMatches(String? value, String wanted) {
  if (value == null || value.length != wanted.length) return false;
  var different = 0;
  for (var i = 0; i < wanted.length; i++) {
    different |= value.codeUnitAt(i) ^ wanted.codeUnitAt(i);
  }
  return different == 0;
}

/// Snapshot returned by the host's TCP 47995 `/v1/session/lockstate` endpoint.
class HostSessionLockState {
  const HostSessionLockState({
    required this.locked,
    required this.autoLockOnDisconnect,
    required this.streaming,
  });

  /// `true` when the Windows Winlogon lock screen is active, `false` when the
  /// interactive desktop is active, or `null` if unknown.
  final bool? locked;
  final bool autoLockOnDisconnect;
  final bool? streaming;
}

/// Host-side HTTP handler on TCP 47995 providing lock-screen state inspection
/// and authenticated immediate workstation locking.
class SessionControlServer {
  SessionControlServer({
    required this.code,
    required this.readLockState,
    required this.lockNow,
  });

  final String code;
  final Future<HostSessionLockState> Function() readLockState;
  final Future<bool> Function() lockNow;
  bool enabled = true;
  final _challenges = <String, DateTime>{};

  static bool handles(String path) =>
      path == _sessionChallengePath ||
      path == _sessionLockStatePath ||
      path == _sessionLockPath;

  Future<void> handle(HttpRequest request) async {
    final reply = request.response;
    reply.persistentConnection = false;
    reply.headers.set(HttpHeaders.cacheControlHeader, 'no-store');
    reply.headers.contentType = ContentType.json;
    try {
      if (!enabled) {
        reply.statusCode = HttpStatus.forbidden;
        return;
      }
      final token = request.headers.value('x-qg-session-nonce') ?? '';
      final proof = request.headers.value('x-qg-session-proof');
      if (!_sessionNoncePattern.hasMatch(token)) {
        reply.statusCode = HttpStatus.unauthorized;
        return;
      }

      if (request.method == 'GET' && request.uri.path == _sessionChallengePath) {
        if (!_sessionMatches(proof, _sessionProof(code, ['hello', token]))) {
          reply.statusCode = HttpStatus.unauthorized;
          return;
        }
        final now = DateTime.now();
        _challenges.removeWhere((_, expires) => !now.isBefore(expires));
        if (_challenges.length >= 32) {
          reply.statusCode = HttpStatus.tooManyRequests;
          return;
        }
        final challenge = newTransferCode();
        _challenges[challenge] = now.add(const Duration(seconds: 30));
        reply.write(jsonEncode({
          'challenge': challenge,
          'proof': _sessionProof(code, ['ready', token, challenge]),
        }));
        return;
      }

      if (request.method == 'GET' && request.uri.path == _sessionLockStatePath) {
        if (!_consumeChallenge(token, proof, 'lockstate')) {
          reply.statusCode = HttpStatus.unauthorized;
          return;
        }
        final state = await readLockState();
        reply.write(jsonEncode({
          'locked': state.locked,
          'autoLockOnDisconnect': state.autoLockOnDisconnect,
          'streaming': state.streaming,
          'proof': _sessionProof(code, [
            'lockstate-ok',
            token,
            '${state.locked}',
            '${state.autoLockOnDisconnect}',
          ]),
        }));
        return;
      }

      if (request.method == 'POST' &&
          request.uri.path == _sessionLockPath &&
          request.contentLength == 0) {
        if (!_consumeChallenge(token, proof, 'lock')) {
          reply.statusCode = HttpStatus.unauthorized;
          return;
        }
        if (await lockNow()) {
          reply.statusCode = HttpStatus.accepted;
          reply.write(jsonEncode({
            'proof': _sessionProof(code, ['locked', token]),
          }));
        } else {
          reply.statusCode = HttpStatus.internalServerError;
        }
        return;
      }

      reply.statusCode = HttpStatus.badRequest;
    } on Exception {
      reply.statusCode = HttpStatus.badRequest;
    } finally {
      try {
        await reply.close();
      } on IOException {
        // Host may be transitioning desktop state.
      }
    }
  }

  bool _consumeChallenge(String token, String? proof, String action) {
    final expires = _challenges[token];
    if (expires == null ||
        !DateTime.now().isBefore(expires) ||
        !_sessionMatches(proof, _sessionProof(code, [action, token]))) {
      return false;
    }
    _challenges.remove(token);
    return true;
  }

  static const _channel = MethodChannel('lulu/host_tray');

  static Future<HostSessionLockState> readWindowsState() async {
    bool? locked;
    bool? streaming;
    try {
      locked = await _channel.invokeMethod<bool>('sessionLocked');
      streaming = await _channel.invokeMethod<bool>('sunshineStreaming');
    } on PlatformException {
      // Leave unknown if native runner rejects.
    } on MissingPluginException {
      // Older runner without sessionLocked support.
    }
    final autoLock = await AutoLockService.isEnabled();
    return HostSessionLockState(
      locked: locked,
      autoLockOnDisconnect: autoLock,
      streaming: streaming,
    );
  }

  static Future<bool> lockWindowsNow() async {
    try {
      return await _channel.invokeMethod<bool>('lockNow') ?? false;
    } on PlatformException {
      return false;
    } on MissingPluginException {
      return false;
    }
  }
}

/// Controller-side client talking to the host's TCP 47995 session control API.
class SessionControlClient {
  const SessionControlClient();

  Future<HostSessionLockState> fetchLockState(Uri baseUri, String code) async {
    if (!validTransferCode(code)) {
      throw const FileTransferFailure('请核对控制鉴权码。');
    }
    final client = HttpClient()
      ..connectionTimeout = _sessionTimeout
      ..findProxy = (_) => 'DIRECT';
    try {
      final challenge = await _fetchChallenge(client, baseUri, code);
      final req = await client
          .getUrl(baseUri.replace(path: _sessionLockStatePath))
          .timeout(_sessionTimeout);
      req.followRedirects = false;
      req.headers
        ..set('x-qg-session-nonce', challenge)
        ..set('x-qg-session-proof', _sessionProof(code, ['lockstate', challenge]));
      final res = await req.close().timeout(_sessionTimeout);
      if (res.statusCode != HttpStatus.ok) {
        throw FileTransferFailure('读取锁屏状态失败（HTTP ${res.statusCode}）。');
      }
      final body = await res.transform(utf8.decoder).join().timeout(_sessionTimeout);
      final decoded = jsonDecode(body);
      if (decoded is! Map<String, dynamic>) {
        throw const FileTransferFailure('主机返回的锁屏状态格式无效。');
      }
      final locked = decoded['locked'] as bool?;
      final autoLock = decoded['autoLockOnDisconnect'] as bool? ?? true;
      final streaming = decoded['streaming'] as bool?;
      final proof = decoded['proof'] as String?;
      final wanted = _sessionProof(code, [
        'lockstate-ok',
        challenge,
        '$locked',
        '$autoLock',
      ]);
      if (!_sessionMatches(proof, wanted)) {
        throw const FileTransferFailure('主机锁屏状态签名校验失败。');
      }
      return HostSessionLockState(
        locked: locked,
        autoLockOnDisconnect: autoLock,
        streaming: streaming,
      );
    } finally {
      client.close(force: true);
    }
  }

  Future<void> lockNow(Uri baseUri, String code) async {
    if (!validTransferCode(code)) {
      throw const FileTransferFailure('请核对控制鉴权码。');
    }
    final client = HttpClient()
      ..connectionTimeout = _sessionTimeout
      ..findProxy = (_) => 'DIRECT';
    try {
      final challenge = await _fetchChallenge(client, baseUri, code);
      final req = await client
          .postUrl(baseUri.replace(path: _sessionLockPath))
          .timeout(_sessionTimeout);
      req.followRedirects = false;
      req.contentLength = 0;
      req.headers
        ..set('x-qg-session-nonce', challenge)
        ..set('x-qg-session-proof', _sessionProof(code, ['lock', challenge]));
      final res = await req.close().timeout(_sessionTimeout);
      if (res.statusCode != HttpStatus.accepted) {
        throw FileTransferFailure('立即锁屏失败（HTTP ${res.statusCode}）。');
      }
      final body = await res.transform(utf8.decoder).join().timeout(_sessionTimeout);
      final decoded = jsonDecode(body);
      final proof = decoded is Map ? decoded['proof'] as String? : null;
      if (!_sessionMatches(proof, _sessionProof(code, ['locked', challenge]))) {
        throw const FileTransferFailure('主机锁屏回执签名校验失败。');
      }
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
        .getUrl(baseUri.replace(path: _sessionChallengePath))
        .timeout(_sessionTimeout);
    req.followRedirects = false;
    req.headers
      ..set('x-qg-session-nonce', hello)
      ..set('x-qg-session-proof', _sessionProof(code, ['hello', hello]));
    final res = await req.close().timeout(_sessionTimeout);
    if (res.statusCode != HttpStatus.ok) {
      throw FileTransferFailure('主机鉴权失败（HTTP ${res.statusCode}）。');
    }
    final body = await res.transform(utf8.decoder).join().timeout(_sessionTimeout);
    final decoded = jsonDecode(body);
    if (decoded is! Map<String, dynamic>) {
      throw const FileTransferFailure('主机挑战响应无效。');
    }
    final challenge = decoded['challenge'] as String? ?? '';
    final proof = decoded['proof'] as String?;
    if (!_sessionNoncePattern.hasMatch(challenge) ||
        !_sessionMatches(proof, _sessionProof(code, ['ready', hello, challenge]))) {
      throw const FileTransferFailure('主机挑战签名校验失败。');
    }
    return challenge;
  }
}
