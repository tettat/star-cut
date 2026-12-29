package com.starcut.app

import android.app.Application
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.oxtelemetry.sdk.OxTelemetry
import com.starcut.app.diagnostics.StarCutDiagnostics
import com.starcut.app.engine.FrameLumaMetrics
import com.starcut.app.engine.MediaStoreExporter
import com.starcut.app.engine.PreprocessColorEngine
import com.starcut.app.engine.RawImageDecoder
import com.starcut.app.engine.StarAnomalyDetector
import com.starcut.app.engine.StarStackOrchestrator
import com.starcut.app.engine.StarStackSession
import com.starcut.app.engine.TempFrameCache
import com.starcut.app.model.CometDirection
import com.starcut.app.model.ForegroundMode
import com.starcut.app.model.OutputFormat
import com.starcut.app.model.PreprocessAdjustments
import com.starcut.app.model.ScalePreset
import com.starcut.app.model.StackConfig
import com.starcut.app.model.StackMode
import com.starcut.app.model.StackResult
import com.starcut.app.model.StarFrame
import com.starcut.app.model.TargetDimensions
import com.starcut.app.model.TempCacheFormat
import com.starcut.app.model.resolveTargetDimensions
import com.starcut.app.picker.DevicePhotoMediaRow
import com.starcut.app.picker.devicePhotoContentUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class WorkspaceTab(val label: String) {
    FRAMES("序列"),
    PREPROCESS("预处理"),
    STACK("合成")
}

internal class StarCutViewModel(application: Application) : AndroidViewModel(application) {
    private val syntheticIdGen = AtomicLong(-1L)

    var lightFrames by mutableStateOf<List<StarFrame>>(emptyList())
        private set
    var darkFrames by mutableStateOf<List<StarFrame>>(emptyList())
        private set
    var foregroundFrame by mutableStateOf<StarFrame?>(null)
        private set

    private val prefs = application.getSharedPreferences("starcut_prefs", Context.MODE_PRIVATE)

    var selectedSampleFrameId by mutableStateOf<Long?>(null)
        private set
    var activeTab by mutableStateOf(WorkspaceTab.FRAMES)
        private set
    var config by mutableStateOf(loadSavedConfig(prefs))
        private set

    var sourceDimensions by mutableStateOf<TargetDimensions?>(null)
        private set

    var scanningAnomalies by mutableStateOf(false)
        private set
    var anomalyScanDoneCount by mutableStateOf(0)
        private set

    // Sample preview bitmaps for live pre-processing feedback + fast sampled star-trail preview
    var sampleOriginalBitmap by mutableStateOf<Bitmap?>(null)
        private set
    var sampleAdjustedBitmap by mutableStateOf<Bitmap?>(null)
        private set
    var previewLoading by mutableStateOf(false)
        private set
    var quickStackPreviewBitmap by mutableStateOf<Bitmap?>(null)
        private set
    var quickStackPreviewLoading by mutableStateOf(false)
        private set
    var quickStackPreviewStale by mutableStateOf(false)
        private set

    var activeResult by mutableStateOf<StackResult?>(null)
        private set
    var savingGallery by mutableStateOf(false)
        private set
    var savingVideo by mutableStateOf(false)
        private set
    var toastMessage by mutableStateOf<String?>(null)
        private set
    var failureDialogMessage by mutableStateOf<String?>(null)
        private set

    private var anomalyJob: Job? = null
    private var sampleLoadJob: Job? = null
    private var sampleAdjustJob: Job? = null
    private var quickPreviewJob: Job? = null
    private var baseSamplePixels: IntArray? = null
    private var baseSampleWidth: Int = 0
    private var baseSampleHeight: Int = 0
    private var loadedSampleUri: String? = null

    val sessionState = StarStackSession.state

    val activeLightCount: Int
        get() = lightFrames.count { !it.excluded }

    val anomalyFrames: List<StarFrame>
        get() = lightFrames.filter { it.anomalyFlag && !it.excluded }

    val selectedSampleFrame: StarFrame?
        get() = lightFrames.firstOrNull { it.id == selectedSampleFrameId } ?: lightFrames.firstOrNull()

    val hasRawFrames: Boolean
        get() = lightFrames.any { !it.excluded && RawImageDecoder.isRawExtension(it.displayName) }

    val resolvedOutputDimensions: TargetDimensions?
        get() = sourceDimensions?.let { src ->
            resolveTargetDimensions(src.width, src.height, config.scalePreset, config.customMaxEdge)
        }

    init {
        viewModelScope.launch {
            StarStackSession.state.collect { st ->
                when (st) {
                    is StarStackSession.State.Completed -> {
                        activeResult = st.result
                    }
                    is StarStackSession.State.Failed -> {
                        failureDialogMessage = st.message
                        StarStackSession.resetToIdle()
                    }
                    is StarStackSession.State.Cancelled -> {
                        toastMessage = "已取消合成并清理临时缓存"
                    }
                    else -> Unit
                }
            }
        }
    }

    fun consumeToast() {
        toastMessage = null
    }

    fun dismissFailureDialog() {
        failureDialogMessage = null
    }

    fun selectTab(tab: WorkspaceTab) {
        activeTab = tab
    }

    fun importLightRows(rows: List<DevicePhotoMediaRow>, append: Boolean, filterActive: Boolean = false) {
        val incoming = rows.map { row ->
            StarFrame(
                id = row.id,
                uriString = devicePhotoContentUri(row.id).toString(),
                displayName = row.displayName,
                width = row.width,
                height = row.height,
                sizeBytes = row.sizeBytes,
                dateTakenMs = row.dateTakenMs,
                dateModifiedSec = row.dateModifiedSec
            )
        }
        applyLightFrames(incoming, append, filterActive = filterActive)
    }

    fun importLightUris(uris: List<Uri>, append: Boolean) {
        if (uris.isEmpty()) return
        takePersistableReadGrants(uris)
        viewModelScope.launch(Dispatchers.IO) {
            val frames = uris.map { uri ->
                val meta = readDocumentDisplayMeta(uri)
                StarFrame(
                    id = syntheticIdGen.getAndDecrement(),
                    uriString = uri.toString(),
                    displayName = meta.first,
                    sizeBytes = meta.second
                )
            }
            withContext(Dispatchers.Main) {
                applyLightFrames(frames, append, filterActive = false)
            }
        }
    }

    fun importDarkUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        takePersistableReadGrants(uris)
        viewModelScope.launch(Dispatchers.IO) {
            val frames = uris.map { uri ->
                val meta = readDocumentDisplayMeta(uri)
                StarFrame(
                    id = syntheticIdGen.getAndDecrement(),
                    uriString = uri.toString(),
                    displayName = meta.first,
                    sizeBytes = meta.second
                )
            }
            withContext(Dispatchers.Main) {
                darkFrames = frames
                config = config.copy(darkFrameSubtraction = true)
                val rawCount = frames.count { RawImageDecoder.isRawExtension(it.displayName) }
                OxTelemetry.track(
                    "import_batch",
                    mapOf(
                        "photo_count" to frames.size,
                        "raw_count" to rawCount,
                        "filter_active" to false,
                        "role" to "dark",
                    )
                )
                toastMessage = "已导入 ${frames.size} 张暗场降噪片"
            }
        }
    }

    fun setCleanForegroundUri(uri: Uri) {
        takePersistableReadGrants(listOf(uri))
        viewModelScope.launch(Dispatchers.IO) {
            val meta = readDocumentDisplayMeta(uri)
            val frame = StarFrame(
                id = syntheticIdGen.getAndDecrement(),
                uriString = uri.toString(),
                displayName = meta.first,
                sizeBytes = meta.second
            )
            withContext(Dispatchers.Main) {
                foregroundFrame = frame
                config = config.copy(foregroundMode = ForegroundMode.CLEAN_FRAME)
                persistConfig(prefs, config)
                if (quickStackPreviewBitmap != null) quickStackPreviewStale = true
                toastMessage = "已设定干净地景底图"
            }
        }
    }

    private fun takePersistableReadGrants(uris: List<Uri>) {
        val resolver = getApplication<Application>().contentResolver
        for (uri in uris) {
            runCatching {
                resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }

    private fun applyLightFrames(incoming: List<StarFrame>, append: Boolean, filterActive: Boolean = false) {
        if (incoming.isNotEmpty()) {
            val rawCount = incoming.count { RawImageDecoder.isRawExtension(it.displayName) }
            OxTelemetry.track(
                "import_batch",
                mapOf(
                    "photo_count" to incoming.size,
                    "raw_count" to rawCount,
                    "filter_active" to filterActive,
                    "role" to if (append) "light_append" else "light",
                )
            )
        }
        val existingByUri = if (append) lightFrames.associateBy { it.uriString } else emptyMap()
        val merged = LinkedHashMap<String, StarFrame>()
        if (append) {
            lightFrames.forEach { merged[it.uriString] = it }
        }
        incoming.forEach { frame ->
            if (frame.uriString !in existingByUri) {
                merged[frame.uriString] = frame
            }
        }
        // Sort chronologically (EXIF dateTaken -> dateModified -> filename) so comet & timelapse flow smoothly
        val sorted = merged.values.sortedWith(
            compareBy<StarFrame> { it.sortTimeMs.takeIf { t -> t > 0L } ?: Long.MAX_VALUE }
                .thenBy { it.displayName }
                .thenBy { it.id }
        )
        lightFrames = sorted
        if (selectedSampleFrameId == null || sorted.none { it.id == selectedSampleFrameId }) {
            selectedSampleFrameId = sorted.firstOrNull()?.id
        }
        resolveSourceDimensionsAsync(sorted)
        loadSelectedSampleBitmap()
        runAnomalyScanAsync(sorted)
    }

    fun importDarkRows(rows: List<DevicePhotoMediaRow>, filterActive: Boolean = false) {
        darkFrames = rows.map { row ->
            StarFrame(
                id = row.id,
                uriString = devicePhotoContentUri(row.id).toString(),
                displayName = row.displayName,
                width = row.width,
                height = row.height,
                sizeBytes = row.sizeBytes,
                dateTakenMs = row.dateTakenMs,
                dateModifiedSec = row.dateModifiedSec
            )
        }
        if (darkFrames.isNotEmpty()) {
            val rawCount = darkFrames.count { RawImageDecoder.isRawExtension(it.displayName) }
            OxTelemetry.track(
                "import_batch",
                mapOf(
                    "photo_count" to darkFrames.size,
                    "raw_count" to rawCount,
                    "filter_active" to filterActive,
                    "role" to "dark",
                )
            )
            config = config.copy(darkFrameSubtraction = true)
            toastMessage = "已导入 ${darkFrames.size} 张暗场降噪片"
        }
    }

    fun clearDarkFrames() {
        darkFrames = emptyList()
    }

    fun setCleanForegroundRow(row: DevicePhotoMediaRow) {
        foregroundFrame = StarFrame(
            id = row.id,
            uriString = devicePhotoContentUri(row.id).toString(),
            displayName = row.displayName,
            width = row.width,
            height = row.height,
            sizeBytes = row.sizeBytes,
            dateTakenMs = row.dateTakenMs,
            dateModifiedSec = row.dateModifiedSec
        )
        config = config.copy(foregroundMode = ForegroundMode.CLEAN_FRAME)
        toastMessage = "已设定干净地景底图"
    }

    fun setCleanForegroundFromLightFrame(frame: StarFrame) {
        foregroundFrame = frame
        config = config.copy(foregroundMode = ForegroundMode.CLEAN_FRAME)
        toastMessage = "已将 #${lightFrames.indexOfFirst { it.id == frame.id } + 1} 设为干净地景底图"
    }

    fun clearForegroundFrame() {
        foregroundFrame = null
        if (config.foregroundMode == ForegroundMode.CLEAN_FRAME) {
            config = config.copy(foregroundMode = ForegroundMode.NONE)
        }
    }

    fun selectSampleFrame(frameId: Long) {
        quickStackPreviewBitmap = null
        quickStackPreviewStale = false
        if (selectedSampleFrameId == frameId) return
        selectedSampleFrameId = frameId
        loadSelectedSampleBitmap()
    }

    fun toggleFrameExcluded(frameId: Long) {
        lightFrames = lightFrames.map {
            if (it.id == frameId) it.copy(excluded = !it.excluded) else it
        }
        if (quickStackPreviewBitmap != null) quickStackPreviewStale = true
    }

    fun jumpToNextAnomaly() {
        val list = anomalyFrames
        if (list.isEmpty()) return
        val curIdx = list.indexOfFirst { it.id == selectedSampleFrameId }
        val next = list[(curIdx + 1) % list.size]
        quickStackPreviewBitmap = null
        selectSampleFrame(next.id)
    }

    fun generateQuickStackPreview() {
        if (activeLightCount < 2) {
            toastMessage = "至少需要 2 张有效原片才能预览"
            return
        }
        quickPreviewJob?.cancel()
        quickStackPreviewLoading = true
        val framesSnap = lightFrames
        val fgSnap = foregroundFrame
        val cfgSnap = config
        quickPreviewJob = viewModelScope.launch {
            try {
                val bmp = withContext(Dispatchers.Default) {
                    StarStackOrchestrator.renderQuickPreview(
                        context = getApplication(),
                        lightFrames = framesSnap,
                        foregroundFrame = fgSnap,
                        config = cfgSnap
                    )
                }
                quickStackPreviewBitmap = bmp
                quickStackPreviewStale = false
                if (bmp == null) toastMessage = "无法生成快速预览"
            } catch (_: CancellationException) {
            } catch (t: Throwable) {
                OxTelemetry.recordError(
                    errorCode = if (t is OutOfMemoryError) "OUT_OF_MEMORY" else "QUICK_PREVIEW_FAILED",
                    throwable = t,
                    stage = "quick_preview"
                )
                toastMessage = "生成快速预览失败"
            } finally {
                quickStackPreviewLoading = false
            }
        }
    }

    fun clearQuickStackPreview() {
        quickPreviewJob?.cancel()
        quickStackPreviewBitmap = null
        quickStackPreviewLoading = false
        quickStackPreviewStale = false
    }

    fun excludeAllAnomalies() {
        val count = anomalyFrames.size
        if (count == 0) return
        lightFrames = lightFrames.map {
            if (it.anomalyFlag) it.copy(excluded = true) else it
        }
        if (quickStackPreviewBitmap != null) quickStackPreviewStale = true
        OxTelemetry.track("mad_culled", mapOf("culled_count" to count))
        toastMessage = "已一键剔除 $count 张异常亮斑帧"
    }

    fun restoreAllExcluded() {
        lightFrames = lightFrames.map { if (it.excluded) it.copy(excluded = false) else it }
        if (quickStackPreviewBitmap != null) quickStackPreviewStale = true
        toastMessage = "已恢复全部原片"
    }

    fun clearWorkspace() {
        anomalyJob?.cancel()
        dimsResolveJob?.cancel()
        sampleLoadJob?.cancel()
        sampleAdjustJob?.cancel()
        quickPreviewJob?.cancel()
        lightFrames = emptyList()
        darkFrames = emptyList()
        foregroundFrame = null
        selectedSampleFrameId = null
        sourceDimensions = null
        sampleOriginalBitmap = null
        sampleAdjustedBitmap = null
        quickStackPreviewBitmap = null
        quickStackPreviewLoading = false
        quickStackPreviewStale = false
        baseSamplePixels = null
        loadedSampleUri = null
        activeResult = null
        StarStackSession.resetToIdle()
    }

    fun updateConfig(transform: (StackConfig) -> StackConfig) {
        val oldPreprocess = config.preprocess
        config = transform(config)
        persistConfig(prefs, config)
        if (config.preprocess != oldPreprocess) {
            // Switch back to live-adjusted sample preview so user immediately sees slider changes
            quickStackPreviewBitmap = null
            quickStackPreviewStale = false
            recomputeSamplePreviewAsync(config.preprocess)
        } else if (quickStackPreviewBitmap != null) {
            quickStackPreviewStale = true
        }
    }

    fun updatePreprocess(transform: (PreprocessAdjustments) -> PreprocessAdjustments) {
        updateConfig { it.copy(preprocess = transform(it.preprocess)) }
    }

    fun startStacking() {
        if (StarStackSession.state.value is StarStackSession.State.Running) return
        if (activeLightCount < 2) {
            toastMessage = "至少需要保留 2 张有效星轨原片才能合成"
            return
        }
        activeResult = null
        StarStackSession.start(
            context = getApplication(),
            request = StarStackSession.Request(
                lightFrames = lightFrames,
                darkFrames = darkFrames,
                foregroundFrame = foregroundFrame,
                config = config
            )
        )
    }

    fun cancelStacking() {
        StarStackSession.cancel()
    }

    fun dismissResultToWorkspace() {
        activeResult = null
        StarStackSession.resetToIdle()
    }

    fun saveResultImageToGallery() {
        val res = activeResult ?: return
        if (savingGallery || res.savedGalleryUri != null) return
        savingGallery = true
        viewModelScope.launch {
            try {
                val savedUri = withContext(Dispatchers.IO) {
                    MediaStoreExporter.saveImageToGallery(
                        context = getApplication(),
                        sourceImageFile = File(res.resultImagePath),
                        format = res.outputFormat,
                        referenceSourceUri = res.firstFrameUri
                    )
                }
                activeResult = activeResult?.takeIf { it.jobId == res.jobId }
                    ?.copy(savedGalleryUri = savedUri.toString())
                OxTelemetry.track(
                    "result_saved",
                    mapOf(
                        "has_timelapse" to (res.timelapseVideoPath != null),
                        "media_type" to "image",
                        "format" to res.outputFormat.name.lowercase(Locale.US),
                    )
                )
                toastMessage = "已保存到相册 Pictures/StarCut"
            } catch (e: Throwable) {
                val errCode = if (e is SecurityException) "ACCESS_DENIED" else "MEDIASTORE_SAVE_IMAGE_FAILED"
                StarCutDiagnostics.recordFailure(
                    context = getApplication(),
                    stage = "STARCUT_EXPORT",
                    errorCode = if (e is SecurityException) "ACCESS_DENIED" else "IO_FAILURE",
                    summary = "保存成片失败 (${e.javaClass.simpleName})",
                    throwable = e,
                    extraBreadcrumb = "save:img_fail"
                )
                OxTelemetry.recordError(
                    errorCode = errCode,
                    throwable = e,
                    stage = "mediastore_save",
                    props = mapOf("media_type" to "image")
                )
                toastMessage = "保存失败：${e.message ?: "请检查存储权限"}"
            } finally {
                savingGallery = false
            }
        }
    }

    fun saveTimelapseToGallery() {
        val res = activeResult ?: return
        val path = res.timelapseVideoPath ?: return
        if (savingVideo || res.savedVideoUri != null) return
        savingVideo = true
        viewModelScope.launch {
            try {
                val savedUri = withContext(Dispatchers.IO) {
                    MediaStoreExporter.saveVideoToGallery(getApplication(), File(path))
                }
                activeResult = activeResult?.takeIf { it.jobId == res.jobId }
                    ?.copy(savedVideoUri = savedUri.toString())
                OxTelemetry.track(
                    "result_saved",
                    mapOf(
                        "has_timelapse" to true,
                        "media_type" to "video",
                    )
                )
                toastMessage = "延时视频已保存到 Movies/StarCut"
            } catch (e: Throwable) {
                val errCode = if (e is SecurityException) "ACCESS_DENIED" else "MEDIASTORE_SAVE_VIDEO_FAILED"
                StarCutDiagnostics.recordFailure(
                    context = getApplication(),
                    stage = "STARCUT_EXPORT",
                    errorCode = if (e is SecurityException) "ACCESS_DENIED" else "VIDEO_EXPORT",
                    summary = "保存延时视频失败 (${e.javaClass.simpleName})",
                    throwable = e,
                    extraBreadcrumb = "save:vid_fail"
                )
                OxTelemetry.recordError(
                    errorCode = errCode,
                    throwable = e,
                    stage = "mediastore_save",
                    props = mapOf("media_type" to "video")
                )
                toastMessage = "保存视频失败：${e.message ?: "请重试"}"
            } finally {
                savingVideo = false
            }
        }
    }

    fun buildShareIntent(filePath: String, mimeType: String): Intent? {
        return try {
            val app = getApplication<Application>()
            val file = File(filePath)
            if (!file.exists()) {
                toastMessage = "临时成片文件已失效，请重新合成"
                return null
            }
            val contentUri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", file)
            Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, contentUri)
                clipData = ClipData.newRawUri(null, contentUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } catch (_: Throwable) {
            toastMessage = "分享准备失败，请先保存到相册"
            null
        }
    }

    private var dimsResolveJob: Job? = null

    private fun resolveSourceDimensionsAsync(frames: List<StarFrame>) {
        dimsResolveJob?.cancel()
        if (frames.isEmpty()) {
            sourceDimensions = null
            return
        }
        val candidates = frames.filterNot { it.excluded }.ifEmpty { frames }.take(6)
        dimsResolveJob = viewModelScope.launch(Dispatchers.IO) {
            val resolver = getApplication<Application>().contentResolver
            var probed: TargetDimensions? = null
            for (frame in candidates) {
                probed = try {
                    TempFrameCache.readOrientedDimensions(resolver, Uri.parse(frame.uriString), frame.displayName)
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Throwable) {
                    null
                }
                if (probed != null) break
            }
            val fallback = candidates.firstOrNull { !RawImageDecoder.isRawExtension(it.displayName) && it.width > 0 && it.height > 0 }
                ?.let { TargetDimensions(it.width, it.height) }
            withContext(Dispatchers.Main) {
                sourceDimensions = probed ?: fallback
            }
        }
    }

    private fun runAnomalyScanAsync(frames: List<StarFrame>) {
        anomalyJob?.cancel()
        if (frames.size < 4) {
            scanningAnomalies = false
            return
        }
        scanningAnomalies = true
        anomalyScanDoneCount = 0
        val resolver = getApplication<Application>().contentResolver
        val scanStartMs = SystemClock.elapsedRealtime()
        anomalyJob = viewModelScope.launch {
            try {
                val metrics = LinkedHashMap<Long, FrameLumaMetrics>(frames.size)
                withContext(Dispatchers.IO) {
                    frames.forEachIndexed { idx, frame ->
                        val m = try {
                            StarAnomalyDetector.analyzeFrameThumbnail(resolver, Uri.parse(frame.uriString))
                        } catch (c: CancellationException) {
                            throw c
                        } catch (_: Throwable) {
                            null
                        }
                        if (m != null) metrics[frame.id] = m
                        if ((idx + 1) % 8 == 0 || idx == frames.lastIndex) {
                            withContext(Dispatchers.Main) { anomalyScanDoneCount = idx + 1 }
                        }
                    }
                }
                val classified = StarAnomalyDetector.classifySequence(lightFrames, metrics)
                lightFrames = classified
                val elapsedMs = (SystemClock.elapsedRealtime() - scanStartMs).coerceAtLeast(0L)
                val anomaliesFound = classified.count { it.anomalyFlag }
                OxTelemetry.recordPerf(
                    opName = "mad_anomaly_scan",
                    durationMs = elapsedMs,
                    success = true,
                    props = mapOf(
                        "frame_count" to frames.size,
                        "anomalies_found" to anomaliesFound,
                    )
                )
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                val elapsedMs = (SystemClock.elapsedRealtime() - scanStartMs).coerceAtLeast(0L)
                OxTelemetry.recordPerf(
                    opName = "mad_anomaly_scan",
                    durationMs = elapsedMs,
                    success = false,
                    props = mapOf("frame_count" to frames.size)
                )
                OxTelemetry.recordError(
                    errorCode = if (t is OutOfMemoryError) "OUT_OF_MEMORY" else "MAD_ANOMALY_SCAN_FAILED",
                    throwable = t,
                    stage = "mad_anomaly_scan"
                )
            } finally {
                scanningAnomalies = false
            }
        }
    }

    private fun loadSelectedSampleBitmap() {
        val frame = selectedSampleFrame ?: return
        if (loadedSampleUri == frame.uriString && baseSamplePixels != null) {
            recomputeSamplePreviewAsync(config.preprocess)
            return
        }
        sampleLoadJob?.cancel()
        sampleAdjustJob?.cancel()
        previewLoading = true
        val uri = Uri.parse(frame.uriString)
        val resolver = getApplication<Application>().contentResolver
        sampleLoadJob = viewModelScope.launch {
            try {
                val decoded = withContext(Dispatchers.IO) {
                    val src = TempFrameCache.readOrientedDimensions(resolver, uri, frame.displayName)
                        ?: TargetDimensions(1280, 854)
                    val longEdge = max(src.width, src.height).coerceAtLeast(1)
                    val scale = min(1f, 1100f / longEdge)
                    val target = TargetDimensions(
                        ((src.width * scale).roundToInt()).coerceAtLeast(64),
                        ((src.height * scale).roundToInt()).coerceAtLeast(64)
                    )
                    TempFrameCache.decodeNormalizedBitmap(
                        resolver, uri, target, PreprocessAdjustments.IDENTITY,
                        displayName = frame.displayName
                    )
                }
                val w = decoded.width
                val h = decoded.height
                val px = IntArray(w * h)
                decoded.getPixels(px, 0, w, 0, 0, w, h)
                baseSamplePixels = px
                baseSampleWidth = w
                baseSampleHeight = h
                loadedSampleUri = frame.uriString
                sampleOriginalBitmap = decoded
                if (config.preprocess.isIdentity) {
                    sampleAdjustedBitmap = decoded
                } else {
                    recomputeSamplePreviewAsync(config.preprocess)
                }
            } catch (_: CancellationException) {
            } catch (t: Throwable) {
                OxTelemetry.recordError(
                    errorCode = if (t is OutOfMemoryError) "OUT_OF_MEMORY" else "SAMPLE_DECODE_FAILED",
                    throwable = t,
                    stage = "sample_decode",
                    props = mapOf("is_raw" to RawImageDecoder.isRawExtension(frame.displayName))
                )
                sampleOriginalBitmap = null
                sampleAdjustedBitmap = null
            } finally {
                previewLoading = false
            }
        }
    }

    private fun recomputeSamplePreviewAsync(adj: PreprocessAdjustments) {
        val base = baseSamplePixels ?: return
        val w = baseSampleWidth
        val h = baseSampleHeight
        if (w <= 0 || h <= 0) return
        sampleAdjustJob?.cancel()
        if (adj.isIdentity) {
            sampleAdjustedBitmap = sampleOriginalBitmap
            return
        }
        sampleAdjustJob = viewModelScope.launch {
            delay(28L) // Smooth slider debounce
            val rendered = withContext(Dispatchers.Default) {
                val copy = base.copyOf()
                PreprocessColorEngine.applyInPlace(copy, w, h, adj)
                Bitmap.createBitmap(copy, w, h, Bitmap.Config.ARGB_8888)
            }
            sampleAdjustedBitmap = rendered
        }
    }

    private fun readDocumentDisplayMeta(uri: Uri): Pair<String, Long> {
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "image.jpg"
        var size = 0L
        try {
            getApplication<Application>().contentResolver.query(
                uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null
            )?.use { c ->
                if (c.moveToFirst()) {
                    val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0 && !c.isNull(nameIdx)) name = c.getString(nameIdx)
                    if (sizeIdx >= 0 && !c.isNull(sizeIdx)) size = c.getLong(sizeIdx)
                }
            }
        } catch (_: Throwable) {
        }
        return name to size
    }

    companion object {
        private fun loadSavedConfig(prefs: android.content.SharedPreferences): StackConfig {
            val mode = runCatching { StackMode.valueOf(prefs.getString("mode", StackMode.LIGHTEN.name)!!) }
                .getOrDefault(StackMode.LIGHTEN)
            val cometDir = runCatching { CometDirection.valueOf(prefs.getString("cometDir", CometDirection.FORWARD.name)!!) }
                .getOrDefault(CometDirection.FORWARD)
            val scalePreset = runCatching { ScalePreset.valueOf(prefs.getString("scalePreset", ScalePreset.HALF.name)!!) }
                .getOrDefault(ScalePreset.HALF)
            val tempFmt = runCatching { TempCacheFormat.valueOf(prefs.getString("tempFmt", TempCacheFormat.JPEG_95.name)!!) }
                .getOrDefault(TempCacheFormat.JPEG_95)
            val outFmt = runCatching { OutputFormat.valueOf(prefs.getString("outFmt", OutputFormat.JPEG.name)!!) }
                .getOrDefault(OutputFormat.JPEG)
            val fgMode = runCatching { ForegroundMode.valueOf(prefs.getString("fgMode", ForegroundMode.NONE.name)!!) }
                .getOrDefault(ForegroundMode.NONE)
            return StackConfig(
                mode = mode,
                cometLength = prefs.getFloat("cometLength", 0.72f).coerceIn(0.15f, 0.96f),
                cometDirection = cometDir,
                gapFillingEnabled = prefs.getBoolean("gapFill", false),
                gapFillThreshold = prefs.getFloat("gapThreshold", 0.08f).coerceIn(0.02f, 0.35f),
                foregroundMode = if (fgMode == ForegroundMode.CLEAN_FRAME) ForegroundMode.NONE else fgMode,
                horizonPosition = prefs.getFloat("horizonPos", 0.68f).coerceIn(0.15f, 0.90f),
                horizonFeather = prefs.getFloat("horizonFeather", 0.10f).coerceIn(0.02f, 0.30f),
                scalePreset = scalePreset,
                customMaxEdge = prefs.getInt("customMaxEdge", 3000).coerceIn(512, 8192),
                tempCacheFormat = tempFmt,
                outputFormat = outFmt,
                outputJpegQuality = prefs.getInt("outputQuality", 95).coerceIn(80, 100),
                exportTimelapse = prefs.getBoolean("exportTimelapse", false),
                timelapseFps = prefs.getInt("timelapseFps", 24).coerceIn(15, 30)
            )
        }

        private fun persistConfig(prefs: android.content.SharedPreferences, c: StackConfig) {
            prefs.edit()
                .putString("mode", c.mode.name)
                .putFloat("cometLength", c.cometLength)
                .putString("cometDir", c.cometDirection.name)
                .putBoolean("gapFill", c.gapFillingEnabled)
                .putFloat("gapThreshold", c.gapFillThreshold)
                .putString("fgMode", c.foregroundMode.name)
                .putFloat("horizonPos", c.horizonPosition)
                .putFloat("horizonFeather", c.horizonFeather)
                .putString("scalePreset", c.scalePreset.name)
                .putInt("customMaxEdge", c.customMaxEdge)
                .putString("tempFmt", c.tempCacheFormat.name)
                .putString("outFmt", c.outputFormat.name)
                .putInt("outputQuality", c.outputJpegQuality)
                .putBoolean("exportTimelapse", c.exportTimelapse)
                .putInt("timelapseFps", c.timelapseFps)
                .apply()
        }
    }
}
