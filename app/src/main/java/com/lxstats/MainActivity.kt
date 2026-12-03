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
        findViewById<Button>(R.id.btn_export).setOnClickListener {
            val result = db.exportCsv()
            Toast.makeText(
                this,
                "已导出 ${result.files.size} 个 CSV 到\n${result.dir}",
                Toast.LENGTH_LONG
            ).show()
        }
        findViewById<Button>(R.id.btn_settings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        render()
    }

    override fun onResume() {
        super.onResume()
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

    private fun render() {
        val svc = StatsListenerService

        findViewById<TextView>(R.id.tv_today).text = fmt(db.todayMsByDate())
        findViewById<TextView>(R.id.tv_total).text = fmt(db.totalMs())
        findViewById<TextView>(R.id.tv_plays).text = db.totalPlays().toString()

        val playing = svc.liveState == "PLAYING"
        findViewById<TextView>(R.id.tv_live_badge).apply {
            text = if (playing) "● 正在播放" else "○ 未在播放"
            setBackgroundResource(if (playing) R.drawable.badge_ok else R.drawable.badge_neutral)
        }
        findViewById<TextView>(R.id.tv_live_title).text =
            if (svc.liveTitle.isBlank()) "（等待 LX Music 播放）"
            else "${svc.liveTitle}  ·  ${svc.liveArtist}"
        findViewById<TextView>(R.id.tv_live_ms).text = fmt(svc.liveSessionMs)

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

        findViewById<TextView>(R.id.tv_debug).text =
            svc.debugSnapshot.ifBlank { "（暂无；播放一首歌后会自动出现）" }
    }

    private fun fmt(ms: Long): String {
        val s = ms / 1000
        return String.format(Locale.CHINA, "%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
    }
}
