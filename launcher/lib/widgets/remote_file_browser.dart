// SPDX-License-Identifier: GPL-3.0-only

import 'dart:io';

import 'package:file_selector/file_selector.dart';
import 'package:flutter/material.dart';

import '../app.dart';
import '../models/device.dart';
import '../services/file_transfer_service.dart';
import '../services/remote_fs_service.dart';
import '../services/secure_store.dart';

/// Responsive bidirectional file browser & transfer queue (M5.1):
/// - Wide (Windows): dual-pane local + remote explorer with live transfer queue.
/// - Narrow (Android): remote directory browser + system picker upload & download.
class RemoteFileBrowserDialog extends StatefulWidget {
  const RemoteFileBrowserDialog({
    super.key,
    required this.device,
    required this.secureStore,
  });

  final Device device;
  final SecureStore secureStore;

  @override
  State<RemoteFileBrowserDialog> createState() =>
      _RemoteFileBrowserDialogState();
}

class _RemoteFileBrowserDialogState extends State<RemoteFileBrowserDialog> {
  final _client = const RemoteFsClient();
  final _queue = FileTransferQueue();
  final _codeCtrl = TextEditingController();

  String? _code;
  bool _loading = true;
  String? _error;

  // Remote pane state
  List<RemoteFsRoot> _roots = const [];
  String _selectedRootId = '';
  String _remotePath = '';
  List<RemoteFsEntry> _remoteEntries = const [];

  // Local pane state (Windows dual-pane)
  late Directory _localDir = _defaultLocalDir();
  List<FileSystemEntity> _localEntries = const [];

  Uri get _baseUri =>
      Uri.http('${widget.device.meshAddress}:$fileTransferPort');

  static Directory _defaultLocalDir() {
    final home = Platform.environment['USERPROFILE'] ??
        Platform.environment['HOME'] ??
        Directory.current.path;
    final desktop = Directory('$home${Platform.pathSeparator}Desktop');
    if (desktop.existsSync()) return desktop;
    return Directory(home);
  }

  @override
  void initState() {
    super.initState();
    if (Platform.isWindows) _loadLocal();
    _initRemote();
  }

  @override
  void dispose() {
    _codeCtrl.dispose();
    _queue.dispose();
    super.dispose();
  }

  void _loadLocal() {
    try {
      final list = _localDir.listSync(followLinks: false);
      list.sort((a, b) {
        final aDir = a is Directory;
        final bDir = b is Directory;
        if (aDir != bDir) return aDir ? -1 : 1;
        return _baseName(a.path)
            .toLowerCase()
            .compareTo(_baseName(b.path).toLowerCase());
      });
      setState(() => _localEntries = list);
    } on FileSystemException {
      setState(() => _localEntries = const []);
    }
  }

  Future<void> _initRemote() async {
    final saved = await widget.secureStore.readTransferCode(widget.device.id);
    if (!mounted) return;
    if (saved != null && validTransferCode(saved)) {
      _code = saved;
      _codeCtrl.text = saved;
      await _loadRoots();
    } else {
      setState(() => _loading = false);
    }
  }

  Future<void> _saveCodeAndConnect() async {
    final entered = _codeCtrl.text.trim();
    if (!validTransferCode(entered)) {
      setState(() => _error = '请输入有效的文件接收码。');
      return;
    }
    await widget.secureStore.writeTransferCode(widget.device.id, entered);
    _code = entered;
    await _loadRoots();
  }

  Future<void> _loadRoots() async {
    final code = _code;
    if (code == null) return;
    setState(() {
      _loading = true;
      _error = null;
    });
    try {
      final roots = await _client.listRoots(_baseUri, code);
      if (!mounted) return;
      _roots = roots;
      if (roots.isNotEmpty) {
        _selectedRootId = roots.first.id;
        _remotePath = '';
        await _loadRemoteEntries();
      } else {
        setState(() {
          _loading = false;
          _error = '对方未配置可浏览目录。';
        });
      }
    } on Exception catch (e) {
      if (mounted) {
        setState(() {
          _loading = false;
          _error = '$e';
        });
      }
    }
  }

  Future<void> _loadRemoteEntries() async {
    final code = _code;
    if (code == null || _selectedRootId.isEmpty) return;
    setState(() {
      _loading = true;
      _error = null;
    });
    try {
      final entries = await _client.listDirectory(
        _baseUri,
        code,
        rootId: _selectedRootId,
        relativePath: _remotePath,
      );
      if (!mounted) return;
      setState(() {
        _remoteEntries = entries;
        _loading = false;
      });
    } on Exception catch (e) {
      if (mounted) {
        setState(() {
          _loading = false;
          _error = '$e';
        });
      }
    }
  }

  void _enqueueUpload(File file) {
    final code = _code;
    if (code == null || _selectedRootId.isEmpty) return;
    final name = _baseName(file.path);
    final size = file.existsSync() ? file.lengthSync() : 0;
    final rootId = _selectedRootId;
    final relDir = _remotePath;
    _queue.enqueue(
      direction: TransferDirection.upload,
      fileName: name,
      totalBytes: size,
      run: (onProgress, isCancelled) async {
        await _client.uploadFile(
          _baseUri,
          code,
          rootId: rootId,
          relativeDir: relDir,
          source: file,
          onProgress: onProgress,
          isCancelled: isCancelled,
        );
        if (mounted) await _loadRemoteEntries();
      },
    );
  }

  Future<void> _pickAndUpload() async {
    final picked = await openFiles();
    for (final xfile in picked) {
      if (xfile.path.isNotEmpty) {
        _enqueueUpload(File(xfile.path));
      }
    }
  }

  Future<void> _enqueueDownload(RemoteFsEntry entry) async {
    final code = _code;
    if (code == null || _selectedRootId.isEmpty || entry.isDir) return;
    final targetDir = Platform.isWindows
        ? _localDir
        : Directory('${Directory.systemTemp.path}${Platform.pathSeparator}lulu_downloads');
    final dest = File('${targetDir.path}${Platform.pathSeparator}${entry.name}');
    final rel =
        _remotePath.isEmpty ? entry.name : '$_remotePath/${entry.name}';
    final rootId = _selectedRootId;
    _queue.enqueue(
      direction: TransferDirection.download,
      fileName: entry.name,
      totalBytes: entry.size,
      run: (onProgress, isCancelled) async {
        await _client.downloadFile(
          _baseUri,
          code,
          rootId: rootId,
          relativePath: rel,
          destination: dest,
          onProgress: onProgress,
          isCancelled: isCancelled,
        );
        if (mounted && Platform.isWindows) _loadLocal();
      },
    );
  }

  Future<void> _createRemoteFolder() async {
    final code = _code;
    if (code == null || _selectedRootId.isEmpty) return;
    final ctrl = TextEditingController();
    final name = await showDialog<String>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('新建远端文件夹'),
        content: TextField(
          controller: ctrl,
          autofocus: true,
          decoration: const InputDecoration(labelText: '文件夹名称'),
        ),
        actions: [
          TextButton(
              onPressed: () => Navigator.pop(context),
              child: const Text('取消')),
          FilledButton(
              onPressed: () => Navigator.pop(context, ctrl.text.trim()),
              child: const Text('创建')),
        ],
      ),
    );
    ctrl.dispose();
    if (name == null || name.isEmpty || !mounted) return;
    try {
      await _client.createDirectory(
        _baseUri,
        code,
        rootId: _selectedRootId,
        relativePath: _remotePath,
        name: name,
      );
      await _loadRemoteEntries();
    } on Exception catch (e) {
      if (mounted) setState(() => _error = '$e');
    }
  }

  String _baseName(String path) {
    final parts =
        path.split(RegExp(r'[/\\]')).where((p) => p.isNotEmpty).toList();
    return parts.isEmpty ? path : parts.last;
  }

  String _formatSize(int bytes) {
    if (bytes < 1024) return '$bytes B';
    if (bytes < 1024 * 1024) return '${(bytes / 1024).toStringAsFixed(1)} KB';
    return '${(bytes / (1024 * 1024)).toStringAsFixed(1)} MB';
  }

  void _goRemoteUp() {
    if (_remotePath.isEmpty) return;
    final parts = _remotePath.split('/');
    parts.removeLast();
    _remotePath = parts.join('/');
    _loadRemoteEntries();
  }

  Widget _buildRemotePane(LuluTheme theme) {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Row(children: [
          const Icon(Icons.cloud_outlined, size: 17),
          const SizedBox(width: 6),
          Expanded(
            child: Text(
              '远端：/${_remotePath.isEmpty ? "" : _remotePath}',
              overflow: TextOverflow.ellipsis,
              style: LuluTheme.mono.copyWith(fontSize: 12),
            ),
          ),
          IconButton(
            tooltip: '上一级',
            icon: const Icon(Icons.arrow_upward, size: 18),
            onPressed: _remotePath.isEmpty ? null : _goRemoteUp,
          ),
          IconButton(
            tooltip: '新建文件夹',
            icon: const Icon(Icons.create_new_folder_outlined, size: 18),
            onPressed: _createRemoteFolder,
          ),
          IconButton(
            tooltip: '选择本机文件上传',
            icon: const Icon(Icons.upload_file_outlined, size: 18),
            onPressed: _pickAndUpload,
          ),
        ]),
        const Divider(height: 1),
        Expanded(
          child: _loading
              ? const Center(child: CircularProgressIndicator(strokeWidth: 2))
              : _remoteEntries.isEmpty
                  ? Center(
                      child: Text('空文件夹', style: TextStyle(color: theme.muted)))
                  : ListView.separated(
                      itemCount: _remoteEntries.length,
                      separatorBuilder: (_, __) => const Divider(height: 1),
                      itemBuilder: (context, idx) {
                        final item = _remoteEntries[idx];
                        return ListTile(
                          dense: true,
                          leading: Icon(
                            item.isDir
                                ? Icons.folder_outlined
                                : Icons.insert_drive_file_outlined,
                            size: 19,
                          ),
                          title: Text(item.name,
                              maxLines: 1, overflow: TextOverflow.ellipsis),
                          subtitle: item.isDir
                              ? null
                              : Text(_formatSize(item.size),
                                  style: LuluTheme.mono.copyWith(
                                      fontSize: 11, color: theme.muted)),
                          trailing: item.isDir
                              ? null
                              : IconButton(
                                  tooltip: '下载到本机',
                                  icon: const Icon(Icons.download_outlined,
                                      size: 18),
                                  onPressed: () => _enqueueDownload(item),
                                ),
                          onTap: item.isDir
                              ? () {
                                  _remotePath = _remotePath.isEmpty
                                      ? item.name
                                      : '$_remotePath/${item.name}';
                                  _loadRemoteEntries();
                                }
                              : null,
                        );
                      },
                    ),
        ),
      ],
    );
  }

  Widget _buildLocalPane(LuluTheme theme) {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Row(children: [
          const Icon(Icons.computer_outlined, size: 17),
          const SizedBox(width: 6),
          Expanded(
            child: Text(
              '本机：${_localDir.path}',
              overflow: TextOverflow.ellipsis,
              style: LuluTheme.mono.copyWith(fontSize: 12),
            ),
          ),
          IconButton(
            tooltip: '上一级',
            icon: const Icon(Icons.arrow_upward, size: 18),
            onPressed: () {
              final parent = _localDir.parent;
              if (parent.path != _localDir.path) {
                _localDir = parent;
                _loadLocal();
              }
            },
          ),
        ]),
        const Divider(height: 1),
        Expanded(
          child: ListView.separated(
            itemCount: _localEntries.length,
            separatorBuilder: (_, __) => const Divider(height: 1),
            itemBuilder: (context, idx) {
              final entity = _localEntries[idx];
              final isDir = entity is Directory;
              return ListTile(
                dense: true,
                leading: Icon(
                  isDir
                      ? Icons.folder_outlined
                      : Icons.insert_drive_file_outlined,
                  size: 19,
                ),
                title: Text(_baseName(entity.path),
                    maxLines: 1, overflow: TextOverflow.ellipsis),
                trailing: isDir
                    ? null
                    : IconButton(
                        tooltip: '上传到远端',
                        icon: const Icon(Icons.arrow_forward, size: 18),
                        onPressed: () => _enqueueUpload(File(entity.path)),
                      ),
                onTap: isDir
                    ? () {
                        _localDir = entity;
                        _loadLocal();
                      }
                    : null,
              );
            },
          ),
        ),
      ],
    );
  }

  @override
  Widget build(BuildContext context) {
    final theme = LuluTheme.of(context);
    final wide = MediaQuery.sizeOf(context).width >= 760 && Platform.isWindows;
    return AlertDialog(
      title: Text('${widget.device.displayName} · 双向文件管理'),
      content: SizedBox(
        width: wide ? 820 : 420,
        height: 480,
        child: _code == null
            ? Column(
                mainAxisSize: MainAxisSize.min,
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  Text(
                    '请输入对方电脑「让别人连接我 → 文件接收」中的接收码（仅保存在本机钥匙串）。',
                    style: TextStyle(fontSize: 12.5, color: theme.muted),
                  ),
                  const SizedBox(height: 12),
                  TextField(
                    controller: _codeCtrl,
                    obscureText: true,
                    autocorrect: false,
                    decoration: const InputDecoration(labelText: '文件接收码'),
                  ),
                  const SizedBox(height: 12),
                  FilledButton(
                    onPressed: _saveCodeAndConnect,
                    child: const Text('连接文件浏览'),
                  ),
                  if (_error case final msg?) ...[
                    const SizedBox(height: 8),
                    Text(msg, style: TextStyle(color: theme.danger, fontSize: 12)),
                  ],
                ],
              )
            : Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  if (_roots.length > 1)
                    Padding(
                      padding: const EdgeInsets.only(bottom: 8),
                      child: DropdownButton<String>(
                        value: _selectedRootId,
                        isDense: true,
                        items: [
                          for (final r in _roots)
                            DropdownMenuItem(value: r.id, child: Text(r.label)),
                        ],
                        onChanged: (id) {
                          if (id != null) {
                            _selectedRootId = id;
                            _remotePath = '';
                            _loadRemoteEntries();
                          }
                        },
                      ),
                    ),
                  Expanded(
                    child: wide
                        ? Row(children: [
                            Expanded(child: _buildLocalPane(theme)),
                            const VerticalDivider(width: 16),
                            Expanded(child: _buildRemotePane(theme)),
                          ])
                        : _buildRemotePane(theme),
                  ),
                  if (_error case final msg?)
                    Padding(
                      padding: const EdgeInsets.only(top: 6),
                      child: Text(msg,
                          style: TextStyle(color: theme.danger, fontSize: 12)),
                    ),
                  ValueListenableBuilder<List<TransferTask>>(
                    valueListenable: _queue.tasks,
                    builder: (context, tasks, _) {
                      if (tasks.isEmpty) return const SizedBox.shrink();
                      return Container(
                        margin: const EdgeInsets.only(top: 8),
                        padding: const EdgeInsets.all(8),
                        decoration: BoxDecoration(
                          color: theme.card,
                          borderRadius: BorderRadius.circular(10),
                          border: Border.all(color: theme.border),
                        ),
                        child: Column(
                          mainAxisSize: MainAxisSize.min,
                          crossAxisAlignment: CrossAxisAlignment.stretch,
                          children: [
                            for (final t in tasks.reversed.take(3))
                              Row(children: [
                                Icon(
                                  t.direction == TransferDirection.upload
                                      ? Icons.upload
                                      : Icons.download,
                                  size: 15,
                                ),
                                const SizedBox(width: 6),
                                Expanded(
                                  child: Text(
                                    '${t.fileName} · ${(t.progress * 100).round()}% (${t.status.name})',
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                    style: LuluTheme.mono.copyWith(fontSize: 11.5),
                                  ),
                                ),
                                if (t.status == TransferTaskStatus.running ||
                                    t.status == TransferTaskStatus.queued)
                                  IconButton(
                                    tooltip: '取消',
                                    constraints: const BoxConstraints(
                                        minWidth: 28, minHeight: 28),
                                    padding: EdgeInsets.zero,
                                    icon: const Icon(Icons.close, size: 15),
                                    onPressed: () => _queue.cancel(t.id),
                                  ),
                              ]),
                          ],
                        ),
                      );
                    },
                  ),
                ],
              ),
      ),
      actions: [
        if (_code != null)
          TextButton(
            onPressed: _loadRemoteEntries,
            child: const Text('刷新'),
          ),
        FilledButton(
          onPressed: () => Navigator.pop(context),
          child: const Text('关闭'),
        ),
      ],
    );
  }
}
