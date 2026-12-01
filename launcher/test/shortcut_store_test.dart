// SPDX-License-Identifier: GPL-3.0-only

import 'package:flutter_test/flutter_test.dart';
import 'package:lulu_remote/models/remote_shortcut.dart';
import 'package:lulu_remote/services/shortcut_store.dart';
import 'package:shared_preferences/shared_preferences.dart';

void main() {
  group('ShortcutStore', () {
    test('loads built-in defaults and builds readable combo labels', () async {
      SharedPreferences.setMockInitialValues({});
      final store = ShortcutStore();
      final items = await store.load();
      expect(items.length, RemoteShortcut.defaults.length);
      expect(items.first.comboLabel, 'Esc');
      expect(
        items.firstWhere((e) => e.id == 'taskmgr').comboLabel,
        'Ctrl+Shift+Esc',
      );
      expect(items.firstWhere((e) => e.id == 'lock').comboLabel, 'Win+L');
    });

    test('supports add, reorder, remove, export and import', () async {
      SharedPreferences.setMockInitialValues({});
      final store = ShortcutStore();
      await store.save([
        const RemoteShortcut(id: 'a', title: '保存', vk: 0x53, modifiers: [RemoteShortcut.vkLCtrl]),
        const RemoteShortcut(id: 'b', title: '刷新', vk: 0x74),
      ]);

      final added = await store.add(const RemoteShortcut(
        id: 'c',
        title: '关闭',
        vk: 0x73,
        modifiers: [RemoteShortcut.vkLAlt],
      ));
      expect(added.map((e) => e.id).toList(), ['a', 'b', 'c']);

      final reordered = await store.reorder(2, 0);
      expect(reordered.map((e) => e.id).toList(), ['c', 'a', 'b']);

      final removed = await store.remove('a');
      expect(removed.map((e) => e.id).toList(), ['c', 'b']);

      final exported = await store.exportJson();
      await store.resetDefaults();
      expect((await store.load()).length, RemoteShortcut.defaults.length);

      final imported = await store.importJson(exported);
      expect(imported.map((e) => e.id).toList(), ['c', 'b']);
    });

    test('enforces 16-item cap and rejects invalid entries', () async {
      SharedPreferences.setMockInitialValues({});
      final store = ShortcutStore();
      final sixteen = [
        for (var i = 0; i < RemoteShortcut.maxCount; i++)
          RemoteShortcut(id: 'k-$i', title: 'K$i', vk: 0x41 + i),
      ];
      await store.save(sixteen);
      await expectLater(
        store.add(const RemoteShortcut(id: 'extra', title: 'Extra', vk: 0x5A)),
        throwsStateError,
      );
      expect(
        () => RemoteShortcut.fromJson({'title': '', 'vk': 0x41}),
        throwsFormatException,
      );
      expect(
        () => RemoteShortcut.fromJson({'title': 'Bad', 'vk': 0}),
        throwsFormatException,
      );
    });
  });
}
