package com.lxstats

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class DayRow(val date: String, val ms: Long)
data class TrackRow(val title: String, val artist: String, val ms: Long, val plays: Long, val lastDate: String)
data class ExportResult(val dir: String, val files: List<String>)

class StatsDb(ctx: Context) : SQLiteOpenHelper(ctx.applicationContext, "lxstats.db", null, 1) {

    private val appCtx = ctx.applicationContext

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS daily (date TEXT PRIMARY KEY, ms INTEGER NOT NULL DEFAULT 0)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS tracks (" +
                "key TEXT PRIMARY KEY, title TEXT, artist TEXT, " +
                "ms INTEGER NOT NULL DEFAULT 0, plays INTEGER NOT NULL DEFAULT 0, " +
                "first_date TEXT, last_date TEXT)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS events (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, date TEXT, started_at TEXT, " +
                "title TEXT, artist TEXT, ms INTEGER)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date())

    fun addDuration(date: String, key: String, title: String, artist: String, deltaMs: Long) {
        if (deltaMs <= 0) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            var c = db.rawQuery("SELECT ms FROM daily WHERE date=?", arrayOf(date))
            val hasDay = c.moveToFirst()
            c.close()
            if (hasDay) {
                db.execSQL("UPDATE daily SET ms=ms+? WHERE date=?", arrayOf<Any>(deltaMs, date))
            } else {
                db.execSQL("INSERT INTO daily(date,ms) VALUES(?,?)", arrayOf<Any>(date, deltaMs))
            }

            c = db.rawQuery("SELECT ms FROM tracks WHERE key=?", arrayOf(key))
            val hasTrack = c.moveToFirst()
            c.close()
            if (hasTrack) {
                db.execSQL(
                    "UPDATE tracks SET ms=ms+?, last_date=?, title=?, artist=? WHERE key=?",
                    arrayOf<Any>(deltaMs, date, title, artist, key)
                )
            } else {
                db.execSQL(
                    "INSERT INTO tracks(key,title,artist,ms,plays,first_date,last_date) VALUES(?,?,?,?,0,?,?)",
                    arrayOf<Any>(key, title, artist, deltaMs, date, date)
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun bumpPlayCount(date: String, key: String, title: String, artist: String) {
        val db = writableDatabase
        val c = db.rawQuery("SELECT plays FROM tracks WHERE key=?", arrayOf(key))
        val exists = c.moveToFirst()
        c.close()
        if (exists) {
            db.execSQL(
                "UPDATE tracks SET plays=plays+1, last_date=?, title=?, artist=? WHERE key=?",
                arrayOf<Any>(date, title, artist, key)
            )
        } else {
            db.execSQL(
                "INSERT INTO tracks(key,title,artist,ms,plays,first_date,last_date) VALUES(?,?,?,0,1,?,?)",
                arrayOf<Any>(key, title, artist, date, date)
            )
        }
    }

    fun addEvent(date: String, startedAt: String, title: String, artist: String, ms: Long) {
        if (ms <= 0) return
        writableDatabase.execSQL(
            "INSERT INTO events(date,started_at,title,artist,ms) VALUES(?,?,?,?,?)",
            arrayOf<Any>(date, startedAt, title, artist, ms)
        )
    }

    fun totalMs(): Long = queryLong("SELECT COALESCE(SUM(ms),0) FROM daily", null)

    fun todayMsByDate(): Long =
        queryLong("SELECT COALESCE(ms,0) FROM daily WHERE date=?", arrayOf(today()))

    fun totalPlays(): Long = queryLong("SELECT COALESCE(SUM(plays),0) FROM tracks", null)

    private fun queryLong(sql: String, args: Array<String>?): Long {
        val c = readableDatabase.rawQuery(sql, args)
        var v = 0L
        if (c.moveToFirst()) v = c.getLong(0)
        c.close()
        return v
    }

    fun dayRows(): List<DayRow> {
        val out = ArrayList<DayRow>()
        val c = readableDatabase.rawQuery("SELECT date,ms FROM daily ORDER BY date DESC LIMIT 60", null)
        while (c.moveToNext()) out.add(DayRow(c.getString(0), c.getLong(1)))
        c.close()
        return out
    }

    fun trackRows(): List<TrackRow> {
        val out = ArrayList<TrackRow>()
        val c = readableDatabase.rawQuery(
            "SELECT title,artist,ms,plays,last_date FROM tracks ORDER BY ms DESC LIMIT 100", null
        )
        while (c.moveToNext()) {
            out.add(TrackRow(c.getString(0), c.getString(1), c.getLong(2), c.getLong(3), c.getString(4)))
        }
        c.close()
        return out
    }

    private fun esc(s: String): String {
        val v = s.replace("\"", "\"\"")
        return if (v.any { it == ',' || it == '\n' || it == '"' }) "\"$v\"" else v
    }

    private data class CsvFile(val name: String, val content: String)

    private fun buildCsvFiles(): List<CsvFile> {
        val sbDay = StringBuilder("date,seconds\n")
        dayRows().forEach { sbDay.append(esc(it.date)).append(',').append(it.ms / 1000).append('\n') }

        val sbTrack = StringBuilder("title,artist,seconds,plays,last_date\n")
        trackRows().forEach {
            sbTrack.append(esc(it.title)).append(',').append(esc(it.artist)).append(',')
                .append(it.ms / 1000).append(',').append(it.plays).append(',')
                .append(esc(it.lastDate)).append('\n')
        }

        val sbEvent = StringBuilder("date,started_at,title,artist,seconds\n")
        val c = readableDatabase.rawQuery(
            "SELECT date,started_at,title,artist,ms FROM events ORDER BY id DESC LIMIT 20000", null
        )
        while (c.moveToNext()) {
            sbEvent.append(esc(c.getString(0))).append(',').append(esc(c.getString(1))).append(',')
                .append(esc(c.getString(2))).append(',').append(esc(c.getString(3))).append(',')
                .append(c.getLong(4) / 1000).append('\n')
        }
        c.close()

        return listOf(
            CsvFile("daily.csv", sbDay.toString()),
            CsvFile("tracks.csv", sbTrack.toString()),
            CsvFile("events.csv", sbEvent.toString())
        )
    }

    /** 导出到手机「Download/lxstats/」，在文件管理里可直接看到。 */
    fun exportCsv(): ExportResult {
        val files = buildCsvFiles()
        val label = "Download/lxstats/"
        val written = ArrayList<String>()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = appCtx.contentResolver
            for (f in files) {
                // 先删同名旧文件，避免系统生成 daily(1).csv 这类副本
                resolver.delete(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
                    arrayOf(f.name, "${Environment.DIRECTORY_DOWNLOADS}/lxstats%")
                )
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, f.name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "text/csv")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/lxstats")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri: Uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: continue
                resolver.openOutputStream(uri, "w")?.use {
                    it.write(f.content.toByteArray(Charsets.UTF_8))
                } ?: continue
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                written.add(label + f.name)
            }
        } else {
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "lxstats"
            )
            dir.mkdirs()
            for (f in files) {
                File(dir, f.name).writeText(f.content, Charsets.UTF_8)
                written.add(label + f.name)
            }
        }

        if (written.isEmpty()) {
            // 极少数 ROM 的 MediaStore 异常时退回私有目录，保证数据不丢
            val base = appCtx.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: appCtx.filesDir
            val dir = File(base, "export")
            dir.mkdirs()
            for (f in files) {
                File(dir, f.name).writeText(f.content, Charsets.UTF_8)
                written.add(f.name)
            }
            return ExportResult("Android/data/com.lxstats/files/Documents/export/（备用）", written)
        }
        return ExportResult(label, written)
    }
}
