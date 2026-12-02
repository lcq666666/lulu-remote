// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.stream

import android.net.TrafficStats
import android.os.Process
import java.util.Locale

/**
 * Tracks network data transferred during the current streaming session.
 * Uses an injectable byte counter so JVM unit tests can verify rollover and
 * formatting deterministically without requiring Android runtime APIs.
 */
class SessionTrafficTracker(
    private val totalBytesProvider: () -> Long = { readUidTotalBytes() }
) {
    private var baselineBytes: Long = -1L

    init {
        reset()
    }

    fun reset() {
        val current = safeRead()
        baselineBytes = if (current >= 0L) current else -1L
    }

    fun sessionBytes(): Long {
        val current = safeRead()
        if (current < 0L) return 0L
        if (baselineBytes < 0L) {
            baselineBytes = current
            return 0L
        }
        return (current - baselineBytes).coerceAtLeast(0L)
    }

    fun formattedUsage(): String = formatBytes(sessionBytes())

    private fun safeRead(): Long = try {
        totalBytesProvider()
    } catch (_: Throwable) {
        -1L
    }

    companion object {
        private fun readUidTotalBytes(): Long {
            val uid = Process.myUid()
            val rx = TrafficStats.getUidRxBytes(uid)
            val tx = TrafficStats.getUidTxBytes(uid)
            if (rx == TrafficStats.UNSUPPORTED.toLong() || tx == TrafficStats.UNSUPPORTED.toLong()) {
                return -1L
            }
            return (rx.coerceAtLeast(0L) + tx.coerceAtLeast(0L))
        }

        fun formatBytes(bytes: Long): String {
            val safe = bytes.coerceAtLeast(0L)
            val kb = safe / 1024.0
            if (kb < 1024.0) {
                return String.format(Locale.US, "%.1f KB", kb)
            }
            val mb = kb / 1024.0
            if (mb < 1024.0) {
                return String.format(Locale.US, "%.2f MB", mb)
            }
            val gb = mb / 1024.0
            return String.format(Locale.US, "%.2f GB", gb)
        }
    }
}
