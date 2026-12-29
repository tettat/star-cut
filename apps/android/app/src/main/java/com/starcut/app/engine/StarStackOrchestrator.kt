package com.starcut.app.engine

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import com.oxtelemetry.sdk.OxTelemetry
import com.starcut.app.model.CometDirection
import com.starcut.app.model.ForegroundMode
import com.starcut.app.model.OutputFormat
import com.starcut.app.model.PreprocessAdjustments
import com.starcut.app.model.StackConfig
import com.starcut.app.model.StackMode
import com.starcut.app.model.StackPhase
import com.starcut.app.model.StackProgress
import com.starcut.app.model.StackResult
import com.starcut.app.model.StarFrame
import com.starcut.app.model.TargetDimensions
import com.starcut.app.model.TempCacheFormat
import com.starcut.app.model.resolveTargetDimensions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * End-to-end streaming star-trail orchestrator.
 *
 * Memory & Correctness Guarantees:
 * - Dark frames are decoded raw (`IDENTITY`) and subtracted BEFORE non-linear pre-processing.
 * - Live previews & timelapse frames downsample directly from pixel arrays (zero extra full-res Bitmaps).
 * - Accumulators, dark master, and foreground bands are released immediately after their phase finishes.
 * - Temp scaled-frame directory is ALWAYS deleted in `finally` on success, cancel, or failure.
 */
object StarStackOrchestrator {
    suspend fun execute(
        context: Context,
        lightFrames: List<StarFrame>,
        darkFrames: List<StarFrame>,
        foregroundFrame: StarFrame?,
        config: StackConfig,
        onProgress: (StackProgress) -> Unit
    ): StackResult {
        val activeFrames = lightFrames.filterNot { it.excluded }
        require(activeFrames.size >= 2) { "至少需要 2 张有效星轨原片" }

        val startedAt = SystemClock.elapsedRealtime()
        val jobId = "job_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}"
        val resolver = context.contentResolver
        val resultDir = File(TempFrameCache.resultsRoot(context), jobId).apply { mkdirs() }
        val previewFile = File(resultDir, "live_preview.jpg")
        var previewRev = 0

        fun emit(
            phase: StackPhase,
            cur: Int = 0,
            total: Int = activeFrames.size,
            overall: Float = 0f,
            detail: String = "",
            previewUpdated: Boolean = false
        ) {
            val elapsed = SystemClock.elapsedRealtime() - startedAt
            val eta = if (overall > 0.04f && overall < 0.99f) {
                ((elapsed / overall) * (1f - overall)).toLong().coerceAtLeast(0L)
            } else null
            if (previewUpdated) previewRev++
            onProgress(
                StackProgress(
                    phase = phase,
                    currentFrame = cur,
                    totalFrames = total,
                    overallProgress = overall.coerceIn(0f, 1f),
                    elapsedMs = elapsed,
                    etaMs = eta,
                    detail = detail,
                    previewFilePath = previewFile.takeIf { it.exists() }?.absolutePath,
                    previewRevision = previewRev
                )
            )
        }

        var timelapseEncoder: TimelapseEncoder? = null
        var workDirCreated = false
        var videoBitmap: Bitmap? = null
        var previewBitmap: Bitmap? = null

        try {
            coroutineContext.ensureActive()
            emit(StackPhase.PREPARING, 0, activeFrames.size, 0.01f, "解析源图分辨率与方向…")

            // Find first readable frame to anchor target dimensions (passing displayName so LibRaw handles .ARW/.DNG/etc.)
            val srcDims = activeFrames.firstNotNullOfOrNull { f ->
                TempFrameCache.readOrientedDimensions(resolver, Uri.parse(f.uriString), f.displayName)
            } ?: throw IllegalStateException("无法读取原片尺寸，请检查文件是否损坏或格式是否受支持")

            val target = resolveTargetDimensions(srcDims.width, srcDims.height, config.scalePreset, config.customMaxEdge)
            val width = target.width
            val height = target.height
            var reusableFrameBuf: IntArray? = IntArray(width * height)

            // 1. Optional Dark Master (ALWAYS decoded raw with IDENTITY before non-linear tone adjustments!)
            val useDark = config.darkFrameSubtraction && darkFrames.isNotEmpty()
            var darkMaster: IntArray? = if (useDark) {
                emit(StackPhase.DARK_MASTER, 0, darkFrames.size, 0.03f, "合成 ${darkFrames.size} 张暗场降噪主帧…")
                val builder = StarTrailStacker.Companion.DarkMasterBuilder(width, height)
                darkFrames.forEachIndexed { idx, df ->
                    coroutineContext.ensureActive()
                    try {
                        val bmp = TempFrameCache.decodeNormalizedBitmap(
                            resolver, Uri.parse(df.uriString), target, PreprocessAdjustments.IDENTITY, darkMaster = null,
                            displayName = df.displayName
                        )
                        try {
                            bmp.getPixels(reusableFrameBuf!!, 0, width, 0, 0, width, height)
                        } finally {
                            bmp.recycle()
                        }
                        builder.addDarkFrame(reusableFrameBuf!!)
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Throwable) {
                        // Skip single unreadable dark frame cleanly
                    }
                    emit(
                        StackPhase.DARK_MASTER,
                        idx + 1,
                        darkFrames.size,
                        0.03f + 0.06f * ((idx + 1).toFloat() / darkFrames.size),
                        "暗场 ${idx + 1}/${darkFrames.size}"
                    )
                }
                if (builder.count > 0) builder.build() else null
            } else null

            // Determine stacking order (Comet reverse stacks from last frame back to first)
            val isCometReverse = config.mode == StackMode.COMET && config.cometDirection == CometDirection.REVERSE
            val orderedFrames = if (isCometReverse) activeFrames.asReversed() else activeFrames

            // Pre-decode Clean Foreground Frame (with raw dark subtraction + pre-processing) into a temp file
            // if we're about to release darkMaster early after batch preprocessing
            var cleanFgPixelsFile: File? = null
            val useTempFiles = config.tempCacheFormat != TempCacheFormat.STREAM_DIRECT
            val workDir: File? = if (useTempFiles) {
                workDirCreated = true
                TempFrameCache.jobDir(context, jobId)
            } else null

            // 2. Optional Batch Pre-processing & Scale into Temporary Directory
            val resizePresetSlug = config.scalePreset.name.lowercase(Locale.US)
            val tempFiles: List<File>? = if (useTempFiles && workDir != null) {
                val preprocessStartMs = SystemClock.elapsedRealtime()
                val list = ArrayList<File>(orderedFrames.size)
                var firstPreprocessError: Throwable? = null
                orderedFrames.forEachIndexed { idx, frame ->
                    coroutineContext.ensureActive()
                    try {
                        val bmp = TempFrameCache.decodeNormalizedBitmap(
                            resolver, Uri.parse(frame.uriString), target, config.preprocess, darkMaster = darkMaster,
                            displayName = frame.displayName
                        )
                        try {
                            list += TempFrameCache.writeTempFrame(workDir, idx, bmp, config.tempCacheFormat)
                        } finally {
                            bmp.recycle()
                        }
                    } catch (c: CancellationException) {
                        throw c
                    } catch (e: Throwable) {
                        if (firstPreprocessError == null) {
                            firstPreprocessError = e
                            val decodeCode = when {
                                e is OutOfMemoryError -> "OUT_OF_MEMORY"
                                e is RawDecodeException -> "RAW_DECODE_ERROR"
                                else -> "FRAME_DECODE_ERROR"
                            }
                            OxTelemetry.recordError(
                                errorCode = decodeCode,
                                throwable = e,
                                stage = "batch_preprocess",
                                props = mapOf("resize_preset" to resizePresetSlug)
                            )
                        }
                        // Skip single corrupted/unsupported frame instead of aborting a 200-frame batch
                    }
                    val frac = (idx + 1).toFloat() / orderedFrames.size
                    emit(
                        StackPhase.PREPROCESSING,
                        idx + 1,
                        orderedFrames.size,
                        0.10f + frac * 0.42f,
                        "批量缩放与预处理 ${idx + 1}/${orderedFrames.size} (${width}×${height})"
                    )
                }
                val preprocessDurationMs = (SystemClock.elapsedRealtime() - preprocessStartMs).coerceAtLeast(0L)
                if (list.size < 2) {
                    OxTelemetry.recordPerf(
                        opName = "batch_preprocess",
                        durationMs = preprocessDurationMs,
                        success = false,
                        props = mapOf(
                            "frame_count" to orderedFrames.size,
                            "resize_preset" to resizePresetSlug,
                        )
                    )
                    val reason = firstPreprocessError?.let { "（${it.message?.take(72) ?: it.javaClass.simpleName}）" }.orEmpty()
                    throw IllegalStateException("有效可解码原片不足 2 张$reason", firstPreprocessError)
                }
                OxTelemetry.recordPerf(
                    opName = "batch_preprocess",
                    durationMs = preprocessDurationMs,
                    success = true,
                    props = mapOf(
                        "frame_count" to orderedFrames.size,
                        "resize_preset" to resizePresetSlug,
                    )
                )
                // Pre-normalize clean foreground while darkMaster is still alive, then release darkMaster immediately!
                if (config.foregroundMode == ForegroundMode.CLEAN_FRAME) {
                    val fg = foregroundFrame ?: activeFrames.first()
                    val fgBmp = TempFrameCache.decodeNormalizedBitmap(
                        resolver, Uri.parse(fg.uriString), target, config.preprocess, darkMaster = darkMaster,
                        displayName = fg.displayName
                    )
                    try {
                        cleanFgPixelsFile = TempFrameCache.writeTempFrame(workDir, 99999, fgBmp, TempCacheFormat.PNG_LOSSLESS)
                    } finally {
                        fgBmp.recycle()
                    }
                }
                darkMaster = null // Free darkMaster RAM before stacking begins!
                list
            } else null

            val stackTotal = tempFiles?.size ?: orderedFrames.size

            // 3. Streaming Star-Trail Stacking
            val stacker = StarTrailStacker(
                width = width,
                height = height,
                mode = config.mode,
                totalFrames = stackTotal,
                cometLength = config.cometLength
            )

            // Band-only Foreground Mean Accumulator when MEAN_DENOISE is chosen
            val fgBandStartRow = ((config.horizonPosition - config.horizonFeather * 0.5f) * height)
                .roundToInt()
                .coerceIn(0, height)
            var fgMeanBand: StarTrailStacker.Companion.ForegroundMeanBand? =
                if (config.foregroundMode == ForegroundMode.MEAN_DENOISE) {
                    StarTrailStacker.Companion.ForegroundMeanBand(width, height, fgBandStartRow)
                } else null

            // Optional Timelapse Video Encoder (uses tiny downsampled videoBitmap, NEVER full-res Bitmap!)
            val timelapseFile = File(resultDir, "starcut_timelapse.mp4")
            var timelapseWorkMs = 0L
            if (config.exportTimelapse) {
                val tlInitStartMs = SystemClock.elapsedRealtime()
                timelapseEncoder = TimelapseEncoder.tryCreate(
                    outputFile = timelapseFile,
                    sourceWidth = width,
                    sourceHeight = height,
                    maxLongEdge = config.timelapseMaxLongEdge,
                    fps = config.timelapseFps
                )
                timelapseWorkMs += (SystemClock.elapsedRealtime() - tlInitStartMs).coerceAtLeast(0L)
                if (timelapseEncoder == null) {
                    OxTelemetry.recordPerf(
                        opName = "timelapse_export",
                        durationMs = timelapseWorkMs,
                        success = false,
                        props = mapOf(
                            "fps" to config.timelapseFps,
                            "error_code" to "TIMELAPSE_INIT_FAILED",
                        )
                    )
                }
            }
            val videoPixels = timelapseEncoder?.let { IntArray(it.videoWidth * it.videoHeight) }
            videoBitmap = timelapseEncoder?.let {
                Bitmap.createBitmap(it.videoWidth, it.videoHeight, Bitmap.Config.ARGB_8888)
            }

            // Allocate one small reusable preview buffer (<=960px long edge) to avoid full-res preview allocations
            val previewScale = min(1f, 960f / max(width, height).coerceAtLeast(1))
            val previewW = (width * previewScale).roundToInt().coerceAtLeast(32)
            val previewH = (height * previewScale).roundToInt().coerceAtLeast(32)
            val previewPixels = IntArray(previewW * previewH)
            previewBitmap = Bitmap.createBitmap(previewW, previewH, Bitmap.Config.ARGB_8888)

            val compareFile = File(resultDir, "compare_single.jpg")
            val stackStartProgress = if (useTempFiles) 0.52f else 0.10f
            val stackSpanProgress = if (useTempFiles) 0.34f else 0.76f
            val previewStride = max(1, stackTotal / 14).coerceAtMost(8)

            // Snapshot buffer reused ONLY for COMET/AVERAGE incremental snapshots when needed (LIGHTEN reads directly!)
            var snapBuf: IntArray? = if (config.mode != StackMode.LIGHTEN && timelapseEncoder != null) {
                IntArray(width * height)
            } else null

            var stackedCount = 0
            var firstStreamError: Throwable? = null
            val compareTargetIndex = if (isCometReverse) stackTotal - 1 else 0

            for (idx in 0 until stackTotal) {
                coroutineContext.ensureActive()
                val frameBuf = reusableFrameBuf!!
                val loaded = if (tempFiles != null) {
                    TempFrameCache.readTempFrameInto(tempFiles[idx], width, height, frameBuf)
                    true
                } else {
                    try {
                        val curFrame = orderedFrames[idx]
                        val bmp = TempFrameCache.decodeNormalizedBitmap(
                            resolver, Uri.parse(curFrame.uriString), target, config.preprocess, darkMaster = darkMaster,
                            displayName = curFrame.displayName
                        )
                        try {
                            bmp.getPixels(frameBuf, 0, width, 0, 0, width, height)
                        } finally {
                            bmp.recycle()
                        }
                        true
                    } catch (c: CancellationException) {
                        throw c
                    } catch (e: Throwable) {
                        if (firstStreamError == null) firstStreamError = e
                        false
                    }
                }
                if (!loaded) continue

                // Save frame #1 (chronological first) as Before/After comparison reference
                if (idx == compareTargetIndex || (!compareFile.exists() && idx == stackTotal - 1)) {
                    writeDownsampledJpeg(frameBuf, width, height, compareFile, previewPixels, previewBitmap, previewW, previewH, 86)
                }

                // Dark subtraction was already applied raw prior to pre-processing!
                stacker.addFrame(frameBuf, darkMaster = null)
                fgMeanBand?.addFrame(frameBuf, darkMaster = null)
                stackedCount++

                val needPreview = stackedCount == 1 || (idx + 1) % previewStride == 0 || idx == stackTotal - 1
                val encoder = timelapseEncoder
                if (needPreview || encoder != null) {
                    val curPixels = if (snapBuf != null) {
                        stacker.snapshotTo(snapBuf)
                    } else {
                        // Reuse frameBuf after addFrame consumed it -> zero extra full-res allocation!
                        stacker.snapshotTo(frameBuf)
                    }
                    if (encoder != null && videoPixels != null && videoBitmap != null) {
                        val tlFrameStartMs = SystemClock.elapsedRealtime()
                        val vb = TempFrameCache.downsamplePixelsToBitmap(
                            curPixels, width, height, encoder.videoWidth, encoder.videoHeight,
                            reuseDstPixels = videoPixels, reuseDstBitmap = videoBitmap
                        )
                        encoder.appendFrame(vb)
                        timelapseWorkMs += (SystemClock.elapsedRealtime() - tlFrameStartMs).coerceAtLeast(0L)
                    }
                    if (needPreview) {
                        writeDownsampledJpeg(curPixels, width, height, previewFile, previewPixels, previewBitmap, previewW, previewH, 82)
                    }
                }

                val frac = (idx + 1).toFloat() / stackTotal
                emit(
                    StackPhase.STACKING,
                    idx + 1,
                    stackTotal,
                    stackStartProgress + frac * stackSpanProgress,
                    "正在融合第 ${idx + 1}/$stackTotal 帧",
                    previewUpdated = needPreview
                )
            }

            if (stackedCount < 2) {
                val reason = firstStreamError?.let { "（${it.message?.take(72) ?: it.javaClass.simpleName}）" }.orEmpty()
                throw IllegalStateException("有效可合成原片不足 2 张$reason", firstStreamError)
            }

            // 4. Finalize stacked pixels & IMMEDIATELY release accumulator arrays to minimize RAM peak!
            val finalPixels = snapBuf ?: IntArray(width * height)
            snapBuf = null
            stacker.snapshotTo(finalPixels)
            stacker.releaseAccumulators()

            // 5. Optional Directional Gap Filling (reuses reusableFrameBuf as scratch -> ZERO extra full-res IntArray!)
            if (config.gapFillingEnabled && config.mode != StackMode.AVERAGE) {
                coroutineContext.ensureActive()
                emit(StackPhase.GAP_FILLING, stackTotal, stackTotal, 0.88f, "正在平滑填补星轨断隙…")
                StarTrailStacker.applyGapFilling(
                    pixels = finalPixels,
                    width = width,
                    height = height,
                    thresholdNorm = config.gapFillThreshold,
                    passes = 2,
                    reusableScratch = reusableFrameBuf
                )
            }

            // 6. Optional Foreground Blend
            when (config.foregroundMode) {
                ForegroundMode.MEAN_DENOISE -> {
                    val band = fgMeanBand
                    if (band != null && band.count > 0) {
                        coroutineContext.ensureActive()
                        emit(StackPhase.FOREGROUND_BLEND, stackTotal, stackTotal, 0.91f, "平滑融合降噪地景…")
                        val bandPixels = band.buildBandPixels()
                        fgMeanBand = null
                        StarTrailStacker.blendForegroundInPlace(
                            skyPixels = finalPixels,
                            fgPixels = bandPixels,
                            width = width,
                            height = height,
                            fgStartRow = fgBandStartRow,
                            horizonPosition = config.horizonPosition,
                            horizonFeather = config.horizonFeather
                        )
                    }
                }
                ForegroundMode.CLEAN_FRAME -> {
                    coroutineContext.ensureActive()
                    emit(StackPhase.FOREGROUND_BLEND, stackTotal, stackTotal, 0.91f, "平滑融合干净地景底图…")
                    val fgBuf = reusableFrameBuf!!
                    val preFile = cleanFgPixelsFile
                    if (preFile != null && preFile.exists()) {
                        TempFrameCache.readTempFrameInto(preFile, width, height, fgBuf)
                    } else {
                        val fg = foregroundFrame ?: activeFrames.first()
                        val fgBmp = TempFrameCache.decodeNormalizedBitmap(
                            resolver, Uri.parse(fg.uriString), target, config.preprocess, darkMaster = darkMaster,
                            displayName = fg.displayName
                        )
                        try {
                            fgBmp.getPixels(fgBuf, 0, width, 0, 0, width, height)
                        } finally {
                            fgBmp.recycle()
                        }
                    }
                    StarTrailStacker.blendForegroundInPlace(
                        skyPixels = finalPixels,
                        fgPixels = fgBuf,
                        width = width,
                        height = height,
                        fgStartRow = 0,
                        horizonPosition = config.horizonPosition,
                        horizonFeather = config.horizonFeather
                    )
                }
                ForegroundMode.NONE -> Unit
            }

            // Release all auxiliary buffers BEFORE final output Bitmap allocation!
            darkMaster = null
            fgMeanBand = null
            reusableFrameBuf = null

            // 7. Finish Timelapse Video (using downsampled finalPixels)
            val savedVideoFile: File? = if (timelapseEncoder != null && videoPixels != null && videoBitmap != null) {
                coroutineContext.ensureActive()
                emit(StackPhase.FINALIZING_VIDEO, stackTotal, stackTotal, 0.94f, "封装星轨生长延时视频…")
                val tlFinishStartMs = SystemClock.elapsedRealtime()
                val encoderRef = timelapseEncoder!!
                timelapseEncoder = null
                val finalVidBmp = TempFrameCache.downsamplePixelsToBitmap(
                    finalPixels, width, height, encoderRef.videoWidth, encoderRef.videoHeight,
                    reuseDstPixels = videoPixels, reuseDstBitmap = videoBitmap
                )
                val outVideo = encoderRef.finishHoldingFinalFrame(finalVidBmp)
                timelapseWorkMs += (SystemClock.elapsedRealtime() - tlFinishStartMs).coerceAtLeast(0L)
                OxTelemetry.recordPerf(
                    opName = "timelapse_export",
                    durationMs = timelapseWorkMs,
                    success = outVideo != null,
                    props = mapOf("fps" to config.timelapseFps)
                )
                outVideo
            } else null

            // Update live preview once more with final completed star trail
            writeDownsampledJpeg(finalPixels, width, height, previewFile, previewPixels, previewBitmap, previewW, previewH, 88)

            // 8. Encode & write final high-resolution output image
            coroutineContext.ensureActive()
            emit(StackPhase.SAVING, stackTotal, stackTotal, 0.97f, "输出高画质成片…")
            val resultImageFile = File(resultDir, "starcut_result.${config.outputFormat.extension}")
            val outBmp = Bitmap.createBitmap(finalPixels, width, height, Bitmap.Config.ARGB_8888)
            try {
                FileOutputStream(resultImageFile).use { fos ->
                    val ok = when (config.outputFormat) {
                        OutputFormat.PNG -> outBmp.compress(Bitmap.CompressFormat.PNG, 100, fos)
                        OutputFormat.JPEG -> outBmp.compress(
                            Bitmap.CompressFormat.JPEG,
                            config.outputJpegQuality.coerceIn(80, 100),
                            fos
                        )
                    }
                    if (!ok) throw IllegalStateException("写入结果图片失败")
                }
            } finally {
                outBmp.recycle()
            }

            emit(StackPhase.CLEANING, stackTotal, stackTotal, 0.99f, "自动清理临时小图缓存…")
            val freedBytes = if (workDirCreated) {
                workDirCreated = false
                TempFrameCache.cleanupJob(context, jobId)
            } else 0L
            TempFrameCache.pruneOldResults(context, keepJobId = jobId)

            val totalElapsed = SystemClock.elapsedRealtime() - startedAt
            emit(StackPhase.DONE, stackedCount, stackTotal, 1f, "合成完成", previewUpdated = true)

            return StackResult(
                jobId = jobId,
                resultImagePath = resultImageFile.absolutePath,
                compareFramePath = compareFile.takeIf { it.exists() }?.absolutePath,
                timelapseVideoPath = savedVideoFile?.absolutePath,
                width = width,
                height = height,
                usedFrames = stackedCount,
                excludedFrames = lightFrames.size - stackedCount,
                darkFramesUsed = if (useDark) darkFrames.size else 0,
                elapsedMs = totalElapsed,
                tempBytesCleaned = freedBytes,
                outputFormat = config.outputFormat,
                firstFrameUri = activeFrames.first().uriString,
                stackMode = config.mode
            )
        } catch (cancelled: CancellationException) {
            TempFrameCache.deleteRecursivelyCountingBytes(resultDir)
            throw cancelled
        } catch (error: Throwable) {
            TempFrameCache.deleteRecursivelyCountingBytes(resultDir)
            throw error
        } finally {
            try { timelapseEncoder?.close() } catch (_: Throwable) {}
            videoBitmap?.let { if (!it.isRecycled) it.recycle() }
            previewBitmap?.let { if (!it.isRecycled) it.recycle() }
            if (workDirCreated) {
                TempFrameCache.cleanupJob(context, jobId)
            }
        }
    }

    private fun writeDownsampledJpeg(
        pixels: IntArray,
        width: Int,
        height: Int,
        targetFile: File,
        reusePreviewPixels: IntArray,
        reusePreviewBitmap: Bitmap,
        previewW: Int,
        previewH: Int,
        quality: Int
    ) {
        val bmp = TempFrameCache.downsamplePixelsToBitmap(
            pixels, width, height, previewW, previewH,
            reuseDstPixels = reusePreviewPixels,
            reuseDstBitmap = reusePreviewBitmap
        )
        val tmp = File(targetFile.parentFile, "${targetFile.name}.tmp")
        FileOutputStream(tmp).use { out ->
            bmp.compress(Bitmap.CompressFormat.JPEG, quality, out)
        }
        if (!tmp.renameTo(targetFile)) {
            tmp.copyTo(targetFile, overwrite = true)
            tmp.delete()
        }
    }

    /**
     * Fast low-resolution sampled preview (up to 10 evenly-spaced frames at <=760px long edge)
     * so users can preview Lighten / Comet / Gap-Fill / Foreground / Pre-Adjustments in <1s.
     */
    suspend fun renderQuickPreview(
        context: Context,
        lightFrames: List<StarFrame>,
        foregroundFrame: StarFrame?,
        config: StackConfig,
        maxSamples: Int = 10,
        maxLongEdge: Int = 760
    ): Bitmap? {
        val active = lightFrames.filterNot { it.excluded }
        if (active.size < 2) return null
        val ordered = if (config.mode == StackMode.COMET && config.cometDirection == CometDirection.REVERSE) {
            active.asReversed()
        } else {
            active
        }
        val sampled = if (ordered.size <= maxSamples) {
            ordered
        } else {
            List(maxSamples) { i ->
                val idx = ((i.toFloat() / (maxSamples - 1)) * (ordered.lastIndex)).roundToInt()
                    .coerceIn(0, ordered.lastIndex)
                ordered[idx]
            }
        }

        val resolver = context.contentResolver
        val src = sampled.firstNotNullOfOrNull { f ->
            TempFrameCache.readOrientedDimensions(resolver, Uri.parse(f.uriString), f.displayName)
        } ?: return null
        val longEdge = max(src.width, src.height).coerceAtLeast(1)
        val scale = min(1f, maxLongEdge.toFloat() / longEdge)
        var pw = (src.width * scale).roundToInt().coerceAtLeast(64)
        var ph = (src.height * scale).roundToInt().coerceAtLeast(64)
        if (pw % 2 != 0) pw -= 1
        if (ph % 2 != 0) ph -= 1
        val target = TargetDimensions(pw, ph)

        val stacker = StarTrailStacker(pw, ph, config.mode, sampled.size, config.cometLength)
        val fgStart = ((config.horizonPosition - config.horizonFeather * 0.5f) * ph).roundToInt().coerceIn(0, ph)
        val fgBand = if (config.foregroundMode == ForegroundMode.MEAN_DENOISE) {
            StarTrailStacker.Companion.ForegroundMeanBand(pw, ph, fgStart)
        } else null
        val buf = IntArray(pw * ph)
        var decodedCount = 0

        for (frame in sampled) {
            coroutineContext.ensureActive()
            try {
                val bmp = TempFrameCache.decodeNormalizedBitmap(
                    resolver, Uri.parse(frame.uriString), target, config.preprocess,
                    displayName = frame.displayName
                )
                try {
                    bmp.getPixels(buf, 0, pw, 0, 0, pw, ph)
                } finally {
                    bmp.recycle()
                }
                stacker.addFrame(buf, null)
                fgBand?.addFrame(buf, null)
                decodedCount++
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
            }
        }
        if (decodedCount < 2) return null

        val outPixels = stacker.snapshotTo()
        stacker.releaseAccumulators()

        if (config.gapFillingEnabled && config.mode != StackMode.AVERAGE) {
            StarTrailStacker.applyGapFilling(outPixels, pw, ph, config.gapFillThreshold, passes = 2, reusableScratch = buf)
        }
        when (config.foregroundMode) {
            ForegroundMode.MEAN_DENOISE -> {
                if (fgBand != null && fgBand.count > 0) {
                    StarTrailStacker.blendForegroundInPlace(
                        outPixels, fgBand.buildBandPixels(), pw, ph, fgStart,
                        config.horizonPosition, config.horizonFeather
                    )
                }
            }
            ForegroundMode.CLEAN_FRAME -> {
                val fg = foregroundFrame ?: active.first()
                try {
                    val fgBmp = TempFrameCache.decodeNormalizedBitmap(
                        resolver, Uri.parse(fg.uriString), target, config.preprocess,
                        displayName = fg.displayName
                    )
                    try {
                        fgBmp.getPixels(buf, 0, pw, 0, 0, pw, ph)
                    } finally {
                        fgBmp.recycle()
                    }
                    StarTrailStacker.blendForegroundInPlace(
                        outPixels, buf, pw, ph, 0,
                        config.horizonPosition, config.horizonFeather
                    )
                } catch (_: Throwable) {
                }
            }
            ForegroundMode.NONE -> Unit
        }
        return Bitmap.createBitmap(outPixels, pw, ph, Bitmap.Config.ARGB_8888)
    }
}
