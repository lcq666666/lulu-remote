// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VirtualMouseMathTest {

    @Test
    fun wheelStepFromPixelsMapsVerticalDirectionAndDensity() {
        // Finger drags downward (+28px at 2x density -> 1 notch down = -1.0f)
        val down = VirtualMouseMath.wheelStepFromPixels(dxPx = 0f, dyPx = 28f, density = 2f)
        assertEquals(0f, down.hDelta, 0.0001f)
        assertEquals(-1f, down.vDelta, 0.0001f)

        // Finger drags upward (-14px at 1x density -> +1.0f scroll up) and right (+14px -> +1.0f)
        val upRight = VirtualMouseMath.wheelStepFromPixels(dxPx = 14f, dyPx = -14f, density = 1f)
        assertEquals(1f, upRight.hDelta, 0.0001f)
        assertEquals(1f, upRight.vDelta, 0.0001f)
    }

    @Test
    fun classifyWheelTapSplitsUpperMiddleLowerZones() {
        assertEquals(
            VirtualMouseMath.WheelTapZone.SCROLL_UP,
            VirtualMouseMath.classifyWheelTap(localY = 10f, viewHeight = 100f)
        )
        assertEquals(
            VirtualMouseMath.WheelTapZone.MIDDLE_CLICK,
            VirtualMouseMath.classifyWheelTap(localY = 50f, viewHeight = 100f)
        )
        assertEquals(
            VirtualMouseMath.WheelTapZone.SCROLL_DOWN,
            VirtualMouseMath.classifyWheelTap(localY = 90f, viewHeight = 100f)
        )
    }

    @Test
    fun clampTranslationKeepsFloatingMouseInsideRightDockAndKeyboardSafeArea() {
        // View positioned near bottom-right of 2400x1080 screen
        val clamped = VirtualMouseMath.clampTranslation(
            tx = 500f,
            ty = 400f,
            viewLeft = 2000,
            viewTop = 700,
            viewRight = 2136,
            viewBottom = 846,
            parentW = 2400,
            parentH = 1080,
            rightInset = 168,
            bottomInset = 360,
            marginPx = 12
        )
        // Right edge must stay <= 2400 - 168 - 12 = 2220
        assertTrue(2136 + clamped.tx <= 2220.1f)
        // Bottom edge must stay <= 1080 - 360 - 12 = 708
        assertTrue(846 + clamped.ty <= 708.1f)
    }
}
