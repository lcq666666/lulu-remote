// SPDX-License-Identifier: GPL-3.0-only
package com.lulu.remote.stream

/**
 * Pure JVM-testable network health diagnosis and mid-session auto-reconnect policy.
 */
object StreamHealthAdvisor {

    enum class Level {
        GOOD,
        ELEVATED,
        POOR
    }

    data class Advice(
        val level: Level,
        val headline: String,
        val detail: String,
        val suggestSmoothPreset: Boolean
    )

    fun evaluate(
        rttMs: Long,
        lossPercent: Double,
        currentPresetId: String
    ): Advice {
        if (rttMs < 0L && lossPercent < 2.0) {
            return Advice(
                level = Level.GOOD,
                headline = "正在测速…",
                detail = "已建立加密直连通道",
                suggestSmoothPreset = false
            )
        }
        if (rttMs >= 180L || lossPercent >= 5.0) {
            val metric = if (rttMs >= 180L) "${rttMs}ms" else String.format("丢包 %.1f%%", lossPercent)
            return Advice(
                level = Level.POOR,
                headline = "延迟偏高（$metric）· 疑似走中继或代理 TUN 干扰",
                detail = "建议在电脑代理软件（如 Clash）中放行 Tailscale / 100.64.0.0/10，或一键切换 720p 流畅模式防断线。",
                suggestSmoothPreset = currentPresetId != "smooth720"
            )
        }
        if (rttMs >= 90L || lossPercent >= 2.0) {
            return Advice(
                level = Level.ELEVATED,
                headline = "网络略有波动（${rttMs}ms）",
                detail = "如出现卡顿可在「显示」里切换到 720p 流畅档位。",
                suggestSmoothPreset = false
            )
        }
        return Advice(
            level = Level.GOOD,
            headline = "连接流畅（${rttMs}ms）",
            detail = "P2P 低延迟加密传输中",
            suggestSmoothPreset = false
        )
    }

    /**
     * Decides whether an unexpected mid-session termination should trigger
     * an automatic in-place reconnect rather than closing the stream activity.
     */
    fun shouldAutoReconnect(
        errorCode: Int,
        attemptsUsed: Int,
        maxAttempts: Int = 2
    ): Boolean = errorCode != 0 && attemptsUsed in 0 until maxAttempts
}
