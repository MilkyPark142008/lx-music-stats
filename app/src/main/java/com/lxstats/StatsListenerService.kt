package com.lxstats

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class StatsListenerService : NotificationListenerService() {

    private lateinit var db: StatsDb
    private val handler = Handler(Looper.getMainLooper())
    private var controller: MediaController? = null
    private var callback: MediaController.Callback? = null
    private var tickerOn = false
    private var rescanTicks = 0

    private var curKey: String? = null
    private var curTitle = ""
    private var curArtist = ""
    private var curDate = ""
    private var curStartedAt = ""
    private var curSessionMs = 0L
    private var pendingMs = 0L
    private var counted = false
    private var lastTickElapsed = 0L
    private var lastPosMs = 0L

    companion object {
        @Volatile var debugSnapshot: String = ""
        /** 当前这一首已累计的真实播放毫秒（含尚未落盘的部分），供界面秒级显示 */
        @Volatile var liveSessionMs: Long = 0L
        @Volatile var liveTitle: String = ""
        @Volatile var liveArtist: String = ""
        @Volatile var liveState: String = "NONE"

        /** 会话不可用时的提示（权限未开 / 找不到 LX Music 等） */
        fun setError(text: String) {
            debugSnapshot = text
        }

        /** 每 tick 都会调用，界面读到的永远是最新值 */
        internal fun publish(
            pkg: String, title: String, artist: String, duration: Long,
            pos: Long, speed: Float, state: String, sessionMs: Long
        ) {
            liveTitle = title
            liveArtist = artist
            liveState = state
            liveSessionMs = sessionMs
            debugSnapshot = buildString {
                append("包名：").append(pkg).append('\n')
                append("歌名：").append(title).append('\n')
                append("歌手：").append(artist).append('\n')
                append("歌曲总时长：").append(duration).append(" ms\n")
                append("状态：").append(state)
                append("  进度：").append(pos).append(" ms")
                append("  倍速：").append(speed).append('\n')
                append("本首已记：").append(sessionMs).append(" ms")
            }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        db = StatsDb(this)
        startForegroundCompat()
        attachController()
        startTicker()
    }

    override fun onListenerDisconnected() {
        finishTrack()
        detachController()
        stopTicker()
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        if (::db.isInitialized) finishTrack()
        detachController()
        stopTicker()
        super.onDestroy()
    }

    private fun startForegroundCompat() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(StatsConfig.CHANNEL_ID, "LXstats", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val builder: Notification.Builder =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                Notification.Builder(this, StatsConfig.CHANNEL_ID)
            else
                Notification.Builder(this)
        builder.setContentTitle("LXstats 运行中")
            .setContentText("正在记录 LX Music 播放时长")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(pi)
            .setOngoing(true)
        startForeground(StatsConfig.FG_NOTIFICATION_ID, builder.build())
    }

    private fun attachController() {
        try {
            val msm = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            val sessions = msm.getActiveSessions(ComponentName(this, StatsListenerService::class.java))
            val candidates = sessions.filter { it.packageName == StatsConfig.TARGET_PACKAGE }
            val target = candidates.firstOrNull {
                it.playbackState?.state == PlaybackState.STATE_PLAYING
            } ?: candidates.firstOrNull()

            if (target == null) {
                setError(buildString {
                    append("未发现 LX Music 媒体会话。\n")
                    append("请先在 LX Music 里播放一首歌。\n")
                    append("当前活跃会话：\n")
                    if (sessions.isEmpty()) append("（无）\n")
                    sessions.forEach {
                        append(it.packageName).append("  state=").append(it.playbackState?.state).append('\n')
                    }
                })
                return
            }

            if (target !== controller) {
                detachController()
                controller = target
                val cb = object : MediaController.Callback() {
                    override fun onPlaybackStateChanged(state: PlaybackState?) = syncFromController()
                    override fun onMetadataChanged(metadata: MediaMetadata?) = syncFromController()
                    override fun onSessionDestroyed() {
                        controller = null
                        setError("媒体会话已销毁，等待 LX Music 重新播放")
                    }
                }
                target.registerCallback(cb, handler)
                callback = cb
            }
            syncFromController()
        } catch (e: SecurityException) {
            setError("通知监听权限未生效。\n请去「设置与权限」开启「通知使用权」。")
        } catch (e: Exception) {
            setError("读取媒体会话失败：${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun detachController() {
        callback?.let { controller?.unregisterCallback(it) }
        callback = null
        controller = null
    }

    private fun syncFromController() {
        val c = controller ?: return
        val md = c.metadata
        val st = c.playbackState
        val title = md?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: ""
        val artist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: ""
        val durMs = if (md?.containsKey(MediaMetadata.METADATA_KEY_DURATION) == true)
            md.getLong(MediaMetadata.METADATA_KEY_DURATION) else 0L
        val key = "$title\u0000$artist"

        if (title.isNotBlank() && key != curKey) {
            finishTrack()
            curKey = key
            curTitle = title
            curArtist = artist
            curDate = db.today()
            curStartedAt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date())
            curSessionMs = 0L
            pendingMs = 0L
            counted = false
            lastTickElapsed = SystemClock.elapsedRealtime()
            lastPosMs = st?.position ?: 0L
        }

        publish(
            c.packageName, title, artist, durMs,
            st?.position ?: 0L,
            if ((st?.playbackSpeed ?: 0f) > 0f) st?.playbackSpeed ?: 1f else 1f,
            stateName(st?.state),
            curSessionMs + pendingMs
        )
    }

    private fun stateName(state: Int?): String = when (state) {
        PlaybackState.STATE_PLAYING -> "PLAYING"
        PlaybackState.STATE_PAUSED -> "PAUSED"
        PlaybackState.STATE_BUFFERING -> "BUFFERING"
        PlaybackState.STATE_STOPPED -> "STOPPED"
        PlaybackState.STATE_NONE -> "NONE"
        else -> "UNKNOWN($state)"
    }

    private fun startTicker() {
        if (tickerOn) return
        tickerOn = true
        lastTickElapsed = SystemClock.elapsedRealtime()
        handler.post(tickRunnable)
    }

    private fun stopTicker() {
        tickerOn = false
        handler.removeCallbacks(tickRunnable)
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!tickerOn) return
            tickOnce()
            rescanTicks++
            if (rescanTicks * StatsConfig.TICK_MS >= StatsConfig.RESCAN_MS) {
                rescanTicks = 0
                attachController()
            }
            handler.postDelayed(this, StatsConfig.TICK_MS)
        }
    }

    private fun tickOnce() {
        val c = controller
        val st = c?.playbackState
        val now = SystemClock.elapsedRealtime()
        val dt = now - lastTickElapsed
        val pos = st?.position ?: 0L
        val speed = if ((st?.playbackSpeed ?: 0f) > 0f) st!!.playbackSpeed else 1f
        val isPlaying = st?.state == PlaybackState.STATE_PLAYING
        lastTickElapsed = now

        val key = curKey
        if (key != null && st != null) {
            val expected = lastPosMs + (dt * speed).toLong()
            val jumped = pos < lastPosMs - 1500L || pos > expected + StatsConfig.SEEK_TOLERANCE_MS
            lastPosMs = pos

            if (isPlaying && !jumped && dt > 0 && dt <= StatsConfig.MAX_TICK_MS) {
                if (!counted) {
                    db.bumpPlayCount(curDate, key, curTitle, curArtist)
                    counted = true
                }
                pendingMs += dt
                // 每拍落盘：界面每秒读 DB 就能看到「今日 / 累计」实时增长
                flush()
            }
        } else {
            lastPosMs = pos
        }

        // 无论是否在播放，都把最新状态推给界面（暂停/切歌也能立刻看到）
        if (c != null) {
            val md = c.metadata
            val title = md?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: curTitle
            val artist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: curArtist
            val dur = if (md?.containsKey(MediaMetadata.METADATA_KEY_DURATION) == true)
                md.getLong(MediaMetadata.METADATA_KEY_DURATION) else 0L
            publish(
                c.packageName, title, artist, dur, pos, speed,
                stateName(st?.state), curSessionMs + pendingMs
            )
        }
    }

    private fun flush() {
        val key = curKey ?: return
        if (pendingMs <= 0) return
        db.addDuration(curDate, key, curTitle, curArtist, pendingMs)
        curSessionMs += pendingMs
        pendingMs = 0L
    }

    private fun finishTrack() {
        flush()
        if (curKey != null && curSessionMs > 0) {
            db.addEvent(curDate, curStartedAt, curTitle, curArtist, curSessionMs)
        }
        curKey = null
        curSessionMs = 0L
        counted = false
    }
}
