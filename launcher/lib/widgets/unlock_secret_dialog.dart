// SPDX-License-Identifier: GPL-3.0-only

import 'package:flutter/material.dart';

import '../app.dart';
import '../models/device.dart';
import '../services/secure_store.dart';

/// Per-device dialog for managing the encrypted Windows lock-screen unlock
/// credential stored strictly in [SecureStore] (Android Keystore / Windows DPAPI).
class UnlockSecretDialog extends StatefulWidget {
  const UnlockSecretDialog({
    super.key,
    required this.device,
    required this.secureStore,
  });

  final Device device;
  final SecureStore secureStore;

  @override
  State<UnlockSecretDialog> createState() => _UnlockSecretDialogState();
}

class _UnlockSecretDialogState extends State<UnlockSecretDialog> {
  final _secretController = TextEditingController();
  late bool _autoUnlock = widget.device.autoUnlockEnabled;
  bool _hasExisting = false;
  bool _loading = true;
  bool _obscure = true;
  bool _saving = false;

  @override
  void initState() {
    super.initState();
    _loadExisting();
  }

  Future<void> _loadExisting() async {
    final saved = await widget.secureStore.readUnlockSecret(widget.device.id);
    if (!mounted) return;
    setState(() {
      _hasExisting = saved != null && saved.isNotEmpty;
      _loading = false;
    });
  }

  @override
  void dispose() {
    _secretController.dispose();
    super.dispose();
  }

  Future<void> _save() async {
    setState(() => _saving = true);
    try {
      final entered = _secretController.text;
      if (entered.isNotEmpty) {
        await widget.secureStore.writeUnlockSecret(widget.device.id, entered);
        _hasExisting = true;
      }
      if (!mounted) return;
      Navigator.pop(
        context,
        widget.device.copyWith(autoUnlockEnabled: _autoUnlock && _hasExisting),
      );
    } finally {
      if (mounted) setState(() => _saving = false);
    }
  }

  Future<void> _clearSecret() async {
    setState(() => _saving = true);
    try {
      await widget.secureStore.deleteUnlockSecret(widget.device.id);
      if (!mounted) return;
      _secretController.clear();
      setState(() {
        _hasExisting = false;
        _autoUnlock = false;
      });
    } finally {
      if (mounted) setState(() => _saving = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final theme = LuluTheme.of(context);
    return AlertDialog(
      title: Text('${widget.device.displayName} · 锁屏自动解锁'),
      content: _loading
          ? const SizedBox(
              height: 80,
              child: Center(child: CircularProgressIndicator(strokeWidth: 2)),
            )
          : SingleChildScrollView(
              child: Column(
                mainAxisSize: MainAxisSize.min,
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  Text(
                    '锁屏密码/PIN 仅加密保存在本机系统钥匙串（Android Keystore / Windows DPAPI），不会写入配置文件、云端或日志。',
                    style: TextStyle(fontSize: 12.5, color: theme.muted),
                  ),
                  const SizedBox(height: 12),
                  TextField(
                    controller: _secretController,
                    enabled: !_saving,
                    obscureText: _obscure,
                    autocorrect: false,
                    enableSuggestions: false,
                    decoration: InputDecoration(
                      labelText:
                          _hasExisting ? '更新锁屏密码/PIN（留空保持已保存密码）' : 'Windows 锁屏密码 / PIN',
                      suffixIcon: IconButton(
                        icon: Icon(_obscure
                            ? Icons.visibility_outlined
                            : Icons.visibility_off_outlined),
                        onPressed: () => setState(() => _obscure = !_obscure),
                      ),
                    ),
                  ),
                  const SizedBox(height: 10),
                  SwitchListTile(
                    contentPadding: EdgeInsets.zero,
                    value: _autoUnlock,
                    onChanged: _saving
                        ? null
                        : (v) => setState(() => _autoUnlock = v),
                    title: const Text('连上锁屏时自动解锁'),
                    subtitle: const Text(
                        '每次会话最多自动尝试 1 次，失败立即退回手动输入以防触发 Windows 锁号'),
                  ),
                  if (_hasExisting)
                    Align(
                      alignment: Alignment.centerLeft,
                      child: TextButton.icon(
                        onPressed: _saving ? null : _clearSecret,
                        icon: Icon(Icons.delete_outline,
                            size: 18, color: theme.danger),
                        label: Text('清除已保存密码',
                            style: TextStyle(color: theme.danger)),
                      ),
                    ),
                ],
              ),
            ),
      actions: [
        TextButton(
          onPressed: _saving ? null : () => Navigator.pop(context),
          child: const Text('取消'),
        ),
        FilledButton(
          onPressed: _saving ? null : _save,
          child: const Text('保存'),
        ),
      ],
    );
  }
}
