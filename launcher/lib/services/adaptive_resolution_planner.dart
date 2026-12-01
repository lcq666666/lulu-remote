// SPDX-License-Identifier: GPL-3.0-only

/// A single supported resolution and refresh rate on a Windows display.
class DisplayMode {
  const DisplayMode({
    required this.width,
    required this.height,
    required this.refreshHz,
  });

  factory DisplayMode.fromJson(Map<String, dynamic> json) => DisplayMode(
        width: (json['width'] as num?)?.toInt() ?? 0,
        height: (json['height'] as num?)?.toInt() ?? 0,
        refreshHz: (json['refreshHz'] as num?)?.toInt() ?? 60,
      );

  final int width;
  final int height;
  final int refreshHz;

  double get aspectRatio => height > 0 ? width / height : 16 / 9;
  String get label => '${width}x$height @ ${refreshHz}Hz';

  Map<String, dynamic> toJson() => {
        'width': width,
        'height': height,
        'refreshHz': refreshHz,
      };
}

/// Information about one active monitor on the Windows host.
class HostDisplayInfo {
  const HostDisplayInfo({
    required this.deviceName,
    required this.friendlyName,
    required this.primary,
    required this.isVirtual,
    required this.currentWidth,
    required this.currentHeight,
    required this.currentHz,
    this.supportedModes = const [],
  });

  factory HostDisplayInfo.fromJson(Map<String, dynamic> json) => HostDisplayInfo(
        deviceName: json['deviceName'] as String? ?? '',
        friendlyName: json['friendlyName'] as String? ?? '',
        primary: json['primary'] as bool? ?? false,
        isVirtual: json['isVirtual'] as bool? ?? false,
        currentWidth: (json['currentWidth'] as num?)?.toInt() ?? 0,
        currentHeight: (json['currentHeight'] as num?)?.toInt() ?? 0,
        currentHz: (json['currentHz'] as num?)?.toInt() ?? 60,
        supportedModes: [
          for (final entry in (json['supportedModes'] as List? ?? const []))
            if (entry is Map)
              DisplayMode.fromJson(Map<String, dynamic>.from(entry)),
        ],
      );

  final String deviceName;
  final String friendlyName;
  final bool primary;
  final bool isVirtual;
  final int currentWidth;
  final int currentHeight;
  final int currentHz;
  final List<DisplayMode> supportedModes;

  Map<String, dynamic> toJson() => {
        'deviceName': deviceName,
        'friendlyName': friendlyName,
        'primary': primary,
        'isVirtual': isVirtual,
        'currentWidth': currentWidth,
        'currentHeight': currentHeight,
        'currentHz': currentHz,
        'supportedModes': [for (final m in supportedModes) m.toJson()],
      };
}

/// Output of [AdaptiveResolutionPlanner.plan].
class AdaptivePlanResult {
  const AdaptivePlanResult({
    required this.deviceName,
    required this.width,
    required this.height,
    required this.refreshHz,
    required this.exactHostMode,
    required this.aspectDistortion,
  });

  final String deviceName;
  final int width;
  final int height;
  final int refreshHz;

  /// `true` if chosen directly from [HostDisplayInfo.supportedModes]; `false`
  /// if synthesized as an even-aligned custom fallback (e.g. for VDD).
  final bool exactHostMode;

  /// Fractional aspect-ratio difference from controller screen (0.0 = perfect fit).
  final double aspectDistortion;
}

/// UU-Remote-inspired adaptive resolution planner: selects the best Windows
/// display mode to match the controller's screen aspect ratio (eliminating large
/// letterbox black bars on 20:9 phones, 16:10 laptops, or 4:3 tablets) while
/// keeping desktop UI crisp and readable.
class AdaptiveResolutionPlanner {
  const AdaptiveResolutionPlanner._();

  static const int minReadableWidth = 1280;
  static const int minReadableHeight = 720;

  static AdaptivePlanResult plan({
    required HostDisplayInfo display,
    required int clientWidth,
    required int clientHeight,
    int maxLongEdge = 2560,
    int preferredHz = 60,
    bool allowPortraitHost = false,
  }) {
    final rawW = clientWidth.clamp(320, 7680);
    final rawH = clientHeight.clamp(320, 7680);
    final longEdge = rawW >= rawH ? rawW : rawH;
    final shortEdge = rawW >= rawH ? rawH : rawW;
    final targetW = (!allowPortraitHost || rawW >= rawH) ? longEdge : shortEdge;
    final targetH = (!allowPortraitHost || rawW >= rawH) ? shortEdge : longEdge;
    final targetRatio = targetW / targetH;
    final idealLongEdge = longEdge.clamp(1280, maxLongEdge);

    final candidates = display.supportedModes
        .where((m) =>
            m.width >= minReadableWidth &&
            m.height >= minReadableHeight &&
            m.width <= maxLongEdge &&
            m.height <= maxLongEdge &&
            (allowPortraitHost || m.width >= m.height))
        .toList();

    if (candidates.isNotEmpty) {
      DisplayMode best = candidates.first;
      var bestScore = double.infinity;
      var bestDistortion = 1.0;

      for (final mode in candidates) {
        final distortion = (mode.aspectRatio - targetRatio).abs() / targetRatio;
        final modeLong = mode.width >= mode.height ? mode.width : mode.height;
        final sizePenalty =
            (modeLong - idealLongEdge).abs() / idealLongEdge.toDouble();
        final hzPenalty = mode.refreshHz >= preferredHz
            ? 0.0
            : (preferredHz - mode.refreshHz) / preferredHz.toDouble() * 0.15;
        // Aspect fit dominates (eliminates black bars), followed by crisp density.
        final score = distortion * 5.0 + sizePenalty * 0.8 + hzPenalty;
        if (score < bestScore) {
          bestScore = score;
          best = mode;
          bestDistortion = distortion;
        }
      }

      if (!display.isVirtual || bestDistortion <= 0.06) {
        return AdaptivePlanResult(
          deviceName: display.deviceName,
          width: best.width,
          height: best.height,
          refreshHz: best.refreshHz,
          exactHostMode: true,
          aspectDistortion: bestDistortion,
        );
      }
    }

    // Virtual Display Driver (or empty mode list): synthesize an even-aligned
    // mode matching the controller's exact aspect ratio.
    final safeLong = _even(idealLongEdge.clamp(minReadableWidth, maxLongEdge));
    final computedShort = (safeLong / targetRatio).round();
    final safeShort = _even(computedShort.clamp(minReadableHeight, maxLongEdge));
    final finalW = targetW >= targetH ? safeLong : safeShort;
    final finalH = targetW >= targetH ? safeShort : safeLong;
    final finalRatio = finalW / finalH;
    final distortion = (finalRatio - targetRatio).abs() / targetRatio;
    return AdaptivePlanResult(
      deviceName: display.deviceName,
      width: finalW,
      height: finalH,
      refreshHz: preferredHz.clamp(30, 144),
      exactHostMode: false,
      aspectDistortion: distortion,
    );
  }

  static int _even(int value) => value.isEven ? value : value - 1;
}
