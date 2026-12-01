// SPDX-License-Identifier: GPL-3.0-only

import 'dart:async';

enum WakeAutoConnectOutcome {
  onlineReady,
  timedOut,
  cancelled,
}

/// Drives F07 enhanced WOL flow: sends wake packet, then polls until Sunshine
/// comes online (emitting countdown ticks) so the controller can auto-connect.
class WakeAutoConnector {
  WakeAutoConnector({
    required this.sendWake,
    required this.isOnline,
    this.pollInterval = const Duration(seconds: 2),
    this.timeout = const Duration(seconds: 60),
  });

  final Future<void> Function() sendWake;
  final Future<bool> Function() isOnline;
  final Duration pollInterval;
  final Duration timeout;

  bool _cancelled = false;

  void cancel() => _cancelled = true;

  Future<WakeAutoConnectOutcome> wakeAndWait({
    void Function(Duration remaining)? onTick,
  }) async {
    _cancelled = false;
    await sendWake();
    final deadline = DateTime.now().add(timeout);

    while (!_cancelled) {
      if (await isOnline()) {
        return WakeAutoConnectOutcome.onlineReady;
      }
      final remaining = deadline.difference(DateTime.now());
      if (remaining <= Duration.zero) {
        return WakeAutoConnectOutcome.timedOut;
      }
      onTick?.call(remaining);
      final sleep = remaining < pollInterval ? remaining : pollInterval;
      await Future<void>.delayed(sleep);
    }
    return WakeAutoConnectOutcome.cancelled;
  }
}
