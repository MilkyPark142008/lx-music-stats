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
        val source = intent.action.orEmpty()
        val followUps = intent.getIntExtra(KeepAlive.EXTRA_FOLLOW_UPS, 0).coerceIn(0, 2)
        Thread {
            try {
                // 周期/短期广播到达后续约一次周期；普通心跳检查不改变已有闹钟。
                KeepAlive.schedule(app)
                KeepAlive.pulse(
                    app,
                    source = source,
                    followUps = followUps,
                    listenerConnectedInProcess = StatsListenerService.isConnectedInProcess()
                )
            }
            catch (e: Exception) { Log.w("LXstats", "广播恢复检查失败", e) }
            finally { pending.finish() }
        }.start()
    }
}
