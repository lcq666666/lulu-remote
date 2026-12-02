// SPDX-License-Identifier: GPL-3.0-only

import 'dart:io';

import 'package:flutter/services.dart';

import '../models/device.dart';

class LanDiscoveredHost {
  const LanDiscoveredHost({
    required this.name,
    required this.host,
    required this.port,
  });

  final String name;
  final String host;
  final int port;
}

/// Discovers Sunshine hosts broadcasting `_nvstream._tcp.` on the local LAN so
/// Android can race the direct LAN IPv4 route against Tailscale automatically
/// (bypassing Clash TUN and DERP relays whenever phone and PC share Wi-Fi/LAN).
class LanDiscoveryService {
  LanDiscoveryService({
    MethodChannel? channel,
    bool? isAndroidOverride,
  })  : _channel = channel ?? const MethodChannel('lulu.remote/moonlight'),
        _isAndroidOverride = isAndroidOverride;

  final MethodChannel _channel;
  final bool? _isAndroidOverride;

  Future<List<LanDiscoveredHost>> discover({int timeoutMs = 800}) async {
    if (!(_isAndroidOverride ?? Platform.isAndroid)) return const [];
    try {
      final raw = await _channel.invokeMethod<List<Object?>>(
        'discoverLanHosts',
        {'timeoutMs': timeoutMs},
      );
      if (raw == null) return const [];
      final out = <LanDiscoveredHost>[];
      for (final item in raw) {
        if (item is Map<Object?, Object?>) {
          final host = (item['host'] as String? ?? '').trim();
          final name = (item['name'] as String? ?? '').trim();
          final port = (item['port'] as int?) ?? 47989;
          if (host.isNotEmpty) {
            out.add(LanDiscoveredHost(name: name, host: host, port: port));
          }
        }
      }
      return out;
    } on Object {
      return const [];
    }
  }

  /// Matches discovered LAN Sunshine hosts to [device] by name (or sole LAN
  /// host when only one PC is present on the network) and returns a copy of
  /// [device] whose `alternateAddresses` includes those LAN IPs for racing.
  static Device mergeDiscoveredCandidates(
    Device device,
    List<LanDiscoveredHost> discovered,
  ) {
    if (discovered.isEmpty) return device;
    final normName = _normalizeName(device.name);
    final normNick = _normalizeName(device.nickname);

    final matched = <String>[];
    for (final host in discovered) {
      final candName = _normalizeName(host.name);
      final nameMatch = candName.isNotEmpty &&
          ((normName.isNotEmpty &&
                  (candName == normName ||
                      candName.contains(normName) ||
                      normName.contains(candName))) ||
              (normNick.isNotEmpty &&
                  (candName == normNick ||
                      candName.contains(normNick) ||
                      normNick.contains(candName))));
      if (nameMatch) {
        matched.add(host.host);
      }
    }

    // If only a single Sunshine host is broadcasting on this LAN and no name
    // matched (e.g. user gave the PC a custom Chinese alias), still include it
    // as a candidate: mutual TLS server-cert pinning guarantees we can NEVER
    // accidentally connect to a wrong PC!
    if (matched.isEmpty && discovered.length == 1) {
      matched.add(discovered.first.host);
    }

    if (matched.isEmpty) return device;
    final merged = <String>[...device.alternateAddresses];
    for (final ip in matched) {
      if (ip != device.meshAddress && !merged.contains(ip)) {
        merged.add(ip);
      }
    }
    return device.copyWith(alternateAddresses: merged);
  }

  static String _normalizeName(String raw) =>
      raw.trim().toLowerCase().replaceAll(RegExp(r'[^a-z0-9\u4e00-\u9fa5]'), '');
}
