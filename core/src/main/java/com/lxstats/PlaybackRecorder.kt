package com.lxstats

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 仅采样和写入；生命周期、前台通知及恢复由 LXstats StatusService 管理 */
class PlaybackRecorder(private val context: Context, private val onStatus: (String) -> Unit) {
    private lateinit var thread: HandlerThread
    private lateinit var worker: Handler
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
    private var countedAt = 0L
    private var lastPublishedStatus = ""
    private var lastNotificationText = ""
    private var recoveringFromGap = false
    @Volatile private var stopping = false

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

    fun start() {
        thread = HandlerThread("lxstats-playback").apply { start() }
        worker = Handler(thread.looper)
        db = StatsDb(context)
        store = RecordingStore(context)
        sessions = context.getSystemService(MediaSessionManager::class.java)
        wakeLock = context.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "${context.packageName}:recording")
            .apply { setReferenceCounted(false) }
        worker.post {
            try {
                val previous = db.readLive()
                countedAt = previous?.countedAt ?: 0L
                recoveringFromGap = previous != null
                session = store.restore()
                diagnostic("SERVICE_CREATED", "LXstats 前台状态服务创建；未知停机间隔不补记")
            } catch (e: Exception) {
                Log.e("LXstats", "恢复统计会话失败", e)
            } finally {
                if (!stopping) worker.post(ticker)
            }
        }
    }

    fun taskRemoved() {
        worker.post { diagnostic("TASK_REMOVED", "界面被移除；LXstats 服务继续计时"); safeTick() }
    }

    fun close() {
        stopping = true
        worker.post {
            worker.removeCallbacksAndMessages(null)
            detachController()
            if (subscribed) try { sessions.removeOnActiveSessionsChangedListener(sessionsChanged) } catch (_: Exception) { }
            releaseWakeLock()
            diagnostic("SERVICE_DESTROYED", "LXstats 状态服务停止；不清空统计")
            db.writeLive(LiveRow(SystemClock.elapsedRealtime(), false, "SERVICE_STOPPED", title, artist,
                session?.ms ?: 0L, StatsConfig.TARGET_PACKAGE, 0L, lastPosition, 1f,
                stopReason, countedAt = countedAt))
            store.close()
            db.close()
            thread.quitSafely()
        }
    }

    private fun detachController() {
        try { controller?.unregisterCallback(callback) } catch (_: Exception) { }
        controller = null
    }

    private fun safeTick() {
        if (stopping) return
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
        if (!com.lxstats.runtime.settings.SettingsRepository.settings.value.recordingEnabled || !MediaAccess.granted(context)) {
            releaseWakeLock()
            stopReason = "通知使用权已关闭，计时已停止"
            publish(false, "SERVICE_STOPPED", 0L, -1L, 1f, stopReason)
            com.lxstats.runtime.service.StatusService.stop()
            return
        }
        val component = ComponentName(context, StatsListenerService::class.java)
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
            StatsListenerService.requestSystemRebind(context)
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

    private fun publish(connected: Boolean, state: String, duration: Long, position: Long, speed: Float, debug: String) {
        val live = LiveRow(SystemClock.elapsedRealtime(), connected, state, title, artist,
            session?.ms ?: 0L, controller?.packageName ?: StatsConfig.TARGET_PACKAGE,
            duration, position, speed, debug, countedAt = countedAt)
        val recordingStatus = RecordingStatus.resolve(live, true, live.writtenAt)
        val status = "$connected:$state:$title:$artist:$recordingStatus"
        if (status != lastPublishedStatus) {
            diagnostic("MEDIA_STATE", "${recordingStatus.label}；$debug")
            lastPublishedStatus = status
        }
        db.writeLive(live)
        val text = recordingStatus.label + if (title.isBlank()) "" else " · $title"
        if (text != lastNotificationText) {
            lastNotificationText = text
            onStatus(text)
        }
    }
}
