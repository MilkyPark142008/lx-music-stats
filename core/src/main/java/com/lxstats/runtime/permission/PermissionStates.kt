package com.lxstats.runtime.permission
import android.provider.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import com.lxstats.runtime.app
object PermissionStates {
    object drawOverlays {
        val grantedFlow = MutableStateFlow(false)
        val value get() = Settings.canDrawOverlays(app)
    }
    fun refresh() { drawOverlays.grantedFlow.value = drawOverlays.value }
}
