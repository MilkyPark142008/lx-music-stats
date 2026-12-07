package com.lxstats

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.SystemClock
import java.io.Closeable

/** 独立的跨进程状态库；不改动听歌数据库，也不用多进程不可靠的 SharedPreferences。 */
class ServiceHealthDb(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "service_health.db", null, 1), Closeable {
    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE heartbeat(name TEXT PRIMARY KEY,tick_at INTEGER NOT NULL,written_at INTEGER NOT NULL,online INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE options(name TEXT PRIMARY KEY,value INTEGER NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { }

    fun persistentNotificationEnabled(): Boolean = readableDatabase.rawQuery(
        "SELECT value FROM options WHERE name='persistent_notification'", null
    ).use { !it.moveToFirst() || it.getInt(0) != 0 }

    fun setPersistentNotificationEnabled(enabled: Boolean) {
        writableDatabase.execSQL("INSERT OR REPLACE INTO options(name,value) VALUES('persistent_notification',?)",
            arrayOf<Any>(if (enabled) 1 else 0))
    }

    fun heartbeat(name: String, online: Boolean,
                  tickAt: Long = SystemClock.elapsedRealtime(), writtenAt: Long = System.currentTimeMillis()) {
        writableDatabase.execSQL("INSERT OR REPLACE INTO heartbeat(name,tick_at,written_at,online) VALUES(?,?,?,?)",
            arrayOf<Any>(name, tickAt, writtenAt, if (online) 1 else 0))
    }

    fun readHeartbeat(name: String): ServiceHeartbeat? = readableDatabase.rawQuery(
        "SELECT tick_at,written_at,online FROM heartbeat WHERE name=?", arrayOf(name)
    ).use { if (it.moveToFirst()) ServiceHeartbeat(it.getLong(0), it.getLong(1), it.getInt(2) != 0) else null }
}

data class ServiceHeartbeat(val tickAt: Long, val writtenAt: Long, val online: Boolean) {
    fun fresh(elapsedNow: Long, wallNow: Long): Boolean = online && tickAt > 0L && writtenAt > 0L &&
        elapsedNow - tickAt in 0L..ServiceHealth.STALE_MS &&
        wallNow - writtenAt in 0L..ServiceHealth.STALE_MS
}

object ServiceHealth {
    const val LISTENER = "listener"
    const val GUARD = "guard"
    const val STATUS = "status"
    const val STATUS_BINDING = "binding-status"
    const val GUARD_BINDING = "binding-guard"
    const val LISTENER_BINDING = "binding-listener"
    const val CHECK_MS = 15_000L
    const val STALE_MS = 45_000L

    fun persistentNotificationEnabled(context: Context): Boolean = try {
        ServiceHealthDb(context).use { it.persistentNotificationEnabled() }
    } catch (e: Exception) { android.util.Log.w("LXstats", "读取保活设置失败", e); false }

    fun online(context: Context, name: String): Boolean = try {
        ServiceHealthDb(context).use { it.readHeartbeat(name) }
            ?.fresh(SystemClock.elapsedRealtime(), System.currentTimeMillis()) == true
    } catch (_: Exception) { false }

    fun beat(context: Context, name: String, online: Boolean) {
        try { ServiceHealthDb(context).use { it.heartbeat(name, online) } }
        catch (e: Exception) { android.util.Log.w("LXstats", "写入 $name 心跳失败", e) }
    }

    fun guardLabel(context: Context): String = when {
        !SecureToggle.isAccessibilityEnabled(context) -> "守护未授权（可选）"
        online(context, GUARD) -> "守护心跳在线"
        else -> "守护已授权但无新心跳，需在系统设置确认"
    }
}
