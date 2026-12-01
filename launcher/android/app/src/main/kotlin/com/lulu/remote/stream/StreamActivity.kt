// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.stream

import android.app.Activity
import android.app.AlertDialog
import android.app.PictureInPictureParams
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
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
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

        const val RESULT_EXTRA_ERROR = "error"
        const val RESULT_EXTRA_PREVIEW_SAVED = "previewSaved"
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
    private var hardwareImeMode = false
    private var orientationMode = SessionControlsOverlay.OrientationMode.AUTO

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
            setVideoSize(width, height, fps)
        }
        rootFrame.addView(
            streamView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )

        virtualMouse = VirtualMouseOverlay(this, streamView).apply {
            visibility = if (prefs.getBoolean("virtualMouseVisible", false)) View.VISIBLE else View.GONE
        }
        val dp = resources.displayMetrics.density
        rootFrame.addView(
            virtualMouse,
            FrameLayout.LayoutParams((164 * dp).toInt(), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
                bottomMargin = (24 * dp).toInt()
                rightMargin = (16 * dp).toInt()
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
        )
        rootFrame.addView(
            keyboard,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        )

        controls = SessionControlsOverlay(this, object : SessionControlsOverlay.Actions {
            override fun onToggleKeyboard() = keyboard.toggle()
            override fun onToggleVirtualMouse() {
                val show = virtualMouse.visibility != View.VISIBLE
                virtualMouse.visibility = if (show) View.VISIBLE else View.GONE
                prefs.edit().putBoolean("virtualMouseVisible", show).apply()
                pushControlsState(MoonlightBridge.getStats())
            }
            override fun onToggleRelativeTouch() {
                streamView.relativeTouchMode = !streamView.relativeTouchMode
                prefs.edit().putBoolean("relativeTouch", streamView.relativeTouchMode).apply()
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
            override fun onResetZoom() = streamView.resetViewport()
            override fun onSendCtrlAltDel() {
                sendChord(
                    0x2E,
                    listOf(KeyCodeMap.VK_LCONTROL, KeyCodeMap.VK_LMENU),
                    extended = true
                )
            }
            override fun onEnterPiP() = tryEnterPictureInPicture()
            override fun onDisconnect() = confirmDisconnect()
        })
        rootFrame.addView(
            controls,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )

        setContentView(rootFrame)
        applyImmersiveSystemBars()

        inputManager = getSystemService(InputManager::class.java)?.also {
            it.registerInputDeviceListener(this, mainHandler)
        }

        StreamForegroundService.start(this, deviceName)
        startNativeStream()
        mainHandler.postDelayed(statsTicker, 1000L)
    }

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

        val supportedFormats = HardwareVideoDecoder.detectSupportedVideoFormats()
        connectionThread = Thread({
            val rc = MoonlightBridge.nativeStartConnection(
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
            if (rc != 0 && !stopping.get()) {
                mainHandler.post {
                    finishWithError("无法建立串流连接（错误码 $rc）。请确认 Sunshine 正在运行且 UDP 端口可达。")
                }
            }
        }, "LuluMoonlightStart").apply { start() }
    }

    // --- Hardware & Bluetooth Keyboard Routing (BUG-01 / BUG-02 / BUG-06) ---

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        val deviceId = event.deviceId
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
            isDesktopShortcutKey = isDesktopShortcut
        )

        return when (route) {
            InputRouter.KeyRoute.CONSUME_AS_MOUSE_BACK -> true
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

    private fun confirmDisconnect() {
        releaseAllHeldKeys()
        streamView.releaseAllInputs()
        AlertDialog.Builder(this)
            .setTitle("断开远程连接？")
            .setMessage("断开后将返回强哥远程设备列表。")
            .setNegativeButton("取消", null)
            .setPositiveButton("断开") { _, _ -> shutdownAndFinish(null) }
            .show()
    }

    private fun applyOrientation() {
        requestedOrientation = when (orientationMode) {
            SessionControlsOverlay.OrientationMode.AUTO -> ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
            SessionControlsOverlay.OrientationMode.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            SessionControlsOverlay.OrientationMode.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }

    private fun updateKeyboardInset() {
        keyboard.post {
            val inset = if (keyboard.isOpen) keyboard.height else 0
            streamView.setKeyboardInset(inset)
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
        mainHandler.post {
            finishWithError("连接阶段 $stageName 失败（错误码 $errorCode）。")
        }
    }

    override fun onConnectionStarted() {
        mainHandler.post {
            pushControlsState(MoonlightBridge.getStats(), statusOverride = "等待首帧画面…")
        }
    }

    override fun onConnectionTerminated(errorCode: Int) {
        mainHandler.post {
            val message = if (errorCode == 0) null else "远程连接已中断（错误码 $errorCode）。"
            shutdownAndFinish(message)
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
                muted = audioRenderer.isMuted(),
                relativeTouch = streamView.relativeTouchMode,
                virtualMouseVisible = virtualMouse.visibility == View.VISIBLE,
                pointerCapture = streamView.pointerCaptureEnabled,
                hardwareImeMode = hardwareImeMode,
                zoomedTwoFingerScroll = streamView.zoomedTwoFingerScroll,
                nativeTouch = streamView.nativeTouchMode,
                supportsNativeTouch = stats.supportsPenTouch,
                orientationMode = orientationMode,
                fps = videoDecoder.currentFps,
                width = videoDecoder.configuredWidth,
                height = videoDecoder.configuredHeight,
                rttMs = stats.rttMs,
                decodeLatencyMs = videoDecoder.lastDecodeLatencyMs,
                lossPercent = stats.videoLossPercent,
                codecLabel = videoDecoder.activeCodecLabel
            )
        )
    }

    private fun finishWithError(message: String) {
        shutdownAndFinish(message)
    }

    private fun shutdownAndFinish(errorMessage: String?) {
        if (!stopping.compareAndSet(false, true)) return
        mainHandler.removeCallbacks(statsTicker)
        releaseAllHeldKeys()
        streamView.releaseAllInputs()
        StreamForegroundService.stop(this)

        val resultIntent = Intent().apply {
            if (!errorMessage.isNullOrEmpty()) putExtra(RESULT_EXTRA_ERROR, errorMessage)
            putExtra(RESULT_EXTRA_PREVIEW_SAVED, previewCaptured)
        }
        setResult(if (errorMessage == null) RESULT_OK else RESULT_CANCELED, resultIntent)

        Thread({
            try {
                MoonlightBridge.nativeInterruptConnection()
                MoonlightBridge.nativeStopConnection()
            } catch (_: Throwable) {
            }
        }, "LuluMoonlightStop").start()

        if (!isFinishing) finish()
    }

    override fun onDestroy() {
        inputManager?.unregisterInputDeviceListener(this)
        inputManager = null
        mainHandler.removeCallbacks(statsTicker)
        StreamForegroundService.stop(this)
        if (stopping.compareAndSet(false, true)) {
            Thread({
                try {
                    MoonlightBridge.nativeInterruptConnection()
                    MoonlightBridge.nativeStopConnection()
                } catch (_: Throwable) {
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
