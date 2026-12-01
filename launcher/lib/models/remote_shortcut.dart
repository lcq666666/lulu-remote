// SPDX-License-Identifier: GPL-3.0-only

/// A customizable remote desktop key chord (shortcut) displayed on the
/// in-session quick bar and sent via Moonlight `LiSendKeyboardEvent2`.
class RemoteShortcut {
  const RemoteShortcut({
    required this.id,
    required this.title,
    required this.vk,
    this.modifiers = const [],
    this.extended = false,
  });

  factory RemoteShortcut.fromJson(Map<String, dynamic> json) {
    final title = (json['title'] as String? ?? '').trim();
    final vk = (json['vk'] as num?)?.toInt() ?? 0;
    if (title.isEmpty || vk < 1 || vk > 255) {
      throw const FormatException('快捷键标题或虚拟键码无效。');
    }
    final rawMods = json['modifiers'] as List? ?? const [];
    final mods = <int>[];
    for (final entry in rawMods) {
      if (entry is num) {
        final code = entry.toInt();
        if (validModifierVks.contains(code) && !mods.contains(code)) {
          mods.add(code);
        }
      }
    }
    final id = (json['id'] as String?)?.trim();
    return RemoteShortcut(
      id: (id != null && id.isNotEmpty)
          ? id
          : 'sc-${vk.toRadixString(16)}-${mods.join('_')}',
      title: title.length > 16 ? title.substring(0, 16) : title,
      vk: vk,
      modifiers: List.unmodifiable(mods),
      extended: json['extended'] as bool? ?? false,
    );
  }

  static const int maxCount = 16;

  // Win32 modifier VK codes matching KeyCodeMap.kt
  static const int vkLShift = 0xA0;
  static const int vkRShift = 0xA1;
  static const int vkLCtrl = 0xA2;
  static const int vkRCtrl = 0xA3;
  static const int vkLAlt = 0xA4;
  static const int vkRAlt = 0xA5;
  static const int vkLWin = 0x5B;
  static const int vkRWin = 0x5C;

  static const Set<int> validModifierVks = {
    vkLShift,
    vkRShift,
    vkLCtrl,
    vkRCtrl,
    vkLAlt,
    vkRAlt,
    vkLWin,
    vkRWin,
  };

  final String id;
  final String title;
  final int vk;
  final List<int> modifiers;
  final bool extended;

  String get comboLabel {
    final parts = <String>[
      for (final mod in modifiers) _modifierLabel(mod),
      _keyLabel(vk),
    ];
    return parts.join('+');
  }

  Map<String, dynamic> toJson() => {
        'id': id,
        'title': title,
        'vk': vk,
        'modifiers': modifiers,
        'extended': extended,
      };

  static String _modifierLabel(int vk) => switch (vk) {
        vkLCtrl || vkRCtrl => 'Ctrl',
        vkLShift || vkRShift => 'Shift',
        vkLAlt || vkRAlt => 'Alt',
        vkLWin || vkRWin => 'Win',
        _ => 'Mod',
      };

  static String _keyLabel(int vk) {
    if (vk >= 0x41 && vk <= 0x5A) return String.fromCharCode(vk);
    if (vk >= 0x30 && vk <= 0x39) return String.fromCharCode(vk);
    if (vk >= 0x70 && vk <= 0x7B) return 'F${vk - 0x6F}';
    return switch (vk) {
      0x1B => 'Esc',
      0x09 => 'Tab',
      0x0D => 'Enter',
      0x20 => 'Space',
      0x08 => 'Backspace',
      0x2E => 'Del',
      0x2D => 'Ins',
      0x24 => 'Home',
      0x23 => 'End',
      0x21 => 'PgUp',
      0x22 => 'PgDn',
      0x2C => 'PrtSc',
      _ => '0x${vk.toRadixString(16).toUpperCase()}',
    };
  }

  static const List<RemoteShortcut> defaults = [
    RemoteShortcut(id: 'esc', title: 'Esc', vk: 0x1B),
    RemoteShortcut(id: 'tab', title: 'Tab', vk: 0x09),
    RemoteShortcut(id: 'copy', title: '复制', vk: 0x43, modifiers: [vkLCtrl]),
    RemoteShortcut(id: 'paste', title: '粘贴', vk: 0x56, modifiers: [vkLCtrl]),
    RemoteShortcut(id: 'undo', title: '撤销', vk: 0x5A, modifiers: [vkLCtrl]),
    RemoteShortcut(id: 'select-all', title: '全选', vk: 0x41, modifiers: [vkLCtrl]),
    RemoteShortcut(id: 'alt-tab', title: '切窗', vk: 0x09, modifiers: [vkLAlt]),
    RemoteShortcut(id: 'desktop', title: '桌面', vk: 0x44, modifiers: [vkLWin]),
    RemoteShortcut(
      id: 'taskmgr',
      title: '任务管理',
      vk: 0x1B,
      modifiers: [vkLCtrl, vkLShift],
    ),
    RemoteShortcut(id: 'lock', title: '锁屏', vk: 0x4C, modifiers: [vkLWin]),
  ];

  /// Common selectable target keys for the in-app shortcut builder UI.
  static const List<({String label, int vk, bool extended})> commonKeys = [
    (label: 'Esc', vk: 0x1B, extended: false),
    (label: 'Tab', vk: 0x09, extended: false),
    (label: 'Enter', vk: 0x0D, extended: false),
    (label: 'Space', vk: 0x20, extended: false),
    (label: 'Del', vk: 0x2E, extended: true),
    (label: 'PrtSc', vk: 0x2C, extended: true),
    (label: 'A', vk: 0x41, extended: false),
    (label: 'C', vk: 0x43, extended: false),
    (label: 'D', vk: 0x44, extended: false),
    (label: 'E', vk: 0x45, extended: false),
    (label: 'F', vk: 0x46, extended: false),
    (label: 'L', vk: 0x4C, extended: false),
    (label: 'R', vk: 0x52, extended: false),
    (label: 'S', vk: 0x53, extended: false),
    (label: 'V', vk: 0x56, extended: false),
    (label: 'W', vk: 0x57, extended: false),
    (label: 'X', vk: 0x58, extended: false),
    (label: 'Z', vk: 0x5A, extended: false),
    (label: 'F4', vk: 0x73, extended: false),
    (label: 'F5', vk: 0x74, extended: false),
    (label: 'F11', vk: 0x7A, extended: false),
  ];
}
