package com.lxstats

import kotlin.math.abs

/** 纯计时规则，独立于 Android，便于在 CI 验证边界场景。 */
object PlaybackTiming {
    data class Decision(val elapsedMs: Long = 0L, val restarted: Boolean = false)

    fun position(
        base: Long, updatedAt: Long, now: Long, playing: Boolean,
        speed: Float, durationMs: Long
    ): Long {
        // -1 表示播放器没有提供进度，不能把它推算成已知进度。
        if (base < 0L) return -1L
        val validSpeed = speed.isFinite() && speed > 0f
        val value = if (playing && validSpeed && updatedAt > 0L && now > updatedAt) {
            val advance = ((now - updatedAt) * speed.toDouble()).toLong()
            if (advance > Long.MAX_VALUE - base) Long.MAX_VALUE else base + advance
        } else base
        return if (durationMs > 0L) value.coerceIn(0L, durationMs) else value.coerceAtLeast(0L)
    }

    fun interval(
        dt: Long, previousPos: Long, pos: Long, speed: Float, durationMs: Long,
        wasPlaying: Boolean, wasStopped: Boolean, playing: Boolean, trackChanged: Boolean
    ): Decision {
        // 建立新基线、暂停恢复、缓冲恢复时，不把上一段时间记到当前曲目。
        // 冻结期间仅靠推算进度无法证明持续播放，宁可漏记也不虚增。
        if (trackChanged || !playing || !speed.isFinite() || speed <= 0f || dt !in 1L..StatsConfig.MAX_TICK_MS) return Decision()
        val knownPosition = previousPos >= 0L && pos >= 0L
        val validSpeed = speed.isFinite() && speed > 0f
        if (knownPosition && validSpeed && durationMs > 0L && (wasPlaying || wasStopped)) {
            val window = minOf(3000L, durationMs / 4)
            val wrapped = previousPos + (dt * speed.toDouble()).toLong() - durationMs
            // 仅将接近结尾、回到开头且符合正常播放推进的情况视为同曲循环。
            if (previousPos >= durationMs - window && pos <= window &&
                previousPos - pos > window && abs(pos - wrapped) <= 1500L) {
                return Decision(restarted = true)
            }
        }
        if (!wasPlaying) return Decision()
        // 过期 PLAYING 状态不能在已经到达曲尾后继续无限累计。
        if (durationMs > 0L && previousPos >= durationMs && pos >= durationMs) return Decision()
        if (knownPosition && validSpeed) {
            val expected = previousPos + (dt * speed.toDouble()).toLong()
            if (pos <= previousPos || pos > expected + StatsConfig.SEEK_TOLERANCE_MS ||
                (expected - pos > StatsConfig.SEEK_TOLERANCE_MS && (durationMs <= 0L || pos < durationMs)))
                return Decision()
            // 已知曲尾只计剩余真实播放时间，不把整拍越界部分记入歌曲。
            if (durationMs > 0L && previousPos < durationMs && pos >= durationMs) {
                return Decision(elapsedMs = minOf(dt,
                    ((durationMs - previousPos) / speed.toDouble()).toLong().coerceAtLeast(0L)))
            }
        }
        return Decision(elapsedMs = dt)
    }
}
