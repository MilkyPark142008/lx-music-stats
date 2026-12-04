package com.lxstats

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/** 系统开机、升级与应用内部闹钟入口。 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in setOf(Intent.ACTION_BOOT_COMPLETED,
                Intent.ACTION_MY_PACKAGE_REPLACED, KeepAlive.ACTION_PULSE)) return
        val pending = goAsync()
        val app = context.applicationContext
        Thread {
            try { KeepAlive.pulse(app) }
            catch (e: Exception) { Log.w("LXstats", "广播恢复检查失败", e) }
            finally { pending.finish() }
        }.start()
    }
}
