package com.starcut.app.engine

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.starcut.app.model.OutputFormat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Exports final star-trail photos to `Pictures/StarCut` (preserving key camera EXIF from frame 1)
 * and optional growth timelapse videos to `Movies/StarCut`.
 */
object MediaStoreExporter {
    private val CAMERA_EXIF_TAGS = arrayOf(
        ExifInterface.TAG_DATETIME,
        ExifInterface.TAG_DATETIME_ORIGINAL,
        ExifInterface.TAG_DATETIME_DIGITIZED,
        ExifInterface.TAG_MAKE,
        ExifInterface.TAG_MODEL,
        ExifInterface.TAG_LENS_MAKE,
        ExifInterface.TAG_LENS_MODEL,
        ExifInterface.TAG_FOCAL_LENGTH,
        ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
        ExifInterface.TAG_F_NUMBER,
        ExifInterface.TAG_EXPOSURE_TIME,
        ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY
    )

    fun saveImageToGallery(
        context: Context,
        sourceImageFile: File,
        format: OutputFormat,
        referenceSourceUri: String?
    ): Uri {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val displayName = "StarCut_${stamp}.${format.extension}"

        // Copy camera EXIF into a staging copy before publishing (for JPEG outputs)
        val publishSource = if (format == OutputFormat.JPEG && !referenceSourceUri.isNullOrBlank()) {
            val staged = File(sourceImageFile.parentFile, "staged_exif_$displayName")
            sourceImageFile.copyTo(staged, overwrite = true)
            copyCameraExifBestEffort(context, Uri.parse(referenceSourceUri), staged)
            staged
        } else {
            sourceImageFile
        }

        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, format.mimeType)
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/StarCut")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("无法创建相册输出文件")
        try {
            resolver.openOutputStream(uri)?.use { out ->
                publishSource.inputStream().use { input -> input.copyTo(out) }
            } ?: throw IllegalStateException("无法写入相册输出流")

            val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
            return uri
        } catch (e: Throwable) {
            try { resolver.delete(uri, null, null) } catch (_: Throwable) {}
            throw e
        } finally {
            if (publishSource !== sourceImageFile) publishSource.delete()
        }
    }

    fun saveVideoToGallery(context: Context, videoFile: File): Uri {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val displayName = "StarCut_Timelapse_${stamp}.mp4"
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/StarCut")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("无法创建延时视频输出文件")
        try {
            resolver.openOutputStream(uri)?.use { out ->
                videoFile.inputStream().use { input -> input.copyTo(out) }
            } ?: throw IllegalStateException("无法写入延时视频输出流")

            val done = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
            return uri
        } catch (e: Throwable) {
            try { resolver.delete(uri, null, null) } catch (_: Throwable) {}
            throw e
        }
    }

    private fun copyCameraExifBestEffort(context: Context, sourceUri: Uri, targetJpeg: File) {
        try {
            val srcExif = context.contentResolver.openInputStream(sourceUri)?.use { ExifInterface(it) } ?: return
            val dstExif = ExifInterface(targetJpeg)
            for (tag in CAMERA_EXIF_TAGS) {
                val value = srcExif.getAttribute(tag)
                if (!value.isNullOrBlank()) {
                    dstExif.setAttribute(tag, value)
                }
            }
            dstExif.setAttribute(ExifInterface.TAG_SOFTWARE, "StarCut Android")
            dstExif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            dstExif.saveAttributes()
        } catch (_: Throwable) {
            // Non-fatal: keep cleanly saved JPEG even if source EXIF cannot be read
        }
    }
}
