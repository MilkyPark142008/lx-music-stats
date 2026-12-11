package com.lxstats.runtime
import android.app.Application
import android.content.ComponentName
import android.provider.Settings
import kotlinx.coroutines.MainScope
import com.lxstats.runtime.platform.overlay.KeepAliveOverlayCoordinator
import com.lxstats.runtime.priv.initPrivilege
import com.lxstats.runtime.priv.requestPrivilegeRecovery
import com.lxstats.runtime.priv.privilegeUiConfig
import com.lxstats.runtime.service.StatusService
import priv.kit.ui.PrivilegeUi
val appScope = MainScope()
lateinit var app: App
    private set
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        app = this
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        val crashGuard = com.lxstats.runtime.crash.CrashRestartGuard(filesDir.resolve("crash-restart-history"))
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            val allowRestart = try { crashGuard.recordCrash(System.currentTimeMillis()) } catch (_: Exception) { false }
            if (!allowRestart) com.lxstats.runtime.priv.PrivilegeOwnerLifecycle.blockCrashRestart()
            previousHandler?.uncaughtException(thread, error)
                ?: android.os.Process.killProcess(android.os.Process.myPid())
        }
        com.lxstats.runtime.settings.SettingsRepository.initialize()
        KeepAliveOverlayCoordinator.initialize()
        initPrivilege()
        PrivilegeUi.prepareExternalShellScript(privilegeUiConfig.manualShellScriptPath)
        requestPrivilegeRecovery()
        // A provider handshake can recreate the owner without opening an Activity.
        StatusService.autoStart()
    }
    fun getEnabledAccessibilityServices(): MutableSet<ComponentName> =
        Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            .orEmpty().split(':').mapNotNull(ComponentName::unflattenFromString).toMutableSet()
    fun setEnabledAccessibilityServices(services: Set<ComponentName>): Boolean =
        Settings.Secure.putString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            services.joinToString(":") { it.flattenToShortString() })
    fun putSecureInt(name: String, value: Int) = Settings.Secure.putInt(contentResolver, name, value)
}
