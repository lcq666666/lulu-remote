// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.stream

import android.view.KeyEvent

/**
 * Android KeyEvent -> Win32 Virtual Key (VK) mapping for Moonlight/Sunshine.
 *
 * Fixes over CrossDesk's KeyMap (BUG-06):
 * - Preserves left vs right Shift, Ctrl, Alt, and Meta/Win VK codes.
 * - Flags extended scancode keys (`MODIFIER_EXTENDED`) so Numpad Enter,
 *   navigation keys, right Ctrl/Alt, and Win keys behave accurately.
 * - Adds Menu/Apps, media keys, and F13-F24.
 */
object KeyCodeMap {
    data class MappedKey(
        val vkCode: Short,
        val extended: Boolean = false,
        val modifierBit: Byte = 0
    )

    // Left/Right modifier VKs
    const val VK_LSHIFT: Short = 0xA0
    const val VK_RSHIFT: Short = 0xA1
    const val VK_LCONTROL: Short = 0xA2
    const val VK_RCONTROL: Short = 0xA3
    const val VK_LMENU: Short = 0xA4
    const val VK_RMENU: Short = 0xA5
    const val VK_LWIN: Short = 0x5B
    const val VK_RWIN: Short = 0x5C
    const val VK_APPS: Short = 0x5D

    fun fromAndroidKeyCode(keyCode: Int): MappedKey? {
        if (keyCode in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z) {
            return MappedKey((0x41 + (keyCode - KeyEvent.KEYCODE_A)).toShort())
        }
        if (keyCode in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9) {
            return MappedKey((0x30 + (keyCode - KeyEvent.KEYCODE_0)).toShort())
        }
        if (keyCode in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12) {
            return MappedKey((0x70 + (keyCode - KeyEvent.KEYCODE_F1)).toShort())
        }
        if (keyCode in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9) {
            return MappedKey((0x60 + (keyCode - KeyEvent.KEYCODE_NUMPAD_0)).toShort())
        }
        return when (keyCode) {
            KeyEvent.KEYCODE_ENTER -> MappedKey(0x0D)
            KeyEvent.KEYCODE_NUMPAD_ENTER -> MappedKey(0x0D, extended = true)
            KeyEvent.KEYCODE_DEL -> MappedKey(0x08)
            KeyEvent.KEYCODE_FORWARD_DEL -> MappedKey(0x2E, extended = true)
            KeyEvent.KEYCODE_TAB -> MappedKey(0x09)
            KeyEvent.KEYCODE_ESCAPE -> MappedKey(0x1B)
            KeyEvent.KEYCODE_SPACE -> MappedKey(0x20)

            // Distinct left/right modifiers (BUG-06 fix)
            KeyEvent.KEYCODE_SHIFT_LEFT ->
                MappedKey(VK_LSHIFT, modifierBit = MoonlightBridge.MODIFIER_SHIFT)
            KeyEvent.KEYCODE_SHIFT_RIGHT ->
                MappedKey(VK_RSHIFT, modifierBit = MoonlightBridge.MODIFIER_SHIFT)
            KeyEvent.KEYCODE_CTRL_LEFT ->
                MappedKey(VK_LCONTROL, modifierBit = MoonlightBridge.MODIFIER_CTRL)
            KeyEvent.KEYCODE_CTRL_RIGHT ->
                MappedKey(VK_RCONTROL, extended = true, modifierBit = MoonlightBridge.MODIFIER_CTRL)
            KeyEvent.KEYCODE_ALT_LEFT ->
                MappedKey(VK_LMENU, modifierBit = MoonlightBridge.MODIFIER_ALT)
            KeyEvent.KEYCODE_ALT_RIGHT ->
                MappedKey(VK_RMENU, extended = true, modifierBit = MoonlightBridge.MODIFIER_ALT)
            KeyEvent.KEYCODE_META_LEFT ->
                MappedKey(VK_LWIN, extended = true, modifierBit = MoonlightBridge.MODIFIER_META)
            KeyEvent.KEYCODE_META_RIGHT ->
                MappedKey(VK_RWIN, extended = true, modifierBit = MoonlightBridge.MODIFIER_META)

            // Navigation cluster (extended)
            KeyEvent.KEYCODE_DPAD_LEFT -> MappedKey(0x25, extended = true)
            KeyEvent.KEYCODE_DPAD_UP -> MappedKey(0x26, extended = true)
            KeyEvent.KEYCODE_DPAD_RIGHT -> MappedKey(0x27, extended = true)
            KeyEvent.KEYCODE_DPAD_DOWN -> MappedKey(0x28, extended = true)
            KeyEvent.KEYCODE_MOVE_HOME -> MappedKey(0x24, extended = true)
            KeyEvent.KEYCODE_MOVE_END -> MappedKey(0x23, extended = true)
            KeyEvent.KEYCODE_PAGE_UP -> MappedKey(0x21, extended = true)
            KeyEvent.KEYCODE_PAGE_DOWN -> MappedKey(0x22, extended = true)
            KeyEvent.KEYCODE_INSERT -> MappedKey(0x2D, extended = true)

            // Locks & system keys
            KeyEvent.KEYCODE_CAPS_LOCK -> MappedKey(0x14)
            KeyEvent.KEYCODE_NUM_LOCK -> MappedKey(0x90, extended = true)
            KeyEvent.KEYCODE_SCROLL_LOCK -> MappedKey(0x91)
            KeyEvent.KEYCODE_SYSRQ -> MappedKey(0x2C, extended = true)
            KeyEvent.KEYCODE_BREAK -> MappedKey(0x13)
            KeyEvent.KEYCODE_MENU -> MappedKey(VK_APPS, extended = true)

            // Numpad operators
            KeyEvent.KEYCODE_NUMPAD_DIVIDE -> MappedKey(0x6F, extended = true)
            KeyEvent.KEYCODE_NUMPAD_MULTIPLY -> MappedKey(0x6A)
            KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> MappedKey(0x6D)
            KeyEvent.KEYCODE_NUMPAD_ADD -> MappedKey(0x6B)
            KeyEvent.KEYCODE_NUMPAD_DOT -> MappedKey(0x6E)
            KeyEvent.KEYCODE_NUMPAD_COMMA -> MappedKey(0x6C)
            KeyEvent.KEYCODE_NUMPAD_EQUALS -> MappedKey(0xBB)

            // Punctuation
            KeyEvent.KEYCODE_MINUS -> MappedKey(0xBD)
            KeyEvent.KEYCODE_EQUALS -> MappedKey(0xBB)
            KeyEvent.KEYCODE_LEFT_BRACKET -> MappedKey(0xDB)
            KeyEvent.KEYCODE_RIGHT_BRACKET -> MappedKey(0xDD)
            KeyEvent.KEYCODE_BACKSLASH -> MappedKey(0xDC)
            KeyEvent.KEYCODE_SEMICOLON -> MappedKey(0xBA)
            KeyEvent.KEYCODE_APOSTROPHE -> MappedKey(0xDE)
            KeyEvent.KEYCODE_COMMA -> MappedKey(0xBC)
            KeyEvent.KEYCODE_PERIOD -> MappedKey(0xBE)
            KeyEvent.KEYCODE_SLASH -> MappedKey(0xBF)
            KeyEvent.KEYCODE_GRAVE -> MappedKey(0xC0)

            // Media keys
            KeyEvent.KEYCODE_VOLUME_MUTE -> MappedKey(0xAD, extended = true)
            KeyEvent.KEYCODE_VOLUME_DOWN -> MappedKey(0xAE, extended = true)
            KeyEvent.KEYCODE_VOLUME_UP -> MappedKey(0xAF, extended = true)
            KeyEvent.KEYCODE_MEDIA_NEXT -> MappedKey(0xB0, extended = true)
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> MappedKey(0xB1, extended = true)
            KeyEvent.KEYCODE_MEDIA_STOP -> MappedKey(0xB2, extended = true)
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> MappedKey(0xB3, extended = true)

            else -> null
        }
    }

    /**
     * Converts Moonlight's generic modifier bitmask from Android KeyEvent metaState.
     */
    fun modifiersFromMetaState(metaState: Int, extended: Boolean = false): Byte {
        var mask = 0
        if ((metaState and KeyEvent.META_SHIFT_ON) != 0) mask = mask or MoonlightBridge.MODIFIER_SHIFT.toInt()
        if ((metaState and KeyEvent.META_CTRL_ON) != 0) mask = mask or MoonlightBridge.MODIFIER_CTRL.toInt()
        if ((metaState and KeyEvent.META_ALT_ON) != 0) mask = mask or MoonlightBridge.MODIFIER_ALT.toInt()
        if ((metaState and KeyEvent.META_META_ON) != 0) mask = mask or MoonlightBridge.MODIFIER_META.toInt()
        if (extended) mask = mask or MoonlightBridge.MODIFIER_EXTENDED.toInt()
        return mask.toByte()
    }
}
