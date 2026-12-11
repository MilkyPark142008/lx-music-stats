package com.lxstats.runtime.service
import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import com.lxstats.runtime.platform.overlay.KeepAliveOverlayCoordinator
// LXstats system-bound lifecycle and overlay; no node reading, screenshot, gesture or action host.
class KeepAliveAccessibilityService : AccessibilityService() {
    private val scope = MainScope()
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        running.value = true
        scope.launch { KeepAliveOverlayCoordinator.acquireAccessibility(
            KeepAliveOverlayCoordinator.Source.Accessibility, this@KeepAliveAccessibilityService) }
        StatusService.autoStart()
    }
    private fun disconnected() {
        if (instance !== this) return
        instance = null
        running.value = false
        KeepAliveOverlayCoordinator.releaseAccessibilityAfterHandoff(
            KeepAliveOverlayCoordinator.Source.Accessibility, this)
    }
    override fun onUnbind(intent: Intent?): Boolean { disconnected(); return super.onUnbind(intent) }
    override fun onDestroy() { disconnected(); scope.cancel(); super.onDestroy() }
    companion object {
        private val running = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = running
        var instance: KeepAliveAccessibilityService? = null
            private set
    }
}
