package com.starcut.app.engine

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.starcut.app.model.PreprocessAdjustments
import com.starcut.app.model.TargetDimensions
import com.starcut.app.model.TempCacheFormat
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Manages StarCut's temporary working directory (`cacheDir/starcut_work/<jobId>`).
 * Handles memory-safe EXIF-oriented decoding, exact batch scaling (e.g. 50% pixel halving / 4K / 2K),
 * unified pre-processing adjustments, optional temp file storage, and guaranteed cleanup.
 */
object TempFrameCache {
    private const val WORK_ROOT = "starcut_work"
    private const val RESULTS_ROOT = "starcut_results"

    fun workRoot(context: Context): File = File(context.cacheDir, WORK_ROOT)
    fun resultsRoot(context: Context): File = File(context.cacheDir, RESULTS_ROOT).apply { mkdirs() }

    fun jobDir(context: Context, jobId: String): File = File(workRoot(context), jobId).apply { mkdirs() }

    /** Remove all stale work directories from interrupted/killed sessions. */
    fun sweepStaleWorkDirs(context: Context): Long {
        val root = workRoot(context)
        if (!root.exists()) return 0L
        return deleteRecursivelyCountingBytes(root)
    }

    /** Clean up one specific job's temporary scaled frames and return bytes freed. */
    fun cleanupJob(context: Context, jobId: String): Long {
        val dir = File(workRoot(context), jobId)
        if (!dir.exists()) return 0L
        return deleteRecursivelyCountingBytes(dir)
    }

    /** Keep only the most recent 2 result folders in cache so storage never balloons. */
    fun pruneOldResults(context: Context, keepJobId: String) {
        val root = resultsRoot(context)
        val children = root.listFiles()?.sortedByDescending { it.lastModified() } ?: return
        var kept = 0
        for (child in children) {
            if (child.name == keepJobId) {
                kept++
                continue
            }
            if (kept >= 2) {
                deleteRecursivelyCountingBytes(child)
            } else {
                kept++
            }
        }
    }

    internal fun deleteRecursivelyCountingBytes(file: File): Long {
        if (!file.exists()) return 0L
        var freed = 0L
        if (file.isDirectory) {
            file.listFiles()?.forEach { freed += deleteRecursivelyCountingBytes(it) }
        } else {
            freed += file.length()
        }
        file.delete()
        return freed
    }

    /** Read upright EXIF/RAW-aware source dimensions without decoding pixels. Returns null safely on IO/security error. */
    fun readOrientedDimensions(
        resolver: ContentResolver,
        uri: Uri,
        displayName: String? = null
    ): TargetDimensions? {
        // For camera RAWs (Sony ARW, DNG, CR2/CR3, NEF, RAF...), read TRUE full-sensor dimensions via LibRaw
        // instead of Android's embedded 1616x1080 JPEG preview!
        if (RawImageDecoder.isRawUri(resolver, uri, displayName)) {
            RawImageDecoder.readFullRawDimensions(resolver, uri)?.let { return it }
        }
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            val stream = resolver.openInputStream(uri) ?: return null
            // NOTE: BitmapFactory.decodeStream ALWAYS returns null when inJustDecodeBounds=true!
            // Never chain `?.use { decodeStream(...) } ?: return null` here.
            stream.use { BitmapFactory.decodeStream(it, null, bounds) }
            val w = bounds.outWidth
            val h = bounds.outHeight
            if (w > 0 && h > 0) {
                val orientation = readExifOrientation(resolver, uri)
                val swapped = orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
                    orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
                    orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
                    orientation == ExifInterface.ORIENTATION_TRANSVERSE
                if (swapped) TargetDimensions(h, w) else TargetDimensions(w, h)
            } else {
                // Fallback to API 30+ ImageDecoder header probe for 10-bit HEIF / vendor formats
                var probed: TargetDimensions? = null
                val src = ImageDecoder.createSource(resolver, uri)
                val probeBmp = ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                    probed = TargetDimensions(info.size.width, info.size.height)
                    decoder.setTargetSize(16, 16)
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
                probeBmp.recycle()
                probed?.takeIf { it.width > 0 && it.height > 0 }
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun readExifOrientation(resolver: ContentResolver, uri: Uri): Int = try {
        resolver.openInputStream(uri)?.use {
            ExifInterface(it).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        } ?: ExifInterface.ORIENTATION_NORMAL
    } catch (_: Throwable) {
        ExifInterface.ORIENTATION_NORMAL
    }

    /**
     * Decode an input URI upright (using native LibRaw for camera RAWs so Sony ARW never downgrades
     * to Android's 1616x1080 preview), scale cleanly to [target], optionally subtract raw [darkMaster],
     * and apply [adjustments] into a mutable ARGB_8888 Bitmap.
     *
     * Uses strict single-owner transfer (`current`) so the returned Bitmap can NEVER be recycled by `finally`.
     */
    fun decodeNormalizedBitmap(
        resolver: ContentResolver,
        uri: Uri,
        target: TargetDimensions,
        adjustments: PreprocessAdjustments,
        darkMaster: IntArray? = null,
        displayName: String? = null
    ): Bitmap {
        var current: Bitmap? = null
        try {
            val isRaw = RawImageDecoder.isRawUri(resolver, uri, displayName)
            var rawFailure: Throwable? = null

            // 1. Native LibRaw full-sensor decode path for ARW/DNG/CR2/CR3/NEF/RAF/ORF/RW2
            if (isRaw) {
                try {
                    current = RawImageDecoder.decodeRawBitmapOrThrow(resolver, uri, target)
                } catch (e: Throwable) {
                    rawFailure = e
                }
            }

            // 2. Standard BitmapFactory path for JPG / PNG / WEBP / HEIF (or high-res fallback for e.g. Apple ProRAW DNG)
            if (current == null) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                val rawW = bounds.outWidth
                val rawH = bounds.outHeight

                if (rawW > 0 && rawH > 0) {
                    val orientation = readExifOrientation(resolver, uri)
                    val swapped = orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
                        orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
                        orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
                        orientation == ExifInterface.ORIENTATION_TRANSVERSE
                    val uprightW = if (swapped) rawH else rawW
                    val uprightH = if (swapped) rawW else rawH

                    // Guard: if LibRaw failed on a RAW file, NEVER silently accept Android's downgraded
                    // small embedded JPEG preview (e.g. 1616x1080) when target requires higher resolution!
                    val isDowngradedRawPreview = isRaw && rawFailure != null &&
                        (uprightW < (target.width * 0.75f).roundToInt() || uprightH < (target.height * 0.75f).roundToInt())

                    if (!isDowngradedRawPreview) {
                        var sample = 1
                        while ((uprightW / (sample * 2)) >= target.width && (uprightH / (sample * 2)) >= target.height) {
                            sample *= 2
                        }

                        val decodeOpts = BitmapFactory.Options().apply {
                            inSampleSize = sample
                            inPreferredConfig = Bitmap.Config.ARGB_8888
                            inMutable = true
                        }
                        val rawBmp = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, decodeOpts) }
                        if (rawBmp != null) {
                            current = rawBmp
                            val rotated = applyExifOrientation(rawBmp, orientation)
                            if (rotated !== rawBmp) {
                                rawBmp.recycle()
                                current = rotated
                            }
                        }
                    }
                }
            }

            // 3. Fallback to ImageDecoder (API 30+) for 10-bit HEIF / vendor formats / ProRAW DNG
            if (current == null) {
                val decodedFallback = try {
                    val source = ImageDecoder.createSource(resolver, uri)
                    ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        decoder.isMutableRequired = true
                        val iw = info.size.width.coerceAtLeast(1)
                        val ih = info.size.height.coerceAtLeast(1)
                        if (isRaw && rawFailure != null &&
                            (iw < (target.width * 0.75f).roundToInt() || ih < (target.height * 0.75f).roundToInt())
                        ) {
                            throw rawFailure
                        }
                        var sample = 1
                        while ((iw / (sample * 2)) >= target.width && (ih / (sample * 2)) >= target.height) {
                            sample *= 2
                        }
                        if (sample > 1) decoder.setTargetSampleSize(sample)
                    }
                } catch (e: Throwable) {
                    if (rawFailure != null) throw rawFailure else throw e
                }
                current = decodedFallback
            }

            val ready = current ?: throw (rawFailure ?: IllegalStateException("解码图片失败: $uri"))
            if (ready.width == target.width && ready.height == target.height) {
                if (!ready.isMutable || ready.config != Bitmap.Config.ARGB_8888) {
                    val copy = ready.copy(Bitmap.Config.ARGB_8888, true)
                    ready.recycle()
                    current = copy
                }
            } else {
                val dst = Bitmap.createBitmap(target.width, target.height, Bitmap.Config.ARGB_8888)
                try {
                    val canvas = Canvas(dst)
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                    val srcAspect = ready.width.toFloat() / ready.height.toFloat()
                    val dstAspect = target.width.toFloat() / target.height.toFloat()
                    val matrix = Matrix()
                    if (kotlin.math.abs(srcAspect - dstAspect) <= 0.03f) {
                        matrix.setScale(
                            target.width.toFloat() / ready.width.toFloat(),
                            target.height.toFloat() / ready.height.toFloat()
                        )
                    } else {
                        val scale = max(
                            target.width.toFloat() / ready.width.toFloat(),
                            target.height.toFloat() / ready.height.toFloat()
                        )
                        val dx = (target.width - ready.width * scale) * 0.5f
                        val dy = (target.height - ready.height * scale) * 0.5f
                        matrix.setScale(scale, scale)
                        matrix.postTranslate(dx, dy)
                    }
                    canvas.drawBitmap(ready, matrix, paint)
                } catch (e: Throwable) {
                    dst.recycle()
                    throw e
                }
                ready.recycle()
                current = dst
            }

            val finalBmp = current!!
            val needPixelPass = (darkMaster != null && darkMaster.size == target.width * target.height) || !adjustments.isIdentity
            if (needPixelPass) {
                val pixels = IntArray(finalBmp.width * finalBmp.height)
                finalBmp.getPixels(pixels, 0, finalBmp.width, 0, 0, finalBmp.width, finalBmp.height)
                if (darkMaster != null && darkMaster.size == pixels.size) {
                    subtractDarkInPlace(pixels, darkMaster, finalBmp.width, finalBmp.height)
                }
                if (!adjustments.isIdentity) {
                    PreprocessColorEngine.applyInPlace(pixels, finalBmp.width, finalBmp.height, adjustments)
                }
                finalBmp.setPixels(pixels, 0, finalBmp.width, 0, 0, finalBmp.width, finalBmp.height)
            }
            // Transfer ownership cleanly out of finally block
            current = null
            return finalBmp
        } finally {
            current?.let { if (!it.isRecycled) it.recycle() }
        }
    }

    internal fun subtractDarkInPlace(pixels: IntArray, dark: IntArray, width: Int, height: Int) {
        PreprocessColorEngine.runStriped(height) { y0, y1 ->
            var i = y0 * width
            val end = y1 * width
            while (i < end) {
                val p = pixels[i]
                val d = dark[i]
                val r = (((p ushr 16) and 0xFF) - ((d ushr 16) and 0xFF)).coerceAtLeast(0)
                val g = (((p ushr 8) and 0xFF) - ((d ushr 8) and 0xFF)).coerceAtLeast(0)
                val b = ((p and 0xFF) - (d and 0xFF)).coerceAtLeast(0)
                pixels[i] = 0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
                i++
            }
        }
    }

    /**
     * Downsample directly from a full-resolution pixel buffer into a bounded preview/video Bitmap
     * using nearest/box-sampled coordinates WITHOUT allocating a full-res intermediate Bitmap!
     */
    internal fun downsamplePixelsToBitmap(
        pixels: IntArray,
        srcWidth: Int,
        srcHeight: Int,
        dstWidth: Int,
        dstHeight: Int,
        reuseDstPixels: IntArray? = null,
        reuseDstBitmap: Bitmap? = null
    ): Bitmap {
        val dstPx = if (reuseDstPixels != null && reuseDstPixels.size == dstWidth * dstHeight) {
            reuseDstPixels
        } else {
            IntArray(dstWidth * dstHeight)
        }
        val xStep = srcWidth.toFloat() / dstWidth.toFloat()
        val yStep = srcHeight.toFloat() / dstHeight.toFloat()
        PreprocessColorEngine.runStriped(dstHeight) { y0, y1 ->
            for (dy in y0 until y1) {
                val sy0 = (dy * yStep).toInt().coerceIn(0, srcHeight - 1)
                val sy1 = min(srcHeight - 1, sy0 + max(1, (yStep * 0.5f).toInt()))
                val row0 = sy0 * srcWidth
                val row1 = sy1 * srcWidth
                val dstRow = dy * dstWidth
                for (dx in 0 until dstWidth) {
                    val sx0 = (dx * xStep).toInt().coerceIn(0, srcWidth - 1)
                    val sx1 = min(srcWidth - 1, sx0 + max(1, (xStep * 0.5f).toInt()))
                    // 2x2 box max preserves crisp 1px star trails even when downsampling!
                    val p00 = pixels[row0 + sx0]
                    val p10 = pixels[row0 + sx1]
                    val p01 = pixels[row1 + sx0]
                    val p11 = pixels[row1 + sx1]
                    val r = max(max((p00 ushr 16) and 0xFF, (p10 ushr 16) and 0xFF), max((p01 ushr 16) and 0xFF, (p11 ushr 16) and 0xFF))
                    val g = max(max((p00 ushr 8) and 0xFF, (p10 ushr 8) and 0xFF), max((p01 ushr 8) and 0xFF, (p11 ushr 8) and 0xFF))
                    val b = max(max(p00 and 0xFF, p10 and 0xFF), max(p01 and 0xFF, p11 and 0xFF))
                    dstPx[dstRow + dx] = 0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
                }
            }
        }
        val bmp = if (reuseDstBitmap != null && !reuseDstBitmap.isRecycled &&
            reuseDstBitmap.width == dstWidth && reuseDstBitmap.height == dstHeight
        ) {
            reuseDstBitmap
        } else {
            Bitmap.createBitmap(dstWidth, dstHeight, Bitmap.Config.ARGB_8888)
        }
        bmp.setPixels(dstPx, 0, dstWidth, 0, 0, dstWidth, dstHeight)
        return bmp
    }

    /**
     * Write a normalized pre-processed frame to the temporary job directory.
     * Caller owns recycling [bitmap].
     */
    fun writeTempFrame(dir: File, index: Int, bitmap: Bitmap, format: TempCacheFormat): File {
        val ext = if (format == TempCacheFormat.PNG_LOSSLESS) "png" else "jpg"
        val file = File(dir, String.format("frame_%05d.%s", index, ext))
        FileOutputStream(file).use { out ->
            val ok = when (format) {
                TempCacheFormat.PNG_LOSSLESS -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                else -> bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
            }
            if (!ok) throw IllegalStateException("写入临时预处理图片失败: ${file.name}")
        }
        return file
    }

    /** Read pixels from a temp working frame directly into a reusable [buffer]. */
    fun readTempFrameInto(file: File, targetWidth: Int, targetHeight: Int, buffer: IntArray) {
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bmp = BitmapFactory.decodeFile(file.absolutePath, opts)
            ?: throw IllegalStateException("读取临时帧失败: ${file.name}")
        try {
            require(bmp.width == targetWidth && bmp.height == targetHeight) {
                "临时帧尺寸不匹配: ${bmp.width}x${bmp.height} != ${targetWidth}x${targetHeight}"
            }
            bmp.getPixels(buffer, 0, targetWidth, 0, 0, targetWidth, targetHeight)
        } finally {
            bmp.recycle()
        }
    }

    private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f); matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f); matrix.postScale(-1f, 1f)
            }
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }
}
