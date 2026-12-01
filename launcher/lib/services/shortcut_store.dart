// SPDX-License-Identifier: GPL-3.0-only

import 'dart:convert';

import 'package:shared_preferences/shared_preferences.dart';

import '../models/remote_shortcut.dart';

/// Persists up to [RemoteShortcut.maxCount] user-customizable shortcut chords
/// shared between Flutter settings UI and native Android `DockedRemoteKeyboard`.
class ShortcutStore {
  static const _storageKey = 'lulu_custom_shortcuts_v1';

  Future<List<RemoteShortcut>> load() async {
    final prefs = await SharedPreferences.getInstance();
    final raw = prefs.getString(_storageKey);
    if (raw == null || raw.isEmpty) {
      return List<RemoteShortcut>.of(RemoteShortcut.defaults);
    }
    try {
      return decodeList(raw);
    } on FormatException {
      return List<RemoteShortcut>.of(RemoteShortcut.defaults);
    }
  }

  Future<List<RemoteShortcut>> save(List<RemoteShortcut> items) async {
    final trimmed = items.take(RemoteShortcut.maxCount).toList();
    final prefs = await SharedPreferences.getInstance();
    await prefs.setString(_storageKey, encodeList(trimmed));
    return trimmed;
  }

  Future<List<RemoteShortcut>> add(RemoteShortcut shortcut) async {
    final current = await load();
    if (current.length >= RemoteShortcut.maxCount) {
      throw StateError('最多保存 ${RemoteShortcut.maxCount} 个自定义组合键。');
    }
    final updated = [...current.where((e) => e.id != shortcut.id), shortcut];
    return save(updated);
  }

  Future<List<RemoteShortcut>> remove(String id) async {
    final current = await load();
    final updated = current.where((e) => e.id != id).toList();
    return save(updated);
  }

  Future<List<RemoteShortcut>> reorder(int oldIndex, int newIndex) async {
    final current = await load();
    if (oldIndex < 0 || oldIndex >= current.length) return current;
    final target = newIndex > oldIndex ? newIndex - 1 : newIndex;
    final clamped = target.clamp(0, current.length - 1);
    final moved = current.removeAt(oldIndex);
    current.insert(clamped, moved);
    return save(current);
  }

  Future<List<RemoteShortcut>> resetDefaults() async {
    return save(RemoteShortcut.defaults);
  }

  Future<String> exportJson() async => encodeList(await load());

  Future<List<RemoteShortcut>> importJson(String raw) async {
    final parsed = decodeList(raw);
    if (parsed.isEmpty) {
      throw const FormatException('导入的组合键列表为空。');
    }
    return save(parsed);
  }

  static String encodeList(List<RemoteShortcut> items) =>
      jsonEncode([for (final item in items) item.toJson()]);

  static List<RemoteShortcut> decodeList(String raw) {
    final decoded = jsonDecode(raw);
    if (decoded is! List) {
      throw const FormatException('组合键格式必须为 JSON 数组。');
    }
    final result = <RemoteShortcut>[];
    for (final entry in decoded.take(RemoteShortcut.maxCount)) {
      if (entry is Map<String, dynamic>) {
        result.add(RemoteShortcut.fromJson(entry));
      } else if (entry is Map) {
        result.add(RemoteShortcut.fromJson(Map<String, dynamic>.from(entry)));
      } else {
        throw const FormatException('组合键项格式无效。');
      }
    }
    return result;
  }
}
