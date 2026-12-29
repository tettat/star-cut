package com.starcut.app.engine

import android.content.ContentResolver
import android.graphics.Bitmap
import android.net.Uri
import com.homesoft.photo.libraw.LibRaw
import com.starcut.app.model.TargetDimensions
import java.util.Locale

class RawDecodeException(
    val libRawCode: Int,
    message: String,
    cause: Throwable? = null
) : IllegalStateException(message, cause)

/**
 * True full-sensor RAW decoder powered by native LibRaw 0.21.4 (`AndroidLibRaw 2.0.7`).
 *
 * Unlike Android's `BitmapFactory`/`ImageDecoder` (which only extract the tiny 1616x1080 embedded
 * JPEG preview from Sony `.ARW` files via PIEX), this decodes full sensor Bayer data:
 * - Transfers FD ownership via `pfd.detachFd()` cleanly (`LibRaw_fd_datastream` calls `fclose`).
 * - Disables per-frame auto-brightness (`setAutoBrightness(false)`) and uses camera WB so all
 *   100+ star-trail frames maintain identical exposure & color with zero sky flicker.
 * - Automatically enables LibRaw's native `half_size` Bayer-quad fast demosaic whenever target
 *   dimensions are <= half sensor size (4x-6x faster, 1/4 RAM, lower noise on 24MP-61MP ARWs).
 */
object RawImageDecoder {
    private val RAW_EXTENSIONS = setOf(
        "ARW", "SRF", "SR2", // Sony
        "DNG",               // Adobe / Leica / Android RAW
        "CR2", "CR3", "CRW", // Canon
        "NEF", "NRW",        // Nikon
        "RAF",               // Fujifilm
        "ORF",               // Olympus / OM System
        "RW2",               // Panasonic
        "PEF",               // Pentax
        "SRW",               // Samsung
        "3FR", "IIQ"         // Hasselblad / Phase One
    )

    fun isRawExtension(displayName: String?): Boolean {
        if (displayName.isNullOrBlank()) return false
        val dot = displayName.lastIndexOf('.')
        if (dot < 0 || dot >= displayName.lastIndex) return false
        val ext = displayName.substring(dot + 1).trim().uppercase(Locale.ROOT)
        return ext in RAW_EXTENSIONS
    }

    fun isRawMimeType(mimeType: String?): Boolean {
        if (mimeType.isNullOrBlank()) return false
        val lower = mimeType.lowercase(Locale.ROOT)
        return lower.contains("x-sony-arw") ||
            lower.contains("x-adobe-dng") ||
            lower.contains("x-canon-cr") ||
            lower.contains("x-nikon-nef") ||
            lower.contains("x-fuji-raf") ||
            lower.contains("x-olympus-orf") ||
            lower.contains("x-panasonic-rw") ||
            lower.contains("x-dcraw") ||
            lower.endsWith("/raw") ||
            lower.endsWith("/dng")
    }

    fun isRawUri(resolver: ContentResolver, uri: Uri, displayName: String? = null): Boolean {
        if (isRawExtension(displayName)) return true
        if (isRawExtension(uri.lastPathSegment)) return true
        val mime = try {
            resolver.getType(uri)
        } catch (_: Throwable) {
            null
        }
        return isRawMimeType(mime)
    }

    /**
     * Probe true upright full-sensor RAW dimensions without running demosaic.
     * Note: right after `openFd`, LibRaw's `width`/`height` are unrotated sensor dimensions,
     * so we swap them whenever `orientation` is `ROTATE_90` or `ROTATE_270`.
     */
    fun readFullRawDimensions(resolver: ContentResolver, uri: Uri): TargetDimensions? {
        return try {
            LibRaw().use { raw ->
                val pfd = resolver.openFileDescriptor(uri, "r") ?: return null
                val fd = pfd.detachFd()
                try { pfd.close() } catch (_: Throwable) {}
                val rc = raw.openFd(fd)
                if (rc != 0) return null
                val w = raw.width
                val h = raw.height
                if (w <= 0 || h <= 0) return null
                val flip = raw.orientation
                val swapped = flip == LibRaw.ROTATE_90 || flip == LibRaw.ROTATE_270
                if (swapped) TargetDimensions(h, w) else TargetDimensions(w, h)
            }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Decode full-resolution (or native half-size Bayer-quad when target <= 50%) RAW pixels
     * into an upright, mutable software `Bitmap.Config.ARGB_8888`.
     * Throws [RawDecodeException] with the exact LibRaw error code if decoding fails.
     */
    fun decodeRawBitmapOrThrow(
        resolver: ContentResolver,
        uri: Uri,
        target: TargetDimensions?
    ): Bitmap {
        try {
            LibRaw().use { raw ->
                val pfd = resolver.openFileDescriptor(uri, "r")
                    ?: throw RawDecodeException(-1001, "无法打开 RAW 文件描述符")
                val fd = pfd.detachFd()
                try { pfd.close() } catch (_: Throwable) {}
                val rc = raw.openFd(fd)
                if (rc != 0) {
                    throw RawDecodeException(rc, "LibRaw 打开 RAW 失败 (rc=$rc)")
                }

                val sensorW = raw.width
                val sensorH = raw.height
                if (sensorW <= 0 || sensorH <= 0) {
                    throw RawDecodeException(-1002, "LibRaw 读取传感器尺寸无效 (${sensorW}x${sensorH})")
                }
                val flip = raw.orientation
                val swapped = flip == LibRaw.ROTATE_90 || flip == LibRaw.ROTATE_270
                val uprightW = if (swapped) sensorH else sensorW
                val uprightH = if (swapped) sensorW else sensorH

                val useHalfSize = target != null &&
                    (uprightW / 2) >= target.width &&
                    (uprightH / 2) >= target.height

                // Consistent, flicker-free astrophotography RAW pipeline
                raw.setOutputBps(8)
                raw.setCameraWhiteBalance(true)
                raw.setAutoWhiteBalance(false)
                raw.setAutoBrightness(false)
                raw.setBrightness(1.0f)
                raw.setGamma(1.0 / 2.4, 12.92) // Exact IEC 61966-2-1 sRGB OETF
                raw.setOutputColorSpace(LibRaw.COLORSPACE_SRGB)
                raw.setUseCameraMatrix(LibRaw.USE_CAMERA_MATRIX_DEFAULT)
                raw.setHighlightMode(0)
                raw.setHalfSize(useHalfSize)
                raw.setQuality(if (useHalfSize) 0 else 2) // PPG (2) is crisp & fast for pinpoint stars

                val procRc = raw.dcrawProcess()
                if (procRc != 0) {
                    throw RawDecodeException(procRc, "LibRaw 去马赛克失败 (rc=$procRc)")
                }

                // Always request software mutable ARGB_8888 (never HARDWARE) so getPixels/Canvas work natively.
                // LibRaw::dcraw_process() already flips imgdata.image upright according to sizes.flip.
                return raw.getMutableBitmap(Bitmap.Config.ARGB_8888)
                    ?: throw RawDecodeException(-1003, "LibRaw 生成位图为空")
            }
        } catch (e: RawDecodeException) {
            throw e
        } catch (e: Throwable) {
            throw RawDecodeException(-1004, "LibRaw 解码异常 (${e.javaClass.simpleName})", e)
        }
    }
}
