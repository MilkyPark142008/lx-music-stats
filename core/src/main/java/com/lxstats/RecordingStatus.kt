package com.lxstats

/** 播放器声称 PLAYING 不等于统计正在增加；界面与常驻通知共享此规则。 */
object RecordingStatus {
    enum class State(val label: String) {
        OFFLINE("计时服务中断"), UNAVAILABLE("媒体连接异常"), WAITING("等待 LX Music"),
        PAUSED("已暂停"), BUFFERING("缓冲中 · 不计时"),
        STARTING("等待有效计时"), RECORDING("正在记录"), NOT_ADVANCING("播放中 · 暂未计入")
    }

    fun resolve(live: LiveRow?, running: Boolean, wallNow: Long): State {
        if (!running || live == null || live.state == "SERVICE_STOPPED") return State.OFFLINE
        if (!live.connected || live.state == "ERROR") return State.UNAVAILABLE
        return when (live.state) {
            "PLAYING" -> when {
                live.countedAt > 0L && wallNow - live.countedAt in 0L..5000L -> State.RECORDING
                live.countedAt <= 0L -> State.STARTING
                else -> State.NOT_ADVANCING
            }
            "PAUSED", "STOPPED" -> State.PAUSED
            "BUFFERING" -> State.BUFFERING
            else -> State.WAITING
        }
    }
}