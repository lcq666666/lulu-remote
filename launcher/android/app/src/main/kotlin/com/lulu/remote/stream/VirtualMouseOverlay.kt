// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.stream

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.hypot

/**
 * Floating virtual mouse bar inspired by CrossDesk's VirtualMouseBar with
 * BUG-09 fixes:
 * - Hidden by default (remembers user preference).
 * - Adds real Middle Mouse Button (MMB) click on tap of the center wheel key,
 *   plus smooth dual-axis (vertical + horizontal) high-res scrolling on drag.
 * - Dragging the bar moves only the bar itself; never forces a 1x desktop to
 *   pan off-center.
 */
@SuppressLint("ViewConstructor")
class VirtualMouseOverlay(
    context: Context,
    private val streamView: StreamInputView
) : LinearLayout(context) {

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    private fun dp(v: Float): Int = (v * density).toInt()

    init {
        orientation = VERTICAL
        elevation = dp(8f).toFloat()
        background = GradientDrawable().apply {
            setColor(0xEE1F2630.toInt())
            cornerRadius = dp(16f).toFloat()
            setStroke(dp(1f), 0x44FFFFFF)
        }
        isMotionEventSplittingEnabled = true

        // Top drag handle
        val handle = FrameLayout(context).apply {
            contentDescription = "拖动虚拟鼠标"
            val grip = View(context).apply {
                background = GradientDrawable().apply {
                    setColor(0x88FFFFFF.toInt())
                    cornerRadius = dp(2f).toFloat()
                }
            }
            addView(grip, FrameLayout.LayoutParams(dp(30f), dp(3.5f), Gravity.CENTER))
        }
        installBarDrag(handle)
        addView(handle, LayoutParams(LayoutParams.MATCH_PARENT, dp(22f)))

        // Three keys: Left, Middle/Wheel, Right
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            setPadding(dp(6f), 0, dp(6f), dp(6f))
            isMotionEventSplittingEnabled = true
        }
        row.addView(buildMouseButton("左键", InputRouter.BTN_PRIMARY), LayoutParams(0, dp(44f), 1f))
        row.addView(buildWheelMiddleButton(), LayoutParams(0, dp(44f), 1f).apply {
            leftMargin = dp(4f)
            rightMargin = dp(4f)
        })
        row.addView(buildMouseButton("右键", InputRouter.BTN_SECONDARY), LayoutParams(0, dp(44f), 1f))
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun installBarDrag(handle: View) {
        var downRawX = 0f
        var downRawY = 0f
        var startTx = 0f
        var startTy = 0f
        handle.setOnTouchListener { _, event ->
            val parentView = parent as? View ?: return@setOnTouchListener true
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startTx = translationX
                    startTy = translationY
                }
                MotionEvent.ACTION_MOVE -> {
                    val maxX = (parentView.width - width).coerceAtLeast(0).toFloat()
                    val maxY = (parentView.height - height).coerceAtLeast(0).toFloat()
                    translationX = (startTx + (event.rawX - downRawX)).coerceIn(0f, maxX)
                    translationY = (startTy + (event.rawY - downRawY)).coerceIn(0f, maxY)
                }
            }
            true
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildMouseButton(label: String, buttonBit: Int): TextView {
        val view = TextView(context).apply {
            text = label
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = keyBg(false)
        }
        var lastX = 0f
        var lastY = 0f
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastX = event.rawX
                    lastY = event.rawY
                    view.background = keyBg(true)
                    streamView.buttonState.setVirtualButton(buttonBit, true)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - lastX
                    val dy = event.rawY - lastY
                    lastX = event.rawX
                    lastY = event.rawY
                    streamView.sendRelativeCursorDelta(dx, dy)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.background = keyBg(false)
                    streamView.buttonState.setVirtualButton(buttonBit, false)
                }
            }
            true
        }
        return view
    }

    /**
     * Center button supports BOTH Middle-Mouse-Button (MMB) click on tap AND
     * dual-axis smooth scrolling on slide (BUG-09 fix).
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun buildWheelMiddleButton(): TextView {
        val view = TextView(context).apply {
            text = "中键/滚轮"
            textSize = 10.5f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = keyBg(false)
        }
        var downX = 0f
        var downY = 0f
        var lastX = 0f
        var lastY = 0f
        var scrolled = false
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    lastX = downX
                    lastY = downY
                    scrolled = false
                    view.background = keyBg(true)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - lastX
                    val dy = event.rawY - lastY
                    lastX = event.rawX
                    lastY = event.rawY
                    if (!scrolled && hypot(event.rawX - downX, event.rawY - downY) > touchSlop * 0.6f) {
                        scrolled = true
                    }
                    if (scrolled) {
                        val stepPx = 18f * density
                        // Finger down -> scroll down (negative Windows wheel delta)
                        streamView.sendHighResScroll(dx / stepPx, -dy / stepPx)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    view.background = keyBg(false)
                    if (!scrolled) {
                        streamView.performMiddleClick()
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    view.background = keyBg(false)
                }
            }
            true
        }
        return view
    }

    private fun keyBg(pressed: Boolean): GradientDrawable = GradientDrawable().apply {
        setColor(if (pressed) 0xFF2E7ADB.toInt() else 0xFF2D3645.toInt())
        cornerRadius = dp(10f).toFloat()
    }
}
