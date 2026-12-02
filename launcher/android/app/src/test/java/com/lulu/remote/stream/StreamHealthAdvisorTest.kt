// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamHealthAdvisorTest {

    @Test
    fun detectsHighLatencyRelayAndSuggestsSmoothPreset() {
        val poor = StreamHealthAdvisor.evaluate(
            rttMs = 540L,
            lossPercent = 0.2,
            currentPresetId = "office1080"
        )
        assertEquals(StreamHealthAdvisor.Level.POOR, poor.level)
        assertTrue(poor.headline.contains("540ms"))
        assertTrue(poor.detail.contains("Clash"))
        assertTrue(poor.suggestSmoothPreset)

        // Already on smooth720 -> no redundant preset suggestion
        val alreadySmooth = StreamHealthAdvisor.evaluate(
            rttMs = 540L,
            lossPercent = 0.2,
            currentPresetId = "smooth720"
        )
        assertEquals(StreamHealthAdvisor.Level.POOR, alreadySmooth.level)
        assertFalse(alreadySmooth.suggestSmoothPreset)

        // Low-latency direct P2P -> GOOD
        val good = StreamHealthAdvisor.evaluate(
            rttMs = 18L,
            lossPercent = 0.0,
            currentPresetId = "office1080"
        )
        assertEquals(StreamHealthAdvisor.Level.GOOD, good.level)
        assertFalse(good.suggestSmoothPreset)
    }

    @Test
    fun autoReconnectPolicyCapsConsecutiveAttemptsAndIgnoresNormalExit() {
        assertFalse(StreamHealthAdvisor.shouldAutoReconnect(errorCode = 0, attemptsUsed = 0))
        assertTrue(StreamHealthAdvisor.shouldAutoReconnect(errorCode = -100, attemptsUsed = 0))
        assertTrue(StreamHealthAdvisor.shouldAutoReconnect(errorCode = -100, attemptsUsed = 1))
        assertFalse(StreamHealthAdvisor.shouldAutoReconnect(errorCode = -100, attemptsUsed = 2))
    }
}
