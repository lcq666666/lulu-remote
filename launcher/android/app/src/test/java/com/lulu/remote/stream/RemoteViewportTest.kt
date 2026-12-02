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

    @Test
    fun keyboardInsetKeepsWindowsTaskbarAboveKeyboardInPortraitAndLandscape() {
        val vp = RemoteViewport()
        // Landscape phone: 2400x1080 showing 1920x1080 desktop, 360px keyboard opens at bottom
        vp.fit(containerW = 2400, containerH = 1080, videoW = 1920, videoH = 1080)
        assertTrue(vp.setKeyboardInset(360))
        // Available height is 720px -> desktop fits cleanly inside [0, 720], taskbar never covered
        assertTrue(vp.top >= 0f)
        assertTrue(vp.top + vp.height <= 720.5f)
        assertEquals(720, vp.baseHeight)
        assertEquals(1280, vp.baseWidth)

        // Closing keyboard restores full 1920x1080 viewport immediately
        assertTrue(vp.setKeyboardInset(0))
        assertEquals(1920, vp.baseWidth)
        assertEquals(1080, vp.baseHeight)

        // Portrait phone: 1080x2400 showing 1920x1080 desktop (1080x607), 700px keyboard opens
        vp.fit(containerW = 1080, containerH = 2400, videoW = 1920, videoH = 1080)
        val fullW = vp.baseWidth
        val fullH = vp.baseHeight
        assertTrue(vp.setKeyboardInset(700))
        // Portrait keeps 100% full desktop size and lifts above keyboard
        assertEquals(fullW, vp.baseWidth)
        assertEquals(fullH, vp.baseHeight)
        assertTrue(vp.top + vp.height <= 1700.5f)
    }

    @Test
    fun rightDockInsetAndKeyboardInsetKeepDesktopClearOfSideDockAndTaskbar() {
        val vp = RemoteViewport()
        // 2400x1080 landscape phone with 168px (56dp @ 3x) right-edge dock bar
        vp.fit(containerW = 2400, containerH = 1080, videoW = 1920, videoH = 1080)
        assertTrue(vp.setRightDockInset(168))
        // Available width is 2232px -> 1920x1080 fits completely left of the dock
        assertEquals(1920, vp.baseWidth)
        assertEquals(1080, vp.baseHeight)
        assertTrue(vp.left + vp.width <= 2400f - 168f + 0.5f)
        assertEquals(156f, vp.left, 0.5f)

        // Opening 360px keyboard simultaneously shrinks height to 720px and keeps desktop
        // both above the keyboard (Windows taskbar unobstructed) AND left of the side dock
        assertTrue(vp.setKeyboardInset(360))
        assertEquals(720, vp.baseHeight)
        assertEquals(1280, vp.baseWidth)
        assertTrue(vp.left + vp.width <= 2400f - 168f + 0.5f)
        assertTrue(vp.top + vp.height <= 720.5f)

        // Collapsing dock & closing keyboard restores full centered desktop
        assertTrue(vp.setRightDockInset(0))
        assertTrue(vp.setKeyboardInset(0))
        assertEquals(240f, vp.left, 0.5f)
        assertEquals(1920, vp.baseWidth)
        assertEquals(1080, vp.baseHeight)
    }
}
