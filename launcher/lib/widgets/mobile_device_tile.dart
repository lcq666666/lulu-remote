// SPDX-License-Identifier: GPL-3.0-only

import 'dart:io';

import 'package:flutter/material.dart';

import '../app.dart';
import '../models/device.dart';
import '../services/mesh_status_service.dart';
import 'lulu_ui.dart';

/// Compact horizontal device row inspired by UU Remote's "可控设备" list:
/// Left 16:9 thumbnail with status pill, right device title + Windows badge + chevron.
class MobileDeviceTile extends StatelessWidget {
  const MobileDeviceTile({
    super.key,
    required this.device,
    required this.status,
    required this.onTap,
    this.previewFile,
    this.responseTime,
    this.connecting = false,
  });

  final Device device;
  final HostStatus? status;
  final File? previewFile;
  final Duration? responseTime;
  final bool connecting;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    final theme = LuluTheme.of(context);
    final online = status == HostStatus.online;
    final gradient = theme.previewGradient(online: online);

    Widget thumbPlaceholder() => DecoratedBox(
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
              size: 22,
              color: Colors.white.withOpacity(.82),
            ),
          ),
        );

    return Material(
      color: theme.card,
      borderRadius: BorderRadius.circular(14),
      clipBehavior: Clip.antiAlias,
      child: InkWell(
        onTap: onTap,
        child: Container(
          decoration: BoxDecoration(
            border: Border.all(color: theme.border),
            borderRadius: BorderRadius.circular(14),
          ),
          child: Row(
            children: [
              SizedBox(
                width: 118,
                height: 70,
                child: Stack(
                  fit: StackFit.expand,
                  children: [
                    if (previewFile != null)
                      Image.file(
                        previewFile!,
                        fit: BoxFit.cover,
                        errorBuilder: (_, __, ___) => thumbPlaceholder(),
                      )
                    else
                      thumbPlaceholder(),
                    if (online)
                      Positioned(
                        left: 6,
                        top: 6,
                        child: DecoratedBox(
                          decoration: BoxDecoration(
                            color: Colors.black.withOpacity(.55),
                            borderRadius: BorderRadius.circular(12),
                          ),
                          child: Padding(
                            padding: const EdgeInsets.symmetric(
                              horizontal: 6,
                              vertical: 2,
                            ),
                            child: Row(
                              mainAxisSize: MainAxisSize.min,
                              children: [
                                LuluStatusDot(
                                  color: theme.online,
                                  glow: true,
                                  size: 6,
                                ),
                                const SizedBox(width: 4),
                                const Text(
                                  '在线',
                                  style: TextStyle(
                                    color: Colors.white,
                                    fontSize: 10,
                                    fontWeight: FontWeight.w500,
                                  ),
                                ),
                              ],
                            ),
                          ),
                        ),
                      ),
                  ],
                ),
              ),
              Expanded(
                child: Padding(
                  padding: const EdgeInsets.symmetric(
                    horizontal: 14,
                    vertical: 10,
                  ),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Row(
                        children: [
                          Expanded(
                            child: Text(
                              device.displayName,
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                              style: TextStyle(
                                fontSize: 15.5,
                                fontWeight: FontWeight.w600,
                                color: online ? theme.text : theme.muted,
                              ),
                            ),
                          ),
                          if (device.favorite)
                            Padding(
                              padding: const EdgeInsets.only(left: 4),
                              child: Icon(
                                Icons.star_rounded,
                                size: 15,
                                color: theme.warning,
                              ),
                            ),
                        ],
                      ),
                      const SizedBox(height: 6),
                      Row(
                        children: [
                          Container(
                            width: 18,
                            height: 18,
                            decoration: BoxDecoration(
                              color: online
                                  ? theme.accent.withOpacity(.14)
                                  : theme.muted.withOpacity(.14),
                              borderRadius: BorderRadius.circular(4),
                            ),
                            child: Icon(
                              Icons.window_rounded,
                              size: 12,
                              color: online ? theme.accent : theme.muted,
                            ),
                          ),
                          const SizedBox(width: 6),
                          Flexible(
                            child: Text(
                              connecting
                                  ? '正在连接…'
                                  : online && responseTime != null
                                      ? '${responseTime!.inMilliseconds} ms · ${device.network.label}'
                                      : device.paired
                                          ? device.network.label
                                          : '首次使用需配对',
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                              style: TextStyle(
                                fontSize: 12,
                                color: connecting ? theme.accent : theme.muted,
                              ),
                            ),
                          ),
                        ],
                      ),
                    ],
                  ),
                ),
              ),
              Padding(
                padding: const EdgeInsets.only(right: 12),
                child: connecting
                    ? SizedBox.square(
                        dimension: 16,
                        child: CircularProgressIndicator(
                          strokeWidth: 2,
                          color: theme.accent,
                        ),
                      )
                    : Icon(
                        Icons.chevron_right_rounded,
                        size: 20,
                        color: theme.muted,
                      ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}
