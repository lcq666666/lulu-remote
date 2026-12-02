// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.stream

/**
 * Encodes printable ASCII strings into US-ANSI Win32 Virtual-Key (VK) strokes
 * with explicit Shift state.
 *
 * Windows LogonUI (the lock-screen secure desktop) ignores synthetic Unicode
 * text events (`KEYEVENTF_UNICODE` / `LiSendUtf8TextEvent`) for security
 * reasons, but accepts real hardware VK scancode sequences for both Windows
 * account passwords and Windows Hello PINs.
 */
object AsciiVkTypingEncoder {

    data class Stroke(
        val vk: Short,
        val shift: Boolean = false,
        val fallbackUtf8: String? = null
    )

    fun encode(text: String): List<Stroke> {
        if (text.isEmpty()) return emptyList()
        val out = ArrayList<Stroke>(text.length)
        for (ch in text) {
            out.add(encodeChar(ch))
        }
        return out
    }

    fun encodeChar(ch: Char): Stroke {
        if (ch in 'a'..'z') {
            return Stroke((0x41 + (ch - 'a')).toShort(), shift = false)
        }
        if (ch in 'A'..'Z') {
            return Stroke((0x41 + (ch - 'A')).toShort(), shift = true)
        }
        if (ch in '0'..'9') {
            return Stroke((0x30 + (ch - '0')).toShort(), shift = false)
        }
        return when (ch) {
            ' ' -> Stroke(0x20)
            // Shifted digit row
            '!' -> Stroke(0x31, shift = true)
            '@' -> Stroke(0x32, shift = true)
            '#' -> Stroke(0x33, shift = true)
            '$' -> Stroke(0x34, shift = true)
            '%' -> Stroke(0x35, shift = true)
            '^' -> Stroke(0x36, shift = true)
            '&' -> Stroke(0x37, shift = true)
            '*' -> Stroke(0x38, shift = true)
            '(' -> Stroke(0x39, shift = true)
            ')' -> Stroke(0x30, shift = true)
            // Unshifted OEM punctuation
            '-' -> Stroke(0xBD)
            '=' -> Stroke(0xBB)
            '[' -> Stroke(0xDB)
            ']' -> Stroke(0xDD)
            '\\' -> Stroke(0xDC)
            ';' -> Stroke(0xBA)
            '\'' -> Stroke(0xDE)
            ',' -> Stroke(0xBC)
            '.' -> Stroke(0xBE)
            '/' -> Stroke(0xBF)
            '`' -> Stroke(0xC0)
            // Shifted OEM punctuation
            '_' -> Stroke(0xBD, shift = true)
            '+' -> Stroke(0xBB, shift = true)
            '{' -> Stroke(0xDB, shift = true)
            '}' -> Stroke(0xDD, shift = true)
            '|' -> Stroke(0xDC, shift = true)
            ':' -> Stroke(0xBA, shift = true)
            '"' -> Stroke(0xDE, shift = true)
            '<' -> Stroke(0xBC, shift = true)
            '>' -> Stroke(0xBE, shift = true)
            '?' -> Stroke(0xBF, shift = true)
            '~' -> Stroke(0xC0, shift = true)
            // Non-ASCII fallback
            else -> Stroke(0, shift = false, fallbackUtf8 = ch.toString())
        }
    }
}
