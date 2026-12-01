// SPDX-License-Identifier: GPL-3.0-only

import 'package:flutter_test/flutter_test.dart';
import 'package:lulu_remote/services/adaptive_resolution_planner.dart';

void main() {
  group('AdaptiveResolutionPlanner', () {
    const standardModes = [
      DisplayMode(width: 1280, height: 720, refreshHz: 60),
      DisplayMode(width: 1600, height: 1200, refreshHz: 60),
      DisplayMode(width: 1920, height: 1080, refreshHz: 60),
      DisplayMode(width: 1920, height: 1200, refreshHz: 60),
      DisplayMode(width: 2400, height: 1080, refreshHz: 60),
      DisplayMode(width: 2560, height: 1440, refreshHz: 144),
      DisplayMode(width: 3840, height: 2160, refreshHz: 60),
    ];

    const physicalDisplay = HostDisplayInfo(
      deviceName: r'\\.\DISPLAY1',
      friendlyName: 'Primary Monitor',
      primary: true,
      isVirtual: false,
      currentWidth: 2560,
      currentHeight: 1440,
      currentHz: 144,
      supportedModes: standardModes,
    );

    test('matches ultrawide 20:9 phone to host 2400x1080 to eliminate black bars',
        () {
      final plan = AdaptiveResolutionPlanner.plan(
        display: physicalDisplay,
        clientWidth: 1080,
        clientHeight: 2400,
      );
      expect(plan.exactHostMode, isTrue);
      expect(plan.width, 2400);
      expect(plan.height, 1080);
      expect(plan.aspectDistortion, lessThan(0.01));
    });

    test('matches 4:3 iPad/tablet to 1600x1200 instead of 16:9', () {
      final plan = AdaptiveResolutionPlanner.plan(
        display: physicalDisplay,
        clientWidth: 2048,
        clientHeight: 1536,
      );
      expect(plan.exactHostMode, isTrue);
      expect(plan.width, 1600);
      expect(plan.height, 1200);
      expect(plan.aspectDistortion, lessThan(0.01));
    });

    test('matches 16:10 laptop to 1920x1200', () {
      final plan = AdaptiveResolutionPlanner.plan(
        display: physicalDisplay,
        clientWidth: 1920,
        clientHeight: 1200,
      );
      expect(plan.exactHostMode, isTrue);
      expect(plan.width, 1920);
      expect(plan.height, 1200);
    });

    test('synthesizes even-aligned custom mode on Virtual Display Driver', () {
      const vdd = HostDisplayInfo(
        deviceName: r'\\.\DISPLAY2',
        friendlyName: 'Virtual Display Driver (VDD)',
        primary: false,
        isVirtual: true,
        currentWidth: 1920,
        currentHeight: 1080,
        currentHz: 60,
        supportedModes: [
          DisplayMode(width: 1920, height: 1080, refreshHz: 60),
        ],
      );
      final plan = AdaptiveResolutionPlanner.plan(
        display: vdd,
        clientWidth: 2340,
        clientHeight: 1080,
        preferredHz: 90,
      );
      expect(plan.exactHostMode, isFalse);
      expect(plan.width.isEven, isTrue);
      expect(plan.height.isEven, isTrue);
      expect(plan.refreshHz, 90);
      expect(plan.aspectDistortion, lessThan(0.01));
    });

    test('round-trips HostDisplayInfo JSON cleanly', () {
      final restored = HostDisplayInfo.fromJson(physicalDisplay.toJson());
      expect(restored.deviceName, physicalDisplay.deviceName);
      expect(restored.supportedModes.length, standardModes.length);
      expect(restored.currentHz, 144);
    });
  });
}
