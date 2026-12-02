import 'dart:io';

import 'package:flutter/services.dart';
import 'package:url_launcher/url_launcher.dart';

import 'moonlight_launcher.dart';

/// Setup checklist: is everything the launcher needs actually installed?
///
/// Windows launcher PC: Moonlight Qt + a mesh client (Tailscale first).
/// Remote PC: Sunshine + the same mesh client — the host-setup script in
/// ../scripts/host-setup/install-sunshine.ps1 does that side; this
/// service only checks the local side and opens the script / download
/// pages. Nothing here installs anything silently.
class HostSetupService {
  HostSetupService({MoonlightLauncher? launcher})
      : _launcher = launcher ?? MoonlightLauncher();

  final MoonlightLauncher _launcher;
  static const _androidChannel = MethodChannel('lulu.remote/launch');

  Future<List<SetupCheck>> runChecks() async {
    final checks = <SetupCheck>[];
    if (Platform.isWindows) {
      final moonlight = await _launcher.findWindowsClient();
      checks.add(SetupCheck(
        title: 'Moonlight Qt 可运行',
        ok: moonlight != null,
        detail: moonlight?.executable ?? '没有找到可运行的 Moonlight，请使用一键安装。',
        fixUrl: Uri.parse(
          'https://github.com/moonlight-stream/moonlight-qt/releases',
        ),
      ));
      checks.add(await _checkCommand(
        title: 'Tailscale 已安装',
        command: _tailscaleCommand(),
        args: ['version'],
        fixUrl: Uri.parse('https://tailscale.com/download/windows'),
      ));
      checks.add(await _checkCommand(
        title: 'ZeroTier 已安装（备选组网）',
        command: 'zerotier-cli',
        args: ['info'],
        optional: true,
        fixUrl: Uri.parse('https://www.zerotier.com/download/'),
      ));
    } else if (Platform.isAndroid) {
      return runAndroidChecks();
    } else {
      checks.add(const SetupCheck(
        title: 'Moonlight Android 已安装',
        ok: null, // Cannot be probed from Flutter; the launch attempt is the check.
        detail: '点连接时拉起，失败会提示安装。',
        fixUrl: null,
      ));
    }
    return checks;
  }

  Future<List<SetupCheck>> runAndroidChecks() async {
    Map<String, Object?>? apps;
    try {
      apps = await _androidChannel
          .invokeMapMethod<String, Object?>('androidConnectionApps');
    } on PlatformException {
      // An unavailable query is not evidence a component is missing.
    } on MissingPluginException {
      // A development runner may not have the Android handler.
    }

    final builtinStream = apps?['builtinStream'] is bool
        ? apps!['builtinStream'] as bool
        : null;
    final builtinMesh =
        apps?['builtinMesh'] is bool ? apps!['builtinMesh'] as bool : null;
    final meshConnected =
        apps?['builtinMeshConnected'] == true;
    final meshIp = (apps?['builtinMeshIp'] as String? ?? '').trim();
    final builtinEasyTier = apps?['builtinEasyTier'] is bool
        ? apps!['builtinEasyTier'] as bool
        : null;
    final easyTierConnected = apps?['builtinEasyTierConnected'] == true;
    final easyTierIp = (apps?['builtinEasyTierIp'] as String? ?? '').trim();
    final externalTailscale =
        apps?['tailscale'] is bool ? apps!['tailscale'] as bool : null;
    final externalZeroTier =
        apps?['zerotier'] is bool ? apps!['zerotier'] as bool : null;
    final externalNatPierce =
        apps?['natpierce'] is bool ? apps!['natpierce'] as bool : null;

    final externalInstalled = <String>[
      if (externalTailscale == true) 'Tailscale',
      if (externalZeroTier == true) 'ZeroTier',
      if (externalNatPierce == true) '皎月连',
    ];
    final anyExternalKnown = externalTailscale != null ||
        externalZeroTier != null ||
        externalNatPierce != null;

    return [
      SetupCheck(
        title: '内置串流引擎（Moonlight 核心）',
        ok: builtinStream,
        detail: switch (builtinStream) {
          true => '已内置 moonlight-common-c 硬件解码与低延迟音频内核，无需额外安装外部 Moonlight。',
          false => '内置原生引擎加载失败，请重新安装官方单 APK。',
          null => '暂时无法检测内置串流引擎状态。',
        },
        fixUrl: null,
      ),
      SetupCheck(
        title: '内置极速直连（EasyTier 国内 P2P / 中继）',
        ok: builtinEasyTier,
        optional: true,
        detail: switch (builtinEasyTier) {
          true when easyTierConnected && easyTierIp.isNotEmpty =>
            'EasyTier 极速组网已上线（本机虚拟 IP $easyTierIp），可直接低延迟跨网连接。',
          true =>
            '已内置 EasyTier v2.6.4 引擎，支持 IPv6 与对称 NAT 打洞。请在上方填写与电脑一致的房间名称和密码开启。',
          false => '当前构建未包含 EasyTier 内核。',
          null => '暂时无法检测 EasyTier 内核状态。',
        },
        fixUrl: null,
      ),
      SetupCheck(
        title: '内置私有组网（Tailscale / Headscale）',
        ok: builtinMesh,
        optional: true,
        detail: switch (builtinMesh) {
          true when meshConnected && meshIp.isNotEmpty =>
            '内置组网已连接（本机地址 $meshIp），可直接跨网连接远程电脑。',
          true =>
            '已内置 Tailscale/Headscale 组网内核，无需应用商店。跨网连接请在下方「内置跨网组网」登录或填 AuthKey；同 Wi-Fi 局域网可直接连接。',
          false => '当前构建未包含内置组网内核；同局域网可直连，跨网可使用下方外置组网应用。',
          null => '暂时无法检测内置组网内核，同局域网仍可直接连接。',
        },
        fixUrl: null,
      ),
      SetupCheck(
        title: '外置组网应用（可选：Tailscale / ZeroTier / 皎月连）',
        ok: !anyExternalKnown ? null : externalInstalled.isNotEmpty,
        optional: true,
        detail: !anyExternalKnown
            ? '仅在不使用内置组网、且需要通过第三方 App 跨网时才需安装。'
            : externalInstalled.isNotEmpty
                ? '已检测到 ${externalInstalled.join('、')}；也可直接使用上方的 LULU 内置组网。'
                : '未安装第三方组网 App（不影响使用：局域网直连或使用上方 LULU 内置组网均可跨网）。',
        fixUrl: Uri.parse('https://pkgs.tailscale.com/stable/'),
      ),
    ];
  }

  static String _tailscaleCommand() {
    final programFiles = Platform.environment['ProgramFiles'];
    if (programFiles != null) {
      final installed = File('$programFiles\\Tailscale\\tailscale.exe');
      if (installed.existsSync()) return installed.path;
    }
    return 'tailscale';
  }

  Future<SetupCheck> _checkCommand({
    required String title,
    required String command,
    required List<String> args,
    Uri? fixUrl,
    bool optional = false,
  }) async {
    try {
      final result = await Process.run(command, args);
      return SetupCheck(
        title: title,
        ok: result.exitCode == 0,
        detail: result.exitCode == 0
            ? (result.stdout as String).trim().split('\n').first
            : '命令返回 ${result.exitCode}',
        fixUrl: fixUrl,
        optional: optional,
      );
    } on ProcessException {
      return SetupCheck(
        title: title,
        ok: false,
        detail: '没有找到 $command',
        fixUrl: fixUrl,
        optional: optional,
      );
    }
  }

  Future<void> openFix(SetupCheck check) async {
    final url = check.fixUrl;
    if (url == null) return;
    final opened = await launchUrl(url, mode: LaunchMode.externalApplication);
    if (!opened && Platform.isAndroid) {
      throw StateError('无法打开 ${check.title} 的下载页面。');
    }
  }
}

class SetupCheck {
  const SetupCheck({
    required this.title,
    required this.ok,
    required this.detail,
    required this.fixUrl,
    this.optional = false,
  });

  final String title;
  final bool? ok; // null = cannot be probed on this platform
  final String detail;
  final Uri? fixUrl;
  final bool optional;
}
