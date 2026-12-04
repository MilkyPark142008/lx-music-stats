package com.lxstats

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 少量持久化生命周期事件。系统直接杀进程不一定给 onDestroy，不能仅依赖结束回调。 */
object ServiceDiagnostics {
    fun record(c: Context, kind: String, detail: String) {
        try { StatsDb(c.applicationContext).use { it.recordDiagnostic(kind, detail) } }
        catch (e: Exception) { android.util.Log.w("LXstats", "保存诊断失败", e) }
    }

    fun collectPreviousExit(c: Context) {
        if (Build.VERSION.SDK_INT < 30) return
        try {
            val manager = c.getSystemService(ActivityManager::class.java)
            val exit = manager.getHistoricalProcessExitReasons(c.packageName, 0, 10)
                .firstOrNull { it.processName == "${c.packageName}:stats" } ?: return
            val reason = when (exit.reason) {
                ApplicationExitInfo.REASON_USER_REQUESTED -> "用户请求/系统清理（不能仅凭此项认定强行停止）"
                ApplicationExitInfo.REASON_LOW_MEMORY -> "低内存回收"
                ApplicationExitInfo.REASON_CRASH -> "Java 崩溃"
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "原生崩溃"
                ApplicationExitInfo.REASON_ANR -> "无响应"
                ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "资源使用过量"
                ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "权限变化"
                else -> "系统原因代码 ${exit.reason}"
            }
            val time = SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA).format(Date(exit.timestamp))
            // 只展示系统提供的摘要，不读取崩溃 trace、不访问其他应用的退出记录。
            record(c, "PROCESS_EXIT", "系统最近的 :stats 退出：$time，$reason；${exit.description.orEmpty().take(250)}。可能早于本次中断。")
        } catch (e: Exception) {
            record(c, "EXIT_QUERY_FAILED", "系统退出原因不可读取：${e.javaClass.simpleName}")
        }
    }
}
