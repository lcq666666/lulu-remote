// SPDX-License-Identifier: GPL-3.0-only

/// Video codec preference negotiated with Sunshine and MediaCodec / Moonlight.
enum VideoCodecPreference {
  auto,
  hevc,
  h264,
  av1;

  String get label => switch (this) {
        VideoCodecPreference.auto => '自动',
        VideoCodecPreference.hevc => 'H.265',
        VideoCodecPreference.h264 => 'H.264',
        VideoCodecPreference.av1 => 'AV1',
      };

  String get moonlightCliValue => switch (this) {
        VideoCodecPreference.auto => 'auto',
        VideoCodecPreference.hevc => 'hevc',
        VideoCodecPreference.h264 => 'h264',
        VideoCodecPreference.av1 => 'av1',
      };

  static VideoCodecPreference fromName(String? raw) =>
      VideoCodecPreference.values.firstWhere(
        (value) => value.name == raw,
        orElse: () => VideoCodecPreference.auto,
      );
}

/// Stream clarity & encoding profile.
///
/// Mapped to moonlight-qt CLI flags on Windows and passed directly to the
/// built-in single-APK moonlight-common-c engine on Android.
class QualityPreset {
  const QualityPreset({
    required this.id,
    required this.label,
    required this.width,
    required this.height,
    required this.fps,
    required this.bitrateKbps,
    this.codec = VideoCodecPreference.auto,
    this.isCustom = false,
  });

  /// Creates a validated custom profile with even dimensions and safe bounds.
  factory QualityPreset.custom({
    required int width,
    required int height,
    required int fps,
    required int bitrateKbps,
    VideoCodecPreference codec = VideoCodecPreference.auto,
    String label = '自定义',
  }) {
    final safeW = _evenClamp(width, minWidth, maxWidth);
    final safeH = _evenClamp(height, minHeight, maxHeight);
    final safeFps = fps.clamp(minFps, maxFps);
    final safeBitrate = bitrateKbps.clamp(minBitrateKbps, maxBitrateKbps);
    return QualityPreset(
      id: customId,
      label: label,
      width: safeW,
      height: safeH,
      fps: safeFps,
      bitrateKbps: safeBitrate,
      codec: codec,
      isCustom: true,
    );
  }

  factory QualityPreset.fromJson(Map<String, dynamic> json) {
    final id = json['id'] as String? ?? office1080.id;
    final codec = VideoCodecPreference.fromName(json['codec'] as String?);
    final rawFps = (json['fps'] as num?)?.toInt();
    final rawBitrate = (json['bitrateKbps'] as num?)?.toInt();
    final rawWidth = (json['width'] as num?)?.toInt();
    final rawHeight = (json['height'] as num?)?.toInt();

    if (id == customId || (json['isCustom'] as bool? ?? false)) {
      return QualityPreset.custom(
        width: rawWidth ?? office1080.width,
        height: rawHeight ?? office1080.height,
        fps: rawFps ?? office1080.fps,
        bitrateKbps: rawBitrate ?? office1080.bitrateKbps,
        codec: codec,
        label: (json['label'] as String?)?.trim().isNotEmpty == true
            ? (json['label'] as String).trim()
            : '自定义',
      );
    }

    final base = byId(id) ?? office1080;
    return base.copyWith(
      fps: rawFps?.clamp(minFps, maxFps),
      bitrateKbps: rawBitrate?.clamp(minBitrateKbps, maxBitrateKbps),
      codec: codec,
    );
  }

  static const customId = 'custom';
  static const minWidth = 640;
  static const maxWidth = 3840;
  static const minHeight = 360;
  static const maxHeight = 2160;
  static const minFps = 30;
  static const maxFps = 144;
  static const minBitrateKbps = 2000;
  static const maxBitrateKbps = 150000;
  static const supportedFps = [30, 60, 75, 90, 120, 144];

  final String id;
  final String label;
  final int width;
  final int height;
  final int fps;
  final int bitrateKbps;
  final VideoCodecPreference codec;
  final bool isCustom;

  String get resolution => '${width}x$height';

  QualityPreset copyWith({
    String? id,
    String? label,
    int? width,
    int? height,
    int? fps,
    int? bitrateKbps,
    VideoCodecPreference? codec,
    bool? isCustom,
  }) =>
      QualityPreset(
        id: id ?? this.id,
        label: label ?? this.label,
        width: width != null ? _evenClamp(width, minWidth, maxWidth) : this.width,
        height:
            height != null ? _evenClamp(height, minHeight, maxHeight) : this.height,
        fps: (fps ?? this.fps).clamp(minFps, maxFps),
        bitrateKbps:
            (bitrateKbps ?? this.bitrateKbps).clamp(minBitrateKbps, maxBitrateKbps),
        codec: codec ?? this.codec,
        isCustom: isCustom ?? this.isCustom,
      );

  QualityPreset withFps(int fps) => copyWith(fps: fps);

  QualityPreset withBitrate(int bitrateKbps) =>
      copyWith(bitrateKbps: bitrateKbps);

  QualityPreset withCodec(VideoCodecPreference codec) => copyWith(codec: codec);

  /// e.g. `办公 1080p · 60fps · 15 Mbps`
  String get summary {
    final mbps = bitrateKbps / 1000;
    final rateText =
        bitrateKbps % 1000 == 0 ? '${bitrateKbps ~/ 1000}' : mbps.toStringAsFixed(1);
    final codecSuffix =
        codec == VideoCodecPreference.auto ? '' : ' · ${codec.label}';
    return '$label · ${fps}fps · $rateText Mbps$codecSuffix';
  }

  /// moonlight-qt stream flags for this preset.
  List<String> get cliArgs => [
        '--resolution',
        resolution,
        '--fps',
        '$fps',
        '--bitrate',
        '$bitrateKbps',
        if (codec != VideoCodecPreference.auto) ...[
          '--video-codec',
          codec.moonlightCliValue,
        ],
      ];

  Map<String, dynamic> toJson() => {
        'id': id,
        'label': label,
        'width': width,
        'height': height,
        'fps': fps,
        'bitrateKbps': bitrateKbps,
        'codec': codec.name,
        'isCustom': isCustom,
      };

  static QualityPreset? byId(String id) {
    for (final preset in all) {
      if (preset.id == id) return preset;
    }
    return null;
  }

  static int _evenClamp(int value, int minValue, int maxValue) {
    final clamped = value.clamp(minValue, maxValue);
    return clamped.isEven ? clamped : (clamped - 1).clamp(minValue, maxValue);
  }

  static const smooth720 = QualityPreset(
    id: 'smooth720',
    label: '流畅 720p',
    width: 1280,
    height: 720,
    fps: 30,
    bitrateKbps: 6000,
  );

  static const office1080 = QualityPreset(
    id: 'office1080',
    label: '办公 1080p',
    width: 1920,
    height: 1080,
    fps: 60,
    bitrateKbps: 15000,
  );

  static const hd1440 = QualityPreset(
    id: 'hd1440',
    label: '超清 1440p',
    width: 2560,
    height: 1440,
    fps: 60,
    bitrateKbps: 30000,
  );

  static const ultra4k = QualityPreset(
    id: 'ultra4k',
    label: '原画 4K',
    width: 3840,
    height: 2160,
    fps: 60,
    bitrateKbps: 50000,
  );

  static const all = [smooth720, office1080, hd1440, ultra4k];
}
