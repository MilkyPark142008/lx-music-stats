package com.lxstats

import android.content.Context
import android.provider.Settings
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 28], manifest = Config.NONE)
class ServiceHealthTest {
    private lateinit var context: Context

    @Before fun reset() {
        context = RuntimeEnvironment.getApplication()
        context.deleteDatabase("service_health.db")
        context.deleteDatabase("lxstats.db")
        context.getFileStreamPath("recovery.lock").delete()
        Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", "")
        Settings.Secure.putString(context.contentResolver, "enabled_accessibility_services", "")
        Settings.Secure.putString(context.contentResolver, "accessibility_enabled", "0")
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
    }

    @After fun clean() {
        KeepAlive.cancel(context)
        context.deleteDatabase("service_health.db")
        context.deleteDatabase("lxstats.db")
        context.getFileStreamPath("recovery.lock").delete()
    }

    @Test fun switchDefaultsOnAndPersistsAcrossReopen() {
        ServiceHealthDb(context).use {
            assertTrue(it.persistentNotificationEnabled())
            it.setPersistentNotificationEnabled(false)
        }
        ServiceHealthDb(context).use {
            assertFalse(it.persistentNotificationEnabled())
            it.setPersistentNotificationEnabled(true)
        }
        assertTrue(ServiceHealth.persistentNotificationEnabled(context))
    }

    @Test fun heartbeatIsPersistedButDoesNotTouchListeningTotals() {
        ServiceHealthDb(context).use { it.heartbeat(ServiceHealth.GUARD, true, 10_000L, 100_000L) }
        ServiceHealthDb(context).use {
            val heartbeat = it.readHeartbeat(ServiceHealth.GUARD)!!
            assertTrue(heartbeat.fresh(11_000L, 101_000L))
            assertFalse(heartbeat.fresh(1000L, 101_000L)) // 新开机。
            assertFalse(heartbeat.fresh(11_000L, 86_500_000L)) // 昨天的墙钟。
            assertFalse(heartbeat.fresh(56_000L, 146_000L)) // 超过三次检查间隔。
            it.heartbeat(ServiceHealth.GUARD, false, 11_000L, 101_000L)
        }
        ServiceHealthDb(context).use {
            assertFalse(it.readHeartbeat(ServiceHealth.GUARD)!!.fresh(11_000L, 101_000L))
        }
        StatsDb(context).use { assertEquals(0L, it.totalMs()); assertEquals(0L, it.totalPlays()) }
    }

    @Test fun authorizationAloneIsNeverReportedAsOnline() {
        Settings.Secure.putString(context.contentResolver, "enabled_accessibility_services", SecureToggle.A11Y_SVC)
        Settings.Secure.putString(context.contentResolver, "accessibility_enabled", "1")
        assertTrue(ServiceHealth.guardLabel(context).contains("无新心跳"))
        ServiceHealth.beat(context, ServiceHealth.GUARD, true)
        assertTrue(ServiceHealth.guardLabel(context).contains("心跳在线"))
        Settings.Secure.putString(context.contentResolver, "accessibility_enabled", "0")
        assertTrue(ServiceHealth.guardLabel(context).contains("未授权"))
    }

    @Test fun disabledOrRevokedStatusCannotBeStarted() {
        assertFalse(StatusService.ensureStarted(context)) // 默认开启但没有核心权限。
        Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", SecureToggle.NLS_SVC)
        ServiceHealthDb(context).use { it.setPersistentNotificationEnabled(false) }
        assertFalse(StatusService.ensureStarted(context)) // 核心权限存在也不能补回用户关闭的开关。
    }

    @Test fun futureAndZeroHeartbeatAreRejected() {
        assertFalse(ServiceHeartbeat(0L, 100_000L, true).fresh(1000L, 101_000L))
        assertFalse(ServiceHeartbeat(1000L, 0L, true).fresh(2000L, 101_000L))
        assertFalse(ServiceHeartbeat(10_000L, 100_000L, true).fresh(11_000L, 99_000L))
        assertFalse(ServiceHeartbeat(10_000L, 100_000L, false).fresh(11_000L, 101_000L))
    }
}
