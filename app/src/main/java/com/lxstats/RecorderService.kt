package com.lxstats

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 真正的 started + sticky 前台服务。界面、监听器重绑与计时生命周期解耦。 */
class RecorderService : Service() {
    private lateinit var thread: HandlerThread
    private lateinit var worker: Handler
    private var healthThread: HandlerThread? = null
    private var healthWorker: Handler? = null
    private val serviceBinder = android.os.Binder()
    private lateinit var db: StatsDb
    private lateinit var store: RecordingStore
    private lateinit var sessions: MediaSessionManager
    private lateinit var wakeLock: PowerManager.WakeLock
    private var controller: MediaController? = null
    private var subscribed = false
    private var session: RecordingRow? = null
    private var restorePending = true
    private var key: String? = null
    private var title = ""
    private var artist = ""
    private var date = ""
    private var startedAt = ""
    private var lastTick = 0L
    private var lastPosition = -1L
    private var lastState: Int? = null
    private var lastSpeed = 1f
    private var wakeRenewedAt = 0L
    private var missingSince = 0L
    private var stopReason = "计时服务已停止；请检查通知使用权或等待系统恢复"
    private var foregroundError = ""
    private var countedAt = 0L
    private var lastMediaRecoveryAt = 0L
    private var lastPublishedStatus = ""
    private var lastNotificationText = ""
    private var recoveringFromGap = false
    @Volatile private var stopping = false

    companion object {
        fun ensureStarted(context: Context): Boolean {
            if (!SecureToggle.isListenerEnabled(context)) return false
            return try {
                context.startForegroundService(Intent(context, RecorderService::class.java))
                true
            } catch (e: Exception) {
                ServiceDiagnostics.failure(context, "START_REJECTED", "计时前台服务启动被拒绝，绑定/心跳仍需核验", e)
                false
            }
        }
    }

    private val sessionsChanged = MediaSessionManager.OnActiveSessionsChangedListener { safeTick() }
    private val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = safeTick()
        override fun onMetadataChanged(metadata: MediaMetadata?) = safeTick()
        override fun onSessionDestroyed() {
            detachController()
            safeTick()
        }
    }
    private val ticker = object : Runnable {
        override fun run() {
            if (stopping) return
            try { safeTick() }
            finally { if (!stopping) worker.postDelayed(this, StatsConfig.TICK_MS) }
        }
    }

    private val healthCheck = object : Runnable {
        override fun run() {
            if (stopping || foregroundError.isNotBlank()) return
            try {
                // 独立线程：状态库/文件锁/启动请求不再占用每秒采样线程。
                KeepAlive.pulse(this@RecorderService, source = "recorder-health-check")
            } catch (e: Exception) { Log.w("LXstats", "引擎健康检查失败，下次继续", e) }
            finally { if (!stopping) healthWorker?.postDelayed(this, ServiceHealth.CHECK_MS) }
        }
    }

    override fun onCreate() {
        super.onCreate()
        startNotification() // 必须在系统规定的时间内提升为前台服务，不能等数据库/媒体查询。
        thread = HandlerThread("lxstats-recorder").apply { start() }
        worker = Handler(thread.looper)
        db = StatsDb(this)
        store = RecordingStore(this)
        sessions = getSystemService(MediaSessionManager::class.java)
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:recording")
            .apply { setReferenceCounted(false) }
        worker.post {
            try {
                val previous = db.readLive()
                countedAt = previous?.countedAt ?: 0L
                recoveringFromGap = previous != null
                if (recoveringFromGap) {
                    diagnostic("RECORDING_GAP", "计时服务重新创建；上次心跳=${previous?.writtenAt}，有效计时=$countedAt。无法核实两次服务之间的间隔，不补记。")
                    ServiceDiagnostics.collectPreviousExit(this)
                }
                diagnostic("SERVICE_CREATED", "独立计时服务启动，pid=${android.os.Process.myPid()}；前台提升=${foregroundError.isBlank()}")
                try { session = store.restore() } catch (e: Exception) { Log.w("LXstats", "恢复会话失败", e) }
                if (foregroundError.isNotBlank()) publish(false, "SERVICE_STOPPED", 0L, -1L, 0f, foregroundError)
            } catch (e: Exception) { Log.e("LXstats", "初始化诊断失败，计时仍继续尝试", e) }
            finally {
                if (!stopping && foregroundError.isBlank()) {
                    worker.removeCallbacks(ticker)
                    worker.post(ticker)
                }
            }
        }
        KeepAlive.schedule(this)
        if (foregroundError.isBlank()) {
            healthThread = HandlerThread("lxstats-recorder-health").apply { start() }
            healthWorker = Handler(healthThread!!.looper)
            healthWorker?.postDelayed(healthCheck, ServiceHealth.CHECK_MS)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (foregroundError.isNotBlank()) {
            stopSelf()
            return START_NOT_STICKY
        }
        worker.post {
            if (intent == null) diagnostic("STICKY_RESTART", "系统重新创建 sticky 服务，不补记停机间隔")
            // 重送命令修复 ticker 掉队，并去重，不能启动多条采样循环。
            worker.removeCallbacks(ticker)
            worker.post(ticker)
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? =
        if (foregroundError.isBlank() && !stopping && SecureToggle.isListenerEnabled(this)) serviceBinder else null

    override fun onTaskRemoved(rootIntent: Intent?) {
        // 只移除界面任务不应停止 started service；先登记兜底，回调不保证在强杀前完成。
        KeepAlive.wakeSoon(this)
        worker.post {
            diagnostic("TASK_REMOVED", "最近任务被划掉；计时服务未主动停止，执行一次媒体检查")
            safeTick()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        stopping = true
        healthWorker?.removeCallbacksAndMessages(null)
        healthThread?.quitSafely()
        worker.post {
            worker.removeCallbacksAndMessages(null)
            detachController()
            if (subscribed) try { sessions.removeOnActiveSessionsChangedListener(sessionsChanged) } catch (_: Exception) { }
            releaseWakeLock()
            diagnostic("SERVICE_DESTROYED", "收到服务销毁回调；${if (foregroundError.isBlank()) stopReason else foregroundError}")
            // 明细每拍已提交；不清除 active_recording，系统重启服务可接续，不重复计次。
            try { db.writeLive(LiveRow(SystemClock.elapsedRealtime(), false, "SERVICE_STOPPED", title, artist,
                session?.ms ?: 0L, StatsConfig.TARGET_PACKAGE, 0L, lastPosition, 1f,
                if (foregroundError.isNotBlank()) foregroundError else stopReason, countedAt = countedAt)) } catch (_: Exception) { }
            store.close()
            db.close()
            thread.quitSafely()
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        // 权限撤销/前台提升失败时不登记反复唤醒；系统正常回收交给 sticky/周期守护。
        super.onDestroy()
    }

    private fun notification(text: String): Notification {
        val pending = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, StatsConfig.CHANNEL_ID)
            .setContentTitle("LXstats · 后台听歌统计")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_media_play).setContentIntent(pending)
            .setOngoing(true).setOnlyAlertOnce(true).build()
    }

    private fun startNotification() {
        try {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(
                StatsConfig.CHANNEL_ID, "LXstats 后台计时", NotificationManager.IMPORTANCE_LOW
            ))
            val notification = notification("正在连接媒体会话；划掉界面不主动停止统计")
            if (Build.VERSION.SDK_INT >= 34)
                startForeground(StatsConfig.FG_NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(StatsConfig.FG_NOTIFICATION_ID, notification)
        } catch (e: Exception) {
            foregroundError = "前台通知启动失败：${e.javaClass.simpleName}，后台可靠性受影响"
            ServiceDiagnostics.failure(this, "RECORDER_FOREGROUND_FAILED", foregroundError, e)
            // 没有成功提升前台的 started service 必须停止，避免五秒后系统强制崩溃。
            stopSelf()
        }
    }

    private fun detachController() {
        try { controller?.unregisterCallback(callback) } catch (_: Exception) { }
        controller = null
    }

    private fun safeTick() {
        if (stopping || foregroundError.isNotBlank()) return
        try { tick() } catch (e: Exception) {
            try { releaseWakeLock() } catch (_: Exception) { }
            lastTick = 0L
            lastState = null
            recoveringFromGap = true
            try { publish(false, "ERROR", 0L, -1L, 1f, "计时异常：${e.javaClass.simpleName}: ${e.message}") } catch (_: Exception) { }
            Log.e("LXstats", "计时失败，将自动重试", e)
        }
    }

    private fun tick() {
        if (!SecureToggle.isListenerEnabled(this)) {
            releaseWakeLock()
            stopReason = "通知使用权已关闭，计时已停止"
            publish(false, "SERVICE_STOPPED", 0L, -1L, 1f, stopReason)
            KeepAlive.cancel(this)
            stopSelf()
            return
        }
        val component = ComponentName(this, StatsListenerService::class.java)
        val active = try {
            if (!subscribed) {
                sessions.addOnActiveSessionsChangedListener(sessionsChanged, component, worker)
                subscribed = true
            }
            sessions.getActiveSessions(component)
        } catch (e: SecurityException) {
            if (subscribed) try { sessions.removeOnActiveSessionsChangedListener(sessionsChanged) } catch (_: Exception) { }
            subscribed = false
            detachController()
            releaseWakeLock()
            if (lastState == PlaybackState.STATE_PLAYING) recoveringFromGap = true
            lastState = null
            lastTick = 0L
            publish(false, "NONE", 0L, -1L, 1f, "媒体访问暂不可用；已授权仍可能需系统重绑，自动恢复请求受节流限制")
            requestMediaRecovery()
            return
        }
        val candidates = active.filter { it.packageName == StatsConfig.TARGET_PACKAGE || it.packageName.startsWith("cn.toside.music.") }
        val target = candidates.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: candidates.firstOrNull { it.sessionToken == controller?.sessionToken } ?: candidates.firstOrNull()
        if (target?.sessionToken != controller?.sessionToken) {
            detachController()
            controller = target
            target?.registerCallback(callback, worker)
            // 会话 token 变化时不把不可验证的间隔补记；同曲累计仍保留。
            lastTick = 0L
            lastState = null
        }
        val now = SystemClock.elapsedRealtime()
        val dt = if (lastTick > 0L) now - lastTick else 0L
        if (dt > StatsConfig.MAX_TICK_MS && lastState == PlaybackState.STATE_PLAYING) {
            recoveringFromGap = true
            diagnostic("SAMPLING_GAP", "播放采样间隔 ${dt}ms，疑似调度延迟/冻结；该间隔不补记，重新建立基线")
        }
        lastTick = now
        if (target == null) {
            releaseWakeLock()
            lastState = null
            if (missingSince == 0L) missingSince = now
            if (now - missingSince >= 30_000L && key != null) endSession()
            publish(true, "NONE", 0L, -1L, 1f, "等待 LX Music 播放，后台监听已就绪")
            return
        }
        missingSince = 0L
        val metadata = target.metadata
        val state = target.playbackState
        val newTitle = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() } ?: "（未知歌曲）"
        val newArtist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: ""
        val duration = metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.coerceAtLeast(0L) ?: 0L
        val speed = state?.playbackSpeed ?: 0f
        val playing = state?.state == PlaybackState.STATE_PLAYING && speed.isFinite() && speed > 0f
        val position = PlaybackTiming.position(state?.position ?: -1L,
            state?.lastPositionUpdateTime ?: 0L, now, playing, speed, duration)
        val newKey = "$newTitle\u0000$newArtist"
        if (restorePending) {
            restorePending = false
            val previous = session
            // 只接续短时间内且进度没有明显回退的同曲；停机期间一律不补时长。
            if (previous != null && previous.key == newKey &&
                System.currentTimeMillis() - previous.lastSeenAt in 0L..120_000L &&
                (state?.lastPositionUpdateTime ?: 0L) <= now &&
                previous.startedAt.isNotBlank() &&
                (position < 0L || previous.lastPosition < 0L || position >= previous.lastPosition - 1500L)) {
                key = previous.key
                date = previous.date
                startedAt = previous.startedAt
            } else {
                store.clear()
                session = null
            }
        }
        val changed = key != newKey
        val decision = PlaybackTiming.interval(dt, lastPosition, position, speed, duration,
            lastState == PlaybackState.STATE_PLAYING, lastState == PlaybackState.STATE_STOPPED,
            playing, changed || speed != lastSpeed)
        if (changed || decision.restarted) {
            endSession()
            key = newKey
            date = db.today()
            startedAt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date())
        }
        title = newTitle
        artist = newArtist
        val wallNow = System.currentTimeMillis()
        if (decision.elapsedMs > 0L) {
            session = store.append(session, newKey, title, artist, date, startedAt,
                decision.elapsedMs, position, wallNow)
            countedAt = wallNow
            if (recoveringFromGap) {
                diagnostic("RECORDING_RESUMED", "已确认新的有效计时，恢复记录；先前未知中断未补记")
                recoveringFromGap = false
            }
        } else session?.let {
            store.checkpoint(it, position, wallNow)
            session = it.copy(lastPosition = position, lastSeenAt = wallNow)
        }
        lastPosition = position
        lastSpeed = speed
        lastState = if (playing) PlaybackState.STATE_PLAYING else if (state?.state == PlaybackState.STATE_PLAYING) PlaybackState.STATE_PAUSED else state?.state
        if (playing && (duration <= 0L || position < 0L || position < duration)) {
            // 仅播放时持有有超时的局部唤醒锁，锁屏时 CPU 不休眠；暂停后立即释放。
            // 若进程冻结未续租，锁会在 60 秒后自行释放，避免无限耗电。
            if (!wakeLock.isHeld || now - wakeRenewedAt >= 30_000L) {
                if (wakeLock.isHeld) wakeLock.release()
                wakeLock.acquire(60_000L)
                wakeRenewedAt = now
            }
        } else releaseWakeLock()
        val stateName = when (state?.state) {
            PlaybackState.STATE_PLAYING -> if (playing) "PLAYING" else "PAUSED"
            PlaybackState.STATE_PAUSED -> "PAUSED"
            PlaybackState.STATE_BUFFERING -> "BUFFERING"
            PlaybackState.STATE_STOPPED -> "STOPPED"
            else -> "NONE"
        }
        publish(true, stateName, duration, position, speed,
            "后台计时引擎运行中\n包名：${target.packageName}\n歌名：$title\n歌手：$artist\n" +
                "状态：$stateName  进度：$position ms  倍速：$speed\n本首已记：${session?.ms ?: 0L} ms")
    }

    private fun endSession() {
        store.clear()
        session = null
        key = null
        title = ""
        artist = ""
    }

    private fun releaseWakeLock() {
        if (wakeLock.isHeld) wakeLock.release()
        wakeRenewedAt = 0L
    }

    private fun diagnostic(kind: String, detail: String) {
        try { db.recordDiagnostic(kind, detail) }
        catch (e: Exception) { Log.w("LXstats", "保存服务诊断失败", e) }
    }

    /** 引擎仍活着但媒体访问失效时自己请求恢复，无需首页或可选无障碍在线。 */
    private fun requestMediaRecovery() {
        val now = SystemClock.elapsedRealtime()
        if (lastMediaRecoveryAt > 0L && now - lastMediaRecoveryAt < RecoveryPolicy.RETRY_MS) return
        lastMediaRecoveryAt = now
        healthWorker?.post { KeepAlive.pulse(this, source = "recorder-media-unavailable") }
    }

    private fun publish(connected: Boolean, state: String, duration: Long, position: Long, speed: Float, debug: String) {
        val live = LiveRow(SystemClock.elapsedRealtime(), connected, state, title, artist,
            session?.ms ?: 0L, controller?.packageName ?: StatsConfig.TARGET_PACKAGE,
            duration, position, speed, if (foregroundError.isBlank()) debug else "$foregroundError\n$debug",
            countedAt = countedAt)
        val recordingStatus = RecordingStatus.resolve(live, true, live.writtenAt)
        val status = "$connected:$state:$title:$artist:$recordingStatus"
        if (status != lastPublishedStatus) {
            diagnostic("MEDIA_STATE", "${recordingStatus.label}；媒体可用=$connected，状态=$state，曲目=$title；$debug")
            lastPublishedStatus = status
        }
        db.writeLive(live)
        // 普通通知权限被拒绝仍保留前台服务，但不调用需要该权限的 notify。
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        if (foregroundError.isBlank() && !stopping && state != "SERVICE_STOPPED") {
            val label = RecordingStatus.resolve(live, true, live.writtenAt).label
            val text = label + if (title.isBlank()) "" else " · $title"
            if (text != lastNotificationText) {
                try {
                    getSystemService(NotificationManager::class.java).notify(StatsConfig.FG_NOTIFICATION_ID, notification(text))
                    lastNotificationText = text
                } catch (e: Exception) { Log.w("LXstats", "更新状态通知失败", e) }
            }
        }
    }
}
