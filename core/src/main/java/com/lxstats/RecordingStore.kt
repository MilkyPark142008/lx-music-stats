package com.lxstats

import android.content.Context

/** 所有统计写入只有 LXstats StatusService 内的 PlaybackRecorder 一个入口；每拍在同一事务更新汇总和明细。 */
data class RecordingRow(
    val eventId: Long, val key: String, val title: String, val artist: String,
    val date: String, val startedAt: String, val ms: Long,
    val lastPosition: Long, val lastSeenAt: Long
)

class RecordingStore(context: Context) : AutoCloseable {
    private val helper = StatsDb(context)

    fun restore(): RecordingRow? = helper.readableDatabase.rawQuery(
        "SELECT a.event_id,a.track_key,e.title,e.artist,e.date,e.started_at,e.ms,a.last_position,a.last_seen_at " +
            "FROM active_recording a JOIN events e ON e.id=a.event_id WHERE a.id=1", null
    ).use { c ->
        if (!c.moveToFirst()) null else RecordingRow(
            c.getLong(0), c.getString(1), c.getString(2), c.getString(3),
            c.getString(4), c.getString(5), c.getLong(6), c.getLong(7), c.getLong(8)
        )
    }

    fun clear() {
        helper.writableDatabase.execSQL("DELETE FROM active_recording WHERE id=1")
    }

    fun checkpoint(row: RecordingRow, position: Long, now: Long) {
        helper.writableDatabase.execSQL(
            "UPDATE active_recording SET last_position=?,last_seen_at=? WHERE id=1 AND event_id=?",
            arrayOf<Any>(position, now, row.eventId)
        )
    }

    /** 返回已提交的会话；提交失败不改变调用方内存，下次可安全重试。 */
    fun append(
        current: RecordingRow?, key: String, title: String, artist: String,
        date: String, startedAt: String, delta: Long, position: Long, now: Long
    ): RecordingRow {
        require(delta > 0L)
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val first = current == null
            val sessionDate = current?.date ?: date
            val sessionStart = current?.startedAt ?: startedAt
            val id = current?.eventId ?: run {
                db.execSQL(
                    "INSERT INTO events(date,started_at,title,artist,ms) VALUES(?,?,?,?,0)",
                    arrayOf<Any>(sessionDate, sessionStart, title, artist)
                )
                db.rawQuery("SELECT last_insert_rowid()", null).use { c -> c.moveToFirst(); c.getLong(0) }
            }
            db.execSQL("INSERT OR IGNORE INTO daily(date,ms) VALUES(?,0)", arrayOf(sessionDate))
            db.execSQL("UPDATE daily SET ms=ms+? WHERE date=?", arrayOf<Any>(delta, sessionDate))
            db.execSQL(
                "INSERT OR IGNORE INTO tracks(key,title,artist,ms,plays,first_date,last_date) VALUES(?,?,?,0,0,?,?)",
                arrayOf<Any>(key, title, artist, sessionDate, sessionDate)
            )
            db.execSQL(
                "UPDATE tracks SET ms=ms+?,plays=plays+?,last_date=?,title=?,artist=? WHERE key=?",
                arrayOf<Any>(delta, if (first) 1 else 0, sessionDate, title, artist, key)
            )
            db.execSQL("UPDATE events SET ms=ms+? WHERE id=?", arrayOf<Any>(delta, id))
            db.execSQL(
                "INSERT OR REPLACE INTO active_recording(id,event_id,track_key,last_position,last_seen_at) VALUES(1,?,?,?,?)",
                arrayOf<Any>(id, key, position, now)
            )
            db.setTransactionSuccessful()
            return RecordingRow(id, key, title, artist, sessionDate, sessionStart,
                (current?.ms ?: 0L) + delta, position, now)
        } finally {
            db.endTransaction()
        }
    }

    override fun close() = helper.close()
}
