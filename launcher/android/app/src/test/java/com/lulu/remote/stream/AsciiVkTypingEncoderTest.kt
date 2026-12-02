// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AsciiVkTypingEncoderTest {

    @Test
    fun encodesDigitsLowercaseUppercaseAndPunctuationForWindowsLogonUI() {
        val strokes = AsciiVkTypingEncoder.encode("Ab12!@_-")
        assertEquals(8, strokes.size)

        // 'A' -> VK_A (0x41) + Shift
        assertEquals(0x41.toShort(), strokes[0].vk)
        assertTrue(strokes[0].shift)
        // 'b' -> VK_B (0x42), no Shift
        assertEquals(0x42.toShort(), strokes[1].vk)
        assertFalse(strokes[1].shift)
        // '1' -> VK_1 (0x31), no Shift
        assertEquals(0x31.toShort(), strokes[2].vk)
        assertFalse(strokes[2].shift)
        // '2' -> VK_2 (0x32), no Shift
        assertEquals(0x32.toShort(), strokes[3].vk)
        assertFalse(strokes[3].shift)
        // '!' -> Shift + VK_1 (0x31)
        assertEquals(0x31.toShort(), strokes[4].vk)
        assertTrue(strokes[4].shift)
        // '@' -> Shift + VK_2 (0x32)
        assertEquals(0x32.toShort(), strokes[5].vk)
        assertTrue(strokes[5].shift)
        // '_' -> Shift + VK_OEM_MINUS (0xBD)
        assertEquals(0xBD.toShort(), strokes[6].vk)
        assertTrue(strokes[6].shift)
        // '-' -> VK_OEM_MINUS (0xBD), no Shift
        assertEquals(0xBD.toShort(), strokes[7].vk)
        assertFalse(strokes[7].shift)
        assertNull(strokes[7].fallbackUtf8)
    }

    @Test
    fun fallsBackToUtf8ForNonAsciiCharacters() {
        val strokes = AsciiVkTypingEncoder.encode("强")
        assertEquals(1, strokes.size)
        assertEquals(0.toShort(), strokes[0].vk)
        assertEquals("强", strokes[0].fallbackUtf8)
    }
}
