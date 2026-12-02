// SPDX-License-Identifier: GPL-3.0-only

import '../models/device.dart';
import 'mesh_status_service.dart';

class DevicePartitions {
  const DevicePartitions({
    required this.online,
    required this.offline,
  });

  final List<Device> online;
  final List<Device> offline;
}

class QuickConnectTarget {
  const QuickConnectTarget({
    required this.host,
    required this.sunshinePort,
    this.portWarning,
  });

  final String host;
  final int sunshinePort;
  final String? portWarning;
}

/// Pure presentation helpers for UU-style mobile device lists and Quick Connect.
class DeviceCatalogPresenter {
  static DevicePartitions partition(
    Iterable<Device> devices,
    Map<String, HostStatus> statuses,
  ) {
    final online = <Device>[];
    final offline = <Device>[];
    for (final device in devices) {
      if (statuses[device.id] == HostStatus.online) {
        online.add(device);
      } else {
        offline.add(device);
      }
    }
    online.sort(_compareDevices);
    offline.sort(_compareDevices);
    return DevicePartitions(online: online, offline: offline);
  }

  static List<Device> recentDevices(Iterable<Device> devices, {int limit = 20}) {
    final list = devices
        .where((d) => d.lastConnectedAt != null || d.paired)
        .toList();
    list.sort((a, b) {
      final at = a.lastConnectedAt ?? a.lastSeen;
      final bt = b.lastConnectedAt ?? b.lastSeen;
      if (at != null && bt != null) {
        final cmp = bt.compareTo(at);
        if (cmp != 0) return cmp;
      } else if (at != null) {
        return -1;
      } else if (bt != null) {
        return 1;
      }
      return a.displayName.toLowerCase().compareTo(b.displayName.toLowerCase());
    });
    return list.length > limit ? list.sublist(0, limit) : list;
  }

  static List<Device> favoriteDevices(Iterable<Device> devices) {
    final list = devices.where((d) => d.favorite).toList();
    list.sort(_compareDevices);
    return list;
  }

  /// Parses a user-entered quick-connect address (`100.65.15.92`,
  /// `100.65.15.92:47989`, `http://...`), automatically correcting common
  /// Sunshine Web UI port mistakes (`47990` / `47900`) to `47989`.
  static QuickConnectTarget? parseQuickConnectInput(String raw) {
    var clean = raw.trim();
    if (clean.isEmpty) return null;
    clean = clean.replaceFirst(RegExp(r'^https?://', caseSensitive: false), '');
    final slash = clean.indexOf('/');
    if (slash >= 0) clean = clean.substring(0, slash);
    clean = clean.trim();
    if (clean.isEmpty || clean.contains(RegExp(r'\s'))) return null;

    var host = clean;
    var port = 47989;
    String? warning;

    final colon = clean.lastIndexOf(':');
    if (colon > 0 && !clean.contains(']')) {
      final candidateHost = clean.substring(0, colon).trim();
      final candidatePort = int.tryParse(clean.substring(colon + 1).trim());
      if (candidateHost.isEmpty ||
          candidatePort == null ||
          candidatePort < 1 ||
          candidatePort > 65535) {
        return null;
      }
      host = candidateHost;
      if (candidatePort == 47990 || candidatePort == 47900) {
        port = 47989;
        warning = '检测到管理端端口 $candidatePort，已自动切换为串流端口 47989。';
      } else {
        port = candidatePort;
      }
    }

    if (host.isEmpty || host.contains(':')) return null;
    return QuickConnectTarget(
      host: host,
      sunshinePort: port,
      portWarning: warning,
    );
  }

  static int _compareDevices(Device a, Device b) {
    if (a.favorite != b.favorite) return a.favorite ? -1 : 1;
    final at = a.lastConnectedAt;
    final bt = b.lastConnectedAt;
    if (at != null && bt != null) {
      final cmp = bt.compareTo(at);
      if (cmp != 0) return cmp;
    } else if (at != null) {
      return -1;
    } else if (bt != null) {
      return 1;
    }
    return a.displayName.toLowerCase().compareTo(b.displayName.toLowerCase());
  }
}
