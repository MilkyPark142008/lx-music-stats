package com.lxstats

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.service.notification.NotificationListenerService

/**
 * 两个作用：
 * 1. 让华为/小米/OPPO/vivo 等 ROM 的「自启动管理」列表收录 LXstats
 *    （这类列表通常只显示注册了 BOOT_COMPLETED 的应用，否则用户根本找不到本 App）；
 * 2. 开机后主动请求系统重新绑定通知监听服务，避免重启后统计不工作。
 *
 * 注意：它不会自己弹界面、不会偷偷后台常驻，只是给系统一个"请在开机时叫醒我"的登记。
 * 真正允许不允许，完全由用户在自启动管理里决定。
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != "android.intent.action.QUICKBOOT_POWERON" &&
            action != "com.htc.intent.action.QUICKBOOT_POWERON"
        ) return

        val granted = try {
            val raw = Settings.Secure.getString(
                context.contentResolver, "enabled_notification_listeners"
            )
            raw?.split(":")?.any { item ->
                item.indexOf('/') > 0 && item.substring(0, item.indexOf('/')).trim() == context.packageName
            } ?: false
        } catch (e: Throwable) {
            false
        }

        if (granted) {
            try {
                NotificationListenerService.requestRebind(
                    ComponentName(context, StatsListenerService::class.java)
                )
            } catch (e: Throwable) {
                // 部分 ROM 会拒绝，等用户打开一次 App 后系统会自行绑定
            }
        }
    }
}
