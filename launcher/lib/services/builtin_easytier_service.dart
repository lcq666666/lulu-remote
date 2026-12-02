// SPDX-License-Identifier: GPL-3.0-only

import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:flutter/services.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'secure_store.dart';

/// Peer discovered inside the built-in EasyTier virtual mesh.
class BuiltInEasyTierPeer {
  const BuiltInEasyTierPeer({
    required this.hostname,
    required this.ip,
    required this.direct,
    required this.cost,
    required this.latencyMs,
    this.tunnelProto = '',
  });

  factory BuiltInEasyTierPeer.fromMap(Map<Object?, Object?> map) =>
      BuiltInEasyTierPeer(
        hostname: (map['hostname'] as String? ?? '').trim(),
        ip: (map['ip'] as String? ?? '').trim(),
        direct: map['direct'] == true,
        cost: (map['cost'] as num?)?.toInt() ?? 2,
        latencyMs: (map['latencyMs'] as num?)?.toInt() ?? -1,
        tunnelProto: (map['tunnelProto'] as String? ?? '').trim(),
      );

  final String hostname;
  final String ip;
  final bool direct;
  final int cost;
  final int latencyMs;
  final String tunnelProto;

  String get displayName => hostname.isEmpty ? ip : hostname;

  String get routeBadge {
    final mode = direct ? 'P2P 直连' : '国内中继';
    if (latencyMs > 0) return '$mode · ${latencyMs}ms';
    return mode;
  }
}

/// Snapshot of the embedded EasyTier v2.6.4 engine (Android JNI or Windows binary).
class BuiltInEasyTierStatus {
  const BuiltInEasyTierStatus({
    required this.available,
    required this.running,
    required this.vpnActive,
    required this.selfIp,
    required this.selfHostname,
    required this.networkName,
    required this.peers,
    this.relayInfo = '',
    this.error,
  });

  const BuiltInEasyTierStatus.unavailable([this.error])
      : available = false,
        running = false,
        vpnActive = false,
        selfIp = '',
        selfHostname = '',
        networkName = '',
        relayInfo = '',
        peers = const [];

  factory BuiltInEasyTierStatus.fromMap(Map<Object?, Object?> map) {
    final rawPeers = map['peers'];
    final peers = <BuiltInEasyTierPeer>[];
    if (rawPeers is List) {
      for (final item in rawPeers) {
        if (item is Map<Object?, Object?>) {
          final parsed = BuiltInEasyTierPeer.fromMap(item);
          if (parsed.ip.isNotEmpty) peers.add(parsed);
        }
      }
    }
    final rawErr = (map['error'] as String?)?.trim();
    return BuiltInEasyTierStatus(
      available: map['available'] == true,
      running: map['running'] == true,
      vpnActive: map['vpnActive'] == true,
      selfIp: (map['selfIp'] as String? ?? '').trim(),
      selfHostname: (map['selfHostname'] as String? ?? '').trim(),
      networkName: (map['networkName'] as String? ?? '').trim(),
      relayInfo: (map['relayInfo'] as String? ?? '').trim(),
      peers: peers,
      error: rawErr == null || rawErr.isEmpty ? null : rawErr,
    );
  }

  final bool available;
  final bool running;
  final bool vpnActive;
  final String selfIp;
  final String selfHostname;
  final String networkName;
  final String relayInfo;
  final List<BuiltInEasyTierPeer> peers;
  final String? error;

  bool get isConnected => available && running && selfIp.isNotEmpty;

  String get statusLabel {
    if (!available) return '未安装内核';
    if (isConnected) return '已连接';
    if (running) return '正在组网…';
    return '未连接';
  }

  List<BuiltInEasyTierPeer> get sortedPeers {
    final copy = [...peers];
    copy.sort((a, b) {
      if (a.direct != b.direct) return a.direct ? -1 : 1;
      final la = a.latencyMs < 0 ? 999999 : a.latencyMs;
      final lb = b.latencyMs < 0 ? 999999 : b.latencyMs;
      if (la != lb) return la.compareTo(lb);
      return a.displayName.toLowerCase().compareTo(b.displayName.toLowerCase());
    });
    return copy;
  }
}

/// Saved non-secret EasyTier room settings (room name + optional custom relay URIs).
/// The room password itself is ALWAYS stored exclusively in [SecureStore].
class EasyTierSavedConfig {
  const EasyTierSavedConfig({
    this.networkName = '',
    this.customPeersRaw = '',
  });

  final String networkName;
  final String customPeersRaw;
}

/// Cross-platform client for embedded EasyTier v2.6.4.
///
/// - Android: talks over `MethodChannel('lulu.remote/easytier')` to the isolated
///   `:easytier` process running `libeasytier_android_jni.so` + split-tunnel VPN.
/// - Windows: manages bundled `vendor/easytier/easytier-core.exe` & queries live
///   status/peers via `easytier-cli.exe --output json`.
class BuiltInEasyTierService {
  BuiltInEasyTierService({
    MethodChannel? channel,
    SecureStore? secureStore,
    bool? isAndroidOverride,
    bool? isWindowsOverride,
  })  : _channel = channel ?? const MethodChannel('lulu.remote/easytier'),
        _secureStore = secureStore ?? SecureStore(),
        _isAndroidOverride = isAndroidOverride,
        _isWindowsOverride = isWindowsOverride;

  static const _prefRoomName = 'easytier_room_name';
  static const _prefCustomPeers = 'easytier_custom_peers';

  static const defaultPublicPeers = <String>[
    'wss://ouret.ccwu.cc',
    'tcp://public.easytier.top:11010',
    'udp://public.easytier.top:11010',
  ];

  /// Computes a deterministic, collision-resistant virtual IPv4 in `10.126.0.0/16`
  /// (64,000+ slots) so EasyTier activates its TUN immediately (<1s) even when
  /// this machine is the first device in the room.
  static String deterministicIpv4Cidr(String seed) {
    final input = seed.trim().isEmpty ? 'lulu-pc' : seed.trim();
    final bytes = utf8.encode(input);
    var hash = 0x811c9dc5;
    for (final b in bytes) {
      hash ^= (b & 0xff);
      hash = (hash * 0x01000193) & 0xffffffff;
    }
    final octet3 = ((hash >> 8) % 254) + 1; // 1..254
    final octet4 = (hash % 252) + 2; // 2..253
    return '10.126.$octet3.$octet4/16';
  }

  final MethodChannel _channel;
  final SecureStore _secureStore;
  final bool? _isAndroidOverride;
  final bool? _isWindowsOverride;

  static Process? _windowsCoreProcess;
  static String _windowsActiveRoom = '';

  bool get _isAndroid => _isAndroidOverride ?? Platform.isAndroid;
  bool get _isWindows => _isWindowsOverride ?? Platform.isWindows;
  bool get isSupported => _isAndroid || _isWindows;

  static String? validateNetworkName(String raw) {
    final trimmed = raw.trim();
    if (trimmed.length < 2) {
      return '房间名称至少需要 2 个字符（例如 qiangge-home）。';
    }
    if (trimmed.length > 64) {
      return '房间名称不能超过 64 个字符。';
    }
    if (RegExp(r'\s').hasMatch(trimmed)) {
      return '房间名称不能包含空格或换行。';
    }
    return null;
  }

  static List<String> normalizePeers(String raw) {
    final seen = <String>{};
    final result = <String>[];
    for (final piece in raw.split(RegExp(r'[,;\n]+'))) {
      final trimmed = piece.trim();
      if (trimmed.isEmpty) continue;
      final withScheme =
          trimmed.contains('://') ? trimmed : 'tcp://$trimmed';
      if (seen.add(withScheme)) {
        result.add(withScheme);
      }
    }
    return result;
  }

  static String? validateCustomPeers(String raw) {
    final trimmed = raw.trim();
    if (trimmed.isEmpty) return null;
    for (final uriStr in normalizePeers(trimmed)) {
      final uri = Uri.tryParse(uriStr);
      const allowedSchemes = {'tcp', 'udp', 'ws', 'wss', 'wg', 'quic'};
      final portRequired = uri != null && uri.scheme != 'ws' && uri.scheme != 'wss';
      if (uri == null ||
          !allowedSchemes.contains(uri.scheme) ||
          uri.host.isEmpty ||
          (portRequired && uri.port <= 0)) {
        return '中继节点格式无效：$uriStr（示例：wss://ouret.ccwu.cc 或 tcp://你的IP:11010）';
      }
    }
    return null;
  }

  static String sanitizeHostname(String raw) {
    final cleaned = raw
        .trim()
        .replaceAll(RegExp(r'[^a-zA-Z0-9._-]'), '-')
        .replaceAll(RegExp(r'^-+|-+$'), '');
    if (cleaned.isEmpty) return 'lulu-pc';
    return cleaned.length > 40 ? cleaned.substring(0, 40) : cleaned;
  }

  static String _tomlString(String value) {
    final escaped = value
        .replaceAll(r'\', r'\\')
        .replaceAll('"', r'\"')
        .replaceAll('\n', r'\n')
        .replaceAll('\r', r'\r')
        .replaceAll('\t', r'\t');
    return '"$escaped"';
  }

  /// Generates an EasyTier v2.6.4 TOML config (used on Windows `easytier-core.exe`).
  static String buildToml({
    required String networkName,
    required String networkSecret,
    required String hostname,
    List<String> customPeers = const [],
    String instanceName = 'lulu_easytier',
    String ipv4Cidr = '',
    int mtu = 1360,
  }) {
    final cleanName = networkName.trim();
    final err = validateNetworkName(cleanName);
    if (err != null) throw FormatException(err);
    final cleanHost = sanitizeHostname(hostname);
    final peers = customPeers.isEmpty ? defaultPublicPeers : customPeers;
    final clampedMtu = mtu.clamp(1200, 1500);
    final resolvedIpv4 = ipv4Cidr.trim().isEmpty
        ? deterministicIpv4Cidr('windows:$cleanHost:$cleanName')
        : ipv4Cidr.trim();

    final sb = StringBuffer()
      ..writeln('instance_name = ${_tomlString(instanceName)}')
      ..writeln('hostname = ${_tomlString(cleanHost)}')
      ..writeln('ipv4 = ${_tomlString(resolvedIpv4)}')
      ..writeln('dhcp = false')
      ..writeln('listeners = [')
      ..writeln('  "udp://0.0.0.0:11010",')
      ..writeln('  "tcp://0.0.0.0:11010",')
      ..writeln(']')
      ..writeln()
      ..writeln('[network_identity]')
      ..writeln('network_name = ${_tomlString(cleanName)}')
      ..writeln('network_secret = ${_tomlString(networkSecret.trim())}')
      ..writeln();

    for (final peer in peers) {
      sb
        ..writeln('[[peer]]')
        ..writeln('uri = ${_tomlString(peer)}')
        ..writeln();
    }

    sb
      ..writeln('[flags]')
      ..writeln('latency_first = true')
      ..writeln('bind_device = false')
      ..writeln('disable_ipv6 = false')
      ..writeln('disable_p2p = false')
      ..writeln('disable_udp_hole_punching = false')
      ..writeln('disable_sym_hole_punching = false')
      ..writeln('enable_kcp_proxy = false')
      ..writeln('enable_quic_proxy = false')
      ..writeln('multi_thread = true')
      ..writeln('mtu = $clampedMtu');
    return sb.toString();
  }

  /// Parses `easytier-cli.exe --output json node` and `peer` outputs on Windows.
  static BuiltInEasyTierStatus parseWindowsCliOutputs({
    required String nodeJson,
    required String peerJson,
    String networkName = '',
  }) {
    var selfIp = '';
    var selfHostname = '';
    var resolvedNetwork = networkName;

    try {
      final decoded = jsonDecode(nodeJson);
      if (decoded is Map) {
        selfHostname = (decoded['hostname'] as String? ?? '').trim();
        final rawIp = (decoded['ipv4_addr'] as String? ??
                decoded['virtual_ipv4'] as String? ??
                '')
            .trim();
        selfIp = _stripCidr(rawIp);
        if (resolvedNetwork.isEmpty) {
          resolvedNetwork =
              (decoded['network_name'] as String? ?? '').trim();
        }
        if (resolvedNetwork.isEmpty && decoded['config'] is String) {
          final match = RegExp(r'network_name\s*=\s*"([^"]+)"')
              .firstMatch(decoded['config'] as String);
          if (match != null) {
            resolvedNetwork = match.group(1)?.trim() ?? '';
          }
        }
      }
    } catch (_) {}

    final peers = <BuiltInEasyTierPeer>[];
    var relayInfo = '';
    try {
      final decoded = jsonDecode(peerJson);
      final list = decoded is List
          ? decoded
          : (decoded is Map && decoded['peers'] is List
              ? decoded['peers'] as List
              : const <dynamic>[]);
      for (final item in list) {
        if (item is! Map) continue;
        final rawIp = (item['ipv4'] as String? ??
                item['ipv4_addr'] as String? ??
                '')
            .trim();
        final ip = _stripCidr(rawIp);
        final hostname = (item['hostname'] as String? ?? '').trim();
        final latMs = _parseLatencyMs(item['lat_ms'] ?? item['latency_ms'] ?? item['path_latency']);
        if (ip.isEmpty) {
          if (relayInfo.isEmpty && hostname.isNotEmpty && hostname != selfHostname) {
            relayInfo = latMs > 0 ? '$hostname · ${latMs}ms' : hostname;
          }
          continue;
        }
        if (ip == selfIp) continue;
        final costStr = (item['cost'] ?? '').toString().trim().toLowerCase();
        final costNum = int.tryParse(costStr);
        final direct = costStr == 'p2p' || costStr == 'local' || costNum == 1;
        final cost = costNum ?? (direct ? 1 : 2);
        final proto = (item['tunnel_proto'] as String? ?? '').trim();
        peers.add(
          BuiltInEasyTierPeer(
            hostname: hostname.isEmpty ? ip : hostname,
            ip: ip,
            direct: direct,
            cost: cost,
            latencyMs: latMs,
            tunnelProto: proto,
          ),
        );
      }
    } catch (_) {}

    return BuiltInEasyTierStatus(
      available: true,
      running: selfIp.isNotEmpty || peers.isNotEmpty,
      vpnActive: selfIp.isNotEmpty,
      selfIp: selfIp,
      selfHostname: selfHostname,
      networkName: resolvedNetwork,
      relayInfo: relayInfo,
      peers: peers,
    );
  }

  static String _stripCidr(String raw) {
    final trimmed = raw.trim();
    if (trimmed.isEmpty) return '';
    final slash = trimmed.indexOf('/');
    return slash > 0 ? trimmed.substring(0, slash).trim() : trimmed;
  }

  static int _parseLatencyMs(Object? raw) {
    if (raw == null) return -1;
    if (raw is num) return raw > 0 ? raw.round().clamp(1, 99999) : -1;
    final cleaned = raw.toString().trim().replaceAll(RegExp(r'[^0-9.]'), '');
    if (cleaned.isEmpty) return -1;
    final parsed = double.tryParse(cleaned);
    if (parsed == null || parsed <= 0) return -1;
    return parsed.round().clamp(1, 99999);
  }

  Future<EasyTierSavedConfig> loadSavedConfig() async {
    final prefs = await SharedPreferences.getInstance();
    return EasyTierSavedConfig(
      networkName: (prefs.getString(_prefRoomName) ?? '').trim(),
      customPeersRaw: (prefs.getString(_prefCustomPeers) ?? '').trim(),
    );
  }

  Future<String> loadSavedSecret() async {
    try {
      return (await _secureStore.readEasyTierSecret() ?? '').trim();
    } catch (_) {
      return '';
    }
  }

  Future<void> saveConfig({
    required String networkName,
    required String networkSecret,
    String customPeersRaw = '',
  }) async {
    final prefs = await SharedPreferences.getInstance();
    await prefs.setString(_prefRoomName, networkName.trim());
    await prefs.setString(_prefCustomPeers, customPeersRaw.trim());
    if (networkSecret.trim().isEmpty) {
      await _secureStore.deleteEasyTierSecret();
    } else {
      await _secureStore.writeEasyTierSecret(networkSecret.trim());
    }
  }

  Future<BuiltInEasyTierStatus> status() async {
    if (_isAndroid) {
      try {
        final raw = await _channel.invokeMapMethod<Object?, Object?>('status');
        if (raw == null) return const BuiltInEasyTierStatus.unavailable();
        return BuiltInEasyTierStatus.fromMap(raw);
      } on MissingPluginException {
        return const BuiltInEasyTierStatus.unavailable('当前构建未启用 EasyTier 通道。');
      } on PlatformException catch (e) {
        return BuiltInEasyTierStatus.unavailable(
          e.message ?? '无法读取 EasyTier 组网状态。',
        );
      }
    }
    if (_isWindows) {
      return _windowsStatus();
    }
    return const BuiltInEasyTierStatus.unavailable();
  }

  Future<BuiltInEasyTierStatus> connect({
    required String networkName,
    required String networkSecret,
    String hostname = '',
    String customPeersRaw = '',
  }) async {
    final nameErr = validateNetworkName(networkName);
    if (nameErr != null) throw FormatException(nameErr);
    final peersErr = validateCustomPeers(customPeersRaw);
    if (peersErr != null) throw FormatException(peersErr);

    await saveConfig(
      networkName: networkName,
      networkSecret: networkSecret,
      customPeersRaw: customPeersRaw,
    );

    final peers = normalizePeers(customPeersRaw);

    if (_isAndroid) {
      try {
        final raw = await _channel.invokeMapMethod<Object?, Object?>(
          'connect',
          <String, Object?>{
            'networkName': networkName.trim(),
            'networkSecret': networkSecret.trim(),
            'hostname': hostname.trim(),
            'customPeers': peers,
          },
        );
        if (raw == null) return const BuiltInEasyTierStatus.unavailable();
        return BuiltInEasyTierStatus.fromMap(raw);
      } on PlatformException catch (e) {
        return BuiltInEasyTierStatus.unavailable(
          e.message ?? '启动 EasyTier 组网失败。',
        );
      }
    }

    if (_isWindows) {
      return _windowsConnect(
        networkName: networkName.trim(),
        networkSecret: networkSecret.trim(),
        hostname: hostname.trim().isEmpty
            ? Platform.localHostname
            : hostname.trim(),
        customPeers: peers,
      );
    }

    return const BuiltInEasyTierStatus.unavailable();
  }

  Future<BuiltInEasyTierStatus> disconnect() async {
    if (_isAndroid) {
      try {
        final raw =
            await _channel.invokeMapMethod<Object?, Object?>('disconnect');
        if (raw == null) return const BuiltInEasyTierStatus.unavailable();
        return BuiltInEasyTierStatus.fromMap(raw);
      } on PlatformException catch (e) {
        return BuiltInEasyTierStatus.unavailable(
          e.message ?? '断开 EasyTier 组网失败。',
        );
      }
    }
    if (_isWindows) {
      return _windowsDisconnect();
    }
    return const BuiltInEasyTierStatus.unavailable();
  }

  // --- Windows bundled EasyTier management ---

  static ({String core, String cli})? locateWindowsBinaries() {
    final exeDir = File(Platform.resolvedExecutable).parent.path;
    final localAppData = Platform.environment['LOCALAPPDATA'] ?? '';
    final candidates = <String>[
      '$exeDir\\vendor\\easytier',
      '$exeDir\\..\\vendor\\easytier',
      if (localAppData.isNotEmpty) '$localAppData\\LULU Remote\\easytier',
    ];
    for (final dir in candidates) {
      final core = File('$dir\\easytier-core.exe');
      final cli = File('$dir\\easytier-cli.exe');
      final packet = File('$dir\\Packet.dll');
      final wintun = File('$dir\\wintun.dll');
      if (core.existsSync() &&
          cli.existsSync() &&
          packet.existsSync() &&
          wintun.existsSync()) {
        return (core: core.path, cli: cli.path);
      }
    }
    return null;
  }

  static Future<bool> _isWindowsElevated() async {
    try {
      final res = await Process.run('net', ['session'])
          .timeout(const Duration(seconds: 2));
      return res.exitCode == 0;
    } catch (_) {
      return false;
    }
  }

  static String _psQuote(String value) => "'${value.replaceAll("'", "''")}'";

  /// Builds the Windows PowerShell UAC elevation command for `easytier-core.exe`.
  ///
  /// Windows PowerShell's `Start-Process -ArgumentList` joins array items with
  /// spaces WITHOUT quoting elements that contain spaces (such as `LULU Remote`),
  /// so `-c "<configPath>"` must carry explicit literal double quotes.
  static String buildWindowsElevatedLaunchCommand({
    required String corePath,
    required String configPath,
    required String workingDirectory,
  }) {
    final safeConfig = configPath.replaceAll('"', '');
    return 'Start-Process -FilePath ${_psQuote(corePath)} '
        '-ArgumentList ${_psQuote('-c "$safeConfig"')} '
        '-WorkingDirectory ${_psQuote(workingDirectory)} '
        '-Verb RunAs -WindowStyle Hidden';
  }

  Future<BuiltInEasyTierStatus> _windowsStatus() async {
    final bins = locateWindowsBinaries();
    if (bins == null) {
      return const BuiltInEasyTierStatus.unavailable(
        '未找到 Windows EasyTier 组件（请安装新版 LULU 或运行 scripts/start-windows-easytier.ps1）。',
      );
    }
    try {
      final nodeRes = await Process.run(
        bins.cli,
        ['--output', 'json', 'node'],
      ).timeout(const Duration(seconds: 3));
      if (nodeRes.exitCode != 0) {
        return BuiltInEasyTierStatus(
          available: true,
          running: false,
          vpnActive: false,
          selfIp: '',
          selfHostname: Platform.localHostname,
          networkName: _windowsActiveRoom,
          peers: const [],
        );
      }
      final peerRes = await Process.run(
        bins.cli,
        ['--output', 'json', 'peer'],
      ).timeout(const Duration(seconds: 3));
      return parseWindowsCliOutputs(
        nodeJson: nodeRes.stdout.toString(),
        peerJson: peerRes.exitCode == 0 ? peerRes.stdout.toString() : '[]',
        networkName: _windowsActiveRoom,
      );
    } catch (_) {
      return BuiltInEasyTierStatus(
        available: true,
        running: false,
        vpnActive: false,
        selfIp: '',
        selfHostname: Platform.localHostname,
        networkName: _windowsActiveRoom,
        peers: const [],
      );
    }
  }

  Future<BuiltInEasyTierStatus> _windowsConnect({
    required String networkName,
    required String networkSecret,
    required String hostname,
    required List<String> customPeers,
  }) async {
    final bins = locateWindowsBinaries();
    if (bins == null) {
      return const BuiltInEasyTierStatus.unavailable(
        '未找到 easytier-core.exe，请安装最新版强哥远程，或运行 scripts\\start-windows-easytier.ps1。',
      );
    }

    await _windowsDisconnect();

    final localAppData =
        Platform.environment['LOCALAPPDATA'] ?? Directory.systemTemp.path;
    final stateDir = Directory('$localAppData\\LULU Remote\\easytier');
    if (!stateDir.existsSync()) {
      stateDir.createSync(recursive: true);
    }
    final configFile = File('${stateDir.path}\\lulu_easytier.toml');
    final toml = buildToml(
      networkName: networkName,
      networkSecret: networkSecret,
      hostname: hostname,
      customPeers: customPeers,
    );
    await configFile.writeAsString(toml);
    _windowsActiveRoom = networkName;

    try {
      final elevated = await _isWindowsElevated();
      if (!elevated) {
        // Auto-request a single Windows UAC prompt for easytier-core.exe so the
        // user does not need to restart LULU Remote as Administrator.
        final workDir = File(bins.core).parent.path;
        final psCmd = buildWindowsElevatedLaunchCommand(
          corePath: bins.core,
          configPath: configFile.path,
          workingDirectory: workDir,
        );
        final uacRes = await Process.run(
          'powershell',
          ['-NoProfile', '-WindowStyle', 'Hidden', '-Command', psCmd],
        ).timeout(const Duration(seconds: 25));
        if (uacRes.exitCode != 0) {
          return BuiltInEasyTierStatus(
            available: true,
            running: false,
            vpnActive: false,
            selfIp: '',
            selfHostname: hostname,
            networkName: networkName,
            peers: const [],
            error: '已取消管理员授权，创建虚拟网卡需要点一次「是」允许 EasyTier 运行。',
          );
        }
        for (var i = 0; i < 24; i++) {
          await Future<void>.delayed(const Duration(milliseconds: 500));
          final snap = await _windowsStatus();
          if (snap.isConnected) return snap;
        }
        final latest = await _windowsStatus();
        if (latest.isConnected) return latest;
        return BuiltInEasyTierStatus(
          available: true,
          running: false,
          vpnActive: false,
          selfIp: '',
          selfHostname: hostname,
          networkName: networkName,
          peers: const [],
          error: '已请求启动 EasyTier，但 12 秒内未获取到虚拟 IP，请检查网络或点击「刷新节点」。',
        );
      }

      final proc = await Process.start(
        bins.core,
        ['-c', configFile.path],
        workingDirectory: File(bins.core).parent.path,
        runInShell: false,
      );
      _windowsCoreProcess = proc;

      final stderrBuf = StringBuffer();
      proc.stderr.transform(utf8.decoder).listen((chunk) {
        if (stderrBuf.length < 1200) stderrBuf.write(chunk);
      });
      proc.stdout.drain<void>();

      var exitedEarly = false;
      var earlyExitCode = 0;
      unawaited(proc.exitCode.then((code) {
        exitedEarly = true;
        earlyExitCode = code;
        if (identical(_windowsCoreProcess, proc)) {
          _windowsCoreProcess = null;
        }
      }));

      for (var i = 0; i < 20; i++) {
        await Future<void>.delayed(const Duration(milliseconds: 500));
        if (exitedEarly) {
          final errText = stderrBuf.toString().trim();
          final adminHint = errText.toLowerCase().contains('access') ||
                  errText.toLowerCase().contains('privilege') ||
                  errText.toLowerCase().contains('wintun')
              ? '创建虚拟网卡需要管理员权限，请右键「以管理员身份运行」强哥远程，或运行 scripts\\start-windows-easytier.ps1。'
              : 'EasyTier 进程提前退出（代码 $earlyExitCode）${errText.isEmpty ? '' : '：$errText'}';
          return BuiltInEasyTierStatus(
            available: true,
            running: false,
            vpnActive: false,
            selfIp: '',
            selfHostname: hostname,
            networkName: networkName,
            peers: const [],
            error: adminHint,
          );
        }
        final snap = await _windowsStatus();
        if (snap.isConnected) return snap;
      }

      final latest = await _windowsStatus();
      if (latest.isConnected) return latest;
      return BuiltInEasyTierStatus(
        available: true,
        running: false,
        vpnActive: false,
        selfIp: '',
        selfHostname: hostname,
        networkName: networkName,
        peers: const [],
        error: '已启动 EasyTier，但暂未获取到虚拟 IP；如提示权限不足请以管理员身份运行强哥远程。',
      );
    } catch (e) {
      return BuiltInEasyTierStatus(
        available: true,
        running: false,
        vpnActive: false,
        selfIp: '',
        selfHostname: hostname,
        networkName: networkName,
        peers: const [],
        error: '启动 Windows EasyTier 失败：$e',
      );
    }
  }

  Future<BuiltInEasyTierStatus> _windowsDisconnect() async {
    final proc = _windowsCoreProcess;
    _windowsCoreProcess = null;
    if (proc != null) {
      try {
        proc.kill();
      } catch (_) {}
    } else {
      // Stop an elevated easytier-core.exe if running.
      try {
        final running = await _windowsStatus();
        if (running.isConnected || running.running) {
          final killRes = await Process.run(
            'taskkill',
            ['/IM', 'easytier-core.exe', '/F'],
          ).timeout(const Duration(seconds: 3));
          if (killRes.exitCode != 0) {
            await Process.run(
              'powershell',
              [
                '-NoProfile',
                '-WindowStyle',
                'Hidden',
                '-Command',
                "Start-Process -FilePath 'taskkill.exe' -ArgumentList '/IM','easytier-core.exe','/F' -Verb RunAs -WindowStyle Hidden -Wait",
              ],
            ).timeout(const Duration(seconds: 15));
          }
        }
      } catch (_) {}
    }
    _windowsActiveRoom = '';
    try {
      final localAppData = Platform.environment['LOCALAPPDATA'];
      if (localAppData != null) {
        final cfg = File('$localAppData\\LULU Remote\\easytier\\lulu_easytier.toml');
        if (cfg.existsSync()) cfg.deleteSync();
      }
    } catch (_) {}
    return BuiltInEasyTierStatus(
      available: locateWindowsBinaries() != null,
      running: false,
      vpnActive: false,
      selfIp: '',
      selfHostname: Platform.localHostname,
      networkName: '',
      peers: const [],
    );
  }
}
