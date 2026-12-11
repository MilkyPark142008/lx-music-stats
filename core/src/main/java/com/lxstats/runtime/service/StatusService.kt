package com.lxstats.runtime.service
import android.app.Service
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.lxstats.MediaAccess
import com.lxstats.PlaybackRecorder
import com.lxstats.runtime.app
import com.lxstats.runtime.settings.SettingsRepository
class StatusService : Service() {
    private var recorder: PlaybackRecorder? = null
    @Volatile private var active = false
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var text = "正在连接 LX Music"
    private fun notification() = Notification.Builder(this, "lxstats_status")
        .setContentTitle("LXstats · 听歌统计").setContentText(text)
        .setSmallIcon(android.R.drawable.ic_media_play).setOnlyAlertOnce(true).setOngoing(true)
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, com.lxstats.MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)).build()
    override fun onCreate() {
        super.onCreate()
        try {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel("lxstats_status", "LXstats 常驻听歌统计", NotificationManager.IMPORTANCE_LOW))
            if (Build.VERSION.SDK_INT >= 34) startForeground(1001, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(1001, notification())
            running = true
            active = true
            recorder = PlaybackRecorder(this) { next ->
                mainHandler.post {
                    if (!active) return@post
                    text = next
                    if (Build.VERSION.SDK_INT < 33 || checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED)
                        getSystemService(NotificationManager::class.java).notify(1001, notification())
                }
            }.also { it.start() }
        } catch (e: Exception) {
            running = false
            com.lxstats.runtime.logging.LogUtils.e("LXstats 前台服务创建失败", e)
            stopSelf()
        }
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!SettingsRepository.settings.value.recordingEnabled || !MediaAccess.granted(this)) {
            stopSelf(); return START_NOT_STICKY
        }
        return if (running) START_STICKY else START_NOT_STICKY
    }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onTaskRemoved(rootIntent: Intent?) { recorder?.taskRemoved(); super.onTaskRemoved(rootIntent) }
    override fun onDestroy() {
        active = false
        running = false
        mainHandler.removeCallbacksAndMessages(null)
        recorder?.close(); recorder = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
    companion object {
        @Volatile var running = false
            private set
        private var lastAutoStart = 0L
        val needRestart get() = SettingsRepository.settings.value.recordingEnabled && !running && MediaAccess.granted(app)
        fun start() { app.startForegroundService(Intent(app, StatusService::class.java)) }
        fun stop() { app.stopService(Intent(app, StatusService::class.java)) }
        fun autoStart() {
            if (System.currentTimeMillis() - lastAutoStart < 1000 || !needRestart) return
            lastAutoStart = System.currentTimeMillis()
            try { start() } catch (e: Exception) {
                com.lxstats.runtime.logging.LogUtils.e("LXstats 服务启动被系统拒绝", e)
                com.lxstats.runtime.priv.RuntimeServiceControl.startForegroundFromPrivilege()
            }
        }
    }
}
