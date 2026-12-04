package com.lxstats

/** 共享于首页、手动诊断与后台守护；心跳新鲜不等于媒体权限可用。 */
object RecoveryPolicy {
    const val STALE_MS = 20_000L
    const val RETRY_MS = 60_000L

    fun fresh(tickAt: Long, writtenAt: Long, elapsedNow: Long, wallNow: Long): Boolean =
        tickAt > 0L && writtenAt > 0L &&
            elapsedNow - tickAt in 0L..STALE_MS &&
            wallNow - writtenAt in 0L..STALE_MS

    fun retryAllowed(lastAttempt: Long, wallNow: Long): Boolean =
        lastAttempt <= 0L || wallNow < lastAttempt || wallNow - lastAttempt >= RETRY_MS
}
