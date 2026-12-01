// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM unit tests verifying RemoteViewport fixes (BUG-03 letterbox clamping and
 * inclusive right/bottom edges, BUG-08 corner edge-snap tolerance, zoom/pan).
 */
class RemoteViewportTest {

    @Test
    fun bug03_letterboxPointsClampSafelyInsteadOfDroppingHardwareEvents() {
        val vp = RemoteViewport()
        // 2400x1080 ultrawide phone showing 1920x1080 desktop -> 240px black bars left & right
        vp.fit(containerW = 2400, containerH = 1080, videoW = 1920, videoH = 1080)
        assertEquals(1920, vp.baseWidth)
        assertEquals(1080, vp.baseHeight)
        assertEquals(240f, vp.left, 0.01f)
        assertEquals(0f, vp.top, 0.01f)

        // Exact right & bottom edges are inclusive (CrossDesk used strict `<`)
        assertTrue(vp.contains(2160f, 1080f))
        // Letterbox outside is clamped into [0, 1] for mouse & wheel events
        assertEquals(0f, vp.clampNormalizedX(40f), 0.0001f)
        assertEquals(1f, vp.clampNormalizedX(2380f), 0.0001f)
        assertEquals(0.5f, vp.clampNormalizedY(540f), 0.0001f)
    }

    @Test
    fun bug08_edgeToleranceAllowsCornerClicksSlightlyOutsideVideoRect() {
        val vp = RemoteViewport()
        vp.fit(containerW = 2400, containerH = 1080, videoW = 1920, videoH = 1080)
        assertFalse(vp.contains(225f, 1080f, edgeTolerancePx = 0f))
        assertTrue(vp.contains(225f, 1080f, edgeTolerancePx = 20f))
        assertEquals(0f, vp.clampNormalizedX(225f), 0.0001f)
        assertEquals(1f, vp.clampNormalizedY(1080f), 0.0001f)
    }

    @Test
    fun zoomAndResetConstrainOffsetsCleanly() {
        val vp = RemoteViewport()
        vp.fit(containerW = 1920, containerH = 1080, videoW = 1920, videoH = 1080)
        vp.zoomBy(2.0f, focusX = 960f, focusY = 540f)
        assertTrue(vp.isZoomed)
        assertEquals(2.0f, vp.scale, 0.001f)

        vp.panBy(5000f, -5000f)
        // Must stay within scaled bounds (maxX = 1920 * 0.5 = 960, maxY = 1080 * 0.5 = 540)
        assertEquals(960f, vp.offsetX, 0.1f)
        assertEquals(-540f, vp.offsetY, 0.1f)

        vp.reset()
        assertFalse(vp.isZoomed)
        assertEquals(0f, vp.offsetX, 0.001f)
        assertEquals(0f, vp.offsetY, 0.001f)
    }
}
