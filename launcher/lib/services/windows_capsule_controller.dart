// SPDX-License-Identifier: GPL-3.0-only

import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';

import '../models/device.dart';

/// Immutable UI snapshot for the Windows top floating collaboration capsule bar.
class WindowsCapsuleState {
  const WindowsCapsuleState({
    this.activeDevice,
    this.compact = false,
    this.privacyActive = false,
    this.hasControlCode = false,
    this.hostCpuPercent = -1,
    this.statusHint,
  });

  final Device? activeDevice;
  final bool compact;
  final bool privacyActive;
  final bool hasControlCode;
  final int hostCpuPercent;
  final String? statusHint;

  bool get isActive => activeDevice != null;

  WindowsCapsuleState copyWith({
    Device? activeDevice,
    bool clearDevice = false,
    bool? compact,
    bool? privacyActive,
    bool? hasControlCode,
    int? hostCpuPercent,
    String? statusHint,
    bool clearHint = false,
  }) =>
      WindowsCapsuleState(
        activeDevice: clearDevice ? null : (activeDevice ?? this.activeDevice),
        compact: compact ?? this.compact,
        privacyActive: privacyActive ?? this.privacyActive,
        hasControlCode: hasControlCode ?? this.hasControlCode,
        hostCpuPercent: hostCpuPercent ?? this.hostCpuPercent,
        statusHint: clearHint ? null : (statusHint ?? this.statusHint),
      );
}

/// Pure-Dart testable controller managing the Windows streaming collaboration
/// capsule bar lifecycle alongside a Moonlight Qt streaming process.
class WindowsCapsuleController extends ValueNotifier<WindowsCapsuleState> {
  WindowsCapsuleController({
    Future<void> Function(bool enabled, bool compact)? applyWindowMode,
  })  : _applyWindowMode = applyWindowMode ?? _defaultApplyWindowMode,
        super(const WindowsCapsuleState());

  static const _channel = MethodChannel('lulu/host_tray');
  final Future<void> Function(bool enabled, bool compact) _applyWindowMode;

  Future<void> enterSession(
    Device device, {
    required bool hasControlCode,
  }) async {
    value = WindowsCapsuleState(
      activeDevice: device,
      compact: false,
      hasControlCode: hasControlCode,
    );
    await _applyWindowMode(true, false);
  }

  Future<void> toggleCompact() async {
    if (!value.isActive) return;
    final nextCompact = !value.compact;
    value = value.copyWith(compact: nextCompact);
    await _applyWindowMode(true, nextCompact);
  }

  void updatePrivacy(bool active) {
    if (!value.isActive) return;
    value = value.copyWith(privacyActive: active);
  }

  void updateTelemetry({required int cpuPercent}) {
    if (!value.isActive) return;
    value = value.copyWith(hostCpuPercent: cpuPercent);
  }

  void showHint(String message) {
    if (!value.isActive) return;
    value = value.copyWith(statusHint: message);
  }

  Future<void> exitSession() async {
    if (!value.isActive) return;
    value = const WindowsCapsuleState();
    await _applyWindowMode(false, false);
  }

  static Future<void> _defaultApplyWindowMode(bool enabled, bool compact) async {
    try {
      await _channel.invokeMethod<bool>('setCapsuleMode', {
        'enabled': enabled,
        'compact': compact,
      });
    } on PlatformException {
      // Ignore if runner does not support capsule mode.
    } on MissingPluginException {
      // Non-Windows or test environment.
    }
  }
}
