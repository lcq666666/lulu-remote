// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.stream

/**
 * Pure JVM-testable geometry and gesture math for [VirtualMouseOverlay].
 */
object VirtualMouseMath {

    enum class WheelTapZone {
        SCROLL_UP,
        MIDDLE_CLICK,
        SCROLL_DOWN
    }

    data class ScrollStep(val hDelta: Float, val vDelta: Float)

    data class ClampedOffset(val tx: Float, val ty: Float)

    /**
     * Converts touch drag pixels on the scroll wheel into Moonlight high-res
     * scroll increments. Dragging finger downward yields negative vertical
     * delta (scrolls page down in Windows).
     */
    fun wheelStepFromPixels(dxPx: Float, dyPx: Float, density: Float): ScrollStep {
        val safeDensity = density.coerceAtLeast(0.5f)
        val stepPx = 14f * safeDensity
        return ScrollStep(
            hDelta = dxPx / stepPx,
            vDelta = -dyPx / stepPx
        )
    }

    /** Classifies a stationary tap on the scroll wheel column into up/middle/down. */
    fun classifyWheelTap(localY: Float, viewHeight: Float): WheelTapZone {
        val h = viewHeight.coerceAtLeast(1f)
        val ratio = (localY / h).coerceIn(0f, 1f)
        return when {
            ratio < 0.34f -> WheelTapZone.SCROLL_UP
            ratio > 0.66f -> WheelTapZone.SCROLL_DOWN
            else -> WheelTapZone.MIDDLE_CLICK
        }
    }

    /**
     * Clamps a floating view's translation so it stays strictly inside the
     * safe area left of [rightInset] and above [bottomInset].
     */
    fun clampTranslation(
        tx: Float,
        ty: Float,
        viewLeft: Int,
        viewTop: Int,
        viewRight: Int,
        viewBottom: Int,
        parentW: Int,
        parentH: Int,
        rightInset: Int = 0,
        bottomInset: Int = 0,
        marginPx: Int = 0
    ): ClampedOffset {
        val safeRight = (parentW - rightInset.coerceAtLeast(0) - marginPx).coerceAtLeast(marginPx)
        val safeBottom = (parentH - bottomInset.coerceAtLeast(0) - marginPx).coerceAtLeast(marginPx)
        val minTx = (marginPx - viewLeft).toFloat()
        val maxTx = (safeRight - viewRight).toFloat()
        val minTy = (marginPx - viewTop).toFloat()
        val maxTy = (safeBottom - viewBottom).toFloat()
        val clampedX = tx.coerceIn(minOf(minTx, maxTx), maxOf(minTx, maxTx))
        val clampedY = ty.coerceIn(minOf(minTy, maxTy), maxOf(minTy, maxTy))
        return ClampedOffset(clampedX, clampedY)
    }
}
