package com.lxstats.runtime.platform.overlay

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.PixelFormat
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import com.lxstats.runtime.app
import com.lxstats.runtime.appScope
import com.lxstats.runtime.logging.LogUtils
import com.lxstats.runtime.permission.PermissionStates
import com.lxstats.runtime.service.KeepAliveAccessibilityService
import com.lxstats.runtime.settings.SettingsRepository
import com.lxstats.runtime.util.ToastUtils

object KeepAliveOverlayCoordinator {
    enum class Source {
        Application,
        Accessibility,
    }

    private val applicationOverlay = MutableStateFlow<AttachedOverlay?>(null)
    private val accessibilityOverlay = MutableStateFlow<AttachedOverlay?>(null)

    fun initialize() {
        appScope.launch {
            try {
                combine(
                        SettingsRepository.settings
                            .map { it.enableStatusOverlay }
                            .distinctUntilChanged(),
                        PermissionStates.drawOverlays.grantedFlow,
                        combine(
                            KeepAliveAccessibilityService.isRunning,
                            accessibilityOverlay,
                        ) { a11yRunning, a11yOverlay ->
                            a11yRunning && a11yOverlay != null
                        },
                    ) { enabled, granted, a11yAttached ->
                        Pair(enabled && granted, a11yAttached)
                    }
                    .distinctUntilChanged()
                    .collectLatest { (enabled, a11yAttached) ->
                        when {
                            !enabled -> release(Source.Application, app)
                            a11yAttached -> releaseAfterHandoff(Source.Application, app)
                            else ->
                                acquire(
                                        source = Source.Application,
                                        owner = app,
                                        context = app,
                                        windowType =
                                            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                                    )
                                    .onFailure(LogUtils::d)
                        }
                    }
            } finally {
                release(Source.Application, app)
            }
        }
    }

    suspend fun acquireAccessibility(source: Source, service: AccessibilityService) {
        val connectedAt = SystemClock.elapsedRealtime()
        val retryDelays = longArrayOf(250, 750, 1500)
        for (attempt in 0..retryDelays.size) {
            if (attempt > 0) delay(retryDelays[attempt - 1])
            val result =
                acquire(
                    source = source,
                    owner = service,
                    context = service,
                    windowType = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                )
            val elapsed = SystemClock.elapsedRealtime() - connectedAt
            if (result.isSuccess) {
                LogUtils.i(
                    "$source keep-alive overlay attached: attempt=${attempt + 1}, elapsed=${elapsed}ms",
                )
                return
            }
            val retry =
                result.exceptionOrNull() is WindowManager.BadTokenException &&
                    attempt < retryDelays.size
            LogUtils.w(
                "$source keep-alive overlay failed: attempt=${attempt + 1}, elapsed=${elapsed}ms, retry=$retry",
                result.exceptionOrNull(),
            )
            if (!retry) break
        }
        ToastUtils.show("LXstats 无障碍保活悬浮窗连接失败，请检查系统设置")
    }

    fun releaseAccessibilityAfterHandoff(source: Source, owner: Any) {
        appScope.launch {
            val replacement =
                when {
                    source != Source.Accessibility &&
                        KeepAliveAccessibilityService.isRunning.value &&
                        accessibilityOverlay.value != null -> Source.Accessibility
                    SettingsRepository.settings.value.enableStatusOverlay &&
                        PermissionStates.drawOverlays.value -> Source.Application
                    else -> null
                }
            releaseAfterHandoff(source, owner, replacement)
        }
    }

    @Synchronized
    private fun acquire(
        source: Source,
        owner: Any,
        context: Context,
        windowType: Int,
    ): Result<Unit> {
        val state = overlayState(source)
        val current = state.value
        if (current?.owner === owner) return Result.success(Unit)
        val overlay = runCatching {
            KeepAliveOverlay(context, windowType)
        }
            .getOrElse {
                return Result.failure(it)
            }
        current?.overlay?.close()
        state.value = AttachedOverlay(owner, overlay)
        return Result.success(Unit)
    }

    private suspend fun releaseAfterHandoff(
        source: Source,
        owner: Any,
        replacement: Source? = null,
    ) {
        if (replacement != null) {
            withTimeoutOrNull(HANDOFF_DELAY_MILLIS) {
                overlayState(replacement).first { it != null }
            }
        }
        delay(HANDOFF_DELAY_MILLIS)
        release(source, owner)
    }

    @Synchronized
    private fun release(source: Source, owner: Any) {
        val state = overlayState(source)
        val current = state.value
        if (current?.owner !== owner) return
        state.value = null
        current.overlay.close()
    }

    private fun overlayState(source: Source): MutableStateFlow<AttachedOverlay?> =
        when (source) {
            Source.Application -> applicationOverlay
            Source.Accessibility -> accessibilityOverlay
        }

    private data class AttachedOverlay(
        val owner: Any,
        val overlay: KeepAliveOverlay,
    )

    private class KeepAliveOverlay(
        context: Context,
        windowType: Int,
    ) : AutoCloseable {
        private val windowManager = context.getSystemService(WindowManager::class.java)
        private val view = View(context)
        private var attached = false

        init {
            val layoutParams =
                WindowManager.LayoutParams().apply {
                    type = windowType
                    alpha = 0f
                    format = PixelFormat.TRANSLUCENT
                    flags =
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    gravity = Gravity.START or Gravity.TOP
                    width = 1
                    height = 1
                    packageName = context.packageName
                }
            windowManager.addView(view, layoutParams)
            attached = true
        }

        @Synchronized
        override fun close() {
            if (!attached) return
            attached = false
            runCatching { windowManager.removeView(view) }.onFailure(LogUtils::d)
        }
    }

    private const val HANDOFF_DELAY_MILLIS = 1_000L
}
