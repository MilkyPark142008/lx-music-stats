package com.lxstats

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.HandlerThread
import android.view.accessibility.AccessibilityEvent

/** 可选系统绑定恢复入口，不读屏、不点击；关闭权限后不补回。 */
class GuardAccessibilityService : AccessibilityService() {
    private var thread: HandlerThread? = null
    private var worker: Handler? = null
    private var recorderBinding: RecorderBinding? = null
    @Volatile private var running = false

    private val check = object : Runnable {
        override fun run() {
            if (!running) return
            try {
                val enabled = SecureToggle.isAccessibilityEnabled(this@GuardAccessibilityService)
                recorderBinding?.maintain(enabled)
                if (enabled) {
                    ServiceHealth.beat(this@GuardAccessibilityService, ServiceHealth.GUARD, true)
                    KeepAlive.pulse(this@GuardAccessibilityService, source = "guard-heartbeat")
                }
            } catch (e: Exception) { android.util.Log.w("LXstats", "守护检查失败，下次继续", e) }
            finally { if (running) worker?.postDelayed(this, ServiceHealth.CHECK_MS) }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        if (running) return
        KeepAlive.schedule(this)
        running = true
        recorderBinding = RecorderBinding(this, "guard")
        recorderBinding?.maintain(true)
        val t = HandlerThread("lxstats-guard").apply { start() }
        thread = t
        val handler = Handler(t.looper)
        worker = handler
        handler.post {
            ServiceHealth.beat(this, ServiceHealth.GUARD, true)
            ServiceDiagnostics.record(this, "GUARD_CONNECTED", "无障碍守护实际连接；不读取屏幕内容")
            StatsTileService.requestRefresh(this)
        }
        handler.post(check)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) { }
    override fun onInterrupt() { }

    private fun stopGuard() {
        if (!running && worker == null) return
        running = false
        recorderBinding?.close()
        recorderBinding = null
        worker?.removeCallbacksAndMessages(null)
        worker?.post {
            ServiceHealth.beat(this, ServiceHealth.GUARD, false)
            ServiceDiagnostics.record(this, "GUARD_DISCONNECTED", "无障碍守护断开；不会自动补回用户撤销的权限")
            KeepAlive.wakeSoon(this)
            StatsTileService.requestRefresh(this)
        }
        thread?.quitSafely()
        worker = null
        thread = null
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        stopGuard()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        stopGuard()
        super.onDestroy()
    }
}
