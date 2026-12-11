package com.lxstats.runtime.priv

import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.lxstats.runtime.appScope
import com.lxstats.runtime.util.launchLogged
import priv.kit.core.Privilege
import priv.kit.ui.PrivilegeUi

private const val RECOVERY_COOLDOWN_MILLIS = 3_000L
private val recoveryMutex = Mutex()
private var recoveryAllowedAt = 0L

fun requestPrivilegeRecovery() {
    appScope.launchLogged(Dispatchers.IO) { recoverPrivilege() }
}

suspend fun recoverPrivilege(ignoreCooldown: Boolean = false) = recoveryMutex.withLock {
    Privilege.serverState.value?.let {
        return@withLock it
    }
    if (
        !PrivilegeUi.desiredEnabled.value ||
            (!ignoreCooldown && SystemClock.elapsedRealtime() < recoveryAllowedAt)
    ) {
        return@withLock null
    }
    PrivilegeUi.startSilently(privilegeUiConfig).also { serverInfo ->
        if (serverInfo == null && PrivilegeUi.desiredEnabled.value) {
            recoveryAllowedAt = SystemClock.elapsedRealtime() + RECOVERY_COOLDOWN_MILLIS
        }
    }
}

suspend fun clearPrivilegeRecoveryCooldown() {
    recoveryMutex.withLock { recoveryAllowedAt = 0L }
}
