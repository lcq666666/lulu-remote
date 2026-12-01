// SPDX-License-Identifier: GPL-3.0-only

import 'dart:convert';

import 'package:shared_preferences/shared_preferences.dart';

import '../models/quality_preset.dart';

/// Persists the user's preferred clarity preset / custom stream profile.
class StreamProfileStore {
  static const _storageKey = 'lulu_stream_profile_v1';

  Future<QualityPreset> load() async {
    final prefs = await SharedPreferences.getInstance();
    final raw = prefs.getString(_storageKey);
    if (raw == null || raw.isEmpty) return QualityPreset.office1080;
    try {
      final decoded = jsonDecode(raw);
      if (decoded is Map<String, dynamic>) {
        return QualityPreset.fromJson(decoded);
      }
      if (decoded is Map) {
        return QualityPreset.fromJson(Map<String, dynamic>.from(decoded));
      }
    } on FormatException {
      // Corrupt preference falls back cleanly to default office profile.
    }
    return QualityPreset.office1080;
  }

  Future<void> save(QualityPreset profile) async {
    final prefs = await SharedPreferences.getInstance();
    await prefs.setString(_storageKey, jsonEncode(profile.toJson()));
  }
}
