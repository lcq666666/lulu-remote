// SPDX-License-Identifier: GPL-3.0-only

import 'dart:math';

import '../models/quality_preset.dart';

class AdaptiveStreamDecision {
  const AdaptiveStreamDecision({
    required this.effectivePreset,
    required this.adapted,
    this.reason,
  });

  final QualityPreset effectivePreset;
  final bool adapted;
  final String? reason;
}

/// Anti-bufferbloat stream profile scheduler.
///
/// Pushing 15-25 Mbps / 60fps into a cross-border TCP-encapsulated DERP relay
/// (e.g. 250-350ms RTT) saturates the relay socket queue and causes latency to
/// snowball to 600-2000ms+ with slow first-frame startup and disconnects.
/// Capping resolution/FPS/bitrate cleanly to match measured RTT keeps latency
/// flat near baseline while preserving the user's saved preferred preset.
class AdaptiveStreamProfile {
  static AdaptiveStreamDecision adapt({
    required QualityPreset preferred,
    required Duration? measuredRtt,
    bool forcePreferred = false,
  }) {
    if (forcePreferred || measuredRtt == null) {
      return AdaptiveStreamDecision(
        effectivePreset: preferred,
        adapted: false,
      );
    }

    final rttMs = measuredRtt.inMilliseconds;
    if (rttMs < 45) {
      return AdaptiveStreamDecision(
        effectivePreset: preferred,
        adapted: false,
      );
    }

    if (rttMs < 120) {
      final capW = min(preferred.width, 1920);
      final capH = min(preferred.height, 1080);
      final capBitrate = min(preferred.bitrateKbps, 8000);
      final changed = capW != preferred.width ||
          capH != preferred.height ||
          capBitrate != preferred.bitrateKbps;
      if (!changed) {
        return AdaptiveStreamDecision(
          effectivePreset: preferred,
          adapted: false,
        );
      }
      return AdaptiveStreamDecision(
        effectivePreset: QualityPreset(
          id: capW <= 1280 ? 'smooth720' : 'office1080',
          label: preferred.label,
          width: capW,
          height: capH,
          fps: min(preferred.fps, 60),
          bitrateKbps: capBitrate,
          codec: preferred.codec,
        ),
        adapted: true,
        reason:
            '当前链路延迟 ${rttMs}ms，已自动限速至 ${(capBitrate / 1000).toStringAsFixed(1)} Mbps 以保持低延迟。',
      );
    }

    if (rttMs < 240) {
      final capW = min(preferred.width, 1280);
      final capH = min(preferred.height, 720);
      final capFps = min(preferred.fps, 30);
      final capBitrate = min(preferred.bitrateKbps, 4500);
      final changed = capW != preferred.width ||
          capH != preferred.height ||
          capFps != preferred.fps ||
          capBitrate != preferred.bitrateKbps;
      if (!changed) {
        return AdaptiveStreamDecision(
          effectivePreset: preferred,
          adapted: false,
        );
      }
      return AdaptiveStreamDecision(
        effectivePreset: QualityPreset(
          id: 'smooth720',
          label: '720p 防堵车',
          width: capW,
          height: capH,
          fps: capFps,
          bitrateKbps: capBitrate,
          codec: preferred.codec,
        ),
        adapted: true,
        reason:
            '检测到中继/波动链路（${rttMs}ms），已自动启用 720p30 防堵车档位（4.5 Mbps）。',
      );
    }

    // High-latency cross-border DERP relay (>= 240ms): aggressively cap bitrate
    // & FPS so TCP relay queue never snowballs into 1000-2000ms bufferbloat.
    final capW = min(preferred.width, 1280);
    final capH = min(preferred.height, 720);
    final capFps = min(preferred.fps, 30);
    final capBitrate = min(preferred.bitrateKbps, 2500);
    return AdaptiveStreamDecision(
      effectivePreset: QualityPreset(
        id: 'smooth720',
        label: '720p 低拥塞',
        width: capW,
        height: capH,
        fps: capFps,
        bitrateKbps: capBitrate,
        codec: preferred.codec,
      ),
      adapted: true,
      reason:
          '检测到高延迟中继（${rttMs}ms），已自动切换低拥塞模式（720p30 · 2.5 Mbps）加速首帧并防爆延迟。',
    );
  }
}
