package com.lxstats
import android.content.Context
import android.content.ComponentName
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import com.lxstats.runtime.service.StatusService
class StatsListenerService : NotificationListenerService() {
    override fun onListenerConnected() { super.onListenerConnected(); StatusService.autoStart() }
    override fun onListenerDisconnected() { super.onListenerDisconnected(); requestSystemRebind(this) }
    companion object {
        private var requestedAt = -60_000L
        @Synchronized fun requestSystemRebind(context: Context) {
            if (!MediaAccess.granted(context)) return
            val now = SystemClock.elapsedRealtime()
            if (now - requestedAt < 60_000L) return
            requestedAt = now
            requestRebind(ComponentName(context, StatsListenerService::class.java))
        }
    }
}
