// SPDX-License-Identifier: GPL-3.0-only

import 'package:flutter/material.dart';

import '../app.dart';
import '../services/windows_capsule_controller.dart';

/// Compact translucent top collaboration capsule shown while Moonlight Qt
/// streams on Windows (Option A). Never steals focus and collapses to a tiny pill.
class WindowsSessionCapsule extends StatelessWidget {
  const WindowsSessionCapsule({
    super.key,
    required this.state,
    required this.onToggleCompact,
    required this.onTogglePrivacy,
    required this.onAdaptiveResolution,
    required this.onOpenFiles,
    required this.onSyncClipboard,
    required this.onSendSas,
    required this.onLockHost,
    required this.onRestoreMainWindow,
  });

  final WindowsCapsuleState state;
  final VoidCallback onToggleCompact;
  final VoidCallback onTogglePrivacy;
  final VoidCallback onAdaptiveResolution;
  final VoidCallback onOpenFiles;
  final VoidCallback onSyncClipboard;
  final VoidCallback onSendSas;
  final VoidCallback onLockHost;
  final VoidCallback onRestoreMainWindow;

  @override
  Widget build(BuildContext context) {
    final deviceName = state.activeDevice?.displayName ?? '远程电脑';
    final cpuBadge =
        state.hostCpuPercent >= 0 ? ' · CPU ${state.hostCpuPercent}%' : '';

    return Material(
      color: const Color(0xF0151C26),
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
        decoration: BoxDecoration(
          border: Border.all(color: Colors.white.withOpacity(.18)),
          borderRadius: BorderRadius.circular(14),
        ),
        child: Row(
          children: [
            Container(
              width: 8,
              height: 8,
              decoration: const BoxDecoration(
                color: Color(0xFF22C55E),
                shape: BoxShape.circle,
              ),
            ),
            const SizedBox(width: 8),
            Expanded(
              child: Text(
                state.statusHint ?? '$deviceName$cpuBadge',
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: LuluTheme.mono.copyWith(
                  color: Colors.white,
                  fontSize: 12,
                  fontWeight: FontWeight.w600,
                ),
              ),
            ),
            if (!state.compact) ...[
              _pillButton(
                tooltip: state.privacyActive ? '关闭防窥屏' : '开启防窥屏',
                icon: state.privacyActive
                    ? Icons.visibility_off
                    : Icons.visibility_off_outlined,
                active: state.privacyActive,
                onTap: state.hasControlCode ? onTogglePrivacy : null,
              ),
              _pillButton(
                tooltip: '自适应分辨率',
                icon: Icons.aspect_ratio,
                onTap: state.hasControlCode ? onAdaptiveResolution : null,
              ),
              _pillButton(
                tooltip: '双向文件浏览',
                icon: Icons.folder_copy_outlined,
                onTap: onOpenFiles,
              ),
              _pillButton(
                tooltip: '同步剪贴板',
                icon: Icons.content_paste_go_outlined,
                onTap: state.hasControlCode ? onSyncClipboard : null,
              ),
              _pillButton(
                tooltip: '发送 Ctrl+Alt+Del (SAS)',
                icon: Icons.security_outlined,
                onTap: state.hasControlCode ? onSendSas : null,
              ),
              _pillButton(
                tooltip: '立即锁屏被控电脑',
                icon: Icons.lock_outline,
                onTap: state.hasControlCode ? onLockHost : null,
              ),
            ],
            _pillButton(
              tooltip: state.compact ? '展开协作条' : '收起协作条',
              icon: state.compact ? Icons.chevron_right : Icons.chevron_left,
              onTap: onToggleCompact,
            ),
            _pillButton(
              tooltip: '返回主窗口',
              icon: Icons.open_in_full,
              onTap: onRestoreMainWindow,
            ),
          ],
        ),
      ),
    );
  }

  Widget _pillButton({
    required String tooltip,
    required IconData icon,
    required VoidCallback? onTap,
    bool active = false,
  }) =>
      Tooltip(
        message: tooltip,
        child: InkWell(
          borderRadius: BorderRadius.circular(8),
          onTap: onTap,
          child: Container(
            margin: const EdgeInsets.only(left: 4),
            padding: const EdgeInsets.all(6),
            decoration: BoxDecoration(
              color: active
                  ? const Color(0xFF2E7ADB)
                  : Colors.white.withOpacity(onTap == null ? .04 : .10),
              borderRadius: BorderRadius.circular(8),
            ),
            child: Icon(
              icon,
              size: 16,
              color: onTap == null ? Colors.white38 : Colors.white,
            ),
          ),
        ),
      );
}
