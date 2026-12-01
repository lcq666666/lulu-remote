// SPDX-License-Identifier: GPL-3.0-only

import 'package:flutter/material.dart';

import '../app.dart';
import '../models/remote_shortcut.dart';
import '../services/shortcut_store.dart';

/// Dialog for managing up to 16 customizable remote desktop shortcut chords
/// synced directly to the in-session Android keyboard quick bar.
class ShortcutEditorDialog extends StatefulWidget {
  const ShortcutEditorDialog({super.key, required this.initial});

  final List<RemoteShortcut> initial;

  @override
  State<ShortcutEditorDialog> createState() => _ShortcutEditorDialogState();
}

class _ShortcutEditorDialogState extends State<ShortcutEditorDialog> {
  final _store = ShortcutStore();
  late List<RemoteShortcut> _items = List<RemoteShortcut>.of(widget.initial);

  Future<void> _addShortcut() async {
    if (_items.length >= RemoteShortcut.maxCount) {
      ScaffoldMessenger.of(context).showSnackBar(
        const SnackBar(
            content: Text('最多保存 ${RemoteShortcut.maxCount} 个自定义组合键。')),
      );
      return;
    }
    final titleCtrl = TextEditingController();
    var ctrl = true;
    var shift = false;
    var alt = false;
    var win = false;
    var selectedKey = RemoteShortcut.commonKeys.first;

    final created = await showDialog<RemoteShortcut>(
      context: context,
      builder: (context) => StatefulBuilder(
        builder: (context, setDialogState) => AlertDialog(
          title: const Text('新增组合键'),
          content: SingleChildScrollView(
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                TextField(
                  controller: titleCtrl,
                  maxLength: 12,
                  decoration: const InputDecoration(
                    labelText: '显示名称',
                    hintText: '例如：保存 / 截屏 / 切窗',
                    counterText: '',
                  ),
                ),
                const SizedBox(height: 12),
                const Text('修饰键', style: TextStyle(fontSize: 13)),
                const SizedBox(height: 6),
                Wrap(
                  spacing: 6,
                  runSpacing: 6,
                  children: [
                    FilterChip(
                      label: const Text('Ctrl'),
                      selected: ctrl,
                      onSelected: (v) => setDialogState(() => ctrl = v),
                    ),
                    FilterChip(
                      label: const Text('Shift'),
                      selected: shift,
                      onSelected: (v) => setDialogState(() => shift = v),
                    ),
                    FilterChip(
                      label: const Text('Alt'),
                      selected: alt,
                      onSelected: (v) => setDialogState(() => alt = v),
                    ),
                    FilterChip(
                      label: const Text('Win'),
                      selected: win,
                      onSelected: (v) => setDialogState(() => win = v),
                    ),
                  ],
                ),
                const SizedBox(height: 12),
                DropdownButtonFormField<int>(
                  value: selectedKey.vk,
                  decoration: const InputDecoration(labelText: '目标按键'),
                  items: [
                    for (final key in RemoteShortcut.commonKeys)
                      DropdownMenuItem(value: key.vk, child: Text(key.label)),
                  ],
                  onChanged: (vk) {
                    if (vk == null) return;
                    setDialogState(() {
                      selectedKey = RemoteShortcut.commonKeys
                          .firstWhere((item) => item.vk == vk);
                    });
                  },
                ),
              ],
            ),
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.pop(context),
              child: const Text('取消'),
            ),
            FilledButton(
              onPressed: () {
                final mods = <int>[
                  if (ctrl) RemoteShortcut.vkLCtrl,
                  if (shift) RemoteShortcut.vkLShift,
                  if (alt) RemoteShortcut.vkLAlt,
                  if (win) RemoteShortcut.vkLWin,
                ];
                final title = titleCtrl.text.trim().isNotEmpty
                    ? titleCtrl.text.trim()
                    : selectedKey.label;
                Navigator.pop(
                  context,
                  RemoteShortcut(
                    id: 'custom-${DateTime.now().microsecondsSinceEpoch}',
                    title: title,
                    vk: selectedKey.vk,
                    modifiers: mods,
                    extended: selectedKey.extended,
                  ),
                );
              },
              child: const Text('添加'),
            ),
          ],
        ),
      ),
    );
    titleCtrl.dispose();
    if (created == null || !mounted) return;
    final updated = await _store.add(created);
    if (mounted) setState(() => _items = updated);
  }

  Future<void> _remove(String id) async {
    final updated = await _store.remove(id);
    if (mounted) setState(() => _items = updated);
  }

  Future<void> _resetDefaults() async {
    final updated = await _store.resetDefaults();
    if (mounted) setState(() => _items = updated);
  }

  @override
  Widget build(BuildContext context) {
    final theme = LuluTheme.of(context);
    return AlertDialog(
      title: Text('自定义组合键（${_items.length}/${RemoteShortcut.maxCount}）'),
      content: SizedBox(
        width: 420,
        height: 360,
        child: _items.isEmpty
            ? Center(
                child: Text('暂无组合键，点击下方新增或恢复默认。',
                    style: TextStyle(color: theme.muted)),
              )
            : ListView.separated(
                itemCount: _items.length,
                separatorBuilder: (_, __) => const Divider(height: 1),
                itemBuilder: (context, index) {
                  final item = _items[index];
                  return ListTile(
                    dense: true,
                    contentPadding: EdgeInsets.zero,
                    title: Text(item.title,
                        style: const TextStyle(fontWeight: FontWeight.w600)),
                    subtitle: Text(item.comboLabel,
                        style: LuluTheme.mono
                            .copyWith(fontSize: 12, color: theme.muted)),
                    trailing: IconButton(
                      tooltip: '删除',
                      icon: const Icon(Icons.delete_outline, size: 19),
                      onPressed: () => _remove(item.id),
                    ),
                  );
                },
              ),
      ),
      actions: [
        TextButton(
          onPressed: _resetDefaults,
          child: const Text('恢复默认'),
        ),
        TextButton(
          onPressed: _addShortcut,
          child: const Text('新增组合键'),
        ),
        FilledButton(
          onPressed: () => Navigator.pop(context, _items),
          child: const Text('完成'),
        ),
      ],
    );
  }
}
