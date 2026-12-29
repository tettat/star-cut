package com.starcut.app.poster

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object StarCutPosterShareHelper {
    private const val SHARED_POSTERS_DIR = "shared_posters"
    private const val MAX_CACHED_POSTERS = 8

    suspend fun savePosterToAlbum(
        context: Context,
        bitmap: Bitmap
    ): Result<Uri> = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "StarCut_Poster_${stamp}.png"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/StarCut")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }

        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return@withContext Result.failure(IllegalStateException("无法创建相册海报文件"))

        try {
            val wrote = resolver.openOutputStream(uri)?.use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            } ?: false
            if (!wrote) {
                runCatching { resolver.delete(uri, null, null) }
                return@withContext Result.failure(IllegalStateException("写入海报失败"))
            }
            val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
            Result.success(uri)
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            Result.failure(t)
        }
    }

    suspend fun prepareSharedPosterUri(
        context: Context,
        bitmap: Bitmap
    ): Result<Uri> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(context.cacheDir, SHARED_POSTERS_DIR)
            if (!dir.exists() && !dir.mkdirs()) {
                error("无法创建分享缓存目录")
            }
            cleanupOldPosters(dir)
            val file = File(dir, "starcut_poster_${System.currentTimeMillis()}.png")
            FileOutputStream(file).use { fos ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)) {
                    error("海报导出失败")
                }
                fos.flush()
            }
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
        }
    }

    fun launchSystemImageShare(context: Context, uri: Uri, usedFrames: Int): Result<Unit> = runCatching {
        val shareText = "用 StarCut 星轨合成直出的 $usedFrames 帧星轨成片 ✨ 下载同款：${StarCutPosterData.DOWNLOAD_URL}"
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, shareText)
            clipData = ClipData.newUri(context.contentResolver, "StarCut 星轨海报", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(sendIntent, "分享星轨海报").apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        context.startActivity(chooser)
    }

    fun copyDownloadLink(context: Context): Boolean {
        return runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
            cm.setPrimaryClip(ClipData.newPlainText("StarCutDownloadLink", StarCutPosterData.DOWNLOAD_URL))
            true
        }.getOrDefault(false)
    }

    private fun cleanupOldPosters(dir: File) {
        val files = dir.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() } ?: return
        if (files.size >= MAX_CACHED_POSTERS) {
            files.drop(MAX_CACHED_POSTERS - 1).forEach { old ->
                runCatching { old.delete() }
            }
        }
    }
}
