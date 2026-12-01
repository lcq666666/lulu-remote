// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.stream

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM unit tests for physical Bluetooth / USB gamepad mapping (M3.2).
 */
class GamepadMapperTest {

    @Test
    fun mapsButtonsTriggersAndSticksWithDeadzoneAndInvertedY() {
        val packets = mutableListOf<GamepadMapper.Packet>()
        val mapper = GamepadMapper(deadzone = 0.15f) { packets.add(it) }

        assertTrue(mapper.handleKeyEvent(deviceId = 10, KeyEvent.KEYCODE_BUTTON_A, pressed = true))
        assertEquals(1, packets.size)
        assertEquals(0, packets.last().controllerNumber)
        assertEquals(1, packets.last().activeMask)
        assertEquals(MoonlightBridge.GP_A, packets.last().buttonFlags)

        // Small stick drift inside deadzone -> 0
        mapper.handleMotion(
            deviceId = 10,
            leftX = 0.08f, leftY = -0.05f,
            rightX = 0f, rightY = 0f,
            leftTrigger = 0.01f, rightTrigger = 1.0f,
            hatX = -1f, hatY = 0f
        )
        assertEquals(0.toShort(), packets.last().leftStickX)
        assertEquals(0.toShort(), packets.last().leftStickY)
        assertEquals(0, packets.last().leftTrigger)
        assertEquals(255, packets.last().rightTrigger)
        assertEquals(MoonlightBridge.GP_A or MoonlightBridge.GP_LEFT, packets.last().buttonFlags)

        // Full up on Android Y (-1f) -> +32767 in Moonlight XInput
        mapper.handleMotion(
            deviceId = 10,
            leftX = 1.0f, leftY = -1.0f,
            rightX = -1.0f, rightY = 1.0f,
            leftTrigger = 0.5f, rightTrigger = 0f,
            hatX = 0f, hatY = 0f
        )
        assertTrue(packets.last().leftStickY > 20000)
        assertTrue(packets.last().rightStickY < -20000)
        assertEquals(128, packets.last().leftTrigger)
    }

    @Test
    fun removeDeviceClearsSlotAndWatchOnlySuppressesInput() {
        val packets = mutableListOf<GamepadMapper.Packet>()
        val mapper = GamepadMapper { packets.add(it) }

        mapper.handleKeyEvent(deviceId = 7, KeyEvent.KEYCODE_BUTTON_X, pressed = true)
        assertEquals(1, mapper.connectedCount)
        assertEquals(1, packets.last().activeMask)

        // Switching to Watch-Only immediately releases held buttons and ignores new events
        packets.clear()
        mapper.viewOnlyMode = true
        assertEquals(1, packets.size)
        assertEquals(0, packets.last().buttonFlags)

        packets.clear()
        assertTrue(mapper.handleKeyEvent(deviceId = 7, KeyEvent.KEYCODE_BUTTON_B, pressed = true))
        assertTrue(packets.isEmpty())

        mapper.viewOnlyMode = false
        mapper.removeDevice(7)
        assertEquals(0, mapper.connectedCount)
        assertEquals(0, packets.last().activeMask)
        assertEquals(0, packets.last().buttonFlags)
        assertFalse(GamepadMapper.isGamepadSource(InputRouter.SOURCE_KEYBOARD))
        assertTrue(GamepadMapper.isGamepadSource(GamepadMapper.SOURCE_GAMEPAD))
    }
}
