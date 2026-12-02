// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.stream

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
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
 * Dual-form floating virtual mouse inspired by UU Remote:
 * - Compact white mouse icon (default): tiny unobtrusive physical mouse
 *   silhouette with scroll-wheel slot. Drag to reposition; tap to expand.
 * - Expanded physical mouse capsule: ergonomic left/right wings + central
 *   tactile scroll wheel (smooth dual-axis slide, ▲/▼ tap steps, middle click)
 *   + palm drag handle + 1-tap collapse back to the mini icon.
 */
@SuppressLint("ViewConstructor")
class VirtualMouseOverlay(
    context: Context,
    private val streamView: StreamInputView,
    initialExpanded: Boolean = false,
    private val onExpandedChanged: (Boolean) -> Unit = {},
    private val onRequestClose: () -> Unit = {}
) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private fun dp(v: Float): Int = (v * density).toInt()

    private val miniIconView: MiniMouseIconView
    private val expandedBody: LinearLayout

    var isExpanded: Boolean = initialExpanded
        private set

    private var rightSafeInsetPx: Int = 0
    private var bottomSafeInsetPx: Int = 0

    init {
        elevation = dp(9f).toFloat()
        isMotionEventSplittingEnabled = true

        // 1. Mini white mouse silhouette (UU Screenshot 5 style)
        miniIconView = MiniMouseIconView(context).apply {
            contentDescription = "展开虚拟鼠标"
        }
        installMiniIconTouch(miniIconView)
        addView(miniIconView, LayoutParams(dp(42f), dp(56f)))

        // 2. Expanded compact ergonomic mouse capsule (132dp x 146dp)
        expandedBody = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isMotionEventSplittingEnabled = true
            setPadding(dp(7f), dp(7f), dp(7f), dp(6f))
            background = GradientDrawable().apply {
                setColor(0xEB1A202A.toInt())
                cornerRadius = dp(24f).toFloat()
                setStroke(dp(1.2f), 0x4DFFFFFF)
            }
        }

        // Upper row: Left wing | Central scroll wheel | Right wing
        val buttonRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            isMotionEventSplittingEnabled = true
        }
        buttonRow.addView(
            buildMouseButton("左键", InputRouter.BTN_PRIMARY, leftWing = true),
            LinearLayout.LayoutParams(0, dp(74f), 1f)
        )
        buttonRow.addView(
            buildScrollWheelColumn(),
            LinearLayout.LayoutParams(dp(34f), dp(74f)).apply {
                leftMargin = dp(4f)
                rightMargin = dp(4f)
            }
        )
        buttonRow.addView(
            buildMouseButton("右键", InputRouter.BTN_SECONDARY, leftWing = false),
            LinearLayout.LayoutParams(0, dp(74f), 1f)
        )
        expandedBody.addView(buttonRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // Lower palm grip (drag to move mouse body) + collapse/hide pills
        val palmArea = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(2f), dp(7f), dp(2f), 0)
        }
        val dragStrip = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            contentDescription = "拖动虚拟鼠标"
            setPadding(0, dp(3f), 0, dp(5f))
        }
        dragStrip.addView(
            View(context).apply {
                background = GradientDrawable().apply {
                    setColor(0x77FFFFFF)
                    cornerRadius = dp(2f).toFloat()
                }
            },
            LinearLayout.LayoutParams(dp(28f), dp(3.5f))
        )
        installBodyDrag(dragStrip)
        palmArea.addView(dragStrip, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(20f)))

        val footerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val collapseBtn = TextView(context).apply {
            text = "收起"
            textSize = 11f
            gravity = Gravity.CENTER
            setTextColor(0xE6FFFFFF.toInt())
            background = GradientDrawable().apply {
                setColor(0xFF2B3443.toInt())
                cornerRadius = dp(10f).toFloat()
            }
            setOnClickListener { setExpanded(false) }
        }
        val closeBtn = TextView(context).apply {
            text = "×"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(0xCCFFFFFF.toInt())
            contentDescription = "隐藏虚拟鼠标"
            background = GradientDrawable().apply {
                setColor(0xFF2B3443.toInt())
                cornerRadius = dp(10f).toFloat()
            }
            setOnClickListener { onRequestClose() }
        }
        footerRow.addView(collapseBtn, LinearLayout.LayoutParams(0, dp(24f), 1f).apply {
            rightMargin = dp(4f)
        })
        footerRow.addView(closeBtn, LinearLayout.LayoutParams(dp(28f), dp(24f)))
        palmArea.addView(footerRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        expandedBody.addView(palmArea, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(expandedBody, LayoutParams(dp(136f), LayoutParams.WRAP_CONTENT))

        applyModeVisibility()
    }

    fun setExpanded(expanded: Boolean) {
        if (isExpanded == expanded) return
        isExpanded = expanded
        applyModeVisibility()
        onExpandedChanged(expanded)
        post { clampInsideSafeArea() }
    }

    fun updateSafeInsets(rightInsetPx: Int, bottomInsetPx: Int) {
        rightSafeInsetPx = rightInsetPx.coerceAtLeast(0)
        bottomSafeInsetPx = bottomInsetPx.coerceAtLeast(0)
        post { clampInsideSafeArea() }
    }

    private fun applyModeVisibility() {
        miniIconView.visibility = if (isExpanded) GONE else VISIBLE
        expandedBody.visibility = if (isExpanded) VISIBLE else GONE
    }

    private fun clampInsideSafeArea() {
        val parentView = parent as? View ?: return
        if (parentView.width <= 0 || parentView.height <= 0 || width <= 0 || height <= 0) return
        val clamped = VirtualMouseMath.clampTranslation(
            tx = translationX,
            ty = translationY,
            viewLeft = left,
            viewTop = top,
            viewRight = right,
            viewBottom = bottom,
            parentW = parentView.width,
            parentH = parentView.height,
            rightInset = rightSafeInsetPx,
            bottomInset = bottomSafeInsetPx,
            marginPx = dp(6f)
        )
        translationX = clamped.tx
        translationY = clamped.ty
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun installMiniIconTouch(target: View) {
        var downRawX = 0f
        var downRawY = 0f
        var startTx = 0f
        var startTy = 0f
        var moved = false
        target.setOnTouchListener { _, event ->
            val parentView = parent as? View ?: return@setOnTouchListener true
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startTx = translationX
                    startTy = translationY
                    moved = false
                    target.alpha = 1f
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!moved && hypot(dx, dy) > touchSlop * 0.65f) {
                        moved = true
                    }
                    if (moved) {
                        val clamped = VirtualMouseMath.clampTranslation(
                            tx = startTx + dx,
                            ty = startTy + dy,
                            viewLeft = left,
                            viewTop = top,
                            viewRight = right,
                            viewBottom = bottom,
                            parentW = parentView.width,
                            parentH = parentView.height,
                            rightInset = rightSafeInsetPx,
                            bottomInset = bottomSafeInsetPx,
                            marginPx = dp(6f)
                        )
                        translationX = clamped.tx
                        translationY = clamped.ty
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        setExpanded(true)
                    }
                }
            }
            true
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun installBodyDrag(handle: View) {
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
                    val clamped = VirtualMouseMath.clampTranslation(
                        tx = startTx + (event.rawX - downRawX),
                        ty = startTy + (event.rawY - downRawY),
                        viewLeft = left,
                        viewTop = top,
                        viewRight = right,
                        viewBottom = bottom,
                        parentW = parentView.width,
                        parentH = parentView.height,
                        rightInset = rightSafeInsetPx,
                        bottomInset = bottomSafeInsetPx,
                        marginPx = dp(6f)
                    )
                    translationX = clamped.tx
                    translationY = clamped.ty
                }
            }
            true
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildMouseButton(label: String, buttonBit: Int, leftWing: Boolean): TextView {
        val view = TextView(context).apply {
            text = label
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = wingBg(pressed = false, leftWing = leftWing)
        }
        var lastX = 0f
        var lastY = 0f
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastX = event.rawX
                    lastY = event.rawY
                    view.background = wingBg(pressed = true, leftWing = leftWing)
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
                    view.background = wingBg(pressed = false, leftWing = leftWing)
                    streamView.buttonState.setVirtualButton(buttonBit, false)
                }
            }
            true
        }
        return view
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildScrollWheelColumn(): LinearLayout {
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = wheelBg(false)
            setPadding(dp(2f), dp(4f), dp(2f), dp(4f))
        }
        container.addView(TextView(context).apply {
            text = "▲"
            textSize = 8.5f
            gravity = Gravity.CENTER
            setTextColor(0xAAFFFFFF.toInt())
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        container.addView(TextView(context).apply {
            text = "≡"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1.3f))
        container.addView(TextView(context).apply {
            text = "▼"
            textSize = 8.5f
            gravity = Gravity.CENTER
            setTextColor(0xAAFFFFFF.toInt())
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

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
                    container.background = wheelBg(true)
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
                        val step = VirtualMouseMath.wheelStepFromPixels(dx, dy, density)
                        streamView.sendHighResScroll(step.hDelta, step.vDelta)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    container.background = wheelBg(false)
                    if (!scrolled) {
                        when (VirtualMouseMath.classifyWheelTap(downLocalY, v.height.toFloat())) {
                            VirtualMouseMath.WheelTapZone.SCROLL_UP -> streamView.sendHighResScroll(0f, 1.5f)
                            VirtualMouseMath.WheelTapZone.SCROLL_DOWN -> streamView.sendHighResScroll(0f, -1.5f)
                            VirtualMouseMath.WheelTapZone.MIDDLE_CLICK -> streamView.performMiddleClick()
                        }
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    container.background = wheelBg(false)
                }
            }
            true
        }
        return container
    }

    private fun wingBg(pressed: Boolean, leftWing: Boolean): GradientDrawable = GradientDrawable().apply {
        setColor(if (pressed) 0xFF2B7FFF.toInt() else 0xFF2B3444.toInt())
        val outer = dp(18f).toFloat()
        val inner = dp(8f).toFloat()
        cornerRadii = if (leftWing) {
            floatArrayOf(outer, outer, inner, inner, inner, inner, inner, inner)
        } else {
            floatArrayOf(inner, inner, outer, outer, inner, inner, inner, inner)
        }
    }

    private fun wheelBg(pressed: Boolean): GradientDrawable = GradientDrawable().apply {
        setColor(if (pressed) 0xFF2B7FFF.toInt() else 0xFF1F2633.toInt())
        cornerRadius = dp(12f).toFloat()
        setStroke(dp(1f), 0x33FFFFFF)
    }

    /** Crisp white ergonomic mouse silhouette matching UU Remote's unobtrusive icon. */
    private class MiniMouseIconView(context: Context) : View(context) {
        private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xF2FFFFFF.toInt()
            style = Paint.Style.FILL
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x33000000
            style = Paint.Style.STROKE
        }
        private val wheelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF1E2430.toInt()
            style = Paint.Style.FILL
        }
        private val creasePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x22000000
            style = Paint.Style.STROKE
        }
        private val rect = RectF()

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val pad = w * 0.14f
            borderPaint.strokeWidth = (w * 0.03f).coerceAtLeast(1.2f)
            creasePaint.strokeWidth = (w * 0.025f).coerceAtLeast(1f)

            rect.set(pad, h * 0.08f, w - pad, h * 0.92f)
            val rx = rect.width() * 0.48f
            canvas.drawRoundRect(rect, rx, rx, bodyPaint)
            canvas.drawRoundRect(rect, rx, rx, borderPaint)

            // Subtle left/right click seam
            canvas.drawLine(w * 0.5f, rect.top + rx * 0.12f, w * 0.5f, h * 0.46f, creasePaint)
            canvas.drawLine(rect.left + pad * 0.3f, h * 0.46f, rect.right - pad * 0.3f, h * 0.46f, creasePaint)

            // Center dark scroll wheel pill
            val wheelW = rect.width() * 0.19f
            val wheelH = rect.height() * 0.24f
            rect.set(w * 0.5f - wheelW * 0.5f, h * 0.20f, w * 0.5f + wheelW * 0.5f, h * 0.20f + wheelH)
            canvas.drawRoundRect(rect, wheelW * 0.5f, wheelW * 0.5f, wheelPaint)
        }
    }
}
