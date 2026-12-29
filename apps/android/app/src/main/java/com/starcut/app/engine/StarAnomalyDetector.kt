package com.starcut.app.engine

import android.content.ContentResolver
import android.graphics.Bitmap
import android.net.Uri
import com.starcut.app.model.StarFrame
import com.starcut.app.picker.loadFastThumbnail
import kotlin.math.abs
import kotlin.math.max

/**
 * Pure statistical luminance metrics for a single frame.
 */
data class FrameLumaMetrics(
    val meanLuma: Float,
    val highlightRatio: Float,   // fraction of pixels with luma > 0.78
    val p95Luma: Float
)

/**
 * Detects sudden brightness spikes in a star-trail sequence caused by passing car headlights,
 * flashlights, airplane landing lights, or bright clouds using robust Median + MAD statistics.
 */
object StarAnomalyDetector {
    fun measurePixels(pixels: IntArray): FrameLumaMetrics {
        if (pixels.isEmpty()) return FrameLumaMetrics(0f, 0f, 0f)
        val hist = IntArray(256)
        var sum = 0.0
        var bright = 0
        for (argb in pixels) {
            val r = (argb ushr 16) and 0xFF
            val g = (argb ushr 8) and 0xFF
            val b = argb and 0xFF
            val y = (r * 54 + g * 183 + b * 19) ushr 8
            hist[y]++
            sum += y
            if (y >= 200) bright++
        }
        val n = pixels.size
        val target95 = (n * 0.95).toInt().coerceIn(0, n - 1)
        var acc = 0
        var p95 = 0
        for (v in 0..255) {
            acc += hist[v]
            if (acc > target95) {
                p95 = v
                break
            }
        }
        return FrameLumaMetrics(
            meanLuma = (sum / (n * 255.0)).toFloat(),
            highlightRatio = bright.toFloat() / n.toFloat(),
            p95Luma = p95 / 255f
        )
    }

    /**
     * Given measured metrics across a frame list, computes robust z-scores and marks
     * suspiciously bright frames so the user can review or exclude them in one tap.
     */
    fun classifySequence(
        frames: List<StarFrame>,
        metricsById: Map<Long, FrameLumaMetrics>
    ): List<StarFrame> {
        if (frames.size < 4 || metricsById.size < 4) {
            return frames.map { f ->
                val m = metricsById[f.id]
                if (m != null) f.copy(meanLuma = m.meanLuma, highlightRatio = m.highlightRatio) else f
            }
        }

        val means = metricsById.values.map { it.meanLuma }
        val highs = metricsById.values.map { it.highlightRatio }
        val p95s = metricsById.values.map { it.p95Luma }

        val medMean = median(means)
        val madMean = max(medianAbsDev(means, medMean) * 1.4826f, 0.012f)

        val medHigh = median(highs)
        val madHigh = max(medianAbsDev(highs, medHigh) * 1.4826f, 0.004f)

        val medP95 = median(p95s)
        val madP95 = max(medianAbsDev(p95s, medP95) * 1.4826f, 0.020f)

        return frames.map { frame ->
            val m = metricsById[frame.id] ?: return@map frame
            val zMean = (m.meanLuma - medMean) / madMean
            val zHigh = (m.highlightRatio - medHigh) / madHigh
            val zP95 = (m.p95Luma - medP95) / madP95
            val score = max(zMean, max(zHigh * 0.9f, zP95 * 0.85f))

            val flag: Boolean
            val reason: String?
            when {
                zHigh >= 4.2f && (m.highlightRatio - medHigh) >= 0.012f -> {
                    flag = true
                    reason = "局部强光突变（疑似车灯/手电）"
                }
                zMean >= 3.6f && (m.meanLuma - medMean) >= 0.045f -> {
                    flag = true
                    reason = "画面整体骤亮（疑似强光/亮云）"
                }
                zP95 >= 4.0f && (m.p95Luma - medP95) >= 0.08f -> {
                    flag = true
                    reason = "高光区域突增"
                }
                else -> {
                    flag = false
                    reason = null
                }
            }

            frame.copy(
                meanLuma = m.meanLuma,
                highlightRatio = m.highlightRatio,
                anomalyScore = score.coerceAtLeast(0f),
                anomalyFlag = flag,
                anomalyReason = reason
            )
        }
    }

    /** Fast thumbnail-based scan for Android frames (runs at 96px thumbnail -> ~2ms/frame). */
    fun analyzeFrameThumbnail(resolver: ContentResolver, uri: Uri): FrameLumaMetrics? {
        val bmp = loadFastThumbnail(resolver, uri, 96, null) ?: return null
        return try {
            val argb = if (bmp.config == Bitmap.Config.ARGB_8888) bmp else bmp.copy(Bitmap.Config.ARGB_8888, false)
            try {
                val pixels = IntArray(argb.width * argb.height)
                argb.getPixels(pixels, 0, argb.width, 0, 0, argb.width, argb.height)
                measurePixels(pixels)
            } finally {
                if (argb !== bmp) argb.recycle()
            }
        } finally {
            bmp.recycle()
        }
    }

    private fun median(values: List<Float>): Float {
        if (values.isEmpty()) return 0f
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) * 0.5f
    }

    private fun medianAbsDev(values: List<Float>, med: Float): Float {
        if (values.isEmpty()) return 0f
        return median(values.map { abs(it - med) })
    }
}
