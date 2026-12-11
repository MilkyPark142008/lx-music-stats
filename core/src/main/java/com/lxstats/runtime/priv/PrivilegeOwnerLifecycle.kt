package com.lxstats.runtime.priv

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.lxstats.runtime.appScope
import com.lxstats.runtime.logging.LogUtils
import com.lxstats.runtime.settings.SettingsRepository
import com.lxstats.runtime.util.launchLogged
import priv.kit.core.PrivilegeConfig

object PrivilegeOwnerLifecycle {
    private const val FOLLOW_DEATH_DELAY_MILLIS = 60 * 60 * 1000L
    private var recordingEnabled = false
    private var crashRestartBlocked = false

    fun initialize() {
        appScope.launchLogged(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
            SettingsRepository.settings
                .map { it.recordingEnabled }
                .distinctUntilChanged()
                .collect(::setRecordingEnabled)
        }
    }

    @Synchronized
    private fun setRecordingEnabled(enabled: Boolean) {
        recordingEnabled = enabled
        applyConfiguration()
    }


    private fun applyConfiguration() {
        PrivilegeConfig.configure(
            followDeathDelayMillis = FOLLOW_DEATH_DELAY_MILLIS,
            activeReconnectOnOwnerDeath =
                recordingEnabled && !crashRestartBlocked,
        )
    }

    @Synchronized
    fun blockCrashRestart() {
        crashRestartBlocked = true
        applyConfiguration()
    }

}
