import 'dart:async';
import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../app.dart';
import '../services/builtin_easytier_service.dart';
import '../services/builtin_mesh_service.dart';
import '../services/component_installer.dart';
import '../services/host_setup_service.dart';
import '../services/proxy_bypass_helper.dart';
import '../widgets/builtin_easytier_card.dart';
import '../widgets/builtin_mesh_card.dart';
import '../widgets/lulu_ui.dart';

/// Setup checklist: what is installed, what is missing, and the fix.
///
/// First run: one big "一键安装缺失组件" button at the top. It only
/// appears when a required component is missing; tapping it installs
/// everything missing and then re-runs the checks.
///
/// Windows: the bundled installers under {app}\vendor\ are re-run
/// (Moonlight silently, Tailscale via its download script). Each one
/// asks for admin (UAC) once.
///
/// Android: an app CANNOT silently install another app. The button
/// only opens the Play Store pages for Moonlight and Tailscale, and
/// the text under it says exactly that — never promise a silent
/// install on Android.
///
/// The remote-PC side is the script in ../scripts/host-setup/install-sunshine.ps1
/// (or the LULU-Host-Setup installer, which does the same steps) —
/// the checklist shows the exact command to run it on the remote PC.
class SetupChecklistScreen extends StatefulWidget {
  const SetupChecklistScreen({
    super.key,
    this.embedded = false,
    this.showTitle = true,
    this.preferences,
    this.onAddMeshPeer,
    this.onAddEasyTierPeer,
  });

  final bool embedded;
  final bool showTitle;
  final Widget? preferences;
  final Future<void> Function(BuiltInMeshPeer peer)? onAddMeshPeer;
  final Future<void> Function(BuiltInEasyTierPeer peer)? onAddEasyTierPeer;

  @override
  State<SetupChecklistScreen> createState() => _SetupChecklistScreenState();
}

class _SetupChecklistScreenState extends State<SetupChecklistScreen>
    with WidgetsBindingObserver {
  final _service = HostSetupService();
  final _installer = ComponentInstaller();
  List<SetupCheck>? _checks;
  bool _installing = false;
  bool _checking = false;
  String? _checkError;
  String? _installResult;
  List<String> _proxyTunAdapters = const [];

  @override
  void initState() {
    super.initState();
    if (Platform.isAndroid) WidgetsBinding.instance.addObserver(this);
    _run();
  }

  @override
  void dispose() {
    if (Platform.isAndroid) WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) unawaited(_run());
  }

  Future<void> _run() async {
    if (_checking) return;
    setState(() {
      _checking = true;
      _checkError = null;
    });
    try {
      final checks = await _service.runChecks();
      final tunAdapters = Platform.isWindows
          ? await ProxyBypassHelper.detectActiveWindowsTunAdapters()
          : const <String>[];
      if (mounted) {
        setState(() {
          _checks = checks;
          _proxyTunAdapters = tunAdapters;
        });
      }
    } catch (_) {
      if (mounted) setState(() => _checkError = '检测未完成，请重新检测。');
    } finally {
      if (mounted) setState(() => _checking = false);
    }
  }

  Future<void> _installMissing() async {
    setState(() {
      _installing = true;
      _installResult = null;
    });
    try {
      final result = await _installer.installMissing();
      if (!mounted) return;
      setState(() => _installResult = result);
      await _run();
      if (mounted) showLuluSnack(context, '已更新组件检查结果，可查看每项详情。');
    } catch (_) {
      if (mounted) setState(() => _installResult = '安装未完成，请重试。');
    } finally {
      if (mounted) setState(() => _installing = false);
    }
  }

  Future<void> _openAndroidDownload(SetupCheck check) async {
    setState(() => _installResult = null);
    try {
      await _service.openFix(check);
    } catch (_) {
      if (!mounted) return;
      setState(() => _installResult = '无法打开浏览器，请直接访问 ${check.fixUrl}，或直接使用上方的内置组网功能。');
    }
  }

  static const _hostCommand = 'powershell -ExecutionPolicy Bypass -File '
      'scripts\\host-setup\\install-sunshine.ps1';

  @override
  Widget build(BuildContext context) {
    final theme = LuluTheme.of(context);
    final android = Platform.isAndroid;
    final checks = _checks ?? const <SetupCheck>[];
    final missing =
        checks.where((check) => check.ok == false && !check.optional).toList();
    final content = Align(
      alignment:
          widget.embedded && !android ? Alignment.topLeft : Alignment.topCenter,
      child: ConstrainedBox(
        constraints: const BoxConstraints(maxWidth: 804),
        child: ListView(
          padding: android
              ? const EdgeInsets.fromLTRB(16, 10, 16, 20)
              : const EdgeInsets.fromLTRB(32, 28, 32, 24),
          children: [
            if (widget.embedded && widget.showTitle) ...[
              const Text('连接设置',
                  style: TextStyle(fontSize: 22, fontWeight: FontWeight.w600)),
              const SizedBox(height: 16),
            ],
            const Card(
              child: ListTile(
                title: Text('官方版本激活'),
                subtitle: Text('激活仅用于管理官方版本。项目采用 GPL-3.0-only，'
                    '任何人都可以用源码编译去掉激活检查的版本。'),
              ),
            ),
            const SizedBox(height: 16),
            BuiltInEasyTierCard(
              onAddPeer: widget.onAddEasyTierPeer,
              onStatusChanged: (_) => unawaited(_run()),
            ),
            if (android) ...[
              const SizedBox(height: 16),
              BuiltInMeshCard(
                onAddPeer: widget.onAddMeshPeer,
                onStatusChanged: (_) => unawaited(_run()),
              ),
              const SizedBox(height: 16),
            ] else
              const SizedBox(height: 16),
            Card(
                child: Column(
                    crossAxisAlignment: CrossAxisAlignment.stretch,
                    children: [
                  Padding(
                      padding: const EdgeInsets.fromLTRB(16, 12, 16, 12),
                      child: Row(children: [
                        const Expanded(
                            child: Column(
                                crossAxisAlignment: CrossAxisAlignment.start,
                                children: [
                              Text('连接诊断',
                                  style: TextStyle(
                                      fontSize: 14,
                                      fontWeight: FontWeight.w600)),
                            ])),
                        OutlinedButton.icon(
                          onPressed: _checking || _installing ? null : _run,
                          icon: _checking
                              ? const SizedBox.square(
                                  dimension: 14,
                                  child:
                                      CircularProgressIndicator(strokeWidth: 2))
                              : const Icon(Icons.refresh, size: 16),
                          label: const Text('重新检测'),
                        ),
                      ])),
                  if (_checking) const LinearProgressIndicator(minHeight: 2),
                  if (_checkError != null)
                    Padding(
                        padding: const EdgeInsets.all(16),
                        child: Text(_checkError!,
                            style: TextStyle(color: theme.warning))),
                  for (final check in checks) ...[
                    const Divider(),
                    _checkRow(check, theme, android),
                  ],
                  if (missing.isNotEmpty && !android) ...[
                    const Divider(),
                    Padding(
                        padding: const EdgeInsets.all(16),
                        child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              FilledButton.icon(
                                onPressed: _checking || _installing
                                    ? null
                                    : _installMissing,
                                icon: _installing
                                    ? const SizedBox.square(
                                        dimension: 14,
                                        child: CircularProgressIndicator(
                                            strokeWidth: 2))
                                    : const Icon(Icons.download_outlined,
                                        size: 17),
                                label: Text(_installing
                                    ? '正在安装…'
                                    : '一键安装缺失组件'),
                              ),
                              const SizedBox(height: 6),
                              Text(
                                  '每个组件安装前，Windows 会弹出管理员确认。',
                                  style: TextStyle(
                                      color: theme.muted, fontSize: 12)),
                            ])),
                  ],
                  if (_installResult != null) ...[
                    const Divider(),
                    Padding(
                        padding: const EdgeInsets.all(16),
                        child: Text(_installResult!)),
                  ],
                ])),
            if (Platform.isWindows && _proxyTunAdapters.isNotEmpty) ...[
              const SizedBox(height: 16),
              Card(
                shape: RoundedRectangleBorder(
                  borderRadius: BorderRadius.circular(14),
                  side: BorderSide(color: theme.warning.withOpacity(.5)),
                ),
                child: Padding(
                  padding: const EdgeInsets.all(16),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Row(
                        children: [
                          Icon(Icons.speed_outlined,
                              size: 18, color: theme.warning),
                          const SizedBox(width: 8),
                          const Expanded(
                            child: Text(
                              '检测到代理 TUN 网卡可能拖慢远程延迟',
                              style: TextStyle(
                                  fontSize: 14, fontWeight: FontWeight.w600),
                            ),
                          ),
                        ],
                      ),
                      const SizedBox(height: 6),
                      Text(
                        '发现活跃虚拟网卡：${_proxyTunAdapters.join('、')}。默认 TUN 会劫持 Tailscale UDP 打洞导致 300–2000ms 高延迟，可将下方防劫持脚本粘贴到 Clash Verge 全局扩展脚本中（不改动任何代理节点）。',
                        style: TextStyle(fontSize: 12.5, color: theme.muted),
                      ),
                      const SizedBox(height: 10),
                      OutlinedButton.icon(
                        onPressed: () async {
                          await Clipboard.setData(ClipboardData(
                            text: ProxyBypassHelper
                                .generateClashVergeExtensionScript(),
                          ));
                          if (context.mounted) {
                            showLuluSnack(
                              context,
                              '已复制 Clash Verge 防劫持扩展脚本。',
                              success: true,
                            );
                          }
                        },
                        icon: const Icon(Icons.copy_outlined, size: 16),
                        label: const Text('复制 Clash Verge 防劫持脚本'),
                      ),
                    ],
                  ),
                ),
              ),
            ],
            if (widget.preferences != null) ...[
              const SizedBox(height: 16),
              widget.preferences!,
            ],
            const SizedBox(height: 16),
            Card(
                child: ExpansionTile(
              leading: const Icon(Icons.desktop_windows_outlined, size: 18),
              title: const Text('远端电脑配置',
                  style: TextStyle(fontSize: 14, fontWeight: FontWeight.w600)),
              childrenPadding: const EdgeInsets.fromLTRB(16, 0, 16, 16),
              expandedCrossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                    '可在远端电脑运行 LULU-Host-Setup 安装包，或用管理员 PowerShell 运行仓库中的主机配置脚本。',
                    style: TextStyle(fontSize: 13, color: theme.muted)),
                const SizedBox(height: 8),
                SelectableText(_hostCommand,
                    style: LuluTheme.mono.copyWith(fontSize: 12)),
                TextButton.icon(
                  onPressed: () async {
                    await Clipboard.setData(
                        const ClipboardData(text: _hostCommand));
                    if (context.mounted) {
                      showLuluSnack(context, '已复制命令。', success: true);
                    }
                  },
                  icon: const Icon(Icons.copy_outlined, size: 16),
                  label: const Text('复制命令'),
                ),
              ],
            )),
          ],
        ),
      ),
    );
    return widget.embedded
        ? content
        : Scaffold(appBar: AppBar(title: const Text('连接设置')), body: content);
  }

  Widget _checkRow(SetupCheck check, LuluTheme theme, bool android) {
    final (label, icon, color) = switch (check.ok) {
      true => (
          '已就绪',
          Icons.check_circle_outline,
          theme.success
        ),
      false => (
          check.optional ? '可选' : '需处理',
          check.optional ? Icons.info_outline : Icons.error_outline,
          check.optional ? theme.muted : theme.warning
        ),
      null => ('待确认', Icons.info_outline, theme.muted),
    };
    final canFix = check.fixUrl != null && check.ok != true;
    return Padding(
      padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 10),
      child: Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Expanded(
            child:
                Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Text(check.title,
              style:
                  const TextStyle(fontSize: 13, fontWeight: FontWeight.w600)),
          const SizedBox(height: 3),
          Text(check.detail,
              style: TextStyle(color: theme.muted, fontSize: 12)),
          if (canFix)
            TextButton(
              onPressed: _installing
                  ? null
                  : () async {
                      if (android) {
                        await _openAndroidDownload(check);
                      } else {
                        await _service.openFix(check);
                      }
                    },
              child: Text(android ? '浏览器下载（可选）' : '去下载'),
            ),
        ])),
        const SizedBox(width: 8),
        LuluBadge(label: label, icon: icon, color: color),
      ]),
    );
  }
}
