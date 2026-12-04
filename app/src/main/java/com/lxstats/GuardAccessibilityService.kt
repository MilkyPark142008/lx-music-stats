package com.lxstats

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.HandlerThread
import android.view.accessibility.AccessibilityEvent

/** 可选系统绑定恢复入口，不读屏、不点击；关闭权限后不补回。 */
class GuardAccessibilityService : AccessibilityService() {
    private var thread: HandlerThread? = null
    private var worker: Handler? = null
    @Volatile private var running = false

    private val check = object : Runnable {
        override fun run() {
            if (!running) return
            KeepAlive.pulse(this@GuardAccessibilityService, source = "guard-heartbeat")
            if (running) worker?.postDelayed(this, 15_000L)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        if (running) return
        KeepAlive.schedule(this)
        running = true
        val t = HandlerThread("lxstats-guard").apply { start() }
        thread = t
        worker = Handler(t.looper).also { it.post(check) }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) { }
    override fun onInterrupt() { }

    private fun stopGuard() {
        running = false
        worker?.removeCallbacksAndMessages(null)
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
