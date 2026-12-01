// SPDX-License-Identifier: GPL-3.0-only

import 'dart:async';

import 'package:lulu_pairing_worker/pairing_worker.dart';

/// Runs the pairing engine inside the launcher process on Android and Windows.
/// Messages remain in memory and the caller continues to own secure storage
/// writes.
Stream<String> exchangeInProcess(String request) {
  final replies = StreamController<String>();
  var listening = true;

  Future<void> run() async {
    try {
      await runPairingRequest(request, (reply) {
        if (listening) replies.add(reply);
      });
    } catch (error, stackTrace) {
      if (listening) replies.addError(error, stackTrace);
    } finally {
      unawaited(replies.close());
    }
  }

  replies.onListen = () => unawaited(run());
  replies.onCancel = () => listening = false;
  return replies.stream;
}
