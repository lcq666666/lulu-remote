// SPDX-License-Identifier: GPL-3.0-only

import 'dart:io';

import 'package:flutter/services.dart';

/// Online/offline peer discovered from the embedded Tailscale / Headscale mesh.
class BuiltInMeshPeer {
  const BuiltInMeshPeer({
    required this.hostname,
    required this.dnsName,
    required this.ip,
    required this.online,
    required this.os,
  });

  factory BuiltInMeshPeer.fromMap(Map<Object?, Object?> map) => BuiltInMeshPeer(
        hostname: (map['hostname'] as String? ?? '').trim(),
        dnsName: (map['dnsName'] as String? ?? '').trim(),
        ip: (map['ip'] as String? ?? '').trim(),
        online: map['online'] == true,
        os: (map['os'] as String? ?? '').trim(),
      );

  final String hostname;
  final String dnsName;
  final String ip;
  final bool online;
  final String os;

  String get displayName {
    if (hostname.isNotEmpty) return hostname;
    final clean = dnsName.replaceFirst(RegExp(r'\.$'), '');
    return clean.isEmpty ? ip : clean.split('.').first;
  }

  bool get isWindows => os.toLowerCase().contains('windows');
}

/// Snapshot of the embedded Android Tailscale / Headscale engine (`libtailscale`).
class BuiltInMeshStatus {
  const BuiltInMeshStatus({
    required this.available,
    required this.backendState,
    required this.vpnActive,
    required this.selfIp,
    required this.selfHostname,
    required this.tailnetName,
    required this.authUrl,
    required this.controlUrl,
    required this.peers,
    this.error,
  });

  const BuiltInMeshStatus.unavailable([this.error])
      : available = false,
        backendState = 'Unavailable',
        vpnActive = false,
        selfIp = '',
        selfHostname = '',
        tailnetName = '',
        authUrl = '',
        controlUrl = '',
        peers = const [];

  factory BuiltInMeshStatus.fromMap(Map<Object?, Object?> map) {
    final rawPeers = map['peers'];
    final peers = <BuiltInMeshPeer>[];
    if (rawPeers is List) {
      for (final item in rawPeers) {
        if (item is Map<Object?, Object?>) {
          final parsed = BuiltInMeshPeer.fromMap(item);
          if (parsed.ip.isNotEmpty) peers.add(parsed);
        }
      }
    }
    return BuiltInMeshStatus(
      available: map['available'] == true,
      backendState: (map['backendState'] as String? ?? 'Stopped').trim(),
      vpnActive: map['vpnActive'] == true,
      selfIp: (map['selfIp'] as String? ?? '').trim(),
      selfHostname: (map['selfHostname'] as String? ?? '').trim(),
      tailnetName: (map['tailnetName'] as String? ?? '').trim(),
      authUrl: (map['authUrl'] as String? ?? '').trim(),
      controlUrl: (map['controlUrl'] as String? ?? '').trim(),
      peers: peers,
      error: (map['error'] as String?)?.trim().isEmpty == true
          ? null
          : map['error'] as String?,
    );
  }

  final bool available;
  final String backendState;
  final bool vpnActive;
  final String selfIp;
  final String selfHostname;
  final String tailnetName;
  final String authUrl;
  final String controlUrl;
  final List<BuiltInMeshPeer> peers;
  final String? error;

  bool get isConnected =>
      available && backendState == 'Running' && selfIp.isNotEmpty;

  bool get needsLogin =>
      available &&
      (backendState == 'NeedsLogin' ||
          backendState == 'NeedsMachineAuth' ||
          authUrl.isNotEmpty);

  bool get isStarting =>
      available &&
      (backendState == 'Starting' ||
          (vpnActive && !isConnected && !needsLogin));

  String get statusLabel {
    if (!available) return '未启用';
    if (isConnected) return '已连接';
    if (needsLogin) return '待登录授权';
    if (isStarting) return '正在连接…';
    if (backendState == 'Stopped' || backendState == 'NoState') return '未连接';
    return backendState;
  }

  /// Peers sorted with online Windows hosts first so users can 1-tap add PCs.
  List<BuiltInMeshPeer> get sortedPeers {
    final copy = [...peers];
    copy.sort((a, b) {
      if (a.online != b.online) return a.online ? -1 : 1;
      if (a.isWindows != b.isWindows) return a.isWindows ? -1 : 1;
      return a.displayName.toLowerCase().compareTo(b.displayName.toLowerCase());
    });
    return copy;
  }
}

/// Dart client for the Android embedded Tailscale/Headscale kernel (`libtailscale`).
///
/// Auth keys are passed directly in memory to the native engine and are never
/// stored in SharedPreferences, device JSON, or logs; the Go backend persists
/// only encrypted node state inside Android Keystore.
class BuiltInMeshService {
  BuiltInMeshService({
    MethodChannel? channel,
    bool? isAndroidOverride,
  })  : _channel = channel ?? const MethodChannel('lulu.remote/mesh'),
        _isAndroidOverride = isAndroidOverride;

  final MethodChannel _channel;
  final bool? _isAndroidOverride;

  bool get isSupported => _isAndroidOverride ?? Platform.isAndroid;

  /// Validates an optional custom Headscale / Tailscale control server URL.
  /// Empty string means default Tailscale control plane.
  static String? validateControlUrl(String raw) {
    final trimmed = raw.trim();
    if (trimmed.isEmpty) return null;
    final uri = Uri.tryParse(trimmed);
    if (uri == null ||
        (uri.scheme != 'https' && uri.scheme != 'http') ||
        uri.host.isEmpty) {
      return '控制服务器地址需以 https:// 或 http:// 开头并包含有效主机名。';
    }
    return null;
  }

  /// Validates an optional Tailscale/Headscale pre-auth key (`tskey-auth-...`).
  static String? validateAuthKey(String raw) {
    final trimmed = raw.trim();
    if (trimmed.isEmpty) return null;
    if (trimmed.length < 12 || RegExp(r'\s').hasMatch(trimmed)) {
      return 'AuthKey 格式无效，不能包含空格且长度至少 12 位。';
    }
    return null;
  }

  Future<BuiltInMeshStatus> status() async {
    if (!isSupported) return const BuiltInMeshStatus.unavailable();
    try {
      final raw = await _channel.invokeMapMethod<Object?, Object?>('status');
      if (raw == null) return const BuiltInMeshStatus.unavailable();
      return BuiltInMeshStatus.fromMap(raw);
    } on MissingPluginException {
      return const BuiltInMeshStatus.unavailable('当前构建未启用内置组网通道。');
    } on PlatformException catch (e) {
      return BuiltInMeshStatus.unavailable(e.message ?? '无法读取内置组网状态。');
    }
  }

  Future<BuiltInMeshStatus> connect({
    String controlUrl = '',
    String authKey = '',
    String hostname = '',
  }) async {
    if (!isSupported) {
      return const BuiltInMeshStatus.unavailable('内置组网仅在 Android 单 APK 中提供。');
    }
    final urlErr = validateControlUrl(controlUrl);
    if (urlErr != null) throw FormatException(urlErr);
    final keyErr = validateAuthKey(authKey);
    if (keyErr != null) throw FormatException(keyErr);
    try {
      final raw = await _channel.invokeMapMethod<Object?, Object?>(
        'connect',
        <String, Object?>{
          'controlUrl': controlUrl.trim(),
          'authKey': authKey.trim(),
          'hostname': hostname.trim(),
        },
      );
      if (raw == null) return const BuiltInMeshStatus.unavailable();
      return BuiltInMeshStatus.fromMap(raw);
    } on PlatformException catch (e) {
      return BuiltInMeshStatus.unavailable(e.message ?? '启动内置组网失败。');
    }
  }

  Future<BuiltInMeshStatus> disconnect() async {
    if (!isSupported) return const BuiltInMeshStatus.unavailable();
    try {
      final raw =
          await _channel.invokeMapMethod<Object?, Object?>('disconnect');
      if (raw == null) return const BuiltInMeshStatus.unavailable();
      return BuiltInMeshStatus.fromMap(raw);
    } on PlatformException catch (e) {
      return BuiltInMeshStatus.unavailable(e.message ?? '断开内置组网失败。');
    }
  }

  Future<BuiltInMeshStatus> logout() async {
    if (!isSupported) return const BuiltInMeshStatus.unavailable();
    try {
      final raw = await _channel.invokeMapMethod<Object?, Object?>('logout');
      if (raw == null) return const BuiltInMeshStatus.unavailable();
      return BuiltInMeshStatus.fromMap(raw);
    } on PlatformException catch (e) {
      return BuiltInMeshStatus.unavailable(e.message ?? '退出内置组网账号失败。');
    }
  }
}
