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
class RecordingStoreTest {
    private lateinit var context: Context

    @Before fun reset() {
        context = RuntimeEnvironment.getApplication()
        context.deleteDatabase("lxstats.db")
    }
    @After fun clean() { context.deleteDatabase("lxstats.db") }

    @Test fun helperUseClosesDatabaseOnSupportedOldAndroid() {
        val helper = StatsDb(context)
        // 明确走 Closeable.use，不能只依赖 compileSdk 中父类的新接口。
        val resource: java.io.Closeable = helper
        val database = helper.writableDatabase
        resource.use { assertTrue(database.isOpen) }
        assertFalse(database.isOpen)
        // 关闭后可以重新打开同一数据库，不修改或删除已有数据。
        StatsDb(context).use { reopened -> assertEquals(0L, reopened.totalMs()) }
    }

    @Test fun everyCheckpointCommitsSummaryAndEventTogether() {
        RecordingStore(context).use { store ->
            val first = store.append(null, "song", "Title", "Artist", "2026-01-01",
                "2026-01-01 12:00:00", 1000L, 1000L, 100_000L)
            val second = store.append(first, "song", "Title", "Artist", "2026-01-01",
                first.startedAt, 1500L, 2500L, 101_500L)
            StatsDb(context).use { helper ->
                assertEquals(2500L, helper.totalMs())
                assertEquals(1L, helper.totalPlays())
                assertEquals(2500L, helper.trackRows().single().ms)
                assertEquals(2500L, second.ms)
                assertEquals(second.eventId, store.restore()!!.eventId)
                helper.readableDatabase.rawQuery("SELECT ms FROM events", null).use { c ->
                    assertTrue(c.moveToFirst())
                    assertEquals(2500L, c.getLong(0))
                }
            }
        }
    }

    @Test fun restoreDoesNotCountUnobservedDowntimeOrDuplicatePlay() {
        RecordingStore(context).use { store ->
            val row = store.append(null, "song", "Title", "Artist", "2026-01-01",
                "2026-01-01 12:00:00", 1000L, 1000L, 100_000L)
            store.checkpoint(row, 5000L, 104_000L)
        }
        RecordingStore(context).use { store ->
            val row = store.restore()!!
            assertEquals(1000L, row.ms)
            assertEquals(5000L, row.lastPosition)
            store.append(row, row.key, row.title, row.artist, row.date, row.startedAt,
                1000L, 6000L, 105_000L)
        }
        StatsDb(context).use { helper ->
            assertEquals(2000L, helper.totalMs())
            assertEquals(1L, helper.totalPlays())
        }
    }

    @Test fun repeatStartsSeparateEventOnlyAfterObservedTime() {
        RecordingStore(context).use { store ->
            store.append(null, "song", "Title", "Artist", "2026-01-01", "start", 1000L, 1000L, 100_000L)
            store.clear()
            assertNull(store.restore())
            store.append(null, "song", "Title", "Artist", "2026-01-01", "repeat", 1000L, 1000L, 101_000L)
        }
        StatsDb(context).use { helper ->
            assertEquals(2000L, helper.totalMs())
            assertEquals(2L, helper.totalPlays())
        }
    }

    @Test fun versionThreeUpgradePreservesDataAndInvalidatesOldHeartbeat() {
        context.openOrCreateDatabase("lxstats.db", Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("CREATE TABLE daily(date TEXT PRIMARY KEY,ms INTEGER NOT NULL)")
            db.execSQL("INSERT INTO daily VALUES('2026-01-01',1234)")
            db.execSQL("CREATE TABLE live(id INTEGER PRIMARY KEY,tick_at INTEGER,connected INTEGER," +
                "state TEXT,title TEXT,artist TEXT,session_ms INTEGER,pkg TEXT,duration_ms INTEGER," +
                "pos_ms INTEGER,speed REAL,debug TEXT)")
            db.execSQL("INSERT INTO live VALUES(1,1000,1,'PLAYING','title','artist',1000,'pkg',10000,1000,1,'old')")
            db.version = 3
        }
        StatsDb(context).use { helper ->
            assertEquals(1234L, helper.totalMs())
            assertEquals(0L, helper.readLive()!!.writtenAt)
            assertEquals(0L, helper.readLive()!!.countedAt)
            assertEquals(5, helper.readableDatabase.version)
            helper.recordDiagnostic("UPGRADE", "旧统计保留")
            assertEquals("UPGRADE", helper.diagnosticRows().single().kind)
        }
    }
}