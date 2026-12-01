// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.stream

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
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
 * Floating control orb + adaptive grid overlay inspired by CrossDesk's
 * SessionControls with BUG-11 improvements:
 * - Orb automatically snaps to left/right screen edge on release and fades to
 *   translucent pill after 3s idle so it never obstructs remote work.
 * - Provides 3 clean subpages: Controls, Display/Input Preferences, Network Stats.
 * - Includes in-session orientation lock toggle (Auto / Landscape / Portrait),
 *   hardware keyboard mode toggle (Direct / Local IME), zoomed scroll mode toggle,
 *   pointer capture toggle, virtual mouse toggle, PiP, and Ctrl+Alt+Del.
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

    data class StateSnapshot(
        val deviceName: String = "",
        val connected: Boolean = false,
        val statusText: String = "正在连接…",
        val muted: Boolean = false,
        val viewOnly: Boolean = false,
        val relativeTouch: Boolean = true,
        val virtualMouseVisible: Boolean = false,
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
        val codecLabel: String = "H.264"
    )

    interface Actions {
        fun onToggleKeyboard()
        fun onToggleVirtualMouse()
        fun onToggleViewOnly()
        fun onToggleRelativeTouch()
        fun onTogglePointerCapture()
        fun onToggleHardwareImeMode()
        fun onToggleZoomedScrollMode()
        fun onToggleNativeTouch()
        fun onCycleOrientation()
        fun onToggleMute()
        fun onSelectQualityPreset(presetId: String)
        fun onCycleCodecPreference()
        fun onOneTapUnlock()
        fun onTogglePrivacyScreen()
        fun onToggleMic()
        fun onPullClipboard()
        fun onPushClipboard()
        fun onAdaptiveResolution()
        fun onRestoreResolution()
        fun onResetZoom()
        fun onSendCtrlAltDel()
        fun onEnterPiP()
        fun onDisconnect()
    }

    private val density = resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private fun dp(v: Float): Int = (v * density).toInt()

    private val orb: TextView
    private val viewOnlyPill: TextView
    private val waitingCard: LinearLayout
    private val waitingText: TextView
    private var shield: View? = null
    private var menuPanel: LinearLayout? = null
    private var statsTextView: TextView? = null
    private var activePage = "controls"
    private var orbPositioned = false
    private var state = StateSnapshot()

    init {
        // Center loading card shown before first frame
        waitingText = TextView(context).apply {
            text = state.statusText
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        waitingCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(22f), dp(16f), dp(22f), dp(16f))
            background = GradientDrawable().apply {
                setColor(0xCC161B22.toInt())
                cornerRadius = dp(16f).toFloat()
                setStroke(dp(1f), 0x33FFFFFF)
            }
            addView(waitingText)
        }
        addView(waitingCard, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        // Floating edge-snapping orb (BUG-11 fix)
        orb = TextView(context).apply {
            text = "强"
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            elevation = dp(8f).toFloat()
            contentDescription = "展开强哥远程控制菜单"
            background = GradientDrawable().apply {
                setColor(0xFF2E7ADB.toInt())
                cornerRadius = dp(24f).toFloat()
                setStroke(dp(1.5f), 0xBBFFFFFF.toInt())
            }
        }
        installOrbDrag()
        addView(orb, LayoutParams(dp(48f), dp(48f)))

        // Top-center subtle Watch-Only pill (M3.2)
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
    }

    private val fadeOrbRunnable = Runnable {
        if (menuPanel == null) {
            orb.animate().alpha(0.42f).scaleX(0.88f).scaleY(0.88f).setDuration(240).start()
        }
    }

    fun updateState(next: StateSnapshot) {
        val wasConnected = state.connected
        state = next
        waitingText.text = next.statusText
        waitingCard.visibility = if (next.connected) GONE else VISIBLE
        viewOnlyPill.visibility = if (next.connected && next.viewOnly) VISIBLE else GONE
        if (next.connected && !wasConnected) {
            scheduleOrbFade()
        }
        statsTextView?.text = buildStatsSummary()
        if (menuPanel != null && activePage == "controls") {
            rebuildMenu(activePage)
        }
    }

    fun setPictureInPicture(inPiP: Boolean) {
        visibility = if (inPiP) GONE else VISIBLE
        if (inPiP) closeMenu()
    }

    fun closeMenu(): Boolean {
        if (menuPanel == null && shield == null) return false
        menuPanel?.let { removeView(it) }
        shield?.let { removeView(it) }
        menuPanel = null
        shield = null
        statsTextView = null
        scheduleOrbFade()
        return true
    }

    private fun wakeOrb() {
        handler.removeCallbacks(fadeOrbRunnable)
        orb.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(120).start()
    }

    private fun scheduleOrbFade() {
        handler.removeCallbacks(fadeOrbRunnable)
        if (menuPanel == null) {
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
        orb.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    wakeOrb()
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = orb.x
                    startY = orb.y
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
                        orb.x = (startX + dx).coerceIn(margin, (width - orb.width - margin).coerceAtLeast(margin))
                        orb.y = (startY + dy).coerceIn(margin, (height - orb.height - margin).coerceAtLeast(margin))
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        if (menuPanel == null) rebuildMenu("controls") else closeMenu()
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
        val snapRight = (orb.x + orb.width / 2f) >= width / 2f
        val targetX = if (snapRight) (width - orb.width - margin).coerceAtLeast(margin) else margin
        orb.animate().x(targetX).setDuration(180).start()
    }

    private fun rebuildMenu(page: String) {
        closeMenu()
        wakeOrb()
        activePage = page

        val backdrop = View(context).apply {
            setBackgroundColor(0x44000000)
            setOnClickListener { closeMenu() }
        }
        shield = backdrop
        addView(backdrop, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(14f), dp(14f), dp(14f))
            elevation = dp(12f).toFloat()
            isClickable = true
            background = GradientDrawable().apply {
                setColor(0xF51A202C.toInt())
                cornerRadius = dp(18f).toFloat()
                setStroke(dp(1f), 0x33FFFFFF)
            }
        }

        // Header bar
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        if (page != "controls") {
            header.addView(headerChip("‹ 返回") { rebuildMenu("controls") })
        }
        val title = TextView(context).apply {
            text = when (page) {
                "network" -> "网络与性能"
                "input" -> "输入与画面"
                else -> "● ${state.deviceName.ifEmpty { "强哥远程" }}"
            }
            textSize = 14f
            setTextColor(Color.WHITE)
            setPadding(dp(6f), 0, dp(6f), 0)
        }
        header.addView(title, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        header.addView(headerChip("✕") { closeMenu() })
        panel.addView(header)

        val scroll = ScrollView(context)
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10f), 0, dp(10f))
        }
        scroll.addView(body)
        panel.addView(scroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        when (page) {
            "network" -> buildNetworkPage(body)
            "input" -> buildInputPage(body)
            else -> buildControlsGrid(body)
        }

        // Bottom Disconnect action
        val disconnect = TextView(context).apply {
            text = "断开连接"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(0xFFD92D20.toInt())
                cornerRadius = dp(10f).toFloat()
            }
            setOnClickListener {
                closeMenu()
                actions.onDisconnect()
            }
        }
        panel.addView(disconnect, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(38f)))

        val panelW = minOf(dp(340f), (width - dp(24f)).coerceAtLeast(dp(260f)))
        val panelH = minOf(dp(390f), (height - dp(24f)).coerceAtLeast(dp(220f)))
        menuPanel = panel
        addView(panel, LayoutParams(panelW, panelH, Gravity.CENTER))
        orb.bringToFront()
    }

    private fun buildControlsGrid(body: LinearLayout) {
        val tiles = mutableListOf(
            Tile("键盘", false) { closeMenu(); actions.onToggleKeyboard() },
            Tile(if (state.virtualMouseVisible) "隐藏虚拟鼠" else "虚拟鼠标", state.virtualMouseVisible) {
                closeMenu(); actions.onToggleVirtualMouse()
            },
            Tile(if (state.viewOnly) "观看模式·开" else "观看模式", state.viewOnly) {
                actions.onToggleViewOnly()
            },
            Tile(if (state.relativeTouch) "触控板模式" else "直接点触", !state.relativeTouch) {
                actions.onToggleRelativeTouch()
            },
            Tile(if (state.pointerCapture) "指针已捕获" else "指针捕获", state.pointerCapture) {
                actions.onTogglePointerCapture()
            },
            Tile(state.orientationMode.label, state.orientationMode != OrientationMode.AUTO) {
                actions.onCycleOrientation()
            },
            Tile(if (state.muted) "已静音" else "远端声音", !state.muted) {
                actions.onToggleMute()
            },
            Tile("画质与输入", false) { rebuildMenu("input") },
            Tile("网络状态", false) { rebuildMenu("network") },
            Tile("重置缩放", false) { closeMenu(); actions.onResetZoom() },
            Tile("画中画", false) { closeMenu(); actions.onEnterPiP() },
            Tile("Ctrl+Alt+Del", false) { closeMenu(); actions.onSendCtrlAltDel() }
        )
        if (state.hasHostControl) {
            val privacyLabel = when {
                state.privacyActive -> "防窥屏·开"
                state.privacyDismissedByHost -> "防窥已解除"
                else -> "防窥屏"
            }
            tiles.add(
                Tile(privacyLabel, state.privacyActive) {
                    actions.onTogglePrivacyScreen()
                }
            )
            tiles.add(
                Tile(if (state.micActive) "麦克风·开" else "麦克风直连", state.micActive) {
                    actions.onToggleMic()
                }
            )
            tiles.add(
                Tile("拉剪贴板", false) {
                    closeMenu()
                    actions.onPullClipboard()
                }
            )
            tiles.add(
                Tile("推剪贴板", false) {
                    closeMenu()
                    actions.onPushClipboard()
                }
            )
        }
        if (state.hasSavedUnlockSecret) {
            tiles.add(
                Tile("一键解锁", false) {
                    closeMenu()
                    actions.onOneTapUnlock()
                }
            )
        }
        if (state.supportsNativeTouch) {
            tiles.add(
                Tile(if (state.nativeTouch) "原生触控·开" else "原生触控", state.nativeTouch) {
                    actions.onToggleNativeTouch()
                }
            )
        }

        val cols = if (width > height && width >= dp(520f)) 4 else 3
        var idx = 0
        while (idx < tiles.size) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            for (c in 0 until cols) {
                val lp = LinearLayout.LayoutParams(0, dp(52f), 1f).apply {
                    if (c > 0) leftMargin = dp(6f)
                }
                if (idx < tiles.size) {
                    val t = tiles[idx++]
                    row.addView(buildTileView(t), lp)
                } else {
                    row.addView(View(context), lp)
                }
            }
            body.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6f)
            })
        }
    }

    private fun buildInputPage(body: LinearLayout) {
        // Clarity preset hot-switch row (M3.1)
        body.addView(TextView(context).apply {
            text = "清晰度切换（切换后自动无感重连）"
            textSize = 12f
            setTextColor(0xFFB0BCCF.toInt())
            setPadding(0, 0, 0, dp(6f))
        })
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
                if (index > 0) leftMargin = dp(5f)
            }
            presetRow.addView(
                buildTileView(Tile(label, state.qualityPresetId == id) {
                    closeMenu()
                    actions.onSelectQualityPreset(id)
                }),
                lp
            )
        }
        body.addView(presetRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(8f)
        })

        val codecDisplay = when (state.codecPreference) {
            "hevc" -> "H.265 / HEVC"
            "h264" -> "H.264 / AVC"
            "av1" -> "AV1"
            else -> "自动协商"
        }
        body.addView(buildToggleRow(
            title = "视频编码器偏好：$codecDisplay",
            subtitle = "点击切换 自动 → H.265 → H.264 → AV1（重连生效）",
            active = state.codecPreference != "auto"
        ) {
            closeMenu()
            actions.onCycleCodecPreference()
        })

        body.addView(buildToggleRow(
            title = "蓝牙/外设键盘模式",
            subtitle = if (state.hardwareImeMode)
                "当前：本地中文输入法组词（适合打汉字）"
            else
                "当前：硬件直通（不吞字母、支持 WASD 与快捷键）",
            active = !state.hardwareImeMode
        ) {
            actions.onToggleHardwareImeMode()
            rebuildMenu("input")
        })

        body.addView(buildToggleRow(
            title = "放大画面后的手势分工",
            subtitle = if (state.zoomedTwoFingerScroll)
                "当前：双指滚网页 / 三指平移画面"
            else
                "当前：双指平移画面（适合单手浏览）",
            active = state.zoomedTwoFingerScroll
        ) {
            actions.onToggleZoomedScrollMode()
            rebuildMenu("input")
        })

        if (state.hasHostControl) {
            body.addView(buildToggleRow(
                title = "自适应当前屏幕分辨率",
                subtitle = "按本机屏幕比例自动调整被控端分辨率以消除黑边（断开自动还原）",
                active = false
            ) {
                closeMenu()
                actions.onAdaptiveResolution()
            })
            body.addView(buildToggleRow(
                title = "恢复被控端原始分辨率",
                subtitle = "立即将对方显示器切回连接前的分辨率",
                active = false
            ) {
                closeMenu()
                actions.onRestoreResolution()
            })
        }

        if (state.connectedGamepads > 0) {
            body.addView(buildToggleRow(
                title = "物理手柄已连接（${state.connectedGamepads} 个）",
                subtitle = "已自动启用 Xbox/PS 蓝牙手柄直通映射",
                active = true
            ) {})
        }
    }

    private fun buildNetworkPage(body: LinearLayout) {
        val tv = TextView(context).apply {
            text = buildStatsSummary()
            textSize = 13f
            setLineSpacing(dp(4f).toFloat(), 1f)
            setTextColor(0xFFE2E8F0.toInt())
        }
        statsTextView = tv
        body.addView(tv)
    }

    private fun buildStatsSummary(): String {
        val rtt = if (state.rttMs >= 0) "${state.rttMs} ms" else "—"
        val dec = if (state.decodeLatencyMs > 0.0) String.format("%.1f ms", state.decodeLatencyMs) else "—"
        val loss = String.format("%.2f%%", state.lossPercent)
        val base = """
            分辨率：${state.width} × ${state.height}
            渲染帧率：${state.fps} FPS
            编解码器：${state.codecLabel}
            网络延迟（RTT）：$rtt
            本机解码耗时：$dec
            视频丢包率：$loss
        """.trimIndent()
        if (!state.hasHostControl || state.hostMemTotalMb <= 0L) return base
        val cpuText = if (state.hostCpuPercent >= 0) "${state.hostCpuPercent}%" else "—"
        val memUsedGb = String.format("%.1f", state.hostMemUsedMb / 1024.0)
        val memTotalGb = String.format("%.1f", state.hostMemTotalMb / 1024.0)
        val gpuLine = if (state.hostGpuName.isNotEmpty()) "\n被控显卡：${state.hostGpuName}" else ""
        return "$base\n\n被控主机 CPU：$cpuText\n被控主机内存：$memUsedGb / $memTotalGb GB$gpuLine"
    }

    private data class Tile(val label: String, val active: Boolean, val onClick: () -> Unit)

    private fun buildTileView(tile: Tile): TextView = TextView(context).apply {
        text = tile.label
        textSize = 11.5f
        gravity = Gravity.CENTER
        maxLines = 2
        setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
        setTextColor(Color.WHITE)
        background = GradientDrawable().apply {
            setColor(if (tile.active) 0xFF2E7ADB.toInt() else 0xFF283140.toInt())
            cornerRadius = dp(10f).toFloat()
        }
        setOnClickListener { tile.onClick() }
    }

    private fun buildToggleRow(
        title: String,
        subtitle: String,
        active: Boolean,
        onClick: () -> Unit
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
        background = GradientDrawable().apply {
            setColor(if (active) 0xFF223552.toInt() else 0xFF252D3B.toInt())
            cornerRadius = dp(10f).toFloat()
        }
        addView(TextView(context).apply {
            text = title
            textSize = 13.5f
            setTextColor(Color.WHITE)
        })
        addView(TextView(context).apply {
            text = subtitle
            textSize = 11.5f
            setTextColor(0xFFB0BCCF.toInt())
            setPadding(0, dp(3f), 0, 0)
        })
        layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(8f)
        }
        setOnClickListener { onClick() }
    }

    private fun headerChip(label: String, onClick: () -> Unit): TextView = TextView(context).apply {
        text = label
        textSize = 12f
        setTextColor(Color.WHITE)
        setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
        background = GradientDrawable().apply {
            setColor(0xFF2A3342.toInt())
            cornerRadius = dp(8f).toFloat()
        }
        setOnClickListener { onClick() }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val w = right - left
        val h = bottom - top
        if (!orbPositioned && w > 0 && h > 0) {
            orb.x = (w - orb.width - dp(10f)).coerceAtLeast(dp(8f)).toFloat()
            orb.y = dp(24f).toFloat()
            orbPositioned = true
        } else if (w > 0 && h > 0) {
            val margin = dp(6f).toFloat()
            orb.x = orb.x.coerceIn(margin, (w - orb.width - margin).coerceAtLeast(margin))
            orb.y = orb.y.coerceIn(margin, (h - orb.height - margin).coerceAtLeast(margin))
        }
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(fadeOrbRunnable)
        super.onDetachedFromWindow()
    }
}
