// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.stream

import kotlin.math.max
import kotlin.math.min

/**
 * Shared geometry for the decoded video Surface, single cursor overlay, and
 * remote pointer mapping.
 *
 * Fixes over CrossDesk's RemoteViewport:
 * - BUG-03: Right/bottom edges use inclusive bounds (`<=`) and hardware mouse /
 *   scroll paths use [clampNormalizedX]/[clampNormalizedY] instead of dropping
 *   events over letterbox margins.
 * - BUG-08: Touch edge-snap allows clicking Windows corners (Start menu, close
 *   button) even when the finger lands slightly into the letterbox margin.
 * - BUG-09: Virtual mouse bar never forcefully shifts a 1x desktop off-center.
 */
class RemoteViewport {
    companion object {
        const val MAX_SCALE = 10f
        private const val MIN_VISIBLE_HEIGHT_FRACTION = 0.25f
    }

    var baseWidth: Int = 0
        private set
    var baseHeight: Int = 0
        private set
    var baseLeft: Int = 0
        private set
    var baseTop: Int = 0
        private set
    var containerWidth: Int = 0
        private set
    var containerHeight: Int = 0
        private set

    private var videoWidth: Int = 0
    private var videoHeight: Int = 0

    var scale: Float = 1f
        private set
    var offsetX: Float = 0f
        private set
    var offsetY: Float = 0f
        private set

    private var keyboardInset: Int = 0
    private var rightDockInset: Int = 0
    private var edgePanned: Boolean = false

    val width: Float get() = baseWidth * scale
    val height: Float get() = baseHeight * scale
    val left: Float get() = baseLeft + baseWidth * (1f - scale) / 2f + offsetX
    val top: Float get() = baseTop + baseHeight * (1f - scale) / 2f + offsetY
    val isZoomed: Boolean get() = scale > 1.001f

    fun fit(containerW: Int, containerH: Int, videoW: Int, videoH: Int) {
        if (containerW <= 0 || containerH <= 0 || videoW <= 0 || videoH <= 0) return
        containerWidth = containerW
        containerHeight = containerH
        videoWidth = videoW
        videoHeight = videoH
        recomputeBaseBounds()
        constrainOffset()
    }

    private fun recomputeBaseBounds() {
        if (containerWidth <= 0 || containerHeight <= 0 || videoWidth <= 0 || videoHeight <= 0) return
        val availableW = max(1, containerWidth - rightDockInset)
        val availableH = max(1, containerHeight - keyboardInset)
        val fitScale = min(availableW.toDouble() / videoWidth, availableH.toDouble() / videoHeight)
        baseWidth = max(1, (videoWidth * fitScale).toInt())
        baseHeight = max(1, (videoHeight * fitScale).toInt())
        baseLeft = (availableW - baseWidth) / 2
        baseTop = (availableH - baseHeight) / 2
    }

    /** Inclusive bounds check with optional letterbox edge tolerance (px). */
    fun contains(x: Float, y: Float, edgeTolerancePx: Float = 0f): Boolean {
        if (baseWidth <= 0 || baseHeight <= 0) return false
        val tol = max(0f, edgeTolerancePx)
        return x >= left - tol && x <= left + width + tol &&
            y >= top - tol && y <= top + height + tol
    }

    /** Always maps any screen coordinate (including letterbox) safely into [0, 1]. */
    fun clampNormalizedX(x: Float): Float =
        if (width <= 0f) 0.5f else ((x - left) / width).coerceIn(0f, 1f)

    fun clampNormalizedY(y: Float): Float =
        if (height <= 0f) 0.5f else ((y - top) / height).coerceIn(0f, 1f)

    fun screenX(normalizedX: Float): Float = left + normalizedX.coerceIn(0f, 1f) * width
    fun screenY(normalizedY: Float): Float = top + normalizedY.coerceIn(0f, 1f) * height

    fun zoomBy(factor: Float, focusX: Float, focusY: Float) {
        if (baseWidth <= 0 || baseHeight <= 0 || !factor.isFinite() || factor <= 0f) return
        val nextScale = (scale * factor).coerceIn(1f, MAX_SCALE)
        if (nextScale <= 1.001f) {
            reset()
            return
        }
        val ratio = nextScale / scale
        val focusFromCenterX = focusX - (baseLeft + baseWidth / 2f)
        val focusFromCenterY = focusY - (baseTop + baseHeight / 2f)
        offsetX = focusFromCenterX - (focusFromCenterX - offsetX) * ratio
        offsetY = focusFromCenterY - (focusFromCenterY - offsetY) * ratio
        scale = nextScale
        constrainOffset()
    }

    fun panBy(dx: Float, dy: Float) {
        offsetX += dx
        offsetY += dy
        constrainOffset()
    }

    fun setKeyboardInset(inset: Int): Boolean {
        val safe = max(0, inset)
        if (keyboardInset == safe) return false
        keyboardInset = safe
        recomputeBaseBounds()
        if (!isZoomed) {
            edgePanned = false
            offsetX = 0f
            offsetY = 0f
        }
        constrainOffset()
        return true
    }

    /** Reserves right-edge dock width so the desktop stays clear of side controls. */
    fun setRightDockInset(inset: Int): Boolean {
        val safe = max(0, inset)
        if (rightDockInset == safe) return false
        rightDockInset = safe
        recomputeBaseBounds()
        if (!isZoomed) {
            edgePanned = false
            offsetX = 0f
            offsetY = 0f
        }
        constrainOffset()
        return true
    }

    /** Pans viewport when cursor approaches screen edges while zoomed or keyboard is open. */
    fun followPointerIfNeeded(normX: Float, normY: Float, marginPx: Float) {
        if (baseHeight <= 0 || (!isZoomed && keyboardInset <= 0)) return
        val visibleW = max(1, containerWidth - rightDockInset)
        val visibleH = max(1, containerHeight - keyboardInset)
        var panX = 0f
        var panY = 0f
        if (isZoomed) {
            val sx = screenX(normX)
            val mX = min(marginPx, visibleW / 2f)
            panX = sx.coerceIn(mX, visibleW - mX) - sx
        }
        val sy = screenY(normY)
        val mY = min(marginPx, visibleH / 2f)
        panY = sy.coerceIn(mY, visibleH - mY) - sy
        if (panX != 0f || panY != 0f) {
            edgePanned = true
            panBy(panX, panY)
        }
    }

    fun finishGesture() {
        if (scale > 1f && !isZoomed) reset()
    }

    fun reset() {
        scale = 1f
        offsetX = 0f
        offsetY = 0f
        edgePanned = false
    }

    fun constrainOffset() {
        val maxX = max(0f, baseWidth * (scale - 1f) / 2f)
        var minY = -max(0f, baseHeight * (scale - 1f) / 2f)
        var maxY = -minY
        if (keyboardInset > 0 || edgePanned) {
            val availableH = max(0, containerHeight - keyboardInset)
            val visibleH = min(height, availableH * MIN_VISIBLE_HEIGHT_FRACTION)
            val centerY = baseTop + baseHeight / 2f
            minY = min(minY, visibleH - centerY - height / 2f)
            maxY = max(maxY, availableH - visibleH - centerY + height / 2f)
        }
        offsetX = offsetX.coerceIn(-maxX, maxX)
        offsetY = offsetY.coerceIn(minY, maxY)
    }
}
