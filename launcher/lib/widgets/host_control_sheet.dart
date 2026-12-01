// SPDX-License-Identifier: GPL-3.0-only

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../app.dart';
import '../models/device.dart';
import '../services/adaptive_resolution_planner.dart';
import '../services/file_transfer_service.dart';
import '../services/host_control_service.dart';
import '../services/privacy_screen_service.dart';
import '../services/secure_store.dart';

/// Unified TCP 47995 collaboration control panel for a paired host:
/// adaptive display resolution, bidirectional privacy screen, opt-in clipboard,
/// hardware telemetry, SAS, and one-click wired MAC capture for WOL.
class HostControlSheet extends StatefulWidget {
  const HostControlSheet({
    super.key,
    required this.device,
    required this.secureStore,
    this.onSaveWakeMac,
  });

  final Device device;
  final SecureStore secureStore;
  final ValueChanged<String>? onSaveWakeMac;

  @override
  State<HostControlSheet> createState() => _HostControlSheetState();
}

class _HostControlSheetState extends State<HostControlSheet> {
  final _client = const HostControlClient();
  final _codeCtrl = TextEditingController();

  String? _code;
  bool _loading = true;
  bool _busy = false;
  String? _statusMessage;
  HostDisplaysResponse? _displays;
  HostPrivacyStatus? _privacy;
  HostHardwareTelemetry? _hardware;
  List<HostWiredMac> _macs = const [];

  Uri get _baseUri =>
      Uri.http('${widget.device.meshAddress}:$fileTransferPort');

  @override
  void initState() {
    super.initState();
    _init();
  }

  @override
  void dispose() {
    _codeCtrl.dispose();
    super.dispose();
  }

  Future<void> _init() async {
    final saved = await widget.secureStore.readPowerCode(widget.device.id);
    if (!mounted) return;
    if (saved != null && validTransferCode(saved)) {
      _code = saved;
      _codeCtrl.text = saved;
      await _refreshAll();
    } else {
      setState(() => _loading = false);
    }
  }

  Future<void> _saveCodeAndRefresh() async {
    final entered = _codeCtrl.text.trim();
    if (!validTransferCode(entered)) {
      setState(() => _statusMessage = '请粘贴对方主机「让别人连接我」中的有效控制码。');
      return;
    }
    await widget.secureStore.writePowerCode(widget.device.id, entered);
    _code = entered;
    await _refreshAll();
  }

  Future<void> _refreshAll({bool keepMessage = false}) async {
    final code = _code;
    if (code == null) return;
    setState(() {
      _loading = true;
      if (!keepMessage) _statusMessage = null;
    });
    try {
      final displays = await _client.fetchDisplays(_baseUri, code);
      final privacy = await _client.fetchPrivacyStatus(_baseUri, code);
      final hardware = await _client.fetchHardware(_baseUri, code);
      final macs = await _client.fetchWiredMacs(_baseUri, code);
      if (!mounted) return;
      setState(() {
        _displays = displays;
        _privacy = privacy;
        _hardware = hardware;
        _macs = macs;
        _loading = false;
      });
    } on Exception catch (e) {
      if (!mounted) return;
      setState(() {
        _loading = false;
        _statusMessage = '连接主机控制面失败：$e';
      });
    }
  }

  Future<void> _runBusy(Future<void> Function(String code) action) async {
    final code = _code;
    if (code == null || _busy) return;
    setState(() {
      _busy = true;
      _statusMessage = null;
    });
    try {
      await action(code);
    } on Exception catch (e) {
      if (mounted) setState(() => _statusMessage = '$e');
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _applyAdaptiveResolution() async {
    final list = _displays?.displays ?? const [];
    if (list.isEmpty) return;
    final targetDisplay =
        list.where((d) => d.primary).firstOrNull ?? list.first;
    final media = MediaQuery.of(context);
    final clientW = (media.size.width * media.devicePixelRatio).round();
    final clientH = (media.size.height * media.devicePixelRatio).round();
    final plan = AdaptiveResolutionPlanner.plan(
      display: targetDisplay,
      clientWidth: clientW,
      clientHeight: clientH,
    );
    await _runBusy((code) async {
      final ok = await _client.setDisplayResolution(
        _baseUri,
        code,
        deviceName: plan.deviceName,
        width: plan.width,
        height: plan.height,
        refreshHz: plan.refreshHz,
      );
      if (!mounted) return;
      setState(() => _statusMessage = ok
          ? '已自适应调整为 ${plan.width}x${plan.height} @ ${plan.refreshHz}Hz（断开自动恢复）'
          : '主机拒绝切换到 ${plan.width}x${plan.height}');
      if (ok) await _refreshAll(keepMessage: true);
    });
  }

  @override
  Widget build(BuildContext context) {
    final theme = LuluTheme.of(context);
    return AlertDialog(
      title: Text('${widget.device.displayName} · 主机协作控制'),
      content: SizedBox(
        width: 480,
        child: SingleChildScrollView(
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              if (_code == null) ...[
                Text(
                  '请先输入对方电脑「让别人连接我 → 远程协作与电源控制」中复制的控制码（仅存本机加密钥匙串）。',
                  style: TextStyle(fontSize: 12.5, color: theme.muted),
                ),
                const SizedBox(height: 10),
                TextField(
                  controller: _codeCtrl,
                  obscureText: true,
                  autocorrect: false,
                  decoration: const InputDecoration(labelText: '控制码'),
                ),
                const SizedBox(height: 10),
                FilledButton(
                  onPressed: _saveCodeAndRefresh,
                  child: const Text('保存并连接主机控制面'),
                ),
              ] else if (_loading) ...[
                const Padding(
                  padding: EdgeInsets.symmetric(vertical: 28),
                  child: Center(child: CircularProgressIndicator(strokeWidth: 2)),
                ),
              ] else ...[
                // 1. Privacy screen
                if (_privacy case final privacy?) ...[
                  ListTile(
                    dense: true,
                    contentPadding: EdgeInsets.zero,
                    leading: const Icon(Icons.visibility_off_outlined),
                    title: const Text('防窥隐私屏（F01 双向联动）'),
                    subtitle: Text(privacy.active
                        ? '已开启（被控端物理屏幕已遮蔽）'
                        : privacy.dismissedByHost
                            ? '被控端已手动解除，可点击重新开启'
                            : '未开启'),
                    trailing: Switch(
                      value: privacy.active,
                      onChanged: _busy
                          ? null
                          : (val) => _runBusy((code) async {
                                final updated = await _client.setPrivacyEnabled(
                                  _baseUri,
                                  code,
                                  enabled: val,
                                  mode: PrivacyMode.black,
                                );
                                if (mounted) setState(() => _privacy = updated);
                              }),
                    ),
                  ),
                  const Divider(),
                ],
                // 2. Displays & adaptive resolution
                if (_displays case final displays?) ...[
                  const Text('显示器与自适应分辨率（F09）',
                      style: TextStyle(fontWeight: FontWeight.w600)),
                  const SizedBox(height: 6),
                  for (final d in displays.displays)
                    Padding(
                      padding: const EdgeInsets.only(bottom: 4),
                      child: Text(
                        '${d.primary ? "[主屏] " : ""}${d.friendlyName}${d.isVirtual ? " (虚拟屏 VDD)" : ""} · ${d.currentWidth}x${d.currentHeight} @ ${d.currentHz}Hz',
                        style: LuluTheme.mono
                            .copyWith(fontSize: 12, color: theme.muted),
                      ),
                    ),
                  const SizedBox(height: 8),
                  Wrap(spacing: 8, runSpacing: 8, children: [
                    FilledButton.tonalIcon(
                      onPressed: _busy ? null : _applyAdaptiveResolution,
                      icon: const Icon(Icons.aspect_ratio, size: 17),
                      label: const Text('自适应当前屏幕比例'),
                    ),
                    if (displays.hasSavedSnapshot)
                      OutlinedButton.icon(
                        onPressed: _busy
                            ? null
                            : () => _runBusy((code) async {
                                  final ok =
                                      await _client.restoreDisplays(_baseUri, code);
                                  if (mounted) {
                                    setState(() => _statusMessage =
                                        ok ? '已恢复被控端原始分辨率' : '恢复分辨率失败');
                                  }
                                  if (ok) await _refreshAll(keepMessage: true);
                                }),
                        icon: const Icon(Icons.restore, size: 17),
                        label: const Text('恢复原分辨率'),
                      ),
                  ]),
                  const Divider(height: 24),
                ],
                // 3. Bidirectional clipboard
                const Text('双向剪贴板（F10）',
                    style: TextStyle(fontWeight: FontWeight.w600)),
                const SizedBox(height: 8),
                Wrap(spacing: 8, runSpacing: 8, children: [
                  OutlinedButton.icon(
                    onPressed: _busy
                        ? null
                        : () => _runBusy((code) async {
                              final text =
                                  await _client.pullClipboard(_baseUri, code);
                              await Clipboard.setData(ClipboardData(text: text));
                              if (mounted) {
                                setState(() => _statusMessage =
                                    '已拉取对方剪贴板（${text.length} 字符）');
                              }
                            }),
                    icon: const Icon(Icons.download_outlined, size: 17),
                    label: const Text('拉取对方剪贴板'),
                  ),
                  OutlinedButton.icon(
                    onPressed: _busy
                        ? null
                        : () => _runBusy((code) async {
                              final data =
                                  await Clipboard.getData(Clipboard.kTextPlain);
                              final text = data?.text ?? '';
                              if (text.isEmpty) {
                                if (mounted) {
                                  setState(() => _statusMessage = '本机剪贴板为空');
                                }
                                return;
                              }
                              await _client.pushClipboard(_baseUri, code, text);
                              if (mounted) {
                                setState(() => _statusMessage =
                                    '已推送本机剪贴板（${text.length} 字符）');
                              }
                            }),
                    icon: const Icon(Icons.upload_outlined, size: 17),
                    label: const Text('推送到对方剪贴板'),
                  ),
                ]),
                const Divider(height: 24),
                // 4. Hardware telemetry
                if (_hardware case final hw?) ...[
                  const Text('被控主机硬件遥测（F12）',
                      style: TextStyle(fontWeight: FontWeight.w600)),
                  const SizedBox(height: 6),
                  Text(
                    'CPU：${hw.cpuPercent >= 0 ? "${hw.cpuPercent}%" : "采样中"}  ·  内存：${(hw.memoryUsedMb / 1024).toStringAsFixed(1)} / ${(hw.memoryTotalMb / 1024).toStringAsFixed(1)} GB\n显卡：${hw.gpuName.isEmpty ? "—" : hw.gpuName}',
                    style:
                        LuluTheme.mono.copyWith(fontSize: 12, color: theme.muted),
                  ),
                  const Divider(height: 24),
                ],
                // 5. Auto-captured wired MACs for WOL
                if (_macs.isNotEmpty) ...[
                  const Text('自动识别有线网卡 MAC（远程开机 F07）',
                      style: TextStyle(fontWeight: FontWeight.w600)),
                  const SizedBox(height: 6),
                  for (final entry in _macs)
                    ListTile(
                      dense: true,
                      contentPadding: EdgeInsets.zero,
                      title: Text(entry.name, style: const TextStyle(fontSize: 13)),
                      subtitle: Text(entry.mac,
                          style: LuluTheme.mono
                              .copyWith(fontSize: 12, color: theme.muted)),
                      trailing: widget.onSaveWakeMac == null
                          ? null
                          : TextButton(
                              onPressed: () {
                                widget.onSaveWakeMac?.call(entry.mac);
                                setState(() =>
                                    _statusMessage = '已保存唤醒 MAC：${entry.mac}');
                              },
                              child: const Text('设为开机 MAC'),
                            ),
                    ),
                ],
              ],
              if (_statusMessage case final msg?) ...[
                const SizedBox(height: 12),
                Text(msg, style: TextStyle(fontSize: 12.5, color: theme.accent)),
              ],
            ],
          ),
        ),
      ),
      actions: [
        if (_code != null)
          TextButton(
            onPressed: _busy ? null : _refreshAll,
            child: const Text('刷新'),
          ),
        FilledButton(
          onPressed: () => Navigator.pop(context),
          child: const Text('关闭'),
        ),
      ],
    );
  }
}
