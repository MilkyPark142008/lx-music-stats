package com.lxstats.runtime.util
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import com.lxstats.runtime.app
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
fun CoroutineScope.launchLogged(context: CoroutineContext = EmptyCoroutineContext,
    start: CoroutineStart = CoroutineStart.DEFAULT, block: suspend CoroutineScope.() -> Unit) =
    launch(context, start) {
        try { block() } catch (e: CancellationException) { throw e }
        catch (e: Exception) { com.lxstats.runtime.logging.LogUtils.e(e); ToastUtils.show(e.message ?: "LXstats 操作失败") }
    }
object ToastUtils {
    fun show(text: String) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            android.widget.Toast.makeText(app, text, android.widget.Toast.LENGTH_LONG).show()
        }
    }
}
