package com.oxtelemetry.sdk

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.FrameMetrics
import android.view.ViewTreeObserver
import android.view.Window
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.ArrayDeque
import java.util.IdentityHashMap
import java.util.Locale
import java.util.Random
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Configuration for [OxTelemetry].
 * Zero external dependencies — uses only standard Android SDK + org.json + HttpURLConnection.
 */
data class OxTelemetryConfig(
    val appId: String,
    val appVersion: String,
    val versionCode: Int,
    val channel: String = "opensource",
    val endpoint: String = "",
    val enabledByDefault: Boolean = false,
    val flushThreshold: Int = 20,
    val connectTimeoutMs: Int = 5_000,
    val readTimeoutMs: Int = 8_000,
    val appPackagePrefixes: Set<String> = emptySet(),
    val debugLog: Boolean = false,
)

/**
 * Pure Kotlin privacy sanitizer with zero Android runtime dependencies.
 * Can be directly imported and verified in JVM unit tests inside any host app.
 */
object OxTelemetrySanitizer {
    const val MAX_STACK_FRAMES = 16
    const val MAX_BREADCRUMBS = 10
    const val MAX_PROPS_COUNT = 16
    const val MAX_PROP_VAL_LEN = 64

    private val DEFAULT_APP_PREFIXES = setOf(
        "com.starcut.",
        "com.oxtelemetry.",
    )

    private val RE_CONTROL = Regex("[\\u0000-\\u001F\\u007F]")
    private val RE_BEARER = Regex("\\bBearer\\s+[A-Za-z0-9._~+/-]+=*", RegexOption.IGNORE_CASE)
    private val RE_JWT = Regex("\\beyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{4,}\\b")
    private val RE_EMAIL = Regex("[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}")
    private val RE_URL = Regex("\\b(?:https?|ftp|file|content)://[^\\s\"'<>]+", RegexOption.IGNORE_CASE)
    private val RE_WIN_PATH = Regex("\\b[a-zA-Z]:\\\\[^\\s\"'<>]+")
    private val RE_UNIX_PATH = Regex(
        "(^|[\\s\"'=(])(/(?:storage|data|sdcard|mnt|Users|home|var|tmp|proc|etc|android_asset|emulated)/[^\\s\"'<>)]+)",
        RegexOption.IGNORE_CASE,
    )
    private val RE_IPV4 = Regex("\\b(?:(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)\\.){3}(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)\\b")
    private val RE_IPV6 = Regex("\\b(?:[0-9a-fA-F]{1,4}:){3,7}[0-9a-fA-F]{1,4}\\b")
    private val RE_COORDS = Regex("(?<!\\d)-?(?:[1-8]?\\d(?:\\.\\d{4,})|90(?:\\.0{4,}))\\s*[,;]\\s*-?(?:1[0-7]\\d(?:\\.\\d{4,})|[1-9]?\\d(?:\\.\\d{4,})|180(?:\\.0{4,}))(?!\\d)")
    private val RE_PHONE = Regex("(?<!\\d)(?:\\+?\\d{1,3}[-.\\s])?(?:\\(?\\d{3}\\)?[-.\\s]?\\d{3,4}[-.\\s]?\\d{4})(?!\\d)")
    private val RE_EVENT_NAME = Regex("^[a-z][a-z0-9_.-]{0,63}$")
    private val RE_PROP_KEY = Regex("^[a-z][a-z0-9_.-]{0,39}$")

    fun scrubPii(input: String?, maxLen: Int = MAX_PROP_VAL_LEN): String {
        if (input.isNullOrBlank()) return ""
        var s = RE_CONTROL.replace(input, " ").trim()
        if (s.isEmpty()) return ""
        s = RE_BEARER.replace(s, "[redacted]")
        s = RE_JWT.replace(s, "[redacted]")
        s = RE_EMAIL.replace(s, "[redacted]")
        s = RE_URL.replace(s, "[redacted]")
        s = RE_WIN_PATH.replace(s, "[redacted]")
        s = RE_UNIX_PATH.replace(s) { m -> m.groupValues[1] + "[redacted]" }
        s = RE_IPV4.replace(s, "[redacted]")
        s = RE_IPV6.replace(s, "[redacted]")
        s = RE_COORDS.replace(s, "[redacted]")
        s = RE_PHONE.replace(s, "[redacted]")
        s = s.replace(Regex("\\s+"), " ").trim()
        return if (s.length > maxLen) s.substring(0, maxLen) else s
    }

    fun sanitizeToken(raw: String?, maxLen: Int = 64, lowercase: Boolean = true): String {
        if (raw.isNullOrBlank()) return ""
        val scrubbed = scrubPii(raw, maxLen * 2)
        if (scrubbed.isEmpty() || scrubbed.contains("[redacted]")) return ""
        val base = if (lowercase) scrubbed.lowercase(Locale.US) else scrubbed
        val cleaned = base
            .replace(Regex("[^a-zA-Z0-9_.:-]"), "_")
            .replace(Regex("_+"), "_")
            .trim('_')
        return if (cleaned.length > maxLen) cleaned.substring(0, maxLen) else cleaned
    }

    fun sanitizeEventName(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val candidate = raw.trim().lowercase(Locale.US)
        return if (RE_EVENT_NAME.matches(candidate)) candidate else ""
    }

    fun sanitizeScreen(raw: String?): String = sanitizeToken(raw, maxLen = 48, lowercase = true)

    fun sanitizeErrorCode(raw: String?): String = sanitizeToken(raw, maxLen = 64, lowercase = false)

    fun sanitizeBreadcrumb(raw: String?): String {
        val scrubbed = scrubPii(raw, 48)
        if (scrubbed.isEmpty()) return ""
        return scrubbed.replace(Regex("[^a-zA-Z0-9_.:/@ -]"), "").trim().take(48)
    }

    fun sanitizeDeviceModel(raw: String?): String {
        val scrubbed = scrubPii(raw, 48)
        if (scrubbed.isEmpty() || scrubbed.contains("[redacted]")) return ""
        return scrubbed.replace(Regex("[^a-zA-Z0-9 _+.-]"), "").trim().take(48)
    }

    fun sanitizeAppVersion(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw.trim().replace(Regex("[^0-9A-Za-z._+-]"), "").take(32)
    }

    fun sanitizeChannel(raw: String?): String {
        if (raw.isNullOrBlank()) return "unknown"
        val clean = raw.trim().lowercase(Locale.US).replace(Regex("[^a-z0-9_-]"), "").take(32)
        return clean.ifEmpty { "unknown" }
    }

    fun sanitizeProps(
        props: Map<String, Any?> = emptyMap(),
        numProps: Map<String, Number> = emptyMap(),
    ): Map<String, Any> {
        val out = LinkedHashMap<String, Any>()
        fun putProp(rawKey: String, rawVal: Any?) {
            if (out.size >= MAX_PROPS_COUNT || rawVal == null) return
            val key = sanitizeToken(rawKey, maxLen = 40, lowercase = true)
            if (!RE_PROP_KEY.matches(key)) return
            when (rawVal) {
                is Boolean -> out[key] = rawVal
                is Int -> out[key] = rawVal
                is Long -> out[key] = rawVal.coerceIn(-1_000_000_000L, 1_000_000_000L)
                is Number -> {
                    val d = rawVal.toDouble()
                    if (d.isFinite()) {
                        val clamped = d.coerceIn(-1e9, 1e9)
                        out[key] = if (clamped == floor(clamped) && clamped >= Int.MIN_VALUE && clamped <= Int.MAX_VALUE) {
                            clamped.toLong()
                        } else {
                            (clamped * 1000.0).roundToLong() / 1000.0
                        }
                    }
                }
                is Enum<*> -> {
                    val v = sanitizeToken(rawVal.name, maxLen = MAX_PROP_VAL_LEN, lowercase = true)
                    if (v.isNotEmpty()) out[key] = v
                }
                is CharSequence -> {
                    val v = scrubPii(rawVal.toString(), MAX_PROP_VAL_LEN)
                    if (v.isNotEmpty()) out[key] = v
                }
            }
        }
        for ((k, v) in props) putProp(k, v)
        for ((k, v) in numProps) {
            if (out.size >= MAX_PROPS_COUNT) break
            putProp(k, v)
        }
        return out
    }

    /**
     * Extracts at most [maxFrames] package.Class.method:line frames.
     * Deliberately excludes file names/paths and exception message text to prevent PII leaks.
     */
    fun sanitizeStackFrames(throwable: Throwable?, maxFrames: Int = MAX_STACK_FRAMES): List<String> {
        if (throwable == null) return emptyList()
        val out = ArrayList<String>(maxFrames)
        var current: Throwable? = throwable
        val visited = HashSet<Throwable>()
        while (current != null && visited.add(current) && out.size < maxFrames) {
            for (el in current.stackTrace) {
                if (out.size >= maxFrames) break
                val cls = sanitizeFrameSegment(el.className)
                val method = sanitizeFrameSegment(el.methodName)
                if (cls.isEmpty() || method.isEmpty()) continue
                val frame = if (el.lineNumber > 0) "$cls.$method:${el.lineNumber}" else "$cls.$method"
                out.add(frame.take(120))
            }
            current = current.cause
        }
        return out
    }

    private fun sanitizeFrameSegment(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        if (raw.contains('/') || raw.contains('\\')) return ""
        return raw.replace(Regex("[^a-zA-Z0-9_.$<>-]"), "")
    }

    fun computeErrorSignature(
        eventType: String,
        eventName: String,
        errorCode: String,
        stack: List<String>,
        screen: String,
        stage: String? = null,
        importance: String? = null,
        appPrefixes: Set<String> = emptySet(),
    ): String {
        if (eventType != "crash" && eventType != "error") return ""
        if (eventName == "app_exit_anomaly") {
            val code = errorCode.ifEmpty { "EXIT_ANOMALY" }
            val imp = sanitizeToken(importance, 32, true).ifEmpty { "unknown" }
            return "$code@$imp".take(128)
        }
        val prefixes = if (appPrefixes.isEmpty()) DEFAULT_APP_PREFIXES else (DEFAULT_APP_PREFIXES + appPrefixes)
        val anchor = stack.firstOrNull { f -> prefixes.any { p -> f.startsWith(p) } }
            ?: stack.firstOrNull()
            ?: sanitizeToken(stage, 48, true).takeIf { it.isNotEmpty() }
            ?: screen.takeIf { it.isNotEmpty() }
            ?: "unknown"
        val code = errorCode.ifEmpty { "UnknownError" }
        return "$code@$anchor".take(128)
    }

    fun computePercentile(values: FloatArray, count: Int, p: Double): Double {
        if (count <= 0) return 0.0
        val copy = values.copyOf(count)
        copy.sort()
        if (count == 1) return (copy[0] * 10.0).roundToLong() / 10.0
        val rank = p * (count - 1)
        val lo = floor(rank).toInt().coerceIn(0, count - 1)
        val hi = ceil(rank).toInt().coerceIn(0, count - 1)
        val v = if (lo == hi) copy[lo].toDouble() else copy[lo] * (1.0 - (rank - lo)) + copy[hi] * (rank - lo)
        return (v * 10.0).roundToLong() / 10.0
    }
}

/**
 * Canonical zero-dependency Android Telemetry SDK for OxTelemetry.
 *
 * Guarantees:
 * - Zero new Gradle dependencies (standard Android + org.json + HttpURLConnection).
 * - Random per-install UUIDv4 in app-private SharedPreferences (ZERO IMEI/AndroidID/GAID/PII).
 * - Automatic cold-start TTID, foreground sessions, FrameMetrics jank sampling (API 24+),
 *   chained uncaught crash persistence, and ApplicationExitInfo ANR/OOM/LMK/Native scan (API 30+).
 * - Bounded JSONL disk queue (max 250 events / 256 KB), zero UI-thread disk/network I/O
 *   (except emergency crash persistence), and 100% crash-proof internals.
 */
object OxTelemetry {
    private const val TAG = "OxTelemetry"
    private const val PREFS_NAME = "ox_telemetry_prefs"
    private const val KEY_INSTALL_ID = "install_id"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_FIRST_OPEN_DONE = "first_open_done"
    private const val KEY_LAST_EXIT_TS = "last_exit_ts"
    private const val QUEUE_FILENAME = "ox_telemetry_queue.jsonl"

    private const val MAX_QUEUE_EVENTS = 250
    private const val MAX_QUEUE_BYTES = 256 * 1024L
    private const val MAX_BATCH_EVENTS = 50
    private const val MAX_BATCH_PAYLOAD_BYTES = 118 * 1024
    private const val FRAME_SAMPLE_CAP = 512

    private val initialized = AtomicBoolean(false)
    private val enabledFlag = AtomicBoolean(false)
    private val coldStartRecorded = AtomicBoolean(false)
    private val crashHandling = AtomicBoolean(false)
    private val flushing = AtomicBoolean(false)
    private val pendingCounter = AtomicInteger(0)
    private val nextRetryElapsedMs = AtomicLong(0L)
    private val backoffStep = AtomicInteger(0)

    private val queueLock = Any()
    private val crumbLock = Any()
    private val frameLock = Any()

    @Volatile private var appContext: Context? = null
    @Volatile private var config: OxTelemetryConfig? = null
    @Volatile private var installId: String = ""
    @Volatile private var deviceModel: String = ""
    @Volatile private var totalRamMb: Int = 0
    @Volatile private var sessionId: String = ""
    @Volatile private var currentScreen: String = ""
    @Volatile private var sessionStartElapsedMs: Long = 0L
    @Volatile private var processStartElapsedMs: Long = 0L
    @Volatile private var screensInSession: Int = 0
    @Volatile private var startedActivities: Int = 0
    @Volatile private var changingConfigs: Boolean = false

    private val breadcrumbs = ArrayDeque<String>(OxTelemetrySanitizer.MAX_BREADCRUMBS)
    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "ox-telemetry-io").apply { isDaemon = true }
    }

    // FrameMetrics session accumulators (API 24+)
    @Volatile private var frameThread: HandlerThread? = null
    @Volatile private var frameHandler: Handler? = null
    private val frameListeners = IdentityHashMap<Activity, Any>()
    private var fmTotalFrames: Long = 0L
    private var fmSlowFrames: Long = 0L
    private var fmFrozenFrames: Long = 0L
    private var fmRefreshHz: Int = 60
    private val fmSamples = FloatArray(FRAME_SAMPLE_CAP)
    private var fmSampleCount: Int = 0
    private val fmRandom = Random()

    /**
     * Initialize OxTelemetry once from [Application.onCreate]. Safe to call repeatedly.
     */
    fun init(application: Application, config: OxTelemetryConfig) {
        runCatching {
            if (!initialized.compareAndSet(false, true)) return
            val ctx = application.applicationContext
            appContext = ctx
            this.config = config

            if (!config.endpoint.startsWith("https://", ignoreCase = true)) {
                enabledFlag.set(false)
                return
            }

            val nowElapsed = SystemClock.elapsedRealtime()
            processStartElapsedMs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                runCatching { Process.getStartElapsedRealtime() }
                    .getOrDefault(nowElapsed)
                    .takeIf { it in 1L..nowElapsed } ?: nowElapsed
            } else {
                nowElapsed
            }

            val prefs = prefs(ctx)
            val resolvedEnabled = if (prefs.contains(KEY_ENABLED)) {
                prefs.getBoolean(KEY_ENABLED, config.enabledByDefault)
            } else {
                config.enabledByDefault
            }
            enabledFlag.set(resolvedEnabled)

            installId = prefs.getString(KEY_INSTALL_ID, null)?.takeIf { it.length >= 16 } ?: run {
                val id = UUID.randomUUID().toString()
                prefs.edit().putString(KEY_INSTALL_ID, id).apply()
                id
            }

            deviceModel = buildDeviceModel()

            installCrashHandler()
            application.registerActivityLifecycleCallbacks(lifecycleCallbacks)

            // Defer RAM lookup, historical process exit scan, and startup flush off main thread
            ioExecutor.execute {
                runCatching {
                    totalRamMb = readTotalRamMb(ctx)
                    if (!enabledFlag.get()) {
                        wipeQueueFileLocked(ctx)
                        return@runCatching
                    }
                    scanHistoricalProcessExits(ctx)
                    flushQueueBlocking()
                }
            }
        }
    }

    /**
     * Returns whether a valid HTTPS telemetry ingest endpoint has been configured at build time.
     */
    fun isEndpointConfigured(): Boolean =
        config?.endpoint?.startsWith("https://", ignoreCase = true) == true

    /**
     * Returns whether telemetry is currently enabled for this install.
     */
    fun isEnabled(context: Context): Boolean {
        if (!isEndpointConfigured()) return false
        return runCatching {
            val prefs = prefs(context.applicationContext)
            if (prefs.contains(KEY_ENABLED)) {
                prefs.getBoolean(KEY_ENABLED, config?.enabledByDefault ?: false)
            } else {
                config?.enabledByDefault ?: false
            }
        }.getOrDefault(false)
    }

    /**
     * Opt-in / opt-out kill switch.
     * Setting [enabled] to `false` immediately wipes the local queue and blocks all future recording/network.
     */
    fun setEnabled(context: Context, enabled: Boolean) {
        runCatching {
            val ctx = context.applicationContext
            enabledFlag.set(enabled)
            prefs(ctx).edit().putBoolean(KEY_ENABLED, enabled).apply()
            if (!enabled) {
                synchronized(crumbLock) { breadcrumbs.clear() }
                resetFrameMetrics()
                pendingCounter.set(0)
                ioExecutor.execute {
                    runCatching { wipeQueueFileLocked(ctx) }
                }
            }
        }
    }

    /**
     * Track a curated product/funnel/demand event (`event_type = "feature"`).
     */
    fun track(
        eventName: String,
        props: Map<String, Any?> = emptyMap(),
        numProps: Map<String, Number> = emptyMap(),
    ) {
        runCatching {
            if (!canRecord()) return
            val cleanName = OxTelemetrySanitizer.sanitizeEventName(eventName)
            if (cleanName.isEmpty()) return
            val cleanProps = OxTelemetrySanitizer.sanitizeProps(props, numProps)
            enqueueAsync(
                eventType = "feature",
                eventName = cleanName,
                screen = currentScreen,
                props = cleanProps,
            )
        }
    }

    /**
     * Track a screen view (`event_type = "lifecycle"`, `event_name = "screen_view"`).
     */
    fun trackScreen(screenName: String) {
        runCatching {
            if (!canRecord()) return
            val clean = OxTelemetrySanitizer.sanitizeScreen(screenName)
            if (clean.isEmpty()) return
            val prev = currentScreen
            currentScreen = clean
            screensInSession++
            addBreadcrumb("scr:$clean")
            val props = if (prev.isNotEmpty() && prev != clean) mapOf("from_screen" to prev) else emptyMap()
            enqueueAsync(
                eventType = "lifecycle",
                eventName = "screen_view",
                screen = clean,
                props = props,
            )
        }
    }

    /**
     * Record a lightweight sanitized breadcrumb token (ring buffer of last 10 attached to crashes & errors).
     */
    fun addBreadcrumb(token: String) {
        runCatching {
            if (!enabledFlag.get()) return
            val clean = OxTelemetrySanitizer.sanitizeBreadcrumb(token)
            if (clean.isEmpty()) return
            synchronized(crumbLock) {
                if (breadcrumbs.size >= OxTelemetrySanitizer.MAX_BREADCRUMBS) {
                    breadcrumbs.removeFirst()
                }
                breadcrumbs.addLast(clean)
            }
        }
    }

    /**
     * Record an operation performance sample (`event_type = "perf"`, `event_name = "perf_op"`).
     */
    fun recordPerf(
        opName: String,
        durationMs: Long,
        success: Boolean = true,
        props: Map<String, Any?> = emptyMap(),
        numProps: Map<String, Number> = emptyMap(),
    ) {
        runCatching {
            if (!canRecord()) return
            val cleanOp = OxTelemetrySanitizer.sanitizeToken(opName, maxLen = 64, lowercase = true)
            if (cleanOp.isEmpty()) return
            val merged = LinkedHashMap<String, Any?>(props.size + 1)
            merged["op_name"] = cleanOp
            merged.putAll(props)
            val cleanProps = OxTelemetrySanitizer.sanitizeProps(merged, numProps)
            enqueueAsync(
                eventType = "perf",
                eventName = "perf_op",
                screen = currentScreen,
                success = success,
                durationMs = durationMs.coerceIn(0L, 86_400_000L),
                memoryMb = currentAppMemoryMb(),
                props = cleanProps,
            )
        }
    }

    /**
     * Measure synchronous operation duration and success/failure automatically.
     */
    inline fun <T> measurePerf(
        opName: String,
        props: Map<String, Any?> = emptyMap(),
        block: () -> T,
    ): T {
        val startNs = System.nanoTime()
        var ok = true
        return try {
            block()
        } catch (t: Throwable) {
            ok = false
            throw t
        } finally {
            val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
            recordPerf(opName = opName, durationMs = elapsedMs, success = ok, props = props)
        }
    }

    /**
     * Record a handled non-fatal error (`event_type = "error"`, `event_name = "app_error"`).
     */
    fun recordError(
        errorCode: String,
        throwable: Throwable? = null,
        stage: String? = null,
        props: Map<String, Any?> = emptyMap(),
    ) {
        runCatching {
            if (!canRecord()) return
            val cleanCode = OxTelemetrySanitizer.sanitizeErrorCode(errorCode)
                .ifEmpty { OxTelemetrySanitizer.sanitizeErrorCode(throwable?.javaClass?.simpleName) }
                .ifEmpty { "UnknownError" }
            val stack = OxTelemetrySanitizer.sanitizeStackFrames(throwable)
            val crumbs = snapshotBreadcrumbs()
            val merged = LinkedHashMap<String, Any?>(props.size + 1)
            if (!stage.isNullOrBlank()) merged["stage"] = stage
            merged.putAll(props)
            val cleanProps = OxTelemetrySanitizer.sanitizeProps(merged)
            val sig = OxTelemetrySanitizer.computeErrorSignature(
                eventType = "error",
                eventName = "app_error",
                errorCode = cleanCode,
                stack = stack,
                screen = currentScreen,
                stage = stage,
                appPrefixes = config?.appPackagePrefixes ?: emptySet(),
            )
            enqueueAsync(
                eventType = "error",
                eventName = "app_error",
                screen = currentScreen,
                success = false,
                memoryMb = currentAppMemoryMb(),
                errorCode = cleanCode,
                errorSignature = sig,
                stack = stack,
                breadcrumbs = crumbs,
                props = cleanProps,
            )
        }
    }

    /**
     * Trigger an asynchronous best-effort upload of queued events.
     */
    fun flushAsync() {
        runCatching {
            if (!canRecord()) return
            ioExecutor.execute {
                runCatching { flushQueueBlocking() }
            }
        }
    }

    // ---- Lifecycle & Automatic Instrumentation ----

    private val lifecycleCallbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}

        override fun onActivityStarted(activity: Activity) {
            runCatching {
                val wasBackground = (startedActivities == 0) && !changingConfigs
                startedActivities++
                changingConfigs = false
                if (wasBackground) {
                    onEnterForeground()
                }
                attachFrameMetrics(activity)
            }
        }

        override fun onActivityResumed(activity: Activity) {
            runCatching {
                val screenHint = OxTelemetrySanitizer.sanitizeScreen(activity.javaClass.simpleName)
                if (currentScreen.isEmpty() && screenHint.isNotEmpty()) {
                    currentScreen = screenHint
                }
                if (coldStartRecorded.compareAndSet(false, true)) {
                    scheduleColdStartMeasure(activity)
                }
            }
        }

        override fun onActivityPaused(activity: Activity) {}

        override fun onActivityStopped(activity: Activity) {
            runCatching {
                detachFrameMetrics(activity)
                changingConfigs = activity.isChangingConfigurations
                startedActivities = (startedActivities - 1).coerceAtLeast(0)
                if (startedActivities == 0 && !changingConfigs) {
                    onEnterBackground()
                }
            }
        }

        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}

        override fun onActivityDestroyed(activity: Activity) {
            runCatching { detachFrameMetrics(activity) }
        }
    }

    private fun onEnterForeground() {
        val ctx = appContext ?: return
        if (!canRecord()) return
        sessionId = UUID.randomUUID().toString()
        sessionStartElapsedMs = SystemClock.elapsedRealtime()
        screensInSession = 0
        resetFrameMetrics()

        val prefs = prefs(ctx)
        val isFirstOpen = !prefs.getBoolean(KEY_FIRST_OPEN_DONE, false)
        if (isFirstOpen) {
            prefs.edit().putBoolean(KEY_FIRST_OPEN_DONE, true).apply()
        }
        val ramGb = if (totalRamMb > 0) (totalRamMb / 1024.0).roundToInt() else 0
        val openProps = LinkedHashMap<String, Any>()
        openProps["is_first_open"] = isFirstOpen
        if (ramGb > 0) openProps["ram_gb"] = ramGb

        enqueueAsync(
            eventType = "lifecycle",
            eventName = "app_open",
            screen = currentScreen,
            props = openProps,
        )
        // Opportunistically flush any persisted events (e.g., crash from prior session)
        flushAsync()
    }

    private fun onEnterBackground() {
        if (!canRecord()) return
        emitFrameJankSummary()
        val durationMs = if (sessionStartElapsedMs > 0L) {
            (SystemClock.elapsedRealtime() - sessionStartElapsedMs).coerceIn(0L, 86_400_000L)
        } else {
            0L
        }
        enqueueAsync(
            eventType = "lifecycle",
            eventName = "session_end",
            screen = currentScreen,
            durationMs = durationMs,
            memoryMb = currentAppMemoryMb(),
            props = mapOf("screens_viewed" to screensInSession),
        )
        flushAsync()
    }

    private fun scheduleColdStartMeasure(activity: Activity) {
        if (!canRecord()) return
        val decor = activity.window?.decorView ?: return
        val mainHandler = Handler(Looper.getMainLooper())
        val vto = decor.viewTreeObserver
        if (!vto.isAlive) return
        val fired = AtomicBoolean(false)
        val listener = object : ViewTreeObserver.OnDrawListener {
            override fun onDraw() {
                if (!fired.compareAndSet(false, true)) return
                mainHandler.post {
                    runCatching {
                        val ttidMs = (SystemClock.elapsedRealtime() - processStartElapsedMs).coerceIn(0L, 120_000L)
                        enqueueAsync(
                            eventType = "perf",
                            eventName = "perf_cold_start",
                            screen = currentScreen,
                            success = true,
                            durationMs = ttidMs,
                            memoryMb = currentAppMemoryMb(),
                            props = mapOf("start_type" to "cold"),
                        )
                    }
                }
                decor.post {
                    runCatching {
                        if (decor.viewTreeObserver.isAlive) {
                            decor.viewTreeObserver.removeOnDrawListener(this)
                        }
                    }
                }
            }
        }
        vto.addOnDrawListener(listener)
    }

    private fun attachFrameMetrics(activity: Activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N || !canRecord()) return
        val window = activity.window ?: return
        synchronized(frameLock) {
            if (frameListeners.containsKey(activity)) return
            val hz = readRefreshHz(activity)
            fmRefreshHz = hz
            val budgetMs = 1000.0 / hz.toDouble()
            val handler = ensureFrameHandler()
            val listener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
                val durNs = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
                if (durNs <= 0L) return@OnFrameMetricsAvailableListener
                val durMs = durNs / 1_000_000.0
                synchronized(frameLock) {
                    fmTotalFrames++
                    if (durMs > budgetMs) fmSlowFrames++
                    if (durMs >= 700.0) fmFrozenFrames++
                    if (fmSampleCount < FRAME_SAMPLE_CAP) {
                        fmSamples[fmSampleCount++] = durMs.toFloat()
                    } else {
                        val idx = fmRandom.nextInt(fmTotalFrames.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                        if (idx < FRAME_SAMPLE_CAP) {
                            fmSamples[idx] = durMs.toFloat()
                        }
                    }
                }
            }
            window.addOnFrameMetricsAvailableListener(listener, handler)
            frameListeners[activity] = listener
        }
    }

    private fun detachFrameMetrics(activity: Activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        val removed = synchronized(frameLock) { frameListeners.remove(activity) }
        if (removed is Window.OnFrameMetricsAvailableListener) {
            runCatching { activity.window?.removeOnFrameMetricsAvailableListener(removed) }
        }
    }

    private fun ensureFrameHandler(): Handler {
        frameHandler?.let { return it }
        val thread = HandlerThread("ox-telemetry-frames", Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
        val h = Handler(thread.looper)
        frameThread = thread
        frameHandler = h
        return h
    }

    private fun resetFrameMetrics() {
        synchronized(frameLock) {
            fmTotalFrames = 0L
            fmSlowFrames = 0L
            fmFrozenFrames = 0L
            fmSampleCount = 0
        }
    }

    private fun emitFrameJankSummary() {
        val total: Long
        val slow: Long
        val frozen: Long
        val refreshHz: Int
        val p95Ms: Double
        synchronized(frameLock) {
            total = fmTotalFrames
            slow = fmSlowFrames
            frozen = fmFrozenFrames
            refreshHz = fmRefreshHz
            p95Ms = if (fmSampleCount > 0) {
                OxTelemetrySanitizer.computePercentile(fmSamples, fmSampleCount, 0.95)
            } else {
                0.0
            }
            fmTotalFrames = 0L
            fmSlowFrames = 0L
            fmFrozenFrames = 0L
            fmSampleCount = 0
        }
        if (total < 10L) return
        val jankPct = ((slow.toDouble() / total.toDouble()) * 1000.0).roundToLong() / 10.0
        enqueueAsync(
            eventType = "perf",
            eventName = "perf_frame_jank",
            screen = currentScreen,
            durationMs = p95Ms.roundToLong().coerceIn(0L, 60_000L),
            memoryMb = currentAppMemoryMb(),
            props = mapOf(
                "total_frames" to total,
                "slow_frames" to slow,
                "frozen_frames" to frozen,
                "jank_pct" to jankPct,
                "p95_frame_ms" to p95Ms,
                "refresh_hz" to refreshHz,
            ),
        )
    }

    @Suppress("DEPRECATION")
    private fun readRefreshHz(activity: Activity): Int {
        val rate = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                activity.display?.refreshRate
            } else {
                activity.windowManager?.defaultDisplay?.refreshRate
            }
        }.getOrNull() ?: 60f
        return rate.roundToInt().coerceIn(30, 240)
    }

    // ---- Crash Handler & Historical Process Exits ----

    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                if (crashHandling.compareAndSet(false, true) && canRecord()) {
                    persistCrashSynchronously(thread, throwable)
                }
            } catch (_: Throwable) {
                // Telemetry must never obscure or interfere with the real crash
            } finally {
                previous?.uncaughtException(thread, throwable)
            }
        }
    }

    private fun persistCrashSynchronously(thread: Thread, throwable: Throwable) {
        val ctx = appContext ?: return
        val code = OxTelemetrySanitizer.sanitizeErrorCode(throwable.javaClass.simpleName)
            .ifEmpty { "Throwable" }
        val stack = OxTelemetrySanitizer.sanitizeStackFrames(throwable)
        val crumbs = snapshotBreadcrumbs()
        val isMain = runCatching { thread === Looper.getMainLooper().thread }.getOrDefault(false)
        val sig = OxTelemetrySanitizer.computeErrorSignature(
            eventType = "crash",
            eventName = "app_crash",
            errorCode = code,
            stack = stack,
            screen = currentScreen,
            appPrefixes = config?.appPackagePrefixes ?: emptySet(),
        )
        val evJson = buildEventJson(
            clientTs = System.currentTimeMillis(),
            eventType = "crash",
            eventName = "app_crash",
            screen = currentScreen,
            success = false,
            durationMs = null,
            memoryMb = currentAppMemoryMb(),
            errorCode = code,
            errorSignature = sig,
            stack = stack,
            breadcrumbs = crumbs,
            props = mapOf("thread" to if (isMain) "main" else "bg"),
        )
        appendLineToQueueLocked(ctx, evJson.toString())
    }

    private fun scanHistoricalProcessExits(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
        val exits = runCatching { am.getHistoricalProcessExitReasons(ctx.packageName, 0, 8) }.getOrNull() ?: return
        if (exits.isEmpty()) return

        val prefs = prefs(ctx)
        val lastReportedTs = prefs.getLong(KEY_LAST_EXIT_TS, 0L)
        var maxTs = lastReportedTs

        for (info in exits) {
            val ts = info.timestamp
            if (ts > maxTs) maxTs = ts
            if (ts <= lastReportedTs) continue

            val mapped = mapExitAnomaly(info.reason) ?: continue
            val (reasonCode, reasonSlug) = mapped
            val importance = mapExitImportance(info.importance)
            val pssMb = (info.pss / 1024L).coerceAtLeast(0L)
            val rssMb = (info.rss / 1024L).coerceAtLeast(0L)
            val sig = OxTelemetrySanitizer.computeErrorSignature(
                eventType = "crash",
                eventName = "app_exit_anomaly",
                errorCode = reasonCode,
                stack = emptyList(),
                screen = "",
                importance = importance,
            )
            val evJson = buildEventJson(
                clientTs = ts,
                eventType = "crash",
                eventName = "app_exit_anomaly",
                screen = "",
                success = false,
                durationMs = null,
                memoryMb = rssMb,
                errorCode = reasonCode,
                errorSignature = sig,
                stack = emptyList(),
                breadcrumbs = emptyList(),
                props = mapOf(
                    "reason" to reasonSlug,
                    "importance" to importance,
                    "pss_mb" to pssMb,
                    "rss_mb" to rssMb,
                    "exit_status" to info.status,
                ),
            )
            appendLineToQueueLocked(ctx, evJson.toString())
        }

        if (maxTs > lastReportedTs) {
            prefs.edit().putLong(KEY_LAST_EXIT_TS, maxTs).apply()
        }
    }

    private fun mapExitAnomaly(reason: Int): Pair<String, String>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return when (reason) {
            ApplicationExitInfo.REASON_ANR -> "EXIT_ANR" to "anr"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "EXIT_CRASH_NATIVE" to "native_crash"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "EXIT_LOW_MEMORY" to "lmk_oom"
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXIT_EXCESSIVE_RESOURCE" to "excessive_resource"
            ApplicationExitInfo.REASON_SIGNALED -> "EXIT_SIGNALED" to "signaled"
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "EXIT_INIT_FAILURE" to "init_failure"
            else -> null
        }
    }

    private fun mapExitImportance(importance: Int): String {
        return when {
            importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND -> "foreground"
            importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE -> "fg_service"
            importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE -> "visible"
            importance >= ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED -> "cached"
            else -> "background"
        }
    }

    // ---- Serialization, Queueing & Network Transport ----

    private fun canRecord(): Boolean = initialized.get() && enabledFlag.get() && appContext != null && config != null

    private fun enqueueAsync(
        eventType: String,
        eventName: String,
        screen: String = "",
        success: Boolean? = null,
        durationMs: Long? = null,
        memoryMb: Long? = null,
        errorCode: String = "",
        errorSignature: String = "",
        stack: List<String> = emptyList(),
        breadcrumbs: List<String> = emptyList(),
        props: Map<String, Any> = emptyMap(),
    ) {
        val ctx = appContext ?: return
        val cfg = config ?: return
        val nowMs = System.currentTimeMillis()
        val line = buildEventJson(
            clientTs = nowMs,
            eventType = eventType,
            eventName = eventName,
            screen = screen,
            success = success,
            durationMs = durationMs,
            memoryMb = memoryMb,
            errorCode = errorCode,
            errorSignature = errorSignature,
            stack = stack,
            breadcrumbs = breadcrumbs,
            props = props,
        ).toString()

        ioExecutor.execute {
            runCatching {
                if (!enabledFlag.get()) return@runCatching
                appendLineToQueueLocked(ctx, line)
                val count = pendingCounter.incrementAndGet()
                if (count >= cfg.flushThreshold.coerceIn(5, MAX_BATCH_EVENTS)) {
                    flushQueueBlocking()
                }
            }
        }
    }

    private fun buildEventJson(
        clientTs: Long,
        eventType: String,
        eventName: String,
        screen: String,
        success: Boolean?,
        durationMs: Long?,
        memoryMb: Long?,
        errorCode: String,
        errorSignature: String,
        stack: List<String>,
        breadcrumbs: List<String>,
        props: Map<String, Any>,
    ): JSONObject {
        val obj = JSONObject()
        obj.put("eventId", UUID.randomUUID().toString())
        obj.put("clientTs", clientTs)
        if (sessionId.isNotEmpty()) obj.put("sessionId", sessionId)
        obj.put("eventType", eventType)
        obj.put("eventName", eventName)
        if (screen.isNotEmpty()) obj.put("screen", screen)
        if (success != null) obj.put("success", success)
        if (durationMs != null) obj.put("durationMs", durationMs)
        if (memoryMb != null) obj.put("memoryMb", memoryMb)
        if (errorCode.isNotEmpty()) obj.put("errorCode", errorCode)
        if (errorSignature.isNotEmpty()) obj.put("errorSignature", errorSignature)
        if (stack.isNotEmpty()) {
            val arr = JSONArray()
            for (f in stack) arr.put(f)
            obj.put("stack", arr)
        }
        if (breadcrumbs.isNotEmpty()) {
            val arr = JSONArray()
            for (b in breadcrumbs) arr.put(b)
            obj.put("breadcrumbs", arr)
        }
        if (props.isNotEmpty()) {
            val pObj = JSONObject()
            for ((k, v) in props) pObj.put(k, v)
            obj.put("props", pObj)
        }
        return obj
    }

    private fun queueFile(ctx: Context): File = File(ctx.filesDir, QUEUE_FILENAME)

    private fun wipeQueueFileLocked(ctx: Context) {
        synchronized(queueLock) {
            runCatching {
                val f = queueFile(ctx)
                if (f.exists()) f.delete()
            }
        }
    }

    private fun appendLineToQueueLocked(ctx: Context, jsonLine: String) {
        synchronized(queueLock) {
            val f = queueFile(ctx)
            FileOutputStream(f, true).use { fos ->
                fos.write((jsonLine + "\n").toByteArray(StandardCharsets.UTF_8))
            }
            if (f.length() > MAX_QUEUE_BYTES) {
                compactQueueLocked(f)
            }
        }
    }

    private fun compactQueueLocked(file: File) {
        val lines = readLinesLocked(file)
        if (lines.size <= MAX_QUEUE_EVENTS && file.length() <= MAX_QUEUE_BYTES) return
        val keep = lines.takeLast((MAX_QUEUE_EVENTS * 4) / 5)
        var bytes = 0
        val trimmed = ArrayList<String>(keep.size)
        for (i in keep.indices.reversed()) {
            val line = keep[i]
            val lineBytes = line.toByteArray(StandardCharsets.UTF_8).size + 1
            if (bytes + lineBytes > MAX_QUEUE_BYTES) break
            bytes += lineBytes
            trimmed.add(line)
        }
        trimmed.reverse()
        rewriteLinesLocked(file, trimmed)
    }

    private fun readLinesLocked(file: File): MutableList<String> {
        if (!file.exists()) return ArrayList()
        val out = ArrayList<String>()
        BufferedReader(InputStreamReader(file.inputStream(), StandardCharsets.UTF_8)).use { br ->
            var line = br.readLine()
            while (line != null) {
                val t = line.trim()
                if (t.isNotEmpty()) out.add(t)
                line = br.readLine()
            }
        }
        return out
    }

    private fun rewriteLinesLocked(file: File, lines: List<String>) {
        if (lines.isEmpty()) {
            if (file.exists()) file.delete()
            return
        }
        val tmp = File(file.parentFile, "$QUEUE_FILENAME.tmp")
        FileOutputStream(tmp, false).use { fos ->
            for (line in lines) {
                fos.write((line + "\n").toByteArray(StandardCharsets.UTF_8))
            }
        }
        if (!tmp.renameTo(file)) {
            FileOutputStream(file, false).use { fos ->
                for (line in lines) {
                    fos.write((line + "\n").toByteArray(StandardCharsets.UTF_8))
                }
            }
            tmp.delete()
        }
    }

    private fun flushQueueBlocking() {
        val ctx = appContext ?: return
        val cfg = config ?: return
        if (!enabledFlag.get()) {
            wipeQueueFileLocked(ctx)
            return
        }
        val nowElapsed = SystemClock.elapsedRealtime()
        if (nowElapsed < nextRetryElapsedMs.get()) return
        if (!flushing.compareAndSet(false, true)) return

        try {
            var batchesSent = 0
            while (batchesSent < 5 && enabledFlag.get()) {
                val batchLines: List<String> = synchronized(queueLock) {
                    val file = queueFile(ctx)
                    val all = readLinesLocked(file)
                    if (all.isEmpty()) {
                        pendingCounter.set(0)
                        emptyList()
                    } else {
                        val selected = ArrayList<String>(MAX_BATCH_EVENTS)
                        var estBytes = 512
                        for (line in all) {
                            if (selected.size >= MAX_BATCH_EVENTS) break
                            val lineSize = line.toByteArray(StandardCharsets.UTF_8).size + 2
                            if (selected.isNotEmpty() && estBytes + lineSize > MAX_BATCH_PAYLOAD_BYTES) break
                            selected.add(line)
                            estBytes += lineSize
                        }
                        selected
                    }
                }
                if (batchLines.isEmpty()) break

                val payloadBytes = buildEnvelopeBytes(cfg, batchLines)
                val status = postPayload(cfg, payloadBytes)

                when {
                    status in 200..299 -> {
                        backoffStep.set(0)
                        nextRetryElapsedMs.set(0L)
                        removeLeadingLinesLocked(ctx, batchLines.size)
                        batchesSent++
                    }
                    status == 400 || status == 413 || status == 422 -> {
                        // Drop poison batch so queue never deadlocks permanently
                        debug(cfg, "Dropping invalid batch (HTTP $status)")
                        removeLeadingLinesLocked(ctx, batchLines.size)
                        batchesSent++
                    }
                    else -> {
                        // Transient network / 429 / 5xx -> exponential backoff (30s..300s)
                        val step = backoffStep.getAndIncrement().coerceAtMost(4)
                        val delayMs = (30_000L shl step).coerceAtMost(300_000L)
                        nextRetryElapsedMs.set(SystemClock.elapsedRealtime() + delayMs)
                        debug(cfg, "Flush deferred (HTTP $status), retry in ${delayMs / 1000}s")
                        break
                    }
                }
            }
        } finally {
            flushing.set(false)
        }
    }

    private fun removeLeadingLinesLocked(ctx: Context, count: Int) {
        synchronized(queueLock) {
            val file = queueFile(ctx)
            val all = readLinesLocked(file)
            val remaining = if (count >= all.size) emptyList() else all.subList(count, all.size)
            rewriteLinesLocked(file, remaining)
            pendingCounter.set(remaining.size)
        }
    }

    private fun buildEnvelopeBytes(cfg: OxTelemetryConfig, eventLines: List<String>): ByteArray {
        val sb = StringBuilder(4096)
        val envObj = JSONObject()
        envObj.put("appId", cfg.appId.trim().lowercase(Locale.US))
        envObj.put("installId", installId)
        envObj.put("appVersion", OxTelemetrySanitizer.sanitizeAppVersion(cfg.appVersion))
        envObj.put("versionCode", cfg.versionCode.coerceAtLeast(0))
        envObj.put("channel", OxTelemetrySanitizer.sanitizeChannel(cfg.channel))
        envObj.put("apiLevel", Build.VERSION.SDK_INT)
        envObj.put("deviceModel", deviceModel)
        envObj.put("ramMb", totalRamMb)

        val head = envObj.toString()
        sb.append(head, 0, head.length - 1)
        sb.append(",\"events\":[")
        for (i in eventLines.indices) {
            if (i > 0) sb.append(',')
            sb.append(eventLines[i])
        }
        sb.append("]}")
        return sb.toString().toByteArray(StandardCharsets.UTF_8)
    }

    private fun postPayload(cfg: OxTelemetryConfig, body: ByteArray): Int {
        if (!cfg.endpoint.startsWith("https://", ignoreCase = true)) return -1
        var conn: HttpURLConnection? = null
        return try {
            val url = URL(cfg.endpoint)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                useCaches = false
                connectTimeout = cfg.connectTimeoutMs
                readTimeout = cfg.readTimeoutMs
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("User-Agent", "OxTelemetry-Android/1.0")
                setFixedLengthStreamingMode(body.size)
            }
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            runCatching {
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                stream?.use { it.readBytes() }
            }
            code
        } catch (t: Throwable) {
            debug(cfg, "POST error: ${t.javaClass.simpleName}")
            -1
        } finally {
            conn?.disconnect()
        }
    }

    // ---- Helpers ----

    private fun prefs(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun snapshotBreadcrumbs(): List<String> = synchronized(crumbLock) { ArrayList(breadcrumbs) }

    private fun currentAppMemoryMb(): Long {
        val rt = Runtime.getRuntime()
        return ((rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)).coerceAtLeast(0L)
    }

    private fun readTotalRamMb(ctx: Context): Int {
        return runCatching {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return 0
            val mi = ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            (mi.totalMem / (1024L * 1024L)).toInt().coerceIn(0, 131_072)
        }.getOrDefault(0)
    }

    private fun buildDeviceModel(): String {
        val mfg = (Build.MANUFACTURER ?: "").trim()
        val model = (Build.MODEL ?: "").trim()
        val raw = when {
            mfg.isEmpty() -> model
            model.startsWith(mfg, ignoreCase = true) -> model
            else -> "$mfg $model"
        }
        return OxTelemetrySanitizer.sanitizeDeviceModel(raw)
    }

    private fun debug(cfg: OxTelemetryConfig, msg: String) {
        if (cfg.debugLog) {
            runCatching { Log.d(TAG, msg) }
        }
    }
}
