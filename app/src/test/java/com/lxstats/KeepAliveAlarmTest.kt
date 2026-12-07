package com.lxstats

import android.app.AlarmManager
import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/** Android 26 通过安全设置模拟用户已授予通知使用权，不启动实际后台服务。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26], manifest = Config.NONE)
class KeepAliveAlarmTest {
    private lateinit var context: Context
    private lateinit var manager: AlarmManager

    @Before fun reset() {
        context = RuntimeEnvironment.getApplication()
        context.deleteDatabase("lxstats.db")
        context.deleteDatabase("service_health.db")
        ServiceHealthDb(context).use { it.setPersistentNotificationEnabled(false) }
        context.getFileStreamPath("recovery.lock").delete()
        manager = context.getSystemService(AlarmManager::class.java)
        Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", SecureToggle.NLS_SVC)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
    }

    @After fun clean() {
        KeepAlive.cancel(context)
        context.deleteDatabase("lxstats.db")
        context.deleteDatabase("service_health.db")
        context.getFileStreamPath("recovery.lock").delete()
        Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", "")
    }

    @Test fun healthyGuardHeartbeatDoesNotPostponePeriodicAlarm() {
        KeepAlive.schedule(context)
        val due = shadowOf(manager).peekNextScheduledAlarm()!!.triggerAtTime
        repeat(4) {
            ShadowSystemClock.advanceBy(Duration.ofSeconds(15))
            StatsDb(context).use { db ->
                db.writeLive(LiveRow(SystemClock.elapsedRealtime(), true, "NONE", "", "", 0L,
                    "pkg", 0L, -1L, 0f, "ready"))
            }
            ServiceHealth.beat(context, ServiceHealth.LISTENER, true)
            KeepAlive.pulse(context, source = "guard-heartbeat")
            assertEquals(due, shadowOf(manager).peekNextScheduledAlarm()!!.triggerAtTime)
        }
    }

    @Test fun throttledShortRecoverySchedulesRemainingCooldownInsteadOfDroppingIt() {
        val now = System.currentTimeMillis()
        java.io.RandomAccessFile(context.getFileStreamPath("recovery.lock"), "rw").use { it.writeLong(now) }
        val elapsed = SystemClock.elapsedRealtime()
        KeepAlive.pulse(context, source = "short-alarm", followUps = 2)
        val alarm = shadowOf(manager).peekNextScheduledAlarm()!!
        assertTrue(alarm.triggerAtTime - elapsed in 1000L..(RecoveryPolicy.RETRY_MS + 1000L))
        assertEquals(1, shadowOf(alarm.operation!!).savedIntent.getIntExtra(KeepAlive.EXTRA_FOLLOW_UPS, -1))
    }

    @Test fun sameProcessLockContentionKeepsOneFollowUp() {
        java.io.RandomAccessFile(context.getFileStreamPath("recovery.lock"), "rw").use { file ->
            val lock = file.channel.lock()
            try {
                KeepAlive.pulse(context, source = "short-alarm", followUps = 2)
                val alarm = shadowOf(manager).peekNextScheduledAlarm()!!
                assertEquals(1, shadowOf(alarm.operation!!).savedIntent.getIntExtra(KeepAlive.EXTRA_FOLLOW_UPS, -1))
            } finally { lock.release() }
        }
    }

    @Test fun healthyRecorderWithoutStatusHeartbeatRequestsOnlyStatusRecovery() {
        ServiceHealthDb(context).use { it.setPersistentNotificationEnabled(true) }
        StatsDb(context).use { db ->
            db.writeLive(LiveRow(SystemClock.elapsedRealtime(), true, "NONE", "", "", 0L,
                "pkg", 0L, -1L, 0f, "ready"))
        }
        ServiceHealth.beat(context, ServiceHealth.LISTENER, true)
        KeepAlive.pulse(context, source = "status-missing")
        StatsDb(context).use { db ->
            val diagnostic = db.diagnosticRows().first { it.kind == "RECOVERY_REQUEST" }
            assertTrue(diagnostic.detail.contains("状态监控启动="))
            assertTrue(diagnostic.detail.contains("重绑请求=null"))
            assertTrue(KeepAlive.ready(db.readLive()))
            assertEquals(0L, db.totalMs())
        }
    }

    @Test fun freshStatusAndRecorderDoNotGenerateRecoveryRequests() {
        ServiceHealthDb(context).use {
            it.setPersistentNotificationEnabled(true)
            it.heartbeat(ServiceHealth.STATUS, true)
        }
        StatsDb(context).use { db ->
            db.writeLive(LiveRow(SystemClock.elapsedRealtime(), true, "NONE", "", "", 0L,
                "pkg", 0L, -1L, 0f, "ready"))
        }
        ServiceHealth.beat(context, ServiceHealth.LISTENER, true)
        KeepAlive.pulse(context, source = "both-healthy")
        StatsDb(context).use { assertTrue(it.diagnosticRows().isEmpty()) }
        assertFalse(context.getFileStreamPath("recovery.lock").length() >= 8L)
    }

    @Test fun healthyRecorderRecoversListenerWithMissingHeartbeat() {
        StatsDb(context).use { db ->
            db.writeLive(LiveRow(SystemClock.elapsedRealtime(), true, "NONE", "", "", 0L,
                "pkg", 0L, -1L, 0f, "ready"))
        }
        KeepAlive.pulse(context, source = "listener-heartbeat-missing")
        StatsDb(context).use { db ->
            val diagnostic = db.diagnosticRows().first { it.kind == "RECOVERY_REQUEST" }
            assertTrue(diagnostic.detail.contains("通知监听失联=true"))
            assertTrue(diagnostic.detail.contains("启动请求=服务已有心跳"))
            assertFalse(diagnostic.detail.contains("重绑请求=null"))
            assertTrue(KeepAlive.ready(db.readLive()))
            assertEquals(0L, db.totalMs())
        }
    }

    @Test fun healthyRecorderRequestsListenerRecoveryWhenListenerProcessIsNotBound() {
        ServiceHealth.beat(context, ServiceHealth.LISTENER, true) // 心跳可能尚未过期，进程内状态能识别监听器未绑定。
        StatsDb(context).use { db ->
            db.writeLive(LiveRow(SystemClock.elapsedRealtime(), true, "NONE", "", "", 0L,
                "pkg", 0L, -1L, 0f, "ready"))
        }
        KeepAlive.pulse(context, source = "listener-process-unbound", listenerConnectedInProcess = false)
        StatsDb(context).use { db ->
            val diagnostic = db.diagnosticRows().first { it.kind == "RECOVERY_REQUEST" }
            assertTrue(diagnostic.detail.contains("通知监听失联=true"))
            assertTrue(KeepAlive.ready(db.readLive()))
            assertEquals(0L, db.totalMs())
        }
    }

    @Test fun shortAlarmCarriesBoundedBudgetAndPermissionRevocationCancelsIt() {
        KeepAlive.wakeSoon(context, 1000L, 99)
        var alarm = shadowOf(manager).peekNextScheduledAlarm()!!
        assertEquals(2, shadowOf(alarm.operation!!).savedIntent.getIntExtra(KeepAlive.EXTRA_FOLLOW_UPS, -1))
        KeepAlive.wakeSoon(context, 1000L, -1)
        alarm = shadowOf(manager).peekNextScheduledAlarm()!!
        assertEquals(0, shadowOf(alarm.operation!!).savedIntent.getIntExtra(KeepAlive.EXTRA_FOLLOW_UPS, -1))
        Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", "")
        KeepAlive.pulse(context)
        assertNull(shadowOf(manager).peekNextScheduledAlarm())
    }
}
