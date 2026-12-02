// SPDX-License-Identifier: GPL-3.0-only

import 'package:flutter_test/flutter_test.dart';
import 'package:lulu_remote/services/builtin_mesh_service.dart';
import 'package:lulu_remote/services/mesh_auto_wake_coordinator.dart';

BuiltInMeshStatus _meshStatus({
  bool available = true,
  String backendState = 'Stopped',
  bool vpnActive = false,
  String selfIp = '',
  String authUrl = '',
  String? error,
}) =>
    BuiltInMeshStatus(
      available: available,
      backendState: backendState,
      vpnActive: vpnActive,
      selfIp: selfIp,
      selfHostname: 'phone',
      tailnetName: 'example.ts.net',
      authUrl: authUrl,
      controlUrl: '',
      peers: const [],
      error: error,
    );

void main() {
  test('isTailscaleCgnatAddress detects 100.64.0.0/10 accurately', () {
    expect(MeshAutoWakeCoordinator.isTailscaleCgnatAddress('100.64.0.1'), isTrue);
    expect(MeshAutoWakeCoordinator.isTailscaleCgnatAddress('100.65.15.92'), isTrue);
    expect(MeshAutoWakeCoordinator.isTailscaleCgnatAddress('100.127.255.254'), isTrue);
    expect(MeshAutoWakeCoordinator.isTailscaleCgnatAddress('100.63.1.1'), isFalse);
    expect(MeshAutoWakeCoordinator.isTailscaleCgnatAddress('100.128.0.1'), isFalse);
    expect(MeshAutoWakeCoordinator.isTailscaleCgnatAddress('192.168.1.10'), isFalse);
    expect(MeshAutoWakeCoordinator.isTailscaleCgnatAddress('example.com'), isFalse);
  });

  test('skips auto-wake for LAN IPv4 addresses without touching mesh', () async {
    var statusCalls = 0;
    final coordinator = MeshAutoWakeCoordinator(
      isAndroidOverride: true,
      readStatus: () async {
        statusCalls++;
        return _meshStatus();
      },
      triggerConnect: () async => _meshStatus(),
    );

    final result = await coordinator.ensureReadyFor('192.168.1.50');
    expect(result.outcome, MeshWakeOutcome.skipped);
    expect(result.canProceed, isTrue);
    expect(statusCalls, 0);
  });

  test('auto-wakes stopped mesh and waits until Running', () async {
    var pollCount = 0;
    var connectCalls = 0;
    final stages = <String>[];
    final coordinator = MeshAutoWakeCoordinator(
      isAndroidOverride: true,
      pollInterval: Duration.zero,
      timeout: const Duration(milliseconds: 200),
      readStatus: () async {
        pollCount++;
        if (pollCount == 1) {
          return _meshStatus(backendState: 'Stopped');
        }
        if (pollCount == 2) {
          return _meshStatus(backendState: 'Starting', vpnActive: true);
        }
        return _meshStatus(
          backendState: 'Running',
          vpnActive: true,
          selfIp: '100.65.15.99',
        );
      },
      triggerConnect: () async {
        connectCalls++;
        return _meshStatus(backendState: 'Starting', vpnActive: true);
      },
    );

    final result = await coordinator.ensureReadyFor(
      '100.65.15.92',
      onStage: stages.add,
    );
    expect(result.outcome, MeshWakeOutcome.ready);
    expect(result.didWake, isTrue);
    expect(result.canProceed, isTrue);
    expect(connectCalls, 1);
    expect(stages, isNotEmpty);
  });

  test('reports needsLogin cleanly when mesh has not been signed in', () async {
    final coordinator = MeshAutoWakeCoordinator(
      isAndroidOverride: true,
      readStatus: () async => _meshStatus(
        backendState: 'NeedsLogin',
        authUrl: 'https://login.tailscale.com/a/example',
      ),
      triggerConnect: () async => _meshStatus(),
    );

    final result = await coordinator.ensureReadyFor('100.65.15.92');
    expect(result.outcome, MeshWakeOutcome.needsLogin);
    expect(result.canProceed, isFalse);
    expect(result.message, contains('内置组网'));
  });
}
