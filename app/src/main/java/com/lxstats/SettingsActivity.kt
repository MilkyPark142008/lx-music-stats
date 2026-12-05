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
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class SettingsActivity : Activity() {

    companion object {
        const val EXTRA_RECONNECT = "com.lxstats.extra.RECONNECT"
    }

    private lateinit var container: LinearLayout
    private lateinit var tvAuth: TextView
    private var autoStartIndex = 0
    private var authorizing = false
    private val statusHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var observing = false
    private val statusRefresh = object : Runnable {
        override fun run() {
            if (!observing || isFinishing || isDestroyed) return
            if (!authorizing && !reconnecting) renderPermissionRows()
            statusHandler.postDelayed(this, 5000L)
        }
    }

    // 「服务守护 / 立即重连」卡片的即时反馈状态。
    // 旧版点了没反应，就是因为没有任何可见反馈、且 pulse 被 stale 短路直接跳过。
    // 多入口恢复可能同时触发；日志只存少量生命周期事件。
    private var reconnecting = false
    private var reconnectLog = ""
    private var reconnectLogView: TextView? = null

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun color(id: Int): Int = resources.getColor(id, theme)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        container = findViewById(R.id.ll_permissions)
        tvAuth = findViewById(R.id.tv_auth)

        findViewById<Button>(R.id.btn_back).setOnClickListener { finish() }
        findViewById<Button>(R.id.btn_shizuku).setOnClickListener { doShizukuGrant() }

        refreshAuthSummary()
        renderPermissionRows()
    }

    /** 已完成高级授权就不再提示「Shizuku 未运行」—— 这才是旧版每次都要重授权的源头 */
    private fun refreshAuthSummary() {
        if (authorizing) return
        tvAuth.text = if (ShizukuAuth.permanentGranted(this)) {
            "已持有写入安全设置权限，无需保持 Shizuku 在线。\n" +
                "点击「本机补全」才会主动登记服务；后台恢复不会补回被你关闭的授权。\n" +
                "权限有效不等于服务在线，请查看下方诊断。"
        } else {
            "先开启通知使用权即可记录。可选：用 Shizuku / ADB 授予写入安全设置权限。\n" +
                "一键授权还会登记监听器与可选无障碍守护，并尝试通知权限和电池白名单。"
        }
    }

    override fun onResume() {
        super.onResume()
        refreshAuthSummary()
        renderPermissionRows()
        if (listenerGranted()) {
            RecorderService.ensureStarted(this)
            StatusService.ensureStarted(this)
        }
        observing = true
        statusHandler.removeCallbacks(statusRefresh)
        statusHandler.postDelayed(statusRefresh, 5000L)
        if (intent.getBooleanExtra(EXTRA_RECONNECT, false)) {
            intent.removeExtra(EXTRA_RECONNECT)
            window.decorView.post { if (!isFinishing && !isDestroyed) reconnectNow() }
        }
    }

    override fun onPause() {
        observing = false
        statusHandler.removeCallbacks(statusRefresh)
        super.onPause()
    }

    override fun onDestroy() {
        statusHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent != null) setIntent(intent)
    }

    private fun togglePersistentNotification() {
        val enabled = !ServiceHealth.persistentNotificationEnabled(this)
        try {
            ServiceHealthDb(this).use { it.setPersistentNotificationEnabled(enabled) }
            val requested = if (enabled) StatusService.ensureStarted(this) else {
                StatusService.stop(this)
                false
            }
            ServiceDiagnostics.record(this, "PERSISTENT_NOTIFICATION", "用户${if (enabled) "开启" else "关闭"}常驻状态监控；不改变通知使用权或计时服务")
            StatsTileService.requestRefresh(this)
            Toast.makeText(this, if (!enabled) "常驻状态监控已关闭，计时通知仍保留" else
                if (requested) "常驻监控已请求启动，请以新心跳为准" else "开关已开启；请确认通知使用权并重连", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "保存保活设置失败：${e.javaClass.simpleName}", Toast.LENGTH_LONG).show()
        }
        renderPermissionRows()
    }

    // ---------- 权限状态检测 ----------

    private fun listenerGranted(): Boolean = SecureToggle.isListenerEnabled(this)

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

    /** 计时服务在 :stats 进程，状态从 live 表读，不能靠静态变量 */
    private fun serviceAlive(): Boolean = ServiceReconnect.isAlive(this)

    private fun reconnectNow() {
        if (reconnecting || authorizing) return
        reconnecting = true
        reconnectLog = "正在重连…\n"
        renderPermissionRows()   // 按钮立刻变「正在重连…」并禁用，日志区出现

        Thread {
            val outcome = try {
                ServiceReconnect.force(this@SettingsActivity) { text ->
                    runOnUiThread {
                        reconnectLog = text
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        reconnectLogView?.apply {
                            this.text = text
                            visibility = View.VISIBLE
                        }
                    }
                }
            } catch (e: Throwable) {
                ServiceReconnect.Outcome(false, "执行异常：${e.javaClass.simpleName}: ${e.message}\n")
            }

            // 再给系统一点时间，最后复查一次
            try { Thread.sleep(2000) } catch (e: Throwable) { }
            val alive = outcome.ok && ServiceReconnect.isAlive(this@SettingsActivity)
            runOnUiThread {
                reconnecting = false
                reconnectLog = outcome.log +
                    "\n最终状态：" + (if (alive) "✅ 服务已在线" else "⚠️ 服务仍未恢复") + "\n"
                if (isFinishing || isDestroyed) return@runOnUiThread
                renderPermissionRows()
                Toast.makeText(
                    this,
                    if (alive) "重连完成：服务已恢复" else "重连未成功，请看卡片里的逐步结果",
                    Toast.LENGTH_LONG
                ).show()
            }
        }.start()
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
                    ComponentName(this, StatsListenerService::class.java).flattenToString()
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
            Toast.makeText(this, "未找到可用厂商入口，请在电池/应用详情中手动确认", Toast.LENGTH_SHORT).show()
            return
        }
        for (i in from.coerceAtLeast(0).rem(list.size) until list.size) {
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
        val onSecondary: (() -> Unit)? = null,
        val enabled: Boolean = true,
        val isReconnectRow: Boolean = false
    )

    private fun rows(): List<Row> {
        val info = AutoStartRouter.detect(this)

        val autoStartRow = if (info.noNeed) {
            Row(
                "自启动 / 后台运行",
                "${info.brand}\n${info.steps}",
                null,
                "需手动确认",
                false,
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
                null,
                "已识别 · 需确认",
                false,
                "前往${info.page}  →",
                { openAutoStart(0) },
                "打不开？换下一个入口",
                { openAutoStart(autoStartIndex) }
            )
        }

        return listOf(
            Row(
                "高级授权（写入安全设置）",
                "可选高级权限，仅在你主动点击授权/补全时登记服务。\n" +
                    "后台使用标准重绑接口，不反复切换安全设置。\n" +
                    "通常保留到卸载或手动撤销，但不保证后台永不被杀。",
                ShizukuAuth.permanentGranted(this),
                null, false,
                if (ShizukuAuth.permanentGranted(this)) "主动登记 / 本机补全  →" else "用 Shizuku 授权一次  →",
                { doShizukuGrant() }
            ),
            Row(
                "常驻通知 / 状态监控",
                "独立前台监控每 15 秒检查并单向绑定计时服务，失联时节流请求恢复。\n" +
                    "当前版本：${BuildConfig.VERSION_NAME} / ${BuildConfig.VERSION_CODE}；计时绑定：${if (ServiceHealth.online(this, ServiceHealth.STATUS_BINDING)) "已连接" else "未确认"}。\n" +
                    "开关：${if (ServiceHealth.persistentNotificationEnabled(this)) "开启" else "关闭"}；监控：${if (ServiceHealth.online(this, ServiceHealth.STATUS)) "心跳在线" else "无新心跳"}。\n" +
                    "默认开启；关闭只停止额外状态监控，不隐藏计时服务必需的前台通知。\n" +
                    "通知本身不保证保活；后台检查不持有额外唤醒锁，系统仍可能延迟或冻结。",
                null,
                if (!ServiceHealth.persistentNotificationEnabled(this)) "已关闭" else
                    if (ServiceHealth.online(this, ServiceHealth.STATUS)) "心跳在线" else "等待心跳",
                ServiceHealth.persistentNotificationEnabled(this) && ServiceHealth.online(this, ServiceHealth.STATUS),
                if (ServiceHealth.persistentNotificationEnabled(this)) "关闭常驻状态监控" else "开启常驻状态监控",
                { togglePersistentNotification() },
                "查看系统通知设置", { open(notificationIntent()) }
            ),
            Row(
                "快捷设置磁贴",
                "下拉快捷设置 → 编辑 → 添加「LXstats 服务守护」。\n" +
                    "系统绑定磁贴期间检查状态；点击打开重连页并等待新心跳。\n" +
                    "添加磁贴不是永久保活，也不会自动授予无障碍权限。",
                null, "可选入口", false, "打开重连页面  →", { reconnectNow() }
            ),
            Row(
                "无障碍守护（后台锚点）",
                "可选恢复入口，不读屏、不点击，检查心跳并单向绑定计时服务。\n" +
                    "计时绑定：${if (ServiceHealth.online(this, ServiceHealth.GUARD_BINDING)) "已连接" else "未确认"}。\n" +
                    "当前：${ServiceHealth.guardLabel(this)}。\n" +
                    "无通用公开重绑接口，失联请在系统无障碍设置确认。\n" +
                    "不能绕过强制停止；你关闭后后台不会自动补回。",
                null,
                if (!SecureToggle.isAccessibilityEnabled(this)) "未授权" else
                    if (ServiceHealth.online(this, ServiceHealth.GUARD)) "心跳在线" else "已授权 · 未连接",
                SecureToggle.isAccessibilityEnabled(this) && ServiceHealth.online(this, ServiceHealth.GUARD),
                "前往无障碍设置  →",
                {
                    open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }
            ),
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
                "通知权限", "允许显示常驻通知；拒绝不等于前台服务不能运行，但会隐藏通知栏入口。",
                notificationGranted(), null, false, "前往系统设置  →",
                { open(notificationIntent()) }
            ),
            Row(
                "忽略电池优化", "减少锁屏冻结导致的漏记；不能保证厂商 ROM 不终止服务。",
                batteryIgnored(), null, false, "前往系统设置  →",
                { open(batteryIntent()) }
            ),
            autoStartRow,
            Row(
                "后台锁定 / 内存清理白名单",
                buildString {
                    append("自启动影响后台启动许可，但不等于免于清理。\n")
                    append("划掉界面本不应主动停止计时；厂商仍可能清理整个应用。\n\n")
                    append("已识别：").append(info.brand).append('\n')
                    append("请在应用详情 / 电池设置中确认允许后台运行；部分机型另有清理白名单。\n")
                    append("最近任务锁定只作为清理行为的对照测试，不是「划掉后继续记录」已经通过。\n")
                    append("具体名称以系统实际界面为准，应用无法读取厂商开关。")
                },
                null,
                "需确认",
                false,
                if (info.noNeed) "前往电池设置  →" else "前往${info.page}  →",
                { if (info.noNeed) open(batteryIntent()) else openAutoStart(0) },
                "打不开？换下一个入口",
                { openAutoStart(autoStartIndex) }
            ),
            Row(
                "服务守护 / 立即重连",
                "独立前台计时服务；点击后请求启动/重绑，并等待新心跳验证，不切换权限。媒体可访问不等于正在计时，请看首页有效计时。系统冻结或强制停止期间会漏记。",
                if (reconnecting) null else ServiceReconnect.isAlive(this),
                if (reconnecting) "处理中" else null,
                false,
                if (reconnecting) "正在重连…" else "立即重新连接  →",
                { reconnectNow() },
                null,
                null,
                !reconnecting,
                true
            ),
            Row(
                "后台诊断记录",
                "保留最近 100 条服务、媒体连接和恢复事件，不记录通知正文。\n" +
                    "划掉后仍漏记：回首页查看最近心跳与有效计时，导出 diagnostics.csv。\n" +
                    "系统退出原因只是线索，不等于确认了厂商清理。",
                null, "本地保存", false, "查看最近事件  →",
                {
                    val text = try {
                        ServiceDiagnostics.snapshot(this) + "\n\n最近后台事件：\n" +
                            StatsDb(this).use { it.diagnosticText(20) }.ifBlank { "暂无事件" }
                    } catch (_: Exception) { "诊断读取失败" }
                    android.app.AlertDialog.Builder(this).setTitle("最近后台事件")
                        .setMessage(text).setPositiveButton("关闭", null).show()
                }
            ),
            Row(
                "应用详情", "权限、通知、存储、强制停止都在这里。发生漏记请先导出诊断；强制停止会中断记录。",
                null, null, false, "前往系统设置  →",
                { open(appDetails()) }
            )
        )
    }

    private fun renderPermissionRows() {
        container.removeAllViews()
        reconnectLogView = null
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

            val btn = Button(this).apply {
                text = row.buttonText
                textSize = 14f
                isAllCaps = false
                isEnabled = row.enabled
                setTextColor(color(R.color.on_secondary_container))
                background = resources.getDrawable(R.drawable.btn_tonal, theme)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                setOnClickListener { row.onOpen() }
            }
            card.addView(btn)

            // 诊断日志只在点过「立即重新连接」之后出现，平时界面保持干净
            if (row.isReconnectRow) {
                val logView = TextView(this).apply {
                    text = reconnectLog
                    textSize = 11f
                    typeface = android.graphics.Typeface.MONOSPACE
                    setTextColor(color(R.color.on_surface_variant))
                    setPadding(0, dp(10), 0, 0)
                    visibility = if (reconnectLog.isBlank()) View.GONE else View.VISIBLE
                }
                reconnectLogView = logView
                card.addView(logView)
            }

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
        // 关键：已经永久授权就完全绕开 Shizuku，用 App 自己的权限自愈。
        // 这样 Shizuku 服务停掉 / 手机重启后，用户点按钮也不会再被要求重新授权。
        if (authorizing || reconnecting) return
        if (ShizukuAuth.permanentGranted(this)) {
            authorizing = true
            tvAuth.text = "正在本机登记服务…"
            val app = applicationContext
            Thread {
                val registered = SecureToggle.ensureAll(app)
                val requested = SecureToggle.rebindListener(app)
                runOnUiThread {
                    authorizing = false
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    tvAuth.text = "本机登记：" + (if (registered) "已完成" else "未完全生效，请手动确认") +
                        "\n重绑：" + (if (requested) "已请求，尚需心跳验证" else "未请求，请确认通知使用权")
                    RecorderService.ensureStarted(this)
                    renderPermissionRows()
                }
            }.start()
            return
        }
        if (!ShizukuAuth.isRunning()) {
            tvAuth.text =
                "Shizuku 未运行。\n\n请先安装 Shizuku → Android 11+ 用「通过无线调试启动」在手机上完成（无需电脑）→ 回到这里再点一次。"
            return
        }
        if (!ShizukuAuth.hasPermission()) {
            tvAuth.text = "正在向 Shizuku 申请授权，请在弹窗里点「允许」…"
            authorizing = true
            ShizukuAuth.requestPermission { ok ->
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    authorizing = false
                    if (ok) runGrant()
                    else tvAuth.text = "Shizuku 授权被拒绝。请打开 Shizuku → 已授权应用，允许本 App 后重试。"
                }
            }
            return
        }
        runGrant()
    }

    private fun runGrant() {
        authorizing = true
        tvAuth.text = "正在写入权限…"
        Thread {
            val result = try {
                ShizukuAuth.grantAll(this@SettingsActivity)
            } catch (e: Throwable) {
                "执行失败：${e.javaClass.simpleName}: ${e.message}"
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                authorizing = false
                tvAuth.text = result
                RecorderService.ensureStarted(this)
                renderPermissionRows()
            }
        }.start()
    }
}
