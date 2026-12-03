package com.lxstats

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class SettingsActivity : Activity() {

    private lateinit var container: LinearLayout
    private lateinit var tvAuth: TextView
    private var autoStartIndex = 0

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun color(id: Int): Int = resources.getColor(id, theme)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        container = findViewById(R.id.ll_permissions)
        tvAuth = findViewById(R.id.tv_auth)

        findViewById<Button>(R.id.btn_back).setOnClickListener { finish() }
        findViewById<Button>(R.id.btn_shizuku).setOnClickListener { doShizukuGrant() }

        renderPermissionRows()
    }

    override fun onResume() {
        super.onResume()
        renderPermissionRows()
    }

    // ---------- 权限状态检测 ----------

    private fun listenerGranted(): Boolean {
        val raw = try {
            Settings.Secure.getString(contentResolver, "enabled_notification_listeners")
        } catch (e: Throwable) {
            null
        } ?: return false
        return raw.split(":").any { item ->
            val slash = item.indexOf('/')
            slash > 0 && item.substring(0, slash).trim() == packageName
        }
    }

    private fun notificationGranted(): Boolean =
        if (Build.VERSION.SDK_INT >= 33)
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        else true

    private fun batteryIgnored(): Boolean = try {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        pm.isIgnoringBatteryOptimizations(packageName)
    } catch (e: Throwable) {
        false
    }

    // ---------- 一键跳转 ----------

    private fun appDetails(): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))

    private fun open(intent: Intent, fallback: Intent? = null) {
        try {
            startActivity(intent)
        } catch (e: Throwable) {
            try {
                startActivity(fallback ?: appDetails())
            } catch (e2: Throwable) {
                try {
                    startActivity(appDetails())
                } catch (e3: Throwable) {
                    Toast.makeText(this, "无法打开系统设置，请手动进入设置", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun listenerIntent(): Intent {
        if (Build.VERSION.SDK_INT >= 30) {
            return Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(
                    Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                    ComponentName(this, StatsListenerService::class.java)
                )
        }
        return Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
    }

    private fun notificationIntent(): Intent =
        if (Build.VERSION.SDK_INT >= 33)
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        else appDetails()

    private fun batteryIntent(): Intent =
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            .setData(Uri.parse("package:$packageName"))

    /** 按机型识别出的候选入口逐个尝试；全被系统拦截就自动回退应用详情。 */
    private fun openAutoStart(from: Int) {
        val list = AutoStartRouter.usableIntents(this)
        if (list.isEmpty()) {
            open(batteryIntent())
            Toast.makeText(this, "该系统没有厂商自启动页，已打开电池设置", Toast.LENGTH_SHORT).show()
            return
        }
        for (i in from until list.size) {
            try {
                startActivity(list[i])
                autoStartIndex = i + 1
                return
            } catch (t: Throwable) {
                // 该 ROM 版本没有这个 Activity / 被签名权限拦下，换下一个
            }
        }
        autoStartIndex = 0
        open(appDetails())
        Toast.makeText(
            this,
            "厂商页面都被系统拦下了，已打开应用详情。\n" +
                "可按卡片里的路径手动进手机管家，或再点一次「换下一个入口」重试。",
            Toast.LENGTH_LONG
        ).show()
    }

    // ---------- 卡片模型 ----------

    private data class Row(
        val title: String,
        val desc: String,
        val granted: Boolean?,
        val badgeText: String? = null,
        val badgeGood: Boolean = false,
        val buttonText: String = "前往系统设置  →",
        val onOpen: () -> Unit,
        val secondaryText: String? = null,
        val onSecondary: (() -> Unit)? = null
    )

    private fun rows(): List<Row> {
        val info = AutoStartRouter.detect(this)

        val autoStartRow = if (info.noNeed) {
            Row(
                "自启动 / 后台运行",
                "${info.brand}\n${info.steps}",
                true,
                "无需单独设置",
                true,
                "前往电池设置  →",
                { open(batteryIntent()) },
                "打开应用详情",
                { open(appDetails()) }
            )
        } else {
            Row(
                "自启动 / 后台运行",
                buildString {
                    append("已识别：").append(info.brand).append('\n')
                    append("入口名：").append(info.page).append("\n\n")
                    append(info.steps)
                },
                true,
                "已适配 · ${info.brand.substringBefore("（").substringBefore(" / ").trim()}",
                true,
                "前往${info.page}  →",
                { openAutoStart(0) },
                "打不开？换下一个入口",
                { openAutoStart(autoStartIndex) }
            )
        }

        return listOf(
            Row(
                "通知使用权", "最关键。不开就完全读不到 LX Music 的播放状态。",
                listenerGranted(), null, false, "前往系统设置  →",
                {
                    open(
                        listenerIntent(),
                        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                    )
                }
            ),
            Row(
                "通知权限", "Android 13+ 需要，用于前台服务常驻通知。",
                notificationGranted(), null, false, "前往系统设置  →",
                { open(notificationIntent()) }
            ),
            Row(
                "忽略电池优化", "防止锁屏 / 后台时被系统冻结导致漏记。",
                batteryIgnored(), null, false, "前往系统设置  →",
                { open(batteryIntent()) }
            ),
            autoStartRow,
            Row(
                "应用详情", "权限、通知、存储、强制停止都在这里。计数异常时可强制停止后重开。",
                null, null, false, "前往系统设置  →",
                { open(appDetails()) }
            )
        )
    }

    private fun renderPermissionRows() {
        container.removeAllViews()
        rows().forEach { row ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = resources.getDrawable(R.drawable.card_bg, theme)
                setPadding(dp(16), dp(14), dp(16), dp(14))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(12) }
            }

            val head = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val title = TextView(this).apply {
                text = row.title
                textSize = 16f
                setTextColor(color(R.color.on_surface))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val badge = TextView(this).apply {
                text = row.badgeText ?: when (row.granted) {
                    true -> "已开启"
                    false -> "未开启"
                    null -> "打开"
                }
                textSize = 12f
                val custom = row.badgeText != null
                val good = if (custom) row.badgeGood else row.granted == true
                val bad = !custom && row.granted == false
                setTextColor(
                    color(
                        when {
                            bad -> R.color.warn_fg
                            good -> R.color.ok_fg
                            else -> R.color.on_surface_variant
                        }
                    )
                )
                setBackgroundResource(
                    when {
                        bad -> R.drawable.badge_warn
                        good -> R.drawable.badge_ok
                        else -> R.drawable.badge_neutral
                    }
                )
                setPadding(dp(10), dp(4), dp(10), dp(4))
            }
            head.addView(title)
            head.addView(badge)
            card.addView(head)

            card.addView(TextView(this).apply {
                text = row.desc
                textSize = 13f
                setTextColor(color(R.color.on_surface_variant))
                setPadding(0, dp(6), 0, dp(12))
            })

            card.addView(Button(this).apply {
                text = row.buttonText
                textSize = 14f
                isAllCaps = false
                setTextColor(color(R.color.on_secondary_container))
                background = resources.getDrawable(R.drawable.btn_tonal, theme)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                setOnClickListener { row.onOpen() }
            })

            if (row.secondaryText != null && row.onSecondary != null) {
                card.addView(Button(this).apply {
                    text = row.secondaryText
                    textSize = 12f
                    isAllCaps = false
                    setTextColor(color(R.color.primary))
                    background = resources.getDrawable(R.drawable.btn_outlined, theme)
                    setPadding(dp(12), dp(2), dp(12), dp(2))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(8) }
                    setOnClickListener { row.onSecondary.invoke() }
                })
            }

            container.addView(card)
        }
    }

    // ---------- Shizuku 一键授权 ----------

    private fun doShizukuGrant() {
        if (!ShizukuAuth.isRunning()) {
            tvAuth.text =
                "Shizuku 未运行。\n\n请先安装 Shizuku → Android 11+ 用「通过无线调试启动」在手机上完成（无需电脑）→ 回到这里再点一次。"
            return
        }
        if (!ShizukuAuth.hasPermission()) {
            tvAuth.text = "正在向 Shizuku 申请授权，请在弹窗里点「允许」…"
            ShizukuAuth.requestPermission { ok ->
                runOnUiThread {
                    if (ok) runGrant()
                    else tvAuth.text = "Shizuku 授权被拒绝。请打开 Shizuku → 已授权应用，允许本 App 后重试。"
                }
            }
            return
        }
        runGrant()
    }

    private fun runGrant() {
        tvAuth.text = "正在写入权限…"
        Thread {
            val result = try {
                ShizukuAuth.grantAll(this@SettingsActivity)
            } catch (e: Throwable) {
                "执行失败：${e.javaClass.simpleName}: ${e.message}"
            }
            runOnUiThread {
                tvAuth.text = result
                renderPermissionRows()
            }
        }.start()
    }
}
