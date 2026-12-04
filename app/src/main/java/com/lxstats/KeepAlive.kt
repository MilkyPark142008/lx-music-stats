package com.lxstats

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.io.RandomAccessFile

/** 最佳努力恢复：不补回被用户撤销的授权，不 toggle 系统服务。 */
object KeepAlive {
    const val ACTION_PULSE = "com.lxstats.PULSE"
    private const val PERIOD_MS = 15 * 60 * 1000L

    private fun pending(c: Context, request: Int): PendingIntent = PendingIntent.getBroadcast(
        c, request, Intent(c, BootReceiver::class.java).setAction(ACTION_PULSE),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )
    private fun alarm(c: Context) = c.getSystemService(AlarmManager::class.java)

    fun cancel(c: Context) {
        for (request in listOf(4201, 4202)) try {
            alarm(c).cancel(pending(c, request))
        } catch (e: Exception) { Log.w("LXstats", "取消守护闹钟失败", e) }
    }

    fun schedule(c: Context) {
        if (!listenerGranted(c)) { cancel(c); return }
        try {
            alarm(c).setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + PERIOD_MS, pending(c, 4201))
        } catch (e: Exception) { Log.w("LXstats", "登记守护闹钟失败", e) }
    }

    // 非精确闹钟不是立即恢复承诺；给正常绑定留出时间。
    fun wakeSoon(c: Context) {
        if (!listenerGranted(c)) { cancel(c); return }
        try {
            alarm(c).setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + 30_000L, pending(c, 4202))
        } catch (e: Exception) { Log.w("LXstats", "登记恢复闹钟失败", e) }
    }

    fun running(live: LiveRow?): Boolean = live != null && live.state != "SERVICE_STOPPED" &&
        RecoveryPolicy.fresh(live.tickAt, live.writtenAt,
            SystemClock.elapsedRealtime(), System.currentTimeMillis())

    fun ready(live: LiveRow?): Boolean = running(live) && live?.connected == true

    /** 文件锁和尝试时间跨进程共享，避免首页、广播与 :guard 同时恢复。 */
    fun pulse(c: Context, force: Boolean = false) {
        val app = c.applicationContext
        if (!listenerGranted(app)) { cancel(app); return }
        schedule(app)
        try {
            RandomAccessFile(File(app.filesDir, "recovery.lock"), "rw").use { file ->
                val lock = file.channel.tryLock() ?: return
                try {
                    val live = StatsDb(app).use { it.readLive() }
                    if (!force && ready(live)) return
                    val now = System.currentTimeMillis()
                    val lastAttempt = if (file.length() >= 8L) { file.seek(0); file.readLong() } else 0L
                    if (!force && !RecoveryPolicy.retryAllowed(lastAttempt, now)) return
                    file.seek(0)
                    file.writeLong(now)
                    if (!running(live)) RecorderService.ensureStarted(app)
                    SecureToggle.rebindListener(app)
                } finally { lock.release() }
            }
        } catch (e: Exception) { Log.w("LXstats", "后台恢复检查失败", e) }
    }

    fun listenerGranted(c: Context): Boolean = SecureToggle.isListenerEnabled(c)
}
