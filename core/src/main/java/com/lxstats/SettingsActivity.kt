package com.lxstats
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.provider.Settings
import android.widget.*
import com.lxstats.runtime.service.StatusService
import com.lxstats.runtime.service.KeepAliveAccessibilityService
import com.lxstats.runtime.settings.SettingsRepository
class SettingsActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var recording: Switch
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 32, 32, 32) }
        body.addView(TextView(this).apply { text = "设置与权限"; textSize = 26f })
        status = TextView(this); body.addView(status)
        recording = Switch(this).apply {
            text = "启用听歌统计（LXstats 前台服务）"
            isChecked = SettingsRepository.settings.value.recordingEnabled
            setOnCheckedChangeListener { _, enabled ->
                SettingsRepository.setRecording(enabled)
                if (enabled) StatusService.autoStart() else StatusService.stop()
            }
        }; body.addView(recording)
        fun button(label: String, action: () -> Unit) { body.addView(Button(this).apply { text = label; setOnClickListener { action() } }) }
        fun open(intent: Intent) {
            try { startActivity(intent) } catch (_: Exception) { Toast.makeText(this, "此系统不支持该设置入口", Toast.LENGTH_LONG).show() }
        }
        button("通知使用权（必需）") { open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        button("允许显示通知") { if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1) }
        button("LXstats 特权服务 · Shizuku / 无线 ADB / Root") { startActivity(Intent(this, PrivilegeActivity::class.java)) }
        button("用已连接的 LXstats 特权服务授权听歌统计") { com.lxstats.runtime.priv.RuntimeServiceControl.authorizeStatistics() }
        button("LXstats 无障碍保活（可选，不读屏、不点击）") { open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        body.addView(Switch(this).apply {
            text = "LXstats 透明悬浮窗保活（可选）"
            isChecked = SettingsRepository.settings.value.enableStatusOverlay
            setOnCheckedChangeListener { _, enabled ->
                SettingsRepository.setOverlay(enabled)
                if (enabled && !Settings.canDrawOverlays(this@SettingsActivity)) open(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                com.lxstats.runtime.permission.PermissionStates.refresh()
            }
        })
        button("电池优化 / 自启动设置") { open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
        button("请求忽略电池优化") { open(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) }
        button("重新连接 LXstats 服务") {
            com.lxstats.runtime.priv.requestPrivilegeRecovery()
            com.lxstats.runtime.priv.RuntimeServiceControl.fixEnabledAccessibility()
            StatsListenerService.requestSystemRebind(this)
            StatusService.autoStart()
        }
        body.addView(TextView(this).apply { text = "通知使用权用于读取 LX Music 媒体会话。特权服务支持授权与后台重连，无障碍和悬浮窗保活均为可选功能。强制停止、撤销权限或厂商冻结可能导致漏记；未知停机时间不会补记。" })
        setContentView(ScrollView(this).apply { addView(body) })
    }
    override fun onResume() {
        super.onResume()
        com.lxstats.runtime.permission.PermissionStates.refresh()
        status.text = "通知使用权：${if (MediaAccess.granted(this)) "已开启" else "未开启"}\nLXstats 计时服务：${if (StatusService.running) "运行中" else "未连接"}\nLXstats 无障碍：${if (KeepAliveAccessibilityService.isRunning.value) "已连接" else "未连接"}\nLXstats 特权服务：${if (priv.kit.core.Privilege.serverState.value != null) "已连接" else if (priv.kit.ui.PrivilegeUi.desiredEnabled.value) "已启用 · 等待恢复" else "未启用"}"
    }
}
