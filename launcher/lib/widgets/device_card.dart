// SPDX-License-Identifier: GPL-3.0-only

import 'dart:io';

import 'package:flutter/material.dart';

import '../app.dart';
import '../models/device.dart';
import '../services/mesh_status_service.dart';
import '../services/power_service.dart';
import 'lulu_ui.dart';

enum _DeviceAction {
  watchOnly,
  hostControl,
  browseFiles,
  unlockConfig,
  transfer,
  edit,
  delete,
  help,
  restart,
  shutdown,
  signOut,
}

class DeviceCard extends StatefulWidget {
  const DeviceCard(
      {super.key,
      required this.device,
      required this.status,
      this.responseTime,
      this.statusDetail,
      this.previewFile,
      required this.connecting,
      required this.onConnect,
      this.onWatchOnly,
      this.onHostControl,
      this.onBrowseFiles,
      this.onManageUnlock,
      this.connectLabel,
      this.mobile = false,
      this.busy = false,
      this.onTransfer,
      this.onWake,
      this.waking = false,
      this.onPower,
      this.onEdit,
      this.onDelete,
      this.onDisconnect,
      this.onAndroidHelp});

  final Device device;
  final HostStatus? status;
  final Duration? responseTime;
  final String? statusDetail;
  final File? previewFile;
  final bool connecting;
  final bool mobile;
  final bool busy;
  final VoidCallback onConnect;
  final VoidCallback? onWatchOnly;
  final VoidCallback? onHostControl;
  final VoidCallback? onBrowseFiles;
  final VoidCallback? onManageUnlock;
  final String? connectLabel;
  final VoidCallback? onTransfer;
  final VoidCallback? onWake;
  final bool waking;
  final ValueChanged<PowerAction>? onPower;
  final VoidCallback? onEdit;
  final VoidCallback? onDelete;
  final VoidCallback? onDisconnect;
  final VoidCallback? onAndroidHelp;

  @override
  State<DeviceCard> createState() => _DeviceCardState();
}

class _DeviceCardState extends State<DeviceCard> {
  bool _hovered = false;

  String get _address =>
      '${widget.device.meshAddress}:${widget.device.sunshinePort}';

  void _runAction(_DeviceAction action) {
    switch (action) {
      case _DeviceAction.watchOnly:
        widget.onWatchOnly?.call();
      case _DeviceAction.hostControl:
        widget.onHostControl?.call();
      case _DeviceAction.browseFiles:
        widget.onBrowseFiles?.call();
      case _DeviceAction.unlockConfig:
        widget.onManageUnlock?.call();
      case _DeviceAction.restart:
        widget.onPower?.call(PowerAction.restart);
      case _DeviceAction.shutdown:
        widget.onPower?.call(PowerAction.shutdown);
      case _DeviceAction.signOut:
        widget.onPower?.call(PowerAction.signOut);
      case _DeviceAction.transfer:
        widget.onTransfer?.call();
      case _DeviceAction.edit:
        widget.onEdit?.call();
      case _DeviceAction.delete:
        widget.onDelete?.call();
      case _DeviceAction.help:
        widget.onAndroidHelp?.call();
    }
  }

  Future<void> _showActions() async {
    final action = await showModalBottomSheet<_DeviceAction>(
      context: context,
      isScrollControlled: true,
      showDragHandle: true,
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
                      padding: const EdgeInsets.fromLTRB(12, 0, 12, 12),
                      child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Text(widget.device.displayName,
                                style: const TextStyle(
                                    fontSize: 16, fontWeight: FontWeight.w600)),
                            Text(_address,
                                style: LuluTheme.mono.copyWith(
                                    color: theme.muted, fontSize: 12)),
                          ]),
                    ),
                    const Divider(),
                    if (widget.onWatchOnly != null)
                      ListTile(
                        leading: const Icon(Icons.visibility_outlined),
                        title: const Text('以观看模式连接（仅看不可控）'),
                        onTap: () =>
                            Navigator.pop(context, _DeviceAction.watchOnly),
                      ),
                    if (widget.onHostControl != null)
                      ListTile(
                        leading: const Icon(Icons.tune_outlined),
                        title: const Text('主机协作控制（防窥/分辨率/剪贴板/硬件）'),
                        onTap: () =>
                            Navigator.pop(context, _DeviceAction.hostControl),
                      ),
                    if (widget.onBrowseFiles != null)
                      ListTile(
                        leading: const Icon(Icons.folder_copy_outlined),
                        title: const Text('双向文件浏览（上传/下载）'),
                        onTap: () =>
                            Navigator.pop(context, _DeviceAction.browseFiles),
                      ),
                    if (widget.onManageUnlock != null)
                      ListTile(
                        leading: const Icon(Icons.lock_open_outlined),
                        title: const Text('锁屏密码与自动解锁'),
                        onTap: () =>
                            Navigator.pop(context, _DeviceAction.unlockConfig),
                      ),
                    if (widget.onTransfer != null)
                      ListTile(
                        leading: const Icon(Icons.upload_file_outlined),
                        title: const Text('发送文件'),
                        onTap: () =>
                            Navigator.pop(context, _DeviceAction.transfer),
                      ),
                    if (widget.onEdit != null)
                      ListTile(
                          leading: const Icon(Icons.edit_outlined),
                          title: const Text('编辑'),
                          onTap: () =>
                              Navigator.pop(context, _DeviceAction.edit)),
                    if (widget.onAndroidHelp != null)
                      ListTile(
                          leading: const Icon(Icons.help_outline),
                          title: const Text('连接遇到问题'),
                          onTap: () =>
                              Navigator.pop(context, _DeviceAction.help)),
                    if (widget.onPower != null)
                      for (final action in PowerAction.values)
                        ListTile(
                          leading: const Icon(Icons.power_settings_new),
                          title: Text(action.label),
                          onTap: () => Navigator.pop(context,
                              _DeviceAction.values.byName(action.name)),
                        ),
                    if (widget.onDelete != null)
                      ListTile(
                          iconColor: error,
                          textColor: error,
                          leading: const Icon(Icons.delete_outline),
                          title: const Text('删除'),
                          onTap: () =>
                              Navigator.pop(context, _DeviceAction.delete)),
                    const SizedBox(height: 8),
                    OutlinedButton(
                        onPressed: () => Navigator.pop(context),
                        child: const Text('取消')),
                  ]),
            ));
      },
    );
    if (mounted && action != null) _runAction(action);
  }

  Widget _buildMenuButton(
      {required bool mobile,
      required bool actions,
      required bool busy,
      required Color error}) {
    final pillColor = Colors.black.withOpacity(.34);
    if (mobile) {
      return DecoratedBox(
        decoration: BoxDecoration(
          color: pillColor,
          borderRadius: BorderRadius.circular(10),
        ),
        child: IconButton(
          tooltip: '电脑操作',
          color: Colors.white,
          constraints: const BoxConstraints(minWidth: 36, minHeight: 36),
          padding: const EdgeInsets.all(6),
          icon: const Icon(Icons.more_horiz, size: 19),
          onPressed: actions && !busy ? _showActions : null,
        ),
      );
    }
    return DecoratedBox(
      decoration: BoxDecoration(
        color: pillColor,
        borderRadius: BorderRadius.circular(9),
      ),
      child: PopupMenuButton<_DeviceAction>(
        tooltip: '电脑操作',
        enabled: actions && !busy,
        padding: const EdgeInsets.all(6),
        constraints: const BoxConstraints(minWidth: 32, minHeight: 32),
        icon: const Icon(Icons.more_horiz, size: 18, color: Colors.white),
        onSelected: _runAction,
        itemBuilder: (_) => [
          if (widget.onWatchOnly != null)
            const PopupMenuItem(
                value: _DeviceAction.watchOnly, child: Text('以观看模式连接')),
          if (widget.onHostControl != null)
            const PopupMenuItem(
                value: _DeviceAction.hostControl,
                child: Text('主机协作控制（防窥/分辨率/剪贴板）')),
          if (widget.onBrowseFiles != null)
            const PopupMenuItem(
                value: _DeviceAction.browseFiles, child: Text('双向文件浏览')),
          if (widget.onManageUnlock != null)
            const PopupMenuItem(
                value: _DeviceAction.unlockConfig, child: Text('锁屏密码与自动解锁')),
          if (widget.onTransfer != null)
            const PopupMenuItem(
                value: _DeviceAction.transfer, child: Text('发送文件')),
          if (widget.onEdit != null)
            const PopupMenuItem(value: _DeviceAction.edit, child: Text('编辑')),
          if (widget.onPower != null) ...[
            const PopupMenuDivider(),
            for (final action in PowerAction.values)
              PopupMenuItem(
                  value: _DeviceAction.values.byName(action.name),
                  child: Text(action.label)),
          ],
          if (widget.onDelete != null)
            PopupMenuItem(
                value: _DeviceAction.delete,
                child: Text('删除', style: TextStyle(color: error))),
        ],
      ),
    );
  }

  Widget _buildPreviewBanner(
    LuluTheme theme, {
    required bool online,
    required bool mobile,
    required bool actions,
    required bool busy,
    required Color error,
  }) {
    final responseTime = widget.responseTime;
    final statusDotColor = online
        ? theme.online
        : widget.status == HostStatus.unreachable
            ? theme.warning
            : const Color(0xFFCBD5E1);
    final statusText = widget.status?.label ?? '尚未检查';
    final gradient = theme.previewGradient(online: online);
    final preview = widget.previewFile;

    Widget placeholder() => DecoratedBox(
          decoration: BoxDecoration(
            gradient: LinearGradient(
              begin: Alignment.topLeft,
              end: Alignment.bottomRight,
              colors: gradient,
            ),
          ),
          child: Center(
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                Icon(
                  Icons.desktop_windows_rounded,
                  size: mobile ? 26 : 28,
                  color: Colors.white.withOpacity(.88),
                ),
                const SizedBox(height: 4),
                Text(
                  'Windows',
                  style: TextStyle(
                    color: Colors.white.withOpacity(.92),
                    fontSize: 13,
                    fontWeight: FontWeight.w600,
                    letterSpacing: .3,
                  ),
                ),
              ],
            ),
          ),
        );

    return LayoutBuilder(
      builder: (context, constraints) {
        final targetWidth = constraints.maxWidth.isFinite
            ? constraints.maxWidth
            : (mobile ? 288.0 : 360.0);
        final bannerHeight =
            (targetWidth * 9 / 16).clamp(104.0, mobile ? 136.0 : 148.0);
        return SizedBox(
          height: bannerHeight,
          width: double.infinity,
          child: Stack(
            fit: StackFit.expand,
            children: [
              if (preview != null)
                Image.file(
                  preview,
                  fit: BoxFit.cover,
                  errorBuilder: (_, __, ___) => placeholder(),
                )
              else
                placeholder(),
              // Subtle bottom/top scrim for crisp badge legibility.
              DecoratedBox(
                decoration: BoxDecoration(
                  gradient: LinearGradient(
                    begin: Alignment.topCenter,
                    end: Alignment.bottomCenter,
                    colors: [
                      Colors.black.withOpacity(.24),
                      Colors.transparent,
                      Colors.black.withOpacity(.22),
                    ],
                    stops: const [0.0, 0.45, 1.0],
                  ),
                ),
              ),
              Positioned(
                left: 10,
                top: 10,
                child: DecoratedBox(
                  decoration: BoxDecoration(
                    color: Colors.black.withOpacity(.46),
                    borderRadius: BorderRadius.circular(20),
                  ),
                  child: Padding(
                    padding:
                        const EdgeInsets.symmetric(horizontal: 9, vertical: 4),
                    child: Row(mainAxisSize: MainAxisSize.min, children: [
                      LuluStatusDot(
                        color: statusDotColor,
                        glow: online,
                        size: 7,
                      ),
                      const SizedBox(width: 6),
                      Text(
                        statusText,
                        style: LuluTheme.mono.copyWith(
                          color: Colors.white,
                          fontSize: 11,
                          fontWeight: FontWeight.w500,
                        ),
                      ),
                      if (online && responseTime != null) ...[
                        Text(
                          ' · ',
                          style: TextStyle(
                              color: Colors.white.withOpacity(.6),
                              fontSize: 11),
                        ),
                        Tooltip(
                          message: 'Sunshine 响应耗时（不含串流）',
                          child: Text(
                            '${responseTime.inMilliseconds} ms',
                            style: LuluTheme.mono.copyWith(
                              color: Colors.white.withOpacity(.9),
                              fontSize: 11,
                            ),
                          ),
                        ),
                      ],
                    ]),
                  ),
                ),
              ),
              Positioned(
                right: 8,
                top: 8,
                child: _buildMenuButton(
                  mobile: mobile,
                  actions: actions,
                  busy: busy,
                  error: error,
                ),
              ),
              if (widget.device.group.isNotEmpty)
                Positioned(
                  left: 10,
                  bottom: 8,
                  child: DecoratedBox(
                    decoration: BoxDecoration(
                      color: Colors.black.withOpacity(.44),
                      borderRadius: BorderRadius.circular(6),
                    ),
                    child: Padding(
                      padding: const EdgeInsets.symmetric(
                          horizontal: 7, vertical: 3),
                      child: Text(
                        widget.device.group,
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                        style: const TextStyle(
                          color: Colors.white,
                          fontSize: 10,
                          fontWeight: FontWeight.w500,
                        ),
                      ),
                    ),
                  ),
                ),
            ],
          ),
        );
      },
    );
  }

  @override
  Widget build(BuildContext context) {
    final theme = LuluTheme.of(context);
    final error = Theme.of(context).colorScheme.error;
    final mobile = widget.mobile;
    final online = widget.status == HostStatus.online;
    final offline = widget.status == HostStatus.offline ||
        widget.status == HostStatus.unreachable;
    final busy = widget.busy || widget.connecting || widget.waking;
    final canWake = widget.onWake != null && widget.status != null && !online;
    final statusDetail = widget.statusDetail;

    final primary = FilledButton(
      onPressed: busy ? null : (canWake ? widget.onWake : widget.onConnect),
      style: FilledButton.styleFrom(
        minimumSize: Size(0, mobile ? 44 : 38),
        shape: mobile ? const StadiumBorder() : null,
        textStyle:
            TextStyle(fontSize: mobile ? 15 : 13, fontWeight: FontWeight.w600),
        tapTargetSize: mobile
            ? MaterialTapTargetSize.padded
            : MaterialTapTargetSize.shrinkWrap,
      ),
      child: Row(
          mainAxisAlignment: MainAxisAlignment.center,
          mainAxisSize: MainAxisSize.min,
          children: [
            if (widget.connecting || widget.waking) ...[
              SizedBox.square(
                  dimension: 14,
                  child: CircularProgressIndicator(
                      strokeWidth: 2, color: theme.accent)),
              const SizedBox(width: 8),
            ],
            Flexible(
                child: Text(
                    widget.waking
                        ? '等待开机…'
                        : widget.connecting
                            ? '连接中…'
                            : canWake
                                ? '开机'
                                : widget.connectLabel ??
                                    (widget.device.paired ? '进入桌面' : '首次连接'),
                    textAlign: TextAlign.center)),
          ]),
    );
    final actions = widget.onPower != null ||
        widget.onTransfer != null ||
        widget.onEdit != null ||
        widget.onDelete != null ||
        widget.onAndroidHelp != null;

    final radius = mobile ? 16.0 : 14.0;
    return MouseRegion(
      onEnter: mobile ? null : (_) => setState(() => _hovered = true),
      onExit: mobile ? null : (_) => setState(() => _hovered = false),
      child: AnimatedContainer(
        duration: const Duration(milliseconds: 150),
        decoration: BoxDecoration(
          color: theme.card,
          borderRadius: BorderRadius.circular(radius),
          border: Border.all(
              color: _hovered && !mobile ? theme.hoverBorder : theme.border),
          boxShadow: theme.cardShadow,
        ),
        clipBehavior: Clip.antiAlias,
        child:
            Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
          _buildPreviewBanner(
            theme,
            online: online,
            mobile: mobile,
            actions: actions,
            busy: busy,
            error: error,
          ),
          Padding(
            padding: EdgeInsets.fromLTRB(
                mobile ? 14 : 16, 12, mobile ? 14 : 16, mobile ? 14 : 16),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                Row(children: [
                  Expanded(
                    child: Text(
                      widget.device.displayName,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(
                        color: offline ? theme.muted : null,
                        fontSize: mobile ? 16 : 15,
                        fontWeight: FontWeight.w600,
                      ),
                    ),
                  ),
                  if (widget.device.paired) ...[
                    const SizedBox(width: 6),
                    Tooltip(
                      message: '已配对',
                      child: Icon(
                        Icons.verified_outlined,
                        size: 15,
                        color: online ? theme.success : theme.muted,
                      ),
                    ),
                  ],
                ]),
                const SizedBox(height: 4),
                Text(
                  _address,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: LuluTheme.mono
                      .copyWith(color: theme.muted, fontSize: 12),
                ),
                if (statusDetail != null && statusDetail.isNotEmpty) ...[
                  const SizedBox(height: 5),
                  Text(
                    statusDetail,
                    maxLines: 2,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(color: theme.muted, fontSize: 12),
                  ),
                ],
                const SizedBox(height: 14),
                if (!mobile && widget.onDisconnect != null)
                  Row(children: [
                    Expanded(child: primary),
                    const SizedBox(width: 10),
                    Expanded(
                        child: OutlinedButton(
                      onPressed: busy ? null : widget.onDisconnect,
                      style: OutlinedButton.styleFrom(
                          minimumSize: const Size(0, 38),
                          tapTargetSize: MaterialTapTargetSize.shrinkWrap),
                      child: const Text('断开连接', textAlign: TextAlign.center),
                    )),
                  ])
                else
                  primary,
                if (canWake && !widget.waking)
                  TextButton(
                    onPressed: busy ? null : widget.onConnect,
                    child: const Text('直接尝试连接'),
                  ),
              ],
            ),
          ),
        ]),
      ),
    );
  }
}
