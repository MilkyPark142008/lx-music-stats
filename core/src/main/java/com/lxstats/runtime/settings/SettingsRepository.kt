package com.lxstats.runtime.settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import com.lxstats.runtime.app
// User preferences for local recording and optional overlay.
data class RuntimeSettings(val recordingEnabled: Boolean = false, val enableStatusOverlay: Boolean = false)
object SettingsRepository {
    private val mutableSettings = MutableStateFlow(RuntimeSettings())
    val settings: StateFlow<RuntimeSettings> = mutableSettings
    fun initialize() {
        val prefs = app.getSharedPreferences("lxstats_runtime", 0)
        mutableSettings.value = RuntimeSettings(prefs.getBoolean("recordingEnabled", false),
            prefs.getBoolean("enableStatusOverlay", false))
    }
    fun setRecording(enabled: Boolean) {
        app.getSharedPreferences("lxstats_runtime", 0).edit().putBoolean("recordingEnabled", enabled).apply()
        mutableSettings.value = mutableSettings.value.copy(recordingEnabled = enabled)
    }
    fun setOverlay(enabled: Boolean) {
        app.getSharedPreferences("lxstats_runtime", 0).edit().putBoolean("enableStatusOverlay", enabled).apply()
        mutableSettings.value = mutableSettings.value.copy(enableStatusOverlay = enabled)
    }
}
