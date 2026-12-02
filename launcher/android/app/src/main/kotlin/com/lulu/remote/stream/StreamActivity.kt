// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.stream

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.PictureInPictureParams
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.hardware.input.InputManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Rational
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Built-in single-APK remote streaming Activity backed by moonlight-common-c,
 * MediaCodec hardware decoding, AudioTrack low-latency audio, and the improved
 * CrossDesk-grade interaction layer (fixing BUG-01 through BUG-12).
 */
class StreamActivity : Activity(), MoonlightBridge.NativeCallbacks, InputManager.InputDeviceListener {

    companion object {
        const val EXTRA_DEVICE_ID = "deviceId"
        const val EXTRA_DEVICE_NAME = "deviceName"
        const val EXTRA_ADDRESS = "address"
        const val EXTRA_APP_VERSION = "appVersion"
        const val EXTRA_GFE_VERSION = "gfeVersion"
        const val EXTRA_RTSP_URL = "rtspSessionUrl"
        const val EXTRA_CODEC_SUPPORT = "serverCodecModeSupport"
        const val EXTRA_WIDTH = "width"
        const val EXTRA_HEIGHT = "height"
        const val EXTRA_FPS = "fps"
        const val EXTRA_BITRATE = "bitrateKbps"
        const val EXTRA_RI_KEY_HEX = "riKeyHex"
        const val EXTRA_RI_KEY_ID = "riKeyId"
        const val EXTRA_SAVE_PREVIEW = "savePreview"
        const val EXTRA_PREVIEW_PATH = "previewPath"
        const val EXTRA_CODEC_PREFERENCE = "codecPreference"
        const val EXTRA_QUALITY_PRESET_ID = "qualityPresetId"
        const val EXTRA_VIEW_ONLY = "viewOnly"
        const val EXTRA_CUSTOM_SHORTCUTS_JSON = "customShortcutsJson"
        const val EXTRA_UNLOCK_SECRET = "unlockSecret"
        const val EXTRA_AUTO_UNLOCK = "autoUnlock"
        const val EXTRA_HOST_LOCKED = "hostLocked"
        const val EXTRA_CAN_LOCK_HOST = "canLockHost"
        const val EXTRA_CONTROL_CODE = "controlCode"
        const val EXTRA_AUTO_RECONNECT_ATTEMPT = "autoReconnectAttempt"

        const val RESULT_EXTRA_ERROR = "error"
        const val RESULT_EXTRA_PREVIEW_SAVED = "previewSaved"
        const val RESULT_EXTRA_RECONNECT_PRESET_ID = "reconnectPresetId"
        const val RESULT_EXTRA_RECONNECT_CODEC = "reconnectCodec"
        const val RESULT_EXTRA_LOCK_HOST_ON_EXIT = "lockHostOnExit"
        const val RESULT_EXTRA_AUTO_RECONNECT = "autoReconnect"
        private const val REQ_MIC_PERMISSION = 47992
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val stopping = AtomicBoolean(false)
    private var connected = false
    private var previewCaptured = false
    private var backPressedAt = 0L

    private lateinit var rootFrame: FrameLayout
    private lateinit var streamView: StreamInputView
    private lateinit var virtualMouse: VirtualMouseOverlay
    private lateinit var keyboard: DockedRemoteKeyboard
    private lateinit var controls: SessionControlsOverlay
    private lateinit var videoDecoder: HardwareVideoDecoder
    private lateinit var audioRenderer: LowLatencyAudioRenderer

    private var connectionThread: Thread? = null
    private var inputManager: InputManager? = null
    private val heldPhysicalKeys = LinkedHashMap<Pair<Int, Int>, Pair<Short, Boolean>>()

    private var deviceName = ""
    private var savePreview = false
    private var previewPath: String? = null
    private var codecPreference = "auto"
    private var qualityPresetId = "office1080"
    private var viewOnlyMode = false
    private var unlockSecret: String? = null
    private var autoUnlock = false
    private var hostLocked = false
    private var canLockHost = false
    private var hostControl: HostControlBridge? = null
    private var micStreamer: MicStreamer? = null
    private var micActive = false
    private var privacyActive = false
    private var privacyDismissedByHost = false
    private var hostCpuPercent = -1
    private var hostMemUsedMb = 0L
    private var hostMemTotalMb = 0L
    private var hostGpuName = ""
    private var telemetryTickCount = 0
    private var autoUnlockAttempted = false
    private var hardwareImeMode = false
    private var orientationMode = SessionControlsOverlay.OrientationMode.AUTO
    private val trafficTracker = SessionTrafficTracker()
    private var rightDockInsetPx = 0
    private var connectionErrorText: String? = null
    private var autoReconnectAttempt = 0
    private var quickUnlockBannerVisible = false
    private val hideQuickUnlockRunnable = Runnable {
        if (quickUnlockBannerVisible) {
            quickUnlockBannerVisible = false
            pushControlsState(MoonlightBridge.getStats())
        }
    }

    private val gamepadMapper = GamepadMapper { packet ->
        MoonlightBridge.nativeSendControllerEvent(
            packet.controllerNumber,
            packet.activeMask,
            packet.buttonFlags,
            packet.leftTrigger,
            packet.rightTrigger,
            packet.leftStickX,
            packet.leftStickY,
            packet.rightStickX,
            packet.rightStickY
        )
    }

    private val statsTicker = object : Runnable {
        override fun run() {
            if (stopping.get() || isFinishing) return
            val stats = MoonlightBridge.getStats()
            pushControlsState(stats)
            if (connected && savePreview && !previewCaptured && videoDecoder.currentFps > 0) {
                val path = previewPath
                if (!path.isNullOrEmpty()) {
                    previewCaptured = true
                    streamView.capturePreviewToFile(File(path))
                }
            }
            if (connected && hostControl != null && telemetryTickCount % 5 == 0) {
                refreshHostControlSnapshot()
            }
            telemetryTickCount++
            mainHandler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val prefs = getSharedPreferences("lulu_stream_prefs", Context.MODE_PRIVATE)
        deviceName = intent.getStringExtra(EXTRA_DEVICE_NAME).orEmpty().ifEmpty { "远程电脑" }
        savePreview = intent.getBooleanExtra(EXTRA_SAVE_PREVIEW, false)
        previewPath = intent.getStringExtra(EXTRA_PREVIEW_PATH)
        codecPreference = intent.getStringExtra(EXTRA_CODEC_PREFERENCE).orEmpty().ifEmpty { "auto" }
        qualityPresetId = intent.getStringExtra(EXTRA_QUALITY_PRESET_ID).orEmpty().ifEmpty { "office1080" }
        viewOnlyMode = intent.getBooleanExtra(EXTRA_VIEW_ONLY, false)
        unlockSecret = intent.getStringExtra(EXTRA_UNLOCK_SECRET)
        autoUnlock = intent.getBooleanExtra(EXTRA_AUTO_UNLOCK, false)
        hostLocked = intent.getBooleanExtra(EXTRA_HOST_LOCKED, false)
        canLockHost = intent.getBooleanExtra(EXTRA_CAN_LOCK_HOST, false)
        autoReconnectAttempt = intent.getIntExtra(EXTRA_AUTO_RECONNECT_ATTEMPT, 0)
        val controlCode = intent.getStringExtra(EXTRA_CONTROL_CODE).orEmpty()
        val hostAddr = intent.getStringExtra(EXTRA_ADDRESS).orEmpty()
        if (controlCode.isNotEmpty() && hostAddr.isNotEmpty()) {
            hostControl = HostControlBridge(hostAddress = hostAddr, controlCode = controlCode)
        }
        val customShortcutsJson = intent.getStringExtra(EXTRA_CUSTOM_SHORTCUTS_JSON)

        val width = intent.getIntExtra(EXTRA_WIDTH, 1920)
        val height = intent.getIntExtra(EXTRA_HEIGHT, 1080)
        val fps = intent.getIntExtra(EXTRA_FPS, 60)

        videoDecoder = HardwareVideoDecoder(
            onVideoSize = { w, h ->
                mainHandler.post {
                    streamView.setVideoSize(w, h, fps)
                    updatePiPParams()
                }
            },
            onFirstFrame = {
                mainHandler.post {
                    connected = true
                    pushControlsState(MoonlightBridge.getStats())
                    updatePiPParams()
                    maybeRunAutoUnlock()
                }
            }
        )
        audioRenderer = LowLatencyAudioRenderer()

        rootFrame = FrameLayout(this)

        streamView = StreamInputView(
            context = this,
            onSurfaceReady = { surface -> videoDecoder.attachSurface(surface) },
            onThreeFingerTap = { keyboard.toggle() },
            onRemotePointerInteract = { /* future: reset IME context */ }
        ).apply {
            relativeTouchMode = prefs.getBoolean("relativeTouch", true)
            zoomedTwoFingerScroll = prefs.getBoolean("zoomedTwoFingerScroll", true)
            viewOnlyMode = this@StreamActivity.viewOnlyMode
            setVideoSize(width, height, fps)
        }
        gamepadMapper.viewOnlyMode = viewOnlyMode
        rootFrame.addView(
            streamView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )

        virtualMouse = VirtualMouseOverlay(
            context = this,
            streamView = streamView,
            initialExpanded = prefs.getBoolean("virtualMouseExpanded", false),
            onExpandedChanged = { expanded ->
                prefs.edit().putBoolean("virtualMouseExpanded", expanded).apply()
            },
            onRequestClose = {
                virtualMouse.visibility = View.GONE
                prefs.edit().putBoolean("virtualMouseVisible", false).apply()
                pushControlsState(MoonlightBridge.getStats())
            }
        ).apply {
            visibility = if (!viewOnlyMode && prefs.getBoolean("virtualMouseVisible", true)) {
                View.VISIBLE
            } else {
                View.GONE
            }
        }
        val dp = resources.displayMetrics.density
        rootFrame.addView(
            virtualMouse,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_VERTICAL or Gravity.END
            ).apply {
                rightMargin = (14 * dp).toInt()
            }
        )

        keyboard = DockedRemoteKeyboard(
            context = this,
            onSendKey = { vk, down, mods, ext ->
                sendKey(vk, down, mods, ext)
            },
            onSendChord = { vk, mods, ext ->
                sendChord(vk, mods, ext)
            },
            onSendText = { text ->
                MoonlightBridge.nativeSendUtf8Text(text.toByteArray(StandardCharsets.UTF_8))
            },
            onVisibilityChanged = {
                updateKeyboardInset()
            }
        ).apply {
            setCustomShortcutsJson(customShortcutsJson)
        }
        rootFrame.addView(
            keyboard,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        )

        controls = SessionControlsOverlay(this, object : SessionControlsOverlay.Actions {
            override fun onToggleKeyboard() {
                if (viewOnlyMode) {
                    Toast.makeText(this@StreamActivity, "当前为观看模式，请先关闭观看模式", Toast.LENGTH_SHORT).show()
                    return
                }
                keyboard.toggle()
            }
            override fun onToggleVirtualMouse() {
                if (viewOnlyMode) {
                    Toast.makeText(this@StreamActivity, "当前为观看模式，请先关闭观看模式", Toast.LENGTH_SHORT).show()
                    return
                }
                val show = virtualMouse.visibility != View.VISIBLE
                virtualMouse.visibility = if (show) View.VISIBLE else View.GONE
                prefs.edit().putBoolean("virtualMouseVisible", show).apply()
                pushControlsState(MoonlightBridge.getStats())
            }
            override fun onToggleViewOnly() {
                viewOnlyMode = !viewOnlyMode
                streamView.viewOnlyMode = viewOnlyMode
                gamepadMapper.viewOnlyMode = viewOnlyMode
                if (viewOnlyMode) {
                    releaseAllHeldKeys()
                    keyboard.close()
                    virtualMouse.visibility = View.GONE
                    stopMicPassthrough()
                }
                pushControlsState(MoonlightBridge.getStats())
            }
            override fun onSetRelativeTouch(relative: Boolean) {
                if (streamView.relativeTouchMode == relative) return
                streamView.relativeTouchMode = relative
                prefs.edit().putBoolean("relativeTouch", relative).apply()
                pushControlsState(MoonlightBridge.getStats())
            }
            override fun onTogglePointerCapture() {
                streamView.pointerCaptureEnabled = !streamView.pointerCaptureEnabled
                pushControlsState(MoonlightBridge.getStats())
            }
            override fun onToggleHardwareImeMode() {
                hardwareImeMode = !hardwareImeMode
                pushControlsState(MoonlightBridge.getStats())
            }
            override fun onToggleZoomedScrollMode() {
                streamView.zoomedTwoFingerScroll = !streamView.zoomedTwoFingerScroll
                prefs.edit().putBoolean("zoomedTwoFingerScroll", streamView.zoomedTwoFingerScroll).apply()
                pushControlsState(MoonlightBridge.getStats())
            }
            override fun onToggleNativeTouch() {
                streamView.nativeTouchMode = !streamView.nativeTouchMode
                pushControlsState(MoonlightBridge.getStats())
            }
            override fun onCycleOrientation() {
                orientationMode = when (orientationMode) {
                    SessionControlsOverlay.OrientationMode.AUTO -> SessionControlsOverlay.OrientationMode.LANDSCAPE
                    SessionControlsOverlay.OrientationMode.LANDSCAPE -> SessionControlsOverlay.OrientationMode.PORTRAIT
                    SessionControlsOverlay.OrientationMode.PORTRAIT -> SessionControlsOverlay.OrientationMode.AUTO
                }
                applyOrientation()
                pushControlsState(MoonlightBridge.getStats())
            }
            override fun onToggleMute() {
                audioRenderer.setMuted(!audioRenderer.isMuted())
                pushControlsState(MoonlightBridge.getStats())
            }
            override fun onSelectQualityPreset(presetId: String) {
                if (presetId == qualityPresetId) return
                shutdownAndFinish(
                    errorMessage = null,
                    reconnectPresetId = presetId,
                    reconnectCodec = codecPreference
                )
            }
            override fun onCycleCodecPreference() {
                val next = when (codecPreference) {
                    "auto" -> "hevc"
                    "hevc" -> "h264"
                    "h264" -> "av1"
                    else -> "auto"
                }
                shutdownAndFinish(
                    errorMessage = null,
                    reconnectPresetId = qualityPresetId,
                    reconnectCodec = next
                )
            }
            override fun onOneTapUnlock() {
                runUnlockSequence(automatic = false)
            }
            override fun onDismissQuickUnlockBanner() {
                mainHandler.removeCallbacks(hideQuickUnlockRunnable)
                if (quickUnlockBannerVisible) {
                    quickUnlockBannerVisible = false
                    pushControlsState(MoonlightBridge.getStats())
                }
            }
            override fun onTogglePrivacyScreen() {
                val bridge = hostControl ?: return
                val nextEnabled = !privacyActive
                Thread({
                    val status = bridge.setPrivacyEnabled(nextEnabled)
                    mainHandler.post {
                        if (stopping.get() || isFinishing) return@post
                        if (status != null) {
                            privacyActive = status.active
                            privacyDismissedByHost = status.dismissedByHost
                            pushControlsState(MoonlightBridge.getStats())
                            Toast.makeText(
                                this@StreamActivity,
                                if (status.active) "已开启被控端防窥屏" else "已关闭被控端防窥屏",
                                Toast.LENGTH_SHORT
                            ).show()
                        } else {
                            Toast.makeText(this@StreamActivity, "切换防窥屏失败，请确认主机伴侣服务已运行", Toast.LENGTH_SHORT).show()
                        }
                    }
                }, "LuluPrivacyToggle").start()
            }
            override fun onToggleMic() {
                if (micActive) {
                    stopMicPassthrough()
                } else {
                    requestAndStartMicPassthrough()
                }
            }
            override fun onPullClipboard() {
                val bridge = hostControl ?: return
                Thread({
                    val text = bridge.pullClipboard()
                    mainHandler.post {
                        if (stopping.get() || isFinishing) return@post
                        if (text != null) {
                            val cm = getSystemService(ClipboardManager::class.java)
                            cm?.setPrimaryClip(ClipData.newPlainText("LULU Remote", text))
                            Toast.makeText(this@StreamActivity, "已拉取远端剪贴板（${text.length} 字）", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(this@StreamActivity, "拉取剪贴板失败（请确认对方已开启双向剪贴板）", Toast.LENGTH_SHORT).show()
                        }
                    }
                }, "LuluClipboardPull").start()
            }
            override fun onPushClipboard() {
                val bridge = hostControl ?: return
                val cm = getSystemService(ClipboardManager::class.java)
                val text = cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this@StreamActivity)?.toString().orEmpty()
                if (text.isEmpty()) {
                    Toast.makeText(this@StreamActivity, "本机剪贴板为空", Toast.LENGTH_SHORT).show()
                    return
                }
                Thread({
                    val ok = bridge.pushClipboard(text)
                    mainHandler.post {
                        if (stopping.get() || isFinishing) return@post
                        Toast.makeText(
                            this@StreamActivity,
                            if (ok) "已推送本机剪贴板到对方电脑" else "推送剪贴板失败（请确认对方已开启双向剪贴板）",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }, "LuluClipboardPush").start()
            }
            override fun onAdaptiveResolution() {
                applyAdaptiveHostResolution()
            }
            override fun onRestoreResolution() {
                val bridge = hostControl ?: return
                Thread({
                    val ok = bridge.restoreDisplays()
                    mainHandler.post {
                        if (stopping.get() || isFinishing) return@post
                        Toast.makeText(
                            this@StreamActivity,
                            if (ok) "已恢复被控端原始分辨率" else "恢复分辨率失败",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }, "LuluDisplayRestore").start()
            }
            override fun onResetZoom() = streamView.resetViewport()
            override fun onShowDesktop() {
                if (viewOnlyMode) return
                sendChord(0x44, listOf(KeyCodeMap.VK_LWIN), extended = false)
            }
            override fun onShowAllWindows() {
                if (viewOnlyMode) return
                sendChord(0x09, listOf(KeyCodeMap.VK_LWIN), extended = false)
            }
            override fun onSendTaskManager() {
                if (viewOnlyMode) return
                sendChord(0x1B, listOf(KeyCodeMap.VK_LCONTROL, KeyCodeMap.VK_LSHIFT), extended = false)
            }
            override fun onLockRemoteHost() {
                if (viewOnlyMode) return
                sendChord(0x4C, listOf(KeyCodeMap.VK_LWIN), extended = false)
            }
            override fun onSwitchRemoteIme() {
                if (viewOnlyMode) return
                sendChord(0x20, listOf(KeyCodeMap.VK_LWIN), extended = false)
            }
            override fun onSendCtrlAltDel() {
                if (viewOnlyMode) return
                val bridge = hostControl
                if (bridge != null) {
                    Thread({
                        val ok = bridge.sendSas()
                        if (!ok) {
                            mainHandler.post {
                                sendChord(
                                    0x2E,
                                    listOf(KeyCodeMap.VK_LCONTROL, KeyCodeMap.VK_LMENU),
                                    extended = true
                                )
                            }
                        }
                    }, "LuluSendSas").start()
                } else {
                    sendChord(
                        0x2E,
                        listOf(KeyCodeMap.VK_LCONTROL, KeyCodeMap.VK_LMENU),
                        extended = true
                    )
                }
            }
            override fun onSendCustomShortcut(item: SessionControlsOverlay.CustomShortcutItem) {
                if (viewOnlyMode) return
                sendChord(item.vk, item.modifiers, item.extended)
            }
            override fun onEnterPiP() = tryEnterPictureInPicture()
            override fun onRetryConnection() {
                if (stopping.get()) return
                shutdownAndFinish(
                    errorMessage = null,
                    reconnectPresetId = qualityPresetId,
                    reconnectCodec = codecPreference
                )
            }
            override fun onRetryWithSmoothPreset() {
                if (stopping.get()) return
                shutdownAndFinish(
                    errorMessage = null,
                    reconnectPresetId = "smooth720",
                    reconnectCodec = codecPreference
                )
            }
            override fun onDisconnect() = confirmDisconnect()
            override fun onDisconnectImmediate() = shutdownAndFinish(errorMessage = connectionErrorText)
            override fun onRightDockInsetChanged(insetPx: Int) {
                if (rightDockInsetPx == insetPx) return
                rightDockInsetPx = insetPx
                streamView.setRightDockInset(insetPx)
                updateKeyboardInset()
            }
        })
        rootFrame.addView(
            controls,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )

        setContentView(rootFrame)
        applyImmersiveSystemBars()
        installImeInsetsListener()

        inputManager = getSystemService(InputManager::class.java)?.also {
            it.registerInputDeviceListener(this, mainHandler)
        }

        StreamForegroundService.start(this, deviceName)
        startNativeStream()
        mainHandler.postDelayed(statsTicker, 1000L)
    }

    @Volatile
    private var lastStageFailure: String? = null

    private fun startNativeStream() {
        val address = intent.getStringExtra(EXTRA_ADDRESS).orEmpty()
        val appVersion = intent.getStringExtra(EXTRA_APP_VERSION).orEmpty()
        val gfeVersion = intent.getStringExtra(EXTRA_GFE_VERSION)
        val rtspUrl = intent.getStringExtra(EXTRA_RTSP_URL)
        val codecSupport = intent.getIntExtra(EXTRA_CODEC_SUPPORT, 1)
        val width = intent.getIntExtra(EXTRA_WIDTH, 1920)
        val height = intent.getIntExtra(EXTRA_HEIGHT, 1080)
        val fps = intent.getIntExtra(EXTRA_FPS, 60)
        val bitrate = intent.getIntExtra(EXTRA_BITRATE, 15000)
        val riKeyHex = intent.getStringExtra(EXTRA_RI_KEY_HEX).orEmpty()
        val riKeyId = intent.getIntExtra(EXTRA_RI_KEY_ID, 1)
        val riKey = hexToBytes(riKeyHex)

        if (address.isEmpty() || appVersion.isEmpty() || riKey.size != 16) {
            finishWithError("远程会话参数无效，请重新连接。")
            return
        }

        val supportedFormats = HardwareVideoDecoder.detectSupportedVideoFormats(codecPreference)
        connectionThread = Thread({
            var lastRc = -1
            for (attempt in 1..2) {
                if (stopping.get()) break
                lastStageFailure = null
                if (attempt == 2) {
                    mainHandler.post {
                        pushControlsState(
                            MoonlightBridge.getStats(),
                            statusOverride = "正在重试建立串流通道（2/2）…"
                        )
                    }
                    try {
                        Thread.sleep(600L)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
                if (stopping.get()) break
                val rc = synchronized(MoonlightBridge.sessionLock) {
                    if (stopping.get()) {
                        0
                    } else {
                        MoonlightBridge.nativeStartConnection(
                            address,
                            appVersion,
                            gfeVersion,
                            rtspUrl,
                            codecSupport,
                            width,
                            height,
                            fps,
                            bitrate,
                            1024,
                            supportedFormats,
                            fps * 100,
                            riKey,
                            riKeyId,
                            this
                        )
                    }
                }
                lastRc = rc
                if (rc == 0 || stopping.get()) break
                synchronized(MoonlightBridge.sessionLock) {
                    try {
                        MoonlightBridge.nativeStopConnection()
                    } catch (_: Throwable) {
                    }
                }
            }
            if (lastRc != 0 && !stopping.get()) {
                val msg = lastStageFailure
                    ?: "无法建立串流连接（错误码 $lastRc）。请确认 Sunshine 正在运行且 UDP 端口可达。"
                mainHandler.post {
                    if (stopping.get() || isFinishing) return@post
                    connectionErrorText = msg
                    connected = false
                    pushControlsState(MoonlightBridge.getStats())
                }
            }
        }, "LuluMoonlightStart").apply { start() }
    }

    // --- Hardware & Bluetooth Keyboard Routing (BUG-01 / BUG-02 / BUG-06) ---

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (connected && GamepadMapper.isGamepadSource(event.source) && event.actionMasked == MotionEvent.ACTION_MOVE) {
            val rx = if (event.getAxisValue(MotionEvent.AXIS_RX) != 0f) {
                event.getAxisValue(MotionEvent.AXIS_RX)
            } else {
                event.getAxisValue(MotionEvent.AXIS_Z)
            }
            val ry = if (event.getAxisValue(MotionEvent.AXIS_RY) != 0f) {
                event.getAxisValue(MotionEvent.AXIS_RY)
            } else {
                event.getAxisValue(MotionEvent.AXIS_RZ)
            }
            val lt = maxOf(
                event.getAxisValue(MotionEvent.AXIS_LTRIGGER),
                event.getAxisValue(MotionEvent.AXIS_BRAKE)
            )
            val rt = maxOf(
                event.getAxisValue(MotionEvent.AXIS_RTRIGGER),
                event.getAxisValue(MotionEvent.AXIS_GAS)
            )
            if (gamepadMapper.handleMotion(
                    deviceId = event.deviceId,
                    leftX = event.getAxisValue(MotionEvent.AXIS_X),
                    leftY = event.getAxisValue(MotionEvent.AXIS_Y),
                    rightX = rx,
                    rightY = ry,
                    leftTrigger = lt,
                    rightTrigger = rt,
                    hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X),
                    hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y)
                )
            ) {
                return true
            }
        }
        return super.dispatchGenericMotionEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        val deviceId = event.deviceId
        if (connected && GamepadMapper.isGamepadSource(event.source) &&
            (event.action == KeyEvent.ACTION_DOWN || event.action == KeyEvent.ACTION_UP)
        ) {
            if (gamepadMapper.handleKeyEvent(deviceId, keyCode, event.action == KeyEvent.ACTION_DOWN)) {
                return true
            }
        }
        val physicalKey = deviceId to keyCode

        if (event.action == KeyEvent.ACTION_UP) {
            val held = heldPhysicalKeys.remove(physicalKey)
            if (held != null) {
                val (vk, ext) = held
                if (heldPhysicalKeys.values.none { it.first == vk }) {
                    val mods = KeyCodeMap.modifiersFromMetaState(event.metaState, ext)
                    sendKey(vk, false, mods, ext)
                }
                return true
            }
            if (keyCode == KeyEvent.KEYCODE_BACK &&
                ((event.source and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE)
            ) {
                return true
            }
            return super.dispatchKeyEvent(event)
        }

        if (event.action == KeyEvent.ACTION_MULTIPLE) {
            val chars = event.characters
            if (!chars.isNullOrEmpty() && connected && !isLocalModalFocused()) {
                MoonlightBridge.nativeSendUtf8Text(chars.toByteArray(StandardCharsets.UTF_8))
                return true
            }
            return super.dispatchKeyEvent(event)
        }

        if (event.action != KeyEvent.ACTION_DOWN || !connected || !hasWindowFocus()) {
            return super.dispatchKeyEvent(event)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode) {
            return super.dispatchKeyEvent(event)
        }

        val mapped = KeyCodeMap.fromAndroidKeyCode(keyCode)
        val inputDevice = InputDevice.getDevice(deviceId)
        val isHardwareKb = deviceId > 0 && inputDevice != null && !inputDevice.isVirtual
        val isDesktopShortcut = event.isCtrlPressed || event.isAltPressed || event.isMetaPressed ||
            keyCode == KeyEvent.KEYCODE_ESCAPE || keyCode == KeyEvent.KEYCODE_TAB ||
            keyCode in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 ||
            keyCode in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT

        val route = InputRouter.decideKeyRoute(
            keyCode = keyCode,
            source = event.source,
            isHardwareKeyboard = isHardwareKb,
            hasRemoteMapping = mapped != null,
            localModalFocused = isLocalModalFocused(),
            remoteEditorAccepting = keyboard.acceptingIme,
            hardwareLocalImeMode = hardwareImeMode,
            isDesktopShortcutKey = isDesktopShortcut,
            viewOnlyMode = viewOnlyMode
        )

        return when (route) {
            InputRouter.KeyRoute.CONSUME_AS_MOUSE_BACK,
            InputRouter.KeyRoute.CONSUME_VIEW_ONLY -> true
            InputRouter.KeyRoute.SYSTEM_BACK -> {
                handleSystemBack()
                true
            }
            InputRouter.KeyRoute.LOCAL_IME_OR_VIEW -> super.dispatchKeyEvent(event)
            InputRouter.KeyRoute.DIRECT_REMOTE -> {
                val target = mapped ?: return super.dispatchKeyEvent(event)
                val mods = KeyCodeMap.modifiersFromMetaState(event.metaState, target.extended)
                heldPhysicalKeys[physicalKey] = target.vkCode to target.extended
                sendKey(target.vkCode, true, mods, target.extended)
                true
            }
        }
    }

    private fun isLocalModalFocused(): Boolean {
        val focus = currentFocus ?: return false
        return focus is EditText && focus !== keyboard.imeEditor
    }

    private fun sendKey(vk: Short, down: Boolean, modifiers: Byte, extended: Boolean) {
        val finalMods = if (extended) {
            (modifiers.toInt() or MoonlightBridge.MODIFIER_EXTENDED.toInt()).toByte()
        } else {
            modifiers
        }
        MoonlightBridge.nativeSendKeyboardEvent2(
            vk,
            if (down) MoonlightBridge.KEY_ACTION_DOWN else MoonlightBridge.KEY_ACTION_UP,
            finalMods,
            0
        )
    }

    private fun sendChord(vk: Short, modifiers: List<Short>, extended: Boolean) {
        var modMask = 0
        for (mod in modifiers) {
            modMask = modMask or when (mod) {
                KeyCodeMap.VK_LSHIFT, KeyCodeMap.VK_RSHIFT -> MoonlightBridge.MODIFIER_SHIFT.toInt()
                KeyCodeMap.VK_LCONTROL, KeyCodeMap.VK_RCONTROL -> MoonlightBridge.MODIFIER_CTRL.toInt()
                KeyCodeMap.VK_LMENU, KeyCodeMap.VK_RMENU -> MoonlightBridge.MODIFIER_ALT.toInt()
                KeyCodeMap.VK_LWIN, KeyCodeMap.VK_RWIN -> MoonlightBridge.MODIFIER_META.toInt()
                else -> 0
            }
            sendKey(mod, true, modMask.toByte(), mod == KeyCodeMap.VK_LWIN || mod == KeyCodeMap.VK_RWIN)
        }
        sendKey(vk, true, modMask.toByte(), extended)
        sendKey(vk, false, modMask.toByte(), extended)
        for (i in modifiers.indices.reversed()) {
            val mod = modifiers[i]
            sendKey(mod, false, 0, mod == KeyCodeMap.VK_LWIN || mod == KeyCodeMap.VK_RWIN)
        }
    }

    private fun releaseAllHeldKeys() {
        val snapshot = heldPhysicalKeys.values.toList()
        heldPhysicalKeys.clear()
        for ((vk, ext) in snapshot) {
            sendKey(vk, false, 0, ext)
        }
        keyboard.releaseAllModifiers()
    }

    // --- InputDeviceListener (unplug safety) ---------------------------------

    override fun onInputDeviceAdded(deviceId: Int) = Unit
    override fun onInputDeviceChanged(deviceId: Int) = Unit
    override fun onInputDeviceRemoved(deviceId: Int) {
        val toRelease = heldPhysicalKeys.entries.filter { it.key.first == deviceId }
        for (entry in toRelease) {
            heldPhysicalKeys.remove(entry.key)
            val (vk, ext) = entry.value
            if (heldPhysicalKeys.values.none { it.first == vk }) {
                sendKey(vk, false, 0, ext)
            }
        }
        streamView.inputDeviceRemoved(deviceId)
        gamepadMapper.removeDevice(deviceId)
    }

    // --- Navigation, Orientation, PiP & Lifecycle ----------------------------

    private fun handleSystemBack() {
        if (keyboard.close()) return
        if (controls.closeMenu()) return
        val now = System.currentTimeMillis()
        if (now - backPressedAt <= 2000L) {
            confirmDisconnect()
        } else {
            backPressedAt = now
            Toast.makeText(this, "再按一次返回以断开连接", Toast.LENGTH_SHORT).show()
        }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        handleSystemBack()
    }

    private fun requestAndStartMicPassthrough() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC_PERMISSION)
            return
        }
        startMicPassthrough()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MIC_PERMISSION) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startMicPassthrough()
            } else {
                Toast.makeText(this, "未授予麦克风权限，无法开启麦克风直连", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun startMicPassthrough() {
        val bridge = hostControl ?: return
        val hostAddr = intent.getStringExtra(EXTRA_ADDRESS).orEmpty()
        if (hostAddr.isEmpty()) return
        Thread({
            val grant = bridge.startMicSession()
            mainHandler.post {
                if (stopping.get() || isFinishing) return@post
                if (grant == null) {
                    Toast.makeText(this, "开启麦克风直连失败（请确认被控端已开启麦克风直连开关）", Toast.LENGTH_SHORT).show()
                    return@post
                }
                micStreamer?.stop()
                val streamer = MicStreamer(
                    hostAddress = hostAddr,
                    ingestPort = grant.port,
                    sessionToken = grant.token,
                    onStopped = { reason ->
                        mainHandler.post {
                            micActive = false
                            pushControlsState(MoonlightBridge.getStats())
                            if (!reason.isNullOrEmpty() && !stopping.get() && !isFinishing) {
                                Toast.makeText(this, reason, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                )
                micStreamer = streamer
                micActive = true
                streamer.start()
                pushControlsState(MoonlightBridge.getStats())
                val tip = if (grant.virtualCableDetected) {
                    "麦克风直连已开启（${grant.selectedDevice}）"
                } else {
                    "语音通道已连上，提示：对方电脑尚未安装 VB-Cable 虚拟声卡"
                }
                Toast.makeText(this, tip, Toast.LENGTH_SHORT).show()
            }
        }, "LuluMicNegotiate").start()
    }

    private fun stopMicPassthrough() {
        micStreamer?.stop()
        micStreamer = null
        val wasActive = micActive
        micActive = false
        val bridge = hostControl
        if (wasActive && bridge != null) {
            Thread({ bridge.stopMicSession() }, "LuluMicStop").start()
        }
        if (!stopping.get() && !isFinishing) {
            pushControlsState(MoonlightBridge.getStats())
        }
    }

    private fun refreshHostControlSnapshot() {
        val bridge = hostControl ?: return
        Thread({
            val privacy = bridge.fetchPrivacyStatus()
            val hw = bridge.fetchHardware()
            mainHandler.post {
                if (stopping.get() || isFinishing) return@post
                if (privacy != null) {
                    if (privacyActive && !privacy.active && privacy.dismissedByHost) {
                        Toast.makeText(this, "被控端已通过快捷键解除防窥屏", Toast.LENGTH_SHORT).show()
                    }
                    privacyActive = privacy.active
                    privacyDismissedByHost = privacy.dismissedByHost
                }
                if (hw != null) {
                    hostCpuPercent = hw.cpuPercent
                    hostMemUsedMb = hw.memoryUsedMb
                    hostMemTotalMb = hw.memoryTotalMb
                    hostGpuName = hw.gpuName
                }
                pushControlsState(MoonlightBridge.getStats())
            }
        }, "LuluHostTelemetry").start()
    }

    private fun applyAdaptiveHostResolution() {
        val bridge = hostControl ?: return
        val metrics = resources.displayMetrics
        val longEdge = maxOf(metrics.widthPixels, metrics.heightPixels).coerceIn(1280, 2560)
        val shortEdge = minOf(metrics.widthPixels, metrics.heightPixels).coerceAtLeast(720)
        val targetRatio = longEdge.toDouble() / shortEdge.toDouble()
        Thread({
            val fetched = bridge.fetchDisplays()
            val primary = fetched?.first?.firstOrNull { it.primary } ?: fetched?.first?.firstOrNull()
            if (primary == null) {
                mainHandler.post {
                    if (!stopping.get() && !isFinishing) {
                        Toast.makeText(this, "未读取到被控端显示器列表", Toast.LENGTH_SHORT).show()
                    }
                }
                return@Thread
            }
            val best = primary.modes
                .filter { it.width >= 1280 && it.height >= 720 && it.width >= it.height }
                .minByOrNull { mode ->
                    val ratio = mode.width.toDouble() / mode.height.toDouble()
                    val dist = kotlin.math.abs(ratio - targetRatio) / targetRatio
                    val sizePenalty = kotlin.math.abs(mode.width - longEdge) / longEdge.toDouble()
                    dist * 5.0 + sizePenalty * 0.8
                }
            val targetW = best?.width ?: (if (longEdge % 2 == 0) longEdge else longEdge - 1)
            val targetH = best?.height ?: (if (shortEdge % 2 == 0) shortEdge else shortEdge - 1)
            val targetHz = best?.refreshHz ?: 60
            val ok = bridge.setDisplayResolution(primary.deviceName, targetW, targetH, targetHz)
            mainHandler.post {
                if (stopping.get() || isFinishing) return@post
                Toast.makeText(
                    this,
                    if (ok) "已自适应切换被控端分辨率至 ${targetW}x${targetH}（断开自动恢复）"
                    else "被控端不支持切换至 ${targetW}x${targetH}",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }, "LuluAdaptiveDisplay").start()
    }

    private fun maybeRunAutoUnlock() {
        if (!autoUnlock || autoUnlockAttempted || viewOnlyMode) return
        if (unlockSecret.isNullOrEmpty()) return
        autoUnlockAttempted = true
        if (hostLocked) {
            // Host 47995 companion explicitly confirmed lock screen -> auto-type immediately
            mainHandler.postDelayed({ runUnlockSequence(automatic = true) }, 500L)
        } else {
            // Without 47995 lock telemetry we must not blindly type credentials into an
            // unlocked app; surface a 1-tap top banner for 12s instead.
            quickUnlockBannerVisible = true
            pushControlsState(MoonlightBridge.getStats())
            mainHandler.removeCallbacks(hideQuickUnlockRunnable)
            mainHandler.postDelayed(hideQuickUnlockRunnable, 12_000L)
        }
    }

    private fun runUnlockSequence(automatic: Boolean) {
        mainHandler.removeCallbacks(hideQuickUnlockRunnable)
        if (quickUnlockBannerVisible) {
            quickUnlockBannerVisible = false
            pushControlsState(MoonlightBridge.getStats())
        }
        val secret = unlockSecret
        if (secret.isNullOrEmpty() || !connected || stopping.get()) {
            if (!automatic) {
                Toast.makeText(this, "未保存锁屏密码，请先在设备设置中保存", Toast.LENGTH_SHORT).show()
            }
            return
        }
        Toast.makeText(
            this,
            if (automatic) "检测到锁屏，正在自动解锁…" else "正在输入已保存的锁屏密码…",
            Toast.LENGTH_SHORT
        ).show()

        // Windows LogonUI secure desktop ignores Unicode text events; send real hardware
        // Virtual-Key strokes (with explicit Shift state) after waking the lock curtain.
        val strokes = AsciiVkTypingEncoder.encode(secret)
        Thread({
            try {
                if (stopping.get() || !connected) return@Thread
                sendChord(0x20, emptyList(), extended = false) // Space to dismiss lock curtain
                Thread.sleep(1000L)
                for (stroke in strokes) {
                    if (stopping.get() || !connected) return@Thread
                    if (stroke.vk != 0.toShort()) {
                        if (stroke.shift) {
                            sendKey(KeyCodeMap.VK_LSHIFT, true, MoonlightBridge.MODIFIER_SHIFT, false)
                            Thread.sleep(15L)
                            sendKey(stroke.vk, true, MoonlightBridge.MODIFIER_SHIFT, false)
                            Thread.sleep(22L)
                            sendKey(stroke.vk, false, MoonlightBridge.MODIFIER_SHIFT, false)
                            Thread.sleep(15L)
                            sendKey(KeyCodeMap.VK_LSHIFT, false, 0, false)
                        } else {
                            sendKey(stroke.vk, true, 0, false)
                            Thread.sleep(22L)
                            sendKey(stroke.vk, false, 0, false)
                        }
                    } else if (!stroke.fallbackUtf8.isNullOrEmpty()) {
                        MoonlightBridge.nativeSendUtf8Text(
                            stroke.fallbackUtf8.toByteArray(StandardCharsets.UTF_8)
                        )
                    }
                    Thread.sleep(35L)
                }
                if (stopping.get() || !connected) return@Thread
                Thread.sleep(160L)
                sendChord(0x0D, emptyList(), extended = false) // Enter
            } catch (_: InterruptedException) {
                // Interrupted during teardown.
            }
        }, "LuluUnlockTyping").start()
    }

    private fun confirmDisconnect() {
        releaseAllHeldKeys()
        streamView.releaseAllInputs()
        gamepadMapper.releaseAll()
        val builder = AlertDialog.Builder(this)
            .setTitle("断开远程连接？")
            .setMessage("断开后将返回强哥远程设备列表。")
        var lockCheckBox: CheckBox? = null
        if (canLockHost) {
            val container = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                val pad = (20 * resources.displayMetrics.density).toInt()
                setPadding(pad, 0, pad, 0)
            }
            lockCheckBox = CheckBox(this).apply {
                text = "本次断开后立即锁屏被控电脑"
            }
            container.addView(lockCheckBox)
            builder.setView(container)
        }
        builder
            .setNegativeButton("取消", null)
            .setPositiveButton("断开") { _, _ ->
                shutdownAndFinish(
                    errorMessage = null,
                    lockHostOnExit = lockCheckBox?.isChecked == true
                )
            }
            .show()
    }

    private fun applyOrientation() {
        requestedOrientation = when (orientationMode) {
            SessionControlsOverlay.OrientationMode.AUTO -> ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
            SessionControlsOverlay.OrientationMode.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            SessionControlsOverlay.OrientationMode.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }

    private var systemImeBottomInset: Int = 0

    @Suppress("DEPRECATION")
    private fun installImeInsetsListener() {
        rootFrame.setOnApplyWindowInsetsListener { _, insets ->
            val imeBottom = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                insets.getInsets(android.view.WindowInsets.Type.ime()).bottom
            } else {
                insets.systemWindowInsetBottom
            }
            if (imeBottom != systemImeBottomInset) {
                systemImeBottomInset = imeBottom
                updateKeyboardInset()
            }
            insets
        }
    }

    private fun updateKeyboardInset() {
        keyboard.post {
            val dp = resources.displayMetrics.density
            val lp = keyboard.layoutParams as? FrameLayout.LayoutParams
            if (lp != null) {
                val targetGravity = if (keyboard.isDockedTop) Gravity.TOP else Gravity.BOTTOM
                val targetBottomMargin = if (keyboard.isDockedTop) 0 else systemImeBottomInset
                val targetRightMargin = rightDockInsetPx
                if (lp.gravity != targetGravity || lp.bottomMargin != targetBottomMargin || lp.rightMargin != targetRightMargin) {
                    lp.gravity = targetGravity
                    lp.bottomMargin = targetBottomMargin
                    lp.rightMargin = targetRightMargin
                    keyboard.layoutParams = lp
                }
            }
            val kbHeight = if (keyboard.isOpen) keyboard.height else 0
            val bottomInset = if (keyboard.isDockedTop) {
                systemImeBottomInset
            } else {
                systemImeBottomInset + kbHeight
            }
            streamView.setKeyboardInset(bottomInset)

            // Keep virtual mouse safely to the left of right dock and above keyboard/IME
            val vmLp = virtualMouse.layoutParams as? FrameLayout.LayoutParams
            if (vmLp != null) {
                val targetRightMargin = rightDockInsetPx + (14 * dp).toInt()
                if (vmLp.rightMargin != targetRightMargin) {
                    vmLp.rightMargin = targetRightMargin
                    virtualMouse.layoutParams = vmLp
                }
            }
            virtualMouse.updateSafeInsets(rightDockInsetPx, bottomInset)
        }
    }

    private fun tryEnterPictureInPicture() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        try {
            enterPictureInPictureMode(buildPiPParams())
        } catch (_: Exception) {
        }
    }

    private fun updatePiPParams() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || isDestroyed || isFinishing) return
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        try {
            setPictureInPictureParams(buildPiPParams())
        } catch (_: Exception) {
        }
    }

    private fun buildPiPParams(): PictureInPictureParams {
        val w = videoDecoder.configuredWidth.coerceAtLeast(16)
        val h = videoDecoder.configuredHeight.coerceAtLeast(9)
        val ratio = when {
            w * 100L > h * 239L -> Rational(239, 100)
            h * 100L > w * 239L -> Rational(100, 239)
            else -> Rational(w, h)
        }
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(ratio)
            .setSourceRectHint(streamView.getVideoBoundsInWindow())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(connected)
            builder.setSeamlessResizeEnabled(true)
        }
        return builder.build()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            releaseAllHeldKeys()
            keyboard.close()
        }
        streamView.pictureInPicture = isInPictureInPictureMode
        controls.setPictureInPicture(isInPictureInPictureMode)
        virtualMouse.visibility = if (isInPictureInPictureMode) View.GONE else virtualMouse.visibility
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyImmersiveSystemBars()
        } else {
            releaseAllHeldKeys()
            streamView.releaseAllInputs()
            gamepadMapper.releaseAll()
        }
    }

    @Suppress("DEPRECATION")
    private fun applyImmersiveSystemBars() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let { controller ->
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
            }
        } else {
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                )
        }
    }

    // --- MoonlightBridge.NativeCallbacks -------------------------------------

    override fun onStageStarting(stage: Int, stageName: String) {
        mainHandler.post {
            pushControlsState(MoonlightBridge.getStats(), statusOverride = "正在连接：$stageName…")
        }
    }

    override fun onStageComplete(stage: Int) = Unit

    override fun onStageFailed(stage: Int, stageName: String, errorCode: Int) {
        lastStageFailure = "连接阶段 $stageName 失败（错误码 $errorCode）。"
    }

    override fun onConnectionStarted() {
        mainHandler.post {
            pushControlsState(MoonlightBridge.getStats(), statusOverride = "等待首帧画面…")
        }
    }

    override fun onConnectionTerminated(errorCode: Int) {
        mainHandler.post {
            if (stopping.get() || isFinishing) return@post
            if (errorCode == 0) {
                shutdownAndFinish(null)
                return@post
            }
            if (StreamHealthAdvisor.shouldAutoReconnect(errorCode, autoReconnectAttempt)) {
                val nextAttempt = autoReconnectAttempt + 1
                Toast.makeText(
                    this,
                    "网络波动（错误码 $errorCode），正在自动重连（$nextAttempt/2）…",
                    Toast.LENGTH_SHORT
                ).show()
                shutdownAndFinish(
                    errorMessage = null,
                    reconnectPresetId = qualityPresetId,
                    reconnectCodec = codecPreference,
                    isAutoReconnect = true
                )
            } else {
                connected = false
                connectionErrorText =
                    "远程连接已中断（错误码 $errorCode）。可能是代理 TUN 或网络抖动导致，可尝试重新连接或切换 720p 流畅模式。"
                pushControlsState(MoonlightBridge.getStats())
            }
        }
    }

    override fun onConnectionStatusUpdate(status: Int) {
        if (status == MoonlightBridge.CONN_STATUS_POOR) {
            mainHandler.post {
                Toast.makeText(this, "当前网络波动较大，画面可能出现卡顿", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onVideoSetup(videoFormat: Int, width: Int, height: Int, redrawRate: Int): Int =
        videoDecoder.setup(videoFormat, width, height, redrawRate)

    override fun onVideoStart() = videoDecoder.start()
    override fun onVideoStop() = videoDecoder.stop()
    override fun onVideoCleanup() = videoDecoder.cleanup()

    override fun onVideoSubmitDecodeUnit(
        data: ByteArray,
        length: Int,
        frameNumber: Int,
        frameType: Int,
        presentationTimeUs: Long,
        hostProcessingLatencyTenthMs: Int
    ): Int = videoDecoder.submitDecodeUnit(data, length, frameType, presentationTimeUs)

    override fun onAudioInit(sampleRate: Int, channelCount: Int, samplesPerFrame: Int): Int =
        audioRenderer.init(sampleRate, channelCount, samplesPerFrame)

    override fun onAudioStart() = audioRenderer.start()
    override fun onAudioStop() = audioRenderer.stop()
    override fun onAudioCleanup() = audioRenderer.cleanup()
    override fun onAudioPlay(pcm: ShortArray, sampleCount: Int) = audioRenderer.play(pcm, sampleCount)

    // --- Teardown & helpers --------------------------------------------------

    private fun pushControlsState(stats: MoonlightBridge.StreamStats, statusOverride: String? = null) {
        controls.updateState(
            SessionControlsOverlay.StateSnapshot(
                deviceName = deviceName,
                connected = connected,
                statusText = statusOverride ?: if (connected) "已连接" else "正在连接…",
                errorText = connectionErrorText,
                trafficText = trafficTracker.formattedUsage(),
                muted = audioRenderer.isMuted(),
                viewOnly = viewOnlyMode,
                relativeTouch = streamView.relativeTouchMode,
                virtualMouseVisible = virtualMouse.visibility == View.VISIBLE,
                pointerCapture = streamView.pointerCaptureEnabled,
                hardwareImeMode = hardwareImeMode,
                zoomedTwoFingerScroll = streamView.zoomedTwoFingerScroll,
                nativeTouch = streamView.nativeTouchMode,
                supportsNativeTouch = stats.supportsPenTouch,
                orientationMode = orientationMode,
                qualityPresetId = qualityPresetId,
                codecPreference = codecPreference,
                connectedGamepads = gamepadMapper.connectedCount,
                hasSavedUnlockSecret = !unlockSecret.isNullOrEmpty(),
                showQuickUnlockBanner = quickUnlockBannerVisible,
                hasHostControl = hostControl != null,
                micActive = micActive,
                privacyActive = privacyActive,
                privacyDismissedByHost = privacyDismissedByHost,
                hostCpuPercent = hostCpuPercent,
                hostMemUsedMb = hostMemUsedMb,
                hostMemTotalMb = hostMemTotalMb,
                hostGpuName = hostGpuName,
                fps = videoDecoder.currentFps,
                width = videoDecoder.configuredWidth,
                height = videoDecoder.configuredHeight,
                rttMs = stats.rttMs,
                decodeLatencyMs = videoDecoder.lastDecodeLatencyMs,
                lossPercent = stats.videoLossPercent,
                codecLabel = videoDecoder.activeCodecLabel,
                customShortcuts = keyboard.activeShortcuts.map {
                    SessionControlsOverlay.CustomShortcutItem(
                        title = it.title,
                        vk = it.vk,
                        modifiers = it.modifiers,
                        extended = it.extended
                    )
                }
            )
        )
    }

    private fun finishWithError(message: String) {
        shutdownAndFinish(message)
    }

    private fun shutdownAndFinish(
        errorMessage: String?,
        reconnectPresetId: String? = null,
        reconnectCodec: String? = null,
        lockHostOnExit: Boolean = false,
        isAutoReconnect: Boolean = false
    ) {
        if (!stopping.compareAndSet(false, true)) return
        connected = false
        mainHandler.removeCallbacks(statsTicker)
        mainHandler.removeCallbacks(hideQuickUnlockRunnable)
        releaseAllHeldKeys()
        streamView.releaseAllInputs()
        gamepadMapper.releaseAll()
        stopMicPassthrough()
        // Stop hardware decoder & audio track synchronously BEFORE tearing down the
        // native connection or finishing the Activity so MediaCodec never touches a
        // destroyed Surface.
        videoDecoder.stop()
        audioRenderer.stop()
        unlockSecret = null
        hostControl = null
        StreamForegroundService.stop(this)

        val resultIntent = Intent().apply {
            if (!errorMessage.isNullOrEmpty()) putExtra(RESULT_EXTRA_ERROR, errorMessage)
            putExtra(RESULT_EXTRA_PREVIEW_SAVED, previewCaptured)
            if (!reconnectPresetId.isNullOrEmpty()) {
                putExtra(RESULT_EXTRA_RECONNECT_PRESET_ID, reconnectPresetId)
            }
            if (!reconnectCodec.isNullOrEmpty()) {
                putExtra(RESULT_EXTRA_RECONNECT_CODEC, reconnectCodec)
            }
            if (lockHostOnExit) {
                putExtra(RESULT_EXTRA_LOCK_HOST_ON_EXIT, true)
            }
            if (isAutoReconnect) {
                putExtra(RESULT_EXTRA_AUTO_RECONNECT, true)
            }
        }
        setResult(if (errorMessage == null) RESULT_OK else RESULT_CANCELED, resultIntent)

        // Wait for nativeStopConnection() to complete (bounded by 2.2s safety timer)
        // BEFORE calling finish(), guaranteeing the next reconnect Activity never races
        // against global moonlight-common-c teardown.
        val finishedOnce = AtomicBoolean(false)
        val finishNow = Runnable {
            if (finishedOnce.compareAndSet(false, true) && !isFinishing && !isDestroyed) {
                finish()
            }
        }
        mainHandler.postDelayed(finishNow, 2200L)

        Thread({
            synchronized(MoonlightBridge.sessionLock) {
                try {
                    MoonlightBridge.nativeInterruptConnection()
                    MoonlightBridge.nativeStopConnection()
                } catch (_: Throwable) {
                }
            }
            mainHandler.removeCallbacks(finishNow)
            mainHandler.post(finishNow)
        }, "LuluMoonlightStop").start()
    }

    override fun onDestroy() {
        stopMicPassthrough()
        videoDecoder.stop()
        audioRenderer.stop()
        unlockSecret = null
        hostControl = null
        inputManager?.unregisterInputDeviceListener(this)
        inputManager = null
        mainHandler.removeCallbacks(statsTicker)
        mainHandler.removeCallbacks(hideQuickUnlockRunnable)
        if (stopping.compareAndSet(false, true)) {
            StreamForegroundService.stop(this)
            Thread({
                synchronized(MoonlightBridge.sessionLock) {
                    try {
                        MoonlightBridge.nativeInterruptConnection()
                        MoonlightBridge.nativeStopConnection()
                    } catch (_: Throwable) {
                    }
                }
            }, "LuluMoonlightDestroy").start()
        }
        super.onDestroy()
    }

    private fun hexToBytes(hex: String): ByteArray {
        val clean = hex.trim()
        if (clean.length % 2 != 0 || clean.isEmpty()) return ByteArray(0)
        return ByteArray(clean.length / 2) { i ->
            clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }
}
