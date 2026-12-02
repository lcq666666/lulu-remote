// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.stream

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray

/**
 * Dual-mode bottom keyboard inspired by CrossDesk's RemoteKeyboard with
 * BUG-06 and BUG-10 fixes:
 * - Top accessory toolbar: switch System IME <-> Desktop 2-page keyboard,
 *   scrollable pinned shortcuts (Esc, Tab, Ctrl+C/V/Z/A, Alt+Tab, TaskMgr),
 *   and hide button.
 * - Desktop keyboard modifiers use [VirtualModifierState]: single tap = sticky
 *   (auto-release after next key), double tap = locked (stays held for repeated
 *   Ctrl+Z or Alt+Tab window switching), third tap = release.
 * - Hidden IME editor explicitly disables `TYPE_TEXT_FLAG_AUTO_CORRECT` so
 *   code/commands/passwords are never mangled, and commits UTF-8 via Moonlight.
 */
@SuppressLint("ViewConstructor")
class DockedRemoteKeyboard(
    context: Context,
    private val onSendKey: (vk: Short, down: Boolean, modifiers: Byte, extended: Boolean) -> Unit,
    private val onSendChord: (vk: Short, modifiers: List<Short>, extended: Boolean) -> Unit,
    private val onSendText: (String) -> Unit,
    private val onVisibilityChanged: () -> Unit
) : LinearLayout(context) {

    data class ShortcutItem(
        val title: String,
        val vk: Short,
        val modifiers: List<Short> = emptyList(),
        val extended: Boolean = false
    )

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density).toInt()

    val modifierState = VirtualModifierState()

    /** Hidden EditText used ONLY for soft-IME / optional local-IME composition. */
    val imeEditor: EditText = object : EditText(context) {
        override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
            if (acceptingIme && keyCode == KeyEvent.KEYCODE_ENTER) {
                onSendChord(0x0D, emptyList(), false)
                return true
            }
            if (acceptingIme && keyCode == KeyEvent.KEYCODE_DEL && length() == 0) {
                onSendChord(0x08, emptyList(), false)
                return true
            }
            return super.onKeyDown(keyCode, event)
        }
    }

    private val switchModeButton: TextView
    private val dockPositionButton: TextView
    private val lettersTab: TextView
    private val symbolsTab: TextView
    private val shortcutStrip: HorizontalScrollView
    private val shortcutRow: LinearLayout
    private val keyBed: LinearLayout

    var isOpen = false
        private set
    var isComputerMode = false
        private set
    var isDockedTop = false
        private set
    var isSymbolsPage = false
        private set
    var acceptingIme = false
        private set
    private var resettingText = false

    private val defaultShortcuts = listOf(
        ShortcutItem("Esc", 0x1B),
        ShortcutItem("Tab", 0x09),
        ShortcutItem("复制", 0x43, listOf(KeyCodeMap.VK_LCONTROL)),
        ShortcutItem("粘贴", 0x56, listOf(KeyCodeMap.VK_LCONTROL)),
        ShortcutItem("撤销", 0x5A, listOf(KeyCodeMap.VK_LCONTROL)),
        ShortcutItem("全选", 0x41, listOf(KeyCodeMap.VK_LCONTROL)),
        ShortcutItem("切窗", 0x09, listOf(KeyCodeMap.VK_LMENU)),
        ShortcutItem("桌面", 0x44, listOf(KeyCodeMap.VK_LWIN)),
        ShortcutItem("任务管理", 0x1B, listOf(KeyCodeMap.VK_LCONTROL, KeyCodeMap.VK_LSHIFT))
    )

    init {
        orientation = VERTICAL
        visibility = GONE
        isClickable = true
        setBackgroundColor(0xFF1A1F28.toInt())

        // Configure hidden IME editor with AUTO_CORRECT explicitly OFF (BUG-10)
        imeEditor.apply {
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or
                EditorInfo.IME_FLAG_NO_FULLSCREEN or
                EditorInfo.IME_ACTION_NONE
            alpha = 0f
            background = null
            isCursorVisible = false
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    if (resettingText || !acceptingIme || s == null) return
                    if (android.view.inputmethod.BaseInputConnection.getComposingSpanStart(s) >= 0) {
                        return
                    }
                    val committed = s.toString()
                    if (committed.isNotEmpty()) {
                        onSendText(committed)
                        resettingText = true
                        s.clear()
                        resettingText = false
                    }
                }
            })
        }

        val header = FrameLayout(context)
        header.addView(imeEditor, FrameLayout.LayoutParams(1, 1, Gravity.BOTTOM))

        val toolbar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6f), dp(4f), dp(6f), dp(4f))
        }

        switchModeButton = toolbarChip("电脑键盘") { toggleKeyboardMode() }
        toolbar.addView(switchModeButton, LayoutParams(LayoutParams.WRAP_CONTENT, dp(34f)))

        lettersTab = toolbarChip("字母数字") {
            isSymbolsPage = false
            render()
        }
        symbolsTab = toolbarChip("符号功能") {
            isSymbolsPage = true
            render()
        }
        toolbar.addView(lettersTab, LayoutParams(LayoutParams.WRAP_CONTENT, dp(32f)).apply {
            leftMargin = dp(6f)
        })
        toolbar.addView(symbolsTab, LayoutParams(LayoutParams.WRAP_CONTENT, dp(32f)).apply {
            leftMargin = dp(4f)
        })

        shortcutRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        shortcutStrip = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(shortcutRow)
        }
        populateShortcuts(defaultShortcuts)
        toolbar.addView(shortcutStrip, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = dp(6f)
            rightMargin = dp(6f)
        })

        dockPositionButton = toolbarChip("置顶") {
            isDockedTop = !isDockedTop
            render()
            onVisibilityChanged()
        }
        toolbar.addView(dockPositionButton, LayoutParams(LayoutParams.WRAP_CONTENT, dp(34f)).apply {
            rightMargin = dp(4f)
        })

        val hideBtn = toolbarChip("收起") { close() }
        toolbar.addView(hideBtn, LayoutParams(LayoutParams.WRAP_CONTENT, dp(34f)))

        header.addView(toolbar, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(42f)))
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, dp(42f)))

        keyBed = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(4f), dp(4f), dp(4f), dp(6f))
        }
        addView(keyBed, LayoutParams(LayoutParams.MATCH_PARENT, preferredKeyBedHeight()))

        render()
    }

    fun setCustomShortcutsJson(rawJson: String?) {
        if (rawJson.isNullOrBlank()) {
            populateShortcuts(defaultShortcuts)
            return
        }
        val parsed = mutableListOf<ShortcutItem>()
        try {
            val array = JSONArray(rawJson)
            val limit = minOf(array.length(), 16)
            for (i in 0 until limit) {
                val obj = array.optJSONObject(i) ?: continue
                val title = obj.optString("title", "").trim()
                val vk = obj.optInt("vk", 0)
                if (title.isEmpty() || vk !in 1..255) continue
                val modsJson = obj.optJSONArray("modifiers")
                val mods = mutableListOf<Short>()
                if (modsJson != null) {
                    for (m in 0 until modsJson.length()) {
                        val modVk = modsJson.optInt(m, 0)
                        if (modVk in 1..255) mods.add(modVk.toShort())
                    }
                }
                parsed.add(
                    ShortcutItem(
                        title = title,
                        vk = vk.toShort(),
                        modifiers = mods,
                        extended = obj.optBoolean("extended", false)
                    )
                )
            }
        } catch (_: Exception) {
            // Fall back to defaults on malformed JSON.
        }
        populateShortcuts(if (parsed.isNotEmpty()) parsed else defaultShortcuts)
    }

    var activeShortcuts: List<ShortcutItem> = defaultShortcuts
        private set

    private fun populateShortcuts(items: List<ShortcutItem>) {
        activeShortcuts = items
        shortcutRow.removeAllViews()
        for (item in items) {
            shortcutRow.addView(
                toolbarChip(item.title) {
                    onSendChord(item.vk, item.modifiers, item.extended)
                },
                LayoutParams(LayoutParams.WRAP_CONTENT, dp(32f)).apply {
                    leftMargin = dp(4f)
                }
            )
        }
    }

    fun toggle() {
        if (isOpen) close() else open(computer = false)
    }

    fun open(computer: Boolean) {
        isOpen = true
        isComputerMode = computer
        visibility = VISIBLE
        render()
        if (computer) {
            stopIme()
        } else {
            startIme()
        }
        onVisibilityChanged()
    }

    fun close(): Boolean {
        if (!isOpen) return false
        isOpen = false
        releaseAllModifiers()
        stopIme()
        visibility = GONE
        onVisibilityChanged()
        return true
    }

    fun releaseAllModifiers() {
        val released = modifierState.clearAll()
        for (vk in released) {
            onSendKey(vk, false, 0, isExtendedModifier(vk))
        }
    }

    private fun toggleKeyboardMode() {
        if (!isOpen) return
        isComputerMode = !isComputerMode
        releaseAllModifiers()
        render()
        if (isComputerMode) {
            stopIme()
        } else {
            startIme()
        }
        onVisibilityChanged()
    }

    private fun startIme() {
        acceptingIme = true
        imeEditor.requestFocus()
        val imm = context.getSystemService(InputMethodManager::class.java)
        post {
            if (isOpen && !isComputerMode) {
                imm?.showSoftInput(imeEditor, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    private fun stopIme() {
        acceptingIme = false
        resettingText = true
        imeEditor.text?.clear()
        resettingText = false
        imeEditor.clearFocus()
        val imm = context.getSystemService(InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(windowToken, 0)
    }

    private fun preferredKeyBedHeight(): Int {
        val landscape = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        return dp(if (landscape) 184f else 220f)
    }

    private fun render() {
        switchModeButton.text = if (isComputerMode) "系统键盘" else "电脑键盘"
        dockPositionButton.text = if (isDockedTop) "置底" else "置顶"
        lettersTab.visibility = if (isComputerMode) VISIBLE else GONE
        symbolsTab.visibility = if (isComputerMode) VISIBLE else GONE
        shortcutStrip.visibility = if (isComputerMode) GONE else VISIBLE
        keyBed.visibility = if (isComputerMode) VISIBLE else GONE
        val targetHeight = preferredKeyBedHeight()
        if (keyBed.layoutParams?.height != targetHeight) {
            keyBed.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, targetHeight)
        }

        styleTab(lettersTab, !isSymbolsPage)
        styleTab(symbolsTab, isSymbolsPage)

        if (isComputerMode) {
            rebuildKeyBed()
        }
    }

    private fun styleTab(tab: TextView, selected: Boolean) {
        tab.setTextColor(if (selected) Color.WHITE else 0xFFA5B1C2.toInt())
        tab.background = GradientDrawable().apply {
            setColor(if (selected) 0xFF2E7ADB.toInt() else 0xFF283140.toInt())
            cornerRadius = dp(8f).toFloat()
        }
    }

    private fun rebuildKeyBed() {
        keyBed.removeAllViews()
        val rows: List<List<String>> = if (!isSymbolsPage) {
            listOf(
                listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"),
                listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p"),
                listOf("a", "s", "d", "f", "g", "h", "j", "k", "l"),
                listOf("⇧", "z", "x", "c", "v", "b", "n", "m", "⌫"),
                listOf("Ctrl", "Win", "Alt", "空格", "Enter")
            )
        } else {
            listOf(
                listOf("`", "-", "=", "[", "]", "\\", ";", "'", ",", ".", "/"),
                listOf("F1", "F2", "F3", "F4", "F5", "F6", "F7", "F8", "F9", "F10", "F11", "F12"),
                listOf("Esc", "Tab", "Caps", "Ins", "Del", "Home", "End"),
                listOf("⇧", "←", "↓", "↑", "→", "PgUp", "PgDn", "⌫"),
                listOf("Ctrl", "Win", "Alt", "空格", "Enter")
            )
        }

        val shiftActive = modifierState.modeOf(KeyCodeMap.VK_LSHIFT) != VirtualModifierState.Mode.OFF
        for (rowKeys in rows) {
            val line = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER
            }
            for (token in rowKeys) {
                val modVk = modifierVk(token)
                val modMode = if (modVk != null) modifierState.modeOf(modVk) else VirtualModifierState.Mode.OFF
                val display = when {
                    modMode == VirtualModifierState.Mode.LOCKED -> "$token•"
                    shiftActive && token.length == 1 -> shiftedLabel(token)
                    else -> token
                }
                val btn = TextView(context).apply {
                    text = display
                    gravity = Gravity.CENTER
                    setSingleLine(true)
                    textSize = if (token.length > 1) 11.5f else 15f
                    setTextColor(Color.WHITE)
                    background = keyDrawable(token, modMode)
                    setOnClickListener { handleVirtualKeyTap(token) }
                }
                val weight = when (token) {
                    "空格" -> 4.2f
                    "Enter", "Ctrl", "Win", "Alt", "⇧", "⌫" -> 1.4f
                    else -> 1f
                }
                line.addView(btn, LayoutParams(0, LayoutParams.MATCH_PARENT, weight).apply {
                    setMargins(dp(2f), dp(2.5f), dp(2f), dp(2.5f))
                })
            }
            keyBed.addView(line, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        }
    }

    private fun handleVirtualKeyTap(token: String) {
        val modVk = modifierVk(token)
        if (modVk != null) {
            val next = modifierState.toggle(modVk)
            val down = next != VirtualModifierState.Mode.OFF
            onSendKey(modVk, down, currentModifierMask(), isExtendedModifier(modVk))
            rebuildKeyBed()
            return
        }

        val (vk, ext) = resolveDesktopKey(token) ?: return
        val mask = currentModifierMask()
        onSendKey(vk, true, mask, ext)
        onSendKey(vk, false, mask, ext)

        // BUG-06 FIX: Release only STICKY modifiers, keep LOCKED modifiers held!
        val releasedSticky = modifierState.consumeStickyAfterKeyPress()
        for (relVk in releasedSticky) {
            onSendKey(relVk, false, currentModifierMask(), isExtendedModifier(relVk))
        }
        if (releasedSticky.isNotEmpty()) {
            rebuildKeyBed()
        }
    }

    private fun currentModifierMask(): Byte {
        var mask = 0
        for (vk in modifierState.activeModifiers()) {
            mask = mask or when (vk) {
                KeyCodeMap.VK_LSHIFT -> MoonlightBridge.MODIFIER_SHIFT.toInt()
                KeyCodeMap.VK_LCONTROL -> MoonlightBridge.MODIFIER_CTRL.toInt()
                KeyCodeMap.VK_LMENU -> MoonlightBridge.MODIFIER_ALT.toInt()
                KeyCodeMap.VK_LWIN -> MoonlightBridge.MODIFIER_META.toInt()
                else -> 0
            }
        }
        return mask.toByte()
    }

    private fun modifierVk(token: String): Short? = when (token) {
        "⇧" -> KeyCodeMap.VK_LSHIFT
        "Ctrl" -> KeyCodeMap.VK_LCONTROL
        "Alt" -> KeyCodeMap.VK_LMENU
        "Win" -> KeyCodeMap.VK_LWIN
        else -> null
    }

    private fun isExtendedModifier(vk: Short): Boolean = vk == KeyCodeMap.VK_LWIN

    private fun resolveDesktopKey(token: String): Pair<Short, Boolean>? = when (token) {
        "空格" -> 0x20.toShort() to false
        "Enter" -> 0x0D.toShort() to false
        "⌫" -> 0x08.toShort() to false
        "Esc" -> 0x1B.toShort() to false
        "Tab" -> 0x09.toShort() to false
        "Caps" -> 0x14.toShort() to false
        "Ins" -> 0x2D.toShort() to true
        "Del" -> 0x2E.toShort() to true
        "Home" -> 0x24.toShort() to true
        "End" -> 0x23.toShort() to true
        "PgUp" -> 0x21.toShort() to true
        "PgDn" -> 0x22.toShort() to true
        "←" -> 0x25.toShort() to true
        "↑" -> 0x26.toShort() to true
        "→" -> 0x27.toShort() to true
        "↓" -> 0x28.toShort() to true
        "`" -> 0xC0.toShort() to false
        "-" -> 0xBD.toShort() to false
        "=" -> 0xBB.toShort() to false
        "[" -> 0xDB.toShort() to false
        "]" -> 0xDD.toShort() to false
        "\\" -> 0xDC.toShort() to false
        ";" -> 0xBA.toShort() to false
        "'" -> 0xDE.toShort() to false
        "," -> 0xBC.toShort() to false
        "." -> 0xBE.toShort() to false
        "/" -> 0xBF.toShort() to false
        else -> {
            if (token.startsWith("F") && token.length in 2..3) {
                val n = token.substring(1).toIntOrNull()
                if (n != null && n in 1..12) (0x6F + n).toShort() to false else null
            } else if (token.length == 1) {
                val ch = token[0].uppercaseChar()
                if (ch in 'A'..'Z' || ch in '0'..'9') ch.code.toShort() to false else null
            } else null
        }
    }

    private fun shiftedLabel(token: String): String {
        val plain = "1234567890`-=[]\\;',./"
        val shifted = "!@#\$%^&*()~_+{}|:\"<>?"
        val idx = plain.indexOf(token)
        return if (idx >= 0) shifted[idx].toString() else token.uppercase()
    }

    private fun keyDrawable(token: String, modMode: VirtualModifierState.Mode): GradientDrawable {
        val bg = when (modMode) {
            VirtualModifierState.Mode.LOCKED -> 0xFF2E7ADB.toInt()
            VirtualModifierState.Mode.STICKY -> 0xFF3E5F94.toInt()
            VirtualModifierState.Mode.OFF ->
                if (token.length > 1 || token == "⇧" || token == "⌫") 0xFF2A3240.toInt()
                else 0xFF384252.toInt()
        }
        return GradientDrawable().apply {
            setColor(bg)
            cornerRadius = dp(7f).toFloat()
        }
    }

    private fun toolbarChip(label: String, onClick: () -> Unit): TextView = TextView(context).apply {
        text = label
        textSize = 12f
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        setPadding(dp(10f), 0, dp(10f), 0)
        background = GradientDrawable().apply {
            setColor(0xFF2A3240.toInt())
            cornerRadius = dp(8f).toFloat()
        }
        setOnClickListener { onClick() }
    }
}
