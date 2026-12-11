package com.lxstats
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.*
import com.lxstats.runtime.service.StatusService
import com.lxstats.runtime.settings.SettingsRepository
import java.util.Locale
class MainActivity : Activity() {
    private lateinit var db: StatsDb
    private lateinit var summary: TextView
    private val handler = Handler(Looper.getMainLooper())
    private val refresh = object : Runnable {
        override fun run() { render(); handler.postDelayed(this, 1000L) }
    }
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        db = StatsDb(this)
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 32, 32, 32) }
        summary = TextView(this).apply { textSize = 18f; setTextIsSelectable(true) }
        body.addView(TextView(this).apply { text = "LXstats · 听歌时长"; textSize = 26f })
        body.addView(Button(this).apply { text = "设置与权限"; setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) } })
        body.addView(Button(this).apply {
            text = "导出 CSV"
            setOnClickListener {
                isEnabled = false
                Thread {
                    val message = try { StatsDb(applicationContext).use { val result = it.exportCsv(); "已导出到 ${result.dir}" } }
                        catch (e: Exception) { "导出失败：${e.message}" }
                    runOnUiThread { if (!isDestroyed) { isEnabled = true; Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show() } }
                }.start()
            }
        })
        body.addView(summary)
        setContentView(ScrollView(this).apply { addView(body) })
    }
    override fun onResume() {
        super.onResume()
        com.lxstats.runtime.permission.PermissionStates.refresh()
        if (SettingsRepository.settings.value.recordingEnabled) StatusService.autoStart()
        handler.removeCallbacks(refresh); handler.post(refresh)
    }
    override fun onPause() { handler.removeCallbacks(refresh); super.onPause() }
    override fun onDestroy() { handler.removeCallbacksAndMessages(null); db.close(); super.onDestroy() }
    private fun fmt(ms: Long): String { val s = ms / 1000; return String.format(Locale.CHINA, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) }
    private fun render() {
        val live = db.readLive()
        val status = RecordingStatus.resolve(live, MediaAccess.running(live), System.currentTimeMillis())
        summary.text = buildString {
            append("今日  ${fmt(db.todayMsByDate())}\n累计  ${fmt(db.totalMs())}\n播放次数  ${db.totalPlays()}\n\n")
            append("${status.label}\n${live?.title.orEmpty()} · ${live?.artist.orEmpty()}\n本首 ${fmt(live?.sessionMs ?: 0)}\n\n")
            append("最近 30 天\n")
            db.dayRows(30).forEach { append("${it.date}  ${fmt(it.ms)}\n") }
            append("\n曲目统计\n")
            db.trackRows(20).forEach { append("${it.title} · ${it.artist}\n${fmt(it.ms)}  ×${it.plays}\n") }
            append("\n最近事件\n${db.diagnosticText(8)}")
        }
    }
}
