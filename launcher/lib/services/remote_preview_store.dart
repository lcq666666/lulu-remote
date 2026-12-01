// SPDX-License-Identifier: GPL-3.0-only

import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';

import 'package:crypto/crypto.dart';
import 'package:shared_preferences/shared_preferences.dart';

/// Opt-in local cache for low-resolution remote desktop thumbnails shown on
/// device cards (inspired by CrossDesk's RemotePreviewStore).
///
/// Disabled by default for privacy. Turning the toggle off removes all cached
/// preview images immediately.
class RemotePreviewStore {
  RemotePreviewStore({Directory? directory}) : _directoryOverride = directory;

  static final instance = RemotePreviewStore();

  static const enabledKey = 'lulu_save_remote_previews';
  static const maxPreviewBytes = 512 * 1024;

  final Directory? _directoryOverride;

  Future<bool> isEnabled() async {
    final prefs = await SharedPreferences.getInstance();
    return prefs.getBool(enabledKey) ?? false;
  }

  Future<void> setEnabled(bool enabled) async {
    final prefs = await SharedPreferences.getInstance();
    await prefs.setBool(enabledKey, enabled);
    if (!enabled) {
      await clearAll();
    }
  }

  String previewPathFor(String deviceId) => _fileFor(deviceId).path;

  Future<File?> loadPreview(String deviceId) async {
    if (!await isEnabled()) return null;
    final file = _fileFor(deviceId);
    return await file.exists() ? file : null;
  }

  Future<Map<String, File>> loadAll(Iterable<String> deviceIds) async {
    if (!await isEnabled()) return const {};
    final previews = <String, File>{};
    for (final id in deviceIds) {
      final file = _fileFor(id);
      if (await file.exists()) {
        previews[id] = file;
      }
    }
    return previews;
  }

  Future<bool> savePreview(String deviceId, Uint8List bytes) async {
    if (!await isEnabled()) return false;
    if (bytes.isEmpty ||
        bytes.length > maxPreviewBytes ||
        !_looksLikeImage(bytes)) {
      return false;
    }
    final dir = _directory;
    await dir.create(recursive: true);
    final target = _fileFor(deviceId);
    final temp = File('${target.path}.tmp');
    await temp.writeAsBytes(bytes, flush: true);
    if (await target.exists()) {
      await target.delete();
    }
    await temp.rename(target.path);
    return true;
  }

  Future<void> deletePreview(String deviceId) async {
    final file = _fileFor(deviceId);
    if (await file.exists()) {
      await file.delete();
    }
  }

  Future<void> clearAll() async {
    final dir = _directory;
    if (!await dir.exists()) return;
    await for (final entity in dir.list()) {
      if (entity is File) {
        try {
          await entity.delete();
        } on FileSystemException {
          // Best-effort cleanup; ignore locked files.
        }
      }
    }
  }

  Directory get _directory {
    final override = _directoryOverride;
    if (override != null) return override;
    if (Platform.isWindows) {
      final localAppData = Platform.environment['LOCALAPPDATA'];
      if (localAppData != null && localAppData.isNotEmpty) {
        return Directory('$localAppData\\LULU Remote\\previews');
      }
    }
    final xdgCache = Platform.environment['XDG_CACHE_HOME'];
    if (xdgCache != null && xdgCache.isNotEmpty) {
      return Directory('$xdgCache/lulu-remote/previews');
    }
    final home = Platform.environment['HOME'];
    if (home != null && home.isNotEmpty) {
      return Directory('$home/.cache/lulu-remote/previews');
    }
    return Directory('${Directory.systemTemp.path}${Platform.pathSeparator}'
        'lulu-remote-previews');
  }

  File _fileFor(String deviceId) {
    final digest = sha256.convert(utf8.encode(deviceId)).toString();
    return File('${_directory.path}${Platform.pathSeparator}$digest.img');
  }

  static bool _looksLikeImage(Uint8List bytes) {
    if (bytes.length >= 8 &&
        bytes[0] == 0x89 &&
        bytes[1] == 0x50 &&
        bytes[2] == 0x4E &&
        bytes[3] == 0x47) {
      return true; // PNG
    }
    if (bytes.length >= 3 &&
        bytes[0] == 0xFF &&
        bytes[1] == 0xD8 &&
        bytes[2] == 0xFF) {
      return true; // JPEG
    }
    return false;
  }
}
