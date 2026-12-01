// SPDX-License-Identifier: GPL-3.0-only

import 'package:flutter_test/flutter_test.dart';
import 'package:lulu_remote/models/quality_preset.dart';
import 'package:lulu_remote/services/stream_profile_store.dart';
import 'package:shared_preferences/shared_preferences.dart';

void main() {
  group('QualityPreset & StreamProfileStore', () {
    test('includes four built-in clarity tiers with valid CLI args', () {
      expect(
        QualityPreset.all.map((p) => p.id).toList(),
        ['smooth720', 'office1080', 'hd1440', 'ultra4k'],
      );
      expect(QualityPreset.ultra4k.resolution, '3840x2160');
      expect(QualityPreset.office1080.cliArgs, [
        '--resolution',
        '1920x1080',
        '--fps',
        '60',
        '--bitrate',
        '15000',
      ]);

      final hevc = QualityPreset.hd1440.withCodec(VideoCodecPreference.hevc);
      expect(hevc.cliArgs, containsAllInOrder(['--video-codec', 'hevc']));
      expect(hevc.summary, contains('H.265'));
    });

    test('clamps custom resolution to even bounds, fps and bitrate', () {
      final custom = QualityPreset.custom(
        width: 1921,
        height: 1081,
        fps: 240,
        bitrateKbps: 500000,
        codec: VideoCodecPreference.av1,
      );
      expect(custom.isCustom, isTrue);
      expect(custom.width, 1920);
      expect(custom.height, 1080);
      expect(custom.fps, QualityPreset.maxFps);
      expect(custom.bitrateKbps, QualityPreset.maxBitrateKbps);
      expect(custom.codec, VideoCodecPreference.av1);

      final tooSmall = QualityPreset.custom(
        width: 200,
        height: 100,
        fps: 10,
        bitrateKbps: 500,
      );
      expect(tooSmall.width, QualityPreset.minWidth);
      expect(tooSmall.height, QualityPreset.minHeight);
      expect(tooSmall.fps, QualityPreset.minFps);
      expect(tooSmall.bitrateKbps, QualityPreset.minBitrateKbps);
    });

    test('persists and restores profiles via StreamProfileStore', () async {
      SharedPreferences.setMockInitialValues({});
      final store = StreamProfileStore();
      expect((await store.load()).id, QualityPreset.office1080.id);

      final saved = QualityPreset.custom(
        width: 2560,
        height: 1600,
        fps: 120,
        bitrateKbps: 45000,
        codec: VideoCodecPreference.hevc,
      );
      await store.save(saved);
      final restored = await store.load();
      expect(restored.isCustom, isTrue);
      expect(restored.width, 2560);
      expect(restored.height, 1600);
      expect(restored.fps, 120);
      expect(restored.bitrateKbps, 45000);
      expect(restored.codec, VideoCodecPreference.hevc);
    });

    test('falls back to office1080 on corrupt stored JSON', () async {
      SharedPreferences.setMockInitialValues({
        'lulu_stream_profile_v1': '{invalid-json',
      });
      final loaded = await StreamProfileStore().load();
      expect(loaded.id, QualityPreset.office1080.id);
    });
  });
}
