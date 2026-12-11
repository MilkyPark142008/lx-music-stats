package com.lxstats
import android.content.Context
import android.content.ComponentName
import android.os.SystemClock
import android.provider.Settings
object MediaAccess {
    fun granted(context: Context): Boolean {
        val own = ComponentName(context, StatsListenerService::class.java)
        return Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
            .orEmpty().split(':').mapNotNull(ComponentName::unflattenFromString).contains(own)
    }
    fun running(live: LiveRow?): Boolean {
        if (live == null || live.state == "SERVICE_STOPPED") return false
        return SystemClock.elapsedRealtime() - live.tickAt in 0L..45_000L &&
            System.currentTimeMillis() - live.writtenAt in 0L..45_000L
    }
}
