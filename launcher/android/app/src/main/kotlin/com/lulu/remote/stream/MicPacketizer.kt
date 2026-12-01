// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.stream

import kotlin.math.sqrt

/**
 * Pure-Kotlin Opus microphone frame packetizer & audio level / PTT gate
 * (100% JVM unit-testable, wire-compatible with Dart `MicPacketHeader`).
 *
 * Frame layout (14-byte big-endian header + Opus payload):
 *   [0..3]   ASCII magic "LMIC" (0x4C, 0x4D, 0x49, 0x43)
 *   [4..7]   sequence number (uint32 BE)
 *   [8..11]  timestamp ms (uint32 BE)
 *   [12..13] payload length in bytes (uint16 BE, 0..4000)
 *   [14..]   Opus encoded audio bytes
 */
object MicPacketizer {
    const val HEADER_BYTES = 14
    const val MAX_PAYLOAD_BYTES = 4000
    const val SAMPLE_RATE_HZ = 48000
    const val CHANNELS = 1
    const val FRAME_SAMPLES_20MS = 960

    data class Header(
        val sequence: Int,
        val timestampMs: Int,
        val payloadLength: Int
    )

    fun shouldTransmit(muted: Boolean, pttMode: Boolean, pttPressed: Boolean): Boolean {
        if (muted) return false
        return !pttMode || pttPressed
    }

    fun computeNormalizedRms(pcm: ShortArray, sampleCount: Int): Float {
        val n = minOf(sampleCount, pcm.size)
        if (n <= 0) return 0f
        var sumSq = 0.0
        for (i in 0 until n) {
            val v = pcm[i].toDouble() / 32768.0
            sumSq += v * v
        }
        return sqrt(sumSq / n).toFloat().coerceIn(0f, 1f)
    }

    fun packFrame(
        sequence: Int,
        timestampMs: Int,
        payload: ByteArray,
        payloadLength: Int = payload.size
    ): ByteArray {
        val len = payloadLength.coerceIn(0, minOf(MAX_PAYLOAD_BYTES, payload.size))
        val out = ByteArray(HEADER_BYTES + len)
        out[0] = 0x4C // 'L'
        out[1] = 0x4D // 'M'
        out[2] = 0x49 // 'I'
        out[3] = 0x43 // 'C'
        writeIntBe(out, 4, sequence)
        writeIntBe(out, 8, timestampMs)
        out[12] = ((len ushr 8) and 0xFF).toByte()
        out[13] = (len and 0xFF).toByte()
        if (len > 0) {
            System.arraycopy(payload, 0, out, HEADER_BYTES, len)
        }
        return out
    }

    fun unpackHeader(buffer: ByteArray, offset: Int = 0): Header? {
        if (buffer.size - offset < HEADER_BYTES) return null
        if (buffer[offset] != 0x4C.toByte() ||
            buffer[offset + 1] != 0x4D.toByte() ||
            buffer[offset + 2] != 0x49.toByte() ||
            buffer[offset + 3] != 0x43.toByte()
        ) {
            return null
        }
        val seq = readIntBe(buffer, offset + 4)
        val ts = readIntBe(buffer, offset + 8)
        val len = ((buffer[offset + 12].toInt() and 0xFF) shl 8) or
            (buffer[offset + 13].toInt() and 0xFF)
        if (len > MAX_PAYLOAD_BYTES) return null
        return Header(seq, ts, len)
    }

    private fun writeIntBe(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = ((value ushr 24) and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 16) and 0xFF).toByte()
        buf[offset + 2] = ((value ushr 8) and 0xFF).toByte()
        buf[offset + 3] = (value and 0xFF).toByte()
    }

    private fun readIntBe(buf: ByteArray, offset: Int): Int =
        ((buf[offset].toInt() and 0xFF) shl 24) or
            ((buf[offset + 1].toInt() and 0xFF) shl 16) or
            ((buf[offset + 2].toInt() and 0xFF) shl 8) or
            (buf[offset + 3].toInt() and 0xFF)
}
