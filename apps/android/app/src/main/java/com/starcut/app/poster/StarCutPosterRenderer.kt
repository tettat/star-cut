package com.starcut.app.poster

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.starcut.app.BuildConfig
import com.starcut.app.R
import com.starcut.app.model.StackMode
import com.starcut.app.model.StackResult
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class StarCutPosterStyle(val label: String) {
    OBSIDIAN("暗房黑金"),
    GALLERY_WHITE("策展白框")
}

data class StarCutExifSummary(
    val cameraModel: String? = null,
    val shootingParamsLine: String? = null
)

data class StarCutPosterData(
    val resultImagePath: String,
    val width: Int,
    val height: Int,
    val usedFrames: Int,
    val darkFramesUsed: Int,
    val elapsedMs: Long,
    val stackMode: StackMode,
    val exifSummary: StarCutExifSummary = StarCutExifSummary(),
    val headlines: List<String> = buildHeadlines(usedFrames, stackMode)
) {
    companion object {
        val DOWNLOAD_URL: String
            get() = BuildConfig.STARCUT_DOWNLOAD_URL
        val DOWNLOAD_SHORT_HOST: String
            get() = BuildConfig.STARCUT_DOWNLOAD_HOST_LABEL
        val DOWNLOAD_SHORT_SLUG: String
            get() = BuildConfig.STARCUT_DOWNLOAD_SLUG_LABEL

        fun fromResult(result: StackResult, exifSummary: StarCutExifSummary = StarCutExifSummary()): StarCutPosterData {
            return StarCutPosterData(
                resultImagePath = result.resultImagePath,
                width = result.width,
                height = result.height,
                usedFrames = result.usedFrames,
                darkFramesUsed = result.darkFramesUsed,
                elapsedMs = result.elapsedMs,
                stackMode = result.stackMode,
                exifSummary = exifSummary,
                headlines = buildHeadlines(result.usedFrames, result.stackMode)
            )
        }

        fun buildHeadlines(usedFrames: Int, mode: StackMode): List<String> {
            val modePhrase = when (mode) {
                StackMode.COMET -> "彗星拖尾星轨"
                StackMode.AVERAGE -> "星空降噪堆栈"
                StackMode.LIGHTEN -> "经典星轨堆栈"
            }
            return listOf(
                "把一整夜的星河旋转，收进这一帧",
                "$usedFrames 帧星空直出，定格地球自转的弧线",
                "手机离线直出 · $modePhrase",
                "夜色漫长，每一颗星都留下了轨迹"
            )
        }

        fun formatElapsedLabel(elapsedMs: Long): String {
            val sec = elapsedMs / 1000.0
            return when {
                sec < 10.0 -> String.format(Locale.US, "%.1fs", sec)
                sec < 60.0 -> "${sec.roundToInt()}s"
                else -> "${(elapsedMs / 60000L)}m${((elapsedMs / 1000L) % 60L)}s"
            }
        }

        fun formatExifSummary(
            make: String?,
            model: String?,
            focalLength35mm: String?,
            focalLengthRaw: String?,
            fNumberRaw: String?,
            exposureRaw: String?,
            isoRaw: String?
        ): StarCutExifSummary {
            val cleanModel = cleanCameraLabel(make, model)
            val focalStr = formatFocalLength(focalLength35mm, focalLengthRaw)
            val apertureStr = formatAperture(fNumberRaw)
            val shutterStr = formatExposure(exposureRaw)
            val isoStr = isoRaw?.trim()?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }?.let { "ISO $it" }
            val parts = listOfNotNull(cleanModel, focalStr, apertureStr, shutterStr, isoStr)
            return StarCutExifSummary(
                cameraModel = cleanModel,
                shootingParamsLine = parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
            )
        }

        private fun cleanCameraLabel(make: String?, model: String?): String? {
            val m = model?.trim()?.takeIf { it.isNotEmpty() }
            val mk = make?.trim()?.takeIf { it.isNotEmpty() }
            return when {
                m != null && mk != null && !m.startsWith(mk, ignoreCase = true) -> "$mk $m"
                m != null -> m
                mk != null -> mk
                else -> null
            }?.take(28)
        }

        private fun formatFocalLength(focal35: String?, focalRaw: String?): String? {
            val f35 = focal35?.trim()?.toDoubleOrNull()?.takeIf { it > 0.0 }
            if (f35 != null) return "${f35.roundToInt()}mm"
            val raw = parseRational(focalRaw)?.takeIf { it > 0.0 } ?: return null
            return "${raw.roundToInt()}mm"
        }

        private fun formatAperture(raw: String?): String? {
            val v = parseRational(raw)?.takeIf { it > 0.0 } ?: return null
            val formatted = if (v >= 10.0) String.format(Locale.US, "%.0f", v) else String.format(Locale.US, "%.1f", v)
            return "f/$formatted"
        }

        private fun formatExposure(raw: String?): String? {
            val sec = parseRational(raw)?.takeIf { it > 0.0 } ?: return null
            return when {
                sec >= 1.0 -> {
                    val r = sec.roundToInt()
                    if (kotlin.math.abs(sec - r) < 0.05) "${r}s" else String.format(Locale.US, "%.1fs", sec)
                }
                else -> {
                    val denom = (1.0 / sec).roundToInt().coerceAtLeast(1)
                    "1/${denom}s"
                }
            }
        }

        private fun parseRational(raw: String?): Double? {
            val s = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            if ('/' in s) {
                val parts = s.split('/', limit = 2)
                val num = parts.getOrNull(0)?.toDoubleOrNull() ?: return null
                val den = parts.getOrNull(1)?.toDoubleOrNull() ?: return null
                if (den == 0.0) return null
                return num / den
            }
            return s.toDoubleOrNull()
        }
    }
}

/**
 * Renders 1080×1440 (3:4 Xiaohongshu & WeChat golden ratio) astrophotography gallery posters
 * with full uncropped star-trail presentation, real stack/EXIF telemetry, and a razor-sharp
 * pure-Kotlin QR code linking to StarCut's download page.
 */
object StarCutPosterRenderer {
    const val WIDTH = 1080
    const val HEIGHT = 1440

    private val boldTypeface: Typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    private val regularTypeface: Typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    private val monoBoldTypeface: Typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)

    private data class Palette(
        val bgTop: Int,
        val bgBottom: Int,
        val outerBorder: Int,
        val cardBg: Int,
        val cardBorder: Int,
        val photoMatBg: Int,
        val titleColor: Int,
        val bodyColor: Int,
        val mutedColor: Int,
        val accentGold: Int,
        val accentGoldSoft: Int,
        val accentBlue: Int,
        val accentBlueSoft: Int,
        val pillDarkBg: Int,
        val pillDarkText: Int,
        val dividerColor: Int,
        val qrDockBg: Int,
        val qrDockBorder: Int,
        val qrTitleColor: Int,
        val qrUrlColor: Int
    )

    private val OBSIDIAN_PALETTE = Palette(
        bgTop = 0xFF0A0D14.toInt(),
        bgBottom = 0xFF0F141F.toInt(),
        outerBorder = 0xFF232B39.toInt(),
        cardBg = 0xFF141A25.toInt(),
        cardBorder = 0xFF273041.toInt(),
        photoMatBg = 0xFF07090E.toInt(),
        titleColor = 0xFFF4F6FA.toInt(),
        bodyColor = 0xFFCBD4E2.toInt(),
        mutedColor = 0xFF8893A5.toInt(),
        accentGold = 0xFFE8C382.toInt(),
        accentGoldSoft = 0xFF2D2518.toInt(),
        accentBlue = 0xFF8CC4F5.toInt(),
        accentBlueSoft = 0xFF19283A.toInt(),
        pillDarkBg = 0xFF1A2230.toInt(),
        pillDarkText = 0xFFE8C382.toInt(),
        dividerColor = 0xFF232B3A.toInt(),
        qrDockBg = 0xFF151C28.toInt(),
        qrDockBorder = 0xFF2C3648.toInt(),
        qrTitleColor = 0xFFF4F6FA.toInt(),
        qrUrlColor = 0xFF8CC4F5.toInt()
    )

    private val GALLERY_WHITE_PALETTE = Palette(
        bgTop = 0xFFFCFBF8.toInt(),
        bgBottom = 0xFFF5F3EC.toInt(),
        outerBorder = 0xFFE2DED4.toInt(),
        cardBg = 0xFFFFFFFF.toInt(),
        cardBorder = 0xFFE3DFD6.toInt(),
        photoMatBg = 0xFF0D1016.toInt(),
        titleColor = 0xFF151922.toInt(),
        bodyColor = 0xFF3E4654.toInt(),
        mutedColor = 0xFF727B8A.toInt(),
        accentGold = 0xFF9C7228.toInt(),
        accentGoldSoft = 0xFFF7EFE0.toInt(),
        accentBlue = 0xFF255F99.toInt(),
        accentBlueSoft = 0xFFEAF2FA.toInt(),
        pillDarkBg = 0xFF151922.toInt(),
        pillDarkText = 0xFFF5E6C8.toInt(),
        dividerColor = 0xFFE4E0D7.toInt(),
        qrDockBg = 0xFFFFFFFF.toInt(),
        qrDockBorder = 0xFFDFDBD2.toInt(),
        qrTitleColor = 0xFF151922.toInt(),
        qrUrlColor = 0xFF255F99.toInt()
    )

    fun extractCameraExifSummary(context: Context, uriString: String?): StarCutExifSummary {
        if (uriString.isNullOrBlank()) return StarCutExifSummary()
        return runCatching {
            val uri = Uri.parse(uriString)
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val exif = ExifInterface(stream)
                StarCutPosterData.formatExifSummary(
                    make = exif.getAttribute(ExifInterface.TAG_MAKE),
                    model = exif.getAttribute(ExifInterface.TAG_MODEL),
                    focalLength35mm = exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM),
                    focalLengthRaw = exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH),
                    fNumberRaw = exif.getAttribute(ExifInterface.TAG_F_NUMBER),
                    exposureRaw = exif.getAttribute(ExifInterface.TAG_EXPOSURE_TIME),
                    isoRaw = exif.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)
                )
            } ?: StarCutExifSummary()
        }.getOrDefault(StarCutExifSummary())
    }

    fun renderPoster(
        context: Context,
        data: StarCutPosterData,
        style: StarCutPosterStyle = StarCutPosterStyle.OBSIDIAN,
        headlineIndex: Int = 0
    ): Bitmap {
        val pal = if (style == StarCutPosterStyle.OBSIDIAN) OBSIDIAN_PALETTE else GALLERY_WHITE_PALETTE
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val photoBitmap = decodeBoundedBitmap(data.resultImagePath, 1920)
        val iconBitmap = decodeDrawable(context, R.drawable.starcut_icon_imagegen)
        val qrMatrix = StarCutQrEncoder.encode(StarCutPosterData.DOWNLOAD_URL)
        val qrBitmap = StarCutQrEncoder.renderToBitmap(
            matrix = qrMatrix,
            pixelSize = 330,
            quietZoneModules = 3,
            darkColor = 0xFF10141C.toInt(),
            lightColor = Color.WHITE
        )

        try {
            drawBackground(canvas, pal, style)
            drawTopHeader(canvas, data, pal)
            val photoBottom = drawHeroPhoto(canvas, photoBitmap, data, pal, style)
            drawEditorialSection(canvas, data, headlineIndex, photoBottom, pal)
            drawFooterWithQr(canvas, iconBitmap, qrBitmap, pal)
        } finally {
            photoBitmap?.recycle()
            iconBitmap?.recycle()
            qrBitmap.recycle()
        }

        return bitmap
    }

    private fun drawBackground(canvas: Canvas, pal: Palette, posterStyle: StarCutPosterStyle) {
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 0f, HEIGHT.toFloat(),
                pal.bgTop, pal.bgBottom,
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), bgPaint)

        if (posterStyle == StarCutPosterStyle.OBSIDIAN) {
            // Subtle celestial starlight glow behind hero frame
            val glowBlue = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    WIDTH * 0.22f, HEIGHT * 0.22f, 520f,
                    intArrayOf(Color.argb(46, 140, 196, 245), Color.TRANSPARENT),
                    floatArrayOf(0f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT * 0.7f, glowBlue)

            val glowGold = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    WIDTH * 0.84f, HEIGHT * 0.62f, 440f,
                    intArrayOf(Color.argb(34, 232, 195, 130), Color.TRANSPARENT),
                    floatArrayOf(0f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, HEIGHT * 0.2f, WIDTH.toFloat(), HEIGHT.toFloat(), glowGold)
        }

        val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = pal.outerBorder
        }
        canvas.drawRoundRect(RectF(24f, 24f, WIDTH - 24f, HEIGHT - 24f), 26f, 26f, framePaint)
    }

    private fun drawTopHeader(canvas: Canvas, data: StarCutPosterData, pal: Palette) {
        val badgeRect = drawPill(
            canvas = canvas,
            left = 48f,
            top = 50f,
            text = "✦ STARCUT · 星轨成片",
            bgColor = pal.pillDarkBg,
            textColor = pal.pillDarkText,
            textSize = 22f,
            padH = 20f,
            padV = 10f,
            borderColor = pal.cardBorder
        )

        drawPill(
            canvas = canvas,
            left = badgeRect.right + 12f,
            top = 50f,
            text = data.stackMode.label,
            bgColor = pal.accentBlueSoft,
            textColor = pal.accentBlue,
            textSize = 22f,
            padH = 18f,
            padV = 10f
        )

        val specText = "${data.width} × ${data.height}"
        val specPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = monoBoldTypeface
            textSize = 21f
            color = pal.mutedColor
            textAlign = Paint.Align.RIGHT
        }
        canvas.drawText(specText, WIDTH - 50f, 82f, specPaint)
    }

    /**
     * Draws the full uncropped star-trail artwork inside an aspect-aware gallery frame
     * (y = 114 .. 968) so neither landscape nor portrait star trails lose a single star.
     */
    private fun drawHeroPhoto(
        canvas: Canvas,
        photo: Bitmap?,
        data: StarCutPosterData,
        pal: Palette,
        posterStyle: StarCutPosterStyle
    ): Float {
        val areaLeft = 48f
        val areaTop = 116f
        val areaMaxW = WIDTH - 96f
        val hasExifLine = !data.exifSummary.shootingParamsLine.isNullOrBlank()
        val areaMaxH = if (hasExifLine) 812f else 846f

        val srcW = (photo?.width ?: data.width).coerceAtLeast(1).toFloat()
        val srcH = (photo?.height ?: data.height).coerceAtLeast(1).toFloat()
        val scale = min(areaMaxW / srcW, areaMaxH / srcH)
        val drawW = srcW * scale
        val drawH = srcH * scale

        val framePad = 14f
        val outerW = min(areaMaxW, drawW + framePad * 2f)
        val outerH = min(areaMaxH, drawH + framePad * 2f)
        val outerLeft = areaLeft + (areaMaxW - outerW) / 2f
        val outerTop = areaTop + (areaMaxH - outerH) / 2f
        val outerRect = RectF(outerLeft, outerTop, outerLeft + outerW, outerTop + outerH)

        // Subtle gallery shadow
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (posterStyle == StarCutPosterStyle.OBSIDIAN) Color.argb(120, 0, 0, 0) else Color.argb(38, 16, 20, 30)
        }
        canvas.drawRoundRect(
            RectF(outerRect.left + 4f, outerRect.top + 10f, outerRect.right + 4f, outerRect.bottom + 14f),
            24f,
            24f,
            shadowPaint
        )

        drawCard(canvas, outerRect, 22f, pal.photoMatBg, pal.cardBorder, 2f)

        val imgRect = RectF(
            outerRect.left + framePad,
            outerRect.top + framePad,
            outerRect.right - framePad,
            outerRect.bottom - framePad
        )
        if (photo != null) {
            canvas.save()
            val clip = Path().apply { addRoundRect(imgRect, 14f, 14f, Path.Direction.CW) }
            canvas.clipPath(clip)
            val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(photo, null, imgRect, imgPaint)
            canvas.restore()
        }

        // Optional crisp monospace camera EXIF bar directly below artwork
        if (hasExifLine) {
            val exifY = outerRect.bottom + 34f
            val exifPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = monoBoldTypeface
                textSize = 20f
                color = pal.mutedColor
                textAlign = Paint.Align.CENTER
            }
            val line = ellipsize(data.exifSummary.shootingParamsLine!!, exifPaint, areaMaxW - 24f)
            canvas.drawText(line, WIDTH / 2f, exifY, exifPaint)
            return max(outerRect.bottom + 48f, 964f)
        }

        return max(outerRect.bottom + 24f, 964f)
    }

    private fun drawEditorialSection(
        canvas: Canvas,
        data: StarCutPosterData,
        headlineIndex: Int,
        topBoundary: Float,
        pal: Palette
    ) {
        val headlines = data.headlines.ifEmpty { StarCutPosterData.buildHeadlines(data.usedFrames, data.stackMode) }
        val idx = ((headlineIndex % headlines.size) + headlines.size) % headlines.size
        val headline = headlines[idx]

        // Editorial headline centered neatly above metric strip
        val headlineTop = topBoundary.coerceIn(958f, 992f)
        drawAutoFitWrappedText(
            canvas = canvas,
            text = headline,
            left = 54f,
            top = headlineTop,
            maxWidth = WIDTH - 108f,
            maxHeight = 72f,
            maxTextSize = 40f,
            minTextSize = 28f,
            color = pal.titleColor,
            maxLines = 2,
            align = Paint.Align.CENTER
        )

        // 4 Clean Astrophotography Telemetry Cards
        val kpiTop = 1082f
        val kpiHeight = 96f
        val kpiGap = 14f
        val kpiWidth = (WIDTH - 96f - kpiGap * 3f) / 4f

        val fourthVal = if (data.darkFramesUsed > 0) {
            "${data.darkFramesUsed} 张"
        } else {
            StarCutPosterData.formatElapsedLabel(data.elapsedMs)
        }
        val fourthLbl = if (data.darkFramesUsed > 0) "暗场降噪" else "堆栈耗时"

        val kpis = listOf(
            Triple("${data.usedFrames} 帧", "有效星轨原片", pal.accentGold),
            Triple(data.stackMode.label, "堆栈算法", pal.accentBlue),
            Triple("${(data.width.toLong() * data.height.toLong() / 100_000L) / 10.0}MP", "成片像素", pal.titleColor),
            Triple(fourthVal, fourthLbl, pal.accentGold)
        )

        kpis.forEachIndexed { i, (value, label, accent) ->
            val left = 48f + i * (kpiWidth + kpiGap)
            val rect = RectF(left, kpiTop, left + kpiWidth, kpiTop + kpiHeight)
            drawCard(canvas, rect, 18f, pal.cardBg, pal.cardBorder, 1.8f)

            val valPaint = textPaint(31f, accent, bold = true).apply {
                textAlign = Paint.Align.CENTER
                fontFeatureSettings = "tnum"
            }
            fitTextSize(valPaint, value, kpiWidth - 20f, 31f, 20f)
            canvas.drawText(value, rect.centerX(), rect.top + 47f, valPaint)

            val lblPaint = textPaint(19f, pal.mutedColor, bold = false).apply {
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText(label, rect.centerX(), rect.top + 78f, lblPaint)
        }
    }

    private fun drawFooterWithQr(
        canvas: Canvas,
        iconBitmap: Bitmap?,
        qrBitmap: Bitmap,
        pal: Palette
    ) {
        val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = pal.dividerColor
            strokeWidth = 2f
        }
        canvas.drawLine(48f, 1212f, WIDTH - 48f, 1212f, dividerPaint)

        // Left: App Icon + StarCut Brand Lockup
        val iconRect = RectF(54f, 1248f, 162f, 1356f)
        if (iconBitmap != null) {
            canvas.save()
            val clip = Path().apply { addRoundRect(iconRect, 24f, 24f, Path.Direction.CW) }
            canvas.clipPath(clip)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(iconBitmap, null, iconRect, paint)
            canvas.restore()
            val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2f
                color = pal.cardBorder
            }
            canvas.drawRoundRect(iconRect, 24f, 24f, border)
        } else {
            drawCard(canvas, iconRect, 24f, pal.accentBlueSoft, pal.accentBlue, 2f)
        }

        val titlePaint = textPaint(38f, pal.titleColor, bold = true)
        canvas.drawText("StarCut", 184f, 1292f, titlePaint)

        val pillLeft = 184f + titlePaint.measureText("StarCut") + 14f
        drawPill(
            canvas = canvas,
            left = pillLeft,
            top = 1258f,
            text = "星轨合成",
            bgColor = pal.accentGoldSoft,
            textColor = pal.accentGold,
            textSize = 18f,
            padH = 12f,
            padV = 6f
        )

        val subPaint = textPaint(22f, pal.mutedColor, bold = false)
        canvas.drawText(
            ellipsize("手机端专业星轨堆栈 · 彗星拖尾 / RAW 直出", subPaint, 456f),
            184f,
            1338f,
            subPaint
        )

        // Right: QR Download Dock with crisp white QR backing (scannable in both dark & white themes!)
        val qrDockRect = RectF(664f, 1232f, WIDTH - 48f, 1378f)
        drawCard(canvas, qrDockRect, 20f, pal.qrDockBg, pal.qrDockBorder, 2f)

        val scanTitle = textPaint(24f, pal.qrTitleColor, bold = true)
        canvas.drawText("扫码下载同款", qrDockRect.left + 18f, qrDockRect.top + 52f, scanTitle)

        val urlPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = monoBoldTypeface
            textSize = 17f
            color = pal.qrUrlColor
        }
        canvas.drawText(StarCutPosterData.DOWNLOAD_SHORT_HOST, qrDockRect.left + 18f, qrDockRect.top + 86f, urlPaint)
        canvas.drawText(StarCutPosterData.DOWNLOAD_SHORT_SLUG, qrDockRect.left + 18f, qrDockRect.top + 110f, urlPaint)

        // Always draw crisp pure-white backing card behind QR for maximum scanner contrast
        val qrBackingSize = 124
        val qrBackingRight = qrDockRect.right - 11f
        val qrBackingTop = qrDockRect.centerY() - qrBackingSize / 2f
        val qrBackingRect = RectF(
            qrBackingRight - qrBackingSize,
            qrBackingTop,
            qrBackingRight,
            qrBackingTop + qrBackingSize
        )
        drawCard(canvas, qrBackingRect, 12f, Color.WHITE, Color.TRANSPARENT, 0f)

        val qrInset = 4
        val qrDest = Rect(
            qrBackingRect.left.toInt() + qrInset,
            qrBackingRect.top.toInt() + qrInset,
            qrBackingRect.right.toInt() - qrInset,
            qrBackingRect.bottom.toInt() - qrInset
        )
        val sharpQrPaint = Paint().apply {
            isFilterBitmap = false
            isAntiAlias = false
            isDither = false
        }
        canvas.drawBitmap(qrBitmap, null, qrDest, sharpQrPaint)
    }

    private fun decodeBoundedBitmap(path: String, maxLongEdge: Int): Bitmap? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            val longEdge = max(bounds.outWidth, bounds.outHeight)
            if (longEdge <= 0) return null
            var sample = 1
            while (longEdge / sample > maxLongEdge) sample *= 2
            BitmapFactory.decodeFile(
                path,
                BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
            )
        }.getOrNull()
    }

    private fun decodeDrawable(context: Context, resId: Int): Bitmap? {
        val opts = BitmapFactory.Options().apply { inScaled = false }
        return runCatching { BitmapFactory.decodeResource(context.resources, resId, opts) }.getOrNull()
    }

    private fun textPaint(size: Float, color: Int, bold: Boolean): Paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size
            this.color = color
            typeface = if (bold) boldTypeface else regularTypeface
        }

    private fun drawCard(
        canvas: Canvas,
        rect: RectF,
        radius: Float,
        fillColor: Int,
        borderColor: Int,
        borderWidth: Float
    ) {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fillColor }
        canvas.drawRoundRect(rect, radius, radius, fill)
        if (borderWidth > 0f && borderColor != Color.TRANSPARENT) {
            val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = borderWidth
                color = borderColor
            }
            canvas.drawRoundRect(rect, radius, radius, stroke)
        }
    }

    private fun drawPill(
        canvas: Canvas,
        left: Float,
        top: Float,
        text: String,
        bgColor: Int,
        textColor: Int,
        textSize: Float,
        padH: Float,
        padV: Float,
        borderColor: Int? = null
    ): RectF {
        val paint = textPaint(textSize, textColor, bold = true)
        val textW = paint.measureText(text)
        val fm = paint.fontMetrics
        val textH = fm.descent - fm.ascent
        val rect = RectF(left, top, left + textW + padH * 2f, top + textH + padV * 2f)
        drawCard(
            canvas = canvas,
            rect = rect,
            radius = rect.height() / 2f,
            fillColor = bgColor,
            borderColor = borderColor ?: Color.TRANSPARENT,
            borderWidth = if (borderColor != null) 1.5f else 0f
        )
        val baseline = rect.centerY() - (fm.ascent + fm.descent) / 2f
        canvas.drawText(text, left + padH, baseline, paint)
        return rect
    }

    private fun fitTextSize(
        paint: Paint,
        text: String,
        maxWidth: Float,
        maxSize: Float,
        minSize: Float
    ) {
        var size = maxSize
        paint.textSize = size
        while (size > minSize && paint.measureText(text) > maxWidth) {
            size -= 2f
            paint.textSize = size
        }
    }

    private fun ellipsize(text: String, paint: Paint, maxWidth: Float): String {
        if (paint.measureText(text) <= maxWidth) return text
        val suffix = "…"
        var end = text.length
        while (end > 1 && paint.measureText(text.substring(0, end) + suffix) > maxWidth) {
            end--
        }
        return text.substring(0, end) + suffix
    }

    private fun drawAutoFitWrappedText(
        canvas: Canvas,
        text: String,
        left: Float,
        top: Float,
        maxWidth: Float,
        maxHeight: Float,
        maxTextSize: Float,
        minTextSize: Float,
        color: Int,
        maxLines: Int,
        align: Paint.Align
    ) {
        val paint = textPaint(maxTextSize, color, bold = true).apply { textAlign = align }
        var size = maxTextSize
        var lines = wrapText(text, paint, maxWidth)
        while (size > minTextSize) {
            paint.textSize = size
            lines = wrapText(text, paint, maxWidth)
            if (lines.size <= maxLines && lines.size * paint.fontSpacing <= maxHeight) break
            size = (size - 2f).coerceAtLeast(minTextSize)
        }
        paint.textSize = size
        lines = wrapText(text, paint, maxWidth)
        val finalLines = if (lines.size > maxLines) {
            lines.take(maxLines - 1) + ellipsize(lines.drop(maxLines - 1).joinToString(""), paint, maxWidth)
        } else {
            lines
        }
        val lineHeight = paint.fontSpacing
        val totalH = finalLines.size * lineHeight
        val startTop = top + ((maxHeight - totalH).coerceAtLeast(0f) / 2f)
        val x = when (align) {
            Paint.Align.CENTER -> left + maxWidth / 2f
            Paint.Align.RIGHT -> left + maxWidth
            else -> left
        }
        val fm = paint.fontMetrics
        finalLines.forEachIndexed { idx, line ->
            val baseline = startTop + idx * lineHeight - fm.ascent
            canvas.drawText(line, x, baseline, paint)
        }
    }

    private fun wrapText(text: String, paint: Paint, maxWidth: Float): List<String> {
        if (text.isEmpty()) return listOf("")
        if (paint.measureText(text) <= maxWidth) return listOf(text)
        val lines = ArrayList<String>()
        var start = 0
        while (start < text.length) {
            val count = paint.breakText(text, start, text.length, true, maxWidth, null).coerceAtLeast(1)
            lines.add(text.substring(start, start + count))
            start += count
        }
        return lines
    }
}
