package com.starcut.app.model

import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Extract a concise uppercase format badge for non-JPG files (e.g. ARW, DNG, PNG, HEIF). */
fun formatBadgeForName(displayName: String): String? {
    val dot = displayName.lastIndexOf('.')
    if (dot < 0 || dot >= displayName.lastIndex) return null
    val ext = displayName.substring(dot + 1).trim().uppercase(Locale.ROOT)
    return when (ext) {
        "", "JPG", "JPEG", "JPE" -> null
        "HEIC", "HEIF" -> "HEIF"
        "TIF", "TIFF" -> "TIFF"
        else -> ext.take(5)
    }
}

data class StarFrame(
    val id: Long,
    val uriString: String,
    val displayName: String,
    val width: Int = 0,
    val height: Int = 0,
    val sizeBytes: Long = 0L,
    val dateTakenMs: Long = 0L,
    val dateModifiedSec: Long = 0L,
    val excluded: Boolean = false,
    val meanLuma: Float? = null,
    val highlightRatio: Float? = null,
    val anomalyScore: Float = 0f,
    val anomalyFlag: Boolean = false,
    val anomalyReason: String? = null
) {
    val formatBadge: String?
        get() = formatBadgeForName(displayName)

    val sortTimeMs: Long
        get() = when {
            dateTakenMs > 0L -> dateTakenMs
            dateModifiedSec > 0L -> dateModifiedSec * 1000L
            else -> 0L
        }
}

enum class StackMode(val label: String, val subtitle: String) {
    LIGHTEN("经典变亮", "逐像素取最亮，画出连续干净星轨"),
    COMET("彗星拖尾", "星轨渐隐带方向感，视觉冲击力强"),
    AVERAGE("均值堆栈", "压低随机噪点，适合地景或降噪测试")
}

enum class CometDirection(val label: String) {
    FORWARD("正向渐亮"),
    REVERSE("反向渐隐")
}

enum class ScalePreset(val label: String, val shortLabel: String, val maxLongEdge: Int?, val scaleFactor: Float?) {
    ORIGINAL("原图尺寸", "原尺寸", null, 1.0f),
    HALF("像素减半 (50%)", "减半 50%", null, 0.5f),
    UHD_4K("4K 长边 (3840)", "4K", 3840, null),
    QHD_2K("2K 长边 (2048)", "2K", 2048, null),
    CUSTOM("自定义长边", "自定义", null, null)
}

enum class TempCacheFormat(val label: String, val subtitle: String) {
    JPEG_95("JPG 95% 临时小图", "体积小速度快，合成后自动清除"),
    PNG_LOSSLESS("PNG 无损临时小图", "无二次压缩，适合后期深度拉曲线"),
    STREAM_DIRECT("直接流式处理", "不写临时小图，省存储空间")
}

enum class OutputFormat(val label: String, val mimeType: String, val extension: String) {
    JPEG("JPEG", "image/jpeg", "jpg"),
    PNG("PNG 无损", "image/png", "png")
}

enum class ForegroundMode(val label: String, val subtitle: String) {
    NONE("不单独处理", "全画面按统一星轨模式合成"),
    MEAN_DENOISE("地景均值降噪", "自动取地景均值压噪，平滑融合星空"),
    CLEAN_FRAME("指定干净地景", "选一张无车灯/干扰的底图保护地景")
}

/**
 * Unified darkroom pre-processing adjustments applied identically to every frame
 * before star-trail stacking. All values default to 0 (identity / zero-overhead bypass).
 */
data class PreprocessAdjustments(
    val exposure: Float = 0f,      // -3.0 .. +3.0 EV
    val contrast: Float = 0f,      // -100 .. +100
    val highlights: Float = 0f,    // -100 .. +100
    val shadows: Float = 0f,       // -100 .. +100
    val whites: Float = 0f,        // -100 .. +100
    val blacks: Float = 0f,        // -100 .. +100
    val temperature: Float = 0f,   // -100 .. +100 (cool <-> warm)
    val tint: Float = 0f,          // -100 .. +100 (green <-> magenta)
    val dehaze: Float = 0f,        // 0 .. +100 (light pollution / sky haze reduction)
    val saturation: Float = 0f,    // -100 .. +100
    val vibrance: Float = 0f       // -100 .. +100
) {
    val isIdentity: Boolean
        get() = exposure == 0f && contrast == 0f && highlights == 0f && shadows == 0f &&
            whites == 0f && blacks == 0f && temperature == 0f && tint == 0f &&
            dehaze == 0f && saturation == 0f && vibrance == 0f

    companion object {
        val IDENTITY = PreprocessAdjustments()

        val ASTRO_BRIGHT = PreprocessAdjustments(
            exposure = 0.45f,
            contrast = 14f,
            shadows = 20f,
            whites = 12f,
            temperature = -8f,
            vibrance = 14f
        )

        val DEHAZE_NIGHT = PreprocessAdjustments(
            exposure = 0.15f,
            contrast = 18f,
            highlights = -12f,
            blacks = -14f,
            temperature = -14f,
            dehaze = 24f,
            vibrance = 10f
        )

        val COOL_STARLIGHT = PreprocessAdjustments(
            exposure = 0.25f,
            contrast = 12f,
            highlights = -8f,
            shadows = 12f,
            temperature = -22f,
            tint = 6f,
            vibrance = 16f
        )
    }
}

enum class AstroPreset(val label: String, val adjustments: PreprocessAdjustments) {
    ORIGINAL("原片", PreprocessAdjustments.IDENTITY),
    BRIGHT_SKY("星空提亮", PreprocessAdjustments.ASTRO_BRIGHT),
    DEHAZE("去光害", PreprocessAdjustments.DEHAZE_NIGHT),
    COOL_STAR("冷峻星光", PreprocessAdjustments.COOL_STARLIGHT)
}

data class StackConfig(
    val mode: StackMode = StackMode.LIGHTEN,
    val cometLength: Float = 0.72f,          // 0.15 (short sharp comet) .. 0.96 (long silky trail)
    val cometDirection: CometDirection = CometDirection.FORWARD,
    val gapFillingEnabled: Boolean = false,
    val gapFillThreshold: Float = 0.08f,     // 0.02 .. 0.35
    val darkFrameSubtraction: Boolean = true,
    val foregroundMode: ForegroundMode = ForegroundMode.NONE,
    val horizonPosition: Float = 0.68f,      // 0.15 .. 0.90 from top of image
    val horizonFeather: Float = 0.10f,       // 0.02 .. 0.30 transition band
    val scalePreset: ScalePreset = ScalePreset.HALF,
    val customMaxEdge: Int = 3000,
    val tempCacheFormat: TempCacheFormat = TempCacheFormat.JPEG_95,
    val preprocess: PreprocessAdjustments = PreprocessAdjustments.IDENTITY,
    val outputFormat: OutputFormat = OutputFormat.JPEG,
    val outputJpegQuality: Int = 95,
    val exportTimelapse: Boolean = false,
    val timelapseFps: Int = 24,
    val timelapseMaxLongEdge: Int = 1920
)

data class TargetDimensions(val width: Int, val height: Int) {
    val megapixels: Float get() = (width.toLong() * height.toLong()) / 1_000_000f
}

/**
 * Resolve exact target stacking dimensions from a source image size and ScalePreset.
 * Always produces even dimensions >= 64 (so video encoders and alignment stay happy).
 */
fun resolveTargetDimensions(
    sourceWidth: Int,
    sourceHeight: Int,
    preset: ScalePreset,
    customMaxEdge: Int
): TargetDimensions {
    val sw = sourceWidth.coerceAtLeast(2)
    val sh = sourceHeight.coerceAtLeast(2)
    val longEdge = max(sw, sh)
    val scale = when (preset) {
        ScalePreset.ORIGINAL -> 1.0f
        ScalePreset.HALF -> 0.5f
        ScalePreset.UHD_4K -> min(1.0f, 3840f / longEdge)
        ScalePreset.QHD_2K -> min(1.0f, 2048f / longEdge)
        ScalePreset.CUSTOM -> min(1.0f, customMaxEdge.coerceIn(512, 8192).toFloat() / longEdge)
    }
    var tw = (sw * scale).roundToInt().coerceAtLeast(2)
    var th = (sh * scale).roundToInt().coerceAtLeast(2)
    // Round to even pixel counts for clean scaling & H.264 alignment
    if (tw > 2 && tw % 2 != 0) tw -= 1
    if (th > 2 && th % 2 != 0) th -= 1
    return TargetDimensions(tw, th)
}

enum class StackPhase(val label: String) {
    IDLE("就绪"),
    PREPARING("校验序列尺寸"),
    DARK_MASTER("合成暗场降噪帧"),
    PREPROCESSING("批量缩放与预处理"),
    STACKING("星轨流式堆栈中"),
    GAP_FILLING("断轨智能填补"),
    FOREGROUND_BLEND("地景平滑融合"),
    FINALIZING_VIDEO("封装星轨生长视频"),
    SAVING("写入合成结果"),
    CLEANING("清理临时小图缓存"),
    DONE("合成完成"),
    CANCELLED("已取消"),
    FAILED("合成失败")
}

data class StackProgress(
    val phase: StackPhase = StackPhase.IDLE,
    val currentFrame: Int = 0,
    val totalFrames: Int = 0,
    val overallProgress: Float = 0f,
    val elapsedMs: Long = 0L,
    val etaMs: Long? = null,
    val detail: String = "",
    val previewFilePath: String? = null,
    val previewRevision: Int = 0
)

data class StackResult(
    val jobId: String,
    val resultImagePath: String,
    val compareFramePath: String?,
    val timelapseVideoPath: String?,
    val width: Int,
    val height: Int,
    val usedFrames: Int,
    val excludedFrames: Int,
    val darkFramesUsed: Int,
    val elapsedMs: Long,
    val tempBytesCleaned: Long,
    val outputFormat: OutputFormat,
    val firstFrameUri: String,
    val stackMode: StackMode = StackMode.LIGHTEN,
    val savedGalleryUri: String? = null,
    val savedVideoUri: String? = null
)
