// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.stream

import android.view.KeyEvent
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Pure-Kotlin physical Bluetooth / USB gamepad mapper (100% JVM unit-testable).
 *
 * Maps Android Xbox / PlayStation / Switch / generic HID controller buttons,
 * triggers, analog sticks, and hat switches into Moonlight multi-controller
 * packets (`LiSendMultiControllerEvent`).
 */
class GamepadMapper(
    private val deadzone: Float = 0.12f,
    private val onEmit: (Packet) -> Unit
) {
    companion object {
        const val MAX_CONTROLLERS = 4
        const val SOURCE_GAMEPAD = 0x00000401
        const val SOURCE_JOYSTICK = 0x01000010

        fun isGamepadSource(source: Int): Boolean =
            (source and SOURCE_GAMEPAD) == SOURCE_GAMEPAD ||
                (source and SOURCE_JOYSTICK) == SOURCE_JOYSTICK

        fun buttonFlagForKeyCode(keyCode: Int): Int = when (keyCode) {
            KeyEvent.KEYCODE_BUTTON_A -> MoonlightBridge.GP_A
            KeyEvent.KEYCODE_BUTTON_B -> MoonlightBridge.GP_B
            KeyEvent.KEYCODE_BUTTON_X -> MoonlightBridge.GP_X
            KeyEvent.KEYCODE_BUTTON_Y -> MoonlightBridge.GP_Y
            KeyEvent.KEYCODE_BUTTON_L1 -> MoonlightBridge.GP_LB
            KeyEvent.KEYCODE_BUTTON_R1 -> MoonlightBridge.GP_RB
            KeyEvent.KEYCODE_BUTTON_THUMBL -> MoonlightBridge.GP_LS_CLK
            KeyEvent.KEYCODE_BUTTON_THUMBR -> MoonlightBridge.GP_RS_CLK
            KeyEvent.KEYCODE_BUTTON_START -> MoonlightBridge.GP_PLAY
            KeyEvent.KEYCODE_BUTTON_SELECT -> MoonlightBridge.GP_BACK
            KeyEvent.KEYCODE_DPAD_UP -> MoonlightBridge.GP_UP
            KeyEvent.KEYCODE_DPAD_DOWN -> MoonlightBridge.GP_DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> MoonlightBridge.GP_LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> MoonlightBridge.GP_RIGHT
            else -> 0
        }
    }

    data class Packet(
        val controllerNumber: Int,
        val activeMask: Int,
        val buttonFlags: Int,
        val leftTrigger: Int,
        val rightTrigger: Int,
        val leftStickX: Short,
        val leftStickY: Short,
        val rightStickX: Short,
        val rightStickY: Short
    )

    private class SlotState(val slot: Int) {
        var digitalButtons: Int = 0
        var hatButtons: Int = 0
        var digitalLeftTrigger: Boolean = false
        var digitalRightTrigger: Boolean = false
        var analogLeftTrigger: Int = 0
        var analogRightTrigger: Int = 0
        var leftStickX: Short = 0
        var leftStickY: Short = 0
        var rightStickX: Short = 0
        var rightStickY: Short = 0

        fun toPacket(activeMask: Int): Packet = Packet(
            controllerNumber = slot,
            activeMask = activeMask,
            buttonFlags = digitalButtons or hatButtons,
            leftTrigger = if (digitalLeftTrigger) 255 else analogLeftTrigger,
            rightTrigger = if (digitalRightTrigger) 255 else analogRightTrigger,
            leftStickX = leftStickX,
            leftStickY = leftStickY,
            rightStickX = rightStickX,
            rightStickY = rightStickY
        )

        fun clear() {
            digitalButtons = 0
            hatButtons = 0
            digitalLeftTrigger = false
            digitalRightTrigger = false
            analogLeftTrigger = 0
            analogRightTrigger = 0
            leftStickX = 0
            leftStickY = 0
            rightStickX = 0
            rightStickY = 0
        }
    }

    private val deviceSlots = LinkedHashMap<Int, SlotState>()

    var viewOnlyMode: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                if (value) releaseAll()
            }
        }

    val connectedCount: Int get() = deviceSlots.size

    private fun activeMask(): Int {
        var mask = 0
        for (state in deviceSlots.values) {
            mask = mask or (1 shl state.slot)
        }
        return mask
    }

    private fun ensureSlot(deviceId: Int): SlotState? {
        deviceSlots[deviceId]?.let { return it }
        val used = deviceSlots.values.map { it.slot }.toSet()
        val freeSlot = (0 until MAX_CONTROLLERS).firstOrNull { it !in used } ?: return null
        val created = SlotState(freeSlot)
        deviceSlots[deviceId] = created
        return created
    }

    fun handleKeyEvent(deviceId: Int, keyCode: Int, pressed: Boolean): Boolean {
        if (viewOnlyMode) return true
        val state = ensureSlot(deviceId) ?: return false
        if (keyCode == KeyEvent.KEYCODE_BUTTON_L2) {
            state.digitalLeftTrigger = pressed
            onEmit(state.toPacket(activeMask()))
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_BUTTON_R2) {
            state.digitalRightTrigger = pressed
            onEmit(state.toPacket(activeMask()))
            return true
        }
        val flag = buttonFlagForKeyCode(keyCode)
        if (flag == 0) return false
        state.digitalButtons = if (pressed) {
            state.digitalButtons or flag
        } else {
            state.digitalButtons and flag.inv()
        }
        onEmit(state.toPacket(activeMask()))
        return true
    }

    fun handleMotion(
        deviceId: Int,
        leftX: Float,
        leftY: Float,
        rightX: Float,
        rightY: Float,
        leftTrigger: Float,
        rightTrigger: Float,
        hatX: Float,
        hatY: Float
    ): Boolean {
        if (viewOnlyMode) return true
        val state = ensureSlot(deviceId) ?: return false
        val (lsX, lsY) = applyRadialDeadzone(leftX, leftY)
        val (rsX, rsY) = applyRadialDeadzone(rightX, rightY)

        state.leftStickX = toShortAxis(lsX)
        // Moonlight / XInput uses +32767 for UP whereas Android AXIS_Y is negative UP.
        state.leftStickY = toShortAxis(-lsY)
        state.rightStickX = toShortAxis(rsX)
        state.rightStickY = toShortAxis(-rsY)
        state.analogLeftTrigger = toTriggerByte(leftTrigger)
        state.analogRightTrigger = toTriggerByte(rightTrigger)

        var hat = 0
        if (hatX <= -0.5f) hat = hat or MoonlightBridge.GP_LEFT
        if (hatX >= 0.5f) hat = hat or MoonlightBridge.GP_RIGHT
        if (hatY <= -0.5f) hat = hat or MoonlightBridge.GP_UP
        if (hatY >= 0.5f) hat = hat or MoonlightBridge.GP_DOWN
        state.hatButtons = hat

        onEmit(state.toPacket(activeMask()))
        return true
    }

    fun removeDevice(deviceId: Int) {
        val removed = deviceSlots.remove(deviceId) ?: return
        removed.clear()
        // Send zeroed packet with slot bit cleared in activeMask to signal removal.
        onEmit(removed.toPacket(activeMask()))
    }

    fun releaseAll() {
        val mask = activeMask()
        for (state in deviceSlots.values) {
            state.clear()
            onEmit(state.toPacket(mask))
        }
    }

    private fun applyRadialDeadzone(x: Float, y: Float): Pair<Float, Float> {
        val sx = if (x.isFinite()) x.coerceIn(-1f, 1f) else 0f
        val sy = if (y.isFinite()) y.coerceIn(-1f, 1f) else 0f
        val mag = hypot(sx, sy)
        if (mag <= deadzone) return 0f to 0f
        val scaled = ((mag - deadzone) / (1f - deadzone)).coerceIn(0f, 1f)
        return (sx / mag * scaled) to (sy / mag * scaled)
    }

    private fun toShortAxis(value: Float): Short {
        val clamped = value.coerceIn(-1f, 1f)
        val raw = if (clamped >= 0f) {
            (clamped * Short.MAX_VALUE).roundToInt()
        } else {
            (clamped * 32768f).roundToInt()
        }
        return raw.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
    }

    private fun toTriggerByte(value: Float): Int {
        if (!value.isFinite()) return 0
        val clean = if (abs(value) < 0.02f) 0f else value.coerceIn(0f, 1f)
        return (clean * 255f).roundToInt().coerceIn(0, 255)
    }
}
