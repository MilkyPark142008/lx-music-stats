package com.lxstats

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.Log

/** 可选独立前台监控进程：只检查健康状态和请求恢复，不采集媒体、不写听歌时长。 */
class StatusService : Service() {
    private var thread: HandlerThread? = null
    private var worker: Handler? = null
    private val recorderBinding by lazy { RecorderBinding(this, "status") }
    private var foreground = false
    @Volatile private var stopping = false
    private var lastText = ""

    companion object {
        const val CHANNEL_ID = "lxstats_status"
        const val NOTIFICATION_ID = 1002

        fun ensureStarted(context: Context): Boolean {
            if (!ServiceHealth.persistentNotificationEnabled(context) || !KeepAlive.listenerGranted(context)) return false
            // 可见界面的显式启动也允许重新送达 onStartCommand；自动 pulse 已检查新鲜度并节流。
            return try {
                context.startForegroundService(Intent(context, StatusService::class.java))
                true // 请求接受不代表已在线。
            } catch (e: Exception) {
                ServiceDiagnostics.failure(context, "STATUS_START_REJECTED", "状态前台服务启动被拒绝，需检查后台启动/电池策略", e)
                false
            }
        }

        fun stop(context: Context) {
            try { context.stopService(Intent(context, StatusService::class.java)) }
            catch (e: Exception) { Log.w("LXstats", "停止状态服务失败", e) }
        }
    }

    private val check = object : Runnable {
        override fun run() {
            if (stopping) return
            try {
                if (!ServiceHealth.persistentNotificationEnabled(this@StatusService)) {
                    stopSelf() // 关闭可选状态通知不能取消计时服务的周期兜底。
                    return
                }
                if (!KeepAlive.listenerGranted(this@StatusService)) {
                    KeepAlive.cancel(this@StatusService)
                    stopSelf()
                    return
                }
                recorderBinding.maintain(true)
                ServiceHealth.beat(this@StatusService, ServiceHealth.STATUS, true)
                KeepAlive.pulse(this@StatusService, source = "status-heartbeat")
                val live = StatsDb(this@StatusService).use { it.readLive() }
                val status = RecordingStatus.resolve(live, KeepAlive.running(live), System.currentTimeMillis()).label
                val binding = if (ServiceHealth.online(this@StatusService, ServiceHealth.STATUS_BINDING)) "计时绑定已连接" else "计时绑定未确认"
                val text = "$status · $binding · ${ServiceHealth.guardLabel(this@StatusService)}"
                if (text != lastText) {
                    ServiceDiagnostics.record(this@StatusService, "HEALTH_STATE", text)
                    updateNotification(text)
                    lastText = text
                    StatsTileService.requestRefresh(this@StatusService)
                }
            } catch (e: Exception) { Log.w("LXstats", "状态监控失败，将稍后复查", e) }
            if (!stopping) worker?.postDelayed(this, ServiceHealth.CHECK_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        // 先提升前台，再访问数据库；失败时不运行 ticker、不请求立即拉起。
        try {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "LXstats 常驻状态与服务守护", NotificationManager.IMPORTANCE_LOW))
            val notification = notification("正在检查计时与守护状态")
            if (Build.VERSION.SDK_INT >= 34)
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(NOTIFICATION_ID, notification)
            foreground = true
        } catch (e: Exception) {
            ServiceDiagnostics.failure(this, "STATUS_FOREGROUND_FAILED", "状态服务前台提升失败", e)
            stopSelf()
            return
        }
        thread = HandlerThread("lxstats-status").apply { start() }
        worker = Handler(thread!!.looper)
        worker?.post {
            ServiceDiagnostics.record(this, "STATUS_CREATED", "常驻状态监控启动，pid=${android.os.Process.myPid()}")
            KeepAlive.schedule(this)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!foreground || !ServiceHealth.persistentNotificationEnabled(this) || !KeepAlive.listenerGranted(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        worker?.removeCallbacks(check)
        worker?.post(check)
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTaskRemoved(rootIntent: Intent?) {
        KeepAlive.wakeSoon(this)
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        stopping = true
        recorderBinding.close()
        worker?.removeCallbacksAndMessages(null)
        worker?.post {
            ServiceHealth.beat(this, ServiceHealth.STATUS, false)
            ServiceDiagnostics.record(this, "STATUS_DESTROYED", "常驻状态监控停止；不在销毁回调中快速重启")
            StatsTileService.requestRefresh(this)
        }
        thread?.quitSafely()
        if (foreground) stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun notification(text: String): Notification {
        val settings = PendingIntent.getActivity(this, 1002, Intent(this, SettingsActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val reconnect = PendingIntent.getActivity(this, 1003,
            Intent(this, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_RECONNECT, true),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_guard).setContentTitle("LXstats · 常驻状态守护")
            .setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(settings).setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true).setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "检查并重连", reconnect).build()).build()
    }

    private fun updateNotification(text: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        if (!foreground || stopping) return
        try { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text)) }
        catch (e: Exception) { Log.w("LXstats", "更新保活通知失败", e) }
    }
}
