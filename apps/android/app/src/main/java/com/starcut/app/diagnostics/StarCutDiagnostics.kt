package com.starcut.app.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Debug
import com.starcut.app.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Privacy-first crash, system-exit, and operational failure diagnostics for StarCut.
 *
 * Strictly uploads ONLY sanitized metadata (version, API level, stage, errorCode,
 * `com.starcut.app.*` stack class/method/line, memoryMb, and fixed-pattern breadcrumbs).
 * Never stores or uploads file paths, photo URIs, filenames, or image content.
 */
@Serializable
internal data class StarDiagnosticEvent(
    val schemaVersion: Int = 1,
    val eventId: String,
    val appVersion: String,
    val appVersionCode: Int,
    val apiLevel: Int,
    val stage: String,
    val errorCode: String,
    val durationMs: Long? = null,
    val stack: List<String> = emptyList(),
    val technicalCode: Int? = null,
    val exceptionType: String? = null,
    val exitReason: String? = null,
    val memoryMb: Int? = null,
    val breadcrumbs: List<String>? = null,
    val automatic: Boolean? = null
)

@Serializable
internal data class StoredStarDiagnostic(
    val event: StarDiagnosticEvent,
    val createdAtMs: Long,
    val summary: String,
    val uploaded: Boolean = false
)

internal enum class DiagConsentState {
    UNSET,
    AUTO_UPLOAD,
    LOCAL_ONLY
}

object StarCutDiagnostics {
    private val ENDPOINT: String
        get() = BuildConfig.STARCUT_DIAGNOSTICS_ENDPOINT.trim()

    val isRemoteUploadConfigured: Boolean
        get() = ENDPOINT.startsWith("https://", ignoreCase = true)

    private const val PREFS = "starcut_diagnostics_prefs"
    private const val KEY_CONSENT = "consent"
    private const val KEY_LAST_EXIT_TS = "last_exit_ts"
    private const val STORE_DIR = "starcut_diag"
    private const val MAX_STORED = 24
    private const val MAX_BREADCRUMBS = 16
    private const val MAX_STACK_FRAMES = 12

    private val BREADCRUMB_RE = Regex("^[A-Za-z0-9_.:-]{1,64}$")
    private val FRAME_RE = Regex("^com\\.starcut\\.app\\.[A-Za-z_\$][A-Za-z0-9_$.]{0,180}\\.[A-Za-z_\$][A-Za-z0-9_\$]{0,79}:[0-9]{1,7}$")
    private val EXC_RE = Regex("^[A-Za-z][A-Za-z0-9_.$]{0,120}$")

    internal val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val flushMutex = Mutex()
    private val installed = AtomicBoolean(false)
    private val breadcrumbLock = Any()
    private val breadcrumbs = ArrayDeque<String>(MAX_BREADCRUMBS)

    fun install(context: Context) {
        val app = context.applicationContext
        if (!installed.compareAndSet(false, true)) return
        breadcrumb("app:starcut")
        breadcrumb("app:start")

        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val code = if (isOom(throwable)) "OUT_OF_MEMORY" else "UNCAUGHT_EXCEPTION"
                val event = buildEvent(
                    stage = "APP_CRASH",
                    errorCode = code,
                    throwable = throwable,
                    durationMs = null,
                    automatic = getConsent(app) == DiagConsentState.AUTO_UPLOAD
                )
                saveSync(app, StoredStarDiagnostic(event, System.currentTimeMillis(), "应用闪退 (${shortType(throwable)})"))
            } catch (_: Throwable) {
            } finally {
                previous?.uncaughtException(thread, throwable)
            }
        }

        ioScope.launch {
            captureRecentSystemExits(app)
            if (getConsent(app) == DiagConsentState.AUTO_UPLOAD) {
                flushPending(app)
            }
        }
    }

    fun breadcrumb(token: String) {
        val clean = token.trim()
        if (!BREADCRUMB_RE.matches(clean)) return
        synchronized(breadcrumbLock) {
            if (breadcrumbs.lastOrNull() == clean) return
            while (breadcrumbs.size >= MAX_BREADCRUMBS) breadcrumbs.removeFirst()
            breadcrumbs.addLast(clean)
        }
    }

    internal fun getConsent(context: Context): DiagConsentState {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_CONSENT, null)
        return when (raw) {
            "AUTO" -> DiagConsentState.AUTO_UPLOAD
            "LOCAL" -> DiagConsentState.LOCAL_ONLY
            else -> DiagConsentState.UNSET
        }
    }

    internal fun setConsent(context: Context, state: DiagConsentState) {
        val v = when (state) {
            DiagConsentState.AUTO_UPLOAD -> "AUTO"
            DiagConsentState.LOCAL_ONLY -> "LOCAL"
            DiagConsentState.UNSET -> null
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_CONSENT, v).apply()
        if (state == DiagConsentState.AUTO_UPLOAD) {
            ioScope.launch { flushPending(context.applicationContext) }
        }
    }

    fun recordFailure(
        context: Context,
        stage: String,
        errorCode: String,
        summary: String,
        throwable: Throwable? = null,
        durationMs: Long? = null,
        extraBreadcrumb: String? = null,
        technicalCode: Int? = null
    ) {
        val app = context.applicationContext
        if (!extraBreadcrumb.isNullOrBlank()) breadcrumb(extraBreadcrumb)
        val auto = getConsent(app) == DiagConsentState.AUTO_UPLOAD
        val event = buildEvent(
            stage = stage,
            errorCode = errorCode,
            throwable = throwable,
            durationMs = durationMs?.coerceIn(0L, 86_400_000L),
            technicalCode = technicalCode,
            automatic = auto
        )
        ioScope.launch {
            saveSync(app, StoredStarDiagnostic(event, System.currentTimeMillis(), summary.take(80)))
            if (auto) flushPending(app)
        }
    }

    internal fun listStored(context: Context): List<StoredStarDiagnostic> {
        val dir = File(context.filesDir, STORE_DIR)
        if (!dir.exists()) return emptyList()
        return dir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".json") }
            ?.sortedByDescending { it.name }
            ?.mapNotNull { f ->
                runCatching { json.decodeFromString(StoredStarDiagnostic.serializer(), f.readText()) }.getOrNull()
            }
            ?: emptyList()
    }

    internal fun pendingCount(context: Context): Int = listStored(context).count { !it.uploaded }

    internal suspend fun flushPending(context: Context): Pair<Int, Int> = flushMutex.withLock {
        withContext(Dispatchers.IO) {
            val dir = File(context.filesDir, STORE_DIR)
            if (!dir.exists()) return@withContext 0 to 0
            var uploaded = 0
            var failed = 0
            val files = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".json") }?.sortedBy { it.name } ?: emptyList()
            for (file in files) {
                val record = runCatching {
                    json.decodeFromString(StoredStarDiagnostic.serializer(), file.readText())
                }.getOrNull() ?: continue
                if (record.uploaded) continue
                val ok = postEvent(record.event)
                if (ok) {
                    uploaded++
                    runCatching {
                        val updated = record.copy(uploaded = true)
                        file.writeText(json.encodeToString(StoredStarDiagnostic.serializer(), updated))
                    }
                } else {
                    failed++
                }
            }
            uploaded to failed
        }
    }

    internal fun clearStored(context: Context) {
        val dir = File(context.filesDir, STORE_DIR)
        dir.listFiles()?.forEach { it.delete() }
    }

    internal fun buildSanitizedEventForTest(
        stage: String,
        errorCode: String,
        stackFrames: List<String>,
        breadcrumbsList: List<String>,
        exceptionType: String? = null
    ): StarDiagnosticEvent {
        val validStack = stackFrames.filter { FRAME_RE.matches(it) }.take(MAX_STACK_FRAMES)
        val validCrumbs = (listOf("app:starcut") + breadcrumbsList)
            .distinct()
            .filter { BREADCRUMB_RE.matches(it) }
            .takeLast(MAX_BREADCRUMBS)
        return StarDiagnosticEvent(
            schemaVersion = 1,
            eventId = UUID.randomUUID().toString().lowercase(),
            appVersion = "0.1.2",
            appVersionCode = 3,
            apiLevel = 35,
            stage = stage,
            errorCode = errorCode,
            durationMs = null,
            stack = validStack,
            exceptionType = exceptionType?.takeIf { EXC_RE.matches(it) },
            memoryMb = 128,
            breadcrumbs = validCrumbs,
            automatic = true
        )
    }

    private fun buildEvent(
        stage: String,
        errorCode: String,
        throwable: Throwable?,
        durationMs: Long?,
        exitReason: String? = null,
        memoryMbOverride: Int? = null,
        technicalCode: Int? = null,
        automatic: Boolean
    ): StarDiagnosticEvent {
        val stack = extractSanitizedStack(throwable)
        val crumbs = synchronized(breadcrumbLock) {
            val copy = breadcrumbs.toMutableList()
            if ("app:starcut" !in copy) copy.add(0, "app:starcut")
            copy.takeLast(MAX_BREADCRUMBS)
        }
        val excType = throwable?.javaClass?.name?.takeIf { EXC_RE.matches(it) }
        return StarDiagnosticEvent(
            schemaVersion = 1,
            eventId = UUID.randomUUID().toString().lowercase(),
            appVersion = BuildConfig.VERSION_NAME.takeIf { Regex("^\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}$").matches(it) } ?: "0.1.3",
            appVersionCode = BuildConfig.VERSION_CODE.coerceAtLeast(1),
            apiLevel = Build.VERSION.SDK_INT.coerceIn(1, 100),
            stage = stage,
            errorCode = errorCode,
            durationMs = durationMs,
            stack = stack,
            technicalCode = technicalCode,
            exceptionType = excType,
            exitReason = exitReason,
            memoryMb = memoryMbOverride ?: currentMemoryMb(),
            breadcrumbs = crumbs,
            automatic = automatic
        )
    }

    private fun extractSanitizedStack(throwable: Throwable?): List<String> {
        if (throwable == null) return emptyList()
        val frames = ArrayList<String>(MAX_STACK_FRAMES)
        var cur: Throwable? = throwable
        var depth = 0
        while (cur != null && depth++ < 6 && frames.size < MAX_STACK_FRAMES) {
            for (el in cur.stackTrace) {
                if (frames.size >= MAX_STACK_FRAMES) break
                val line = el.lineNumber.coerceAtLeast(0)
                val formatted = "${el.className}.${el.methodName}:$line"
                if (FRAME_RE.matches(formatted) && formatted !in frames) {
                    frames += formatted
                }
            }
            cur = cur.cause
        }
        return frames
    }

    private fun saveSync(context: Context, record: StoredStarDiagnostic) {
        val dir = File(context.filesDir, STORE_DIR).apply { mkdirs() }
        val target = File(dir, "${record.createdAtMs}_${record.event.eventId.take(8)}.json")
        target.writeText(json.encodeToString(StoredStarDiagnostic.serializer(), record))
        val all = dir.listFiles()?.filter { it.isFile }?.sortedByDescending { it.name } ?: return
        if (all.size > MAX_STORED) {
            all.drop(MAX_STORED).forEach { it.delete() }
        }
    }

    private fun captureRecentSystemExits(context: Context) {
        try {
            val am = context.getSystemService(ActivityManager::class.java) ?: return
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val lastTs = prefs.getLong(KEY_LAST_EXIT_TS, 0L)
            val exits = am.getHistoricalProcessExitReasons(context.packageName, 0, 5)
            var newestTs = lastTs
            val auto = getConsent(context) == DiagConsentState.AUTO_UPLOAD
            for (info in exits) {
                if (info.timestamp <= lastTs) continue
                if (info.timestamp > newestTs) newestTs = info.timestamp
                val mapped = mapExitReason(info.reason) ?: continue
                val memMb = (maxOf(info.pss, info.rss) / 1024L).toInt().coerceIn(0, 65536).takeIf { it > 0 }
                val event = buildEvent(
                    stage = "APP_EXIT",
                    errorCode = mapped.first,
                    throwable = null,
                    durationMs = null,
                    exitReason = mapped.second,
                    memoryMbOverride = memMb,
                    automatic = auto
                )
                saveSync(context, StoredStarDiagnostic(event, info.timestamp, mapped.third))
            }
            if (newestTs > lastTs) {
                prefs.edit().putLong(KEY_LAST_EXIT_TS, newestTs).apply()
            }
        } catch (_: Throwable) {
        }
    }

    private fun mapExitReason(reason: Int): Triple<String, String, String>? = when (reason) {
        ApplicationExitInfo.REASON_LOW_MEMORY -> Triple("LOW_MEMORY_KILL", "LOW_MEMORY", "系统内存不足强杀")
        ApplicationExitInfo.REASON_CRASH_NATIVE -> Triple("NATIVE_CRASH", "CRASH_NATIVE", "原生层崩溃")
        ApplicationExitInfo.REASON_ANR -> Triple("ANR", "ANR", "应用无响应 (ANR)")
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> Triple("PROCESS_EXIT", "EXCESSIVE_RESOURCE_USAGE", "系统资源超限终止")
        else -> null
    }

    private fun postEvent(event: StarDiagnosticEvent): Boolean {
        val targetEndpoint = ENDPOINT
        if (!targetEndpoint.startsWith("https://", ignoreCase = true)) return false
        var conn: HttpURLConnection? = null
        return try {
            val payload = json.encodeToString(StarDiagnosticEvent.serializer(), event).toByteArray(Charsets.UTF_8)
            conn = (URL(targetEndpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10_000
                readTimeout = 10_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
            }
            conn.outputStream.use { it.write(payload) }
            val code = conn.responseCode
            code in 200..299
        } catch (_: Throwable) {
            false
        } finally {
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
    }

    private fun isOom(error: Throwable?): Boolean {
        var cur = error
        var depth = 0
        while (cur != null && depth++ < 10) {
            if (cur is OutOfMemoryError) return true
            cur = cur.cause
        }
        return false
    }

    private fun shortType(error: Throwable): String =
        error.javaClass.simpleName.ifBlank { "Error" }

    private fun currentMemoryMb(): Int? = try {
        val rt = Runtime.getRuntime()
        val jvm = (rt.totalMemory() - rt.freeMemory()).coerceAtLeast(0L)
        val nat = Debug.getNativeHeapAllocatedSize().coerceAtLeast(0L)
        ((jvm + nat) / (1024L * 1024L)).toInt().coerceIn(0, 65536)
    } catch (_: Throwable) {
        null
    }
}
