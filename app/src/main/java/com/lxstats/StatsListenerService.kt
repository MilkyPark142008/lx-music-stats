package com.lxstats

import android.content.Intent
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** 系统绑定入口；计时引擎不再依赖监听器的生命周期，也不依赖界面。 */
class StatsListenerService : NotificationListenerService() {
    override fun onListenerConnected() {
        super.onListenerConnected()
        RecorderService.ensureStarted(this)
        KeepAlive.schedule(this)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn?.packageName?.startsWith("cn.toside.music") == true)
            RecorderService.ensureStarted(this)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn?.packageName?.startsWith("cn.toside.music") == true)
            RecorderService.ensureStarted(this)
    }

    override fun onListenerDisconnected() {
        // 短暂重绑不停止引擎、不结算、不重复计次。
        KeepAlive.wakeSoon(this)
        super.onListenerDisconnected()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        KeepAlive.wakeSoon(this)
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        KeepAlive.wakeSoon(this)
        super.onDestroy()
    }
}
