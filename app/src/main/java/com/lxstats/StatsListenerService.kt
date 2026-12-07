package com.lxstats

import android.content.Intent
import android.os.Handler
import android.os.HandlerThread
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log

/** 独立系统绑定入口，单向绑定计时引擎；界面任务和计时进程退出后仍可检查恢复。 */
class StatsListenerService : NotificationListenerService() {
    companion object {
        @Volatile private var processConnected = false
        fun isConnectedInProcess(): Boolean = processConnected
    }

    private var thread: HandlerThread? = null
    private var worker: Handler? = null
    @Volatile private var recorderBinding: RecorderBinding? = null
    @Volatile private var listening = false

    private val check = object : Runnable {
        override fun run() {
            if (!listening) return
            try {
                val granted = KeepAlive.listenerGranted(this@StatsListenerService)
                recorderBinding?.maintain(granted)
                ServiceHealth.beat(this@StatsListenerService, ServiceHealth.LISTENER, granted)
                KeepAlive.pulse(this@StatsListenerService, source = "listener-heartbeat")
            } catch (e: Exception) { Log.w("LXstats", "通知监听健康检查失败，下次继续", e) }
            finally { if (listening) worker?.postDelayed(this, ServiceHealth.CHECK_MS) }
        }
    }

    private val mediaChanged = Runnable {
        // 曲目通知可能每秒更新；健康时不重复发送启动命令、重排计时 ticker。
        if (listening) KeepAlive.pulse(this, source = "listener-media-event")
    }

    override fun onCreate() {
        super.onCreate()
        thread = HandlerThread("lxstats-listener").apply { start() }
        worker = Handler(thread!!.looper)
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        if (listening) return
        listening = true
        processConnected = true
        recorderBinding = RecorderBinding(this, "listener").also { it.maintain(true) }
        worker?.post {
            if (!listening) return@post
            ServiceDiagnostics.record(this, "LISTENER_CONNECTED", "独立通知监听进程已连接，绑定计时服务并持续核验心跳")
            KeepAlive.schedule(this)
            StatsTileService.requestRefresh(this)
            // 只在同一工作队列上重排周期，避免连接回调与检查并发生成多条循环。
            worker?.removeCallbacks(check)
            check.run()
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        requestMediaCheck(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        requestMediaCheck(sbn)
    }

    private fun requestMediaCheck(sbn: StatusBarNotification?) {
        if (!listening || sbn?.packageName?.startsWith("cn.toside.music") != true) return
        worker?.removeCallbacks(mediaChanged)
        worker?.post(mediaChanged)
    }

    private fun stopMonitoring() {
        processConnected = false
        if (!listening) return
        listening = false
        recorderBinding?.close()
        recorderBinding = null
        worker?.removeCallbacks(check)
        worker?.removeCallbacks(mediaChanged)
        // 断开与重连的心跳在同一线程依次落盘，旧的离线事件不会盖住新连接。
        worker?.post {
            ServiceHealth.beat(this, ServiceHealth.LISTENER, false)
            ServiceDiagnostics.record(this, "LISTENER_DISCONNECTED", "通知监听断开，释放其计时绑定；不停止计时引擎")
        }
    }

    override fun onListenerDisconnected() {
        // 短暂重绑不停止引擎、不结算、不重复计次。
        stopMonitoring()
        SecureToggle.rebindListener(this)
        KeepAlive.wakeSoon(this)
        super.onListenerDisconnected()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        KeepAlive.wakeSoon(this)
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        processConnected = false
        stopMonitoring()
        KeepAlive.wakeSoon(this)
        thread?.quitSafely()
        thread = null
        worker = null
        super.onDestroy()
    }
}
