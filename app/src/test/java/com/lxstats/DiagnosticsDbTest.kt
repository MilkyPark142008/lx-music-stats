package com.lxstats

import android.content.Context
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 28], manifest = Config.NONE)
class DiagnosticsDbTest {
    private lateinit var context: Context
    @Before fun reset() {
        context = RuntimeEnvironment.getApplication()
        context.deleteDatabase("lxstats.db")
    }
    @After fun clean() { context.deleteDatabase("lxstats.db") }

    @Test fun diagnosticsSurviveReopenAreBoundedAndDoNotChangeStatistics() {
        StatsDb(context).use { db ->
            repeat(105) { db.recordDiagnostic("EVENT", "event $it", it.toLong()) }
            assertEquals(100, db.diagnosticRows(100).size)
            assertEquals("event 104", db.diagnosticRows(1).single().detail)
            assertEquals("event 5", db.diagnosticRows(100).last().detail)
            assertEquals(0L, db.totalMs())
            assertEquals(0L, db.totalPlays())
        }
        StatsDb(context).use { db -> assertEquals(100, db.diagnosticRows(100).size) }
    }

    @Test fun livePreservesEffectiveCountTimeAcrossProcesses() {
        StatsDb(context).use { db ->
            db.writeLive(LiveRow(1000L, true, "PLAYING", "Title", "Artist", 1000L,
                "pkg", 10000L, 1000L, 1f, "ok", writtenAt = 2000L, countedAt = 1900L))
        }
        StatsDb(context).use { db ->
            assertEquals(1900L, db.readLive()!!.countedAt)
            assertEquals(2000L, db.readLive()!!.writtenAt)
        }
    }

    @Test fun versionFourUpgradePreservesActiveRecordingAndPlayCount() {
        var eventId = 0L
        RecordingStore(context).use { store ->
            eventId = store.append(null, "song", "Title", "Artist", "2026-01-01",
                "2026-01-01 12:00:00", 1234L, 1234L, 100_000L).eventId
        }
        // 模拟真实 v4：保留统计/事件/活动录制，只还原当时的 live 结构和版本。
        context.openOrCreateDatabase("lxstats.db", Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("DROP TABLE service_diagnostics")
            db.execSQL("ALTER TABLE live RENAME TO live_v5")
            db.execSQL("CREATE TABLE live(id INTEGER PRIMARY KEY,tick_at INTEGER,connected INTEGER," +
                "state TEXT,title TEXT,artist TEXT,session_ms INTEGER,pkg TEXT,duration_ms INTEGER," +
                "pos_ms INTEGER,speed REAL,debug TEXT,written_at INTEGER NOT NULL DEFAULT 0)")
            db.execSQL("DROP TABLE live_v5")
            db.version = 4
        }
        RecordingStore(context).use { store ->
            val restored = store.restore()!!
            assertEquals(eventId, restored.eventId)
            assertEquals(1234L, restored.ms)
            assertEquals(100_000L, restored.lastSeenAt)
            store.append(restored, restored.key, restored.title, restored.artist, restored.date,
                restored.startedAt, 1000L, 2234L, 101_000L)
        }
        StatsDb(context).use { db ->
            assertEquals(2234L, db.totalMs())
            assertEquals(2234L, db.trackRows().single().ms)
            assertEquals(1L, db.totalPlays())
            db.readableDatabase.rawQuery("SELECT id,ms FROM events", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(eventId, cursor.getLong(0))
                assertEquals(2234L, cursor.getLong(1))
                assertFalse(cursor.moveToNext())
            }
            assertEquals(5, db.readableDatabase.version)
        }
    }

    @Test fun versionFourUpgradeAddsDiagnosticsWithoutLosingHeartbeatOrTotals() {
        context.openOrCreateDatabase("lxstats.db", Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("CREATE TABLE daily(date TEXT PRIMARY KEY,ms INTEGER NOT NULL)")
            db.execSQL("INSERT INTO daily VALUES('2026-01-01',1234)")
            db.execSQL("CREATE TABLE live(id INTEGER PRIMARY KEY,tick_at INTEGER,connected INTEGER," +
                "state TEXT,title TEXT,artist TEXT,session_ms INTEGER,pkg TEXT,duration_ms INTEGER," +
                "pos_ms INTEGER,speed REAL,debug TEXT,written_at INTEGER NOT NULL DEFAULT 0)")
            db.execSQL("INSERT INTO live VALUES(1,1000,1,'PLAYING','Title','Artist',1000,'pkg',10000,1000,1,'old',2000)")
            db.version = 4
        }
        StatsDb(context).use { db ->
            assertEquals(5, db.readableDatabase.version)
            assertEquals(1234L, db.totalMs())
            assertEquals(2000L, db.readLive()!!.writtenAt)
            assertEquals(0L, db.readLive()!!.countedAt)
            db.recordDiagnostic("UPGRADE", "ok")
            assertEquals("ok", db.diagnosticRows().single().detail)
        }
    }
}
