// SPDX-License-Identifier: GPL-3.0-only

import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:math';
import 'dart:typed_data';

import 'package:crypto/crypto.dart';
import 'package:xml/xml.dart';

import '../models/device.dart';
import '../models/quality_preset.dart';
import 'secure_store.dart';

/// Application entry advertised by Sunshine `/applist` for quick launch.
class SunshineAppEntry {
  const SunshineAppEntry({
    required this.id,
    required this.title,
  });

  final int id;
  final String title;
}

/// Negotiated parameters passed to the native Moonlight streaming engine.
class SunshineStreamSession {
  const SunshineStreamSession({
    required this.device,
    required this.appId,
    required this.appVersion,
    required this.gfeVersion,
    required this.rtspSessionUrl,
    required this.serverCodecModeSupport,
    required this.httpsPort,
    required this.riKeyHex,
    required this.riKeyId,
    required this.preset,
    required this.resumed,
    this.handshakeRtt,
    this.adaptationNote,
  });

  final Device device;
  final int appId;
  final String appVersion;
  final String? gfeVersion;
  final String? rtspSessionUrl;
  final int serverCodecModeSupport;
  final int httpsPort;
  final String riKeyHex;
  final int riKeyId;
  final QualityPreset preset;
  final bool resumed;
  final Duration? handshakeRtt;
  final String? adaptationNote;

  Map<String, Object?> toNativeArgs({
    required bool savePreview,
    String? previewPath,
    bool viewOnly = false,
    String? customShortcutsJson,
    String? unlockSecret,
    bool autoUnlock = false,
    bool hostLocked = false,
    bool canLockHost = false,
    String? controlCode,
    int autoReconnectAttempt = 0,
  }) =>
      {
        'deviceId': device.id,
        'deviceName': device.displayName,
        'address': device.meshAddress,
        'appId': appId,
        'appVersion': appVersion,
        if (gfeVersion != null) 'gfeVersion': gfeVersion,
        if (rtspSessionUrl != null) 'rtspSessionUrl': rtspSessionUrl,
        'serverCodecModeSupport': serverCodecModeSupport,
        'width': preset.width,
        'height': preset.height,
        'fps': preset.fps,
        'bitrateKbps': preset.bitrateKbps,
        'codecPreference': preset.codec.name,
        'qualityPresetId': preset.id,
        'riKeyHex': riKeyHex,
        'riKeyId': riKeyId,
        'savePreview': savePreview,
        if (previewPath != null) 'previewPath': previewPath,
        'viewOnly': viewOnly,
        if (customShortcutsJson != null)
          'customShortcutsJson': customShortcutsJson,
        if (unlockSecret != null && unlockSecret.isNotEmpty)
          'unlockSecret': unlockSecret,
        'autoUnlock': autoUnlock,
        'hostLocked': hostLocked,
        'canLockHost': canLockHost,
        if (controlCode != null && controlCode.isNotEmpty)
          'controlCode': controlCode,
        'autoReconnectAttempt': autoReconnectAttempt,
      };
}

class SunshineSessionException implements Exception {
  const SunshineSessionException(this.message, {this.needsPairing = false});

  final String message;
  final bool needsPairing;

  @override
  String toString() => message;
}

typedef XmlFetcher = Future<XmlDocument> Function(Uri uri);

/// Negotiates Sunshine /serverinfo, /applist, /launch, /resume and /cancel
/// over mutual TLS using LULU's own paired client identity in [SecureStore].
class SunshineSessionClient {
  SunshineSessionClient({
    SecureStore? secureStore,
    Random? random,
  })  : _secureStore = secureStore ?? SecureStore(),
        _random = random ?? Random.secure();

  final SecureStore _secureStore;
  final Random _random;

  // Stereo 2-channel mask: (0x3 << 16) | 2 = 196610
  static const int _stereoSurroundAudioInfo = 196610;

  Future<SunshineStreamSession> startOrResume({
    required Device device,
    required QualityPreset preset,
    String extraQueryParameters = '',
    int? overrideAppId,
    String? overrideAppName,
    void Function(String stage)? onStage,
    bool fastDirectTls = false,
    ({QualityPreset preset, String? note}) Function(Duration rtt)? adaptPreset,
    XmlFetcher? plainFetcherOverride,
    XmlFetcher? tlsFetcherOverride,
    Duration retryDelay = const Duration(milliseconds: 450),
  }) async {
    final certPem = await _secureStore.readClientCertPem();
    final keyPem = await _secureStore.readClientKeyPem();
    final uniqueId = await _secureStore.readUniqueId();
    final serverCertHex = await _secureStore.readServerCertHex(device.id);

    if (certPem == null ||
        certPem.isEmpty ||
        keyPem == null ||
        keyPem.isEmpty ||
        uniqueId == null ||
        uniqueId.isEmpty ||
        serverCertHex == null ||
        serverCertHex.isEmpty) {
      throw const SunshineSessionException(
        '尚未在强哥远程内完成与这台电脑的配对，请先完成一次配对。',
        needsPairing: true,
      );
    }

    final serverCertDer = _hexDecode(serverCertHex);
    HttpClient? plainClient;
    HttpClient? tlsClient;
    try {
      final plainGet = plainFetcherOverride ??
          ((Uri uri) {
            plainClient ??= HttpClient()..findProxy = (_) => 'DIRECT';
            return _getXml(plainClient!, uri);
          });
      final tlsGet = tlsFetcherOverride ??
          ((Uri uri) {
            tlsClient ??= _createTlsClient(
              certPem: certPem,
              keyPem: keyPem,
              serverCertDer: serverCertDer,
            );
            return _getXml(tlsClient!, uri);
          });

      // 1 & 2. Fast-path: when fastDirectTls is enabled, go straight to mutual-TLS
      //        /serverinfo on sunshinePort - 5, eliminating a full plaintext RTT
      //        (300-600ms saved on DERP relays). Automatically falls back to
      //        plaintext /serverinfo if a host uses a non-default HttpsPort.
      onStage?.call('正在探测主机信息…');
      var httpsPort = device.sunshinePort - 5;
      XmlDocument? fastTlsInfo;
      final rttWatch = Stopwatch()..start();

      if (fastDirectTls) {
        try {
          fastTlsInfo = await tlsGet(
            Uri(
              scheme: 'https',
              host: device.meshAddress,
              port: httpsPort,
              path: '/serverinfo',
              queryParameters: {'uniqueid': uniqueId},
            ),
          );
          rttWatch.stop();
        } on Object {
          fastTlsInfo = null;
        }
      }

      final XmlDocument tlsInfo;
      if (fastTlsInfo != null) {
        tlsInfo = fastTlsInfo;
      } else {
        rttWatch.reset();
        rttWatch.start();
        final plainInfo = await _withTransientRetry(
          () => plainGet(
            Uri.parse('${device.nvhttpBase}/serverinfo')
                .replace(queryParameters: {'uniqueid': uniqueId}),
          ),
          retryDelay: retryDelay,
        );
        rttWatch.stop();
        httpsPort =
            int.tryParse(_xmlText(plainInfo, 'HttpsPort') ?? '') ?? httpsPort;

        final infoUri = Uri(
          scheme: 'https',
          host: device.meshAddress,
          port: httpsPort,
          path: '/serverinfo',
          queryParameters: {'uniqueid': uniqueId},
        );
        tlsInfo = await _withTransientRetry(
          () => tlsGet(infoUri),
          retryDelay: retryDelay,
        );
      }
      final measuredRtt = rttWatch.elapsed;
      final adapted = adaptPreset?.call(measuredRtt);
      final effectivePreset = adapted?.preset ?? preset;
      final adaptationNote = adapted?.note;
      final pairStatus = _xmlText(tlsInfo, 'PairStatus');
      if (pairStatus != '1') {
        throw const SunshineSessionException(
          '对方电脑尚未信任本机证书，请重新配对。',
          needsPairing: true,
        );
      }

      final appVersion = _xmlText(tlsInfo, 'appversion');
      if (appVersion == null || appVersion.isEmpty) {
        throw const SunshineSessionException('对方电脑未返回有效版本号，请检查 Sunshine 状态。');
      }
      final gfeVersion = _xmlText(tlsInfo, 'GfeVersion');
      final codecSupport =
          int.tryParse(_xmlText(tlsInfo, 'ServerCodecModeSupport') ?? '') ?? 1;
      final currentGame =
          int.tryParse(_xmlText(tlsInfo, 'currentgame') ?? '') ?? 0;

      // 3. Resolve AppId if missing or overridden for Quick Launch.
      var appId = overrideAppId ??
          (overrideAppName == null ? device.appId : null);
      if (appId == null || appId <= 0) {
        onStage?.call('正在读取远程应用列表…');
        appId = await _resolveAppId(
          tlsGet: tlsGet,
          device: device,
          httpsPort: httpsPort,
          uniqueId: uniqueId,
          targetAppName: overrideAppName ?? device.appName,
        );
      }
      if (appId == null || appId <= 0) {
        throw SunshineSessionException(
          '在「${device.displayName}」上找不到应用「${device.appName}」，请检查 Sunshine 应用列表。',
        );
      }

      // 4. Generate per-session AES key & IV id for encrypted input/media.
      final riKeyBytes =
          Uint8List.fromList(List.generate(16, (_) => _random.nextInt(256)));
      final riKeyHex = _hexEncode(riKeyBytes);
      final riKeyId = _random.nextInt(0x7fffffff) + 1;

      var resuming = currentGame != 0 && currentGame == appId;
      onStage?.call(resuming ? '正在恢复远程桌面会话…' : '正在启动远程桌面会话…');
      // If a different app/session is stuck open on Sunshine, cancel it before launching.
      if (currentGame != 0 && currentGame != appId) {
        await _bestEffortCancel(
          tlsGet: tlsGet,
          device: device,
          httpsPort: httpsPort,
          uniqueId: uniqueId,
        );
        if (retryDelay > Duration.zero) await Future<void>.delayed(retryDelay);
      }

      final queryParams = <String, String>{
        'uniqueid': uniqueId,
        'appid': '$appId',
        'mode': '${effectivePreset.width}x${effectivePreset.height}x${effectivePreset.fps}',
        'additionalStates': '1',
        'sops': '0',
        'rikey': riKeyHex,
        'rikeyid': '$riKeyId',
        'localAudioPlayMode': '0',
        'surroundAudioInfo': '$_stereoSurroundAudioInfo',
        'remoteControllersBitmap': '0',
        'gcmap': '0',
        'gcpersist': '0',
      };
      _appendExtraQuery(queryParams, extraQueryParameters);

      Uri buildActionUri(String path) => Uri(
            scheme: 'https',
            host: device.meshAddress,
            port: httpsPort,
            path: path,
            queryParameters: queryParams,
          );

      XmlDocument launchDoc;
      if (resuming) {
        try {
          launchDoc = await tlsGet(buildActionUri('/resume'));
          final code = launchDoc.rootElement.getAttribute('status_code');
          if (code != '200') {
            throw const SunshineSessionException('stale-resume');
          }
        } on Object {
          // Stale Sunshine session: cleanly cancel and start a fresh /launch.
          resuming = false;
          await _bestEffortCancel(
            tlsGet: tlsGet,
            device: device,
            httpsPort: httpsPort,
            uniqueId: uniqueId,
          );
          if (retryDelay > Duration.zero) await Future<void>.delayed(retryDelay);
          launchDoc = await _withTransientRetry(
            () => tlsGet(buildActionUri('/launch')),
            retryDelay: retryDelay,
          );
        }
      } else {
        launchDoc = await _withTransientRetry(
          () => tlsGet(buildActionUri('/launch')),
          retryDelay: retryDelay,
        );
      }

      final statusCode = launchDoc.rootElement.getAttribute('status_code');
      if (statusCode != '200') {
        final msg = _xmlText(launchDoc, 'status_message') ??
            launchDoc.rootElement.getAttribute('status_message') ??
            '未知错误';
        throw SunshineSessionException('启动远程会话失败：$msg');
      }

      final sessionUrl = _xmlText(launchDoc, 'sessionUrl0');
      return SunshineStreamSession(
        device: device,
        appId: appId,
        appVersion: appVersion,
        gfeVersion: gfeVersion,
        rtspSessionUrl:
            (sessionUrl == null || sessionUrl.isEmpty) ? null : sessionUrl,
        serverCodecModeSupport: codecSupport,
        httpsPort: httpsPort,
        riKeyHex: riKeyHex,
        riKeyId: riKeyId,
        preset: effectivePreset,
        resumed: resuming,
        handshakeRtt: measuredRtt,
        adaptationNote: adaptationNote,
      );
    } on SunshineSessionException {
      rethrow;
    } on HandshakeException {
      throw const SunshineSessionException(
        '安全证书校验失败，对方电脑可能重装了 Sunshine，请重新配对。',
        needsPairing: true,
      );
    } on TimeoutException {
      throw SunshineSessionException(
        '连接「${device.displayName}」超时，请确认双方组网在线且 Sunshine 正常运行后重试。',
      );
    } on SocketException catch (e) {
      throw SunshineSessionException('无法连接到「${device.displayName}」：${e.message}');
    } on FormatException {
      throw const SunshineSessionException('本地保存的配对证书格式异常，请重新配对。',
          needsPairing: true);
    } finally {
      plainClient?.close(force: true);
      tlsClient?.close(force: true);
    }
  }

  Future<void> cancelSession({
    required Device device,
    int? httpsPort,
    XmlFetcher? tlsFetcherOverride,
  }) async {
    final certPem = await _secureStore.readClientCertPem();
    final keyPem = await _secureStore.readClientKeyPem();
    final uniqueId = await _secureStore.readUniqueId();
    final serverCertHex = await _secureStore.readServerCertHex(device.id);
    if (certPem == null ||
        keyPem == null ||
        uniqueId == null ||
        serverCertHex == null) {
      return;
    }
    HttpClient? tlsClient;
    try {
      final tlsGet = tlsFetcherOverride ??
          ((Uri uri) {
            tlsClient ??= _createTlsClient(
              certPem: certPem,
              keyPem: keyPem,
              serverCertDer: _hexDecode(serverCertHex),
            );
            return _getXml(tlsClient!, uri);
          });
      final uri = Uri(
        scheme: 'https',
        host: device.meshAddress,
        port: httpsPort ?? (device.sunshinePort - 5),
        path: '/cancel',
        queryParameters: {'uniqueid': uniqueId},
      );
      await tlsGet(uri);
    } finally {
      tlsClient?.close(force: true);
    }
  }

  /// Fetches all applications published by Sunshine `/applist` for 1-tap quick launch.
  Future<List<SunshineAppEntry>> fetchAppList({
    required Device device,
    XmlFetcher? plainFetcherOverride,
    XmlFetcher? tlsFetcherOverride,
    Duration retryDelay = const Duration(milliseconds: 350),
  }) async {
    final certPem = await _secureStore.readClientCertPem();
    final keyPem = await _secureStore.readClientKeyPem();
    final uniqueId = await _secureStore.readUniqueId();
    final serverCertHex = await _secureStore.readServerCertHex(device.id);
    if (certPem == null ||
        certPem.isEmpty ||
        keyPem == null ||
        keyPem.isEmpty ||
        uniqueId == null ||
        uniqueId.isEmpty ||
        serverCertHex == null ||
        serverCertHex.isEmpty) {
      return const [];
    }

    final serverCertDer = _hexDecode(serverCertHex);
    HttpClient? plainClient;
    HttpClient? tlsClient;
    try {
      final plainGet = plainFetcherOverride ??
          ((Uri uri) {
            plainClient ??= HttpClient()..findProxy = (_) => 'DIRECT';
            return _getXml(plainClient!, uri);
          });
      final tlsGet = tlsFetcherOverride ??
          ((Uri uri) {
            tlsClient ??= _createTlsClient(
              certPem: certPem,
              keyPem: keyPem,
              serverCertDer: serverCertDer,
            );
            return _getXml(tlsClient!, uri);
          });

      var httpsPort = device.sunshinePort - 5;
      try {
        final plainInfo = await _withTransientRetry(
          () => plainGet(
            Uri.parse('${device.nvhttpBase}/serverinfo')
                .replace(queryParameters: {'uniqueid': uniqueId}),
          ),
          retryDelay: retryDelay,
        );
        httpsPort =
            int.tryParse(_xmlText(plainInfo, 'HttpsPort') ?? '') ?? httpsPort;
      } on Object {
        // Fall back to default derived HTTPS port.
      }

      final uri = Uri(
        scheme: 'https',
        host: device.meshAddress,
        port: httpsPort,
        path: '/applist',
        queryParameters: {'uniqueid': uniqueId},
      );
      final doc = await _withTransientRetry(
        () => tlsGet(uri),
        retryDelay: retryDelay,
      );
      return parseAppListXml(doc);
    } finally {
      plainClient?.close(force: true);
      tlsClient?.close(force: true);
    }
  }

  static List<SunshineAppEntry> parseAppListXml(XmlDocument doc) {
    final apps = <SunshineAppEntry>[];
    for (final app in doc.findAllElements('App')) {
      final title = (_childText(app, 'AppTitle') ?? '').trim();
      final id = int.tryParse(_childText(app, 'ID') ?? '');
      if (id == null || id <= 0 || title.isEmpty) continue;
      apps.add(SunshineAppEntry(id: id, title: title));
    }
    return apps;
  }

  Future<int?> _resolveAppId({
    required XmlFetcher tlsGet,
    required Device device,
    required int httpsPort,
    required String uniqueId,
    String? targetAppName,
  }) async {
    final uri = Uri(
      scheme: 'https',
      host: device.meshAddress,
      port: httpsPort,
      path: '/applist',
      queryParameters: {'uniqueid': uniqueId},
    );
    final doc = await tlsGet(uri);
    final apps = parseAppListXml(doc);
    final wanted = (targetAppName ?? device.appName).toLowerCase();
    for (final app in apps) {
      if (app.title.toLowerCase() == wanted) {
        return app.id;
      }
    }
    return apps.isNotEmpty ? apps.first.id : null;
  }

  static void _appendExtraQuery(Map<String, String> target, String extra) {
    final trimmed = extra.trim();
    if (trimmed.isEmpty) return;
    final clean = trimmed.startsWith('&') || trimmed.startsWith('?')
        ? trimmed.substring(1)
        : trimmed;
    for (final pair in clean.split('&')) {
      if (pair.isEmpty) continue;
      final eq = pair.indexOf('=');
      if (eq <= 0) continue;
      final key = Uri.decodeQueryComponent(pair.substring(0, eq));
      final value = Uri.decodeQueryComponent(pair.substring(eq + 1));
      target.putIfAbsent(key, () => value);
    }
  }

  HttpClient _createTlsClient({
    required String certPem,
    required String keyPem,
    required Uint8List serverCertDer,
  }) {
    final context = SecurityContext(withTrustedRoots: false);
    context.useCertificateChainBytes(utf8.encode(certPem));
    context.usePrivateKeyBytes(utf8.encode(keyPem));
    final client = HttpClient(context: context)..findProxy = (_) => 'DIRECT';
    final expectedDigest = sha256.convert(serverCertDer).bytes;
    client.badCertificateCallback = (cert, _, __) {
      final actual = sha256.convert(cert.der).bytes;
      return _bytesEqual(actual, expectedDigest);
    };
    return client;
  }

  Future<T> _withTransientRetry<T>(
    Future<T> Function() action, {
    required Duration retryDelay,
  }) async {
    try {
      return await action();
    } on SocketException {
      if (retryDelay > Duration.zero) await Future<void>.delayed(retryDelay);
      return action();
    } on TimeoutException {
      if (retryDelay > Duration.zero) await Future<void>.delayed(retryDelay);
      return action();
    } on HttpException {
      if (retryDelay > Duration.zero) await Future<void>.delayed(retryDelay);
      return action();
    }
  }

  Future<void> _bestEffortCancel({
    required XmlFetcher tlsGet,
    required Device device,
    required int httpsPort,
    required String uniqueId,
  }) async {
    try {
      await tlsGet(
        Uri(
          scheme: 'https',
          host: device.meshAddress,
          port: httpsPort,
          path: '/cancel',
          queryParameters: {'uniqueid': uniqueId},
        ),
      );
    } on Object {
      // Ignore cancel errors and let subsequent /launch report any real issue.
    }
  }

  Future<XmlDocument> _getXml(HttpClient client, Uri uri) async {
    final request =
        await client.getUrl(uri).timeout(const Duration(seconds: 10));
    request.followRedirects = false;
    request.persistentConnection = false;
    final response =
        await request.close().timeout(const Duration(seconds: 15));
    final body = await response
        .transform(utf8.decoder)
        .join()
        .timeout(const Duration(seconds: 12));
    if (response.statusCode != 200) {
      throw SunshineSessionException(
        '对方电脑返回 HTTP ${response.statusCode}，请确认 Sunshine 正常运行。',
      );
    }
    try {
      return XmlDocument.parse(body);
    } on XmlParserException {
      throw const SunshineSessionException('对方电脑返回的会话响应格式异常。');
    }
  }

  static String? _xmlText(XmlDocument doc, String tag) {
    final nodes = doc.findAllElements(tag);
    return nodes.isEmpty ? null : nodes.first.innerText.trim();
  }

  static String? _childText(XmlElement parent, String tag) {
    final nodes = parent.findElements(tag);
    return nodes.isEmpty ? null : nodes.first.innerText.trim();
  }

  static String _hexEncode(Uint8List bytes) {
    final out = StringBuffer();
    for (final b in bytes) {
      out.write(b.toRadixString(16).padLeft(2, '0'));
    }
    return out.toString();
  }

  static Uint8List _hexDecode(String hex) {
    final clean = hex.trim();
    if (clean.length.isOdd || clean.isEmpty) {
      throw const FormatException('Invalid hex length');
    }
    final bytes = Uint8List(clean.length ~/ 2);
    for (var i = 0; i < bytes.length; i++) {
      bytes[i] = int.parse(clean.substring(i * 2, i * 2 + 2), radix: 16);
    }
    return bytes;
  }

  static bool _bytesEqual(List<int> a, List<int> b) {
    if (a.length != b.length) return false;
    var diff = 0;
    for (var i = 0; i < a.length; i++) {
      diff |= a[i] ^ b[i];
    }
    return diff == 0;
  }
}
