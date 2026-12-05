package com.lxstats

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock

/** 单向绑定计时引擎，让系统看见前台监控/系统绑定守护的依赖关系。
 * 不使用 BIND_WAIVE_PRIORITY、不互相循环绑定；绑定成功也不代表有效计时。
 * 所有连接状态只在主线程修改；空绑定/绑定死亡有冷却，关闭后不会再自动绑定。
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
    @Volatile private var closed = false
    private val heartbeatName = "binding-$source"

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            if (closed || !registered || !wanted || !KeepAlive.listenerGranted(context)) { release(); return }
            connected = true
            report(true, "RECORDER_BOUND", "$source 已绑定计时引擎；仍需有效计时心跳验证")
            // 绑定可以创建服务，但不是 sticky started service；再尝试启动并明确记录拒绝。
            RecorderService.ensureStarted(context)
        }

        override fun onServiceDisconnected(name: ComponentName) {
            if (closed || !registered) return
            connected = false
            report(false, "RECORDER_BIND_DISCONNECTED", "$source 的计时连接断开；系统可能自动重新连接")
            // 不立即 unbind：此回调中的活跃绑定通常由系统负责重新连接。
            requestedAt = SystemClock.elapsedRealtime()
            if (wanted && !closed) KeepAlive.wakeSoon(context, followUps = 1)
        }

        override fun onBindingDied(name: ComponentName) = failed("绑定死亡")
        override fun onNullBinding(name: ComponentName) = failed("空绑定：服务权限或前台提升未就绪")
    }

    fun maintain(enabled: Boolean) {
        if (closed) return
        main.post {
            if (closed) return@post
            wanted = enabled && KeepAlive.listenerGranted(context)
            if (!wanted) { release(); return@post }
            val now = SystemClock.elapsedRealtime()
            if (registered && !connected && now - requestedAt >= ServiceHealth.STALE_MS) {
                failed("绑定连接超时")
                return@post
            }
            if (connected) {
                report(true)
                return@post
            }
            if (registered || now < retryAt) return@post
            requestedAt = now
            try {
                registered = context.bindService(Intent(context, RecorderService::class.java), connection,
                    Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)
                if (!registered) failed("bindService 返回 false")
            } catch (e: Exception) {
                failed("${e.javaClass.simpleName}: ${e.message.orEmpty().take(200)}")
            }
        }
    }

    private fun failed(reason: String) {
        if (closed) return
        release()
        retryAt = SystemClock.elapsedRealtime() + RecoveryPolicy.RETRY_MS
        report(false, "RECORDER_BIND_FAILED", "$source：$reason；至少 60 秒后复查")
        if (wanted && !closed) KeepAlive.wakeSoon(context, RecoveryPolicy.RETRY_MS, followUps = 1)
    }

    private fun release() {
        if (registered) try { context.unbindService(connection) } catch (_: Exception) { }
        registered = false
        connected = false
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
        closed = true // 在关闭调用时就挡住已排队的维护任务，避免销毁后又拉起。
        main.post {
            wanted = false
            release()
            ioThread?.quitSafely()
            main.removeCallbacksAndMessages(null)
        }
    }
}
