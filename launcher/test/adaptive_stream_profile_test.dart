// SPDX-License-Identifier: GPL-3.0-only

import 'package:flutter_test/flutter_test.dart';
import 'package:lulu_remote/models/quality_preset.dart';
import 'package:lulu_remote/services/adaptive_stream_profile.dart';

void main() {
  test('keeps full preferred preset on low-latency LAN or direct P2P (<45ms)', () {
    final res = AdaptiveStreamProfile.adapt(
      preferred: QualityPreset.ultra4k,
      measuredRtt: const Duration(milliseconds: 12),
    );
    expect(res.adapted, isFalse);
    expect(res.effectivePreset.width, 3840);
    expect(res.effectivePreset.bitrateKbps, QualityPreset.ultra4k.bitrateKbps);
    expect(res.reason, isNull);
  });

  test('caps bitrate moderately on 45-119ms remote direct paths', () {
    final res = AdaptiveStreamProfile.adapt(
      preferred: QualityPreset.office1080,
      measuredRtt: const Duration(milliseconds: 78),
    );
    expect(res.adapted, isTrue);
    expect(res.effectivePreset.width, 1920);
    expect(res.effectivePreset.bitrateKbps, lessThanOrEqualTo(8000));
  });

  test('drops to 720p30 2.5Mbps anti-bufferbloat profile on >=240ms DERP relays', () {
    final res = AdaptiveStreamProfile.adapt(
      preferred: QualityPreset.office1080,
      measuredRtt: const Duration(milliseconds: 312),
    );
    expect(res.adapted, isTrue);
    expect(res.effectivePreset.width, 1280);
    expect(res.effectivePreset.height, 720);
    expect(res.effectivePreset.fps, 30);
    expect(res.effectivePreset.bitrateKbps, 2500);
    expect(res.reason, contains('312ms'));
  });

  test('respects explicit manual preset override even on high RTT', () {
    final res = AdaptiveStreamProfile.adapt(
      preferred: QualityPreset.hd1440,
      measuredRtt: const Duration(milliseconds: 350),
      forcePreferred: true,
    );
    expect(res.adapted, isFalse);
    expect(res.effectivePreset.id, QualityPreset.hd1440.id);
  });
}
