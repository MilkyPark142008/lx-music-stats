package com.lxstats

import android.content.Context
import android.os.SystemClock

/** 用户主动恢复：不切换权限，不重启无障碍，不依赖 Shizuku 在线。 */
object ServiceReconnect {
    data class Outcome(val ok: Boolean, val log: String)

    fun isAlive(c: Context): Boolean = try {
        StatsDb(c.applicationContext).use { KeepAlive.ready(it.readLive()) }
    } catch (e: Exception) { false }

    fun force(c: Context, progress: (String) -> Unit): Outcome {
        val app = c.applicationContext
        val log = StringBuilder()
        fun p(text: String) { log.append(text).append('\n'); progress(log.toString()) }
        p(ServiceDiagnostics.snapshot(app))
        p("① 通知使用权：" + if (SecureToggle.isListenerEnabled(app)) "已授权" else "未授权")
        if (!SecureToggle.isListenerEnabled(app)) {
            p("请先在系统「通知使用权」中开启 LXstats；恢复不会自动补回被关闭的权限。")
            return Outcome(false, log.toString())
        }
        p("操作前状态：" + StatsDb(app).use { helper ->
            val live = helper.readLive()
            "心跳=${live?.writtenAt ?: 0L}，有效计时=${live?.countedAt ?: 0L}；" +
                RecordingStatus.resolve(live, KeepAlive.running(live), System.currentTimeMillis()).label
        })
        ServiceDiagnostics.record(app, "MANUAL_RECONNECT", "用户主动请求重连，不切换权限")
        val before = StatsDb(app).use { it.readLive()?.tickAt ?: 0L }
        val requestedAt = SystemClock.elapsedRealtime()
        val sameBootBefore = before.takeIf { it <= requestedAt } ?: 0L
        p("② 启动前台计时服务：" + if (RecorderService.ensureStarted(app))
            "启动请求已接受（不代表已经运行）" else "被系统拒绝，请返回应用后重试")
        p("常驻状态监控：" + if (!ServiceHealth.persistentNotificationEnabled(app)) "用户已关闭" else
            if (StatusService.ensureStarted(app)) "已在线或启动请求已接受；以心跳为准" else "启动请求被拒绝")
        p("可选无障碍：${ServiceHealth.guardLabel(app)}。无公开通用重绑接口，失联请在系统设置确认。")
        p("③ 请求系统重新绑定监听器：" + if (SecureToggle.rebindListener(app)) "已请求" else "请求失败")
        KeepAlive.schedule(app)
        p("④ 等待新心跳，最长 8 秒…")
        var ok = false
        repeat(16) {
            if (ok) return@repeat
            try { Thread.sleep(500L) } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return Outcome(false, log.append("恢复已取消\n").toString())
            }
            val live = StatsDb(app).use { it.readLive() }
            ok = KeepAlive.ready(live) && live != null &&
                live.tickAt > sameBootBefore && live.tickAt >= requestedAt
        }
        p("绑定状态：监控=${ServiceHealth.online(app, ServiceHealth.STATUS_BINDING)}，守护=${ServiceHealth.online(app, ServiceHealth.GUARD_BINDING)}；绑定不等于正在计时。")
        p(if (ok) "✅ 已确认新心跳，媒体访问可用（不等于已经累计播放时间）。" else "⚠️ 没有确认恢复成功。")
        val history = StatsDb(app).use { it.diagnosticText(6) }
        if (history.isNotBlank()) p("最近后台事件（历史）：\n$history")
        if (!ok) {
            val live = StatsDb(app).use { it.readLive() }
            if (live?.debug?.isNotBlank() == true) p("最近诊断：${live.debug}")
            p("请检查通知使用权、允许受限制的设置和电池策略；必要时手动关闭再开启通知使用权。")
            p("强制停止、系统冻结和厂商省电策略无法保证自动恢复，停止期间不会补记。")
        }
        return Outcome(ok, log.toString())
    }
}
