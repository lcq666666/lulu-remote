// SPDX-License-Identifier: GPL-3.0-only

import 'dart:io';

import 'package:flutter/material.dart';

import '../app.dart';
import '../models/device.dart';
import '../services/device_catalog_presenter.dart';
import '../services/mesh_status_service.dart';
import 'mobile_device_tile.dart';

enum _QuickListTab { recent, favorites }

/// UU Remote-inspired "远程协助 / 快速连接" tab for Android:
/// Centered input card for instant IP/address dial + 最近连接 / 收藏设备 switcher.
class QuickConnectTab extends StatefulWidget {
  const QuickConnectTab({
    super.key,
    required this.devices,
    required this.statuses,
    required this.responseTimes,
    required this.previews,
    required this.connectingId,
    required this.onQuickConnect,
    required this.onOpenDevice,
  });

  final List<Device> devices;
  final Map<String, HostStatus> statuses;
  final Map<String, Duration> responseTimes;
  final Map<String, File> previews;
  final String? connectingId;
  final ValueChanged<QuickConnectTarget> onQuickConnect;
  final ValueChanged<Device> onOpenDevice;

  @override
  State<QuickConnectTab> createState() => _QuickConnectTabState();
}

class _QuickConnectTabState extends State<QuickConnectTab> {
  final _controller = TextEditingController();
  _QuickListTab _listTab = _QuickListTab.recent;
  String? _errorText;

  @override
  void dispose() {
    _controller.dispose();
    super.dispose();
  }

  void _submit() {
    final parsed = DeviceCatalogPresenter.parseQuickConnectInput(_controller.text);
    if (parsed == null) {
      setState(() => _errorText = '请输入有效的电脑 IP 或组网地址（例如 100.65.15.92）');
      return;
    }
    setState(() => _errorText = null);
    FocusScope.of(context).unfocus();
    widget.onQuickConnect(parsed);
  }

  @override
  Widget build(BuildContext context) {
    final theme = LuluTheme.of(context);
    final hasInput = _controller.text.trim().isNotEmpty;
    final items = _listTab == _QuickListTab.recent
        ? DeviceCatalogPresenter.recentDevices(widget.devices)
        : DeviceCatalogPresenter.favoriteDevices(widget.devices);

    return SafeArea(
      top: false,
      bottom: false,
      child: ListView(
        key: const PageStorageKey('quick_connect'),
        padding: const EdgeInsets.fromLTRB(16, 12, 16, 24),
        children: [
          Card(
            shape: RoundedRectangleBorder(
              borderRadius: BorderRadius.circular(18),
              side: BorderSide(color: theme.border),
            ),
            child: Padding(
              padding: const EdgeInsets.fromLTRB(20, 22, 20, 18),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  const Text(
                    '远控伙伴设备',
                    style: TextStyle(fontSize: 18, fontWeight: FontWeight.w700),
                  ),
                  const SizedBox(height: 6),
                  Text(
                    '输入对方电脑的局域网或 Tailscale 组网地址，快速发起远控或首次配对',
                    style: TextStyle(fontSize: 13, color: theme.muted, height: 1.4),
                  ),
                  const SizedBox(height: 18),
                  const Text(
                    '伙伴的电脑地址',
                    style: TextStyle(fontSize: 13.5, fontWeight: FontWeight.w600),
                  ),
                  const SizedBox(height: 8),
                  TextField(
                    controller: _controller,
                    keyboardType: TextInputType.url,
                    textInputAction: TextInputAction.go,
                    onChanged: (_) => setState(() {
                      if (_errorText != null) _errorText = null;
                    }),
                    onSubmitted: (_) => _submit(),
                    decoration: InputDecoration(
                      hintText: '例如 100.65.15.92 或 192.168.1.20',
                      errorText: _errorText,
                      filled: true,
                      fillColor: theme.background,
                      contentPadding: const EdgeInsets.symmetric(
                        horizontal: 14,
                        vertical: 14,
                      ),
                      border: OutlineInputBorder(
                        borderRadius: BorderRadius.circular(12),
                        borderSide: BorderSide.none,
                      ),
                      suffixIcon: hasInput
                          ? IconButton(
                              tooltip: '清空',
                              icon: const Icon(Icons.close, size: 18),
                              onPressed: () {
                                _controller.clear();
                                setState(() => _errorText = null);
                              },
                            )
                          : null,
                    ),
                  ),
                  const SizedBox(height: 16),
                  FilledButton(
                    onPressed: hasInput && widget.connectingId == null
                        ? _submit
                        : null,
                    style: FilledButton.styleFrom(
                      minimumSize: const Size.fromHeight(48),
                      shape: RoundedRectangleBorder(
                        borderRadius: BorderRadius.circular(12),
                      ),
                      textStyle: const TextStyle(
                        fontSize: 15.5,
                        fontWeight: FontWeight.w600,
                      ),
                    ),
                    child: const Text('开始远控'),
                  ),
                  const SizedBox(height: 16),
                  Row(
                    mainAxisAlignment: MainAxisAlignment.center,
                    children: [
                      _switcherLink(
                        label: '最近连接',
                        active: _listTab == _QuickListTab.recent,
                        theme: theme,
                        onTap: () =>
                            setState(() => _listTab = _QuickListTab.recent),
                      ),
                      Container(
                        width: 1,
                        height: 14,
                        margin: const EdgeInsets.symmetric(horizontal: 22),
                        color: theme.divider,
                      ),
                      _switcherLink(
                        label: '收藏设备',
                        active: _listTab == _QuickListTab.favorites,
                        theme: theme,
                        onTap: () =>
                            setState(() => _listTab = _QuickListTab.favorites),
                      ),
                    ],
                  ),
                ],
              ),
            ),
          ),
          const SizedBox(height: 18),
          if (items.isEmpty)
            Padding(
              padding: const EdgeInsets.symmetric(vertical: 28),
              child: Center(
                child: Text(
                  _listTab == _QuickListTab.recent
                      ? '还没有最近连接记录'
                      : '还没有收藏设备，可在设备详情页点击右上角星标收藏',
                  textAlign: TextAlign.center,
                  style: TextStyle(fontSize: 13, color: theme.muted),
                ),
              ),
            )
          else ...[
            for (final device in items) ...[
              MobileDeviceTile(
                device: device,
                status: widget.statuses[device.id],
                responseTime: widget.responseTimes[device.id],
                previewFile: widget.previews[device.id],
                connecting: widget.connectingId == device.id,
                onTap: () => widget.onOpenDevice(device),
              ),
              const SizedBox(height: 10),
            ],
          ],
        ],
      ),
    );
  }

  Widget _switcherLink({
    required String label,
    required bool active,
    required LuluTheme theme,
    required VoidCallback onTap,
  }) =>
      InkWell(
        onTap: onTap,
        borderRadius: BorderRadius.circular(8),
        child: Padding(
          padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
          child: Text(
            label,
            style: TextStyle(
              fontSize: 13.5,
              fontWeight: active ? FontWeight.w600 : FontWeight.w500,
              color: active ? theme.accent : theme.muted,
            ),
          ),
        ),
      );
}
