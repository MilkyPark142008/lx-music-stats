package com.lxstats

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.service.notification.NotificationListenerService
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuRemoteProcess

/**
 * 通过 Shizuku（无线调试启动，Android 11+ 全程在手机上完成，无需电脑）
 * 以 shell(uid=2000) 身份一次性写入通知监听等权限。
 *
 * 注意：权限写入 Settings.Secure 后是持久的，Shizuku 只需用这一次。
 * 之后 App 独立运行，手机重启也不必再启动 Shizuku。
 */
object ShizukuAuth {

    const val PKG = "com.lxstats"
    const val SVC = "$PKG/.StatsListenerService"

    fun isRunning(): Boolean = try {
        Shizuku.pingBinder()
    } catch (e: Throwable) {
        false
    }

    fun hasPermission(): Boolean = try {
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (e: Throwable) {
        false
    }

    fun requestPermission(onResult: (Boolean) -> Unit) {
        try {
            Shizuku.addRequestPermissionResultListener { _, grantResult ->
                onResult(grantResult == PackageManager.PERMISSION_GRANTED)
            }
            Shizuku.requestPermission(0)
        } catch (e: Throwable) {
            onResult(false)
        }
    }

    /**
     * Shizuku API 13.1.5 把 newProcess 设为 private，这里反射调用。
     * 依赖版本已在 Gradle 中锁定为 13.1.5，升级前需重新核对方法签名。
     */
    private fun startProcess(cmd: String): ShizukuRemoteProcess {
        val strArrayClass = Class.forName("[Ljava.lang.String;")
        val m = Shizuku::class.java.getDeclaredMethod(
            "newProcess", strArrayClass, strArrayClass, String::class.java
        )
        m.isAccessible = true
        return m.invoke(
            null,
            *arrayOf<Any?>(arrayOf("/system/bin/sh", "-c", cmd), null, null)
        ) as ShizukuRemoteProcess
    }

    private fun exec(cmd: String): Pair<Int, String> = try {
        val p = startProcess(cmd)
        val out = StringBuilder()
        try {
            p.inputStream.bufferedReader().use { out.append(it.readText()) }
        } catch (e: Throwable) {
        }
        try {
            p.errorStream?.bufferedReader()?.use { out.append(it.readText()) }
        } catch (e: Throwable) {
        }
        val code = try {
            p.waitFor()
        } catch (e: Throwable) {
            -1
        }
        try {
            p.destroy()
        } catch (e: Throwable) {
        }
        code to out.toString().trim()
    } catch (e: Throwable) {
        -1 to (e.message ?: e.javaClass.simpleName)
    }

    /**
     * 判断通知监听列表里是否已有本 App 的监听器。
     * 系统会把我方写入的短形式 com.lxstats/.StatsListenerService
     * 规范化成完整类名 com.lxstats/com.lxstats.StatsListenerService，
     * 因此不能直接用字符串 contains(SVC) 判断。
     */
    private fun isListenerGranted(list: String): Boolean {
        if (list.isBlank() || list == "null") return false
        return list.split(":").any { item ->
            val slash = item.indexOf('/')
            if (slash <= 0) return@any false
            val p = item.substring(0, slash).trim()
            val c = item.substring(slash + 1).trim()
            p == PKG && (c == "StatsListenerService" || c.endsWith(".StatsListenerService"))
        }
    }

    /** 返回逐条日志，界面直接显示。 */
    fun grantAll(context: Context): String {
        val log = StringBuilder()

        // 1. 通知监听权限：优先用系统命令，失败则写 Settings.Secure（保留已有监听器）
        val allow = exec("cmd notification allow_listener $SVC")
        log.append("cmd notification allow_listener → exit=").append(allow.first)
        if (allow.second.isNotEmpty()) log.append("  ").append(allow.second)
        log.append('\n')

        val cur = exec("settings get secure enabled_notification_listeners")
        val existing = cur.second
        if (!isListenerGranted(existing)) {
            val merged = if (existing.isBlank() || existing == "null") SVC else "$existing:$SVC"
            val put = exec("settings put secure enabled_notification_listeners $merged")
            log.append("settings put → exit=").append(put.first)
            if (put.second.isNotEmpty()) log.append("  ").append(put.second)
            log.append('\n')
        } else {
            log.append("已在监听器列表中，跳过写入\n")
        }

        // 2. Android 13+ 通知权限
        val n = exec("pm grant $PKG android.permission.POST_NOTIFICATIONS")
        log.append("通知权限 → exit=").append(n.first)
        if (n.second.isNotEmpty()) log.append("  ").append(n.second)
        log.append('\n')

        // 3. Android 9 及以下写公共 Download 目录
        val w = exec("pm grant $PKG android.permission.WRITE_EXTERNAL_STORAGE")
        log.append("存储权限(≤Android9) → exit=").append(w.first)
        if (w.second.isNotEmpty()) log.append("  ").append(w.second)
        log.append('\n')

        // 4. 电池优化白名单，避免后台被冻结漏记
        val b = exec("dumpsys deviceidle whitelist +$PKG")
        log.append("电池白名单 → exit=").append(b.first)
        if (b.second.isNotEmpty()) log.append("  ").append(b.second)
        log.append('\n')

        // 5. 回读确认
        val check = exec("settings get secure enabled_notification_listeners")
        log.append("当前监听器：").append(check.second).append('\n')

        if (isListenerGranted(check.second)) {
            // 权限刚写入时系统不会自动重绑服务，主动请求一次，避免一直显示 0
            val rebound = try {
                NotificationListenerService.requestRebind(
                    ComponentName(context, StatsListenerService::class.java)
                )
                true
            } catch (e: Throwable) {
                false
            }
            log.append(if (rebound)
                "已请求系统重新绑定监听服务\n"
            else
                "重新绑定请求失败（可强制停止本 App 再打开）\n"
            )
            log.append("✅ 授权成功。系统会把组件名显示成完整类名，属正常。\n")
            log.append("放一首 LX Music → 点「刷新」，自检区出现歌名与 PLAYING 即开始记录。\n")
            log.append("之后可关闭 Shizuku 与无线调试，重启手机也不用重新授权。")
        } else {
            log.append("⚠️ 未写入成功：请确认 Shizuku 正在运行并已授权本 App。\n")
            log.append("华为/荣耀可再去 设置 → 特殊访问权限 → 通知使用权，手动勾选「LXstats」一次。")
        }
        return log.toString()
    }
}
