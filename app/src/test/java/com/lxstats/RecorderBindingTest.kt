package com.lxstats

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Looper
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

/** 用可控 Context 模拟 Binder 回调，不依赖真实媒体会话或异步采样线程。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26], manifest = Config.NONE)
class RecorderBindingTest {
    private lateinit var context: BindingContext
    private lateinit var binding: RecorderBinding
    private val component get() = ComponentName(context, RecorderService::class.java)

    private class BindingContext(base: Context) : ContextWrapper(base) {
        var bindCalls = 0
        var unbindCalls = 0
        var startCalls = 0
        var flags = 0
        var accepted = true
        var connection: ServiceConnection? = null
        override fun bindService(intent: Intent, conn: ServiceConnection, flags: Int): Boolean {
            bindCalls++
            this.flags = flags
            connection = conn
            return accepted
        }
        override fun unbindService(conn: ServiceConnection) { unbindCalls++ }
        override fun startForegroundService(intent: Intent): ComponentName {
            startCalls++
            return ComponentName(this, RecorderService::class.java)
        }
    }

    @Before fun reset() {
        context = BindingContext(RuntimeEnvironment.getApplication())
        context.deleteDatabase("service_health.db")
        context.deleteDatabase("lxstats.db")
        Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", SecureToggle.NLS_SVC)
        if (android.os.Build.VERSION.SDK_INT >= 27) {
            shadowOf(context.getSystemService(android.app.NotificationManager::class.java))
                .setNotificationListenerAccessGranted(ComponentName(context, StatsListenerService::class.java), true)
        }
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        binding = RecorderBinding(context, "status", java.util.concurrent.Executor { it.run() })
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    @After fun clean() {
        binding.close()
        idle()
        KeepAlive.cancel(context)
        context.deleteDatabase("service_health.db")
        context.deleteDatabase("lxstats.db")
        if (android.os.Build.VERSION.SDK_INT >= 27) {
            shadowOf(context.getSystemService(android.app.NotificationManager::class.java))
                .setNotificationListenerAccessGranted(ComponentName(context, StatsListenerService::class.java), false)
        }
        Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", "")
    }

    @Test fun bindsOnceWithPriorityAndDoesNotFakeHeartbeatBeforeConnected() {
        repeat(4) { binding.maintain(true) }
        idle()
        assertEquals(1, context.bindCalls)
        assertTrue(context.flags and Context.BIND_AUTO_CREATE != 0)
        assertTrue(context.flags and Context.BIND_IMPORTANT != 0)
        assertEquals(0, context.flags and Context.BIND_WAIVE_PRIORITY)
        assertFalse(ServiceHealth.online(context, ServiceHealth.STATUS_BINDING))
        context.connection!!.onServiceConnected(component, Binder())
        assertTrue(ServiceHealth.online(context, ServiceHealth.STATUS_BINDING))
        assertEquals(1, context.startCalls)
        assertFalse(ServiceReconnect.isAlive(context)) // Binder 不能伪造计时心跳。
    }

    @Test fun disconnectedActiveBindingWaitsForSystemReconnect() {
        binding.maintain(true); idle()
        context.connection!!.onServiceConnected(component, Binder())
        context.connection!!.onServiceDisconnected(component)
        binding.maintain(true); idle()
        assertEquals(0, context.unbindCalls)
        assertEquals(1, context.bindCalls)
        assertFalse(ServiceHealth.online(context, ServiceHealth.STATUS_BINDING))
        context.connection!!.onServiceConnected(component, Binder())
        assertTrue(ServiceHealth.online(context, ServiceHealth.STATUS_BINDING))
    }

    @Test fun bindingDeathUnbindsAndWaitsAtLeastSixtySeconds() {
        binding.maintain(true); idle()
        context.connection!!.onBindingDied(component)
        assertEquals(1, context.unbindCalls)
        binding.maintain(true); idle()
        assertEquals(1, context.bindCalls)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(60))
        binding.maintain(true); idle()
        assertEquals(2, context.bindCalls)
    }

    @Test @Config(sdk = [28]) fun nullBindingAndFalseReturnDoNotCauseRapidRetry() {
        binding.maintain(true); idle()
        context.connection!!.onNullBinding(component)
        repeat(4) { binding.maintain(true) }; idle()
        assertEquals(1, context.bindCalls)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(60))
        context.accepted = false
        binding.maintain(true); idle()
        assertEquals(2, context.bindCalls)
        binding.maintain(true); idle()
        assertEquals(2, context.bindCalls)
    }

    @Test fun revokedPermissionReleasesExistingBindingAndDoesNotRegrant() {
        binding.maintain(true); idle()
        context.connection!!.onServiceConnected(component, Binder())
        Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", "")
        binding.maintain(true); idle()
        assertEquals(1, context.unbindCalls)
        assertFalse(ServiceHealth.online(context, ServiceHealth.STATUS_BINDING))
        assertFalse(KeepAlive.listenerGranted(context))
        binding.maintain(true); idle()
        assertEquals(1, context.bindCalls)
    }

    @Test fun closedBindingCannotRunQueuedMaintainOrLateConnection() {
        binding.maintain(true)
        binding.close()
        idle()
        assertEquals(0, context.bindCalls)
        binding.maintain(true); idle()
        assertEquals(0, context.bindCalls)
    }

    @Test fun connectionTimeoutIsBoundedAndThenRetriesAfterCooldown() {
        binding.maintain(true); idle()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(45))
        binding.maintain(true); idle()
        assertEquals(1, context.unbindCalls)
        assertEquals(1, context.bindCalls)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(59))
        binding.maintain(true); idle()
        assertEquals(1, context.bindCalls)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        binding.maintain(true); idle()
        assertEquals(2, context.bindCalls)
    }

    @Test fun noCorePermissionNeverBinds() {
        Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", "")
        binding.maintain(true); idle()
        assertEquals(0, context.bindCalls)
        assertEquals(0, context.startCalls)
    }

    @Test fun lateConnectionAfterCloseCannotStartRecorder() {
        binding.maintain(true); idle()
        val connection = context.connection!!
        binding.close(); idle()
        connection.onServiceConnected(component, Binder())
        assertEquals(0, context.startCalls)
        assertFalse(ServiceHealth.online(context, ServiceHealth.STATUS_BINDING))
    }

    @Test fun disablingClientReleasesWithoutStoppingRecorder() {
        binding.maintain(true); idle()
        context.connection!!.onServiceConnected(component, Binder())
        binding.maintain(false); idle()
        assertEquals(1, context.unbindCalls)
        assertFalse(ServiceHealth.online(context, ServiceHealth.STATUS_BINDING))
        assertEquals(1, context.startCalls)
    }

    @Test fun bindingDeathRetriesWithoutAnotherMaintainCall() {
        binding.maintain(true); idle()
        context.connection!!.onBindingDied(component)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(59)); idle()
        assertEquals(1, context.bindCalls)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1)); idle()
        assertEquals(2, context.bindCalls)
    }

    @Test fun connectionTimeoutRetriesWithoutAnotherMaintainCall() {
        binding.maintain(true); idle()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(45)); idle()
        assertEquals(1, context.unbindCalls)
        assertEquals(1, context.bindCalls)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(60)); idle()
        assertEquals(2, context.bindCalls)
    }

    @Test fun oldConnectionCallbacksCannotReleaseOrConfirmNewConnection() {
        binding.maintain(true); idle()
        val oldConnection = context.connection!!
        oldConnection.onBindingDied(component)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(60)); idle()
        val currentConnection = context.connection!!
        assertNotSame(oldConnection, currentConnection)
        oldConnection.onServiceConnected(component, Binder())
        assertEquals(0, context.startCalls)
        assertFalse(ServiceHealth.online(context, ServiceHealth.STATUS_BINDING))
        currentConnection.onServiceConnected(component, Binder())
        oldConnection.onServiceDisconnected(component)
        oldConnection.onBindingDied(component)
        assertTrue(ServiceHealth.online(context, ServiceHealth.STATUS_BINDING))
        assertEquals(1, context.startCalls)
        assertEquals(1, context.unbindCalls)
    }

    @Test fun closeCancelsPendingAutonomousRetry() {
        binding.maintain(true); idle()
        context.connection!!.onBindingDied(component)
        binding.close(); idle()
        ShadowSystemClock.advanceBy(Duration.ofMinutes(2)); idle()
        assertEquals(1, context.bindCalls)
    }

    @Test fun revokedPermissionCancelsAutonomousRetry() {
        binding.maintain(true); idle()
        context.connection!!.onBindingDied(component)
        Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", "")
        ShadowSystemClock.advanceBy(Duration.ofMinutes(2)); idle()
        assertEquals(1, context.bindCalls)
        assertEquals(0, context.startCalls)
        assertFalse(ServiceHealth.online(context, ServiceHealth.STATUS_BINDING))
    }

}
