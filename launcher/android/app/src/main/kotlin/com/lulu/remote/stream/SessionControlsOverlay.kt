// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.stream

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.hypot

/**
 * UU Remote-inspired in-session control layer:
 * - Landscape: Slim 56dp vertical right-edge dock occupying the natural 20:9 letterbox
 *   black bar with 1-tap access to 操作 / 键盘 / 显示桌面 (Win+D) / 展示所有窗口 (Win+Tab),
 *   plus a top collapse handle to reclaim full width whenever desired.
 * - Portrait: Compact edge-snapping floating pill so narrow screens keep full width.
 * - Right-aligned translucent slide-out drawer with live session traffic & latency,
 *   5 quick-action tiles, clear 屏幕触控 vs 鼠标指针 mode tabs, virtual mouse toggle,
 *   and 5 grouped subpages (显示 / 安全 / 外设 / 更多 / 系统快捷操作).
 * - Inline connection-progress and retry card so transient drops never abruptly kick out.
 */
@SuppressLint("ViewConstructor")
class SessionControlsOverlay(
    context: Context,
    private val actions: Actions
) : FrameLayout(context) {

    enum class OrientationMode(val label: String) {
        AUTO("跟随旋转"),
        LANDSCAPE("锁定横屏"),
        PORTRAIT("锁定竖屏")
    }

    data class CustomShortcutItem(
        val title: String,
        val vk: Short,
        val modifiers: List<Short> = emptyList(),
        val extended: Boolean = false
    )

    data class StateSnapshot(
        val deviceName: String = "",
        val connected: Boolean = false,
        val statusText: String = "正在连接…",
        val errorText: String? = null,
        val trafficText: String = "0.0 KB",
        val muted: Boolean = false,
        val viewOnly: Boolean = false,
        val relativeTouch: Boolean = true,
        val virtualMouseVisible: Boolean = true,
        val pointerCapture: Boolean = false,
        val hardwareImeMode: Boolean = false,
        val zoomedTwoFingerScroll: Boolean = true,
        val nativeTouch: Boolean = false,
        val supportsNativeTouch: Boolean = false,
        val orientationMode: OrientationMode = OrientationMode.AUTO,
        val qualityPresetId: String = "office1080",
        val codecPreference: String = "auto",
        val connectedGamepads: Int = 0,
        val hasSavedUnlockSecret: Boolean = false,
        val showQuickUnlockBanner: Boolean = false,
        val hasHostControl: Boolean = false,
        val micActive: Boolean = false,
        val privacyActive: Boolean = false,
        val privacyDismissedByHost: Boolean = false,
        val hostCpuPercent: Int = -1,
        val hostMemUsedMb: Long = 0L,
        val hostMemTotalMb: Long = 0L,
        val hostGpuName: String = "",
        val fps: Int = 0,
        val width: Int = 0,
        val height: Int = 0,
        val rttMs: Long = -1,
        val decodeLatencyMs: Double = 0.0,
        val lossPercent: Double = 0.0,
        val codecLabel: String = "H.264",
        val customShortcuts: List<CustomShortcutItem> = emptyList()
    )

    interface Actions {
        fun onToggleKeyboard()
        fun onToggleVirtualMouse()
        fun onToggleViewOnly()
        fun onSetRelativeTouch(relative: Boolean)
        fun onTogglePointerCapture()
        fun onToggleHardwareImeMode()
        fun onToggleZoomedScrollMode()
        fun onToggleNativeTouch()
        fun onCycleOrientation()
        fun onToggleMute()
        fun onSelectQualityPreset(presetId: String)
        fun onCycleCodecPreference()
        fun onOneTapUnlock()
        fun onDismissQuickUnlockBanner()
        fun onTogglePrivacyScreen()
        fun onToggleMic()
        fun onPullClipboard()
        fun onPushClipboard()
        fun onAdaptiveResolution()
        fun onRestoreResolution()
        fun onResetZoom()
        fun onShowDesktop()
        fun onShowAllWindows()
        fun onSendTaskManager()
        fun onLockRemoteHost()
        fun onSwitchRemoteIme()
        fun onSendCtrlAltDel()
        fun onSendCustomShortcut(item: CustomShortcutItem)
        fun onEnterPiP()
        fun onRetryConnection()
        fun onRetryWithSmoothPreset()
        fun onDisconnect()
        fun onDisconnectImmediate()
        fun onRightDockInsetChanged(insetPx: Int)
    }

    private enum class IconKind {
        OPS, KEYBOARD, DESKTOP, WINDOWS,
        EXIT, ROTATE, SOUND, MUTED, EYE, PIP,
        DISPLAY, SECURITY, PERIPHERALS, MORE, SHORTCUTS
    }

    private val density = resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private fun dp(v: Float): Int = (v * density).toInt()

    private val dockWidthPx = dp(56f)
    private var dockCollapsed = false
    private var lastReportedDockInset = -1
    private var lastLandscape = false

    private val rightDock: LinearLayout
    private val dockExpandHandle: TextView
    private val portraitOrb: TextView
    private val viewOnlyPill: TextView
    private val quickUnlockPill: LinearLayout

    private val waitingCard: LinearLayout
    private val waitingText: TextView
    private val errorButtonRow: LinearLayout
    private val smoothRetryButton: TextView

    private var shield: View? = null
    private var drawerPanel: LinearLayout? = null
    private var trafficHeaderView: TextView? = null
    private var liveSublineView: TextView? = null
    private var statsTextView: TextView? = null
    private var activePage = "controls"
    private var orbPositioned = false
    private var state = StateSnapshot()

    init {
        // 1. Center connection progress / inline retry card
        waitingText = TextView(context).apply {
            text = state.statusText
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setLineSpacing(dp(3f).toFloat(), 1f)
        }
        smoothRetryButton = actionPillButton("流畅模式重连", 0xFF0F766E.toInt()) {
            actions.onRetryWithSmoothPreset()
        }
        errorButtonRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = GONE
            setPadding(0, dp(14f), 0, 0)
            addView(
                actionPillButton("重新连接", 0xFF2E7ADB.toInt()) {
                    actions.onRetryConnection()
                },
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(36f)).apply {
                    rightMargin = dp(8f)
                }
            )
            addView(
                smoothRetryButton,
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(36f)).apply {
                    rightMargin = dp(8f)
                }
            )
            addView(
                actionPillButton("返回", 0xFF334155.toInt()) {
                    actions.onDisconnectImmediate()
                },
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(36f))
            )
        }
        waitingCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(22f), dp(18f), dp(22f), dp(18f))
            background = GradientDrawable().apply {
                setColor(0xE6141922.toInt())
                cornerRadius = dp(16f).toFloat()
                setStroke(dp(1f), 0x33FFFFFF)
            }
            addView(waitingText)
            addView(errorButtonRow)
        }
        addView(
            waitingCard,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER).apply {
                leftMargin = dp(24f)
                rightMargin = dp(24f)
            }
        )

        // 2. Landscape right-edge vertical dock bar (UU style)
        rightDock = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(0xF00B0E14.toInt())
            elevation = dp(10f).toFloat()
            isClickable = true
            setPadding(dp(2f), dp(8f), dp(2f), dp(8f))
        }
        val collapseChip = TextView(context).apply {
            text = "›"
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(0x99FFFFFF.toInt())
            contentDescription = "收起右侧快捷栏"
            setOnClickListener {
                closeMenu()
                dockCollapsed = true
                updateChromeLayout()
            }
        }
        rightDock.addView(collapseChip, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(26f)))
        rightDock.addView(buildDockButton(IconKind.OPS, "操作") {
            if (drawerPanel == null) rebuildDrawer("controls") else closeMenu()
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        rightDock.addView(buildDockButton(IconKind.KEYBOARD, "键盘") {
            closeMenu()
            actions.onToggleKeyboard()
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        rightDock.addView(buildDockButton(IconKind.DESKTOP, "显示桌面") {
            closeMenu()
            actions.onShowDesktop()
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        rightDock.addView(buildDockButton(IconKind.WINDOWS, "展示所有\n窗口") {
            closeMenu()
            actions.onShowAllWindows()
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(rightDock, LayoutParams(dockWidthPx, LayoutParams.MATCH_PARENT, Gravity.END))

        // 3. Collapsed edge pull handle for landscape
        dockExpandHandle = TextView(context).apply {
            text = "‹"
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            alpha = 0.65f
            visibility = GONE
            elevation = dp(8f).toFloat()
            contentDescription = "展开右侧快捷栏"
            background = GradientDrawable().apply {
                setColor(0xCC161B24.toInt())
                cornerRadii = floatArrayOf(
                    dp(12f).toFloat(), dp(12f).toFloat(),
                    0f, 0f,
                    0f, 0f,
                    dp(12f).toFloat(), dp(12f).toFloat()
                )
                setStroke(dp(1f), 0x44FFFFFF)
            }
            setOnClickListener {
                dockCollapsed = false
                updateChromeLayout()
            }
        }
        addView(dockExpandHandle, LayoutParams(dp(22f), dp(64f), Gravity.END or Gravity.CENTER_VERTICAL))

        // 4. Portrait floating pill orb (never steals narrow portrait width)
        portraitOrb = TextView(context).apply {
            text = "操作"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            elevation = dp(8f).toFloat()
            visibility = GONE
            contentDescription = "展开强哥远程控制抽屉"
            background = GradientDrawable().apply {
                setColor(0xE02563EB.toInt())
                cornerRadius = dp(20f).toFloat()
                setStroke(dp(1.2f), 0xBBFFFFFF.toInt())
            }
        }
        installOrbDrag()
        addView(portraitOrb, LayoutParams(dp(48f), dp(40f)))

        // 5. Top-center Watch-Only pill
        viewOnlyPill = TextView(context).apply {
            text = "仅观看模式 · 点击恢复控制"
            textSize = 12f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            visibility = GONE
            setPadding(dp(14f), dp(6f), dp(14f), dp(6f))
            background = GradientDrawable().apply {
                setColor(0xCC1E293B.toInt())
                cornerRadius = dp(18f).toFloat()
                setStroke(dp(1f), 0x6693C5FD)
            }
            setOnClickListener { actions.onToggleViewOnly() }
        }
        addView(
            viewOnlyPill,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                topMargin = dp(12f)
            }
        )

        // 6. Top-center 1-tap Lock-Screen Unlock banner (safe fallback when 47995 lock status unavailable)
        quickUnlockPill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = GONE
            elevation = dp(9f).toFloat()
            setPadding(dp(14f), dp(7f), dp(8f), dp(7f))
            background = GradientDrawable().apply {
                setColor(0xE61D4ED8.toInt())
                cornerRadius = dp(20f).toFloat()
                setStroke(dp(1f), 0x88BFDBFE.toInt())
            }
            addView(TextView(context).apply {
                text = "点此一键解锁电脑"
                textSize = 12.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
                setOnClickListener {
                    actions.onDismissQuickUnlockBanner()
                    actions.onOneTapUnlock()
                }
            })
            addView(TextView(context).apply {
                text = "×"
                textSize = 15f
                gravity = Gravity.CENTER
                setTextColor(0xCCFFFFFF.toInt())
                setPadding(dp(10f), 0, dp(4f), 0)
                setOnClickListener { actions.onDismissQuickUnlockBanner() }
            })
        }
        addView(
            quickUnlockPill,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                topMargin = dp(12f)
            }
        )
    }

    private val fadeOrbRunnable = Runnable {
        if (drawerPanel == null && portraitOrb.visibility == VISIBLE) {
            portraitOrb.animate().alpha(0.45f).scaleX(0.9f).scaleY(0.9f).setDuration(240).start()
        }
    }

    fun updateState(next: StateSnapshot) {
        val prev = state
        state = next
        waitingText.text = next.errorText ?: next.statusText
        errorButtonRow.visibility = if (next.errorText != null) VISIBLE else GONE
        smoothRetryButton.visibility = if (next.qualityPresetId != "smooth720") VISIBLE else GONE
        waitingCard.visibility = if (next.connected && next.errorText == null) GONE else VISIBLE
        viewOnlyPill.visibility = if (next.connected && next.viewOnly) VISIBLE else GONE
        quickUnlockPill.visibility = if (next.connected && !next.viewOnly && next.showQuickUnlockBanner) VISIBLE else GONE
        if (next.connected && !prev.connected) {
            scheduleOrbFade()
        }

        trafficHeaderView?.text = next.trafficText
        liveSublineView?.text = buildLiveSubline()
        statsTextView?.text = buildStatsSummary()

        // Rebuild open drawer only when toggles/modes actually changed (avoid jitter during 1s stats tick)
        val uiTogglesChanged = prev.muted != next.muted ||
            prev.viewOnly != next.viewOnly ||
            prev.relativeTouch != next.relativeTouch ||
            prev.virtualMouseVisible != next.virtualMouseVisible ||
            prev.pointerCapture != next.pointerCapture ||
            prev.hardwareImeMode != next.hardwareImeMode ||
            prev.zoomedTwoFingerScroll != next.zoomedTwoFingerScroll ||
            prev.nativeTouch != next.nativeTouch ||
            prev.supportsNativeTouch != next.supportsNativeTouch ||
            prev.orientationMode != next.orientationMode ||
            prev.qualityPresetId != next.qualityPresetId ||
            prev.codecPreference != next.codecPreference ||
            prev.micActive != next.micActive ||
            prev.privacyActive != next.privacyActive ||
            prev.privacyDismissedByHost != next.privacyDismissedByHost ||
            prev.connectedGamepads != next.connectedGamepads ||
            prev.hasHostControl != next.hasHostControl
        if (drawerPanel != null && uiTogglesChanged) {
            rebuildDrawer(activePage)
        }
    }

    fun setPictureInPicture(inPiP: Boolean) {
        visibility = if (inPiP) GONE else VISIBLE
        if (inPiP) {
            closeMenu()
            reportDockInset(0)
        } else {
            updateChromeLayout()
        }
    }

    fun closeMenu(): Boolean {
        if (drawerPanel == null && shield == null) return false
        drawerPanel?.let { removeView(it) }
        shield?.let { removeView(it) }
        drawerPanel = null
        shield = null
        trafficHeaderView = null
        liveSublineView = null
        statsTextView = null
        scheduleOrbFade()
        return true
    }

    fun activeRightDockInsetPx(): Int = if (lastLandscape && !dockCollapsed && visibility == VISIBLE) dockWidthPx else 0

    private fun updateChromeLayout() {
        val isLandscape = width > height && width >= dp(520f)
        lastLandscape = isLandscape
        if (isLandscape) {
            portraitOrb.visibility = GONE
            rightDock.visibility = if (dockCollapsed) GONE else VISIBLE
            dockExpandHandle.visibility = if (dockCollapsed) VISIBLE else GONE
            reportDockInset(if (dockCollapsed) 0 else dockWidthPx)
        } else {
            rightDock.visibility = GONE
            dockExpandHandle.visibility = GONE
            portraitOrb.visibility = VISIBLE
            reportDockInset(0)
        }
    }

    private fun reportDockInset(inset: Int) {
        if (inset != lastReportedDockInset) {
            lastReportedDockInset = inset
            actions.onRightDockInsetChanged(inset)
        }
    }

    private fun wakeOrb() {
        handler.removeCallbacks(fadeOrbRunnable)
        portraitOrb.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(120).start()
    }

    private fun scheduleOrbFade() {
        handler.removeCallbacks(fadeOrbRunnable)
        if (drawerPanel == null && portraitOrb.visibility == VISIBLE) {
            handler.postDelayed(fadeOrbRunnable, 3000L)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun installOrbDrag() {
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0f
        var startY = 0f
        var moved = false
        portraitOrb.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    wakeOrb()
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = portraitOrb.x
                    startY = portraitOrb.y
                    moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!moved && hypot(dx, dy) > dp(6f)) {
                        moved = true
                        closeMenu()
                    }
                    if (moved) {
                        val margin = dp(6f).toFloat()
                        portraitOrb.x = (startX + dx).coerceIn(margin, (width - portraitOrb.width - margin).coerceAtLeast(margin))
                        portraitOrb.y = (startY + dy).coerceIn(margin, (height - portraitOrb.height - margin).coerceAtLeast(margin))
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        if (drawerPanel == null) rebuildDrawer("controls") else closeMenu()
                    } else {
                        snapOrbToNearestEdge()
                        scheduleOrbFade()
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    snapOrbToNearestEdge()
                    scheduleOrbFade()
                }
            }
            true
        }
    }

    private fun snapOrbToNearestEdge() {
        if (width <= 0) return
        val margin = dp(8f).toFloat()
        val snapRight = (portraitOrb.x + portraitOrb.width / 2f) >= width / 2f
        val targetX = if (snapRight) (width - portraitOrb.width - margin).coerceAtLeast(margin) else margin
        portraitOrb.animate().x(targetX).setDuration(180).start()
    }

    // --- UU-style Right Slide-Out Drawer -------------------------------------

    private fun rebuildDrawer(page: String) {
        closeMenu()
        wakeOrb()
        activePage = page

        val backdrop = View(context).apply {
            setBackgroundColor(0x4D000000)
            setOnClickListener { closeMenu() }
        }
        shield = backdrop
        addView(backdrop, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            elevation = dp(14f).toFloat()
            isClickable = true
            background = GradientDrawable().apply {
                setColor(0xF21D2129.toInt())
                cornerRadii = floatArrayOf(
                    dp(18f).toFloat(), dp(18f).toFloat(),
                    0f, 0f,
                    0f, 0f,
                    dp(18f).toFloat(), dp(18f).toFloat()
                )
                setStroke(dp(1f), 0x26FFFFFF)
            }
        }

        if (page == "controls") {
            buildMainDrawerHeader(panel)
        } else {
            buildSubpageHeader(panel, page)
        }

        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
        }
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8f), 0, dp(10f))
        }
        scroll.addView(body)
        panel.addView(scroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        when (page) {
            "display" -> buildDisplaySubpage(body)
            "security" -> buildSecuritySubpage(body)
            "peripherals" -> buildPeripheralsSubpage(body)
            "more" -> buildMoreSubpage(body)
            "shortcuts" -> buildShortcutsSubpage(body)
            else -> buildMainDrawerBody(body)
        }

        val rightInset = activeRightDockInsetPx()
        val availW = (width - rightInset).coerceAtLeast(dp(260f))
        val panelW = minOf(dp(316f), (availW - dp(12f)).coerceAtLeast(dp(248f)))
        drawerPanel = panel
        addView(
            panel,
            LayoutParams(panelW, LayoutParams.MATCH_PARENT, Gravity.END).apply {
                rightMargin = rightInset
            }
        )
        rightDock.bringToFront()
        dockExpandHandle.bringToFront()
        portraitOrb.bringToFront()
    }

    private fun buildMainDrawerHeader(panel: LinearLayout) {
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2f), 0, dp(2f), dp(2f))
        }
        topRow.addView(TextView(context).apply {
            text = "本次连接已使用数据流量"
            textSize = 12f
            setTextColor(0xFFB4BDCB.toInt())
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

        val trafficTv = TextView(context).apply {
            text = state.trafficText
            textSize = 12.5f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.WHITE)
        }
        trafficHeaderView = trafficTv
        topRow.addView(trafficTv)
        panel.addView(topRow)

        val subline = TextView(context).apply {
            text = buildLiveSubline()
            textSize = 11f
            setTextColor(0xFF8C97A8.toInt())
            setPadding(dp(2f), 0, dp(2f), dp(8f))
        }
        liveSublineView = subline
        panel.addView(subline)
    }

    private fun buildSubpageHeader(panel: LinearLayout, page: String) {
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(6f))
        }
        header.addView(headerChip("‹ 返回") { rebuildDrawer("controls") })
        val title = TextView(context).apply {
            text = when (page) {
                "display" -> "显示"
                "security" -> "安全"
                "peripherals" -> "外设"
                "more" -> "更多与监控"
                "shortcuts" -> "系统快捷操作"
                else -> "操作"
            }
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(dp(10f), 0, dp(6f), 0)
        }
        header.addView(title, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        header.addView(headerChip("✕") { closeMenu() })
        panel.addView(header)
    }

    private fun buildMainDrawerBody(body: LinearLayout) {
        // Row 1: 5 quick icon tiles (UU Screenshot 6 exact pattern)
        val quickRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val quickTiles = listOf(
            QuickTile(IconKind.EXIT, "退出远控", false, 0xFF3A2930.toInt()) {
                closeMenu()
                actions.onDisconnect()
            },
            QuickTile(IconKind.ROTATE, "旋转屏幕", state.orientationMode != OrientationMode.AUTO) {
                actions.onCycleOrientation()
            },
            QuickTile(if (state.muted) IconKind.MUTED else IconKind.SOUND, if (state.muted) "已静音" else "声音", !state.muted) {
                actions.onToggleMute()
            },
            QuickTile(IconKind.EYE, "仅观看", state.viewOnly) {
                actions.onToggleViewOnly()
            },
            QuickTile(IconKind.PIP, "小窗模式", false) {
                closeMenu()
                actions.onEnterPiP()
            }
        )
        for ((idx, tile) in quickTiles.withIndex()) {
            val lp = LinearLayout.LayoutParams(0, dp(66f), 1f).apply {
                if (idx > 0) leftMargin = dp(6f)
            }
            quickRow.addView(buildQuickTileView(tile), lp)
        }
        body.addView(quickRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(12f)
        })

        // High-latency / Proxy TUN diagnostic banner when RTT >= 180ms or loss >= 5%
        val advice = StreamHealthAdvisor.evaluate(state.rttMs, state.lossPercent, state.qualityPresetId)
        if (state.connected && advice.level == StreamHealthAdvisor.Level.POOR) {
            val warnCard = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                background = GradientDrawable().apply {
                    setColor(0xFF3B2A14.toInt())
                    cornerRadius = dp(12f).toFloat()
                    setStroke(dp(1f), 0x66F59E0B)
                }
            }
            warnCard.addView(TextView(context).apply {
                text = advice.headline
                textSize = 12.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(0xFFFCD34D.toInt())
            })
            warnCard.addView(TextView(context).apply {
                text = advice.detail
                textSize = 11f
                setTextColor(0xFFFDE68A.toInt())
                setPadding(0, dp(3f), 0, if (advice.suggestSmoothPreset) dp(8f) else 0)
            })
            if (advice.suggestSmoothPreset) {
                warnCard.addView(
                    actionPillButton("切换 720p 流畅防断线", 0xFFD97706.toInt()) {
                        closeMenu()
                        actions.onSelectQualityPreset("smooth720")
                    },
                    LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(32f))
                )
            }
            body.addView(warnCard, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10f)
            })
        }

        // Section label: 操作
        body.addView(TextView(context).apply {
            text = "操作"
            textSize = 12f
            setTextColor(0xFF9AA4B4.toInt())
            setPadding(dp(4f), 0, 0, dp(6f))
        })

        // Core Control Card: 屏幕触控 vs 鼠标指针 + 虚拟鼠标 + 平板触控
        val modeCard = roundedCard()
        val tabBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply {
                setColor(0xFF20252E.toInt())
                cornerRadius = dp(10f).toFloat()
            }
            setPadding(dp(3f), dp(3f), dp(3f), dp(3f))
        }
        tabBar.addView(
            buildModeTab("屏幕触控", !state.relativeTouch) {
                actions.onSetRelativeTouch(false)
            },
            LinearLayout.LayoutParams(0, dp(36f), 1f)
        )
        tabBar.addView(
            buildModeTab("鼠标指针", state.relativeTouch) {
                actions.onSetRelativeTouch(true)
            },
            LinearLayout.LayoutParams(0, dp(36f), 1f).apply { leftMargin = dp(4f) }
        )
        modeCard.addView(tabBar)

        modeCard.addView(TextView(context).apply {
            text = if (!state.relativeTouch) {
                "直接点击屏幕对应位置操作，适合点按按钮、浏览器与触屏应用。"
            } else {
                "单指滑动控制远端光标移动（类似笔记本触控板），精准点选小图标。"
            }
            textSize = 11.5f
            setTextColor(0xFF9AA4B4.toInt())
            setPadding(dp(4f), dp(8f), dp(4f), dp(10f))
        })

        modeCard.addView(hairlineDivider())
        modeCard.addView(
            buildSwitchRow(
                title = "虚拟鼠标",
                subtitle = "悬浮实体左/右键与滚轮（支持一键折叠成小白鼠）",
                checked = state.virtualMouseVisible
            ) {
                actions.onToggleVirtualMouse()
            }
        )

        if (state.supportsNativeTouch) {
            modeCard.addView(hairlineDivider())
            modeCard.addView(
                buildSwitchRow(
                    title = "平板触控模式",
                    subtitle = "支持原生多点触控，建议触屏软件与游戏开启",
                    checked = state.nativeTouch
                ) {
                    actions.onToggleNativeTouch()
                }
            )
        }

        body.addView(modeCard, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(10f)
        })

        // Grouped Navigation Card (显示 / 安全 / 外设 / 更多)
        val groupCard = roundedCard()
        groupCard.addView(buildNavRow(IconKind.DISPLAY, "显示", presetShortLabel(state.qualityPresetId)) {
            rebuildDrawer("display")
        })
        groupCard.addView(hairlineDivider())
        groupCard.addView(buildNavRow(IconKind.SECURITY, "安全", if (state.privacyActive) "防窥开" else null) {
            rebuildDrawer("security")
        })
        groupCard.addView(hairlineDivider())
        groupCard.addView(buildNavRow(IconKind.PERIPHERALS, "外设", if (state.micActive) "麦克风开" else null) {
            rebuildDrawer("peripherals")
        })
        groupCard.addView(hairlineDivider())
        groupCard.addView(buildNavRow(IconKind.MORE, "更多", if (state.fps > 0) "${state.fps}fps" else null) {
            rebuildDrawer("more")
        })
        body.addView(groupCard, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(10f)
        })

        // Standalone System Quick Actions Card (exact UU Screenshot 4 bottom card)
        val shortcutCard = roundedCard()
        shortcutCard.addView(buildNavRow(IconKind.SHORTCUTS, "系统快捷操作", null) {
            rebuildDrawer("shortcuts")
        })
        body.addView(shortcutCard, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun buildDisplaySubpage(body: LinearLayout) {
        body.addView(sectionLabel("画质清晰度（切换后自动无感重连）"))
        val presetRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val presets = listOf(
            "smooth720" to "720p",
            "office1080" to "1080p",
            "hd1440" to "1440p",
            "ultra4k" to "4K"
        )
        for ((index, pair) in presets.withIndex()) {
            val (id, label) = pair
            val lp = LinearLayout.LayoutParams(0, dp(38f), 1f).apply {
                if (index > 0) leftMargin = dp(6f)
            }
            presetRow.addView(
                buildOptionTile(label, state.qualityPresetId == id) {
                    closeMenu()
                    actions.onSelectQualityPreset(id)
                },
                lp
            )
        }
        body.addView(presetRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(10f)
        })

        val card = roundedCard()
        val codecDisplay = when (state.codecPreference) {
            "hevc" -> "H.265 / HEVC"
            "h264" -> "H.264 / AVC"
            "av1" -> "AV1"
            else -> "自动协商"
        }
        card.addView(buildActionRow(
            title = "视频编码偏好：$codecDisplay",
            subtitle = "点击切换 自动 → H.265 → H.264 → AV1（重连生效）"
        ) {
            closeMenu()
            actions.onCycleCodecPreference()
        })
        card.addView(hairlineDivider())
        card.addView(buildActionRow(
            title = "屏幕旋转：${state.orientationMode.label}",
            subtitle = "点击切换 跟随旋转 / 锁定横屏 / 锁定竖屏"
        ) {
            actions.onCycleOrientation()
        })
        card.addView(hairlineDivider())
        card.addView(buildActionRow(
            title = "重置画面缩放",
            subtitle = "将放大/平移过的画面恢复为默认居中铺满"
        ) {
            closeMenu()
            actions.onResetZoom()
        })
        card.addView(hairlineDivider())
        card.addView(buildSwitchRow(
            title = "放大后双指滚轮",
            subtitle = if (state.zoomedTwoFingerScroll) "当前：双指滚动网页 / 三指平移画面" else "当前：双指平移画面",
            checked = state.zoomedTwoFingerScroll
        ) {
            actions.onToggleZoomedScrollMode()
        })
        if (state.hasHostControl) {
            card.addView(hairlineDivider())
            card.addView(buildActionRow(
                title = "自适应当前屏幕分辨率",
                subtitle = "按手机屏幕比例调整电脑分辨率以消除黑边（断开自动恢复）"
            ) {
                closeMenu()
                actions.onAdaptiveResolution()
            })
            card.addView(hairlineDivider())
            card.addView(buildActionRow(
                title = "恢复被控端原始分辨率",
                subtitle = "立即将电脑显示器切回连接前的原始分辨率"
            ) {
                closeMenu()
                actions.onRestoreResolution()
            })
        }
        body.addView(card)
    }

    private fun buildSecuritySubpage(body: LinearLayout) {
        val card = roundedCard()
        if (state.hasHostControl) {
            val privacySub = when {
                state.privacyActive -> "已开启：被控电脑屏幕已黑屏防偷窥"
                state.privacyDismissedByHost -> "被控端已手动解除防窥屏，可重新开启"
                else -> "开启后对方显示器黑屏，保护桌面隐私"
            }
            card.addView(buildSwitchRow(
                title = "防窥屏（黑屏模式）",
                subtitle = privacySub,
                checked = state.privacyActive
            ) {
                actions.onTogglePrivacyScreen()
            })
            card.addView(hairlineDivider())
        } else {
            card.addView(buildActionRow(
                title = "防窥屏（需配置主机控制码）",
                subtitle = "在设备详情页「主机控制」填入控制码后可随时一键开关"
            ) {})
            card.addView(hairlineDivider())
        }

        card.addView(buildActionRow(
            title = if (state.hasSavedUnlockSecret) "一键锁屏解锁" else "一键锁屏解锁（未配置密码）",
            subtitle = if (state.hasSavedUnlockSecret) {
                "使用 Android Keystore 加密保存的密码自动唤醒并登录"
            } else {
                "可在设备详情页「更多 → 锁屏密码」中加密保存"
            }
        ) {
            closeMenu()
            actions.onOneTapUnlock()
        })
        card.addView(hairlineDivider())
        card.addView(buildActionRow(
            title = "立即锁屏电脑（Win + L）",
            subtitle = "发送系统锁屏快捷键，离开工位更安心"
        ) {
            closeMenu()
            actions.onLockRemoteHost()
        })
        body.addView(card)
    }

    private fun buildPeripheralsSubpage(body: LinearLayout) {
        val card = roundedCard()
        if (state.hasHostControl) {
            card.addView(buildSwitchRow(
                title = "麦克风直连",
                subtitle = if (state.micActive) "正在实时推送手机麦克风到电脑" else "将手机麦克风低延迟传至电脑（会议/语音）",
                checked = state.micActive
            ) {
                actions.onToggleMic()
            })
            card.addView(hairlineDivider())
        }
        card.addView(buildSwitchRow(
            title = "外接鼠标指针捕获",
            subtitle = "连接蓝牙/USB 鼠标时隐藏双光标、支持无边界 3D 视角移动",
            checked = state.pointerCapture
        ) {
            actions.onTogglePointerCapture()
        })
        card.addView(hairlineDivider())
        card.addView(buildSwitchRow(
            title = "蓝牙键盘硬件直通",
            subtitle = if (!state.hardwareImeMode) "当前：硬件直通（不吞键、支持 WASD 与快捷键）" else "当前：手机本地中文输入法组词",
            checked = !state.hardwareImeMode
        ) {
            actions.onToggleHardwareImeMode()
        })
        card.addView(hairlineDivider())
        card.addView(buildActionRow(
            title = if (state.connectedGamepads > 0) "物理手柄已连接（${state.connectedGamepads} 个）" else "物理手柄直通（待接入）",
            subtitle = "接入 Xbox / PlayStation 蓝牙或 USB 手柄后自动直通映射"
        ) {})
        body.addView(card)
    }

    private fun buildMoreSubpage(body: LinearLayout) {
        if (state.hasHostControl) {
            val clipCard = roundedCard()
            clipCard.addView(buildActionRow(
                title = "拉取电脑剪贴板到手机",
                subtitle = "将对方电脑刚刚复制的文字同步到本机"
            ) {
                closeMenu()
                actions.onPullClipboard()
            })
            clipCard.addView(hairlineDivider())
            clipCard.addView(buildActionRow(
                title = "推送手机剪贴板到电脑",
                subtitle = "把手机刚复制的文本直接写入对方电脑剪贴板"
            ) {
                closeMenu()
                actions.onPushClipboard()
            })
            body.addView(clipCard, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10f)
            })
        }

        body.addView(sectionLabel("实时网络与性能监控"))
        val statsCard = roundedCard()
        val tv = TextView(context).apply {
            text = buildStatsSummary()
            textSize = 12.5f
            typeface = Typeface.MONOSPACE
            setLineSpacing(dp(4f).toFloat(), 1f)
            setTextColor(0xFFE2E8F0.toInt())
        }
        statsTextView = tv
        statsCard.addView(tv)
        body.addView(statsCard)
    }

    private fun buildShortcutsSubpage(body: LinearLayout) {
        body.addView(sectionLabel("Windows 系统常用"))
        val builtIn = listOf(
            "显示桌面\nWin+D" to { closeMenu(); actions.onShowDesktop() },
            "所有窗口\nWin+Tab" to { closeMenu(); actions.onShowAllWindows() },
            "任务管理\nCtrl+Shift+Esc" to { closeMenu(); actions.onSendTaskManager() },
            "锁屏\nWin+L" to { closeMenu(); actions.onLockRemoteHost() },
            "切输入法\nWin+Space" to { closeMenu(); actions.onSwitchRemoteIme() },
            "安全界面\nCtrl+Alt+Del" to { closeMenu(); actions.onSendCtrlAltDel() }
        )
        addShortcutGrid(body, builtIn)

        if (state.customShortcuts.isNotEmpty()) {
            body.addView(sectionLabel("我的自定义快捷键"))
            val customPairs = state.customShortcuts.map { item ->
                item.title to {
                    closeMenu()
                    actions.onSendCustomShortcut(item)
                }
            }
            addShortcutGrid(body, customPairs)
        }
    }

    private fun addShortcutGrid(body: LinearLayout, items: List<Pair<String, () -> Unit>>) {
        var idx = 0
        while (idx < items.size) {
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for (col in 0 until 2) {
                val lp = LinearLayout.LayoutParams(0, dp(48f), 1f).apply {
                    if (col > 0) leftMargin = dp(8f)
                }
                if (idx < items.size) {
                    val (label, action) = items[idx++]
                    row.addView(buildOptionTile(label, false, action), lp)
                } else {
                    row.addView(View(context), lp)
                }
            }
            body.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8f)
            })
        }
    }

    private fun buildLiveSubline(): String {
        val name = state.deviceName.ifEmpty { "强哥远程" }
        val rtt = if (state.rttMs >= 0) "${state.rttMs}ms" else "—"
        val fps = if (state.fps > 0) "${state.fps} FPS" else "—"
        return "$name · 延迟 $rtt · $fps"
    }

    private fun buildStatsSummary(): String {
        val rtt = if (state.rttMs >= 0) "${state.rttMs} ms" else "—"
        val dec = if (state.decodeLatencyMs > 0.0) String.format("%.1f ms", state.decodeLatencyMs) else "—"
        val loss = String.format("%.2f%%", state.lossPercent)
        val base = """
            本次流量：${state.trafficText}
            画面尺寸：${state.width} × ${state.height}
            渲染帧率：${state.fps} FPS
            视频编码：${state.codecLabel}
            网络延迟：$rtt
            解码耗时：$dec
            视频丢包：$loss
        """.trimIndent()
        if (!state.hasHostControl || state.hostMemTotalMb <= 0L) return base
        val cpuText = if (state.hostCpuPercent >= 0) "${state.hostCpuPercent}%" else "—"
        val memUsedGb = String.format("%.1f", state.hostMemUsedMb / 1024.0)
        val memTotalGb = String.format("%.1f", state.hostMemTotalMb / 1024.0)
        val gpuLine = if (state.hostGpuName.isNotEmpty()) "\n被控显卡：${state.hostGpuName}" else ""
        return "$base\n\n主机 CPU：$cpuText\n主机内存：$memUsedGb / $memTotalGb GB$gpuLine"
    }

    private fun presetShortLabel(id: String): String = when (id) {
        "smooth720" -> "720p"
        "office1080" -> "1080p"
        "hd1440" -> "1440p"
        "ultra4k" -> "4K"
        else -> "1080p"
    }

    // --- UI primitives -------------------------------------------------------

    private data class QuickTile(
        val icon: IconKind,
        val label: String,
        val active: Boolean,
        val customBg: Int? = null,
        val onClick: () -> Unit
    )

    private fun buildDockButton(icon: IconKind, label: String, onClick: () -> Unit): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(2f), dp(6f), dp(2f), dp(6f))
            addView(
                GlyphIconView(context, icon, 0xFFE5EAF2.toInt()),
                LinearLayout.LayoutParams(dp(22f), dp(22f))
            )
            addView(
                TextView(context).apply {
                    text = label
                    textSize = 10f
                    gravity = Gravity.CENTER
                    maxLines = 2
                    setTextColor(0xFFD2DAE6.toInt())
                    setPadding(0, dp(4f), 0, 0)
                },
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
            )
            setOnClickListener { onClick() }
        }

    private fun buildQuickTileView(tile: QuickTile): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(2f), dp(8f), dp(2f), dp(8f))
            background = GradientDrawable().apply {
                setColor(
                    when {
                        tile.active -> 0xFF2B7FFF.toInt()
                        tile.customBg != null -> tile.customBg
                        else -> 0xFF2B313C.toInt()
                    }
                )
                cornerRadius = dp(12f).toFloat()
            }
            addView(
                GlyphIconView(context, tile.icon, Color.WHITE),
                LinearLayout.LayoutParams(dp(20f), dp(20f))
            )
            addView(
                TextView(context).apply {
                    text = tile.label
                    textSize = 10.5f
                    gravity = Gravity.CENTER
                    maxLines = 1
                    setTextColor(Color.WHITE)
                    setPadding(0, dp(5f), 0, 0)
                },
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
            )
            setOnClickListener { tile.onClick() }
        }

    private fun buildModeTab(label: String, selected: Boolean, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            textSize = 13f
            typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            gravity = Gravity.CENTER
            setTextColor(if (selected) Color.WHITE else 0xFF9AA4B4.toInt())
            background = GradientDrawable().apply {
                setColor(if (selected) 0xFF2B7FFF.toInt() else Color.TRANSPARENT)
                cornerRadius = dp(8f).toFloat()
            }
            setOnClickListener { onClick() }
        }

    private fun buildSwitchRow(
        title: String,
        subtitle: String,
        checked: Boolean,
        onToggle: () -> Unit
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(2f), dp(10f), dp(2f), dp(10f))
        val textCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        textCol.addView(TextView(context).apply {
            text = title
            textSize = 14f
            setTextColor(Color.WHITE)
        })
        textCol.addView(TextView(context).apply {
            text = subtitle
            textSize = 11f
            setTextColor(0xFF94A0B4.toInt())
            setPadding(0, dp(2f), dp(8f), 0)
        })
        addView(textCol, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(buildPillSwitch(checked), LinearLayout.LayoutParams(dp(44f), dp(24f)))
        setOnClickListener { onToggle() }
    }

    private fun buildPillSwitch(checked: Boolean): FrameLayout = FrameLayout(context).apply {
        background = GradientDrawable().apply {
            setColor(if (checked) 0xFF2B7FFF.toInt() else 0xFF475162.toInt())
            cornerRadius = dp(12f).toFloat()
        }
        val knob = View(context).apply {
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = dp(10f).toFloat()
            }
        }
        addView(
            knob,
            FrameLayout.LayoutParams(
                dp(18f),
                dp(18f),
                Gravity.CENTER_VERTICAL or (if (checked) Gravity.END else Gravity.START)
            ).apply {
                leftMargin = dp(3f)
                rightMargin = dp(3f)
            }
        )
    }

    private fun buildNavRow(
        icon: IconKind,
        title: String,
        badge: String?,
        onClick: () -> Unit
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(2f), dp(12f), dp(2f), dp(12f))
        addView(
            GlyphIconView(context, icon, 0xFFD2DAE6.toInt()),
            LinearLayout.LayoutParams(dp(19f), dp(19f)).apply { rightMargin = dp(10f) }
        )
        addView(TextView(context).apply {
            text = title
            textSize = 14f
            setTextColor(Color.WHITE)
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        if (!badge.isNullOrEmpty()) {
            addView(TextView(context).apply {
                text = badge
                textSize = 11.5f
                setTextColor(0xFF8FB8FF.toInt())
                setPadding(0, 0, dp(6f), 0)
            })
        }
        addView(TextView(context).apply {
            text = "›"
            textSize = 17f
            setTextColor(0xFF8A94A6.toInt())
        })
        setOnClickListener { onClick() }
    }

    private fun buildActionRow(title: String, subtitle: String, onClick: () -> Unit): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2f), dp(10f), dp(2f), dp(10f))
            addView(TextView(context).apply {
                text = title
                textSize = 13.5f
                setTextColor(Color.WHITE)
            })
            addView(TextView(context).apply {
                text = subtitle
                textSize = 11.5f
                setTextColor(0xFF94A0B4.toInt())
                setPadding(0, dp(2f), 0, 0)
            })
            setOnClickListener { onClick() }
        }

    private fun buildOptionTile(label: String, active: Boolean, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            textSize = 11.5f
            gravity = Gravity.CENTER
            maxLines = 2
            setPadding(dp(6f), dp(4f), dp(6f), dp(4f))
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(if (active) 0xFF2B7FFF.toInt() else 0xFF2A313E.toInt())
                cornerRadius = dp(10f).toFloat()
            }
            setOnClickListener { onClick() }
        }

    private fun roundedCard(): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12f), dp(4f), dp(12f), dp(4f))
        background = GradientDrawable().apply {
            setColor(0xFF282E38.toInt())
            cornerRadius = dp(14f).toFloat()
        }
    }

    private fun hairlineDivider(): View = View(context).apply {
        setBackgroundColor(0x1AFFFFFF)
        layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, maxOf(1, dp(0.75f)))
    }

    private fun sectionLabel(text: String): TextView = TextView(context).apply {
        this.text = text
        textSize = 12f
        setTextColor(0xFF9AA4B4.toInt())
        setPadding(dp(4f), dp(4f), 0, dp(6f))
    }

    private fun headerChip(label: String, onClick: () -> Unit): TextView = TextView(context).apply {
        text = label
        textSize = 12f
        setTextColor(Color.WHITE)
        setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
        background = GradientDrawable().apply {
            setColor(0xFF2B3240.toInt())
            cornerRadius = dp(8f).toFloat()
        }
        setOnClickListener { onClick() }
    }

    private fun actionPillButton(label: String, bgColor: Int, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(dp(16f), 0, dp(16f), 0)
            background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = dp(18f).toFloat()
            }
            setOnClickListener { onClick() }
        }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val w = right - left
        val h = bottom - top
        if (w <= 0 || h <= 0) return

        val shouldLandscape = w > h && w >= dp(520f)
        if (shouldLandscape != lastLandscape || lastReportedDockInset < 0) {
            post { updateChromeLayout() }
        }

        if (!orbPositioned) {
            portraitOrb.x = (w - portraitOrb.width - dp(10f)).coerceAtLeast(dp(8f)).toFloat()
            portraitOrb.y = dp(24f).toFloat()
            orbPositioned = true
        } else {
            val margin = dp(6f).toFloat()
            portraitOrb.x = portraitOrb.x.coerceIn(margin, (w - portraitOrb.width - margin).coerceAtLeast(margin))
            portraitOrb.y = portraitOrb.y.coerceIn(margin, (h - portraitOrb.height - margin).coerceAtLeast(margin))
        }
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(fadeOrbRunnable)
        super.onDetachedFromWindow()
    }

    /** Crisp geometric vector icons painted directly on Canvas so OEM fonts never break glyphs. */
    private class GlyphIconView(
        context: Context,
        private val kind: IconKind,
        tintColor: Int
    ) : View(context) {
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tintColor
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tintColor
            style = Paint.Style.FILL
        }
        private val rect = RectF()

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val sw = (minOf(w, h) * 0.085f).coerceAtLeast(1.6f)
            strokePaint.strokeWidth = sw
            val pad = sw * 1.4f

            when (kind) {
                IconKind.OPS -> {
                    // Two stacked pill toggle bars (UU 操作 icon)
                    rect.set(pad, h * 0.18f, w - pad, h * 0.44f)
                    canvas.drawRoundRect(rect, h * 0.13f, h * 0.13f, strokePaint)
                    canvas.drawCircle(w * 0.68f, h * 0.31f, sw * 1.15f, fillPaint)
                    rect.set(pad, h * 0.56f, w - pad, h * 0.82f)
                    canvas.drawRoundRect(rect, h * 0.13f, h * 0.13f, strokePaint)
                    canvas.drawCircle(w * 0.34f, h * 0.69f, sw * 1.15f, fillPaint)
                }
                IconKind.KEYBOARD -> {
                    rect.set(pad, h * 0.22f, w - pad, h * 0.78f)
                    canvas.drawRoundRect(rect, sw * 1.5f, sw * 1.5f, strokePaint)
                    for (i in 0..3) {
                        val cx = w * (0.25f + i * 0.165f)
                        canvas.drawCircle(cx, h * 0.42f, sw * 0.65f, fillPaint)
                    }
                    canvas.drawLine(w * 0.30f, h * 0.62f, w * 0.70f, h * 0.62f, strokePaint)
                }
                IconKind.DESKTOP -> {
                    rect.set(pad, h * 0.16f, w - pad, h * 0.74f)
                    canvas.drawRoundRect(rect, sw * 1.4f, sw * 1.4f, strokePaint)
                    canvas.drawLine(w * 0.24f, h * 0.58f, w * 0.76f, h * 0.58f, strokePaint)
                    canvas.drawLine(w * 0.34f, h * 0.86f, w * 0.66f, h * 0.86f, strokePaint)
                    canvas.drawLine(w * 0.50f, h * 0.74f, w * 0.50f, h * 0.86f, strokePaint)
                }
                IconKind.WINDOWS -> {
                    val gap = sw * 1.2f
                    val midY = h * 0.54f
                    rect.set(pad, pad, w * 0.5f - gap * 0.5f, midY - gap * 0.5f)
                    canvas.drawRoundRect(rect, sw, sw, strokePaint)
                    rect.set(w * 0.5f + gap * 0.5f, pad, w - pad, midY - gap * 0.5f)
                    canvas.drawRoundRect(rect, sw, sw, strokePaint)
                    rect.set(pad, midY + gap * 0.5f, w - pad, h - pad)
                    canvas.drawRoundRect(rect, sw, sw, strokePaint)
                }
                IconKind.EXIT -> {
                    rect.set(pad, pad, w * 0.62f, h - pad)
                    canvas.drawRoundRect(rect, sw, sw, strokePaint)
                    canvas.drawLine(w * 0.44f, h * 0.5f, w - pad, h * 0.5f, strokePaint)
                    canvas.drawLine(w * 0.72f, h * 0.30f, w - pad, h * 0.5f, strokePaint)
                    canvas.drawLine(w * 0.72f, h * 0.70f, w - pad, h * 0.5f, strokePaint)
                }
                IconKind.ROTATE -> {
                    rect.set(pad * 1.2f, pad * 1.2f, w - pad * 1.2f, h - pad * 1.2f)
                    canvas.drawArc(rect, -35f, 265f, false, strokePaint)
                    canvas.drawLine(w * 0.74f, h * 0.16f, w * 0.82f, h * 0.36f, strokePaint)
                    canvas.drawLine(w * 0.82f, h * 0.36f, w * 0.62f, h * 0.36f, strokePaint)
                }
                IconKind.SOUND, IconKind.MUTED -> {
                    val path = Path().apply {
                        moveTo(w * 0.18f, h * 0.38f)
                        lineTo(w * 0.36f, h * 0.38f)
                        lineTo(w * 0.56f, h * 0.20f)
                        lineTo(w * 0.56f, h * 0.80f)
                        lineTo(w * 0.36f, h * 0.62f)
                        lineTo(w * 0.18f, h * 0.62f)
                        close()
                    }
                    canvas.drawPath(path, strokePaint)
                    if (kind == IconKind.SOUND) {
                        rect.set(w * 0.48f, h * 0.30f, w * 0.78f, h * 0.70f)
                        canvas.drawArc(rect, -45f, 90f, false, strokePaint)
                    } else {
                        canvas.drawLine(w * 0.66f, h * 0.36f, w * 0.86f, h * 0.64f, strokePaint)
                        canvas.drawLine(w * 0.86f, h * 0.36f, w * 0.66f, h * 0.64f, strokePaint)
                    }
                }
                IconKind.EYE -> {
                    val path = Path().apply {
                        moveTo(pad, h * 0.5f)
                        quadTo(w * 0.5f, h * 0.12f, w - pad, h * 0.5f)
                        quadTo(w * 0.5f, h * 0.88f, pad, h * 0.5f)
                    }
                    canvas.drawPath(path, strokePaint)
                    canvas.drawCircle(w * 0.5f, h * 0.5f, minOf(w, h) * 0.14f, fillPaint)
                }
                IconKind.PIP -> {
                    rect.set(pad, h * 0.18f, w - pad, h * 0.82f)
                    canvas.drawRoundRect(rect, sw * 1.2f, sw * 1.2f, strokePaint)
                    rect.set(w * 0.48f, h * 0.46f, w - pad * 1.8f, h * 0.74f)
                    canvas.drawRoundRect(rect, sw * 0.8f, sw * 0.8f, fillPaint)
                }
                IconKind.DISPLAY -> {
                    rect.set(pad, h * 0.18f, w - pad, h * 0.72f)
                    canvas.drawRoundRect(rect, sw * 1.3f, sw * 1.3f, strokePaint)
                    canvas.drawLine(w * 0.34f, h * 0.84f, w * 0.66f, h * 0.84f, strokePaint)
                }
                IconKind.SECURITY -> {
                    val path = Path().apply {
                        moveTo(w * 0.5f, pad)
                        lineTo(w - pad * 1.2f, h * 0.26f)
                        lineTo(w - pad * 1.2f, h * 0.54f)
                        quadTo(w * 0.5f, h - pad, w * 0.5f, h - pad)
                        quadTo(w * 0.5f, h - pad, pad * 1.2f, h * 0.54f)
                        lineTo(pad * 1.2f, h * 0.26f)
                        close()
                    }
                    canvas.drawPath(path, strokePaint)
                }
                IconKind.PERIPHERALS -> {
                    canvas.drawLine(w * 0.5f, pad * 1.2f, w * 0.5f, h - pad * 1.2f, strokePaint)
                    canvas.drawLine(w * 0.5f, h * 0.58f, w * 0.26f, h * 0.38f, strokePaint)
                    canvas.drawLine(w * 0.5f, h * 0.48f, w * 0.74f, h * 0.32f, strokePaint)
                    canvas.drawCircle(w * 0.5f, h * 0.82f, sw * 1.3f, fillPaint)
                    canvas.drawCircle(w * 0.26f, h * 0.36f, sw * 1.0f, fillPaint)
                    canvas.drawCircle(w * 0.74f, h * 0.30f, sw * 1.0f, fillPaint)
                }
                IconKind.MORE -> {
                    val r = minOf(w, h) * 0.14f
                    canvas.drawCircle(w * 0.32f, h * 0.32f, r, strokePaint)
                    canvas.drawCircle(w * 0.68f, h * 0.32f, r, strokePaint)
                    canvas.drawCircle(w * 0.32f, h * 0.68f, r, strokePaint)
                    canvas.drawCircle(w * 0.68f, h * 0.68f, r, strokePaint)
                }
                IconKind.SHORTCUTS -> {
                    val gap = sw * 1.4f
                    rect.set(pad, pad, w * 0.5f - gap * 0.5f, h * 0.5f - gap * 0.5f)
                    canvas.drawRoundRect(rect, sw * 0.7f, sw * 0.7f, fillPaint)
                    rect.set(w * 0.5f + gap * 0.5f, pad, w - pad, h * 0.5f - gap * 0.5f)
                    canvas.drawRoundRect(rect, sw * 0.7f, sw * 0.7f, fillPaint)
                    rect.set(pad, h * 0.5f + gap * 0.5f, w * 0.5f - gap * 0.5f, h - pad)
                    canvas.drawRoundRect(rect, sw * 0.7f, sw * 0.7f, fillPaint)
                    rect.set(w * 0.5f + gap * 0.5f, h * 0.5f + gap * 0.5f, w - pad, h - pad)
                    canvas.drawRoundRect(rect, sw * 0.7f, sw * 0.7f, fillPaint)
                }
            }
        }
    }
}
