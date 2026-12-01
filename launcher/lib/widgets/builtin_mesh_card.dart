// SPDX-License-Identifier: GPL-3.0-only

import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:url_launcher/url_launcher.dart';

import '../app.dart';
import '../services/builtin_mesh_service.dart';
import 'lulu_ui.dart';

/// Android embedded Tailscale / Headscale mesh control panel.
///
/// Allows users to connect across networks with zero external apps or Play Store:
/// - Standard Tailscale browser login (`authUrl` opened via system browser or copied)
/// - One-tap AuthKey join (`tskey-auth-...`, never stored in SharedPreferences)
/// - Custom Headscale control server URL
/// - One-tap import of online peers from the tailnet into LULU's device list
class BuiltInMeshCard extends StatefulWidget {
  const BuiltInMeshCard({
    super.key,
    this.service,
    this.onAddPeer,
    this.onStatusChanged,
  });

  final BuiltInMeshService? service;
  final Future<void> Function(BuiltInMeshPeer peer)? onAddPeer;
  final ValueChanged<BuiltInMeshStatus>? onStatusChanged;

  @override
  State<BuiltInMeshCard> createState() => _BuiltInMeshCardState();
}

class _BuiltInMeshCardState extends State<BuiltInMeshCard>
    with WidgetsBindingObserver {
  late final BuiltInMeshService _service =
      widget.service ?? BuiltInMeshService();
  final _authKeyController = TextEditingController();
  final _controlUrlController = TextEditingController();

  BuiltInMeshStatus _status = const BuiltInMeshStatus.unavailable();
  bool _loading = true;
  bool _busy = false;
  bool _showAdvanced = false;
  String? _message;
  Timer? _loginPollTimer;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    unawaited(_refresh());
  }

  @override
  void dispose() {
    _loginPollTimer?.cancel();
    WidgetsBinding.instance.removeObserver(this);
    _authKeyController.dispose();
    _controlUrlController.dispose();
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      unawaited(_refresh(silent: true));
    }
  }

  Future<void> _refresh({bool silent = false}) async {
    if (!silent && mounted) setState(() => _loading = true);
    final status = await _service.status();
    if (!mounted) return;
    setState(() {
      _status = status;
      _loading = false;
      if (status.controlUrl.isNotEmpty && _controlUrlController.text.isEmpty) {
        _controlUrlController.text = status.controlUrl;
      }
      if (status.isConnected) {
        _loginPollTimer?.cancel();
        _loginPollTimer = null;
      }
    });
    widget.onStatusChanged?.call(status);
  }

  void _startLoginPolling() {
    _loginPollTimer?.cancel();
    var ticks = 0;
    _loginPollTimer = Timer.periodic(const Duration(seconds: 3), (timer) async {
      ticks++;
      if (!mounted || ticks > 40) {
        timer.cancel();
        return;
      }
      await _refresh(silent: true);
      if (_status.isConnected) {
        timer.cancel();
      }
    });
  }

  Future<void> _connect() async {
    final controlUrl = _controlUrlController.text.trim();
    final authKey = _authKeyController.text.trim();
    final urlErr = BuiltInMeshService.validateControlUrl(controlUrl);
    if (urlErr != null) {
      setState(() => _message = urlErr);
      return;
    }
    final keyErr = BuiltInMeshService.validateAuthKey(authKey);
    if (keyErr != null) {
      setState(() => _message = keyErr);
      return;
    }
    setState(() {
      _busy = true;
      _message = null;
    });
    try {
      final result = await _service.connect(
        controlUrl: controlUrl,
        authKey: authKey,
      );
      if (!mounted) return;
      _authKeyController.clear();
      setState(() {
        _status = result;
        _message = result.error;
      });
      widget.onStatusChanged?.call(result);
      if (result.isConnected) {
        showLuluSnack(context, '内置组网已连接：${result.selfIp}', success: true);
      } else if (result.authUrl.isNotEmpty) {
        _startLoginPolling();
        await _openAuthUrl(result.authUrl);
      } else if (result.isStarting) {
        _startLoginPolling();
      }
    } on FormatException catch (e) {
      if (mounted) setState(() => _message = e.message);
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _disconnect() async {
    _loginPollTimer?.cancel();
    setState(() {
      _busy = true;
      _message = null;
    });
    try {
      final result = await _service.disconnect();
      if (!mounted) return;
      setState(() {
        _status = result;
        _message = result.error;
      });
      widget.onStatusChanged?.call(result);
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _logout() async {
    _loginPollTimer?.cancel();
    setState(() {
      _busy = true;
      _message = null;
    });
    try {
      final result = await _service.logout();
      if (!mounted) return;
      setState(() {
        _status = result;
        _message = result.error;
      });
      widget.onStatusChanged?.call(result);
      showLuluSnack(context, '已退出内置组网账号。');
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _openAuthUrl(String url) async {
    final uri = Uri.tryParse(url);
    if (uri == null) return;
    final opened = await launchUrl(uri, mode: LaunchMode.externalApplication);
    if (!opened && mounted) {
      await Clipboard.setData(ClipboardData(text: url));
      if (!mounted) return;
      showLuluSnack(context, '无法自动打开浏览器，已复制授权链接，请粘贴到浏览器完成登录。');
    }
  }

  @override
  Widget build(BuildContext context) {
    if (!_service.isSupported) return const SizedBox.shrink();
    final theme = LuluTheme.of(context);
    final badgeColor = _status.isConnected
        ? theme.success
        : _status.needsLogin
            ? theme.warning
            : _status.isStarting
                ? theme.accent
                : theme.muted;

    return Card(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Padding(
            padding: const EdgeInsets.fromLTRB(16, 14, 16, 12),
            child: Row(
              children: [
                Icon(Icons.hub_outlined, size: 19, color: theme.accent),
                const SizedBox(width: 8),
                const Expanded(
                  child: Text(
                    '内置跨网组网（Tailscale / Headscale）',
                    style: TextStyle(fontSize: 14, fontWeight: FontWeight.w600),
                  ),
                ),
                LuluBadge(
                  label: _status.statusLabel,
                  icon: _status.isConnected
                      ? Icons.check_circle_outline
                      : _status.needsLogin
                          ? Icons.login
                          : Icons.lan_outlined,
                  color: badgeColor,
                ),
              ],
            ),
          ),
          if (_loading || _busy) const LinearProgressIndicator(minHeight: 2),
          Padding(
            padding: const EdgeInsets.fromLTRB(16, 0, 16, 14),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  '已直接内嵌在单 APK 内，无需应用商店或外部 Tailscale。开启后仅接管强哥远程自身跨网连接，不影响手机其他软件；同 Wi-Fi 局域网直连时无需开启。',
                  style: TextStyle(fontSize: 12, color: theme.muted),
                ),
                if (_status.isConnected) ...[
                  const SizedBox(height: 12),
                  Container(
                    padding: const EdgeInsets.all(12),
                    decoration: BoxDecoration(
                      color: theme.controlSurface,
                      borderRadius: BorderRadius.circular(10),
                      border: Border.all(color: theme.border),
                    ),
                    child: Row(
                      children: [
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text(
                                '本机内置组网地址',
                                style:
                                    TextStyle(fontSize: 11, color: theme.muted),
                              ),
                              const SizedBox(height: 2),
                              SelectableText(
                                _status.selfIp,
                                style: LuluTheme.mono.copyWith(
                                  fontSize: 15,
                                  fontWeight: FontWeight.w600,
                                ),
                              ),
                              if (_status.tailnetName.isNotEmpty)
                                Text(
                                  '网络：${_status.tailnetName}',
                                  style: TextStyle(
                                      fontSize: 11, color: theme.muted),
                                ),
                            ],
                          ),
                        ),
                        IconButton(
                          tooltip: '复制地址',
                          icon: const Icon(Icons.copy_outlined, size: 18),
                          onPressed: () async {
                            await Clipboard.setData(
                                ClipboardData(text: _status.selfIp));
                            if (context.mounted) {
                              showLuluSnack(context, '已复制本机内置组网地址。',
                                  success: true);
                            }
                          },
                        ),
                      ],
                    ),
                  ),
                ],
                if (_status.authUrl.isNotEmpty && !_status.isConnected) ...[
                  const SizedBox(height: 12),
                  Container(
                    padding: const EdgeInsets.all(12),
                    decoration: BoxDecoration(
                      color: theme.selected,
                      borderRadius: BorderRadius.circular(10),
                      border: Border.all(color: theme.accent.withOpacity(0.35)),
                    ),
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        const Text(
                          '请在浏览器完成账号登录授权，完成后返回本应用将自动上线：',
                          style: TextStyle(
                              fontSize: 12, fontWeight: FontWeight.w600),
                        ),
                        const SizedBox(height: 8),
                        Wrap(
                          spacing: 8,
                          runSpacing: 8,
                          children: [
                            FilledButton.icon(
                              onPressed: () => _openAuthUrl(_status.authUrl),
                              icon: const Icon(Icons.open_in_browser, size: 16),
                              label: const Text('打开浏览器登录'),
                            ),
                            OutlinedButton.icon(
                              onPressed: () async {
                                await Clipboard.setData(
                                    ClipboardData(text: _status.authUrl));
                                if (context.mounted) {
                                  showLuluSnack(context, '已复制登录授权链接。',
                                      success: true);
                                }
                              },
                              icon: const Icon(Icons.copy_outlined, size: 16),
                              label: const Text('复制授权链接'),
                            ),
                          ],
                        ),
                      ],
                    ),
                  ),
                ],
                if (_message != null) ...[
                  const SizedBox(height: 10),
                  Container(
                    padding: const EdgeInsets.all(10),
                    decoration: BoxDecoration(
                      color: theme.controlSurface,
                      borderRadius: BorderRadius.circular(8),
                      border: Border.all(color: theme.warning.withOpacity(0.45)),
                    ),
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        SelectableText(
                          _message!,
                          style: TextStyle(fontSize: 12, color: theme.warning),
                        ),
                        const SizedBox(height: 4),
                        TextButton.icon(
                          style: TextButton.styleFrom(
                            padding: EdgeInsets.zero,
                            minimumSize: const Size(0, 28),
                            tapTargetSize: MaterialTapTargetSize.shrinkWrap,
                          ),
                          onPressed: () async {
                            await Clipboard.setData(
                                ClipboardData(text: _message!));
                            if (context.mounted) {
                              showLuluSnack(context, '已复制诊断信息。', success: true);
                            }
                          },
                          icon: const Icon(Icons.copy_outlined, size: 14),
                          label: const Text('复制诊断信息',
                              style: TextStyle(fontSize: 12)),
                        ),
                      ],
                    ),
                  ),
                ],
                const SizedBox(height: 12),
                Wrap(
                  spacing: 8,
                  runSpacing: 8,
                  children: [
                    if (!_status.isConnected)
                      FilledButton.icon(
                        onPressed:
                            _busy || !_status.available ? null : _connect,
                        icon: const Icon(Icons.power_settings_new, size: 16),
                        label: Text(
                            _status.needsLogin ? '重新获取授权' : '连接内置组网'),
                      )
                    else
                      OutlinedButton.icon(
                        onPressed: _busy ? null : _disconnect,
                        icon: const Icon(Icons.link_off, size: 16),
                        label: const Text('断开内置组网'),
                      ),
                    OutlinedButton.icon(
                      onPressed: _busy ? null : () => _refresh(),
                      icon: const Icon(Icons.refresh, size: 16),
                      label: const Text('刷新状态'),
                    ),
                    TextButton.icon(
                      onPressed: () =>
                          setState(() => _showAdvanced = !_showAdvanced),
                      icon: Icon(
                        _showAdvanced
                            ? Icons.expand_less
                            : Icons.tune_outlined,
                        size: 16,
                      ),
                      label: const Text('AuthKey / Headscale'),
                    ),
                    if (_status.isConnected || _status.selfIp.isNotEmpty)
                      TextButton(
                        onPressed: _busy ? null : _logout,
                        child: Text('退出账号',
                            style: TextStyle(color: theme.danger)),
                      ),
                  ],
                ),
                if (_showAdvanced) ...[
                  const SizedBox(height: 12),
                  const Divider(),
                  const SizedBox(height: 12),
                  TextField(
                    controller: _authKeyController,
                    obscureText: true,
                    enableSuggestions: false,
                    autocorrect: false,
                    decoration: const InputDecoration(
                      labelText: '预授权 AuthKey（可选，适合课题组一键免登录）',
                      hintText: 'tskey-auth-...',
                      helperText: '仅在内存提交给内核，不写入明文配置',
                    ),
                  ),
                  const SizedBox(height: 10),
                  TextField(
                    controller: _controlUrlController,
                    keyboardType: TextInputType.url,
                    autocorrect: false,
                    decoration: const InputDecoration(
                      labelText: '自定义控制服务器 / Headscale 地址（可选）',
                      hintText: '留空默认使用 Tailscale 官方控制面',
                    ),
                  ),
                ],
                if (_status.isConnected && _status.peers.isNotEmpty) ...[
                  const SizedBox(height: 14),
                  const Divider(),
                  const SizedBox(height: 10),
                  Text(
                    '同组网已发现电脑（点「添加」直接加入设备列表）',
                    style: TextStyle(
                      fontSize: 12,
                      fontWeight: FontWeight.w600,
                      color: theme.muted,
                    ),
                  ),
                  const SizedBox(height: 6),
                  for (final peer in _status.sortedPeers.take(8))
                    ListTile(
                      dense: true,
                      contentPadding: EdgeInsets.zero,
                      leading: Icon(
                        peer.isWindows
                            ? Icons.desktop_windows_outlined
                            : Icons.devices_outlined,
                        size: 18,
                        color: peer.online ? theme.online : theme.offline,
                      ),
                      title: Text(
                        peer.displayName,
                        style: const TextStyle(
                            fontSize: 13, fontWeight: FontWeight.w600),
                      ),
                      subtitle: Text(
                        '${peer.ip} · ${peer.online ? '在线' : '离线'}${peer.os.isEmpty ? '' : ' · ${peer.os}'}',
                        style: LuluTheme.mono
                            .copyWith(fontSize: 11, color: theme.muted),
                      ),
                      trailing: widget.onAddPeer == null
                          ? null
                          : OutlinedButton(
                              onPressed: () => widget.onAddPeer!(peer),
                              child: const Text('添加'),
                            ),
                    ),
                ],
              ],
            ),
          ),
        ],
      ),
    );
  }
}
