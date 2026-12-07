package com.lxstats

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock

/** 单向绑定计时引擎，让系统看见前台监控/系统绑定入口的依赖关系。
 * 所有连接状态只在主线程修改；超时和失败由自身定时复查，关闭后取消重试。
 * 每次绑定使用独立连接对象，旧连接的晚到回调不能释放或确认新连接。
 */
class RecorderBinding(private val context: Context, private val source: String,
                      private val reportExecutor: java.util.concurrent.Executor? = null) {
    private val main = Handler(Looper.getMainLooper())
    private val ioThread = if (reportExecutor == null)
        android.os.HandlerThread("lxstats-bind-$source").apply { start() } else null
    private val io = ioThread?.let { Handler(it.looper) }
    private var wanted = false
    private var registered = false
    private var connected = false
    private var requestedAt = 0L
    private var retryAt = 0L
    private var connection: RecorderConnection? = null
    @Volatile private var closed = false
    private val heartbeatName = "binding-$source"
    private val recheck = Runnable { updateBinding() }

    private inner class RecorderConnection : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            if (connection !== this || closed || !registered) return
            if (!wanted || !KeepAlive.listenerGranted(context)) { wanted = false; release(); return }
            connected = true
            main.removeCallbacks(recheck)
            report(true, "RECORDER_BOUND", "$source 已绑定计时引擎；仍需有效计时心跳验证")
            // 绑定可创建服务，但不等于 sticky started service；另行尝试登记启动。
            RecorderService.ensureStarted(context)
        }

        override fun onServiceDisconnected(name: ComponentName) {
            if (connection !== this || closed || !registered) return
            connected = false
            report(false, "RECORDER_BIND_DISCONNECTED", "$source 的计时连接断开；等待系统重新连接，超时再复查")
            // 保留活跃绑定给系统重连；同时自行登记超时，不依赖下一次外部心跳。
            requestedAt = SystemClock.elapsedRealtime()
            scheduleCheck(ServiceHealth.STALE_MS)
            if (wanted) KeepAlive.wakeSoon(context, followUps = 1)
        }

        override fun onBindingDied(name: ComponentName) = failed(this, "绑定死亡")
        override fun onNullBinding(name: ComponentName) = failed(this, "空绑定：服务权限或前台提升未就绪")
    }

    fun maintain(enabled: Boolean) {
        if (closed) return
        main.post {
            if (closed) return@post
            wanted = enabled && KeepAlive.listenerGranted(context)
            updateBinding()
        }
    }

    private fun updateBinding() {
        if (closed) return
        if (!wanted || !KeepAlive.listenerGranted(context)) { wanted = false; release(); return }
        if (connected) { report(true); return }
        val now = SystemClock.elapsedRealtime()
        val current = connection
        if (registered && current != null) {
            val remaining = ServiceHealth.STALE_MS - (now - requestedAt)
            if (remaining <= 0L) failed(current, "绑定连接超时") else scheduleCheck(remaining)
            return
        }
        if (now < retryAt) { scheduleCheck(retryAt - now); return }
        requestedAt = now
        val next = RecorderConnection()
        connection = next
        try {
            registered = context.bindService(Intent(context, RecorderService::class.java), next,
                Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)
            if (registered) scheduleCheck(ServiceHealth.STALE_MS) else failed(next, "bindService 返回 false")
        } catch (e: Exception) {
            failed(next, "${e.javaClass.simpleName}: ${e.message.orEmpty().take(200)}")
        }
    }

    private fun scheduleCheck(delayMs: Long) {
        main.removeCallbacks(recheck)
        if (wanted && !closed) main.postDelayed(recheck, delayMs.coerceAtLeast(1L))
    }

    private fun failed(failedConnection: RecorderConnection, reason: String) {
        if (closed || connection !== failedConnection) return
        release()
        retryAt = SystemClock.elapsedRealtime() + RecoveryPolicy.RETRY_MS
        report(false, "RECORDER_BIND_FAILED", "$source：$reason；至少 60 秒后复查")
        if (wanted) {
            scheduleCheck(RecoveryPolicy.RETRY_MS)
            KeepAlive.wakeSoon(context, RecoveryPolicy.RETRY_MS, followUps = 1)
        }
    }

    private fun release() {
        main.removeCallbacks(recheck)
        val previous = connection
        val wasRegistered = registered
        connection = null
        registered = false
        connected = false
        if (wasRegistered && previous != null) try { context.unbindService(previous) } catch (_: Exception) { }
        report(false)
    }

    private fun report(online: Boolean, kind: String? = null, detail: String = "") {
        // 有序落盘，不在主线程等 SQLite 写锁；时间戳取事件发生时而不是队列执行时。
        val elapsed = SystemClock.elapsedRealtime()
        val wall = System.currentTimeMillis()
        val task = Runnable {
            try { ServiceHealthDb(context).use { it.heartbeat(heartbeatName, online, elapsed, wall) } }
            catch (e: Exception) { android.util.Log.w("LXstats", "绑定状态落盘失败", e) }
            if (kind != null) ServiceDiagnostics.record(context, kind, detail)
        }
        if (reportExecutor != null) reportExecutor.execute(task) else io?.post(task)
    }

    fun close() {
        if (closed) return
        closed = true // 立即挡住已排队维护、重试和晚到回调。
        main.post {
            wanted = false
            release()
            ioThread?.quitSafely()
            main.removeCallbacksAndMessages(null)
        }
    }
}
