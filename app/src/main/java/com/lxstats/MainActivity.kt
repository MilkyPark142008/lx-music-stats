package com.lxstats

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

class MainActivity : Activity() {

    private lateinit var db: StatsDb
    private val handler = Handler(Looper.getMainLooper())
    private var refreshing = false
    private var diagnosticsText = ""
    private var diagnosticsRefreshAt = 0L

    private val refreshRunnable = object : Runnable {
        override fun run() {
            if (!refreshing) return
            render()
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        db = StatsDb(this)

        findViewById<Button>(R.id.btn_refresh).setOnClickListener { render() }
        findViewById<Button>(R.id.btn_export).setOnClickListener { button ->
            button.isEnabled = false
            val app = applicationContext
            Thread {
                val message = try {
                    val result = StatsDb(app).use { it.exportCsv() }
                    "已导出 ${result.files.size} 个 CSV 到\n${result.dir}"
                } catch (e: Exception) {
                    "导出失败：${e.message ?: e.javaClass.simpleName}"
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    button.isEnabled = true
                    Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                }
            }.start()
        }
        findViewById<Button>(R.id.btn_settings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        render()
    }

    override fun onResume() {
        super.onResume()
        // 在启动请求之前保留旧心跳，避免重新打开后新状态覆盖中断证据。
        val previous = db.readLive()
        val wasStale = previous != null && !KeepAlive.running(previous)
        val granted = SecureToggle.isListenerEnabled(this)
        if (granted) {
            RecorderService.ensureStarted(this) // Activity 可见时主动启动。
            StatusService.ensureStarted(this)
        }
        val app = applicationContext
        Thread {
            if (wasStale && previous != null) {
                ServiceDiagnostics.record(app, "UI_FOUND_STALE", "打开界面前服务未就绪；上次心跳=${previous.writtenAt}，有效计时=${previous.countedAt}")
                ServiceDiagnostics.collectPreviousExit(app)
            }
            KeepAlive.schedule(app)
            KeepAlive.pulse(app, source = "activity-resume", followUps = 2)
        }.start()
        diagnosticsRefreshAt = 0L
        render()
        refreshing = true
        handler.removeCallbacks(refreshRunnable)
        handler.postDelayed(refreshRunnable, 1000L)
    }

    override fun onPause() {
        refreshing = false
        handler.removeCallbacks(refreshRunnable)
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        db.close()
        super.onDestroy()
    }

    private fun render() {
        // 计时服务在 :stats 进程，静态变量读不到；统一从 live 表取实时状态
        val live = db.readLive()
        val svcAlive = KeepAlive.ready(live)

        findViewById<TextView>(R.id.tv_today).text = fmt(db.todayMsByDate())
        findViewById<TextView>(R.id.tv_total).text = fmt(db.totalMs())
        findViewById<TextView>(R.id.tv_plays).text = db.totalPlays().toString()

        val status = RecordingStatus.resolve(live, KeepAlive.running(live), System.currentTimeMillis())
        val recording = status == RecordingStatus.State.RECORDING
        findViewById<TextView>(R.id.tv_live_badge).apply {
            text = (if (recording) "● " else "○ ") + status.label
            setBackgroundResource(if (recording) R.drawable.badge_ok else R.drawable.badge_neutral)
        }
        findViewById<TextView>(R.id.tv_live_title).text =
            if (live == null || live.title.isBlank()) "（等待 LX Music 播放）"
            else "${live.title}  ·  ${live.artist}"
        findViewById<TextView>(R.id.tv_live_ms).text = fmt(live?.sessionMs ?: 0L)

        findViewById<TextView>(R.id.tv_days).text = buildString {
            val days = db.dayRows()
            if (days.isEmpty()) append("（暂无记录）")
            days.take(30).forEach { append(it.date).append("     ").append(fmt(it.ms)).append('\n') }
        }.trimEnd()

        findViewById<TextView>(R.id.tv_tracks).text = buildString {
            val tracks = db.trackRows()
            if (tracks.isEmpty()) append("（暂无记录）")
            tracks.take(20).forEach {
                append(it.title).append(" - ").append(it.artist).append('\n')
                append("     ").append(fmt(it.ms)).append("   ×").append(it.plays).append('\n')
            }
        }.trimEnd()

        val elapsedNow = android.os.SystemClock.elapsedRealtime()
        if (diagnosticsRefreshAt == 0L || elapsedNow - diagnosticsRefreshAt >= 5000L) {
            diagnosticsText = try { db.diagnosticText(10) } catch (_: Exception) { "诊断读取失败" }
            diagnosticsRefreshAt = elapsedNow
        }
        val timeFormat = java.text.SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA)
        fun stamp(at: Long) = if (at > 0L) timeFormat.format(java.util.Date(at)) else "暂无"
        findViewById<TextView>(R.id.tv_debug).text = buildString {
            append("LXstats ").append(BuildConfig.VERSION_NAME).append(" / ").append(BuildConfig.VERSION_CODE)
            append("\n当前：").append(status.label)
            append("\n最近心跳：").append(stamp(live?.writtenAt ?: 0L))
            append("\n最近有效计时：").append(stamp(live?.countedAt ?: 0L))
            append("\n常驻状态监控：").append(if (!ServiceHealth.persistentNotificationEnabled(this@MainActivity)) "已关闭" else
                if (ServiceHealth.online(this@MainActivity, ServiceHealth.STATUS)) "心跳在线" else "等待新心跳 / 已失联")
            append("\n").append(ServiceHealth.guardLabel(this@MainActivity))
            append("\n通知监听器：").append(if (ServiceHealth.online(this@MainActivity, ServiceHealth.LISTENER)) "已连接" else "等待系统重绑")
            append("\n计时绑定：状态监控=").append(if (ServiceHealth.online(this@MainActivity, ServiceHealth.STATUS_BINDING)) "连接中" else "未确认")
            append("，无障碍=").append(if (ServiceHealth.online(this@MainActivity, ServiceHealth.GUARD_BINDING)) "连接中" else "未确认")
            append("，通知监听器=").append(if (ServiceHealth.online(this@MainActivity, ServiceHealth.LISTENER_BINDING)) "连接中" else "未确认")
            if (!svcAlive) append("\n请确认通知使用权与后台策略，或到设置点立即重连。")
            if (live?.debug?.isNotBlank() == true) append("\n").append(live.debug)
            if (diagnosticsText.isNotBlank()) append("\n\n最近后台事件（历史，不代表当前异常）：\n").append(diagnosticsText)
            append("\n\n划掉后仍漏记：导出 CSV，提供 diagnostics.csv；未知中断不补记。")
        }
    }

    private fun fmt(ms: Long): String {
        val s = ms / 1000
        return String.format(Locale.CHINA, "%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
    }
}
