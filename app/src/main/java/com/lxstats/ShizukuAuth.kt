package com.lxstats

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuRemoteProcess
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Shizuku 只用于用户主动的一次性授权，不参与后台恢复。 */
object ShizukuAuth {
    private const val PKG = SecureToggle.PKG
    fun permanentGranted(c: Context): Boolean = SecureToggle.hasSecureWrite(c)
    fun isRunning(): Boolean = try { Shizuku.pingBinder() } catch (e: Exception) { false }
    fun hasPermission(): Boolean = try {
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (e: Exception) { false }

    fun requestPermission(onResult: (Boolean) -> Unit) {
        val requestCode = 142008
        val listener = object : Shizuku.OnRequestPermissionResultListener {
            override fun onRequestPermissionResult(code: Int, result: Int) {
                if (code != requestCode) return
                Shizuku.removeRequestPermissionResultListener(this)
                onResult(result == PackageManager.PERMISSION_GRANTED)
            }
        }
        try {
            Shizuku.addRequestPermissionResultListener(listener)
            Shizuku.requestPermission(requestCode)
        } catch (e: Exception) {
            Shizuku.removeRequestPermissionResultListener(listener)
            onResult(false)
        }
    }

    // 13.1.5 的旧进程接口仅用于固定授权命令；升级依赖时需复核签名。
    private fun startProcess(command: String): ShizukuRemoteProcess {
        val arrayType = Array<String>::class.java
        val method = Shizuku::class.java.getDeclaredMethod("newProcess", arrayType, arrayType, String::class.java)
        method.isAccessible = true
        return method.invoke(null, *arrayOf<Any?>(
            arrayOf("/system/bin/sh", "-c", "($command) 2>&1"), null, null)) as ShizukuRemoteProcess
    }

    /** 合并 stderr 避免双管道死锁，等待超时必须销毁远端进程。 */
    private fun exec(command: String): Pair<Int, String> {
        var process: ShizukuRemoteProcess? = null
        val executor = Executors.newSingleThreadExecutor { task ->
            Thread(task, "lxstats-grant").apply { isDaemon = true }
        }
        return try {
            val p = startProcess(command)
            process = p
            executor.submit<Pair<Int, String>> {
                val out = p.inputStream.bufferedReader().use { it.readText() }
                p.waitFor() to out.trim()
            }.get(15L, TimeUnit.SECONDS)
        } catch (e: Exception) {
            -1 to "授权命令失败或超时：${e.javaClass.simpleName}"
        } finally {
            try { process?.destroy() } catch (e: Exception) { }
            executor.shutdownNow()
        }
    }

    fun grantAll(c: Context): String {
        if (!isRunning() || !hasPermission()) return "Shizuku 未运行或未授权。"
        val log = StringBuilder()
        fun command(label: String, cmd: String) {
            val result = exec(cmd)
            log.append(label).append(" → exit=").append(result.first)
            if (result.second.isNotBlank()) log.append("  ").append(result.second)
            log.append('\n')
        }
        command("① 写入安全设置权限", "pm grant $PKG ${Manifest.permission.WRITE_SECURE_SETTINGS}")
        if (!permanentGranted(c)) {
            return log.append("权限未生效。请检查开发者选项的安全授权；也可手动开启通知使用权。不会覆盖系统服务列表。").toString()
        }
        // 用户明确点了授权才登记，读取失败不会拿 shell 错误文本覆盖其它服务。
        val registered = SecureToggle.ensureAll(c)
        log.append("② 本机登记监听器 / 可选守护：").append(if (registered) "已登记" else "未完全生效，请在系统设置确认").append('\n')
        if (Build.VERSION.SDK_INT >= 33)
            command("③ 通知权限", "pm grant $PKG android.permission.POST_NOTIFICATIONS")
        if (Build.VERSION.SDK_INT <= 28)
            command("③ 公共下载目录权限", "pm grant $PKG android.permission.WRITE_EXTERNAL_STORAGE")
        command("④ 电池白名单", "dumpsys deviceidle whitelist +$PKG")
        val requested = SecureToggle.rebindListener(c)
        log.append("⑤ 监听器重绑：").append(if (requested) "已请求，尚需心跳验证" else "未请求，请开启通知使用权").append('\n')
        log.append("写入安全设置权限已授予；通常可保留至卸载或手动撤销，无需保持 Shizuku 在线。\n")
        log.append("权限已登记不代表服务已连接，也不能保证厂商 ROM 永不杀后台。")
        return log.toString()
    }
}
