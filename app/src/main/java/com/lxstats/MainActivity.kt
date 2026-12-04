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
        // 每次进界面都检查服务心跳；停摆则请求系统重新绑定。
        // 直接写 Settings.Secure 或 Shizuku 授权后，系统不保证立刻重绑通知监听服务。
        if (SecureToggle.isListenerEnabled(this)) RecorderService.ensureStarted(this)
        val app = applicationContext
        Thread { KeepAlive.pulse(app) }.start()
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

        val playing = svcAlive && live?.state == "PLAYING"
        findViewById<TextView>(R.id.tv_live_badge).apply {
            text = if (playing) "● 正在播放" else "○ 未在播放"
            setBackgroundResource(if (playing) R.drawable.badge_ok else R.drawable.badge_neutral)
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

        findViewById<TextView>(R.id.tv_debug).text = when {
            !svcAlive -> buildString {
                append(if (KeepAlive.running(live)) "计时服务在运行，但媒体访问不可用。" else "计时服务未就绪。")
                append("\n请到「设置与权限」确认通知使用权，或点「立即重新连接」。")
                if (live?.debug?.isNotBlank() == true) append("\n最近诊断：").append(live.debug)
            }
            live == null || live.debug.isBlank() -> "（等待 LX Music 播放）"
            else -> live.debug
        }
    }

    private fun fmt(ms: Long): String {
        val s = ms / 1000
        return String.format(Locale.CHINA, "%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
    }
}
