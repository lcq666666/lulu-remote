// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.stream

import org.junit.Assert.assertEquals
import org.junit.Test

class SessionTrafficTrackerTest {

    @Test
    fun tracksSessionDeltaSafelyWithoutNegatives() {
        var total = 10_000L
        val tracker = SessionTrafficTracker { total }
        assertEquals(0L, tracker.sessionBytes())

        total = 1_561_892L // +1,551,892 bytes (~1.48 MB)
        assertEquals(1_551_892L, tracker.sessionBytes())
        assertEquals("1.48 MB", tracker.formattedUsage())

        // Counter reset / rollback never emits negative bytes
        total = 500L
        assertEquals(0L, tracker.sessionBytes())

        tracker.reset()
        total = 2_548L // +2,048 bytes = 2.0 KB
        assertEquals(2_048L, tracker.sessionBytes())
        assertEquals("2.0 KB", tracker.formattedUsage())
    }

    @Test
    fun formatsKbMbGbWithCleanUnits() {
        assertEquals("0.0 KB", SessionTrafficTracker.formatBytes(0L))
        assertEquals("512.0 KB", SessionTrafficTracker.formatBytes(512L * 1024L))
        assertEquals("1.50 MB", SessionTrafficTracker.formatBytes((1.5 * 1024 * 1024).toLong()))
        assertEquals("1.25 GB", SessionTrafficTracker.formatBytes((1.25 * 1024 * 1024 * 1024).toLong()))
    }
}
