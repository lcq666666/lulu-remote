// SPDX-License-Identifier: GPL-3.0-only

import 'dart:async';
import 'dart:io';

import 'package:flutter/material.dart';

import '../app.dart';
import '../models/device.dart';
import '../services/mesh_status_service.dart';
import '../services/power_service.dart';
import '../services/sunshine_session_client.dart';
import '../widgets/lulu_ui.dart';

enum _DetailMoreAction {
  wake,
  unlockConfig,
  transfer,
  edit,
  help,
  restart,
  shutdown,
  signOut,
  delete,
}

/// UU Remote-inspired dedicated Device Detail page (Screenshot 2):
/// - AppBar: back + online pill + device name + favorite star + overflow menu
/// - Hero card: 16:9 desktop preview with "进入桌面 >" CTA + 4-column quick bar
///   (文件传输 / 观看模式 / 主机控制 / 更多)
/// - Quick Launch section populated live from Sunshine `/applist`.
class DeviceDetailScreen extends StatefulWidget {
  const DeviceDetailScreen({
    super.key,
    required this.device,
    required this.status,
    this.responseTime,
    this.previewFile,
    required this.onConnect,
    required this.onWatchOnly,
    required this.onBrowseFiles,
    required this.onHostControl,
    required this.onManageUnlock,
    required this.onTransfer,
    required this.onEdit,
    required this.onDelete,
    required this.onToggleFavorite,
    this.onWake,
    this.onPower,
    this.onAndroidHelp,
    this.onFetchApps,
    this.onLaunchApp,
  });

  final Device device;
  final HostStatus? status;
  final Duration? responseTime;
  final File? previewFile;
  final Future<void> Function() onConnect;
  final Future<void> Function() onWatchOnly;
  final Future<void> Function() onBrowseFiles;
  final Future<void> Function() onHostControl;
  final Future<void> Function() onManageUnlock;
  final Future<void> Function() onTransfer;
  final Future<Device?> Function() onEdit;
  final Future<bool> Function() onDelete;
  final Future<Device> Function(bool favorite) onToggleFavorite;
  final Future<void> Function()? onWake;
  final Future<void> Function(PowerAction action)? onPower;
  final Future<void> Function()? onAndroidHelp;
  final Future<List<SunshineAppEntry>> Function(Device device)? onFetchApps;
  final Future<void> Function(SunshineAppEntry app)? onLaunchApp;

  @override
  State<DeviceDetailScreen> createState() => _DeviceDetailScreenState();
}

class _DeviceDetailScreenState extends State<DeviceDetailScreen> {
  late Device _device;
  bool _busy = false;
  bool _loadingApps = false;
  List<SunshineAppEntry> _apps = const [];
  bool _appsLoaded = false;

  @override
  void initState() {
    super.initState();
    _device = widget.device;
    if (_device.paired && widget.onFetchApps != null) {
      unawaited(_loadApps());
    }
  }

  Future<void> _loadApps() async {
    final fetcher = widget.onFetchApps;
    if (fetcher == null || _loadingApps) return;
    setState(() => _loadingApps = true);
    try {
      final list = await fetcher(_device);
      if (mounted) {
        setState(() {
          _apps = list;
          _appsLoaded = true;
        });
      }
    } on Object {
      if (mounted) {
        setState(() => _appsLoaded = true);
      }
    } finally {
      if (mounted) setState(() => _loadingApps = false);
    }
  }

  Future<void> _runGuarded(Future<void> Function() task) async {
    if (_busy) return;
    setState(() => _busy = true);
    try {
      await task();
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _toggleFavorite() async {
    final updated = await widget.onToggleFavorite(!_device.favorite);
    if (mounted) setState(() => _device = updated);
  }

  Future<void> _showMoreSheet() async {
    final action = await showModalBottomSheet<_DetailMoreAction>(
      context: context,
      showDragHandle: true,
      isScrollControlled: true,
      builder: (context) {
        final theme = LuluTheme.of(context);
        final error = Theme.of(context).colorScheme.error;
        return SafeArea(
          top: false,
          child: SingleChildScrollView(
            padding: const EdgeInsets.fromLTRB(16, 0, 16, 16),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                Padding(
                  padding: const EdgeInsets.fromLTRB(12, 0, 12, 10),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        _device.displayName,
                        style: const TextStyle(
                          fontSize: 16,
                          fontWeight: FontWeight.w600,
                        ),
                      ),
                      Text(
                        '${_device.meshAddress}:${_device.sunshinePort} · ${_device.network.label}',
                        style: LuluTheme.mono.copyWith(
                          color: theme.muted,
                          fontSize: 12,
                        ),
                      ),
                    ],
                  ),
                ),
                const Divider(),
                if (widget.onWake != null)
                  ListTile(
                    leading: const Icon(Icons.power_outlined),
                    title: const Text('远程唤醒开机（WOL）'),
                    onTap: () => Navigator.pop(context, _DetailMoreAction.wake),
                  ),
                ListTile(
                  leading: const Icon(Icons.lock_open_outlined),
                  title: const Text('锁屏密码与自动解锁'),
                  onTap: () =>
                      Navigator.pop(context, _DetailMoreAction.unlockConfig),
                ),
                ListTile(
                  leading: const Icon(Icons.upload_file_outlined),
                  title: const Text('单向快速发送文件'),
                  onTap: () =>
                      Navigator.pop(context, _DetailMoreAction.transfer),
                ),
                ListTile(
                  leading: const Icon(Icons.edit_outlined),
                  title: const Text('编辑设备信息'),
                  onTap: () => Navigator.pop(context, _DetailMoreAction.edit),
                ),
                if (widget.onAndroidHelp != null)
                  ListTile(
                    leading: const Icon(Icons.help_outline),
                    title: const Text('连接排查与帮助'),
                    onTap: () => Navigator.pop(context, _DetailMoreAction.help),
                  ),
                if (widget.onPower != null) ...[
                  const Divider(),
                  for (final p in PowerAction.values)
                    ListTile(
                      leading: const Icon(Icons.power_settings_new),
                      title: Text(p.label),
                      onTap: () => Navigator.pop(
                        context,
                        _DetailMoreAction.values.byName(p.name),
                      ),
                    ),
                ],
                const Divider(),
                ListTile(
                  iconColor: error,
                  textColor: error,
                  leading: const Icon(Icons.delete_outline),
                  title: const Text('删除设备'),
                  onTap: () => Navigator.pop(context, _DetailMoreAction.delete),
                ),
              ],
            ),
          ),
        );
      },
    );

    if (!mounted || action == null) return;
    switch (action) {
      case _DetailMoreAction.wake:
        await widget.onWake?.call();
      case _DetailMoreAction.unlockConfig:
        await widget.onManageUnlock();
      case _DetailMoreAction.transfer:
        await widget.onTransfer();
      case _DetailMoreAction.edit:
        final edited = await widget.onEdit();
        if (mounted && edited != null) setState(() => _device = edited);
      case _DetailMoreAction.help:
        await widget.onAndroidHelp?.call();
      case _DetailMoreAction.restart:
        await widget.onPower?.call(PowerAction.restart);
      case _DetailMoreAction.shutdown:
        await widget.onPower?.call(PowerAction.shutdown);
      case _DetailMoreAction.signOut:
        await widget.onPower?.call(PowerAction.signOut);
      case _DetailMoreAction.delete:
        final deleted = await widget.onDelete();
        if (mounted && deleted) Navigator.of(context).pop();
    }
  }

  @override
  Widget build(BuildContext context) {
    final theme = LuluTheme.of(context);
    final online = widget.status == HostStatus.online;
    final gradient = theme.previewGradient(online: online);

    Widget previewBackdrop() => DecoratedBox(
          decoration: BoxDecoration(
            gradient: LinearGradient(
              begin: Alignment.topLeft,
              end: Alignment.bottomRight,
              colors: gradient,
            ),
          ),
          child: Center(
            child: Icon(
              Icons.desktop_windows_rounded,
              size: 46,
              color: Colors.white.withOpacity(.82),
            ),
          ),
        );

    return Scaffold(
      appBar: AppBar(
        titleSpacing: 0,
        title: Row(
          children: [
            DecoratedBox(
              decoration: BoxDecoration(
                color: online
                    ? Colors.black.withOpacity(.82)
                    : theme.muted.withOpacity(.22),
                borderRadius: BorderRadius.circular(14),
              ),
              child: Padding(
                padding:
                    const EdgeInsets.symmetric(horizontal: 10, vertical: 4),
                child: Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    LuluStatusDot(
                      color: online ? theme.online : theme.muted,
                      glow: online,
                      size: 7,
                    ),
                    const SizedBox(width: 5),
                    Text(
                      online ? '在线' : '离线',
                      style: TextStyle(
                        fontSize: 12,
                        fontWeight: FontWeight.w600,
                        color: online ? Colors.white : theme.muted,
                      ),
                    ),
                  ],
                ),
              ),
            ),
            const SizedBox(width: 10),
            Expanded(
              child: Text(
                _device.displayName,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: const TextStyle(
                  fontSize: 18,
                  fontWeight: FontWeight.w700,
                ),
              ),
            ),
          ],
        ),
        actions: [
          IconButton(
            tooltip: _device.favorite ? '取消收藏' : '收藏设备',
            onPressed: _toggleFavorite,
            icon: Icon(
              _device.favorite ? Icons.star_rounded : Icons.star_border_rounded,
              color: _device.favorite ? theme.warning : null,
            ),
          ),
          IconButton(
            tooltip: '设备选项',
            onPressed: _showMoreSheet,
            icon: const Icon(Icons.more_vert),
          ),
        ],
      ),
      body: ListView(
        padding: const EdgeInsets.fromLTRB(16, 10, 16, 28),
        children: [
          // Hero 16:9 card + 4-column quick bar (exact UU Screenshot 2 structure)
          Card(
            clipBehavior: Clip.antiAlias,
            shape: RoundedRectangleBorder(
              borderRadius: BorderRadius.circular(18),
              side: BorderSide(color: theme.border),
            ),
            child: Column(
              children: [
                InkWell(
                  onTap: _busy ? null : () => _runGuarded(widget.onConnect),
                  child: AspectRatio(
                    aspectRatio: 16 / 9,
                    child: Stack(
                      fit: StackFit.expand,
                      children: [
                        if (widget.previewFile != null)
                          Image.file(
                            widget.previewFile!,
                            fit: BoxFit.cover,
                            errorBuilder: (_, __, ___) => previewBackdrop(),
                          )
                        else
                          previewBackdrop(),
                        DecoratedBox(
                          decoration: BoxDecoration(
                            gradient: LinearGradient(
                              begin: Alignment.topCenter,
                              end: Alignment.bottomCenter,
                              colors: [
                                Colors.black.withOpacity(.10),
                                Colors.transparent,
                                Colors.black.withOpacity(.58),
                              ],
                              stops: const [0.0, 0.45, 1.0],
                            ),
                          ),
                        ),
                        if (online && widget.responseTime != null)
                          Positioned(
                            right: 12,
                            top: 10,
                            child: DecoratedBox(
                              decoration: BoxDecoration(
                                color: Colors.black.withOpacity(.48),
                                borderRadius: BorderRadius.circular(12),
                              ),
                              child: Padding(
                                padding: const EdgeInsets.symmetric(
                                  horizontal: 8,
                                  vertical: 3,
                                ),
                                child: Text(
                                  '${widget.responseTime!.inMilliseconds} ms · ${_device.network.label}',
                                  style: LuluTheme.mono.copyWith(
                                    color: Colors.white,
                                    fontSize: 11,
                                  ),
                                ),
                              ),
                            ),
                          ),
                        Positioned(
                          left: 0,
                          right: 0,
                          bottom: 14,
                          child: Center(
                            child: DecoratedBox(
                              decoration: BoxDecoration(
                                color: Colors.black.withOpacity(.42),
                                borderRadius: BorderRadius.circular(20),
                                border: Border.all(
                                  color: Colors.white.withOpacity(.24),
                                ),
                              ),
                              child: Padding(
                                padding: const EdgeInsets.symmetric(
                                  horizontal: 18,
                                  vertical: 8,
                                ),
                                child: Row(
                                  mainAxisSize: MainAxisSize.min,
                                  children: [
                                    if (_busy) ...[
                                      const SizedBox.square(
                                        dimension: 15,
                                        child: CircularProgressIndicator(
                                          strokeWidth: 2,
                                          color: Colors.white,
                                        ),
                                      ),
                                      const SizedBox(width: 8),
                                      const Text(
                                        '正在连接…',
                                        style: TextStyle(
                                          color: Colors.white,
                                          fontSize: 15,
                                          fontWeight: FontWeight.w600,
                                        ),
                                      ),
                                    ] else ...[
                                      Text(
                                        _device.paired
                                            ? '进入桌面'
                                            : '首次配对并进入',
                                        style: const TextStyle(
                                          color: Colors.white,
                                          fontSize: 15,
                                          fontWeight: FontWeight.w600,
                                        ),
                                      ),
                                      const SizedBox(width: 4),
                                      const Icon(
                                        Icons.chevron_right_rounded,
                                        color: Colors.white,
                                        size: 19,
                                      ),
                                    ],
                                  ],
                                ),
                              ),
                            ),
                          ),
                        ),
                      ],
                    ),
                  ),
                ),
                Padding(
                  padding: const EdgeInsets.symmetric(vertical: 12),
                  child: Row(
                    children: [
                      _quickBarItem(
                        icon: Icons.folder_copy_outlined,
                        label: '文件传输',
                        onTap: () => widget.onBrowseFiles(),
                      ),
                      _quickBarItem(
                        icon: Icons.smart_display_outlined,
                        label: '观看模式',
                        onTap: _busy
                            ? null
                            : () => _runGuarded(widget.onWatchOnly),
                      ),
                      _quickBarItem(
                        icon: Icons.tune_outlined,
                        label: '主机控制',
                        onTap: () => widget.onHostControl(),
                      ),
                      _quickBarItem(
                        icon: Icons.grid_view_outlined,
                        label: '更多',
                        onTap: _showMoreSheet,
                      ),
                    ],
                  ),
                ),
              ],
            ),
          ),
          const SizedBox(height: 22),

          // Quick Launch section (Sunshine /applist)
          Row(
            children: [
              const Expanded(
                child: Text(
                  '快速启动',
                  style: TextStyle(fontSize: 16.5, fontWeight: FontWeight.w700),
                ),
              ),
              if (widget.onFetchApps != null && _device.paired)
                IconButton(
                  tooltip: '刷新应用列表',
                  onPressed: _loadingApps ? null : _loadApps,
                  icon: _loadingApps
                      ? const SizedBox.square(
                          dimension: 16,
                          child: CircularProgressIndicator(strokeWidth: 2),
                        )
                      : const Icon(Icons.refresh, size: 19),
                ),
            ],
          ),
          const SizedBox(height: 10),
          if (_apps.isNotEmpty)
            GridView.builder(
              shrinkWrap: true,
              physics: const NeverScrollableScrollPhysics(),
              itemCount: _apps.length,
              gridDelegate: const SliverGridDelegateWithFixedCrossAxisCount(
                crossAxisCount: 2,
                crossAxisSpacing: 10,
                mainAxisSpacing: 10,
                childAspectRatio: 2.35,
              ),
              itemBuilder: (context, index) {
                final app = _apps[index];
                return Material(
                  color: theme.card,
                  borderRadius: BorderRadius.circular(14),
                  clipBehavior: Clip.antiAlias,
                  child: InkWell(
                    onTap: _busy || widget.onLaunchApp == null
                        ? null
                        : () => _runGuarded(() => widget.onLaunchApp!(app)),
                    child: Container(
                      padding: const EdgeInsets.symmetric(horizontal: 12),
                      decoration: BoxDecoration(
                        border: Border.all(color: theme.border),
                        borderRadius: BorderRadius.circular(14),
                      ),
                      child: Row(
                        children: [
                          Container(
                            width: 34,
                            height: 34,
                            decoration: BoxDecoration(
                              color: theme.accent.withOpacity(.14),
                              borderRadius: BorderRadius.circular(10),
                            ),
                            child: Icon(
                              app.title.toLowerCase() == 'desktop'
                                  ? Icons.desktop_windows_outlined
                                  : Icons.rocket_launch_outlined,
                              size: 18,
                              color: theme.accent,
                            ),
                          ),
                          const SizedBox(width: 10),
                          Expanded(
                            child: Text(
                              app.title,
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                              style: const TextStyle(
                                fontSize: 13.5,
                                fontWeight: FontWeight.w600,
                              ),
                            ),
                          ),
                        ],
                      ),
                    ),
                  ),
                );
              },
            )
          else
            Container(
              padding: const EdgeInsets.symmetric(vertical: 40, horizontal: 20),
              decoration: BoxDecoration(
                color: theme.card.withOpacity(.55),
                borderRadius: BorderRadius.circular(16),
                border: Border.all(
                  color: theme.border,
                ),
              ),
              child: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  IconButton.filledTonal(
                    onPressed: _device.paired && widget.onFetchApps != null
                        ? _loadApps
                        : () => _runGuarded(widget.onConnect),
                    icon: _loadingApps
                        ? const SizedBox.square(
                            dimension: 18,
                            child: CircularProgressIndicator(strokeWidth: 2),
                          )
                        : const Icon(Icons.add_rounded, size: 26),
                  ),
                  const SizedBox(height: 10),
                  Text(
                    !_device.paired
                        ? '首次配对后自动同步电脑上的 Sunshine 应用列表'
                        : _appsLoaded
                            ? '暂未获取到额外应用，点击刷新重试'
                            : '点击加载 Sunshine 快速启动应用',
                    textAlign: TextAlign.center,
                    style: TextStyle(fontSize: 13, color: theme.muted),
                  ),
                ],
              ),
            ),
        ],
      ),
    );
  }

  Widget _quickBarItem({
    required IconData icon,
    required String label,
    required VoidCallback? onTap,
  }) =>
      Expanded(
        child: InkWell(
          onTap: onTap,
          borderRadius: BorderRadius.circular(10),
          child: Padding(
            padding: const EdgeInsets.symmetric(vertical: 6),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                Icon(icon, size: 22),
                const SizedBox(height: 5),
                Text(
                  label,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: const TextStyle(
                    fontSize: 12,
                    fontWeight: FontWeight.w500,
                  ),
                ),
              ],
            ),
          ),
        ),
      );
}
