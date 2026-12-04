package com.lxstats

object StatsConfig {
    const val TARGET_PACKAGE = "cn.toside.music.mobile"
    const val TICK_MS = 1000L
    const val RESCAN_MS = 15000L

    // 单次间隔过长时不凭过期的 PLAYING 状态补记；播放时由唤醒锁维持正常采样。
    const val MAX_TICK_MS = 4000L
    const val SEEK_TOLERANCE_MS = 3000L
    const val CHANNEL_ID = "lxstats_fg"
    const val FG_NOTIFICATION_ID = 1001
}
