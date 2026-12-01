// SPDX-License-Identifier: GPL-3.0-only

import 'dart:async';

/// Outcome of an encrypted lock-screen unlock flow.
enum UnlockOutcome {
  /// Host desktop is already unlocked; nothing injected.
  alreadyUnlocked,
  /// Saved credential injected and host verified unlocked (or no check configured).
  succeeded,
  /// No saved unlock secret exists in [SecureStore] for this device.
  missingSecret,
  /// Automatic unlock already ran once this session; never retry automatically
  /// to protect against Windows account lockout policies.
  skippedAlreadyAttempted,
  /// Injection ran, but host still reports locked; user must enter manually.
  failedFallbackManual,
}

/// Pure-Dart safe state machine for UU-style saved lock-screen password
/// auto-unlock & one-tap unlock.
///
/// Security & safety invariants:
/// - Never logs or exposes the unlock secret in error strings.
/// - Enforces a strict single-attempt cap per session for automatic unlock so
///   an outdated Windows password can NEVER trigger Windows account lockout.
class UnlockController {
  UnlockController({
    required this.readSecret,
    required this.sendWakeKey,
    required this.sendSecretText,
    required this.sendSubmitKey,
    this.checkLocked,
    this.wakeDelay = const Duration(milliseconds: 650),
    this.submitDelay = const Duration(milliseconds: 120),
    this.verifyDelay = const Duration(milliseconds: 900),
  });

  final Future<String?> Function() readSecret;
  final Future<void> Function() sendWakeKey;
  final Future<void> Function(String secret) sendSecretText;
  final Future<void> Function() sendSubmitKey;
  final Future<bool?> Function()? checkLocked;
  final Duration wakeDelay;
  final Duration submitDelay;
  final Duration verifyDelay;

  bool _autoAttempted = false;
  bool _inFlight = false;

  bool get hasAutoAttempted => _autoAttempted;
  bool get isInFlight => _inFlight;

  void resetSession() {
    _autoAttempted = false;
    _inFlight = false;
  }

  /// Runs the safe unlock sequence.
  ///
  /// When [automatic] is `true`, executes at most once per session and only
  /// when the host explicitly reports locked (if [checkLocked] is provided).
  Future<UnlockOutcome> attemptUnlock({required bool automatic}) async {
    if (_inFlight) return UnlockOutcome.skippedAlreadyAttempted;
    if (automatic && _autoAttempted) {
      return UnlockOutcome.skippedAlreadyAttempted;
    }

    _inFlight = true;
    try {
      if (checkLocked case final probe?) {
        final locked = await probe();
        if (locked == false) {
          return UnlockOutcome.alreadyUnlocked;
        }
      }

      final secret = await readSecret();
      if (secret == null || secret.isEmpty) {
        return UnlockOutcome.missingSecret;
      }

      if (automatic) {
        _autoAttempted = true;
      }

      await sendWakeKey();
      if (wakeDelay > Duration.zero) await Future<void>.delayed(wakeDelay);
      await sendSecretText(secret);
      if (submitDelay > Duration.zero) await Future<void>.delayed(submitDelay);
      await sendSubmitKey();

      if (checkLocked case final probe?) {
        if (verifyDelay > Duration.zero) {
          await Future<void>.delayed(verifyDelay);
        }
        final stillLocked = await probe();
        if (stillLocked == true) {
          return UnlockOutcome.failedFallbackManual;
        }
      }
      return UnlockOutcome.succeeded;
    } finally {
      _inFlight = false;
    }
  }
}
