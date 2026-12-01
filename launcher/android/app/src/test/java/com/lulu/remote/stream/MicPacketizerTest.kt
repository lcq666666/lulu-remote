// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM unit tests for M5.2 Opus microphone framing, RMS meter, and PTT gate.
 */
class MicPacketizerTest {

    @Test
    fun packsAndUnpacksLmicHeaderCleanly() {
        val payload = byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55)
        val frame = MicPacketizer.packFrame(sequence = 42, timestampMs = 123456, payload = payload)
        assertEquals(MicPacketizer.HEADER_BYTES + payload.size, frame.size)

        val header = MicPacketizer.unpackHeader(frame)
        assertNotNull(header)
        assertEquals(42, header!!.sequence)
        assertEquals(123456, header.timestampMs)
        assertEquals(5, header.payloadLength)

        // Corrupted magic rejected
        frame[0] = 0x00
        assertNull(MicPacketizer.unpackHeader(frame))
    }

    @Test
    fun computesNormalizedRmsAndEnforcesMuteAndPttGates() {
        val silence = ShortArray(960) { 0 }
        assertEquals(0f, MicPacketizer.computeNormalizedRms(silence, silence.size), 0.0001f)

        val loud = ShortArray(960) { 16384 }
        assertEquals(0.5f, MicPacketizer.computeNormalizedRms(loud, loud.size), 0.01f)

        assertTrue(MicPacketizer.shouldTransmit(muted = false, pttMode = false, pttPressed = false))
        assertFalse(MicPacketizer.shouldTransmit(muted = true, pttMode = false, pttPressed = true))
        assertFalse(MicPacketizer.shouldTransmit(muted = false, pttMode = true, pttPressed = false))
        assertTrue(MicPacketizer.shouldTransmit(muted = false, pttMode = true, pttPressed = true))
    }
}
