package com.starcut.app.picker

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.provider.MediaStore
import android.util.Size
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import coil.ImageLoader
import coil.decode.DataSource
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.key.Keyer
import coil.memory.MemoryCache
import coil.request.Options
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class DevicePhotoPermissionState { FULL, LIMITED, DENIED }

internal object DevicePhotoPermissions {
    fun requiredPermissions(): Array<String> = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
        )
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES
        )
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    fun check(context: Context): DevicePhotoPermissionState {
        fun granted(perm: String) =
            ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> when {
                granted(Manifest.permission.READ_MEDIA_IMAGES) -> DevicePhotoPermissionState.FULL
                granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> DevicePhotoPermissionState.LIMITED
                else -> DevicePhotoPermissionState.DENIED
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                if (granted(Manifest.permission.READ_MEDIA_IMAGES)) DevicePhotoPermissionState.FULL
                else DevicePhotoPermissionState.DENIED
            }
            else -> {
                if (granted(Manifest.permission.READ_EXTERNAL_STORAGE)) DevicePhotoPermissionState.FULL
                else DevicePhotoPermissionState.DENIED
            }
        }
    }
}

internal fun devicePhotoContentUri(photoId: Long): Uri =
    ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, photoId)

internal object DevicePhotoMediaRepository {
    private val PROJECTION = arrayOf(
        MediaStore.Images.Media._ID,
        MediaStore.Images.Media.BUCKET_ID,
        MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
        MediaStore.Images.Media.RELATIVE_PATH,
        MediaStore.Images.Media.DATE_MODIFIED,
        MediaStore.Images.Media.DATE_TAKEN,
        MediaStore.Images.Media.WIDTH,
        MediaStore.Images.Media.HEIGHT,
        MediaStore.Images.Media.SIZE,
        MediaStore.Images.Media.IS_FAVORITE,
        MediaStore.Images.Media.DISPLAY_NAME
    )

    fun queryRows(
        resolver: ContentResolver,
        limit: Int? = null,
        signal: CancellationSignal? = null
    ): List<DevicePhotoMediaRow> {
        val primaryArgs = Bundle().apply {
            putString(
                ContentResolver.QUERY_ARG_SQL_SELECTION,
                "${MediaStore.Images.Media.SIZE} > 0"
            )
            putString(
                ContentResolver.QUERY_ARG_SQL_SORT_ORDER,
                "${MediaStore.Images.Media.DATE_MODIFIED} DESC, ${MediaStore.Images.Media._ID} DESC"
            )
            if (limit != null && limit > 0) {
                putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
            }
        }
        val rows = ArrayList<DevicePhotoMediaRow>(limit ?: 512)
        val cursor = try {
            try {
                resolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, PROJECTION, primaryArgs, signal)
            } catch (_: IllegalArgumentException) {
                val fallbackArgs = Bundle().apply {
                    putString(
                        ContentResolver.QUERY_ARG_SQL_SELECTION,
                        "${MediaStore.Images.Media.SIZE} > 0"
                    )
                    putStringArray(
                        ContentResolver.QUERY_ARG_SORT_COLUMNS,
                        arrayOf(MediaStore.Images.Media.DATE_MODIFIED)
                    )
                    putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
                    if (limit != null && limit > 0) {
                        putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
                    }
                }
                resolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, PROJECTION, fallbackArgs, signal)
            }
        } catch (cancelled: OperationCanceledException) {
            throw CancellationException("MediaStore query cancelled", cancelled)
        } ?: return emptyList()

        cursor.use { c ->
            val idCol = c.getColumnIndex(MediaStore.Images.Media._ID)
            if (idCol < 0) return emptyList()
            val bucketIdCol = c.getColumnIndex(MediaStore.Images.Media.BUCKET_ID)
            val bucketNameCol = c.getColumnIndex(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
            val pathCol = c.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH)
            val modCol = c.getColumnIndex(MediaStore.Images.Media.DATE_MODIFIED)
            val takenCol = c.getColumnIndex(MediaStore.Images.Media.DATE_TAKEN)
            val widthCol = c.getColumnIndex(MediaStore.Images.Media.WIDTH)
            val heightCol = c.getColumnIndex(MediaStore.Images.Media.HEIGHT)
            val sizeCol = c.getColumnIndex(MediaStore.Images.Media.SIZE)
            val favCol = c.getColumnIndex(MediaStore.Images.Media.IS_FAVORITE)
            val nameCol = c.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)

            while (c.moveToNext()) {
                if (signal?.isCanceled == true) throw CancellationException("MediaStore query cancelled")
                val id = c.getLong(idCol)
                val bucketId = if (bucketIdCol >= 0 && !c.isNull(bucketIdCol)) c.getLong(bucketIdCol) else 0L
                val bucketName = if (bucketNameCol >= 0 && !c.isNull(bucketNameCol)) c.getString(bucketNameCol).orEmpty() else ""
                val relativePath = if (pathCol >= 0 && !c.isNull(pathCol)) c.getString(pathCol).orEmpty() else ""
                val dateModifiedSec = if (modCol >= 0 && !c.isNull(modCol)) c.getLong(modCol) else 0L
                val dateTakenMs = if (takenCol >= 0 && !c.isNull(takenCol)) c.getLong(takenCol) else 0L
                val width = if (widthCol >= 0 && !c.isNull(widthCol)) c.getInt(widthCol) else 0
                val height = if (heightCol >= 0 && !c.isNull(heightCol)) c.getInt(heightCol) else 0
                val sizeBytes = if (sizeCol >= 0 && !c.isNull(sizeCol)) c.getLong(sizeCol) else 0L
                val isFavorite = favCol >= 0 && !c.isNull(favCol) && c.getInt(favCol) == 1
                val displayName = if (nameCol >= 0 && !c.isNull(nameCol)) c.getString(nameCol).orEmpty() else ""
                rows += DevicePhotoMediaRow(
                    id = id,
                    bucketId = bucketId,
                    bucketName = bucketName,
                    relativePath = relativePath,
                    dateModifiedSec = dateModifiedSec,
                    dateTakenMs = dateTakenMs,
                    width = width,
                    height = height,
                    sizeBytes = sizeBytes,
                    isFavorite = isFavorite,
                    displayName = displayName
                )
            }
        }
        return rows
    }
}

internal data class MediaStoreThumbKey(
    val id: Long,
    val dateModifiedSec: Long,
    val sizePx: Int
)

private class MediaStoreThumbKeyer : Keyer<MediaStoreThumbKey> {
    override fun key(data: MediaStoreThumbKey, options: Options): String =
        "ms_thumb:${data.id}:${data.dateModifiedSec}:${data.sizePx}"
}

private class MediaStoreThumbFetcher(
    private val context: Context,
    private val data: MediaStoreThumbKey,
    private val options: Options
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        currentCoroutineContext().ensureActive()
        val signal = CancellationSignal()
        val handle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) signal.cancel()
        }
        val uri = devicePhotoContentUri(data.id)
        try {
            val bitmap = loadFastThumbnail(context.contentResolver, uri, data.sizePx, signal)
                ?: throw IllegalStateException("Thumbnail unavailable for ${data.id}")
            currentCoroutineContext().ensureActive()
            return DrawableResult(
                drawable = BitmapDrawable(options.context.resources, bitmap),
                isSampled = true,
                dataSource = DataSource.DISK
            )
        } catch (cancelled: OperationCanceledException) {
            throw CancellationException("Thumbnail load cancelled", cancelled)
        } finally {
            handle?.dispose()
        }
    }

    class Factory(private val appContext: Context) : Fetcher.Factory<MediaStoreThumbKey> {
        override fun create(data: MediaStoreThumbKey, options: Options, imageLoader: ImageLoader): Fetcher =
            MediaStoreThumbFetcher(appContext, data, options)
    }
}

internal fun loadFastThumbnail(
    resolver: ContentResolver,
    uri: Uri,
    sizePx: Int,
    signal: CancellationSignal? = null
): Bitmap? {
    try {
        return resolver.loadThumbnail(uri, Size(sizePx, sizePx), signal)
    } catch (cancelled: OperationCanceledException) {
        throw cancelled
    } catch (_: Exception) {
        if (signal?.isCanceled == true) throw OperationCanceledException()
    }
    return decodeSubsampledFallback(resolver, uri, sizePx, signal)
}

private fun decodeSubsampledFallback(
    resolver: ContentResolver,
    uri: Uri,
    targetPx: Int,
    signal: CancellationSignal?
): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    try {
        val stream = resolver.openInputStream(uri) ?: return null
        stream.use { BitmapFactory.decodeStream(it, null, bounds) }
    } catch (_: Throwable) {
        return null
    }
    if (signal?.isCanceled == true) throw OperationCanceledException()
    val w = bounds.outWidth
    val h = bounds.outHeight
    if (w <= 0 || h <= 0) return null
    var sample = 1
    while ((w / (sample * 2)) >= targetPx && (h / (sample * 2)) >= targetPx) {
        sample *= 2
    }
    val decodeOpts = BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = Bitmap.Config.RGB_565
    }
    val raw = try {
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, decodeOpts) }
    } catch (_: Throwable) {
        null
    } ?: return null
    if (signal?.isCanceled == true) {
        raw.recycle()
        throw OperationCanceledException()
    }
    val orientation = try {
        resolver.openInputStream(uri)?.use {
            ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } ?: ExifInterface.ORIENTATION_NORMAL
    } catch (_: Exception) {
        ExifInterface.ORIENTATION_NORMAL
    }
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
        else -> return raw
    }
    val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
    if (rotated !== raw) raw.recycle()
    return rotated
}

@OptIn(ExperimentalCoroutinesApi::class)
internal fun createDevicePhotoImageLoader(context: Context): ImageLoader {
    val app = context.applicationContext
    return ImageLoader.Builder(app)
        .components {
            add(MediaStoreThumbKeyer())
            add(MediaStoreThumbFetcher.Factory(app))
        }
        .memoryCache {
            MemoryCache.Builder(app)
                .maxSizePercent(0.20)
                .build()
        }
        .allowRgb565(true)
        .crossfade(false)
        .fetcherDispatcher(Dispatchers.IO.limitedParallelism(6))
        .decoderDispatcher(Dispatchers.Default.limitedParallelism(4))
        .build()
}
