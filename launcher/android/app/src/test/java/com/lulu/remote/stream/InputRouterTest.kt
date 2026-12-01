// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.stream

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM unit tests verifying fixes for audited CrossDesk Android input bugs
 * (BUG-01, BUG-02, BUG-03, BUG-04, BUG-06, BUG-07).
 */
class InputRouterTest {

    @Test
    fun bug01_bluetoothHardwareKeyboardPlainLettersRouteDirectEvenWhenImeAccepting() {
        val route = InputRouter.decideKeyRoute(
            keyCode = KeyEvent.KEYCODE_A,
            source = InputRouter.SOURCE_KEYBOARD,
            isHardwareKeyboard = true,
            hasRemoteMapping = true,
            localModalFocused = false,
            remoteEditorAccepting = true,
            hardwareLocalImeMode = false,
            isDesktopShortcutKey = false
        )
        assertEquals(InputRouter.KeyRoute.DIRECT_REMOTE, route)
    }

    @Test
    fun bug01_hardwareKeyboardRespectsExplicitLocalImeModeAndModalDialogs() {
        val localImeRoute = InputRouter.decideKeyRoute(
            keyCode = KeyEvent.KEYCODE_A,
            source = InputRouter.SOURCE_KEYBOARD,
            isHardwareKeyboard = true,
            hasRemoteMapping = true,
            localModalFocused = false,
            remoteEditorAccepting = true,
            hardwareLocalImeMode = true,
            isDesktopShortcutKey = false
        )
        assertEquals(InputRouter.KeyRoute.LOCAL_IME_OR_VIEW, localImeRoute)

        val modalRoute = InputRouter.decideKeyRoute(
            keyCode = KeyEvent.KEYCODE_A,
            source = InputRouter.SOURCE_KEYBOARD,
            isHardwareKeyboard = true,
            hasRemoteMapping = true,
            localModalFocused = true,
            remoteEditorAccepting = false,
            hardwareLocalImeMode = false,
            isDesktopShortcutKey = false
        )
        assertEquals(InputRouter.KeyRoute.LOCAL_IME_OR_VIEW, modalRoute)
    }

    @Test
    fun bug02_mouseEmulatedBackKeyIsSwallowedInsteadOfDisconnectingSession() {
        val mouseBack = InputRouter.decideKeyRoute(
            keyCode = InputRouter.ANDROID_KEYCODE_BACK,
            source = InputRouter.SOURCE_MOUSE,
            isHardwareKeyboard = false,
            hasRemoteMapping = false,
            localModalFocused = false,
            remoteEditorAccepting = false,
            hardwareLocalImeMode = false,
            isDesktopShortcutKey = false
        )
        assertEquals(InputRouter.KeyRoute.CONSUME_AS_MOUSE_BACK, mouseBack)

        val systemBack = InputRouter.decideKeyRoute(
            keyCode = InputRouter.ANDROID_KEYCODE_BACK,
            source = InputRouter.SOURCE_KEYBOARD,
            isHardwareKeyboard = false,
            hasRemoteMapping = false,
            localModalFocused = false,
            remoteEditorAccepting = false,
            hardwareLocalImeMode = false,
            isDesktopShortcutKey = false
        )
        assertEquals(InputRouter.KeyRoute.SYSTEM_BACK, systemBack)
    }

    @Test
    fun bug03_highResScrollPreservesBothAxesFractionalDeltasAndNaturalDirection() {
        val acc = HighResScrollAccumulator(sensitivity = 1.0f, naturalScroll = false)
        val first = acc.accumulate(hAxis = 0.5f, vAxis = 1.0f)
        assertEquals(60.toShort(), first.horizontalUnits)
        assertEquals(120.toShort(), first.verticalUnits)

        acc.naturalScroll = true
        val reversed = acc.accumulate(hAxis = -1.0f, vAxis = 0.25f)
        assertEquals(120.toShort(), reversed.horizontalUnits)
        assertEquals((-30).toShort(), reversed.verticalUnits)
    }

    @Test
    fun bug04_fiveButtonMouseStateTracksSideButtonsAndReleasesCleanly() {
        val events = mutableListOf<Pair<Boolean, Int>>()
        val state = MouseButtonState { pressed, button -> events.add(pressed to button) }

        state.setHardwareButtons(InputRouter.BTN_PRIMARY or InputRouter.BTN_BACK)
        assertEquals(
            listOf(true to MoonlightBridge.BUTTON_LEFT, true to MoonlightBridge.BUTTON_X1),
            events
        )

        events.clear()
        state.setHardwareButtons(InputRouter.BTN_BACK or InputRouter.BTN_FORWARD)
        assertEquals(
            listOf(false to MoonlightBridge.BUTTON_LEFT, true to MoonlightBridge.BUTTON_X2),
            events
        )

        events.clear()
        state.releaseAll()
        assertEquals(
            listOf(false to MoonlightBridge.BUTTON_X1, false to MoonlightBridge.BUTTON_X2),
            events
        )
        assertEquals(0, state.combinedMask)
    }

    @Test
    fun bug06_keyMapDistinguishesLeftAndRightModifiersAndVirtualLockPersists() {
        val lShift = KeyCodeMap.fromAndroidKeyCode(KeyEvent.KEYCODE_SHIFT_LEFT)
        val rShift = KeyCodeMap.fromAndroidKeyCode(KeyEvent.KEYCODE_SHIFT_RIGHT)
        val lCtrl = KeyCodeMap.fromAndroidKeyCode(KeyEvent.KEYCODE_CTRL_LEFT)
        val rCtrl = KeyCodeMap.fromAndroidKeyCode(KeyEvent.KEYCODE_CTRL_RIGHT)
        assertNotNull(lShift)
        assertNotNull(rShift)
        assertNotNull(lCtrl)
        assertNotNull(rCtrl)
        assertEquals(KeyCodeMap.VK_LSHIFT, lShift!!.vkCode)
        assertEquals(KeyCodeMap.VK_RSHIFT, rShift!!.vkCode)
        assertEquals(KeyCodeMap.VK_LCONTROL, lCtrl!!.vkCode)
        assertEquals(KeyCodeMap.VK_RCONTROL, rCtrl!!.vkCode)
        assertTrue(rCtrl.extended)

        val modState = VirtualModifierState()
        assertEquals(VirtualModifierState.Mode.STICKY, modState.toggle(KeyCodeMap.VK_LCONTROL))
        assertEquals(listOf(KeyCodeMap.VK_LCONTROL), modState.consumeStickyAfterKeyPress())
        assertTrue(modState.activeModifiers().isEmpty())

        // Double tap locks Ctrl for repeated Ctrl+Z
        assertEquals(VirtualModifierState.Mode.STICKY, modState.toggle(KeyCodeMap.VK_LCONTROL))
        assertEquals(VirtualModifierState.Mode.LOCKED, modState.toggle(KeyCodeMap.VK_LCONTROL))
        assertTrue(modState.consumeStickyAfterKeyPress().isEmpty())
        assertEquals(listOf(KeyCodeMap.VK_LCONTROL), modState.activeModifiers())
        assertEquals(VirtualModifierState.Mode.OFF, modState.toggle(KeyCodeMap.VK_LCONTROL))
    }

    @Test
    fun bug07_externalTouchpadAndRelativeMouseAreRecognizedAsPointerDevices() {
        assertTrue(InputRouter.isPointerDeviceSource(InputRouter.SOURCE_MOUSE, 0))
        assertTrue(InputRouter.isPointerDeviceSource(InputRouter.SOURCE_MOUSE_RELATIVE, 0))
        assertTrue(InputRouter.isPointerDeviceSource(InputRouter.SOURCE_TOUCHPAD, 0))
        assertFalse(InputRouter.isPointerDeviceSource(InputRouter.SOURCE_KEYBOARD, 1))
    }

    @Test
    fun watchOnlyModeBlocksRemoteKeysWhileAllowingSystemBackAndLocalModals() {
        val blockedKey = InputRouter.decideKeyRoute(
            keyCode = KeyEvent.KEYCODE_A,
            source = InputRouter.SOURCE_KEYBOARD,
            isHardwareKeyboard = true,
            hasRemoteMapping = true,
            localModalFocused = false,
            remoteEditorAccepting = false,
            hardwareLocalImeMode = false,
            isDesktopShortcutKey = false,
            viewOnlyMode = true
        )
        assertEquals(InputRouter.KeyRoute.CONSUME_VIEW_ONLY, blockedKey)

        val systemBack = InputRouter.decideKeyRoute(
            keyCode = InputRouter.ANDROID_KEYCODE_BACK,
            source = InputRouter.SOURCE_KEYBOARD,
            isHardwareKeyboard = false,
            hasRemoteMapping = false,
            localModalFocused = false,
            remoteEditorAccepting = false,
            hardwareLocalImeMode = false,
            isDesktopShortcutKey = false,
            viewOnlyMode = true
        )
        assertEquals(InputRouter.KeyRoute.SYSTEM_BACK, systemBack)

        val modalInput = InputRouter.decideKeyRoute(
            keyCode = KeyEvent.KEYCODE_A,
            source = InputRouter.SOURCE_KEYBOARD,
            isHardwareKeyboard = true,
            hasRemoteMapping = true,
            localModalFocused = true,
            remoteEditorAccepting = false,
            hardwareLocalImeMode = false,
            isDesktopShortcutKey = false,
            viewOnlyMode = true
        )
        assertEquals(InputRouter.KeyRoute.LOCAL_IME_OR_VIEW, modalInput)
    }

    @Test
    fun codecPreferenceMaskResolvesExplicitAndAutoPreferences() {
        assertEquals(
            MoonlightBridge.VIDEO_FORMAT_H264,
            HardwareVideoDecoder.resolveVideoFormatMask("h264", hasHevc = true, hasAv1 = true)
        )
        assertEquals(
            MoonlightBridge.VIDEO_FORMAT_H265 or MoonlightBridge.VIDEO_FORMAT_H264,
            HardwareVideoDecoder.resolveVideoFormatMask("hevc", hasHevc = true, hasAv1 = true)
        )
        assertEquals(
            MoonlightBridge.VIDEO_FORMAT_AV1_MAIN8 or MoonlightBridge.VIDEO_FORMAT_H264,
            HardwareVideoDecoder.resolveVideoFormatMask("av1", hasHevc = true, hasAv1 = true)
        )
        assertEquals(
            MoonlightBridge.VIDEO_FORMAT_H264 or
                MoonlightBridge.VIDEO_FORMAT_H265 or
                MoonlightBridge.VIDEO_FORMAT_AV1_MAIN8,
            HardwareVideoDecoder.resolveVideoFormatMask("auto", hasHevc = true, hasAv1 = true)
        )
    }
}
