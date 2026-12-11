package com.lxstats.runtime.logging
import android.util.Log
object LogUtils {
    fun i(vararg values: Any?) { Log.i("LXstats-Runtime", values.joinToString(" ")) }
    fun d(error: Throwable) { Log.d("LXstats-Runtime", error.message, error) }
    fun w(message: String, error: Throwable?) { Log.w("LXstats-Runtime", message, error) }
    fun e(error: Throwable, loc: String = "") { Log.e("LXstats-Runtime", loc, error) }
    fun e(message: String, error: Throwable) { Log.e("LXstats-Runtime", message, error) }
}
