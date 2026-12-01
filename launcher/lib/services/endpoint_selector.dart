// SPDX-License-Identifier: GPL-3.0-only

import 'dart:async';
import 'dart:io';

import '../models/device.dart';

/// Measured reachability of a single candidate address for a host.
class EndpointProbeResult {
  const EndpointProbeResult({
    required this.address,
    required this.network,
    required this.reachable,
    this.latency,
  });

  final String address;
  final NetworkKind network;
  final bool reachable;
  final Duration? latency;
}

/// Selected best endpoint across LAN / Tailscale / ZeroTier / NatPierce.
class EndpointSelection {
  const EndpointSelection({
    required this.best,
    required this.candidates,
  });

  final EndpointProbeResult best;
  final List<EndpointProbeResult> candidates;

  Device applyTo(Device device) => device.copyWith(
        meshAddress: best.address,
        network: best.network,
      );
}

typedef EndpointProbeFn = Future<Duration?> Function(
  String address,
  int port,
  Duration timeout,
);

/// Concurrently probes a host's candidate addresses across LAN / Tailscale /
/// ZeroTier / NatPierce and picks the lowest-latency reachable route.
class EndpointSelector {
  EndpointSelector({
    EndpointProbeFn? probe,
    this.timeout = const Duration(milliseconds: 2500),
    this.lanPreferenceBonus = const Duration(milliseconds: 8),
  }) : _probe = probe ?? _defaultHttpProbe;

  final EndpointProbeFn _probe;
  final Duration timeout;

  /// Slight latency bonus for direct LAN so local Wi-Fi/Ethernet wins ties over
  /// overlay tunnels without sacrificing genuinely faster routes.
  final Duration lanPreferenceBonus;

  Future<EndpointSelection?> selectBest(Device device) async {
    final addresses = device.candidateAddresses;
    if (addresses.isEmpty) return null;

    final results = await Future.wait([
      for (final address in addresses) _probeOne(device, address),
    ]);

    final reachable = results.where((r) => r.reachable).toList();
    if (reachable.isEmpty) return null;

    reachable.sort((a, b) => _effectiveScore(a).compareTo(_effectiveScore(b)));
    return EndpointSelection(best: reachable.first, candidates: results);
  }

  int _effectiveScore(EndpointProbeResult result) {
    final baseUs = (result.latency ?? timeout).inMicroseconds;
    if (result.network == NetworkKind.lan) {
      return (baseUs - lanPreferenceBonus.inMicroseconds).clamp(0, baseUs);
    }
    return baseUs;
  }

  Future<EndpointProbeResult> _probeOne(Device device, String address) async {
    final kind = NetworkKind.detect(address) ?? device.network;
    try {
      final latency = await _probe(address, device.sunshinePort, timeout);
      return EndpointProbeResult(
        address: address,
        network: kind,
        reachable: latency != null,
        latency: latency,
      );
    } on Exception {
      return EndpointProbeResult(
        address: address,
        network: kind,
        reachable: false,
      );
    }
  }

  static Future<Duration?> _defaultHttpProbe(
    String address,
    int port,
    Duration timeout,
  ) async {
    final watch = Stopwatch()..start();
    final client = HttpClient()
      ..connectionTimeout = timeout
      ..findProxy = (_) => 'DIRECT';
    try {
      final uri = Uri(scheme: 'http', host: address, port: port, path: '/serverinfo');
      final request = await client.getUrl(uri).timeout(timeout);
      request.followRedirects = false;
      final response = await request.close().timeout(timeout);
      await response.drain<void>().timeout(timeout);
      watch.stop();
      return response.statusCode == HttpStatus.ok ? watch.elapsed : null;
    } on Exception {
      return null;
    } finally {
      client.close(force: true);
    }
  }
}
