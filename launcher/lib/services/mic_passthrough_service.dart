// SPDX-License-Identifier: GPL-3.0-only

import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';

import 'package:crypto/crypto.dart';
import 'package:flutter/services.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'file_transfer_service.dart';

const _micChallengePath = '/v1/mic/challenge';
const _micStatusPath = '/v1/mic/status';
const _micSessionPath = '/v1/mic/session';
const _micStopPath = '/v1/mic/stop';

final _micNoncePattern = RegExp(r'^[A-Za-z0-9_-]{43}$');
const _micTimeout = Duration(seconds: 4);
const String vbCableInstallGuideUrl = 'https://vb-audio.com/Cable/';

String _micProof(String key, List<String> fields) =>
    Hmac(sha256, base64Url.decode('$key='))
        .convert(utf8.encode(jsonEncode(['qg-mic-v1', ...fields])))
        .toString();

bool _micMatches(String? value, String wanted) {
  if (value == null || value.length != wanted.length) return false;
  var diff = 0;
  for (var i = 0; i < wanted.length; i++) {
    diff |= value.codeUnitAt(i) ^ wanted.codeUnitAt(i);
  }
  return diff == 0;
}

/// Independent opt-in host toggle for M5.2 microphone passthrough.
class MicAccess {
  MicAccess._();
  static final instance = MicAccess._();
  static const _enabledKey = 'qg_mic_enabled';

  Future<bool> isEnabled() async =>
      (await SharedPreferences.getInstance()).getBool(_enabledKey) ?? false;

  Future<void> setEnabled(bool enabled) async {
    final prefs = await SharedPreferences.getInstance();
    if (!await prefs.setBool(_enabledKey, enabled)) {
      await prefs.reload();
      throw StateError('无法保存麦克风直连设置。');
    }
  }
}

class HostAudioOutputDevice {
  const HostAudioOutputDevice({
    required this.id,
    required this.name,
    required this.isVirtual,
  });

  factory HostAudioOutputDevice.fromJson(Map<String, dynamic> json) =>
      HostAudioOutputDevice(
        id: (json['id'] as num?)?.toInt() ?? 0,
        name: json['name'] as String? ?? '',
        isVirtual: json['isVirtual'] as bool? ?? false,
      );

  final int id;
  final String name;
  final bool isVirtual;

  Map<String, dynamic> toJson() => {
        'id': id,
        'name': name,
        'isVirtual': isVirtual,
      };
}

class HostMicStatus {
  const HostMicStatus({
    required this.enabled,
    required this.virtualCableDetected,
    required this.selectedDevice,
    required this.devices,
    required this.activeSession,
    required this.installGuideUrl,
  });

  factory HostMicStatus.fromJson(Map<String, dynamic> json) => HostMicStatus(
        enabled: json['enabled'] as bool? ?? false,
        virtualCableDetected: json['virtualCableDetected'] as bool? ?? false,
        selectedDevice: json['selectedDevice'] as String? ?? '',
        devices: [
          for (final item in (json['devices'] as List? ?? const []))
            if (item is Map)
              HostAudioOutputDevice.fromJson(Map<String, dynamic>.from(item)),
        ],
        activeSession: json['activeSession'] as bool? ?? false,
        installGuideUrl:
            json['installGuideUrl'] as String? ?? vbCableInstallGuideUrl,
      );

  final bool enabled;
  final bool virtualCableDetected;
  final String selectedDevice;
  final List<HostAudioOutputDevice> devices;
  final bool activeSession;
  final String installGuideUrl;
}

class MicSessionGrant {
  const MicSessionGrant({
    required this.port,
    required this.token,
    required this.sampleRate,
    required this.channels,
    required this.frameMs,
    required this.virtualCableDetected,
    required this.selectedDevice,
  });

  final int port;
  final String token;
  final int sampleRate;
  final int channels;
  final int frameMs;
  final bool virtualCableDetected;
  final String selectedDevice;
}

/// Wire-compatible Dart representation of Kotlin `MicPacketizer`'s 14-byte
/// `LMIC` header.
class MicPacketHeader {
  const MicPacketHeader({
    required this.sequence,
    required this.timestampMs,
    required this.payloadLength,
  });

  static const int headerBytes = 14;
  static const int maxPayloadBytes = 4000;

  final int sequence;
  final int timestampMs;
  final int payloadLength;

  Uint8List encode(Uint8List payload) {
    final len = payload.length.clamp(0, maxPayloadBytes);
    final out = Uint8List(headerBytes + len);
    final data = ByteData.sublistView(out);
    out[0] = 0x4C; // 'L'
    out[1] = 0x4D; // 'M'
    out[2] = 0x49; // 'I'
    out[3] = 0x43; // 'C'
    data.setUint32(4, sequence, Endian.big);
    data.setUint32(8, timestampMs, Endian.big);
    data.setUint16(12, len, Endian.big);
    out.setRange(headerBytes, headerBytes + len, payload);
    return out;
  }

  static MicPacketHeader? decode(Uint8List bytes, [int offset = 0]) {
    if (bytes.length - offset < headerBytes) return null;
    if (bytes[offset] != 0x4C ||
        bytes[offset + 1] != 0x4D ||
        bytes[offset + 2] != 0x49 ||
        bytes[offset + 3] != 0x43) {
      return null;
    }
    final data = ByteData.sublistView(bytes, offset, offset + headerBytes);
    final seq = data.getUint32(4, Endian.big);
    final ts = data.getUint32(8, Endian.big);
    final len = data.getUint16(12, Endian.big);
    if (len > maxPayloadBytes) return null;
    return MicPacketHeader(
      sequence: seq,
      timestampMs: ts,
      payloadLength: len,
    );
  }
}

/// Host-side TCP 47995 microphone passthrough signaling & ephemeral private-IP
/// Opus frame ingest server (`qg-mic-v1`).
class MicPassthroughServer {
  MicPassthroughServer({
    required this.code,
    required this.isMicEnabled,
    required this.listAudioOutputs,
    this.onOpusFrame,
  });

  final String code;
  final Future<bool> Function() isMicEnabled;
  final Future<List<HostAudioOutputDevice>> Function() listAudioOutputs;
  final void Function(MicPacketHeader header, Uint8List opusPayload)?
      onOpusFrame;

  bool enabled = true;
  final _challenges = <String, DateTime>{};
  ServerSocket? _ingestListener;
  Socket? _activeClient;
  String? _activeToken;
  int receivedPackets = 0;

  bool get hasActiveSession => _ingestListener != null || _activeClient != null;

  static bool handles(String path) => const {
        _micChallengePath,
        _micStatusPath,
        _micSessionPath,
        _micStopPath,
      }.contains(path);

  Future<void> stopSession() async {
    _activeToken = null;
    final client = _activeClient;
    _activeClient = null;
    client?.destroy();
    final listener = _ingestListener;
    _ingestListener = null;
    await listener?.close();
  }

  Future<void> disable() async {
    enabled = false;
    await stopSession();
  }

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
      final token = request.headers.value('x-qg-mic-nonce') ?? '';
      final proof = request.headers.value('x-qg-mic-proof');
      if (!_micNoncePattern.hasMatch(token)) {
        reply.statusCode = HttpStatus.unauthorized;
        return;
      }
      final path = request.uri.path;
      if (request.method == 'GET' && path == _micChallengePath) {
        if (!_micMatches(proof, _micProof(code, ['hello', token]))) {
          reply.statusCode = HttpStatus.unauthorized;
          return;
        }
        final now = DateTime.now();
        _challenges.removeWhere((_, expires) => !now.isBefore(expires));
        final challenge = newTransferCode();
        _challenges[challenge] = now.add(const Duration(seconds: 30));
        reply.write(jsonEncode({
          'challenge': challenge,
          'proof': _micProof(code, ['ready', token, challenge]),
        }));
        return;
      }

      if (!_consumeChallenge(token, proof, '${request.method}:$path')) {
        reply.statusCode = HttpStatus.unauthorized;
        return;
      }

      switch ((request.method, path)) {
        case ('GET', _micStatusPath):
          final micEnabled = await isMicEnabled();
          final outputs = await listAudioOutputs();
          final virtual = outputs.where((d) => d.isVirtual).firstOrNull;
          reply.write(jsonEncode({
            'enabled': micEnabled,
            'virtualCableDetected': virtual != null,
            'selectedDevice': virtual?.name ?? '',
            'devices': [for (final d in outputs) d.toJson()],
            'activeSession': hasActiveSession,
            'installGuideUrl': vbCableInstallGuideUrl,
            'proof': _micProof(code, ['ok', token, path]),
          }));
        case ('POST', _micSessionPath):
          if (!await isMicEnabled()) {
            reply.statusCode = HttpStatus.forbidden;
            return;
          }
          final outputs = await listAudioOutputs();
          final virtual = outputs.where((d) => d.isVirtual).firstOrNull;
          final hostHeader = request.headers.host ?? '';
          final parsedHost = InternetAddress.tryParse(hostHeader);
          final bindAddress =
              (parsedHost != null && parsedHost.type == InternetAddressType.IPv4)
                  ? parsedHost
                  : InternetAddress.loopbackIPv4;
          await stopSession();
          final sessionToken = newTransferCode();
          final listener = await ServerSocket.bind(bindAddress, 0);
          _ingestListener = listener;
          _activeToken = sessionToken;
          listener.listen(_acceptIngestClient, onError: (Object _) {});
          reply.write(jsonEncode({
            'port': listener.port,
            'token': sessionToken,
            'codec': 'opus',
            'sampleRate': 48000,
            'channels': 1,
            'frameMs': 20,
            'virtualCableDetected': virtual != null,
            'selectedDevice': virtual?.name ?? '',
            'proof': _micProof(code, ['ok', token, path]),
          }));
        case ('POST', _micStopPath):
          await stopSession();
          reply.write(jsonEncode({
            'ok': true,
            'proof': _micProof(code, ['ok', token, path]),
          }));
        default:
          reply.statusCode = HttpStatus.badRequest;
      }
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

  void _acceptIngestClient(Socket socket) {
    final expectedToken = _activeToken;
    if (expectedToken == null || _activeClient != null) {
      socket.destroy();
      return;
    }
    _activeClient = socket;
    var authenticated = false;
    final buffer = <int>[];

    socket.listen(
      (chunk) {
        buffer.addAll(chunk);
        if (!authenticated) {
          final nl = buffer.indexOf(0x0A);
          if (nl < 0) {
            if (buffer.length > 128) socket.destroy();
            return;
          }
          final line = utf8.decode(buffer.sublist(0, nl), allowMalformed: true).trim();
          buffer.removeRange(0, nl + 1);
          if (!_micMatches(line, 'AUTH $expectedToken')) {
            socket.destroy();
            return;
          }
          authenticated = true;
        }
        while (buffer.length >= MicPacketHeader.headerBytes) {
          final headerBytes = Uint8List.fromList(
            buffer.sublist(0, MicPacketHeader.headerBytes),
          );
          final header = MicPacketHeader.decode(headerBytes);
          if (header == null) {
            socket.destroy();
            return;
          }
          final totalLen = MicPacketHeader.headerBytes + header.payloadLength;
          if (buffer.length < totalLen) break;
          final payload = Uint8List.fromList(
            buffer.sublist(MicPacketHeader.headerBytes, totalLen),
          );
          buffer.removeRange(0, totalLen);
          receivedPackets++;
          onOpusFrame?.call(header, payload);
        }
      },
      onDone: () {
        if (identical(_activeClient, socket)) {
          _activeClient = null;
        }
      },
      onError: (Object _) {
        if (identical(_activeClient, socket)) {
          _activeClient = null;
        }
      },
    );
  }

  bool _consumeChallenge(String token, String? proof, String action) {
    final expires = _challenges[token];
    if (expires == null ||
        !DateTime.now().isBefore(expires) ||
        !_micMatches(proof, _micProof(code, [action, token]))) {
      return false;
    }
    _challenges.remove(token);
    return true;
  }

  static const _channel = MethodChannel('lulu/host_tray');

  static Future<List<HostAudioOutputDevice>> listWindowsAudioOutputs() async {
    try {
      final raw = await _channel.invokeListMethod<Object?>('listAudioOutputs');
      return [
        for (final item in raw ?? const [])
          if (item is Map)
            HostAudioOutputDevice.fromJson(Map<String, dynamic>.from(item)),
      ];
    } on PlatformException {
      return const [];
    } on MissingPluginException {
      return const [];
    }
  }
}

/// Controller-side client for TCP 47995 [MicPassthroughServer].
class MicPassthroughClient {
  const MicPassthroughClient();

  Future<HostMicStatus> fetchStatus(Uri baseUri, String code) async {
    final json = await _call(baseUri, code, 'GET', _micStatusPath);
    return HostMicStatus.fromJson(json);
  }

  Future<MicSessionGrant> startSession(Uri baseUri, String code) async {
    final json = await _call(baseUri, code, 'POST', _micSessionPath);
    return MicSessionGrant(
      port: (json['port'] as num?)?.toInt() ?? 0,
      token: json['token'] as String? ?? '',
      sampleRate: (json['sampleRate'] as num?)?.toInt() ?? 48000,
      channels: (json['channels'] as num?)?.toInt() ?? 1,
      frameMs: (json['frameMs'] as num?)?.toInt() ?? 20,
      virtualCableDetected: json['virtualCableDetected'] as bool? ?? false,
      selectedDevice: json['selectedDevice'] as String? ?? '',
    );
  }

  Future<void> stopSession(Uri baseUri, String code) async {
    await _call(baseUri, code, 'POST', _micStopPath);
  }

  Future<Map<String, dynamic>> _call(
    Uri baseUri,
    String code,
    String method,
    String path,
  ) async {
    if (!validTransferCode(code)) {
      throw const FileTransferFailure('请核对控制鉴权码。');
    }
    final client = HttpClient()
      ..connectionTimeout = _micTimeout
      ..findProxy = (_) => 'DIRECT';
    try {
      final challenge = await _fetchChallenge(client, baseUri, code);
      final uri = baseUri.replace(path: path);
      final req = method == 'GET'
          ? await client.getUrl(uri).timeout(_micTimeout)
          : await client.postUrl(uri).timeout(_micTimeout);
      req.followRedirects = false;
      if (method == 'POST') req.contentLength = 0;
      req.headers
        ..set('x-qg-mic-nonce', challenge)
        ..set('x-qg-mic-proof', _micProof(code, ['$method:$path', challenge]));
      final res = await req.close().timeout(_micTimeout);
      final raw = await res.transform(utf8.decoder).join().timeout(_micTimeout);
      if (res.statusCode == HttpStatus.forbidden) {
        throw const FileTransferFailure('对方未开启麦克风直连功能。');
      }
      if (res.statusCode == HttpStatus.unauthorized) {
        throw const FileTransferFailure('主机控制鉴权码不正确。');
      }
      if (res.statusCode < 200 || res.statusCode >= 300) {
        throw FileTransferFailure('麦克风操作失败（HTTP ${res.statusCode}）。');
      }
      final decoded = jsonDecode(raw);
      if (decoded is! Map<String, dynamic>) {
        throw const FileTransferFailure('主机麦克风响应无效。');
      }
      final proof = decoded['proof'] as String?;
      if (!_micMatches(proof, _micProof(code, ['ok', challenge, path]))) {
        throw const FileTransferFailure('主机麦克风签名校验失败。');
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
        .getUrl(baseUri.replace(path: _micChallengePath))
        .timeout(_micTimeout);
    req.followRedirects = false;
    req.headers
      ..set('x-qg-mic-nonce', hello)
      ..set('x-qg-mic-proof', _micProof(code, ['hello', hello]));
    final res = await req.close().timeout(_micTimeout);
    if (res.statusCode != HttpStatus.ok) {
      throw FileTransferFailure('主机鉴权失败（HTTP ${res.statusCode}）。');
    }
    final raw = await res.transform(utf8.decoder).join().timeout(_micTimeout);
    final decoded = jsonDecode(raw);
    if (decoded is! Map<String, dynamic>) {
      throw const FileTransferFailure('主机挑战响应无效。');
    }
    final challenge = decoded['challenge'] as String? ?? '';
    final proof = decoded['proof'] as String?;
    if (!_micNoncePattern.hasMatch(challenge) ||
        !_micMatches(proof, _micProof(code, ['ready', hello, challenge]))) {
      throw const FileTransferFailure('主机挑战签名校验失败。');
    }
    return challenge;
  }
}
