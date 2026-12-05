package com.lxstats

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log

/** 系统绑定的快捷入口；只在系统让磁贴监听时检查，不能假定添加磁贴就永久驻留。 */
class StatsTileService : TileService() {
    private var thread: HandlerThread? = null
    private var worker: Handler? = null
    @Volatile private var listening = false

    companion object {
        fun requestRefresh(context: Context) {
            try { requestListeningState(context, ComponentName(context, StatsTileService::class.java)) }
            catch (e: Exception) { Log.w("LXstats", "请求磁贴刷新失败", e) }
        }
    }

    private val check = object : Runnable {
        override fun run() {
            if (!listening) return
            try {
                KeepAlive.pulse(this@StatsTileService, source = "tile-heartbeat")
                refreshTile()
            } catch (e: Exception) { Log.w("LXstats", "磁贴健康检查失败", e) }
            if (listening) worker?.postDelayed(this, ServiceHealth.CHECK_MS)
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        if (listening) return
        listening = true
        thread = HandlerThread("lxstats-tile").apply { start() }
        worker = Handler(thread!!.looper)
        worker?.post(check)
    }

    override fun onStopListening() {
        stopChecks()
        super.onStopListening()
    }

    override fun onTileRemoved() {
        stopChecks() // 移除磁贴不停止计时，也不改变用户的保活开关。
        super.onTileRemoved()
    }

    override fun onDestroy() {
        stopChecks()
        super.onDestroy()
    }

    private fun stopChecks() {
        listening = false
        worker?.removeCallbacksAndMessages(null)
        thread?.quitSafely()
        worker = null
        thread = null
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) unlockAndRun { openReconnect() } else openReconnect()
    }

    private fun openReconnect() {
        // 打开可见 Activity 后启动服务并等待新心跳；不把 API 请求接受直接显示为恢复。
        val intent = Intent(this, SettingsActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(SettingsActivity.EXTRA_RECONNECT, true)
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(PendingIntent.getActivity(this, 1004, intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
        } catch (e: Exception) { Log.w("LXstats", "打开磁贴重连页面失败", e) }
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val granted = KeepAlive.listenerGranted(this)
        val live = StatsDb(this).use { it.readLive() }
        val ready = granted && KeepAlive.ready(live)
        tile.state = if (ready) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.stats_tile_label)
        if (Build.VERSION.SDK_INT >= 29) {
            tile.subtitle = if (!granted) "需通知使用权" else
                RecordingStatus.resolve(live, KeepAlive.running(live), System.currentTimeMillis()).label
        }
        tile.contentDescription = "${tile.label}，${if (ready) "计时服务已就绪" else "点击检查并重连"}，${ServiceHealth.guardLabel(this)}"
        tile.updateTile()
    }
}
