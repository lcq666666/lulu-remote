// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.stream

import kotlin.math.roundToInt

/**
 * Pure-Kotlin input routing & state machine layer (100% JVM unit-testable).
 *
 * Explicitly addresses the CrossDesk Android input bugs audited in v0.4 plan:
 * - BUG-01: Hardware/Bluetooth keyboards bypass the hidden EditText in default
 *   direct mode so normal letters/WASD are never swallowed or auto-corrected.
 * - BUG-02: Mouse right-click mapped to KEYCODE_BACK is intercepted instead of
 *   triggering Android Back / disconnect dialog.
 * - BUG-03: Dual-axis high-resolution wheel accumulator (`AXIS_VSCROLL` +
 *   `AXIS_HSCROLL`, 120 units/notch) with sensitivity and natural-scroll toggle;
 *   never gated behind `viewport.contains()`.
 * - BUG-04: 5-button hardware mouse state machine (Left/Right/Middle/X1/X2)
 *   with safe release on focus loss or device unplug.
 * - BUG-06: Virtual keyboard modifier latch supports single-tap sticky AND
 *   double-tap lock (enabling repeated Ctrl+Z / Alt+Tab window switching).
 */
object InputRouter {
    // Source bit constants mirroring android.view.InputDevice to stay JVM-testable.
    const val SOURCE_MOUSE = 0x00002002
    const val SOURCE_MOUSE_RELATIVE = 0x00020004
    const val SOURCE_TOUCHPAD = 0x00100008
    const val SOURCE_STYLUS = 0x00004002
    const val SOURCE_KEYBOARD = 0x00000101

    // Button bits mirroring android.view.MotionEvent
    const val BTN_PRIMARY = 1 shl 0
    const val BTN_SECONDARY = 1 shl 1
    const val BTN_TERTIARY = 1 shl 2
    const val BTN_BACK = 1 shl 3
    const val BTN_FORWARD = 1 shl 4

    // Android keycodes used in routing rules
    const val ANDROID_KEYCODE_BACK = 4
    const val ANDROID_KEYCODE_ESCAPE = 111

    enum class KeyRoute {
        /** Forward raw VK directly to Moonlight (`LiSendKeyboardEvent2`). */
        DIRECT_REMOTE,
        /** Let local Android View / IME handle (e.g., modal dialog or opted-in IME mode). */
        LOCAL_IME_OR_VIEW,
        /** Swallow silently (e.g., spurious mouse-emulated KEYCODE_BACK). */
        CONSUME_AS_MOUSE_BACK,
        /** Swallow silently while Watch-Only mode is enabled (no remote input sent). */
        CONSUME_VIEW_ONLY,
        /** Let Activity handle system navigation (e.g., soft back button). */
        SYSTEM_BACK
    }

    /**
     * Decides how a key event should be routed during an active remote session.
     *
     * Key fix for BUG-01:
     * When [isHardwareKeyboard] is true and [localModalFocused] is false and
     * [hardwareLocalImeMode] is false, ALL mappable keys — including plain
     * letters a-z, digits, symbols, space, Enter, Backspace — return
     * [KeyRoute.DIRECT_REMOTE] even if the hidden remote IME EditText holds
     * focus.
     */
    fun decideKeyRoute(
        keyCode: Int,
        source: Int,
        isHardwareKeyboard: Boolean,
        hasRemoteMapping: Boolean,
        localModalFocused: Boolean,
        remoteEditorAccepting: Boolean,
        hardwareLocalImeMode: Boolean,
        isDesktopShortcutKey: Boolean,
        viewOnlyMode: Boolean = false
    ): KeyRoute {
        val fromMouse = (source and SOURCE_MOUSE) == SOURCE_MOUSE ||
            (source and SOURCE_MOUSE_RELATIVE) == SOURCE_MOUSE_RELATIVE
        if (keyCode == ANDROID_KEYCODE_BACK) {
            // BUG-02: Many Android ROMs / BT mice emit KEYCODE_BACK for right-click
            // or mouse side-back button. Never disconnect the session for these.
            return if (fromMouse) KeyRoute.CONSUME_AS_MOUSE_BACK else KeyRoute.SYSTEM_BACK
        }
        if (localModalFocused) {
            return KeyRoute.LOCAL_IME_OR_VIEW
        }
        if (viewOnlyMode) {
            return KeyRoute.CONSUME_VIEW_ONLY
        }
        if (!hasRemoteMapping) {
            return KeyRoute.LOCAL_IME_OR_VIEW
        }
        if (isHardwareKeyboard) {
            // BUG-01 FIX: Physical / Bluetooth keyboards pass straight through
            // unless user explicitly toggled local-IME composition mode.
            if (hardwareLocalImeMode && remoteEditorAccepting && !isDesktopShortcutKey) {
                return KeyRoute.LOCAL_IME_OR_VIEW
            }
            return KeyRoute.DIRECT_REMOTE
        }
        // Soft / virtual IME key events
        if (remoteEditorAccepting && !isDesktopShortcutKey) {
            return KeyRoute.LOCAL_IME_OR_VIEW
        }
        return KeyRoute.DIRECT_REMOTE
    }

    /**
     * Identifies whether a MotionEvent source belongs to an external mouse or
     * touchpad (BUG-03 / BUG-07 fix: includes SOURCE_TOUCHPAD and
     * SOURCE_MOUSE_RELATIVE, not just SOURCE_MOUSE).
     */
    fun isPointerDeviceSource(source: Int, toolType: Int): Boolean {
        val toolMouse = toolType == 3 // MotionEvent.TOOL_TYPE_MOUSE
        return toolMouse ||
            (source and SOURCE_MOUSE) == SOURCE_MOUSE ||
            (source and SOURCE_MOUSE_RELATIVE) == SOURCE_MOUSE_RELATIVE ||
            (source and SOURCE_TOUCHPAD) == SOURCE_TOUCHPAD
    }
}

/**
 * Dual-axis high-resolution wheel accumulator emitting Moonlight scroll units
 * (120 units = 1 physical detent). Preserves fractional touchpad / smooth-wheel
 * deltas without truncating or discarding over letterbox margins (BUG-03).
 */
class HighResScrollAccumulator(
    var sensitivity: Float = 1.0f,
    var naturalScroll: Boolean = false
) {
    private var remainderX = 0f
    private var remainderY = 0f

    data class ScrollDelta(val horizontalUnits: Short, val verticalUnits: Short)

    fun accumulate(hAxis: Float, vAxis: Float): ScrollDelta {
        val dir = if (naturalScroll) -1f else 1f
        val gain = sensitivity.coerceIn(0.2f, 4.0f) * 120f * dir
        if (hAxis.isFinite() && hAxis != 0f) {
            remainderX += hAxis * gain
        }
        if (vAxis.isFinite() && vAxis != 0f) {
            remainderY += vAxis * gain
        }
        val outX = remainderX.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        val outY = remainderY.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        remainderX -= outX
        remainderY -= outY
        return ScrollDelta(outX.toShort(), outY.toShort())
    }

    fun reset() {
        remainderX = 0f
        remainderY = 0f
    }
}

/**
 * 5-button hardware/virtual mouse state machine (BUG-04).
 * Diffs bitmasks and emits only real transitions to Moonlight.
 */
class MouseButtonState(
    private val sendButton: (pressed: Boolean, moonlightButton: Int) -> Unit
) {
    private var hardwareMask = 0
    private var virtualMask = 0
    private var gestureLeft = false

    val hasVirtualButtonPressed: Boolean get() = virtualMask != 0
    val combinedMask: Int get() = hardwareMask or virtualMask or (if (gestureLeft) InputRouter.BTN_PRIMARY else 0)

    fun setHardwareButtons(mask: Int) {
        val clean = mask and (
            InputRouter.BTN_PRIMARY or
                InputRouter.BTN_SECONDARY or
                InputRouter.BTN_TERTIARY or
                InputRouter.BTN_BACK or
                InputRouter.BTN_FORWARD
            )
        update { hardwareMask = clean }
    }

    fun setVirtualButton(bit: Int, down: Boolean) {
        update {
            if (down) {
                gestureLeft = false
                virtualMask = virtualMask or bit
            } else {
                virtualMask = virtualMask and bit.inv()
            }
        }
    }

    fun setGestureLeft(down: Boolean) {
        if (down && virtualMask != 0) return
        update { gestureLeft = down }
    }

    fun releaseAll() {
        update {
            hardwareMask = 0
            virtualMask = 0
            gestureLeft = false
        }
    }

    private inline fun update(mutate: () -> Unit) {
        val before = combinedMask
        mutate()
        val after = combinedMask
        val diff = before xor after
        if (diff == 0) return
        emitIfChanged(diff, after, InputRouter.BTN_PRIMARY, MoonlightBridge.BUTTON_LEFT)
        emitIfChanged(diff, after, InputRouter.BTN_SECONDARY, MoonlightBridge.BUTTON_RIGHT)
        emitIfChanged(diff, after, InputRouter.BTN_TERTIARY, MoonlightBridge.BUTTON_MIDDLE)
        emitIfChanged(diff, after, InputRouter.BTN_BACK, MoonlightBridge.BUTTON_X1)
        emitIfChanged(diff, after, InputRouter.BTN_FORWARD, MoonlightBridge.BUTTON_X2)
    }

    private fun emitIfChanged(diff: Int, after: Int, bit: Int, moonlightButton: Int) {
        if ((diff and bit) != 0) {
            sendButton((after and bit) != 0, moonlightButton)
        }
    }
}

/**
 * Sticky + double-tap-locked modifier state machine for the virtual desktop
 * keyboard (BUG-06 fix: allows repeated Ctrl+Z or holding Alt while tapping Tab).
 */
class VirtualModifierState {
    enum class Mode { OFF, STICKY, LOCKED }

    private val states = LinkedHashMap<Short, Mode>()

    fun modeOf(vk: Short): Mode = states[vk] ?: Mode.OFF

    fun activeModifiers(): List<Short> = states.keys.toList()

    /**
     * Cycles OFF -> STICKY -> LOCKED -> OFF (or directly to LOCKED on quick
     * second tap).
     */
    fun toggle(vk: Short): Mode {
        val next = when (modeOf(vk)) {
            Mode.OFF -> Mode.STICKY
            Mode.STICKY -> Mode.LOCKED
            Mode.LOCKED -> Mode.OFF
        }
        if (next == Mode.OFF) {
            states.remove(vk)
        } else {
            states[vk] = next
        }
        return next
    }

    /** Releases only STICKY modifiers after a non-modifier key press; preserves LOCKED. */
    fun consumeStickyAfterKeyPress(): List<Short> {
        val released = mutableListOf<Short>()
        val it = states.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            if (entry.value == Mode.STICKY) {
                released.add(entry.key)
                it.remove()
            }
        }
        return released
    }

    fun clearAll(): List<Short> {
        val all = states.keys.toList()
        states.clear()
        return all
    }
}
