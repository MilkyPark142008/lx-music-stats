package com.lxstats.runtime.priv
import kotlinx.coroutines.Dispatchers
import com.lxstats.runtime.appScope
import com.lxstats.runtime.util.launchLogged
import com.lxstats.runtime.service.StatusService
import priv.kit.core.Privilege
import priv.kit.ui.PrivilegeUi
import priv.kit.ui.PrivilegeUiStartMethod
import rikka.shizuku.Shizuku
import com.lxstats.runtime.priv.shizuku.ShizukuStartProvider
fun initPrivilege() {
    PrivilegeOwnerLifecycle.initialize()
    appScope.launchLogged(Dispatchers.IO) {
        var wasConnected = false
        Privilege.serverState.collect { serverInfo ->
            val disconnected = wasConnected && serverInfo == null
            wasConnected = serverInfo != null
            if (serverInfo != null) {
                clearPrivilegeRecoveryCooldown()
                StatusService.autoStart()
                RuntimeServiceControl.fixEnabledAccessibility()
            }
            if (disconnected) requestPrivilegeRecovery()
        }
    }
    Shizuku.addBinderReceivedListener {
        appScope.launchLogged(Dispatchers.IO) {
            if (PrivilegeUi.getLastStartMethod() == PrivilegeUiStartMethod.External(ShizukuStartProvider.id) &&
                ShizukuStartProvider.snapshot(com.lxstats.runtime.app).canStart) recoverPrivilege(ignoreCooldown = true)
        }
    }
}
