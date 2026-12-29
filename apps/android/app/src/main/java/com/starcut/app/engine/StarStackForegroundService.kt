package com.starcut.app.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.oxtelemetry.sdk.OxTelemetry
import com.starcut.app.MainActivity
import com.starcut.app.R
import com.starcut.app.diagnostics.StarCutDiagnostics
import com.starcut.app.model.ForegroundMode
import com.starcut.app.model.StackConfig
import com.starcut.app.model.StackPhase
import com.starcut.app.model.StackProgress
import com.starcut.app.model.StackResult
import com.starcut.app.model.StarFrame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

/**
 * In-process session bridge between UI ViewModel and [StarStackForegroundService].
 */
object StarStackSession {
    data class Request(
        val lightFrames: List<StarFrame>,
        val darkFrames: List<StarFrame>,
        val foregroundFrame: StarFrame?,
        val config: StackConfig
    )

    sealed interface State {
        data object Idle : State
        data class Running(val progress: StackProgress) : State
        data class Completed(val result: StackResult) : State
        data class Failed(val message: String) : State
        data object Cancelled : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    @Volatile
    internal var pendingRequest: Request? = null

    @Volatile
    internal var cancelCallback: (() -> Unit)? = null

    internal fun update(newState: State) {
        _state.value = newState
    }

    fun resetToIdle() {
        if (_state.value !is State.Running) {
            _state.value = State.Idle
        }
    }

    fun start(context: Context, request: Request): Boolean {
        if (_state.value is State.Running) return false
        pendingRequest = request
        _state.value = State.Running(
            StackProgress(
                phase = StackPhase.PREPARING,
                totalFrames = request.lightFrames.count { !it.excluded }
            )
        )
        return try {
            val intent = Intent(context, StarStackForegroundService::class.java).apply {
                action = StarStackForegroundService.ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
            true
        } catch (e: Throwable) {
            pendingRequest = null
            OxTelemetry.recordError("FGS_START_FAILED", e, stage = "star_stack")
            _state.value = State.Failed("无法启动前台合成服务：${e.message ?: "请保持应用在前台重试"}")
            false
        }
    }

    /** Cancel in-process without calling startService() on Android 12+ (prevents BackgroundServiceStartNotAllowedException). */
    fun cancel() {
        pendingRequest = null
        val cb = cancelCallback
        if (cb != null) {
            cb.invoke()
        } else if (_state.value is State.Running) {
            val running = _state.value as State.Running
            OxTelemetry.track("stack_cancelled", mapOf("stage" to running.progress.phase.name.lowercase(Locale.US)))
            _state.value = State.Cancelled
        }
    }
}

/**
 * Android 11–15 compliant Foreground Service keeping long star-trail stacking alive even when
 * the screen turns off, with MEDIA_PROCESSING FGS type on API 35+, onTimeout handling, and
 * strict job-identity fencing to eliminate cancellation race conditions.
 */
class StarStackForegroundService : Service() {
    companion object {
        const val ACTION_START = "com.starcut.app.action.START_STACK"
        const val ACTION_CANCEL = "com.starcut.app.action.CANCEL_STACK"
        private const val CHANNEL_ID = "starcut_stack_progress"
        private const val NOTIFICATION_ID = 4109
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile
    private var activeJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        StarStackSession.cancelCallback = {
            activeJob?.cancel()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                StarStackSession.pendingRequest = null
                val running = activeJob
                if (running != null && running.isActive) {
                    running.cancel()
                } else {
                    stopSelf(startId)
                }
                return START_NOT_STICKY
            }
            ACTION_START -> {
                // ALWAYS promote to foreground immediately before inspecting pendingRequest
                // so Android never throws ForegroundServiceDidNotStartInTimeException!
                startForegroundWithType(buildNotification("准备合成星轨…", 0))
                val request = StarStackSession.pendingRequest
                if (request == null) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                StarStackSession.pendingRequest = null
                runStack(request, startId)
            }
            else -> {
                if (activeJob?.isActive != true) stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        activeJob?.cancel()
        StarCutDiagnostics.recordFailure(
            context = applicationContext,
            stage = "STARCUT_STACK",
            errorCode = "PROCESS_EXIT",
            summary = "前台服务超时终止",
            extraBreadcrumb = "stack:timeout"
        )
        OxTelemetry.recordError("FGS_TIMEOUT", stage = "star_stack")
        StarStackSession.update(StarStackSession.State.Failed("系统后台限时到达，已停止合成并清理临时缓存。"))
        releaseWakeLock()
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Throwable) {}
        stopSelf(startId)
    }

    private fun runStack(request: StarStackSession.Request, startId: Int) {
        activeJob?.cancel()
        acquireWakeLock()
        val activeFrames = request.lightFrames.filterNot { it.excluded }
        val activeCount = activeFrames.size
        val hasRaw = activeFrames.any { RawImageDecoder.isRawExtension(it.displayName) }
        StarCutDiagnostics.breadcrumb("stack:start")
        StarCutDiagnostics.breadcrumb("mode:${request.config.mode.name}")
        StarCutDiagnostics.breadcrumb("scale:${request.config.scalePreset.name}")
        StarCutDiagnostics.breadcrumb("cache:${request.config.tempCacheFormat.name}")
        StarCutDiagnostics.breadcrumb(if (hasRaw) "src:raw" else "src:std")
        StarCutDiagnostics.breadcrumb("frames:$activeCount")
        val startedMs = System.currentTimeMillis()
        val stackProps: Map<String, Any> = mapOf(
            "mode" to request.config.mode.name.lowercase(Locale.US),
            "frame_count" to activeCount,
            "resize_preset" to request.config.scalePreset.name.lowercase(Locale.US),
            "gap_fill" to request.config.gapFillingEnabled,
            "dark_frame" to (request.config.darkFrameSubtraction && request.darkFrames.isNotEmpty()),
            "horizon_protect" to (request.config.foregroundMode != ForegroundMode.NONE),
            "timelapse_enabled" to request.config.exportTimelapse,
        )
        lateinit var currentJob: Job
        currentJob = scope.launch {
            var lastNotifyMs = 0L
            var lastPhase = StackPhase.PREPARING
            try {
                val result = StarStackOrchestrator.execute(
                    context = applicationContext,
                    lightFrames = request.lightFrames,
                    darkFrames = request.darkFrames,
                    foregroundFrame = request.foregroundFrame,
                    config = request.config
                ) { progress ->
                    lastPhase = progress.phase
                    StarStackSession.update(StarStackSession.State.Running(progress))
                    val now = System.currentTimeMillis()
                    if (now - lastNotifyMs >= 450L || progress.overallProgress >= 0.99f) {
                        lastNotifyMs = now
                        val pct = (progress.overallProgress * 100f).roundToInt().coerceIn(0, 100)
                        val title = "${progress.phase.label} ($pct%)"
                        updateNotification(title, pct, progress.detail)
                    }
                }
                StarCutDiagnostics.breadcrumb("stack:ok")
                OxTelemetry.recordPerf(
                    opName = "star_stack",
                    durationMs = result.elapsedMs,
                    success = true,
                    props = stackProps
                )
                StarStackSession.update(StarStackSession.State.Completed(result))
            } catch (_: CancellationException) {
                StarCutDiagnostics.breadcrumb("stack:cancel")
                OxTelemetry.track("stack_cancelled", mapOf("stage" to lastPhase.name.lowercase(Locale.US)))
                StarStackSession.update(StarStackSession.State.Cancelled)
            } catch (oom: OutOfMemoryError) {
                val elapsed = (System.currentTimeMillis() - startedMs).coerceAtLeast(0L)
                StarCutDiagnostics.recordFailure(
                    context = applicationContext,
                    stage = "STARCUT_STACK",
                    errorCode = "OUT_OF_MEMORY",
                    summary = "星轨合成内存不足 (OOM)",
                    throwable = oom,
                    durationMs = elapsed,
                    extraBreadcrumb = "stack:oom"
                )
                OxTelemetry.recordPerf(
                    opName = "star_stack",
                    durationMs = elapsed,
                    success = false,
                    props = stackProps + ("error_code" to "OUT_OF_MEMORY")
                )
                OxTelemetry.recordError(
                    errorCode = "OUT_OF_MEMORY",
                    throwable = oom,
                    stage = "star_stack",
                    props = stackProps
                )
                StarStackSession.update(
                    StarStackSession.State.Failed("内存不足：请在「预处理」中选择「像素减半 50%」或「2K/4K」后重试。")
                )
            } catch (e: Throwable) {
                val elapsed = (System.currentTimeMillis() - startedMs).coerceAtLeast(0L)
                val rawEx = findRawDecodeException(e)
                val errCode = when {
                    rawEx != null -> "SOURCE_READ"
                    e is SecurityException -> "ACCESS_DENIED"
                    e is java.io.IOException -> "IO_FAILURE"
                    e is IllegalArgumentException -> "INVALID_ARGUMENT"
                    e.message?.contains("尺寸") == true || e.message?.contains("解码") == true || e.message?.contains("有效可合成") == true -> "SOURCE_READ"
                    else -> "INTERNAL_CHECK"
                }
                StarCutDiagnostics.recordFailure(
                    context = applicationContext,
                    stage = "STARCUT_STACK",
                    errorCode = errCode,
                    summary = "星轨合成失败 (${(rawEx ?: e).javaClass.simpleName})",
                    throwable = e,
                    durationMs = elapsed,
                    extraBreadcrumb = "stack:fail",
                    technicalCode = rawEx?.libRawCode
                )
                OxTelemetry.recordPerf(
                    opName = "star_stack",
                    durationMs = elapsed,
                    success = false,
                    props = stackProps + ("error_code" to errCode)
                )
                val errProps = if (rawEx != null) stackProps + ("libraw_code" to rawEx.libRawCode) else stackProps
                OxTelemetry.recordError(
                    errorCode = errCode,
                    throwable = e,
                    stage = "star_stack",
                    props = errProps
                )
                StarStackSession.update(
                    StarStackSession.State.Failed(e.message ?: "星轨合成失败，请检查原图后重试")
                )
            } finally {
                // Fence cleanup by exact Job identity so a cancelled older job never tears down a new job!
                if (activeJob === currentJob) {
                    activeJob = null
                    releaseWakeLock()
                    try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Throwable) {}
                    stopSelf(startId)
                }
            }
        }
        activeJob = currentJob
    }

    private fun startForegroundWithType(notification: Notification) {
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM -> {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
                )
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            }
            else -> {
                startForeground(NOTIFICATION_ID, notification)
            }
        }
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "星轨合成进度",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "显示 StarCut 星轨堆栈的实时进度"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(title: String, percent: Int, text: String = ""): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val cancelIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, StarStackForegroundService::class.java).apply { action = ACTION_CANCEL },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_star_notification)
            .setContentTitle(title)
            .setContentText(text.ifBlank { "后台安全运行中，临时缓存将在完成后自动清理" })
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, percent.coerceIn(0, 100), percent == 0)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "取消", cancelIntent)
            .build()
    }

    private fun updateNotification(title: String, percent: Int, text: String) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, buildNotification(title, percent, text))
    }

    private fun acquireWakeLock() {
        releaseWakeLock()
        try {
            val pm = getSystemService(PowerManager::class.java) ?: return
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "StarCut:StackWakeLock").apply {
                setReferenceCounted(false)
                acquire(30 * 60 * 1000L)
            }
        } catch (_: Throwable) {
        }
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Throwable) {
        } finally {
            wakeLock = null
        }
    }

    private fun findRawDecodeException(t: Throwable?): RawDecodeException? {
        var cur = t
        var depth = 0
        while (cur != null && depth++ < 6) {
            if (cur is RawDecodeException) return cur
            cur = cur.cause
        }
        return null
    }

    override fun onDestroy() {
        StarStackSession.cancelCallback = null
        activeJob?.cancel()
        releaseWakeLock()
        scope.cancel()
        super.onDestroy()
    }
}
