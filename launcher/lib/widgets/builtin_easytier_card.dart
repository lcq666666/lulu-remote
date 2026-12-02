// SPDX-License-Identifier: GPL-3.0-only

import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../app.dart';
import '../services/builtin_easytier_service.dart';
import 'lulu_ui.dart';

/// Unified Android + Windows control card for embedded EasyTier v2.6.4.
///
/// Users only enter the same Room Name + Room Password on phone and PC:
/// - Zero account registration, zero cloud server required (uses domestic
///   `public.easytier.cn` bootstrap by default, naturally matching Clash CN DIRECT)
/// - Automatically attempts IPv6 direct + Symmetric NAT P2P hole-punching
/// - Displays live `P2P 直连 · Xms` vs `国内中继 · Xms` per peer + 1-tap add PC
class BuiltInEasyTierCard extends StatefulWidget {
  const BuiltInEasyTierCard({
    super.key,
    this.service,
    this.onAddPeer,
    this.onStatusChanged,
  });

  final BuiltInEasyTierService? service;
  final Future<void> Function(BuiltInEasyTierPeer peer)? onAddPeer;
  final ValueChanged<BuiltInEasyTierStatus>? onStatusChanged;

  @override
  State<BuiltInEasyTierCard> createState() => _BuiltInEasyTierCardState();
}

class _BuiltInEasyTierCardState extends State<BuiltInEasyTierCard>
    with WidgetsBindingObserver {
  late final BuiltInEasyTierService _service =
      widget.service ?? BuiltInEasyTierService();

  final _roomController = TextEditingController();
  final _secretController = TextEditingController();
  final _customPeersController = TextEditingController();

  BuiltInEasyTierStatus _status = const BuiltInEasyTierStatus.unavailable();
  bool _loading = true;
  bool _busy = false;
  bool _obscureSecret = true;
  bool _showAdvanced = false;
  String? _message;
  Timer? _pollTimer;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    unawaited(_init());
  }

  @override
  void dispose() {
    _pollTimer?.cancel();
    WidgetsBinding.instance.removeObserver(this);
    _roomController.dispose();
    _secretController.dispose();
    _customPeersController.dispose();
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      unawaited(_refresh(silent: true));
    }
  }

  Future<void> _init() async {
    final saved = await _service.loadSavedConfig();
    final secret = await _service.loadSavedSecret();
    if (mounted) {
      if (saved.networkName.isNotEmpty) {
        _roomController.text = saved.networkName;
      }
      if (secret.isNotEmpty) {
        _secretController.text = secret;
      }
      if (saved.customPeersRaw.isNotEmpty) {
        _customPeersController.text = saved.customPeersRaw;
      }
    }
    await _refresh();
  }

  Future<void> _refresh({bool silent = false}) async {
    if (!silent && mounted) setState(() => _loading = true);
    final status = await _service.status();
    if (!mounted) return;
    setState(() {
      _status = status;
      _loading = false;
      if (status.networkName.isNotEmpty && _roomController.text.isEmpty) {
        _roomController.text = status.networkName;
      }
      if (status.error != null && !silent) {
        _message = status.error;
      }
    });
    _syncPolling(status.isConnected);
    widget.onStatusChanged?.call(status);
  }

  void _syncPolling(bool active) {
    if (active && _pollTimer == null) {
      _pollTimer = Timer.periodic(const Duration(seconds: 6), (_) {
        if (!mounted || _busy) return;
        unawaited(_refresh(silent: true));
      });
    } else if (!active && _pollTimer != null) {
      _pollTimer?.cancel();
      _pollTimer = null;
    }
  }

  Future<void> _connect() async {
    final room = _roomController.text.trim();
    final secret = _secretController.text.trim();
    final customPeers = _customPeersController.text.trim();

    final roomErr = BuiltInEasyTierService.validateNetworkName(room);
    if (roomErr != null) {
      setState(() => _message = roomErr);
      return;
    }
    final peersErr = BuiltInEasyTierService.validateCustomPeers(customPeers);
    if (peersErr != null) {
      setState(() => _message = peersErr);
      return;
    }

    setState(() {
      _busy = true;
      _message = null;
    });
    try {
      final result = await _service.connect(
        networkName: room,
        networkSecret: secret,
        customPeersRaw: customPeers,
      );
      if (!mounted) return;
      setState(() {
        _status = result;
        _message = result.error;
      });
      _syncPolling(result.isConnected);
      widget.onStatusChanged?.call(result);
      if (result.isConnected) {
        showLuluSnack(
          context,
          '极速组网已上线：${result.selfIp}',
          success: true,
        );
      }
    } on FormatException catch (e) {
      if (mounted) setState(() => _message = e.message);
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _disconnect() async {
    _syncPolling(false);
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
      showLuluSnack(context, '已断开 EasyTier 极速组网。');
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    if (!_service.isSupported) return const SizedBox.shrink();
    final theme = LuluTheme.of(context);
    final badgeColor = _status.isConnected
        ? theme.success
        : _status.running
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
                Icon(Icons.bolt_rounded, size: 20, color: theme.success),
                const SizedBox(width: 8),
                const Expanded(
                  child: Text(
                    '极速直连组网（EasyTier 国内 P2P / 中继）',
                    style: TextStyle(fontSize: 14, fontWeight: FontWeight.w600),
                  ),
                ),
                LuluBadge(
                  label: _status.statusLabel,
                  icon: _status.isConnected
                      ? Icons.check_circle_outline
                      : Icons.flash_on_outlined,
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
                  '免费内置国内直连/中继引擎，支持 IPv6 直连与对称 NAT 打洞，无需修改 Clash 等代理软件。手机和电脑填相同的「房间名称 + 密码」即可一键互通。',
                  style: TextStyle(fontSize: 12, color: theme.muted),
                ),
                const SizedBox(height: 12),
                TextField(
                  controller: _roomController,
                  enabled: !_busy && !_status.isConnected,
                  autocorrect: false,
                  decoration: const InputDecoration(
                    labelText: '房间名称（自定义，手机与电脑填一致）',
                    hintText: '例如：qiangge-home',
                    isDense: true,
                  ),
                ),
                const SizedBox(height: 10),
                TextField(
                  controller: _secretController,
                  enabled: !_busy && !_status.isConnected,
                  obscureText: _obscureSecret,
                  enableSuggestions: false,
                  autocorrect: false,
                  decoration: InputDecoration(
                    labelText: '房间密码（端到端加密，仅存本机加密钥匙串）',
                    hintText: '建议 8 位以上字母数字组合',
                    isDense: true,
                    suffixIcon: IconButton(
                      tooltip: _obscureSecret ? '显示密码' : '隐藏密码',
                      icon: Icon(
                        _obscureSecret
                            ? Icons.visibility_outlined
                            : Icons.visibility_off_outlined,
                        size: 18,
                      ),
                      onPressed: () =>
                          setState(() => _obscureSecret = !_obscureSecret),
                    ),
                  ),
                ),
                if (_status.isConnected) ...[
                  const SizedBox(height: 12),
                  Container(
                    padding: const EdgeInsets.all(12),
                    decoration: BoxDecoration(
                      color: theme.controlSurface,
                      borderRadius: BorderRadius.circular(10),
                      border: Border.all(color: theme.success.withOpacity(0.4)),
                    ),
                    child: Row(
                      children: [
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text(
                                '本机 EasyTier 虚拟 IP',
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
                              if (_status.networkName.isNotEmpty)
                                Text(
                                  '房间：${_status.networkName}',
                                  style: TextStyle(
                                    fontSize: 11,
                                    color: theme.muted,
                                  ),
                                ),
                              Text(
                                _status.relayInfo.isNotEmpty
                                    ? '引导节点：已连通（${_status.relayInfo}）'
                                    : _status.peers.isNotEmpty
                                        ? '引导节点：直连已建立'
                                        : '引导节点：正在握手…',
                                style: TextStyle(
                                  fontSize: 11,
                                  color: _status.relayInfo.isNotEmpty ||
                                          _status.peers.isNotEmpty
                                      ? theme.success
                                      : theme.warning,
                                ),
                              ),
                            ],
                          ),
                        ),
                        IconButton(
                          tooltip: '复制虚拟 IP',
                          icon: const Icon(Icons.copy_outlined, size: 18),
                          onPressed: () async {
                            await Clipboard.setData(
                              ClipboardData(text: _status.selfIp),
                            );
                            if (context.mounted) {
                              showLuluSnack(
                                context,
                                '已复制本机 EasyTier 虚拟 IP。',
                                success: true,
                              );
                            }
                          },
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
                      border:
                          Border.all(color: theme.warning.withOpacity(0.45)),
                    ),
                    child: SelectableText(
                      _message!,
                      style: TextStyle(fontSize: 12, color: theme.warning),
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
                        icon: const Icon(Icons.bolt_rounded, size: 17),
                        label: Text(_busy ? '正在建立隧道…' : '开启极速组网'),
                      )
                    else
                      OutlinedButton.icon(
                        onPressed: _busy ? null : _disconnect,
                        icon: const Icon(Icons.link_off, size: 16),
                        label: const Text('断开组网'),
                      ),
                    OutlinedButton.icon(
                      onPressed: _busy ? null : () => _refresh(),
                      icon: const Icon(Icons.refresh, size: 16),
                      label: const Text('刷新节点'),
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
                      label: const Text('自定义中继'),
                    ),
                  ],
                ),
                if (_showAdvanced) ...[
                  const SizedBox(height: 12),
                  const Divider(),
                  const SizedBox(height: 10),
                  TextField(
                    controller: _customPeersController,
                    enabled: !_busy && !_status.isConnected,
                    autocorrect: false,
                    decoration: const InputDecoration(
                      labelText: '自定义引导 / 中继节点（可选，逗号分隔）',
                      hintText: '留空默认使用内置 443 加密引导池 + 自动 P2P 打洞',
                      helperText: '如有自建轻量云节点可填 tcp://你的IP:11010 或 wss://域名',
                      isDense: true,
                    ),
                  ),
                ],
                if (_status.isConnected) ...[
                  const SizedBox(height: 14),
                  const Divider(),
                  const SizedBox(height: 8),
                  if (_status.peers.isEmpty)
                    Text(
                      '暂未发现同房间其他设备。请在另一台电脑/手机填相同「房间名称 + 密码」并开启极速组网，几秒内会自动出现在这里。',
                      style: TextStyle(fontSize: 12, color: theme.muted),
                    )
                  else ...[
                    Text(
                      '同房间已发现设备（点击「添加」直接加入可控设备）',
                      style: TextStyle(
                        fontSize: 12,
                        fontWeight: FontWeight.w600,
                        color: theme.muted,
                      ),
                    ),
                    const SizedBox(height: 6),
                    for (final peer in _status.sortedPeers.take(10))
                      ListTile(
                        dense: true,
                        contentPadding: EdgeInsets.zero,
                        leading: Icon(
                          peer.direct
                              ? Icons.bolt_rounded
                              : Icons.cloud_queue_rounded,
                          size: 19,
                          color: peer.direct ? theme.success : theme.warning,
                        ),
                        title: Text(
                          peer.displayName,
                          style: const TextStyle(
                            fontSize: 13,
                            fontWeight: FontWeight.w600,
                          ),
                        ),
                        subtitle: Text(
                          '${peer.ip} · ${peer.routeBadge}',
                          style: LuluTheme.mono.copyWith(
                            fontSize: 11,
                            color: peer.direct ? theme.success : theme.muted,
                          ),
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
              ],
            ),
          ),
        ],
      ),
    );
  }
}
