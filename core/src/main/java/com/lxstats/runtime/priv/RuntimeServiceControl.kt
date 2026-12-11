package com.lxstats.runtime.priv

import android.content.ComponentName
import android.os.SystemClock
import android.provider.Settings
import com.lxstats.runtime.service.KeepAliveAccessibilityService
import com.lxstats.StatsListenerService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.lxstats.runtime.app
import com.lxstats.runtime.appScope
import com.lxstats.runtime.service.KeepAliveAccessibilityService
import com.lxstats.runtime.service.StatusService
import com.lxstats.runtime.settings.SettingsRepository
import com.lxstats.runtime.util.launchLogged
import priv.kit.core.Privilege
import priv.kit.core.command.PrivilegeCommand

/** Only fixed lifecycle/authorization commands; never accepts rule actions or input injection. */
object RuntimeServiceControl {
    private val mutex = Mutex()
    private var lastForegroundRequest = -3_000L

    private suspend fun command(vararg arguments: String) {
        val result = Privilege.startCommand(PrivilegeCommand(arguments.toList()), timeoutMillis = 10_000L)
            .awaitResult()
        check(result.exitCode == 0) {
            "特权命令失败 (${result.exitCode})：${String(result.stderr, Charsets.UTF_8)}"
        }
    }

    fun startForegroundFromPrivilege() = appScope.launchLogged(Dispatchers.IO) {
        mutex.withLock {
            if (Privilege.serverState.value == null || !StatusService.needRestart) return@withLock
            val now = SystemClock.elapsedRealtime()
            if (now - lastForegroundRequest < 3_000L) return@withLock
            lastForegroundRequest = now
            command("am", "start-foreground-service", "--user", app.applicationInfo.uid.div(100000).toString(),
                "-n", ComponentName(app, StatusService::class.java).flattenToString())
        }
    }

    /** User-initiated action, not permission re-granting on a background loop. */
    fun authorizeStatistics() = appScope.launchLogged(Dispatchers.IO) {
        mutex.withLock {
            check(Privilege.serverState.value != null) { "请先连接 LXstats 特权服务" }
            val user = app.applicationInfo.uid.div(100000).toString()
            command("pm", "grant", "--user", user, app.packageName, "android.permission.WRITE_SECURE_SETTINGS")
            command("cmd", "notification", "allow_listener",
                ComponentName(app, StatsListenerService::class.java).flattenToString(), user)
            if (android.os.Build.VERSION.SDK_INT >= 33)
                command("pm", "grant", "--user", user, app.packageName, "android.permission.POST_NOTIFICATIONS")
        }
        com.lxstats.runtime.util.ToastUtils.show("已提交授权，请返回设置核对通知使用权")
        StatusService.autoStart()
    }

    /** Runtime serialized remove/delay/restore recovery, only for an already-enabled component. */
    fun fixEnabledAccessibility() = appScope.launchLogged(Dispatchers.IO) {
        mutex.withLock {
            val component = ComponentName(app, KeepAliveAccessibilityService::class.java)
            fun wanted() = SettingsRepository.settings.value.recordingEnabled &&
                component in app.getEnabledAccessibilityServices()
            if (!wanted() || KeepAliveAccessibilityService.isRunning.value ||
                app.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED) return@withLock
            delay(2_000L)
            if (!wanted() || KeepAliveAccessibilityService.isRunning.value) return@withLock
            val names = app.getEnabledAccessibilityServices()
            names.remove(component)
            check(app.setEnabledAccessibilityServices(names)) { "LXstats 无障碍移除请求失败" }
            delay(1_000L)
            if (!SettingsRepository.settings.value.recordingEnabled) return@withLock
            val current = app.getEnabledAccessibilityServices()
            current.add(component)
            check(app.putSecureInt(Settings.Secure.ACCESSIBILITY_ENABLED, 1)) { "LXstats 无障碍启用请求失败" }
            check(app.setEnabledAccessibilityServices(current)) { "LXstats 无障碍恢复请求失败" }
        }
    }
}
