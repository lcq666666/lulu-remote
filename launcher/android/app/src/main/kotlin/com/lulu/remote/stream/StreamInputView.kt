// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.stream

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.PointerIcon
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Full-screen remote video Surface + unified input capture view.
 *
 * Fixes applied over CrossDesk's RemoteVideoView:
 * - BUG-03: Unified top-level `onGenericMotionEvent` + `onCapturedPointerEvent`
 *   forwarding both `AXIS_VSCROLL` and `AXIS_HSCROLL` via Moonlight high-res
 *   scroll without ever dropping events on letterbox margins.
 * - BUG-04: Android 8+ `requestPointerCapture()` + `PointerIcon.TYPE_NULL`
 *   eliminates dual cursors and screen-edge walls, maps all 5 mouse buttons
 *   (including X1/X2 side buttons), and keeps hardware mice active in game mode.
 * - BUG-05: Supports decoupled zoomed scrolling (optional 2-finger scroll /
 *   3-finger pan mode so users can scroll pages while zoomed in).
 * - BUG-07/08: Supports external touchpads, 2-finger tap right-click, 3-finger
 *   tap keyboard toggle, double-tap-and-drag in trackpad mode, and corner edge-snap.
 */
@SuppressLint("ViewConstructor")
class StreamInputView(
    context: Context,
    private val onSurfaceReady: (Surface?) -> Unit,
    private val onThreeFingerTap: () -> Unit,
    private val onRemotePointerInteract: () -> Unit
) : FrameLayout(context), SurfaceHolder.Callback {

    companion object {
        private const val REF_W: Short = 4096
        private const val REF_H: Short = 4096
        private const val EDGE_SNAP_DP = 18f
        private const val MULTI_TAP_TIMEOUT_MS = 240L
        private const val DOUBLE_TAP_WINDOW_MS = 280L
        private const val LONG_PRESS_MS = 450L
    }

    val viewport = RemoteViewport()
    val scrollAccumulator = HighResScrollAccumulator()
    val buttonState = MouseButtonState { pressed, button ->
        MoonlightBridge.nativeSendMouseButton(
            if (pressed) MoonlightBridge.BUTTON_ACTION_PRESS else MoonlightBridge.BUTTON_ACTION_RELEASE,
            button
        )
    }

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val pinchSlop = touchSlop * 0.55f
    private val mainHandler = Handler(Looper.getMainLooper())

    private val surfaceView = SurfaceView(context)
    private val cursorOverlay = CursorOverlay(context)

    private var videoW = 1920
    private var videoH = 1080
    private var preferredFps = 60

    // Normalized cursor position [0, 1]
    var cursorX = 0.5f
        private set
    var cursorY = 0.5f
        private set

    // Input mode preferences
    var relativeTouchMode = true
        set(value) {
            releaseAllInputs()
            field = value
        }
    var pointerCaptureEnabled = false
        set(value) {
            field = value
            applyPointerCapture()
        }
    var zoomedTwoFingerScroll = true
    var nativeTouchMode = false
        set(value) {
            releaseAllInputs()
            field = value
        }
    var viewOnlyMode = false
        set(value) {
            if (field == value) return
            releaseAllInputs()
            field = value
            applyPointerCapture()
            cursorOverlay.invalidate()
        }
    var pictureInPicture = false
        set(value) {
            if (field == value) return
            field = value
            releaseAllInputs()
            cursorOverlay.visibility = if (value) GONE else VISIBLE
            fitVideo()
        }

    private var showLocalCursor = true
    private var activeHardwareMouseDevice = Int.MIN_VALUE
    private var hardwareButtonsExtra = 0

    // Single-finger / multi-finger touch gesture state
    private var maxPointersInGesture = 0
    private var gestureDownTime = 0L
    private var gestureMoved = false
    private var singleDownX = 0f
    private var singleDownY = 0f
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var lastTapUpTime = 0L
    private var lastTapUpX = 0f
    private var lastTapUpY = 0f
    private var doubleTapDragging = false
    private var absoluteDragging = false
    private var longPressTriggered = false
    private var multiDownFocusX = 0f
    private var multiDownFocusY = 0f
    private var lastMultiFocusX = 0f
    private var lastMultiFocusY = 0f
    private var lastPinchSpan = 0f
    private var pinching = false

    private val longPressRunnable = Runnable {
        if (!gestureMoved && maxPointersInGesture == 1 && !buttonState.hasVirtualButtonPressed) {
            longPressTriggered = true
            performRightClick()
        }
    }

    init {
        setBackgroundColor(Color.BLACK)
        isFocusable = true
        isFocusableInTouchMode = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            pointerIcon = PointerIcon.getSystemIcon(context, PointerIcon.TYPE_NULL)
        }
        surfaceView.holder.addCallback(this)
        addView(surfaceView, LayoutParams(1, 1, Gravity.CENTER))
        addView(cursorOverlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun setVideoSize(width: Int, height: Int, fps: Int = preferredFps) {
        if (width <= 0 || height <= 0) return
        videoW = width
        videoH = height
        preferredFps = fps
        applyPreferredFrameRate(surfaceView.holder.surface)
        fitVideo()
    }

    fun setKeyboardInset(insetPx: Int) {
        if (viewport.setKeyboardInset(insetPx)) {
            updateSurfaceLayout()
        }
    }

    fun setRightDockInset(insetPx: Int) {
        if (viewport.setRightDockInset(insetPx)) {
            updateSurfaceLayout()
        }
    }

    fun resetViewport() {
        releaseAllInputs()
        viewport.reset()
        applyViewportTransform()
    }

    fun getVideoBoundsInWindow(): Rect {
        val rect = Rect()
        surfaceView.getGlobalVisibleRect(rect)
        return rect
    }

    fun applyPointerCapture() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (pointerCaptureEnabled && !viewOnlyMode && !pictureInPicture && hasWindowFocus()) {
            requestFocus()
            requestPointerCapture()
        } else if (hasPointerCapture()) {
            releasePointerCapture()
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) {
            applyPointerCapture()
        } else {
            releaseAllInputs()
        }
    }

    fun inputDeviceRemoved(deviceId: Int) {
        if (activeHardwareMouseDevice == deviceId) {
            activeHardwareMouseDevice = Int.MIN_VALUE
            hardwareButtonsExtra = 0
            buttonState.setHardwareButtons(0)
        }
    }

    fun releaseAllInputs() {
        mainHandler.removeCallbacks(longPressRunnable)
        activeHardwareMouseDevice = Int.MIN_VALUE
        hardwareButtonsExtra = 0
        doubleTapDragging = false
        absoluteDragging = false
        scrollAccumulator.reset()
        buttonState.releaseAll()
        if (nativeTouchMode) {
            MoonlightBridge.nativeSendTouchEvent(
                MoonlightBridge.LI_TOUCH_EVENT_CANCEL_ALL, 0, 0f, 0f, 0f, 0f, 0f, MoonlightBridge.LI_ROT_UNKNOWN
            )
        }
    }

    fun sendAbsoluteCursor(normX: Float, normY: Float) {
        cursorX = normX.coerceIn(0f, 1f)
        cursorY = normY.coerceIn(0f, 1f)
        val px = (cursorX * REF_W).roundToInt().coerceIn(0, REF_W.toInt()).toShort()
        val py = (cursorY * REF_H).roundToInt().coerceIn(0, REF_H.toInt()).toShort()
        MoonlightBridge.nativeSendMousePosition(px, py, REF_W, REF_H)
        cursorOverlay.invalidate()
    }

    fun sendRelativeCursorDelta(dxPx: Float, dyPx: Float, allowFollow: Boolean = true) {
        if (!dxPx.isFinite() || !dyPx.isFinite() || (dxPx == 0f && dyPx == 0f)) return
        if (viewport.width <= 0f || viewport.height <= 0f) return
        cursorX = (cursorX + dxPx / viewport.width).coerceIn(0f, 1f)
        cursorY = (cursorY + dyPx / viewport.height).coerceIn(0f, 1f)
        if (allowFollow) {
            viewport.followPointerIfNeeded(cursorX, cursorY, 18f * density)
            applyViewportTransform()
        }
        sendAbsoluteCursor(cursorX, cursorY)
    }

    fun sendHighResScroll(hAxis: Float, vAxis: Float) {
        val delta = scrollAccumulator.accumulate(hAxis, vAxis)
        if (delta.verticalUnits != 0.toShort()) {
            MoonlightBridge.nativeSendHighResScroll(delta.verticalUnits)
        }
        if (delta.horizontalUnits != 0.toShort()) {
            MoonlightBridge.nativeSendHighResHScroll(delta.horizontalUnits)
        }
    }

    fun performLeftClick() {
        onRemotePointerInteract()
        MoonlightBridge.nativeSendMouseButton(MoonlightBridge.BUTTON_ACTION_PRESS, MoonlightBridge.BUTTON_LEFT)
        MoonlightBridge.nativeSendMouseButton(MoonlightBridge.BUTTON_ACTION_RELEASE, MoonlightBridge.BUTTON_LEFT)
    }

    fun performRightClick() {
        onRemotePointerInteract()
        MoonlightBridge.nativeSendMouseButton(MoonlightBridge.BUTTON_ACTION_PRESS, MoonlightBridge.BUTTON_RIGHT)
        MoonlightBridge.nativeSendMouseButton(MoonlightBridge.BUTTON_ACTION_RELEASE, MoonlightBridge.BUTTON_RIGHT)
    }

    fun performMiddleClick() {
        onRemotePointerInteract()
        MoonlightBridge.nativeSendMouseButton(MoonlightBridge.BUTTON_ACTION_PRESS, MoonlightBridge.BUTTON_MIDDLE)
        MoonlightBridge.nativeSendMouseButton(MoonlightBridge.BUTTON_ACTION_RELEASE, MoonlightBridge.BUTTON_MIDDLE)
    }

    // --- Captured pointer path (Android 8+ relative hardware mouse, BUG-04) --

    override fun onCapturedPointerEvent(event: MotionEvent): Boolean {
        if (pictureInPicture) return false
        if (viewOnlyMode) return true
        showLocalCursor = false
        cursorOverlay.invalidate()
        val action = event.actionMasked
        when (action) {
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_HOVER_MOVE -> {
                val dx = event.x.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                val dy = event.y.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                if (dx != 0.toShort() || dy != 0.toShort()) {
                    MoonlightBridge.nativeSendMouseMove(dx, dy)
                }
            }
            MotionEvent.ACTION_SCROLL -> {
                sendHighResScroll(
                    event.getAxisValue(MotionEvent.AXIS_HSCROLL),
                    event.getAxisValue(MotionEvent.AXIS_VSCROLL)
                )
            }
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_BUTTON_PRESS,
            MotionEvent.ACTION_UP, MotionEvent.ACTION_BUTTON_RELEASE -> {
                syncHardwareButtons(event)
            }
        }
        return true
    }

    // --- Unified generic motion path (BUG-03 / BUG-04 / BUG-07) --------------

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (pictureInPicture) return false
        if (viewOnlyMode) return true
        val isPointer = InputRouter.isPointerDeviceSource(event.source, event.getToolType(0))
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_SCROLL) {
            // BUG-03 FIX: Never reject scroll events on letterbox margins!
            if (isPointer) {
                showLocalCursor = true
                sendAbsoluteCursor(
                    viewport.clampNormalizedX(event.x),
                    viewport.clampNormalizedY(event.y)
                )
            }
            sendHighResScroll(
                event.getAxisValue(MotionEvent.AXIS_HSCROLL),
                event.getAxisValue(MotionEvent.AXIS_VSCROLL)
            )
            return true
        }
        if (isPointer && (action == MotionEvent.ACTION_HOVER_MOVE ||
                action == MotionEvent.ACTION_HOVER_ENTER ||
                action == MotionEvent.ACTION_BUTTON_PRESS ||
                action == MotionEvent.ACTION_BUTTON_RELEASE)
        ) {
            return handleHardwareMouseEvent(event)
        }
        return super.onGenericMotionEvent(event)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (pictureInPicture) return false
        if (viewOnlyMode) {
            return handleViewOnlyTouch(event)
        }

        // 1. External hardware mouse / touchpad (BUG-03 / BUG-04 / BUG-07)
        if (InputRouter.isPointerDeviceSource(event.source, event.getToolType(0))) {
            return handleHardwareMouseEvent(event)
        }

        // 2. Stylus / Pen direct forwarding if host supports Sunshine pen events
        val toolType = event.getToolType(0)
        if (toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER) {
            return handleStylusEvent(event, toolType == MotionEvent.TOOL_TYPE_ERASER)
        }

        // 3. Sunshine native multi-touch mode
        if (nativeTouchMode) {
            return handleNativeMultiTouch(event)
        }

        // 4. Enhanced CrossDesk-grade touch gestures (BUG-05 / BUG-08)
        return handleTouchGesture(event)
    }

    private fun handleHardwareMouseEvent(event: MotionEvent): Boolean {
        showLocalCursor = true
        val action = event.actionMasked
        val device = event.deviceId
        if (action == MotionEvent.ACTION_CANCEL) {
            if (activeHardwareMouseDevice == device) {
                activeHardwareMouseDevice = Int.MIN_VALUE
                hardwareButtonsExtra = 0
                buttonState.setHardwareButtons(0)
            }
            return true
        }
        // BUG-03 FIX: Always clamp coordinates to [0, 1] rather than dropping in letterbox
        val nx = viewport.clampNormalizedX(event.x)
        val ny = viewport.clampNormalizedY(event.y)
        sendAbsoluteCursor(nx, ny)

        if (action == MotionEvent.ACTION_SCROLL) {
            sendHighResScroll(
                event.getAxisValue(MotionEvent.AXIS_HSCROLL),
                event.getAxisValue(MotionEvent.AXIS_VSCROLL)
            )
            return true
        }
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_BUTTON_PRESS ||
            action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP ||
            action == MotionEvent.ACTION_BUTTON_RELEASE
        ) {
            activeHardwareMouseDevice = device
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_BUTTON_PRESS) {
                onRemotePointerInteract()
            }
            syncHardwareButtons(event)
        }
        return true
    }

    private fun syncHardwareButtons(event: MotionEvent) {
        val action = event.actionMasked
        var mask = event.buttonState
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            if (action == MotionEvent.ACTION_BUTTON_PRESS) {
                hardwareButtonsExtra = hardwareButtonsExtra or (event.actionButton and mask.inv())
            } else if (action == MotionEvent.ACTION_BUTTON_RELEASE) {
                hardwareButtonsExtra = hardwareButtonsExtra and event.actionButton.inv()
                mask = mask and event.actionButton.inv()
            }
        }
        // Touchpad tap-click can report ACTION_DOWN with buttonState == 0
        if (action == MotionEvent.ACTION_DOWN && mask == 0 && hardwareButtonsExtra == 0) {
            mask = MotionEvent.BUTTON_PRIMARY
        } else if (action == MotionEvent.ACTION_UP && mask == 0) {
            hardwareButtonsExtra = 0
        }
        mask = mask or hardwareButtonsExtra
        var mapped = 0
        if ((mask and MotionEvent.BUTTON_PRIMARY) != 0) mapped = mapped or InputRouter.BTN_PRIMARY
        if ((mask and MotionEvent.BUTTON_SECONDARY) != 0) mapped = mapped or InputRouter.BTN_SECONDARY
        if ((mask and MotionEvent.BUTTON_TERTIARY) != 0) mapped = mapped or InputRouter.BTN_TERTIARY
        if ((mask and MotionEvent.BUTTON_BACK) != 0) mapped = mapped or InputRouter.BTN_BACK
        if ((mask and MotionEvent.BUTTON_FORWARD) != 0) mapped = mapped or InputRouter.BTN_FORWARD
        buttonState.setHardwareButtons(mapped)
        if (mapped == 0) {
            activeHardwareMouseDevice = Int.MIN_VALUE
        }
    }

    private fun handleStylusEvent(event: MotionEvent, eraser: Boolean): Boolean {
        val nx = viewport.clampNormalizedX(event.x)
        val ny = viewport.clampNormalizedY(event.y)
        val liType = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> MoonlightBridge.LI_TOUCH_EVENT_DOWN
            MotionEvent.ACTION_MOVE -> MoonlightBridge.LI_TOUCH_EVENT_MOVE
            MotionEvent.ACTION_UP -> MoonlightBridge.LI_TOUCH_EVENT_UP
            MotionEvent.ACTION_HOVER_MOVE, MotionEvent.ACTION_HOVER_ENTER -> MoonlightBridge.LI_TOUCH_EVENT_HOVER
            else -> MoonlightBridge.LI_TOUCH_EVENT_CANCEL
        }
        val tool = if (eraser) MoonlightBridge.LI_TOOL_TYPE_ERASER else MoonlightBridge.LI_TOOL_TYPE_PEN
        val sent = MoonlightBridge.nativeSendPenEvent(
            liType,
            tool,
            0,
            nx,
            ny,
            event.pressure.coerceIn(0f, 1f),
            0f,
            0f,
            MoonlightBridge.LI_ROT_UNKNOWN,
            MoonlightBridge.LI_TILT_UNKNOWN
        )
        if (sent != 0) {
            // Fallback to mouse position + left button if host lacks pen support
            sendAbsoluteCursor(nx, ny)
            if (event.actionMasked == MotionEvent.ACTION_DOWN) buttonState.setGestureLeft(true)
            else if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                buttonState.setGestureLeft(false)
            }
        }
        return true
    }

    private fun handleNativeMultiTouch(event: MotionEvent): Boolean {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_CANCEL) {
            MoonlightBridge.nativeSendTouchEvent(
                MoonlightBridge.LI_TOUCH_EVENT_CANCEL_ALL, 0, 0f, 0f, 0f, 0f, 0f, MoonlightBridge.LI_ROT_UNKNOWN
            )
            return true
        }
        val edgeTol = EDGE_SNAP_DP * density
        for (i in 0 until event.pointerCount) {
            if (action != MotionEvent.ACTION_MOVE && i != event.actionIndex) continue
            val px = event.getX(i)
            val py = event.getY(i)
            if ((action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) &&
                !viewport.contains(px, py, edgeTol)
            ) {
                continue
            }
            val type = when (action) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> MoonlightBridge.LI_TOUCH_EVENT_DOWN
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> MoonlightBridge.LI_TOUCH_EVENT_UP
                else -> MoonlightBridge.LI_TOUCH_EVENT_MOVE
            }
            MoonlightBridge.nativeSendTouchEvent(
                type,
                event.getPointerId(i),
                viewport.clampNormalizedX(px),
                viewport.clampNormalizedY(py),
                event.getPressure(i).coerceIn(0f, 1f),
                0f,
                0f,
                MoonlightBridge.LI_ROT_UNKNOWN
            )
        }
        return true
    }

    private fun handleViewOnlyTouch(event: MotionEvent): Boolean {
        val action = event.actionMasked
        val count = event.pointerCount
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchX = event.x
                lastTouchY = event.y
                pinching = false
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                val (fx, fy, span) = computeMultiFocus(event, -1)
                lastMultiFocusX = fx
                lastMultiFocusY = fy
                lastPinchSpan = span
                pinching = true
            }
            MotionEvent.ACTION_MOVE -> {
                if (count >= 2) {
                    val (fx, fy, span) = computeMultiFocus(event, -1)
                    if (lastPinchSpan > 0f && span > 0f) {
                        viewport.zoomBy(span / lastPinchSpan, lastMultiFocusX, lastMultiFocusY)
                        lastPinchSpan = span
                    }
                    viewport.panBy(fx - lastMultiFocusX, fy - lastMultiFocusY)
                    applyViewportTransform()
                    lastMultiFocusX = fx
                    lastMultiFocusY = fy
                } else if (count == 1 && viewport.isZoomed) {
                    viewport.panBy(event.x - lastTouchX, event.y - lastTouchY)
                    applyViewportTransform()
                    lastTouchX = event.x
                    lastTouchY = event.y
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                pinching = false
                viewport.finishGesture()
                applyViewportTransform()
            }
        }
        return true
    }

    private fun handleTouchGesture(event: MotionEvent): Boolean {
        showLocalCursor = true
        val action = event.actionMasked
        val count = event.pointerCount

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                mainHandler.removeCallbacks(longPressRunnable)
                maxPointersInGesture = 1
                gestureDownTime = event.eventTime
                gestureMoved = false
                longPressTriggered = false
                pinching = false
                singleDownX = event.x
                singleDownY = event.y
                lastTouchX = event.x
                lastTouchY = event.y

                // BUG-08: Double-tap-and-drag in relative trackpad mode
                val isQuickSecondTap = (event.eventTime - lastTapUpTime) <= DOUBLE_TAP_WINDOW_MS &&
                    hypot(event.x - lastTapUpX, event.y - lastTapUpY) <= touchSlop * 2.5f
                if (relativeTouchMode && isQuickSecondTap && !buttonState.hasVirtualButtonPressed) {
                    doubleTapDragging = true
                    onRemotePointerInteract()
                    buttonState.setGestureLeft(true)
                } else {
                    doubleTapDragging = false
                    if (!relativeTouchMode) {
                        val edgeTol = EDGE_SNAP_DP * density
                        if (viewport.contains(event.x, event.y, edgeTol)) {
                            sendAbsoluteCursor(
                                viewport.clampNormalizedX(event.x),
                                viewport.clampNormalizedY(event.y)
                            )
                        }
                    }
                    mainHandler.postDelayed(longPressRunnable, LONG_PRESS_MS)
                }
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                mainHandler.removeCallbacks(longPressRunnable)
                maxPointersInGesture = max(maxPointersInGesture, count)
                if (doubleTapDragging || absoluteDragging) {
                    buttonState.setGestureLeft(false)
                    doubleTapDragging = false
                    absoluteDragging = false
                }
                val (fx, fy, span) = computeMultiFocus(event, -1)
                multiDownFocusX = fx
                multiDownFocusY = fy
                lastMultiFocusX = fx
                lastMultiFocusY = fy
                lastPinchSpan = span
            }

            MotionEvent.ACTION_MOVE -> {
                if (maxPointersInGesture == 1 && count == 1) {
                    val dx = event.x - lastTouchX
                    val dy = event.y - lastTouchY
                    if (!gestureMoved && hypot(event.x - singleDownX, event.y - singleDownY) > touchSlop) {
                        gestureMoved = true
                        mainHandler.removeCallbacks(longPressRunnable)
                        if (!relativeTouchMode && !buttonState.hasVirtualButtonPressed) {
                            onRemotePointerInteract()
                            buttonState.setGestureLeft(true)
                            absoluteDragging = true
                        }
                    }
                    if (gestureMoved) {
                        if (relativeTouchMode) {
                            sendRelativeCursorDelta(dx, dy)
                        } else {
                            sendAbsoluteCursor(
                                viewport.clampNormalizedX(event.x),
                                viewport.clampNormalizedY(event.y)
                            )
                        }
                    }
                    lastTouchX = event.x
                    lastTouchY = event.y
                } else if (count >= 2) {
                    val (fx, fy, span) = computeMultiFocus(event, -1)
                    if (!gestureMoved && hypot(fx - multiDownFocusX, fy - multiDownFocusY) > touchSlop) {
                        gestureMoved = true
                    }
                    handleMultiFingerMove(count, fx, fy, span)
                    lastMultiFocusX = fx
                    lastMultiFocusY = fy
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                val lifted = event.actionIndex
                if (count - 1 >= 2) {
                    val (fx, fy, span) = computeMultiFocus(event, lifted)
                    lastMultiFocusX = fx
                    lastMultiFocusY = fy
                    lastPinchSpan = span
                }
            }

            MotionEvent.ACTION_UP -> {
                mainHandler.removeCallbacks(longPressRunnable)
                val duration = event.eventTime - gestureDownTime
                if (doubleTapDragging || absoluteDragging) {
                    buttonState.setGestureLeft(false)
                    doubleTapDragging = false
                    absoluteDragging = false
                } else if (!gestureMoved && !longPressTriggered && !buttonState.hasVirtualButtonPressed) {
                    when {
                        // BUG-08: Three-finger tap -> toggle keyboard
                        maxPointersInGesture >= 3 && duration <= MULTI_TAP_TIMEOUT_MS -> {
                            onThreeFingerTap()
                        }
                        // BUG-08: Two-finger tap -> instant right-click
                        maxPointersInGesture == 2 && duration <= MULTI_TAP_TIMEOUT_MS -> {
                            performRightClick()
                        }
                        // Single-finger tap -> left-click
                        maxPointersInGesture == 1 -> {
                            if (!relativeTouchMode) {
                                val edgeTol = EDGE_SNAP_DP * density
                                if (viewport.contains(event.x, event.y, edgeTol)) {
                                    sendAbsoluteCursor(
                                        viewport.clampNormalizedX(event.x),
                                        viewport.clampNormalizedY(event.y)
                                    )
                                    performLeftClick()
                                }
                            } else {
                                performLeftClick()
                            }
                            lastTapUpTime = event.eventTime
                            lastTapUpX = event.x
                            lastTapUpY = event.y
                        }
                    }
                }
                viewport.finishGesture()
                applyViewportTransform()
            }

            MotionEvent.ACTION_CANCEL -> {
                mainHandler.removeCallbacks(longPressRunnable)
                if (doubleTapDragging || absoluteDragging) {
                    buttonState.setGestureLeft(false)
                    doubleTapDragging = false
                    absoluteDragging = false
                }
                viewport.finishGesture()
                applyViewportTransform()
            }
        }
        return true
    }

    private fun handleMultiFingerMove(count: Int, fx: Float, fy: Float, span: Float) {
        if (buttonState.hasVirtualButtonPressed) return

        // 3 fingers always pan viewport when zoomed (BUG-05 decoupled scroll/pan)
        if (count >= 3) {
            if (viewport.isZoomed) {
                viewport.panBy(fx - lastMultiFocusX, fy - lastMultiFocusY)
                applyViewportTransform()
            }
            return
        }

        // 2 fingers: check pinch zoom first
        if (!pinching && abs(span - lastPinchSpan) >= pinchSlop) {
            pinching = true
        }
        if (pinching) {
            if (lastPinchSpan > 0f) {
                viewport.zoomBy(span / lastPinchSpan, lastMultiFocusX, lastMultiFocusY)
                lastPinchSpan = span
            }
            viewport.panBy(fx - lastMultiFocusX, fy - lastMultiFocusY)
            applyViewportTransform()
            return
        }

        // BUG-05 FIX: When zoomed and zoomedTwoFingerScroll is enabled, 2-finger
        // vertical/horizontal swipe still scrolls the remote page (3-finger pans).
        val shouldScroll = !viewport.isZoomed || zoomedTwoFingerScroll
        if (shouldScroll) {
            val dx = fx - lastMultiFocusX
            val dy = fy - lastMultiFocusY
            val stepPx = 28f * density
            if (dx != 0f || dy != 0f) {
                // Convert pixel swipe into fractional wheel notches for high-res scrolling
                sendHighResScroll(dx / stepPx, dy / stepPx)
            }
        } else {
            viewport.panBy(fx - lastMultiFocusX, fy - lastMultiFocusY)
            applyViewportTransform()
        }
    }

    private fun computeMultiFocus(event: MotionEvent, skipIndex: Int): Triple<Float, Float, Float> {
        var sumX = 0f
        var sumY = 0f
        var active = 0
        for (i in 0 until event.pointerCount) {
            if (i == skipIndex) continue
            sumX += event.getX(i)
            sumY += event.getY(i)
            active++
        }
        if (active == 0) return Triple(0f, 0f, pinchSlop)
        val fx = sumX / active
        val fy = sumY / active
        var radiusSum = 0f
        for (i in 0 until event.pointerCount) {
            if (i == skipIndex) continue
            radiusSum += hypot(event.getX(i) - fx, event.getY(i) - fy)
        }
        val span = max(pinchSlop, 2f * radiusSum / active)
        return Triple(fx, fy, span)
    }

    // --- Surface & PixelCopy preview capture ---------------------------------

    fun capturePreviewToFile(targetFile: File, onComplete: (Boolean) -> Unit = {}) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            onComplete(false)
            return
        }
        val surf = surfaceView.holder.surface
        if (!isAttachedToWindow || !surf.isValid || videoW <= 0 || videoH <= 0) {
            onComplete(false)
            return
        }
        val outW = 480
        val outH = 270
        val bitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        try {
            PixelCopy.request(surf, bitmap, { result ->
                if (result == PixelCopy.SUCCESS) {
                    Thread({
                        var ok = false
                        try {
                            val stream = ByteArrayOutputStream()
                            bitmap.compress(Bitmap.CompressFormat.JPEG, 82, stream)
                            val bytes = stream.toByteArray()
                            if (bytes.size <= 512 * 1024) {
                                targetFile.parentFile?.mkdirs()
                                val tmp = File("${targetFile.path}.tmp")
                                tmp.writeBytes(bytes)
                                if (targetFile.exists()) targetFile.delete()
                                ok = tmp.renameTo(targetFile)
                            }
                        } catch (_: Exception) {
                            ok = false
                        } finally {
                            bitmap.recycle()
                        }
                        mainHandler.post { onComplete(ok) }
                    }, "LuluPreviewSave").start()
                } else {
                    bitmap.recycle()
                    onComplete(false)
                }
            }, mainHandler)
        } catch (_: IllegalArgumentException) {
            bitmap.recycle()
            onComplete(false)
        }
    }

    private fun fitVideo() {
        if (width <= 0 || height <= 0) return
        viewport.fit(width, height, videoW, videoH)
        updateSurfaceLayout()
    }

    private fun updateSurfaceLayout() {
        if (viewport.baseWidth <= 0 || viewport.baseHeight <= 0) return
        surfaceView.layoutParams = LayoutParams(
            viewport.baseWidth,
            viewport.baseHeight,
            Gravity.TOP or Gravity.START
        ).apply {
            leftMargin = viewport.baseLeft
            topMargin = viewport.baseTop
        }
        applyViewportTransform()
    }

    private fun applyViewportTransform() {
        surfaceView.scaleX = viewport.scale
        surfaceView.scaleY = viewport.scale
        surfaceView.translationX = viewport.offsetX
        surfaceView.translationY = viewport.offsetY
        cursorOverlay.invalidate()
    }

    private fun applyPreferredFrameRate(surface: Surface) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && surface.isValid && preferredFps > 60) {
            surface.setFrameRate(preferredFps.toFloat(), Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        post { fitVideo() }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        val surface = holder.surface
        applyPreferredFrameRate(surface)
        onSurfaceReady(surface)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        releaseAllInputs()
        onSurfaceReady(null)
    }

    override fun onDetachedFromWindow() {
        releaseAllInputs()
        super.onDetachedFromWindow()
    }

    private inner class CursorOverlay(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val arrow = Path().apply {
            val w = 13f
            val h = 16f
            moveTo(w * 0.08f, h * 0.04f)
            lineTo(w * 0.08f, h * 0.78f)
            lineTo(w * 0.34f, h * 0.60f)
            lineTo(w * 0.55f, h * 0.94f)
            lineTo(w * 0.73f, h * 0.84f)
            lineTo(w * 0.52f, h * 0.51f)
            lineTo(w * 0.88f, h * 0.49f)
            close()
        }

        override fun onDraw(canvas: Canvas) {
            if (!showLocalCursor || viewOnlyMode || pictureInPicture || viewport.width <= 0f) return
            val sx = viewport.screenX(cursorX)
            val sy = viewport.screenY(cursorY)
            canvas.save()
            canvas.translate(sx, sy)
            canvas.scale(density, density)
            canvas.translate(-13f * 0.08f, -16f * 0.04f)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.8f
            paint.color = Color.BLACK
            canvas.drawPath(arrow, paint)
            paint.style = Paint.Style.FILL
            paint.color = Color.WHITE
            canvas.drawPath(arrow, paint)
            canvas.restore()
        }
    }
}
