import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../app.dart';
import '../models/device.dart';
import '../models/quality_preset.dart';
import '../models/remote_shortcut.dart';
import '../services/adaptive_resolution_planner.dart';
import '../services/adaptive_stream_profile.dart';
import '../services/builtin_easytier_service.dart';
import '../services/builtin_mesh_service.dart';
import '../services/component_installer.dart';
import '../services/device_catalog_presenter.dart';
import '../services/device_store.dart';
import '../services/endpoint_selector.dart';
import '../services/file_transfer_host.dart';
import '../services/file_transfer_service.dart';
import '../services/host_control_service.dart';
import '../services/lan_discovery_service.dart';
import '../services/mesh_auto_wake_coordinator.dart';
import '../services/mesh_status_service.dart';
import '../services/moonlight_launcher.dart';
import '../services/power_service.dart';
import '../services/privacy_screen_service.dart';
import '../services/remote_preview_store.dart';
import '../services/secure_store.dart';
import '../services/session_control_service.dart';
import '../services/shortcut_store.dart';
import '../services/stream_profile_store.dart';
import '../services/sunshine_session_client.dart';
import '../services/wake_on_lan.dart';
import '../services/wake_relay_service.dart';
import '../services/windows_capsule_controller.dart';
import '../widgets/device_card.dart';
import '../widgets/file_transfer_dialog.dart';
import '../widgets/host_control_sheet.dart';
import '../widgets/lulu_ui.dart';
import '../widgets/mobile_device_tile.dart';
import '../widgets/power_settings.dart';
import '../widgets/quick_connect_tab.dart';
import '../widgets/remote_file_browser.dart';
import '../widgets/shortcut_editor_dialog.dart';
import '../widgets/unlock_secret_dialog.dart';
import '../widgets/wake_relay_settings.dart';
import '../widgets/windows_session_capsule.dart';
import 'add_device_screen.dart';
import 'device_detail_screen.dart';
import 'pairing_screen.dart';
import 'setup_checklist_screen.dart';
import 'this_computer_screen.dart';

enum _HomeTab { connect, host, settings, assist }

typedef _HostCheck = ({
  HostStatus status,
  String detail,
  Duration elapsed,
  String? hostUuid,
});

enum _AndroidConnectAction { builtIn, pair, settings, copy }

class HomeScreen extends StatefulWidget {
  const HomeScreen(
      {super.key,
      required this.themeMode,
      required this.onThemeChanged,
      this.machineSuffix,
      this.onResetActivation});

  final ThemeMode themeMode;
  final ValueChanged<ThemeMode> onThemeChanged;
  final String? machineSuffix;
  final VoidCallback? onResetActivation;

  @override
  State<HomeScreen> createState() => _HomeScreenState();
}

class _HomeScreenState extends State<HomeScreen> {
  final _deviceStore = DeviceStore();
  final _mesh = MeshStatusService();
  final _meshWake = MeshAutoWakeCoordinator();
  final _lanDiscovery = LanDiscoveryService();
  final _launcher = MoonlightLauncher();
  final _secureStore = SecureStore();
  final _previewStore = RemotePreviewStore.instance;
  final _sunshineSessions = SunshineSessionClient();
  final _profileStore = StreamProfileStore();
  final _shortcutStore = ShortcutStore();
  final _endpointSelector = EndpointSelector();
  final _sessionControl = const SessionControlClient();
  final _hostControlClient = const HostControlClient();
  final _capsule = WindowsCapsuleController();

  List<Device> _devices = [];
  Map<String, _HostCheck> _status = {};
  Map<String, File> _previews = {};
  bool _savePreviews = false;
  String? _selectedGroup;
  QualityPreset _preset = QualityPreset.office1080;
  List<RemoteShortcut> _shortcuts = List<RemoteShortcut>.of(RemoteShortcut.defaults);
  String? _connectingId;
  final _waking = <String>{};
  bool _loading = true;
  bool _saving = false;
  Timer? _statusTimer;
  int _statusRefresh = 0;
  _HomeTab _tab = _HomeTab.connect;
  bool _manualRefresh = false;
  bool _onlineExpanded = true;
  bool _offlineExpanded = true;
  String? _connectStage;

  @override
  void initState() {
    super.initState();
    unawaited(_load());
    _statusTimer = Timer.periodic(const Duration(seconds: 5), (_) {
      unawaited(_refreshStatus());
    });
  }

  @override
  void dispose() {
    _statusTimer?.cancel();
    _capsule.dispose();
    super.dispose();
  }

  Future<void> _load() async {
    final devices = await _deviceStore.load();
    final savePreviews = await _previewStore.isEnabled();
    final preset = await _profileStore.load();
    final shortcuts = await _shortcutStore.load();
    final previews = savePreviews
        ? await _previewStore.loadAll(devices.map((device) => device.id))
        : const <String, File>{};
    if (!mounted) return;
    setState(() {
      _devices = devices;
      _savePreviews = savePreviews;
      _preset = preset;
      _shortcuts = shortcuts;
      _previews = previews;
      _loading = false;
    });
    await _refreshStatus();
  }

  void _updatePreset(QualityPreset next) {
    setState(() => _preset = next);
    unawaited(_profileStore.save(next));
  }

  Future<void> _openShortcutEditor() async {
    final updated = await showDialog<List<RemoteShortcut>>(
      context: context,
      builder: (_) => ShortcutEditorDialog(initial: _shortcuts),
    );
    if (mounted && updated != null) {
      setState(() => _shortcuts = updated);
    }
  }

  Future<void> _openFileBrowser(Device device) async {
    await showDialog<void>(
      context: context,
      builder: (_) => RemoteFileBrowserDialog(
        device: device,
        secureStore: _secureStore,
      ),
    );
  }

  Future<void> _capsuleAction(
    Future<void> Function(Device device, String code, Uri baseUri) action,
  ) async {
    final device = _capsule.value.activeDevice;
    if (device == null) return;
    final code = await _secureStore.readPowerCode(device.id);
    if (code == null || !validTransferCode(code)) {
      _capsule.showHint('请先在主机协作控制保存控制码');
      return;
    }
    try {
      await action(
        device,
        code,
        Uri.http('${device.meshAddress}:$fileTransferPort'),
      );
    } on Exception {
      _capsule.showHint('协作操作失败，请检查主机伴侣服务');
    }
  }

  Future<void> _openHostControl(Device device) async {
    await showDialog<void>(
      context: context,
      builder: (_) => HostControlSheet(
        device: device,
        secureStore: _secureStore,
        onSaveWakeMac: (mac) async {
          final updated = device.copyWith(wakeMac: mac);
          await _deviceStore.updateDevice(updated);
          if (mounted) {
            setState(() => _devices = [
                  for (final saved in _devices)
                    if (saved.id == updated.id) updated else saved,
                ]);
          }
        },
      ),
    );
  }

  Future<void> _openUnlockSettings(Device device) async {
    final updated = await showDialog<Device>(
      context: context,
      builder: (_) => UnlockSecretDialog(
        device: device,
        secureStore: _secureStore,
      ),
    );
    if (updated == null || !mounted) return;
    await _deviceStore.updateDevice(updated);
    if (mounted) {
      setState(() => _devices = [
            for (final saved in _devices)
              if (saved.id == updated.id) updated else saved,
          ]);
      _snack('已更新「${updated.displayName}」的锁屏解锁设置。');
    }
  }

  Future<void> _refreshStatus() async {
    if (_devices.isEmpty || _connectingId != null) return;
    final devices = _devices;
    final refresh = ++_statusRefresh;
    final entries = await Future.wait(devices.map((device) async {
      return MapEntry(device.id, await _measureHostCheck(device));
    }));
    if (mounted && identical(devices, _devices) && refresh == _statusRefresh) {
      setState(() => _status = Map.fromEntries(entries));
    }
  }

  Future<_HostCheck> _measureHostCheck(Device device) async {
    final watch = Stopwatch()..start();
    final result = await _mesh.diagnose(device);
    return (
      status: result.status,
      detail: result.detail,
      elapsed: watch.elapsed,
      hostUuid: result.hostUuid,
    );
  }

  Future<void> _wake(Device device) async {
    final mac = device.wakeMac;
    if (mac == null || _busy || _waking.contains(device.id)) return;
    setState(() => _waking.add(device.id));
    final relay = device.wakeRelayAddress;
    try {
      if (relay == null) {
        await WakeOnLan.send(mac);
      } else {
        if (!isPrivateTransferAddress(relay)) {
          throw const WakeRelayException('请检查转发电脑的组网 IPv4。');
        }
        final code = await askWakeRelayCode(context, relay);
        if (!mounted || code == null) return;
        await WakeRelayClient(relay, code).wake(mac);
        if (mounted) showLuluSnack(context, '转发电脑已发送唤醒包，正在等待上线。');
      }
      final result = await WakeOnLan.waitForSunshine(
        probe: () =>
            _mesh.check(device).then((status) => status == HostStatus.online),
        cancelled: () => !mounted,
      );
      if (!mounted) return;
      if (result == WakeResult.online) {
        ++_statusRefresh;
        final check = await _measureHostCheck(device);
        if (!mounted) return;
        setState(() => _status[device.id] = check);
        if (check.status == HostStatus.online) {
          showLuluSnack(context, '电脑已上线，正在自动连接…');
          setState(() => _waking.remove(device.id));
          unawaited(_connect(device));
          return;
        }
        showLuluSnack(context, '电脑有过响应，目前远程服务仍未就绪。');
      } else if (result == WakeResult.timedOut) {
        showLuluSnack(
            context,
            relay == null
                ? WakeOnLan.timeoutMessage
                : WakeOnLan.relayTimeoutMessage);
      }
    } on WakeRelayException catch (error) {
      if (mounted) showLuluSnack(context, '唤醒转发失败。${error.message}');
    } on SocketException {
      if (mounted) showLuluSnack(context, '唤醒包发送失败。请检查本机的局域网连接。');
    } on FormatException {
      if (mounted) showLuluSnack(context, '请在编辑电脑中检查有线网卡 MAC 地址。');
    } finally {
      if (mounted) setState(() => _waking.remove(device.id));
    }
  }

  Future<_HostCheck> _checkConnection(Device device) async {
    ++_statusRefresh;
    var check = await _measureHostCheck(device);
    if (check.status != HostStatus.online && mounted) {
      await Future<void>.delayed(const Duration(seconds: 1));
      if (!mounted) return check;
      check = await _measureHostCheck(device);
    }
    if (!mounted) return check;
    setState(() => _status[device.id] = check);
    if (check.status != HostStatus.online) {
      throw MoonlightLaunchException(
        '连不上「${device.name}」（${device.meshAddress}:${device.sunshinePort}）。${check.detail}',
      );
    }
    return check;
  }

  Future<void> _connect(
    Device device, {
    bool viewOnly = false,
    int? overrideAppId,
    String? overrideAppName,
  }) async {
    if (_connectingId != null || _saving) return;
    setState(() {
      _connectingId = device.id;
      _connectStage = '正在检查连接通道…';
    });
    var targetDevice = device;
    try {
      if (Platform.isAndroid) {
        final wake = await _meshWake.ensureReadyFor(
          targetDevice.meshAddress,
          onStage: (stage) {
            if (mounted) setState(() => _connectStage = stage);
          },
        );
        if (!mounted) return;
        if (!wake.canProceed) {
          if (wake.message case final msg?) _snack(msg);
          if (wake.outcome == MeshWakeOutcome.needsLogin) {
            _selectTab(_HomeTab.settings);
          }
          return;
        }
      }
      if (Platform.isAndroid &&
          !targetDevice.candidateAddresses
              .any((addr) => NetworkKind.detect(addr) == NetworkKind.lan)) {
        final discovered = await _lanDiscovery.discover(timeoutMs: 650);
        if (discovered.isNotEmpty) {
          targetDevice = LanDiscoveryService.mergeDiscoveredCandidates(
            targetDevice,
            discovered,
          );
        }
      }
      if (targetDevice.candidateAddresses.length > 1) {
        if (mounted) setState(() => _connectStage = '正在探测最快直连线路…');
        final selected = await _endpointSelector.selectBest(targetDevice);
        if (selected != null) {
          targetDevice = selected.applyTo(targetDevice);
        }
      }
      if (!mounted) return;
      if (Platform.isAndroid) {
        await _connectAndroidBuiltIn(
          targetDevice,
          viewOnly: viewOnly,
          overrideAppId: overrideAppId,
          overrideAppName: overrideAppName,
        );
      } else if (Platform.isWindows) {
        await _connectWindows(targetDevice);
      } else {
        _snack('这个平台还不支持一键连接，请用 Windows 或安卓。');
      }
    } on MoonlightNotInstalledException catch (e) {
      _snack(e.message);
    } on MoonlightLaunchException catch (e) {
      _snack(e.message);
    } on SunshineSessionException catch (e) {
      if (e.needsPairing) {
        _snack(e.message);
        if (mounted) {
          setState(() {
            _connectingId = null;
            _connectStage = null;
          });
          await _openPairing(targetDevice);
        }
        return;
      }
      _snack(e.message);
    } catch (e) {
      _snack('连接失败：$e');
    } finally {
      if (mounted) {
        setState(() {
          _connectingId = null;
          _connectStage = null;
        });
      }
    }
  }

  Future<void> _connectAndroidBuiltIn(
    Device device, {
    bool viewOnly = false,
    int? overrideAppId,
    String? overrideAppName,
  }) async {
    var activeDevice = device;
    var activeViewOnly = viewOnly;
    var activeOverrideAppId = overrideAppId;
    var activeOverrideAppName = overrideAppName;
    var consecutiveAutoReconnects = 0;
    var manualPresetOverride = false;
    while (mounted) {
      if (consecutiveAutoReconnects > 0) {
        final wake = await _meshWake.ensureReadyFor(
          activeDevice.meshAddress,
          onStage: (stage) {
            if (mounted) setState(() => _connectStage = stage);
          },
        );
        if (!mounted) return;
        if (!wake.canProceed) {
          if (wake.message case final msg?) _snack(msg);
          return;
        }
      }
      final prepFuture = Future.wait<Object?>([
        _launcher.getBuiltInLaunchQueryParameters(),
        _secureStore.readUnlockSecret(activeDevice.id),
        _secureStore.readPowerCode(activeDevice.id),
      ]);
      final prep = await prepFuture;
      final extraQuery = (prep[0] as String?) ?? '';
      final unlockSecret = prep[1] as String?;
      final rawPowerCode = prep[2] as String?;
      final controlCode =
          rawPowerCode != null && validTransferCode(rawPowerCode)
              ? rawPowerCode
              : null;

      // Probe optional 47995 lock state in parallel with Sunshine handshake (strict 600ms cap)
      final lockStateFuture = controlCode == null
          ? Future<bool>.value(false)
          : _sessionControl
              .fetchLockState(
                Uri.http('${activeDevice.meshAddress}:$fileTransferPort'),
                controlCode,
              )
              .timeout(const Duration(milliseconds: 600))
              .then((s) => s.locked == true)
              .catchError((_) => false);

      final session = await _sunshineSessions.startOrResume(
        device: activeDevice,
        preset: _preset,
        extraQueryParameters: extraQuery,
        overrideAppId: activeOverrideAppId,
        overrideAppName: activeOverrideAppName,
        fastDirectTls: activeDevice.paired,
        adaptPreset: (rtt) {
          final decision = AdaptiveStreamProfile.adapt(
            preferred: _preset,
            measuredRtt: rtt,
            forcePreferred: manualPresetOverride,
          );
          return (preset: decision.effectivePreset, note: decision.reason);
        },
        onStage: (stage) {
          if (mounted) setState(() => _connectStage = stage);
        },
      );
      if (!mounted) return;
      if (session.adaptationNote case final note?) {
        _snack(note);
      }
      final hostLocked = await lockStateFuture;
      if (!mounted) return;
      final now = DateTime.now();
      final updated = activeDevice.copyWith(
        paired: true,
        appId: activeOverrideAppId == null ? session.appId : activeDevice.appId,
        lastConnectedAt: now,
      );
      unawaited(_deviceStore.updateDevice(updated));
      activeDevice = updated;
      if (mounted) {
        setState(() => _devices = [
              for (final saved in _devices)
                if (saved.id == updated.id) updated else saved,
            ]);
      }

      final previewPath =
          _savePreviews ? _previewStore.previewPathFor(activeDevice.id) : null;
      final sessionStartedAt = DateTime.now();
      final outcome = await _launcher.launchBuiltInAndroidStream(
        session,
        savePreview: _savePreviews,
        previewPath: previewPath,
        viewOnly: activeViewOnly,
        customShortcutsJson: ShortcutStore.encodeList(_shortcuts),
        unlockSecret: unlockSecret,
        autoUnlock: activeDevice.autoUnlockEnabled,
        hostLocked: hostLocked,
        canLockHost: controlCode != null,
        controlCode: controlCode,
        autoReconnectAttempt: consecutiveAutoReconnects,
      );
      if (!mounted) return;
      if (outcome.previewSaved && _savePreviews) {
        final previews =
            await _previewStore.loadAll(_devices.map((item) => item.id));
        if (mounted) setState(() => _previews = previews);
      }
      if (outcome.lockHostOnExit && controlCode != null) {
        try {
          await _sessionControl.lockNow(
            Uri.http('${activeDevice.meshAddress}:$fileTransferPort'),
            controlCode,
          );
          if (mounted) _snack('已锁屏「${activeDevice.displayName}」。');
        } on Exception {
          if (mounted) _snack('远程锁屏请求未完成，请确认主机伴侣服务已开启。');
        }
      }
      final nextPresetId = outcome.reconnectPresetId;
      final nextCodec = outcome.reconnectCodec;
      if (nextPresetId != null || nextCodec != null) {
        final base = (nextPresetId != null ? QualityPreset.byId(nextPresetId) : null) ??
            _preset;
        final codec = nextCodec != null
            ? VideoCodecPreference.fromName(nextCodec)
            : _preset.codec;
        _updatePreset(base.copyWith(fps: _preset.fps, codec: codec));
        if (outcome.autoReconnect) {
          final ranLongEnough =
              DateTime.now().difference(sessionStartedAt).inSeconds >= 20;
          consecutiveAutoReconnects =
              ranLongEnough ? 1 : (consecutiveAutoReconnects + 1);
          await Future<void>.delayed(const Duration(milliseconds: 800));
        } else {
          consecutiveAutoReconnects = 0;
          manualPresetOverride = true;
          activeViewOnly = false;
        }
        continue;
      }
      if (outcome.error case final message? when message.isNotEmpty) {
        _snack(message);
      }
      return;
    }
  }

  Future<void> _connectWindows(Device device) async {
    var client = await _launcher.findWindowsClient();
    if (!mounted) return;
    if (client == null) {
      _snack('正在准备 Windows 连接组件。如有管理员确认，请点「是」。');
      final result = await ComponentInstaller().prepareWindowsController();
      client = await _launcher.findWindowsClient();
      if (!mounted) return;
      if (client == null) throw MoonlightLaunchException(result);
    }

    // Old device cards may be paired only with LULU's client certificate.
    // Ask the exact Moonlight profile we will use for streaming every time.
    var apps = await client.listApps(device);
    if (!mounted) return;
    if (apps == null) {
      await _checkConnection(device);
      if (!mounted) return;
      final accepted = await showDialog<bool>(
        context: context,
        builder: (context) => AlertDialog(
          title: Text('首次连接 ${device.name}'),
          content: const Text(
            'LULU 会用已保存的地址打开 Moonlight 配对窗口。请在被控电脑上，将窗口显示的 PIN 填入 LULU 的托盘配对提醒，或在 Sunshine 管理页提交。配对窗口显示成功后，关闭它即可继续。',
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.pop(context, false),
              child: const Text('取消'),
            ),
            FilledButton(
              onPressed: () => Navigator.pop(context, true),
              child: const Text('打开配对窗口'),
            ),
          ],
        ),
      );
      if (!mounted || accepted != true) return;
      await client.pair(device);
      if (!mounted) return;
      apps = await client.listApps(device);
      if (!mounted) return;
      if (apps == null) {
        await _checkConnection(device);
        throw const MoonlightLaunchException('配对还没完成。请重新连接，并在被控电脑上确认 PIN。');
      }
    }

    if (!device.paired) {
      final updated = device.copyWith(paired: true);
      await _deviceStore.updateDevice(updated);
      if (!mounted) return;
      setState(() => _devices = [
            for (final saved in _devices)
              if (saved.id == updated.id) updated else saved,
          ]);
    }
    if (!apps.any((app) => app.toLowerCase() == device.appName.toLowerCase())) {
      throw MoonlightLaunchException(
          '「${device.name}」未提供「${device.appName}」。请核对 Sunshine 的应用列表，或编辑此电脑的应用名。');
    }
    final process = await client.stream(device, _preset);
    final error = StringBuffer();
    final stderr = process.stderr
        .transform(const Utf8Decoder(allowMalformed: true))
        .forEach((chunk) {
      if (error.length < 8192) error.write(chunk);
    });
    unawaited(process.stdout.drain<void>());
    final exit = process.exitCode;
    final earlyExit = await exit.then<int?>((code) => code).timeout(
          const Duration(seconds: 3),
          onTimeout: () => null,
        );
    if (earlyExit != null) {
      throw MoonlightLaunchException(
          await _windowsExitMessage(earlyExit, stderr, error));
    }
    final rawPowerCode = await _secureStore.readPowerCode(device.id);
    final hasControlCode =
        rawPowerCode != null && validTransferCode(rawPowerCode);
    if (mounted) {
      await _capsule.enterSession(device, hasControlCode: hasControlCode);
    }
    unawaited(exit.then((code) async {
      if (mounted) await _capsule.exitSession();
      if (code != 0) _snack(await _windowsExitMessage(code, stderr, error));
    }));
  }

  Future<String> _windowsExitMessage(
    int code,
    Future<void> stderr,
    StringBuffer error,
  ) async {
    await stderr;
    final message = error.toString().trim();
    return message.isEmpty ? 'Moonlight 已退出（退出码 $code）。' : message;
  }

  Future<void> _powerAction(Device device, PowerAction action) async {
    if (!isPrivateTransferAddress(device.meshAddress)) {
      showLuluSnack(context, '请使用被控电脑的组网 IPv4 地址。');
      return;
    }
    final store = SecureStore();
    var saved = '';
    try {
      saved = await store.readPowerCode(device.id) ?? '';
    } on Exception {
      // The operator can still enter the code manually.
    }
    if (!mounted) return;
    final code = await showDialog<String>(
        context: context,
        builder: (_) => PowerConfirmation(
            action: action, deviceName: device.name, code: saved));
    if (code == null || !mounted) return;
    try {
      await const PowerClient().submit(
          Uri(scheme: 'http', host: device.meshAddress, port: fileTransferPort),
          code,
          action);
      if (mounted) showLuluSnack(context, '被控电脑已接收${action.label}请求。');
      try {
        await store.writePowerCode(device.id, code);
      } on Exception {
        // The command result is independent of saving the authorization.
      }
    } on FileTransferFailure catch (error) {
      if (mounted) showLuluSnack(context, error.message);
    }
  }

  Future<void> _disconnectWindows(Device device) async {
    if (_connectingId != null || _saving) return;
    setState(() => _connectingId = device.id);
    try {
      await _launcher.quitWindows(device);
      _snack('已请求断开 ${device.name}。');
    } catch (e) {
      _snack('断开连接失败：$e');
    } finally {
      if (mounted) setState(() => _connectingId = null);
    }
  }

  Future<void> _showAndroidHelp(Device device) async {
    if (!mounted || _busy) return;
    final action = await showModalBottomSheet<_AndroidConnectAction>(
      context: context,
      showDragHandle: true,
      isScrollControlled: true,
      builder: (context) {
        final theme = LuluTheme.of(context);
        return SafeArea(
          top: false,
          child: SingleChildScrollView(
            padding: const EdgeInsets.fromLTRB(20, 0, 20, 20),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                const Text('连接帮助（单 APK 内置引擎）',
                    style:
                        TextStyle(fontSize: 16, fontWeight: FontWeight.w600)),
                const SizedBox(height: 8),
                Text(WindowsMoonlight.endpoint(device),
                    style: LuluTheme.mono.copyWith(color: theme.muted)),
                const SizedBox(height: 8),
                Text(
                  '本应用已内置 Moonlight 串流内核与 Tailscale/Headscale 组网，无需外部 Moonlight。同 Wi-Fi 局域网可直接连接；跨网请先在「连接设置 → 内置跨网组网」登录上线。',
                  style: TextStyle(color: theme.muted, fontSize: 13),
                ),
                const SizedBox(height: 16),
                FilledButton(
                    onPressed: () =>
                        Navigator.pop(context, _AndroidConnectAction.builtIn),
                    child: const Text('使用内置引擎连接')),
                OutlinedButton(
                    onPressed: () =>
                        Navigator.pop(context, _AndroidConnectAction.pair),
                    child: const Text('重新配对（4 位 PIN）')),
                OutlinedButton(
                    onPressed: () =>
                        Navigator.pop(context, _AndroidConnectAction.settings),
                    child: const Text('打开内置跨网组网 / 连接设置')),
                TextButton(
                    onPressed: () =>
                        Navigator.pop(context, _AndroidConnectAction.copy),
                    child: const Text('复制电脑地址')),
              ],
            ),
          ),
        );
      },
    );
    if (!mounted) return;
    switch (action) {
      case _AndroidConnectAction.builtIn:
        await _connect(device);
      case _AndroidConnectAction.pair:
        await _openPairing(device);
      case _AndroidConnectAction.settings:
        _selectTab(_HomeTab.settings);
      case _AndroidConnectAction.copy:
        await Clipboard.setData(
            ClipboardData(text: WindowsMoonlight.endpoint(device)));
        if (mounted) showLuluSnack(context, '已复制电脑地址。', success: true);
      case null:
        break;
    }
  }

  Future<void> _addMeshPeer(BuiltInMeshPeer peer) async {
    if (_saving) return;
    final alreadyExists = _devices.any(
      (d) =>
          d.meshAddress == peer.ip || d.alternateAddresses.contains(peer.ip),
    );
    if (alreadyExists) {
      _snack('设备 ${peer.displayName}（${peer.ip}）已在列表中。');
      _selectTab(_HomeTab.connect);
      return;
    }
    final newDevice = Device(
      id: DateTime.now().microsecondsSinceEpoch.toString(),
      name: peer.displayName,
      meshAddress: peer.ip,
      network: NetworkKind.tailscale,
    );
    await _saveDeviceChange(() => _deviceStore.save([..._devices, newDevice]));
    if (!mounted) return;
    showLuluSnack(
      context,
      '已添加 ${peer.displayName}（${peer.ip}），点击卡片即可配对连接。',
      success: true,
    );
    _selectTab(_HomeTab.connect);
  }

  Future<void> _addEasyTierPeer(BuiltInEasyTierPeer peer) async {
    if (_saving) return;
    final alreadyExists = _devices.any(
      (d) =>
          d.meshAddress == peer.ip || d.alternateAddresses.contains(peer.ip),
    );
    if (alreadyExists) {
      _snack('设备 ${peer.displayName}（${peer.ip}）已在列表中。');
      _selectTab(_HomeTab.connect);
      return;
    }
    final newDevice = Device(
      id: DateTime.now().microsecondsSinceEpoch.toString(),
      name: peer.displayName,
      meshAddress: peer.ip,
      network: NetworkKind.easytier,
    );
    await _saveDeviceChange(() => _deviceStore.save([..._devices, newDevice]));
    if (!mounted) return;
    showLuluSnack(
      context,
      '已添加 EasyTier 设备 ${peer.displayName}（${peer.ip}），点击卡片即可配对连接。',
      success: true,
    );
    _selectTab(_HomeTab.connect);
  }

  Future<void> _openPairing(Device device) async {
    if (_saving || _connectingId != null) return;
    final updated = await _openDeviceForm(
        (dialog) => PairingScreen(device: device, dialog: dialog));
    if (mounted && updated != null) {
      await _saveDeviceChange(() => _deviceStore.updateDevice(updated));
    }
  }

  Future<Device?> _openAddDevice([Device? existing]) async {
    if (_saving || _connectingId != null) return null;
    final device = await _openDeviceForm(
        (dialog) => AddDeviceScreen(device: existing, dialog: dialog));
    if (!mounted || device == null) return null;
    await _saveDeviceChange(() async {
      if (existing == null) {
        await _deviceStore.save([..._devices, device]);
      } else {
        if (existing.meshAddress != device.meshAddress ||
            existing.sunshinePort != device.sunshinePort ||
            existing.webPort != device.webPort) {
          await _secureStore.deleteDeviceSecrets(device.id);
        }
        await _deviceStore.updateDevice(device);
      }
    });
    return device;
  }

  Future<Device> _toggleDeviceFavorite(Device device, bool favorite) async {
    final updated = device.copyWith(favorite: favorite);
    await _deviceStore.updateDevice(updated);
    if (mounted) {
      setState(() => _devices = [
            for (final saved in _devices)
              if (saved.id == updated.id) updated else saved,
          ]);
    }
    return updated;
  }

  Future<void> _handleQuickConnect(QuickConnectTarget target) async {
    if (target.portWarning case final warning?) {
      _snack(warning);
    }
    Device? matched;
    for (final saved in _devices) {
      if (saved.meshAddress.toLowerCase() == target.host.toLowerCase() &&
          saved.sunshinePort == target.sunshinePort) {
        matched = saved;
        break;
      }
    }
    if (matched != null) {
      await _connect(matched);
      return;
    }
    final created = Device(
      id: DateTime.now().microsecondsSinceEpoch.toString(),
      name: target.host,
      meshAddress: target.host,
      sunshinePort: target.sunshinePort,
      webPort: target.sunshinePort + 1,
      network: NetworkKind.detect(target.host) ?? NetworkKind.tailscale,
    );
    await _saveDeviceChange(() => _deviceStore.save([..._devices, created]));
    if (!mounted) return;
    await _connect(created);
  }

  Future<void> _openMobileDeviceDetail(Device device) async {
    await Navigator.of(context).push<void>(
      MaterialPageRoute(
        builder: (_) => DeviceDetailScreen(
          device: device,
          status: _status[device.id]?.status,
          responseTime: _status[device.id]?.elapsed,
          previewFile: _previews[device.id],
          onConnect: () => _connect(device),
          onWatchOnly: () => _connect(device, viewOnly: true),
          onBrowseFiles: () => _openFileBrowser(device),
          onHostControl: () => _openHostControl(device),
          onManageUnlock: () => _openUnlockSettings(device),
          onTransfer: () => showDialog<void>(
            context: context,
            barrierDismissible: false,
            builder: (_) => FileTransferDialog(device: device),
          ),
          onEdit: () => _openAddDevice(device),
          onDelete: () async {
            final before = _devices.length;
            await _deleteDevice(device);
            return _devices.length < before;
          },
          onToggleFavorite: (fav) => _toggleDeviceFavorite(device, fav),
          onWake: device.wakeMac == null ? null : () => _wake(device),
          onPower: (action) => _powerAction(device, action),
          onAndroidHelp: () => _showAndroidHelp(device),
          onFetchApps: (d) => _sunshineSessions.fetchAppList(device: d),
          onLaunchApp: (app) => _connect(
            device,
            overrideAppId: app.id,
            overrideAppName: app.title,
          ),
        ),
      ),
    );
  }

  Future<void> _deleteDevice(Device device) async {
    if (_saving || _connectingId != null) return;
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: Text('删除 ${device.name}？'),
        content: const Text('这会移除这台电脑及其本机保存的配对信息。'),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context, false),
            child: const Text('取消'),
          ),
          TextButton(
            onPressed: () => Navigator.pop(context, true),
            child: const Text('删除'),
          ),
        ],
      ),
    );
    if (!mounted || confirmed != true) return;
    await _saveDeviceChange(() async {
      await _secureStore.deleteDeviceSecrets(device.id);
      await _previewStore.deletePreview(device.id);
      await _deviceStore.deleteDevice(device.id);
    });
  }

  Future<void> _saveDeviceChange(Future<void> Function() save) async {
    setState(() => _saving = true);
    try {
      await save();
      final devices = await _deviceStore.load();
      final previews = _savePreviews
          ? await _previewStore.loadAll(devices.map((device) => device.id))
          : const <String, File>{};
      if (!mounted) return;
      final availableGroups = groupDevices(devices).keys.toSet();
      setState(() {
        _devices = devices;
        _previews = previews;
        if (_selectedGroup != null &&
            !availableGroups.contains(_selectedGroup)) {
          _selectedGroup = null;
        }
        _status = {};
      });
      await _refreshStatus();
    } catch (e) {
      _snack('更新电脑列表失败：$e');
    } finally {
      if (mounted) setState(() => _saving = false);
    }
  }

  void _snack(String message) {
    if (!mounted) return;
    showLuluSnack(context, message);
  }

  Future<Device?> _openDeviceForm(Widget Function(bool dialog) builder) {
    if (Platform.isWindows) {
      return showDialog<Device>(
        context: context,
        barrierColor: Colors.black54,
        barrierDismissible: false,
        builder: (_) => builder(true),
      );
    }
    return Navigator.of(context).push<Device>(
      MaterialPageRoute(builder: (_) => builder(false)),
    );
  }

  Future<void> _refreshFromToolbar() async {
    setState(() => _manualRefresh = true);
    try {
      await _refreshStatus();
    } finally {
      if (mounted) setState(() => _manualRefresh = false);
    }
  }

  bool get _busy => _loading || _saving || _connectingId != null;

  void _selectTab(_HomeTab tab) => setState(() => _tab = tab);

  @override
  Widget build(BuildContext context) {
    return ValueListenableBuilder<WindowsCapsuleState>(
      valueListenable: _capsule,
      builder: (context, capsuleState, _) {
        if (Platform.isWindows && capsuleState.isActive) {
          final activeHost = capsuleState.activeDevice;
          return Scaffold(
            backgroundColor: Colors.transparent,
            body: WindowsSessionCapsule(
              state: capsuleState,
              onToggleCompact: () => unawaited(_capsule.toggleCompact()),
              onTogglePrivacy: () => unawaited(_capsuleAction((d, code, uri) async {
                final next = !capsuleState.privacyActive;
                final st = await _hostControlClient.setPrivacyEnabled(
                  uri,
                  code,
                  enabled: next,
                  mode: PrivacyMode.black,
                );
                _capsule.updatePrivacy(st.active);
                _capsule.showHint(st.active ? '已开启防窥屏' : '已关闭防窥屏');
              })),
              onAdaptiveResolution: () =>
                  unawaited(_capsuleAction((d, code, uri) async {
                final res = await _hostControlClient.fetchDisplays(uri, code);
                final target = res.displays.where((e) => e.primary).firstOrNull ??
                    res.displays.firstOrNull;
                if (target == null) return;
                final plan = AdaptiveResolutionPlanner.plan(
                  display: target,
                  clientWidth: _preset.width,
                  clientHeight: _preset.height,
                );
                final ok = await _hostControlClient.setDisplayResolution(
                  uri,
                  code,
                  deviceName: plan.deviceName,
                  width: plan.width,
                  height: plan.height,
                  refreshHz: plan.refreshHz,
                );
                _capsule.showHint(
                  ok ? '已切换 ${plan.width}x${plan.height}' : '切换分辨率失败',
                );
              })),
              onOpenFiles: () {
                if (activeHost == null) return;
                unawaited(_capsule.exitSession().then((_) {
                  if (mounted) _openFileBrowser(activeHost);
                }));
              },
              onSyncClipboard: () =>
                  unawaited(_capsuleAction((d, code, uri) async {
                final text = await _hostControlClient.pullClipboard(uri, code);
                await Clipboard.setData(ClipboardData(text: text));
                _capsule.showHint('已拉取剪贴板（${text.length}字）');
              })),
              onSendSas: () => unawaited(_capsuleAction((d, code, uri) async {
                final ok = await _hostControlClient.sendSas(uri, code);
                _capsule.showHint(ok ? '已发送 Ctrl+Alt+Del' : 'SAS 需主机以服务运行');
              })),
              onLockHost: () => unawaited(_capsuleAction((d, code, uri) async {
                await _sessionControl.lockNow(uri, code);
                _capsule.showHint('已锁屏 ${d.displayName}');
              })),
              onRestoreMainWindow: () => unawaited(_capsule.exitSession()),
            ),
          );
        }
        return LayoutBuilder(builder: (context, constraints) {
      final windows = Platform.isWindows;
      final wide = windows && constraints.maxWidth >= 760;
      final theme = LuluTheme.of(context);
      final content = switch (_tab) {
        _HomeTab.connect => _connectionPage(windows),
        _HomeTab.host => const ThisComputerScreen(embedded: true),
        _HomeTab.assist => QuickConnectTab(
            devices: _devices,
            statuses: {
              for (final entry in _status.entries)
                entry.key: entry.value.status,
            },
            responseTimes: {
              for (final entry in _status.entries)
                entry.key: entry.value.elapsed,
            },
            previews: _previews,
            connectingId: _connectingId,
            onQuickConnect: _handleQuickConnect,
            onOpenDevice: _openMobileDeviceDetail,
          ),
        _HomeTab.settings => SetupChecklistScreen(
            embedded: true,
            showTitle: wide,
            preferences: _preferences(windows),
            onAddMeshPeer: Platform.isAndroid ? _addMeshPeer : null,
            onAddEasyTierPeer: _addEasyTierPeer,
          ),
      };
      const mobileTabs = [
        _HomeTab.connect,
        _HomeTab.assist,
        _HomeTab.settings,
      ];
      return Scaffold(
        appBar: wide
            ? null
            : AppBar(
                title: Text(switch (_tab) {
                  _HomeTab.connect => windows ? '强哥远程' : '可控设备',
                  _HomeTab.host => '让别人连接我',
                  _HomeTab.assist => '远程协助',
                  _HomeTab.settings => windows ? '连接设置' : '我的',
                }),
                actions: _tab == _HomeTab.connect
                    ? [
                        _refreshButton(),
                        IconButton(
                            tooltip: '添加电脑',
                            onPressed: _busy ? null : _openAddDevice,
                            icon: const Icon(Icons.add, size: 23)),
                        const SizedBox(width: 8),
                      ]
                    : null,
              ),
        bottomNavigationBar: wide
            ? null
            : DecoratedBox(
                decoration: BoxDecoration(
                    border: Border(top: BorderSide(color: theme.divider))),
                child: NavigationBar(
                  selectedIndex: windows
                      ? (_tab == _HomeTab.assist ? 0 : _tab.index)
                      : mobileTabs.indexOf(_tab).clamp(0, 2),
                  onDestinationSelected: (index) => _selectTab(windows
                      ? [_HomeTab.connect, _HomeTab.host, _HomeTab.settings][index]
                      : mobileTabs[index]),
                  destinations: windows
                      ? const [
                          NavigationDestination(
                              icon: Icon(Icons.desktop_windows_outlined),
                              label: '连接电脑'),
                          NavigationDestination(
                              icon: Icon(Icons.share_outlined),
                              label: '让别人连接我'),
                          NavigationDestination(
                              icon: Icon(Icons.settings_outlined),
                              label: '连接设置'),
                        ]
                      : const [
                          NavigationDestination(
                              icon: Icon(Icons.devices_outlined),
                              selectedIcon: Icon(Icons.devices),
                              label: '我的设备'),
                          NavigationDestination(
                              icon: Icon(Icons.hub_outlined),
                              selectedIcon: Icon(Icons.hub),
                              label: '快速连接'),
                          NavigationDestination(
                              icon: Icon(Icons.person_outline),
                              selectedIcon: Icon(Icons.person),
                              label: '我的'),
                        ],
                ),
              ),
        body: wide
            ? Row(children: [_sidebar(theme), Expanded(child: content)])
            : content,
      );
    });
      },
    );
  }

  Widget _sidebar(LuluTheme theme) {
    return Container(
      width: 220,
      decoration: BoxDecoration(
          color: theme.sidebar,
          border: Border(right: BorderSide(color: theme.divider))),
      child: Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
        Expanded(
            child: ListView(padding: const EdgeInsets.all(10), children: [
          _navEntry(_HomeTab.connect, Icons.desktop_windows_outlined, '连接电脑'),
          const SizedBox(height: 4),
          _navEntry(_HomeTab.host, Icons.share_outlined, '让别人连接我'),
        ])),
        const Divider(),
        Padding(
          padding: const EdgeInsets.all(10),
          child:
              Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
            _navEntry(_HomeTab.settings, Icons.settings_outlined, '连接设置'),
            const SizedBox(height: 8),
            Padding(
                padding: const EdgeInsets.symmetric(horizontal: 10),
                child: _themeButtons()),
          ]),
        ),
      ]),
    );
  }

  Widget _navEntry(_HomeTab tab, IconData icon, String label) {
    final theme = LuluTheme.of(context);
    final active = tab == _tab;
    final color = active ? theme.text : theme.muted;
    return Semantics(
        selected: active,
        button: true,
        child: Material(
          color: active ? theme.selected : Colors.transparent,
          borderRadius: BorderRadius.circular(8),
          child: InkWell(
            onTap: () => _selectTab(tab),
            borderRadius: BorderRadius.circular(8),
            child: Stack(alignment: Alignment.centerLeft, children: [
              if (active)
                Container(
                    width: 3,
                    height: 18,
                    decoration: BoxDecoration(
                        color: theme.accent,
                        borderRadius: BorderRadius.circular(4))),
              Padding(
                  padding:
                      const EdgeInsets.symmetric(horizontal: 14, vertical: 10),
                  child: Row(children: [
                    Icon(icon, size: 17, color: color),
                    const SizedBox(width: 12),
                    Expanded(
                        child: Text(label,
                            style: TextStyle(fontSize: 14, color: color))),
                  ])),
            ]),
          ),
        ));
  }

  Widget _themeButtons({bool mobile = false}) {
    final theme = LuluTheme.of(context);
    return Wrap(spacing: 6, children: [
      for (final (mode, icon, label) in [
        (ThemeMode.light, Icons.light_mode_outlined, '浅色模式'),
        (ThemeMode.dark, Icons.dark_mode_outlined, '深色模式'),
      ])
        Semantics(
            selected: mode == widget.themeMode,
            child: IconButton(
              tooltip: label,
              onPressed: () => widget.onThemeChanged(mode),
              style: IconButton.styleFrom(
                foregroundColor:
                    mode == widget.themeMode ? theme.text : theme.muted,
                backgroundColor:
                    mode == widget.themeMode ? theme.selected : null,
                shape: RoundedRectangleBorder(
                    borderRadius: BorderRadius.circular(6)),
                minimumSize: Size.square(mobile ? 44 : 30),
                padding: EdgeInsets.zero,
                tapTargetSize: mobile
                    ? MaterialTapTargetSize.padded
                    : MaterialTapTargetSize.shrinkWrap,
              ),
              icon: Icon(icon, size: 17),
            )),
    ]);
  }

  Widget _refreshButton() => IconButton(
        tooltip: '刷新状态',
        onPressed: _busy || _manualRefresh ? null : _refreshFromToolbar,
        icon: _manualRefresh
            ? const SizedBox.square(
                dimension: 17, child: CircularProgressIndicator(strokeWidth: 2))
            : const Icon(Icons.refresh, size: 20),
      );

  Future<void> _setSavePreviews(bool enabled) async {
    if (enabled) {
      final confirmed = await showDialog<bool>(
        context: context,
        builder: (context) => AlertDialog(
          title: const Text('保存远程画面预览？'),
          content: const Text(
            '预览图可能包含远程电脑上的个人或工作画面。开启后仅保存在本机设备卡片中，不纳入备份，你可以随时关闭并清除。',
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.pop(context, false),
              child: const Text('取消'),
            ),
            FilledButton(
              onPressed: () => Navigator.pop(context, true),
              child: const Text('开启保存'),
            ),
          ],
        ),
      );
      if (!mounted || confirmed != true) return;
    }
    await _previewStore.setEnabled(enabled);
    final previews = enabled
        ? await _previewStore.loadAll(_devices.map((device) => device.id))
        : const <String, File>{};
    if (!mounted) return;
    setState(() {
      _savePreviews = enabled;
      _previews = previews;
    });
    showLuluSnack(
      context,
      enabled ? '已开启本机远程预览保存。' : '已关闭并清除本机远程预览图。',
      success: true,
    );
  }

  Future<void> _clearPreviews() async {
    await _previewStore.clearAll();
    if (!mounted) return;
    setState(() => _previews = {});
    showLuluSnack(context, '已清除本机保存的远程预览图。', success: true);
  }

  Widget _groupFilterStrip(
      LuluTheme theme, Map<String, List<Device>> allGroups) {
    final onlineCount = _devices
        .where((device) => _status[device.id]?.status == HostStatus.online)
        .length;
    final hasCustomGroups =
        allGroups.length > 1 || !allGroups.containsKey('');
    return Wrap(
      spacing: 8,
      runSpacing: 8,
      crossAxisAlignment: WrapCrossAlignment.center,
      children: [
        LuluStatusPill(
          label: '$onlineCount / ${_devices.length} 台在线',
          color: onlineCount > 0 ? theme.success : theme.muted,
          glow: onlineCount > 0,
          onTap: _busy || _manualRefresh ? null : _refreshFromToolbar,
        ),
        if (hasCustomGroups) ...[
          ChoiceChip(
            label: Text('全部 (${_devices.length})'),
            selected: _selectedGroup == null,
            onSelected: (_) => setState(() => _selectedGroup = null),
            visualDensity: VisualDensity.compact,
          ),
          for (final entry in allGroups.entries)
            ChoiceChip(
              label: Text(
                  '${entry.key.isEmpty ? '未分组' : entry.key} (${entry.value.length})'),
              selected: _selectedGroup == entry.key,
              onSelected: (_) => setState(() => _selectedGroup = entry.key),
              visualDensity: VisualDensity.compact,
            ),
        ],
      ],
    );
  }

  Widget _connectionPage(bool windows) {
    final theme = LuluTheme.of(context);
    return SafeArea(
      top: false,
      bottom: windows,
      child: Align(
          alignment: Alignment.topLeft,
          child: ConstrainedBox(
            constraints:
                BoxConstraints(maxWidth: windows ? 1120 : double.infinity),
            child: ListView(
              key: const PageStorageKey('devices'),
              padding: windows
                  ? const EdgeInsets.fromLTRB(32, 28, 32, 24)
                  : const EdgeInsets.fromLTRB(16, 10, 16, 16),
              children: [
                if (windows) ...[
                  Row(children: [
                    const Expanded(
                        child: Text('连接电脑',
                            style: TextStyle(
                                fontSize: 22, fontWeight: FontWeight.w600))),
                    _refreshButton(),
                    const SizedBox(width: 6),
                    FilledButton.icon(
                        onPressed: _busy ? null : _openAddDevice,
                        icon: const Icon(Icons.add, size: 16),
                        label: const Text('添加电脑')),
                  ]),
                  const SizedBox(height: 16),
                  _presetBar(),
                  const SizedBox(height: 20),
                ] else if (_connectStage != null) ...[
                  Container(
                    margin: const EdgeInsets.only(bottom: 12),
                    padding: const EdgeInsets.symmetric(
                        horizontal: 14, vertical: 10),
                    decoration: BoxDecoration(
                      color: theme.accent.withOpacity(.12),
                      borderRadius: BorderRadius.circular(12),
                      border: Border.all(color: theme.accent.withOpacity(.35)),
                    ),
                    child: Row(
                      children: [
                        SizedBox.square(
                          dimension: 15,
                          child: CircularProgressIndicator(
                            strokeWidth: 2,
                            color: theme.accent,
                          ),
                        ),
                        const SizedBox(width: 10),
                        Expanded(
                          child: Text(
                            _connectStage!,
                            style: TextStyle(
                              fontSize: 13,
                              fontWeight: FontWeight.w500,
                              color: theme.text,
                            ),
                          ),
                        ),
                      ],
                    ),
                  ),
                ],
                if (_loading)
                  const Padding(
                      padding: EdgeInsets.all(48),
                      child: Center(child: CircularProgressIndicator()))
                else if (_devices.isEmpty)
                  _emptyState(windows, theme)
                else if (!windows)
                  _mobileDeviceSections(theme)
                else
                  LayoutBuilder(builder: (context, constraints) {
                    final columns = windows
                        ? (constraints.maxWidth >= 880
                            ? 3
                            : constraints.maxWidth >= 520
                                ? 2
                                : 1)
                        : (constraints.maxWidth >= 600 ? 2 : 1);
                    final width =
                        (constraints.maxWidth - (columns - 1) * 16) / columns;
                    final allGroups = groupDevices(_devices);
                    final selectedGroup = _selectedGroup;
                    final visibleGroups = selectedGroup == null
                        ? allGroups
                        : {
                            if (allGroups[selectedGroup] case final items?)
                              selectedGroup: items,
                          };
                    final showHeadings = selectedGroup == null &&
                        (allGroups.length > 1 || !allGroups.containsKey(''));
                    return Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          _groupFilterStrip(theme, allGroups),
                          const SizedBox(height: 14),
                          for (final group in visibleGroups.entries) ...[
                            if (showHeadings)
                              Padding(
                                padding:
                                    const EdgeInsets.only(top: 6, bottom: 12),
                                child: Text(
                                    group.key.isEmpty ? '未分组' : group.key,
                                    style: Theme.of(context)
                                        .textTheme
                                        .titleMedium),
                              ),
                            Wrap(spacing: 16, runSpacing: 16, children: [
                              for (final device in group.value)
                                SizedBox(
                                    key: ValueKey(device.id),
                                    width: width,
                                    child: DeviceCard(
                                      device: device,
                                      status: _status[device.id]?.status,
                                      responseTime: _status[device.id]?.elapsed,
                                      statusDetail: _status[device.id]?.detail,
                                      previewFile: _previews[device.id],
                                      connecting: _connectingId == device.id,
                                      mobile: !windows,
                                      busy: _busy,
                                      onConnect: () => _connect(device),
                                      onWatchOnly: Platform.isAndroid
                                          ? () => _connect(device,
                                              viewOnly: true)
                                          : null,
                                      onHostControl: () =>
                                          _openHostControl(device),
                                      onBrowseFiles: () =>
                                          _openFileBrowser(device),
                                      onManageUnlock: () =>
                                          _openUnlockSettings(device),
                                      connectLabel: null,
                                      onWake: device.wakeMac == null
                                          ? null
                                          : () => _wake(device),
                                      waking: _waking.contains(device.id),
                                      onTransfer: () => showDialog<void>(
                                        context: context,
                                        barrierDismissible: false,
                                        builder: (_) =>
                                            FileTransferDialog(device: device),
                                      ),
                                      onPower: (action) =>
                                          _powerAction(device, action),
                                      onEdit: () => _openAddDevice(device),
                                      onDelete: () => _deleteDevice(device),
                                      onDisconnect: windows && device.paired
                                          ? () => _disconnectWindows(device)
                                          : null,
                                      onAndroidHelp: Platform.isAndroid
                                          ? () => _showAndroidHelp(device)
                                          : null,
                                    )),
                            ]),
                            const SizedBox(height: 12),
                          ],
                        ]);
                  }),
              ],
            ),
          )),
    );
  }

  Widget _mobileDeviceSections(LuluTheme theme) {
    final partitions = DeviceCatalogPresenter.partition(
      _devices,
      {for (final entry in _status.entries) entry.key: entry.value.status},
    );

    Widget sectionHeader({
      required String title,
      required int count,
      required bool expanded,
      required VoidCallback onToggle,
    }) =>
        InkWell(
          onTap: onToggle,
          borderRadius: BorderRadius.circular(8),
          child: Padding(
            padding: const EdgeInsets.symmetric(vertical: 8, horizontal: 2),
            child: Row(
              mainAxisSize: MainAxisSize.min,
              children: [
                Text(
                  '$title $count',
                  style: TextStyle(
                    fontSize: 13.5,
                    fontWeight: FontWeight.w600,
                    color: theme.muted,
                  ),
                ),
                const SizedBox(width: 4),
                Icon(
                  expanded
                      ? Icons.keyboard_arrow_up_rounded
                      : Icons.keyboard_arrow_down_rounded,
                  size: 18,
                  color: theme.muted,
                ),
              ],
            ),
          ),
        );

    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        if (partitions.online.isNotEmpty) ...[
          sectionHeader(
            title: '在线设备',
            count: partitions.online.length,
            expanded: _onlineExpanded,
            onToggle: () => setState(() => _onlineExpanded = !_onlineExpanded),
          ),
          if (_onlineExpanded)
            for (final device in partitions.online) ...[
              MobileDeviceTile(
                key: ValueKey('mobile-${device.id}'),
                device: device,
                status: _status[device.id]?.status,
                responseTime: _status[device.id]?.elapsed,
                previewFile: _previews[device.id],
                connecting: _connectingId == device.id,
                onTap: () => _openMobileDeviceDetail(device),
              ),
              const SizedBox(height: 10),
            ],
          const SizedBox(height: 8),
        ],
        if (partitions.offline.isNotEmpty) ...[
          sectionHeader(
            title: '离线设备',
            count: partitions.offline.length,
            expanded: _offlineExpanded,
            onToggle: () =>
                setState(() => _offlineExpanded = !_offlineExpanded),
          ),
          if (_offlineExpanded)
            for (final device in partitions.offline) ...[
              MobileDeviceTile(
                key: ValueKey('mobile-${device.id}'),
                device: device,
                status: _status[device.id]?.status,
                responseTime: _status[device.id]?.elapsed,
                previewFile: _previews[device.id],
                connecting: _connectingId == device.id,
                onTap: () => _openMobileDeviceDetail(device),
              ),
              const SizedBox(height: 10),
            ],
        ],
      ],
    );
  }

  Widget _emptyState(bool windows, LuluTheme theme) => Align(
        alignment: windows ? Alignment.centerLeft : Alignment.center,
        child: ConstrainedBox(
            constraints: const BoxConstraints(maxWidth: 540),
            child: SizedBox(
                width: double.infinity,
                child: Card(
                  shape: RoundedRectangleBorder(
                      borderRadius: BorderRadius.circular(windows ? 10 : 14),
                      side: BorderSide(color: theme.border)),
                  child: Padding(
                      padding: const EdgeInsets.symmetric(
                          horizontal: 24, vertical: 48),
                      child: Column(children: [
                        Container(
                            width: 48,
                            height: 48,
                            decoration: BoxDecoration(
                                color: theme.background,
                                borderRadius: BorderRadius.circular(12),
                                border: Border.all(color: theme.border)),
                            child: Icon(Icons.desktop_windows_outlined,
                                size: 21, color: theme.muted)),
                        const SizedBox(height: 16),
                        const Text('还没有添加远程电脑',
                            textAlign: TextAlign.center,
                            style: TextStyle(
                                fontSize: 16, fontWeight: FontWeight.w600)),
                        const SizedBox(height: 6),
                        ConstrainedBox(
                            constraints: const BoxConstraints(maxWidth: 300),
                            child: Text('输入局域网或 Tailscale 组网地址完成配对，即可一键进入桌面。',
                                textAlign: TextAlign.center,
                                style: TextStyle(
                                    fontSize: 13, color: theme.muted))),
                        const SizedBox(height: 20),
                        FilledButton.icon(
                          onPressed: _busy ? null : _openAddDevice,
                          style: windows
                              ? null
                              : FilledButton.styleFrom(
                                  minimumSize: const Size(0, 44),
                                  shape: const StadiumBorder()),
                          icon: const Icon(Icons.add, size: 16),
                          label: const Text('添加第一台电脑'),
                        ),
                      ])),
                ))),
      );

  Widget _preferences(bool windows) => Card(
          child: Column(children: [
        if (widget.machineSuffix != null &&
            widget.onResetActivation != null) ...[
          ListTile(
            title: Text('已激活 · ${widget.machineSuffix}'),
            subtitle: const Text('更换密钥 / 重新激活'),
            trailing: const Icon(Icons.chevron_right),
            onTap: () async {
              final confirmed = await showDialog<bool>(
                  context: context,
                  builder: (context) => AlertDialog(
                        title: const Text('重新激活？'),
                        content: const Text('会清除本机的激活记录。再次进入主界面需要一枚新密钥。'),
                        actions: [
                          TextButton(
                              onPressed: () => Navigator.pop(context, false),
                              child: const Text('取消')),
                          FilledButton(
                              onPressed: () => Navigator.pop(context, true),
                              child: const Text('重新激活')),
                        ],
                      ));
              if (mounted && confirmed == true) {
                widget.onResetActivation?.call();
              }
            },
          ),
          const Divider(),
        ],
        Padding(
            padding: const EdgeInsets.all(16),
            child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  const Text('默认串流画质与码率',
                      style: TextStyle(fontWeight: FontWeight.w600)),
                  const SizedBox(height: 8),
                  _presetBar(),
                ])),
        const Divider(),
        Padding(
            padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 8),
            child: Row(children: [
              const Expanded(
                  child: Text('界面外观',
                      style: TextStyle(fontWeight: FontWeight.w600))),
              _themeButtons(mobile: !windows),
            ])),
        const Divider(),
        ListTile(
          title: const Text('自定义组合键',
              style: TextStyle(fontWeight: FontWeight.w600)),
          subtitle: Text('已配置 ${_shortcuts.length} 组快捷键，同步到移动端会话快捷栏'),
          trailing: const Icon(Icons.keyboard_command_key_outlined),
          onTap: _openShortcutEditor,
        ),
        const Divider(),
        SwitchListTile(
          value: _savePreviews,
          onChanged: _setSavePreviews,
          title: const Text('保存远程画面预览',
              style: TextStyle(fontWeight: FontWeight.w600)),
          subtitle: const Text('在设备卡片显示最近一次串流缩略图（仅存本机，关闭立即清除）'),
        ),
        if (_previews.isNotEmpty) ...[
          const Divider(),
          ListTile(
            title: Text('清除已保存预览图',
                style: TextStyle(color: LuluTheme.of(context).danger)),
            trailing: const Icon(Icons.delete_outline),
            onTap: _clearPreviews,
          ),
        ],
      ]));

  Future<void> _openCustomBitrateDialog() async {
    var bitrateMbps = (_preset.bitrateKbps / 1000).round().clamp(2, 150);
    final selected = await showDialog<int>(
      context: context,
      builder: (context) => StatefulBuilder(
        builder: (context, setDialogState) => AlertDialog(
          title: const Text('自定义视频码率'),
          content: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              Text(
                '当前目标码率：$bitrateMbps Mbps',
                style: LuluTheme.mono.copyWith(fontWeight: FontWeight.w600),
              ),
              Slider(
                min: 2,
                max: 150,
                divisions: 74,
                value: bitrateMbps.toDouble(),
                label: '$bitrateMbps Mbps',
                onChanged: (v) => setDialogState(() => bitrateMbps = v.round()),
              ),
              Text(
                '局域网/千兆内网建议 30–80 Mbps；异地 Tailscale/ZeroTier 建议 8–20 Mbps。',
                style: TextStyle(
                    fontSize: 12, color: LuluTheme.of(context).muted),
              ),
            ],
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.pop(context),
              child: const Text('取消'),
            ),
            FilledButton(
              onPressed: () => Navigator.pop(context, bitrateMbps * 1000),
              child: const Text('应用'),
            ),
          ],
        ),
      ),
    );
    if (selected != null && mounted) {
      _updatePreset(_preset.withBitrate(selected));
    }
  }

  Widget _presetBar() {
    final theme = LuluTheme.of(context);
    final selectedPresetId =
        QualityPreset.byId(_preset.id)?.id ?? QualityPreset.office1080.id;
    return Wrap(
        spacing: 10,
        runSpacing: 8,
        crossAxisAlignment: WrapCrossAlignment.center,
        children: [
          Text('画质预设', style: TextStyle(color: theme.muted, fontSize: 13)),
          LuluSegmentedControl<String>(
            options: [
              for (final preset in QualityPreset.all)
                LuluSegmentedOption(value: preset.id, label: preset.label),
            ],
            selected: selectedPresetId,
            onSelected: (id) {
              final next =
                  QualityPreset.all.firstWhere((preset) => preset.id == id);
              _updatePreset(
                  next.copyWith(fps: _preset.fps, codec: _preset.codec));
            },
          ),
          DecoratedBox(
            decoration: BoxDecoration(
                color: theme.card,
                borderRadius: BorderRadius.circular(8),
                border: Border.all(color: theme.border)),
            child: Padding(
                padding: const EdgeInsets.symmetric(horizontal: 10),
                child: DropdownButtonHideUnderline(
                    child: DropdownButton<int>(
                  value: QualityPreset.supportedFps.contains(_preset.fps)
                      ? _preset.fps
                      : 60,
                  dropdownColor: theme.menu,
                  borderRadius: BorderRadius.circular(8),
                  isDense: true,
                  padding: const EdgeInsets.symmetric(vertical: 8),
                  style:
                      LuluTheme.mono.copyWith(color: theme.text, fontSize: 13),
                  items: [
                    for (final fps in QualityPreset.supportedFps)
                      DropdownMenuItem(value: fps, child: Text('$fps FPS'))
                  ],
                  onChanged: (fps) {
                    if (fps != null) _updatePreset(_preset.withFps(fps));
                  },
                ))),
          ),
          DecoratedBox(
            decoration: BoxDecoration(
                color: theme.card,
                borderRadius: BorderRadius.circular(8),
                border: Border.all(color: theme.border)),
            child: Padding(
                padding: const EdgeInsets.symmetric(horizontal: 10),
                child: DropdownButtonHideUnderline(
                    child: DropdownButton<VideoCodecPreference>(
                  value: _preset.codec,
                  dropdownColor: theme.menu,
                  borderRadius: BorderRadius.circular(8),
                  isDense: true,
                  padding: const EdgeInsets.symmetric(vertical: 8),
                  style:
                      LuluTheme.mono.copyWith(color: theme.text, fontSize: 13),
                  items: [
                    for (final codec in VideoCodecPreference.values)
                      DropdownMenuItem(value: codec, child: Text(codec.label))
                  ],
                  onChanged: (codec) {
                    if (codec != null) _updatePreset(_preset.withCodec(codec));
                  },
                ))),
          ),
          OutlinedButton(
            onPressed: _openCustomBitrateDialog,
            style: OutlinedButton.styleFrom(
              padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
              minimumSize: const Size(0, 36),
            ),
            child: Text(
              '${(_preset.bitrateKbps / 1000).round()} Mbps',
              style: LuluTheme.mono.copyWith(fontSize: 12.5),
            ),
          ),
        ]);
  }
}
