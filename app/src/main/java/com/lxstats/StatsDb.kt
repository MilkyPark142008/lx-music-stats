package com.lxstats

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.Closeable
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class DayRow(val date: String, val ms: Long)
data class TrackRow(val title: String, val artist: String, val ms: Long, val plays: Long, val lastDate: String)
data class ExportResult(val dir: String, val files: List<String>)
data class DiagnosticRow(val at: Long, val kind: String, val detail: String)

/**
 * 服务进程（:stats）与界面进程（主进程）之间的实时状态桥。
 * 服务每秒写一行，界面每秒读一行 —— 用数据库而不是静态变量。
 * 界面任务不控制计时生命周期；独立进程仍可能被厂商按整个应用清理。
 */
data class LiveRow(
    val tickAt: Long, val connected: Boolean, val state: String,
    val title: String, val artist: String, val sessionMs: Long,
    val pkg: String, val durationMs: Long, val posMs: Long,
    val speed: Float, val debug: String, val writtenAt: Long = System.currentTimeMillis(),
    val countedAt: Long = 0L
)

// 旧 Android 的 SQLiteOpenHelper 只有 close() 方法，并未实现 AutoCloseable。
// 显式实现 Java Closeable，使 Kotlin use 在 minSdk 26 及以上都能安全关闭资源。
class StatsDb(ctx: Context) : SQLiteOpenHelper(ctx.applicationContext, "lxstats.db", null, 5), Closeable {

    private val appCtx = ctx.applicationContext

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        // 多进程并发读写的标准做法：写不阻塞读
        try { db.enableWriteAheadLogging() } catch (e: Throwable) { }
    }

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
        createLiveTable(db)
        createRecordingTable(db)
        createDiagnosticsTable(db)
    }

    private fun createRecordingTable(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS active_recording (" +
            "id INTEGER PRIMARY KEY CHECK(id=1), event_id INTEGER NOT NULL, " +
            "track_key TEXT NOT NULL, last_position INTEGER, last_seen_at INTEGER)")
    }

    private fun createLiveTable(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS live (" +
                "id INTEGER PRIMARY KEY CHECK (id=1), tick_at INTEGER, connected INTEGER, " +
                "state TEXT, title TEXT, artist TEXT, session_ms INTEGER, pkg TEXT, " +
                "duration_ms INTEGER, pos_ms INTEGER, speed REAL, debug TEXT, written_at INTEGER NOT NULL DEFAULT 0, " +
                "counted_at INTEGER NOT NULL DEFAULT 0)"
        )
    }

    /** 数据库升级只增表，保留所有已有统计。 */
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        createLiveTable(db)
        createRecordingTable(db)
        val hasWrittenAt = db.rawQuery("PRAGMA table_info(live)", null).use { cursor ->
            var found = false
            while (cursor.moveToNext()) if (cursor.getString(1) == "written_at") found = true
            found
        }
        if (!hasWrittenAt)
            db.execSQL("ALTER TABLE live ADD COLUMN written_at INTEGER NOT NULL DEFAULT 0")
        val hasCountedAt = db.rawQuery("PRAGMA table_info(live)", null).use { cursor ->
            var found = false
            while (cursor.moveToNext()) if (cursor.getString(1) == "counted_at") found = true
            found
        }
        if (!hasCountedAt)
            db.execSQL("ALTER TABLE live ADD COLUMN counted_at INTEGER NOT NULL DEFAULT 0")
        createDiagnosticsTable(db)
    }

    private fun createDiagnosticsTable(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS service_diagnostics (" +
            "id INTEGER PRIMARY KEY AUTOINCREMENT, at INTEGER NOT NULL, kind TEXT NOT NULL, detail TEXT NOT NULL)")
    }

    /** 仅保存最近 100 条事件，不保存逐秒日志。 */
    fun recordDiagnostic(kind: String, detail: String, at: Long = System.currentTimeMillis()) {
        val database = writableDatabase
        database.beginTransaction()
        try {
            database.execSQL("INSERT INTO service_diagnostics(at,kind,detail) VALUES(?,?,?)",
                arrayOf<Any>(at, kind, detail.take(1000)))
            database.execSQL("DELETE FROM service_diagnostics WHERE id NOT IN " +
                "(SELECT id FROM service_diagnostics ORDER BY id DESC LIMIT 100)")
            database.setTransactionSuccessful()
        } finally { database.endTransaction() }
    }

    fun diagnosticRows(limit: Int = 8): List<DiagnosticRow> = readableDatabase.rawQuery(
        "SELECT at,kind,detail FROM service_diagnostics ORDER BY id DESC LIMIT ${limit.coerceIn(0, 100)}", null
    ).use { cursor ->
        val out = ArrayList<DiagnosticRow>()
        while (cursor.moveToNext()) out.add(DiagnosticRow(cursor.getLong(0), cursor.getString(1), cursor.getString(2)))
        out
    }

    fun diagnosticText(limit: Int = 8): String {
        val format = SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA)
        return diagnosticRows(limit).joinToString("\n") { "${format.format(Date(it.at))} ${it.kind} · ${it.detail}" }
    }

    fun writeLive(r: LiveRow) {
        try {
            writableDatabase.execSQL(
                "INSERT OR REPLACE INTO live" +
                    "(id,tick_at,connected,state,title,artist,session_ms,pkg,duration_ms,pos_ms,speed,debug,written_at,counted_at)" +
                    " VALUES(1,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                arrayOf<Any>(
                    r.tickAt, if (r.connected) 1 else 0, r.state, r.title, r.artist,
                    r.sessionMs, r.pkg, r.durationMs, r.posMs, r.speed.toDouble(), r.debug, r.writtenAt, r.countedAt
                )
            )
        } catch (e: Exception) { android.util.Log.e("LXstats", "写入心跳失败", e) }
    }

    fun readLive(): LiveRow? {
        return try {
            val c = readableDatabase.rawQuery("SELECT * FROM live WHERE id=1", null)
            val r = if (c.moveToFirst()) {
                LiveRow(
                    tickAt = c.getLong(1), connected = c.getInt(2) == 1,
                    state = c.getString(3) ?: "", title = c.getString(4) ?: "",
                    artist = c.getString(5) ?: "", sessionMs = c.getLong(6),
                    pkg = c.getString(7) ?: "", durationMs = c.getLong(8),
                    posMs = c.getLong(9), speed = c.getDouble(10).toFloat(),
                    debug = c.getString(11) ?: "", writtenAt = c.getLong(12), countedAt = c.getLong(13)
                )
            } else null
            c.close()
            r
        } catch (e: Throwable) {
            null
        }
    }

    fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date())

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

    fun dayRows(limit: Int? = 60): List<DayRow> {
        val out = ArrayList<DayRow>()
        val c = readableDatabase.rawQuery("SELECT date,ms FROM daily ORDER BY date DESC" +
            (limit?.let { " LIMIT ${it.coerceAtLeast(0)}" } ?: ""), null)
        while (c.moveToNext()) out.add(DayRow(c.getString(0), c.getLong(1)))
        c.close()
        return out
    }

    fun trackRows(limit: Int? = 100): List<TrackRow> {
        val out = ArrayList<TrackRow>()
        val c = readableDatabase.rawQuery(
            "SELECT title,artist,ms,plays,last_date FROM tracks ORDER BY ms DESC" +
                (limit?.let { " LIMIT ${it.coerceAtLeast(0)}" } ?: ""), null
        )
        while (c.moveToNext()) {
            out.add(TrackRow(c.getString(0), c.getString(1), c.getLong(2), c.getLong(3), c.getString(4)))
        }
        c.close()
        return out
    }

    private fun esc(s: String): String {
        val v = s.replace("\"", "\"\"")
        return if (v.any { it == ',' || it == '\n' || it == '\r' || it == '"' }) "\"$v\"" else v
    }

    private data class CsvFile(val name: String, val content: String)

    private fun buildCsvFiles(): List<CsvFile> {
        val sbDay = StringBuilder("date,seconds\n")
        dayRows(null).forEach { sbDay.append(esc(it.date)).append(',').append(it.ms / 1000).append('\n') }

        val sbTrack = StringBuilder("title,artist,seconds,plays,last_date\n")
        trackRows(null).forEach {
            sbTrack.append(esc(it.title)).append(',').append(esc(it.artist)).append(',')
                .append(it.ms / 1000).append(',').append(it.plays).append(',')
                .append(esc(it.lastDate)).append('\n')
        }

        val sbEvent = StringBuilder("date,started_at,title,artist,seconds\n")
        val c = readableDatabase.rawQuery(
            "SELECT date,started_at,title,artist,ms FROM events ORDER BY id DESC", null
        )
        while (c.moveToNext()) {
            sbEvent.append(esc(c.getString(0))).append(',').append(esc(c.getString(1))).append(',')
                .append(esc(c.getString(2))).append(',').append(esc(c.getString(3))).append(',')
                .append(c.getLong(4) / 1000).append('\n')
        }
        c.close()

        val diagnostics = StringBuilder("time,kind,detail\n")
        diagnosticRows(100).forEach {
            diagnostics.append(esc(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date(it.at))))
                .append(',').append(esc(it.kind)).append(',').append(esc(it.detail)).append('\n')
        }
        return listOf(
            CsvFile("daily.csv", sbDay.toString()),
            CsvFile("tracks.csv", sbTrack.toString()),
            CsvFile("events.csv", sbEvent.toString()),
            CsvFile("diagnostics.csv", diagnostics.toString())
        )
    }

    /** 导出到手机「Download/lxstats/」，在文件管理里可直接看到。 */
    fun exportCsv(): ExportResult {
        val files = buildCsvFiles()
        val label = "Download/lxstats/"
        val written = ArrayList<String>()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = appCtx.contentResolver
                val path = "${Environment.DIRECTORY_DOWNLOADS}/lxstats/"
                for (f in files) {
                    val old = ArrayList<Uri>()
                    resolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        arrayOf(MediaStore.MediaColumns._ID),
                        "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?",
                        arrayOf(f.name, path), null)?.use { c ->
                        while (c.moveToNext()) old.add(android.content.ContentUris.withAppendedId(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0)))
                    }
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, f.name)
                        put(MediaStore.MediaColumns.MIME_TYPE, "text/csv")
                        put(MediaStore.MediaColumns.RELATIVE_PATH, path)
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        ?: throw java.io.IOException("无法创建 ${f.name}")
                    try {
                        val stream = resolver.openOutputStream(uri, "w")
                            ?: throw java.io.IOException("无法打开 ${f.name}")
                        stream.use { it.write(f.content.toByteArray(Charsets.UTF_8)) }
                        // 新文件完整写入后才删旧文件；路径精确匹配，不能误删 lxstats-backup。
                        values.clear()
                        values.put(MediaStore.MediaColumns.DISPLAY_NAME, f.name)
                        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                        if (resolver.update(uri, values, null, null) <= 0)
                            throw java.io.IOException("无法发布 ${f.name}")
                        old.forEach { oldUri ->
                            try { resolver.delete(oldUri, null, null) } catch (_: Exception) { }
                        }
                        written.add(label + f.name)
                    } catch (e: Exception) {
                        try { resolver.delete(uri, null, null) } catch (_: Exception) { }
                        throw e
                    }
                }
            } else {
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "lxstats")
                if (!dir.exists() && !dir.mkdirs()) throw java.io.IOException("无法创建下载目录")
                for (f in files) {
                    File(dir, f.name).writeText(f.content, Charsets.UTF_8)
                    written.add(label + f.name)
                }
            }
            return ExportResult(label, written)
        } catch (_: Exception) {
            // 包括无权限、部分写入失败、MediaStore 异常；备用目录始终导出完整四份。
            val base = appCtx.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: appCtx.filesDir
            val dir = File(base, "export")
            if (!dir.exists() && !dir.mkdirs()) throw java.io.IOException("无法创建备用导出目录")
            val fallback = files.map { f ->
                File(dir, f.name).writeText(f.content, Charsets.UTF_8)
                f.name
            }
            return ExportResult("${dir.absolutePath}（备用）", fallback)
        }
    }
}
