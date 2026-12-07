package com.lxstats

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.OverlappingFileLockException

/** 最佳努力恢复：不补回被用户撤销的授权，不 toggle 系统服务。 */
object KeepAlive {
    const val ACTION_PULSE = "com.lxstats.PULSE"
    const val EXTRA_FOLLOW_UPS = "follow_ups"
    private const val PERIOD_MS = 15 * 60 * 1000L

    private fun pending(c: Context, request: Int, followUps: Int = 0): PendingIntent = PendingIntent.getBroadcast(
        c, request, Intent(c, BootReceiver::class.java).setAction(ACTION_PULSE)
            .putExtra(EXTRA_FOLLOW_UPS, followUps.coerceIn(0, 2)),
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

    // 非精确闹钟可能延迟，不能豁免 Android 后台启动限制；每次事件最多附加两次复查。
    fun wakeSoon(c: Context, delayMs: Long = 30_000L, followUps: Int = 2) {
        if (!listenerGranted(c)) { cancel(c); return }
        try {
            alarm(c).setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + delayMs.coerceAtLeast(1000L), pending(c, 4202, followUps))
        } catch (e: Exception) { Log.w("LXstats", "登记恢复闹钟失败", e) }
    }

    fun running(live: LiveRow?): Boolean = live != null && live.state != "SERVICE_STOPPED" &&
        RecoveryPolicy.fresh(live.tickAt, live.writtenAt,
            SystemClock.elapsedRealtime(), System.currentTimeMillis())

    fun ready(live: LiveRow?): Boolean = running(live) && live?.connected == true

    /** 文件锁和尝试时间跨进程共享；节流不会吞掉短期复查机会。 */
    fun pulse(
        c: Context,
        force: Boolean = false,
        source: String = "heartbeat",
        followUps: Int = 0,
        listenerConnectedInProcess: Boolean? = null
    ) {
        val app = c.applicationContext
        if (!listenerGranted(app)) {
            cancel(app)
            StatusService.stop(app)
            return
        }
        // 检查本身不重排周期闹钟；否则 :guard 每 15 秒 pulse 会把它无限推迟。
        // 周期登记由界面/服务连接/广播生命周期入口负责。
        try {
            RandomAccessFile(File(app.filesDir, "recovery.lock"), "rw").use { file ->
                val lock = try { file.channel.tryLock() }
                catch (_: OverlappingFileLockException) { null } // 同进程重入也视为锁忙，保留有限复查。
                if (lock == null) {
                    if (followUps > 0) wakeSoon(app, RecoveryPolicy.RETRY_MS, followUps - 1)
                    return
                }
                try {
                    val live = StatsDb(app).use { it.readLive() }
                    val statusMissing = ServiceHealth.persistentNotificationEnabled(app) &&
                        !ServiceHealth.online(app, ServiceHealth.STATUS)
                    val listenerMissing = listenerConnectedInProcess == false ||
                        !ServiceHealth.online(app, ServiceHealth.LISTENER)
                    if (!force && ready(live) && !statusMissing && !listenerMissing) return
                    val now = System.currentTimeMillis()
                    val lastAttempt = if (file.length() >= 8L) { file.seek(0); file.readLong() } else 0L
                    val delay = RecoveryPolicy.retryDelay(lastAttempt, now)
                    if (!force && delay > 0L) {
                        if (followUps > 0) wakeSoon(app, delay + 1000L, followUps - 1)
                        return
                    }
                    file.seek(0)
                    file.writeLong(now)
                    val start = if (!running(live)) RecorderService.ensureStarted(app) else null
                    val statusStart = if (statusMissing) StatusService.ensureStarted(app) else null
                    // 状态服务失联但计时仍健康时，不打断正在工作的媒体连接。
                    val rebound = if (force || !ready(live) || listenerMissing) SecureToggle.rebindListener(app) else null
                    val startText = when (start) { true -> "已接受"; false -> "被拒绝"; null -> "服务已有心跳" }
                    ServiceDiagnostics.record(app, "RECOVERY_REQUEST",
                        "$source：启动请求=$startText，状态监控启动=$statusStart，通知监听失联=$listenerMissing，重绑请求=$rebound；请求接受不代表恢复成功")
                    if (followUps > 0) wakeSoon(app, RecoveryPolicy.RETRY_MS + 1000L, followUps - 1)
                } finally { lock.release() }
            }
        } catch (e: Exception) { Log.w("LXstats", "后台恢复检查失败", e) }
    }

    fun listenerGranted(c: Context): Boolean = SecureToggle.isListenerEnabled(c)
}
