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
 * Floating virtual mouse + dedicated scroll wheel dock.
 *
 * Improvements:
 * - Visible by default when not in Watch-Only mode (user can hide anytime with ×
 *   and re-open from the floating orb; preference persists).
 * - Dedicated scroll wheel column with both tactile ▲ / ▼ tap-scroll notches,
 *   continuous dual-axis high-res slide scrolling, and Middle Mouse Button (MMB) tap.
 * - Dragging the top grip moves only the bar itself without shifting the desktop.
 */
@SuppressLint("ViewConstructor")
class VirtualMouseOverlay(
    context: Context,
    private val streamView: StreamInputView,
    private val onRequestClose: () -> Unit = {}
) : LinearLayout(context) {

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    private fun dp(v: Float): Int = (v * density).toInt()

    init {
        orientation = VERTICAL
        elevation = dp(8f).toFloat()
        background = GradientDrawable().apply {
            setColor(0xE81B222C.toInt())
            cornerRadius = dp(16f).toFloat()
            setStroke(dp(1f), 0x44FFFFFF)
        }
        isMotionEventSplittingEnabled = true

        // Top drag handle bar + quick hide button
        val header = FrameLayout(context).apply {
            contentDescription = "拖动虚拟鼠标"
            setPadding(dp(8f), 0, dp(4f), 0)
        }
        val gripRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
        }
        val gripPill = View(context).apply {
            background = GradientDrawable().apply {
                setColor(0x88FFFFFF.toInt())
                cornerRadius = dp(2f).toFloat()
            }
        }
        gripRow.addView(gripPill, LayoutParams(dp(26f), dp(3.5f)))
        gripRow.addView(
            TextView(context).apply {
                text = "鼠标"
                textSize = 10f
                setTextColor(0xBBFFFFFF.toInt())
                setPadding(dp(6f), 0, 0, 0)
            },
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        )
        header.addView(gripRow, FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        val closeBtn = TextView(context).apply {
            text = "×"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(0xCCFFFFFF.toInt())
            contentDescription = "隐藏虚拟鼠标"
            setOnClickListener { onRequestClose() }
        }
        header.addView(closeBtn, FrameLayout.LayoutParams(dp(26f), dp(24f), Gravity.END or Gravity.CENTER_VERTICAL))

        installBarDrag(header)
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, dp(26f)))

        // Main row: Left button | Dedicated Wheel (▲ / 滚轮 / ▼) | Right button
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            setPadding(dp(6f), 0, dp(6f), dp(6f))
            isMotionEventSplittingEnabled = true
        }
        row.addView(buildMouseButton("左键", InputRouter.BTN_PRIMARY), LayoutParams(0, dp(64f), 1f))
        row.addView(buildScrollWheelColumn(), LayoutParams(0, dp(64f), 1.15f).apply {
            leftMargin = dp(5f)
            rightMargin = dp(5f)
        })
        row.addView(buildMouseButton("右键", InputRouter.BTN_SECONDARY), LayoutParams(0, dp(64f), 1f))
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
                    val minX = -left.toFloat()
                    val maxX = (parentView.width - right).toFloat()
                    val minY = -top.toFloat()
                    val maxY = (parentView.height - bottom).toFloat()
                    translationX = (startTx + (event.rawX - downRawX)).coerceIn(minOf(minX, maxX), maxOf(minX, maxX))
                    translationY = (startTy + (event.rawY - downRawY)).coerceIn(minOf(minY, maxY), maxOf(minY, maxY))
                }
            }
            true
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildMouseButton(label: String, buttonBit: Int): TextView {
        val view = TextView(context).apply {
            text = label
            textSize = 12.5f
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
     * Dedicated mouse scroll wheel pad:
     * - Slide vertically/horizontally anywhere on the pad for smooth high-res scroll.
     * - Tap top third (▲) for instant scroll-up notch, bottom third (▼) for scroll-down notch,
     *   or center (滚轮) for Middle Mouse Button (MMB) click.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun buildScrollWheelColumn(): LinearLayout {
        val container = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            background = keyBg(false)
            setPadding(dp(2f), dp(2f), dp(2f), dp(2f))
        }
        val upHint = TextView(context).apply {
            text = "▲"
            textSize = 9.5f
            gravity = Gravity.CENTER
            setTextColor(0xAAFFFFFF.toInt())
        }
        val midLabel = TextView(context).apply {
            text = "滚轮"
            textSize = 11f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
        }
        val downHint = TextView(context).apply {
            text = "▼"
            textSize = 9.5f
            gravity = Gravity.CENTER
            setTextColor(0xAAFFFFFF.toInt())
        }
        container.addView(upHint, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        container.addView(midLabel, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1.2f))
        container.addView(downHint, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        var downX = 0f
        var downY = 0f
        var downLocalY = 0f
        var lastX = 0f
        var lastY = 0f
        var scrolled = false

        container.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    downLocalY = event.y
                    lastX = downX
                    lastY = downY
                    scrolled = false
                    container.background = keyBg(true)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - lastX
                    val dy = event.rawY - lastY
                    lastX = event.rawX
                    lastY = event.rawY
                    if (!scrolled && hypot(event.rawX - downX, event.rawY - downY) > touchSlop * 0.45f) {
                        scrolled = true
                    }
                    if (scrolled) {
                        val stepPx = 14f * density
                        // Finger down -> scroll down (negative Windows wheel delta)
                        streamView.sendHighResScroll(dx / stepPx, -dy / stepPx)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    container.background = keyBg(false)
                    if (!scrolled) {
                        val h = v.height.coerceAtLeast(1).toFloat()
                        when {
                            downLocalY < h * 0.34f -> streamView.sendHighResScroll(0f, 1.5f)
                            downLocalY > h * 0.66f -> streamView.sendHighResScroll(0f, -1.5f)
                            else -> streamView.performMiddleClick()
                        }
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    container.background = keyBg(false)
                }
            }
            true
        }
        return container
    }

    private fun keyBg(pressed: Boolean): GradientDrawable = GradientDrawable().apply {
        setColor(if (pressed) 0xFF2E7ADB.toInt() else 0xFF2D3645.toInt())
        cornerRadius = dp(10f).toFloat()
    }
}
