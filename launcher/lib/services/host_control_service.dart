// SPDX-License-Identifier: GPL-3.0-only

import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';

import 'package:crypto/crypto.dart';
import 'package:flutter/services.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'adaptive_resolution_planner.dart';
import 'file_transfer_service.dart';
import 'privacy_screen_service.dart';

const _ctrlChallengePath = '/v1/ctrl/challenge';
const _displaysPath = '/v1/displays';
const _displaysResolutionPath = '/v1/displays/resolution';
const _displaysRestorePath = '/v1/displays/restore';
const _privacyStatusPath = '/v1/privacy/status';
const _privacySetPath = '/v1/privacy/set';
const _clipboardPath = '/v1/clipboard';
const _hardwarePath = '/v1/system/hardware';
const _sasPath = '/v1/system/sas';
const _macsPath = '/v1/network/macs';

final _ctrlNoncePattern = RegExp(r'^[A-Za-z0-9_-]{43}$');
const _ctrlTimeout = Duration(seconds: 5);
const int maxClipboardUtf8Bytes = 128 * 1024;
const int _maxJsonBodyBytes = 160 * 1024;

String _ctrlProof(String key, List<String> fields) =>
    Hmac(sha256, base64Url.decode('$key='))
        .convert(utf8.encode(jsonEncode(['qg-ctrl-v1', ...fields])))
        .toString();

bool _ctrlMatches(String? value, String wanted) {
  if (value == null || value.length != wanted.length) return false;
  var diff = 0;
  for (var i = 0; i < wanted.length; i++) {
    diff |= value.codeUnitAt(i) ^ wanted.codeUnitAt(i);
  }
  return diff == 0;
}

/// Independent opt-in host toggle for F10 bidirectional clipboard sync.
class ClipboardAccess {
  ClipboardAccess._();
  static final instance = ClipboardAccess._();
  static const _enabledKey = 'qg_clipboard_enabled';

  Future<bool> isEnabled() async =>
      (await SharedPreferences.getInstance()).getBool(_enabledKey) ?? false;

  Future<void> setEnabled(bool enabled) async {
    final prefs = await SharedPreferences.getInstance();
    if (!await prefs.setBool(_enabledKey, enabled)) {
      await prefs.reload();
      throw StateError('无法保存双向剪贴板设置。');
    }
  }
}

class HostDisplaysResponse {
  const HostDisplaysResponse({
    required this.displays,
    required this.hasSavedSnapshot,
  });

  final List<HostDisplayInfo> displays;
  final bool hasSavedSnapshot;
}

class HostPrivacyStatus {
  const HostPrivacyStatus({
    required this.active,
    required this.dismissedByHost,
    required this.mode,
    required this.streaming,
  });

  final bool active;
  final bool dismissedByHost;
  final PrivacyMode mode;
  final bool? streaming;
}

class HostHardwareTelemetry {
  const HostHardwareTelemetry({
    required this.cpuPercent,
    required this.memoryUsedMb,
    required this.memoryTotalMb,
    required this.gpuName,
    required this.uptimeSeconds,
  });

  factory HostHardwareTelemetry.fromJson(Map<String, dynamic> json) =>
      HostHardwareTelemetry(
        cpuPercent: (json['cpuPercent'] as num?)?.toInt() ?? -1,
        memoryUsedMb: (json['memoryUsedMb'] as num?)?.toInt() ?? 0,
        memoryTotalMb: (json['memoryTotalMb'] as num?)?.toInt() ?? 0,
        gpuName: json['gpuName'] as String? ?? '',
        uptimeSeconds: (json['uptimeSeconds'] as num?)?.toInt() ?? 0,
      );

  final int cpuPercent;
  final int memoryUsedMb;
  final int memoryTotalMb;
  final String gpuName;
  final int uptimeSeconds;

  Map<String, dynamic> toJson() => {
        'cpuPercent': cpuPercent,
        'memoryUsedMb': memoryUsedMb,
        'memoryTotalMb': memoryTotalMb,
        'gpuName': gpuName,
        'uptimeSeconds': uptimeSeconds,
      };
}

class HostWiredMac {
  const HostWiredMac({required this.name, required this.mac});

  factory HostWiredMac.fromJson(Map<String, dynamic> json) => HostWiredMac(
        name: json['name'] as String? ?? 'Ethernet',
        mac: json['mac'] as String? ?? '',
      );

  final String name;
  final String mac;

  Map<String, dynamic> toJson() => {'name': name, 'mac': mac};
}

/// Watches host streaming samples and restores any remotely changed display
/// resolution as soon as a confirmed active->idle edge occurs.
class DisplayRestoreWatcher {
  DisplayRestoreWatcher({
    Future<void> Function()? restore,
  }) : _restore = restore ?? _defaultRestore;

  static const _channel = MethodChannel('lulu/host_tray');
  final Future<void> Function() _restore;
  bool _hadActiveSession = false;

  void reset() => _hadActiveSession = false;

  Future<void> onSessionSample(bool? active) async {
    if (active == null) return;
    if (active) {
      _hadActiveSession = true;
      return;
    }
    if (!_hadActiveSession) return;
    _hadActiveSession = false;
    try {
      await _restore();
    } on Exception {
      // Best-effort restore must never crash the tray loop.
    }
  }

  static Future<void> _defaultRestore() async {
    try {
      await _channel.invokeMethod<bool>('restoreDisplays');
    } on MissingPluginException {
      // Non-Windows or older runner.
    }
  }
}

/// Unified host-side TCP 47995 control-plane server (M4.1 + M4.2):
/// F09 displays/adaptive resolution, F01 bidirectional privacy screen,
/// F10 opt-in clipboard, F12 hardware telemetry, SAS, and F07 wired MACs.
class HostControlServer {
  HostControlServer({
    required this.code,
    required this.listDisplays,
    required this.setResolution,
    required this.restoreDisplays,
    required this.readPrivacyStatus,
    required this.setPrivacyEnabled,
    required this.isClipboardEnabled,
    required this.readClipboardText,
    required this.writeClipboardText,
    required this.readHardwareTelemetry,
    required this.triggerSas,
    required this.listWiredMacs,
  });

  final String code;
  final Future<HostDisplaysResponse> Function() listDisplays;
  final Future<bool> Function(String deviceName, int width, int height, int refreshHz)
      setResolution;
  final Future<bool> Function() restoreDisplays;
  final Future<HostPrivacyStatus> Function() readPrivacyStatus;
  final Future<bool> Function(bool enabled, PrivacyMode? mode) setPrivacyEnabled;
  final Future<bool> Function() isClipboardEnabled;
  final Future<String> Function() readClipboardText;
  final Future<void> Function(String text) writeClipboardText;
  final Future<HostHardwareTelemetry> Function() readHardwareTelemetry;
  final Future<bool> Function() triggerSas;
  final Future<List<HostWiredMac>> Function() listWiredMacs;

  bool enabled = true;
  final _challenges = <String, DateTime>{};

  static bool handles(String path) => const {
        _ctrlChallengePath,
        _displaysPath,
        _displaysResolutionPath,
        _displaysRestorePath,
        _privacyStatusPath,
        _privacySetPath,
        _clipboardPath,
        _hardwarePath,
        _sasPath,
        _macsPath,
      }.contains(path);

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
      final token = request.headers.value('x-qg-ctrl-nonce') ?? '';
      final proof = request.headers.value('x-qg-ctrl-proof');
      if (!_ctrlNoncePattern.hasMatch(token)) {
        reply.statusCode = HttpStatus.unauthorized;
        return;
      }
      final path = request.uri.path;
      if (request.method == 'GET' && path == _ctrlChallengePath) {
        if (!_ctrlMatches(proof, _ctrlProof(code, ['hello', token]))) {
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
        reply.write(jsonEncode({
          'challenge': challenge,
          'proof': _ctrlProof(code, ['ready', token, challenge]),
        }));
        return;
      }

      if (!_consumeChallenge(token, proof, '${request.method}:$path')) {
        reply.statusCode = HttpStatus.unauthorized;
        return;
      }

      switch ((request.method, path)) {
        case ('GET', _displaysPath):
          final info = await listDisplays();
          reply.write(jsonEncode({
            'displays': [for (final d in info.displays) d.toJson()],
            'hasSavedSnapshot': info.hasSavedSnapshot,
            'proof': _ctrlProof(code, ['ok', token, path]),
          }));
        case ('POST', _displaysResolutionPath):
          final body = await _readJsonObject(request);
          if (body == null) {
            reply.statusCode = HttpStatus.badRequest;
            return;
          }
          final deviceName = body['deviceName'] as String? ?? '';
          final width = (body['width'] as num?)?.toInt() ?? 0;
          final height = (body['height'] as num?)?.toInt() ?? 0;
          final hz = (body['refreshHz'] as num?)?.toInt() ?? 60;
          if (deviceName.isEmpty || width < 640 || height < 480) {
            reply.statusCode = HttpStatus.badRequest;
            return;
          }
          final ok = await setResolution(deviceName, width, height, hz);
          reply.statusCode = ok ? HttpStatus.ok : HttpStatus.unprocessableEntity;
          reply.write(jsonEncode({
            'ok': ok,
            'proof': _ctrlProof(code, ['ok', token, path]),
          }));
        case ('POST', _displaysRestorePath):
          final ok = await restoreDisplays();
          reply.statusCode = ok ? HttpStatus.ok : HttpStatus.internalServerError;
          reply.write(jsonEncode({
            'ok': ok,
            'proof': _ctrlProof(code, ['ok', token, path]),
          }));
        case ('GET', _privacyStatusPath):
          final status = await readPrivacyStatus();
          reply.write(jsonEncode({
            'active': status.active,
            'dismissedByHost': status.dismissedByHost,
            'mode': status.mode.name,
            'streaming': status.streaming,
            'proof': _ctrlProof(code, ['ok', token, path]),
          }));
        case ('POST', _privacySetPath):
          final body = await _readJsonObject(request);
          if (body == null || body['enabled'] is! bool) {
            reply.statusCode = HttpStatus.badRequest;
            return;
          }
          final wantEnabled = body['enabled'] as bool;
          final modeRaw = body['mode'] as String?;
          final mode = modeRaw == null
              ? null
              : PrivacyMode.values
                  .where((item) => item.name == modeRaw)
                  .firstOrNull;
          final ok = await setPrivacyEnabled(wantEnabled, mode);
          final updated = await readPrivacyStatus();
          reply.statusCode = ok ? HttpStatus.ok : HttpStatus.conflict;
          reply.write(jsonEncode({
            'ok': ok,
            'active': updated.active,
            'dismissedByHost': updated.dismissedByHost,
            'mode': updated.mode.name,
            'proof': _ctrlProof(code, ['ok', token, path]),
          }));
        case ('GET', _clipboardPath):
          if (!await isClipboardEnabled()) {
            reply.statusCode = HttpStatus.forbidden;
            return;
          }
          final text = await readClipboardText();
          final bytes = utf8.encode(text);
          final safeText = bytes.length <= maxClipboardUtf8Bytes
              ? text
              : utf8.decode(bytes.sublist(0, maxClipboardUtf8Bytes),
                  allowMalformed: true);
          reply.write(jsonEncode({
            'text': safeText,
            'truncated': bytes.length > maxClipboardUtf8Bytes,
            'proof': _ctrlProof(code, ['ok', token, path]),
          }));
        case ('POST', _clipboardPath):
          if (!await isClipboardEnabled()) {
            reply.statusCode = HttpStatus.forbidden;
            return;
          }
          final body = await _readJsonObject(request);
          if (body == null || body['text'] is! String) {
            reply.statusCode = HttpStatus.badRequest;
            return;
          }
          final text = body['text'] as String;
          if (utf8.encode(text).length > maxClipboardUtf8Bytes) {
            reply.statusCode = HttpStatus.requestEntityTooLarge;
            return;
          }
          await writeClipboardText(text);
          reply.write(jsonEncode({
            'ok': true,
            'proof': _ctrlProof(code, ['ok', token, path]),
          }));
        case ('GET', _hardwarePath):
          final snap = await readHardwareTelemetry();
          reply.write(jsonEncode({
            ...snap.toJson(),
            'proof': _ctrlProof(code, ['ok', token, path]),
          }));
        case ('POST', _sasPath):
          final ok = await triggerSas();
          reply.write(jsonEncode({
            'ok': ok,
            'requiresElevatedService': !ok,
            'proof': _ctrlProof(code, ['ok', token, path]),
          }));
        case ('GET', _macsPath):
          final macs = await listWiredMacs();
          reply.write(jsonEncode({
            'macs': [for (final m in macs) m.toJson()],
            'proof': _ctrlProof(code, ['ok', token, path]),
          }));
        default:
          reply.statusCode = HttpStatus.badRequest;
      }
    } on _BodyTooLargeException {
      reply.statusCode = HttpStatus.requestEntityTooLarge;
    } on Exception {
      reply.statusCode = HttpStatus.badRequest;
    } finally {
      try {
        await reply.close();
      } on IOException {
        // Ignore broken client pipe.
      }
    }
  }

  bool _consumeChallenge(String token, String? proof, String action) {
    final expires = _challenges[token];
    if (expires == null ||
        !DateTime.now().isBefore(expires) ||
        !_ctrlMatches(proof, _ctrlProof(code, [action, token]))) {
      return false;
    }
    _challenges.remove(token);
    return true;
  }

  Future<Map<String, dynamic>?> _readJsonObject(HttpRequest request) async {
    final builder = BytesBuilder(copy: false);
    await for (final chunk in request) {
      if (builder.length + chunk.length > _maxJsonBodyBytes) {
        throw const _BodyTooLargeException();
      }
      builder.add(chunk);
    }
    final bytes = builder.takeBytes();
    if (bytes.isEmpty) return <String, dynamic>{};
    final decoded = jsonDecode(utf8.decode(bytes));
    return decoded is Map<String, dynamic> ? decoded : null;
  }

  static const _channel = MethodChannel('lulu/host_tray');

  static HostControlServer createWindows({required String code}) =>
      HostControlServer(
        code: code,
        listDisplays: () async {
          final raw =
              await _channel.invokeMapMethod<String, Object?>('listDisplays');
          final displays = <HostDisplayInfo>[];
          for (final item in (raw?['displays'] as List? ?? const [])) {
            if (item is Map) {
              displays.add(HostDisplayInfo.fromJson(
                  Map<String, dynamic>.from(item)));
            }
          }
          return HostDisplaysResponse(
            displays: displays,
            hasSavedSnapshot: raw?['hasSavedSnapshot'] as bool? ?? false,
          );
        },
        setResolution: (deviceName, width, height, refreshHz) async =>
            await _channel.invokeMethod<bool>('setDisplayResolution', {
              'deviceName': deviceName,
              'width': width,
              'height': height,
              'refreshHz': refreshHz,
            }) ??
            false,
        restoreDisplays: () async =>
            await _channel.invokeMethod<bool>('restoreDisplays') ?? false,
        readPrivacyStatus: () async {
          final snap =
              await PrivacyScreenService.instance.remoteStatusSnapshot();
          return HostPrivacyStatus(
            active: snap.active,
            dismissedByHost: snap.dismissedByHost,
            mode: snap.mode,
            streaming: snap.streaming,
          );
        },
        setPrivacyEnabled: (enabled, mode) =>
            PrivacyScreenService.instance.setRemoteEnabled(enabled, mode: mode),
        isClipboardEnabled: ClipboardAccess.instance.isEnabled,
        readClipboardText: () async =>
            (await Clipboard.getData(Clipboard.kTextPlain))?.text ?? '',
        writeClipboardText: (text) =>
            Clipboard.setData(ClipboardData(text: text)),
        readHardwareTelemetry: () async {
          final raw = await _channel
              .invokeMapMethod<String, Object?>('hardwareTelemetry');
          return raw == null
              ? const HostHardwareTelemetry(
                  cpuPercent: -1,
                  memoryUsedMb: 0,
                  memoryTotalMb: 0,
                  gpuName: '',
                  uptimeSeconds: 0,
                )
              : HostHardwareTelemetry.fromJson(Map<String, dynamic>.from(raw));
        },
        triggerSas: () async =>
            await _channel.invokeMethod<bool>('sendSas') ?? false,
        listWiredMacs: () async {
          final raw = await _channel.invokeListMethod<Object?>('wiredMacAddresses');
          return [
            for (final item in raw ?? const [])
              if (item is Map)
                HostWiredMac.fromJson(Map<String, dynamic>.from(item)),
          ];
        },
      );
}

class _BodyTooLargeException implements Exception {
  const _BodyTooLargeException();
}

/// Controller-side client for TCP 47995 [HostControlServer].
class HostControlClient {
  const HostControlClient();

  Future<HostDisplaysResponse> fetchDisplays(Uri baseUri, String code) async {
    final json = await _call(baseUri, code, 'GET', _displaysPath);
    final displays = <HostDisplayInfo>[
      for (final item in (json['displays'] as List? ?? const []))
        if (item is Map)
          HostDisplayInfo.fromJson(Map<String, dynamic>.from(item)),
    ];
    return HostDisplaysResponse(
      displays: displays,
      hasSavedSnapshot: json['hasSavedSnapshot'] as bool? ?? false,
    );
  }

  Future<bool> setDisplayResolution(
    Uri baseUri,
    String code, {
    required String deviceName,
    required int width,
    required int height,
    int refreshHz = 60,
  }) async {
    final json = await _call(baseUri, code, 'POST', _displaysResolutionPath,
        body: {
          'deviceName': deviceName,
          'width': width,
          'height': height,
          'refreshHz': refreshHz,
        });
    return json['ok'] as bool? ?? false;
  }

  Future<bool> restoreDisplays(Uri baseUri, String code) async {
    final json = await _call(baseUri, code, 'POST', _displaysRestorePath);
    return json['ok'] as bool? ?? false;
  }

  Future<HostPrivacyStatus> fetchPrivacyStatus(Uri baseUri, String code) async {
    final json = await _call(baseUri, code, 'GET', _privacyStatusPath);
    return HostPrivacyStatus(
      active: json['active'] as bool? ?? false,
      dismissedByHost: json['dismissedByHost'] as bool? ?? false,
      mode: PrivacyMode.values.firstWhere(
        (m) => m.name == json['mode'],
        orElse: () => PrivacyMode.off,
      ),
      streaming: json['streaming'] as bool?,
    );
  }

  Future<HostPrivacyStatus> setPrivacyEnabled(
    Uri baseUri,
    String code, {
    required bool enabled,
    PrivacyMode? mode,
  }) async {
    final json = await _call(baseUri, code, 'POST', _privacySetPath, body: {
      'enabled': enabled,
      if (mode != null) 'mode': mode.name,
    });
    return HostPrivacyStatus(
      active: json['active'] as bool? ?? false,
      dismissedByHost: json['dismissedByHost'] as bool? ?? false,
      mode: PrivacyMode.values.firstWhere(
        (m) => m.name == json['mode'],
        orElse: () => PrivacyMode.black,
      ),
      streaming: true,
    );
  }

  Future<String> pullClipboard(Uri baseUri, String code) async {
    final json = await _call(baseUri, code, 'GET', _clipboardPath);
    return json['text'] as String? ?? '';
  }

  Future<void> pushClipboard(Uri baseUri, String code, String text) async {
    if (utf8.encode(text).length > maxClipboardUtf8Bytes) {
      throw const FileTransferFailure('剪贴板文本超过 128 KiB 上限。');
    }
    await _call(baseUri, code, 'POST', _clipboardPath, body: {'text': text});
  }

  Future<HostHardwareTelemetry> fetchHardware(Uri baseUri, String code) async {
    final json = await _call(baseUri, code, 'GET', _hardwarePath);
    return HostHardwareTelemetry.fromJson(json);
  }

  Future<bool> sendSas(Uri baseUri, String code) async {
    final json = await _call(baseUri, code, 'POST', _sasPath);
    return json['ok'] as bool? ?? false;
  }

  Future<List<HostWiredMac>> fetchWiredMacs(Uri baseUri, String code) async {
    final json = await _call(baseUri, code, 'GET', _macsPath);
    return [
      for (final item in (json['macs'] as List? ?? const []))
        if (item is Map) HostWiredMac.fromJson(Map<String, dynamic>.from(item)),
    ];
  }

  Future<Map<String, dynamic>> _call(
    Uri baseUri,
    String code,
    String method,
    String path, {
    Map<String, dynamic>? body,
  }) async {
    if (!validTransferCode(code)) {
      throw const FileTransferFailure('请核对控制鉴权码。');
    }
    final client = HttpClient()
      ..connectionTimeout = _ctrlTimeout
      ..findProxy = (_) => 'DIRECT';
    try {
      final challenge = await _fetchChallenge(client, baseUri, code);
      final uri = baseUri.replace(path: path);
      final req = method == 'GET'
          ? await client.getUrl(uri).timeout(_ctrlTimeout)
          : await client.postUrl(uri).timeout(_ctrlTimeout);
      req.followRedirects = false;
      req.headers
        ..set('x-qg-ctrl-nonce', challenge)
        ..set('x-qg-ctrl-proof', _ctrlProof(code, ['$method:$path', challenge]));
      if (method == 'POST') {
        final encoded = utf8.encode(jsonEncode(body ?? const <String, dynamic>{}));
        req.headers.contentType = ContentType.json;
        req.contentLength = encoded.length;
        req.add(encoded);
      }
      final res = await req.close().timeout(_ctrlTimeout);
      final raw = await res.transform(utf8.decoder).join().timeout(_ctrlTimeout);
      if (res.statusCode == HttpStatus.forbidden) {
        throw const FileTransferFailure('对方未开启该项远程协作功能。');
      }
      if (res.statusCode == HttpStatus.requestEntityTooLarge) {
        throw const FileTransferFailure('内容超过传输上限（128 KiB）。');
      }
      if (res.statusCode == HttpStatus.unauthorized) {
        throw const FileTransferFailure('主机控制鉴权码不正确。');
      }
      if (res.statusCode < 200 || res.statusCode >= 300) {
        throw FileTransferFailure('主机操作失败（HTTP ${res.statusCode}）。');
      }
      final decoded = jsonDecode(raw);
      if (decoded is! Map<String, dynamic>) {
        throw const FileTransferFailure('主机响应格式无效。');
      }
      final proof = decoded['proof'] as String?;
      if (!_ctrlMatches(proof, _ctrlProof(code, ['ok', challenge, path]))) {
        throw const FileTransferFailure('主机控制响应签名校验失败。');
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
        .getUrl(baseUri.replace(path: _ctrlChallengePath))
        .timeout(_ctrlTimeout);
    req.followRedirects = false;
    req.headers
      ..set('x-qg-ctrl-nonce', hello)
      ..set('x-qg-ctrl-proof', _ctrlProof(code, ['hello', hello]));
    final res = await req.close().timeout(_ctrlTimeout);
    if (res.statusCode != HttpStatus.ok) {
      throw FileTransferFailure('主机鉴权失败（HTTP ${res.statusCode}）。');
    }
    final raw = await res.transform(utf8.decoder).join().timeout(_ctrlTimeout);
    final decoded = jsonDecode(raw);
    if (decoded is! Map<String, dynamic>) {
      throw const FileTransferFailure('主机挑战响应无效。');
    }
    final challenge = decoded['challenge'] as String? ?? '';
    final proof = decoded['proof'] as String?;
    if (!_ctrlNoncePattern.hasMatch(challenge) ||
        !_ctrlMatches(proof, _ctrlProof(code, ['ready', hello, challenge]))) {
      throw const FileTransferFailure('主机挑战签名校验失败。');
    }
    return challenge;
  }
}
