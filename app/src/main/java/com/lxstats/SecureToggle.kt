package com.lxstats

import android.Manifest
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.util.Log
import java.io.File
import java.io.RandomAccessFile

/** 高级权限仅用于用户主动点击的登记操作；自动恢复不写安全设置。 */
object SecureToggle {
    const val PKG = "com.lxstats"
    const val NLS_SVC = "$PKG/.StatsListenerService"
    const val A11Y_SVC = "$PKG/.GuardAccessibilityService"
    private const val KEY_NLS = "enabled_notification_listeners"
    private const val KEY_A11Y = "enabled_accessibility_services"

    fun hasSecureWrite(c: Context): Boolean =
        c.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    private fun read(c: Context, key: String): String? = try {
        Settings.Secure.getString(c.contentResolver, key) ?: ""
    } catch (e: Exception) { Log.w("LXstats", "读取 $key 失败", e); null }

    private fun put(c: Context, key: String, value: String): Boolean = try {
        Settings.Secure.putString(c.contentResolver, key, value)
    } catch (e: Exception) { Log.w("LXstats", "写入 $key 失败", e); false }

    fun isListenerEnabled(c: Context): Boolean = try {
        if (Build.VERSION.SDK_INT >= 27) {
            c.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(
                ComponentName(c, StatsListenerService::class.java))
        } else ServiceList.contains(read(c, KEY_NLS) ?: "", NLS_SVC)
    } catch (e: Exception) { false }

    fun isAccessibilityEnabled(c: Context): Boolean =
        read(c, "accessibility_enabled") == "1" &&
            ServiceList.contains(read(c, KEY_A11Y) ?: "", A11Y_SVC)

    fun rebindListener(c: Context): Boolean {
        if (!isListenerEnabled(c)) return false
        return try {
            NotificationListenerService.requestRebind(ComponentName(c, StatsListenerService::class.java))
            true // 仅表示请求被接受；是否连接由心跳验证。
        } catch (e: Exception) { Log.w("LXstats", "请求监听器重绑失败", e); false }
    }

    private fun register(c: Context, key: String, component: String): Boolean {
        val current = read(c, key) ?: return false // 读失败不能按空列表覆盖其它应用。
        if (ServiceList.contains(current, component)) return true
        return put(c, key, ServiceList.add(current, component))
    }

    /** 仅从明确的「授权 / 本机登记」用户操作调用。 */
    fun ensureAll(c: Context): Boolean {
        if (!hasSecureWrite(c)) return false
        return try {
            RandomAccessFile(File(c.filesDir, "secure-settings.lock"), "rw").use { file ->
                val lock = file.channel.lock()
                try {
                    val listener = register(c, KEY_NLS, NLS_SVC)
                    val guard = register(c, KEY_A11Y, A11Y_SVC)
                    val enabled = guard && put(c, "accessibility_enabled", "1")
                    listener && enabled && isListenerEnabled(c) && isAccessibilityEnabled(c)
                } finally { lock.release() }
            }
        } catch (e: Exception) { Log.w("LXstats", "主动登记服务失败", e); false }
    }
}
