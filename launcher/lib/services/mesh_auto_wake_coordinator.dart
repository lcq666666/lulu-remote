// SPDX-License-Identifier: GPL-3.0-only

import 'dart:async';
import 'dart:io';

import 'builtin_mesh_service.dart';

enum MeshWakeOutcome {
  skipped,
  ready,
  needsLogin,
  failed,
}

class MeshWakeResult {
  const MeshWakeResult({
    required this.outcome,
    this.didWake = false,
    this.message,
  });

  final MeshWakeOutcome outcome;
  final bool didWake;
  final String? message;

  bool get canProceed =>
      outcome == MeshWakeOutcome.skipped || outcome == MeshWakeOutcome.ready;
}

/// Automatically wakes the embedded Android Tailscale/Headscale `:mesh` process
/// before dialing a `100.64.0.0/10` CGNAT host so background process sleep does
/// not cause intermittent first-attempt connection failures.
class MeshAutoWakeCoordinator {
  MeshAutoWakeCoordinator({
    BuiltInMeshService? meshService,
    Future<BuiltInMeshStatus> Function()? readStatus,
    Future<BuiltInMeshStatus> Function()? triggerConnect,
    bool? isAndroidOverride,
    this.pollInterval = const Duration(milliseconds: 300),
    this.timeout = const Duration(seconds: 5),
  })  : _readStatus = readStatus ?? (meshService ?? BuiltInMeshService()).status,
        _triggerConnect = triggerConnect ??
            (() => (meshService ?? BuiltInMeshService()).connect()),
        _isAndroidOverride = isAndroidOverride;

  final Future<BuiltInMeshStatus> Function() _readStatus;
  final Future<BuiltInMeshStatus> Function() _triggerConnect;
  final bool? _isAndroidOverride;
  final Duration pollInterval;
  final Duration timeout;

  bool get _isAndroid => _isAndroidOverride ?? Platform.isAndroid;

  /// Returns true when [raw] is an IPv4 address in RFC 6598 `100.64.0.0/10`
  /// (Tailscale / Headscale CGNAT overlay range).
  static bool isTailscaleCgnatAddress(String raw) {
    final trimmed = raw.trim();
    final parts = trimmed.split('.');
    if (parts.length != 4) return false;
    final octets = <int>[];
    for (final p in parts) {
      final v = int.tryParse(p);
      if (v == null || v < 0 || v > 255) return false;
      octets.add(v);
    }
    return octets[0] == 100 && octets[1] >= 64 && octets[1] <= 127;
  }

  Future<MeshWakeResult> ensureReadyFor(
    String targetAddress, {
    void Function(String stage)? onStage,
  }) async {
    if (!_isAndroid || !isTailscaleCgnatAddress(targetAddress)) {
      return const MeshWakeResult(outcome: MeshWakeOutcome.skipped);
    }

    BuiltInMeshStatus current;
    try {
      current = await _readStatus();
    } on Object {
      return const MeshWakeResult(outcome: MeshWakeOutcome.skipped);
    }

    if (!current.available) {
      return const MeshWakeResult(outcome: MeshWakeOutcome.skipped);
    }
    if (current.isConnected) {
      return const MeshWakeResult(outcome: MeshWakeOutcome.ready);
    }
    if (current.needsLogin) {
      return const MeshWakeResult(
        outcome: MeshWakeOutcome.needsLogin,
        message: '内置组网尚未登录授权，请先前往「我的 → 内置组网」完成登录。',
      );
    }

    onStage?.call('正在唤醒内置组网通道…');
    if (!current.isStarting) {
      try {
        current = await _triggerConnect();
      } on Object catch (e) {
        return MeshWakeResult(
          outcome: MeshWakeOutcome.failed,
          message: '内置组网拉起失败：$e',
        );
      }
      if (current.isConnected) {
        return const MeshWakeResult(
          outcome: MeshWakeOutcome.ready,
          didWake: true,
        );
      }
      if (current.needsLogin) {
        return const MeshWakeResult(
          outcome: MeshWakeOutcome.needsLogin,
          message: '内置组网尚未登录授权，请先前往「我的 → 内置组网」完成登录。',
        );
      }
    }

    final deadline = DateTime.now().add(timeout);
    while (DateTime.now().isBefore(deadline)) {
      if (pollInterval > Duration.zero) {
        await Future<void>.delayed(pollInterval);
      }
      try {
        current = await _readStatus();
      } on Object {
        continue;
      }
      if (current.isConnected) {
        return const MeshWakeResult(
          outcome: MeshWakeOutcome.ready,
          didWake: true,
        );
      }
      if (current.needsLogin) {
        return const MeshWakeResult(
          outcome: MeshWakeOutcome.needsLogin,
          message: '内置组网尚未登录授权，请先前往「我的 → 内置组网」完成登录。',
        );
      }
    }

    return MeshWakeResult(
      outcome: MeshWakeOutcome.failed,
      message: current.error ?? '内置组网唤醒超时，请检查「我的 → 内置组网」状态后重试。',
    );
  }
}
