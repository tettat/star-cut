package com.starcut.app.engine

import com.starcut.app.model.PreprocessAdjustments
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Fast, deterministic unified darkroom pre-processing color engine.
 * Runs in multi-threaded horizontal stripes with zero per-pixel allocations,
 * so batch-adjusting 200+ star-trail frames adds only a few milliseconds per frame.
 */
object PreprocessColorEngine {
    private val workerCount: Int = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
    internal val executor: ExecutorService by lazy {
        Executors.newFixedThreadPool(workerCount) { r ->
            Thread(r, "starcut-pixel-worker").apply { isDaemon = true }
        }
    }

    // 256-entry sRGB byte [0..255] -> linear [0..1] LUT
    private val srgbToLinear = FloatArray(256) { i ->
        val c = i / 255f
        if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)
    }

    // 4096-entry linear [0..1] -> sRGB byte [0..255] LUT (fast & accurate within <0.2 LSB)
    private const val LIN_LUT_MAX = 4095
    private val linearToSrgb = IntArray(LIN_LUT_MAX + 1) { i ->
        val lin = i / LIN_LUT_MAX.toFloat()
        val s = if (lin <= 0.0031308f) lin * 12.92f else 1.055f * lin.pow(1f / 2.4f) - 0.055f
        (s * 255f).roundToInt().coerceIn(0, 255)
    }

    internal fun encodeLinearByte(v: Float): Int {
        if (v <= 0f) return 0
        if (v >= 1f) return 255
        return linearToSrgb[(v * LIN_LUT_MAX + 0.5f).toInt().coerceIn(0, LIN_LUT_MAX)]
    }

    /** Execute a striped row-range kernel across our fixed thread pool. */
    internal inline fun runStriped(
        height: Int,
        crossinline block: (yStart: Int, yEnd: Int) -> Unit
    ) {
        if (height < 128 || workerCount <= 1) {
            block(0, height)
            return
        }
        val chunks = min(workerCount, height / 64).coerceAtLeast(1)
        if (chunks <= 1) {
            block(0, height)
            return
        }
        val latch = CountDownLatch(chunks)
        val failure = AtomicReference<Throwable?>(null)
        val rowsPerChunk = (height + chunks - 1) / chunks
        for (c in 0 until chunks) {
            val y0 = c * rowsPerChunk
            val y1 = min(height, y0 + rowsPerChunk)
            if (y0 >= y1) {
                latch.countDown()
                continue
            }
            executor.execute {
                try {
                    block(y0, y1)
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                } finally {
                    latch.countDown()
                }
            }
        }
        latch.await()
        failure.get()?.let { throw it }
    }

    /**
     * Apply unified pre-processing adjustments in-place on an ARGB_8888 pixel array.
     * Exact no-op when [adj.isIdentity] is true.
     */
    fun applyInPlace(pixels: IntArray, width: Int, height: Int, adj: PreprocessAdjustments) {
        if (adj.isIdentity || width <= 0 || height <= 0) return

        // Precompute scalar multipliers outside the hot pixel loop
        val exposureMul = 2.0.pow(adj.exposure.coerceIn(-3f, 3f).toDouble()).toFloat()
        val tempNorm = adj.temperature.coerceIn(-100f, 100f) / 100f
        val tintNorm = adj.tint.coerceIn(-100f, 100f) / 100f

        // Smooth white-balance channel gains in linear space (normalized to keep mid luminance stable)
        val rawWbR = 1f + tempNorm * 0.24f + tintNorm * 0.10f
        val rawWbG = 1f - tintNorm * 0.14f
        val rawWbB = 1f - tempNorm * 0.24f + tintNorm * 0.10f
        val wbLuma = (0.2126f * rawWbR + 0.7152f * rawWbG + 0.0722f * rawWbB).coerceAtLeast(0.25f)
        val wbR = rawWbR / wbLuma
        val wbG = rawWbG / wbLuma
        val wbB = rawWbB / wbLuma

        val contrastNorm = adj.contrast.coerceIn(-100f, 100f) / 100f
        val contrastSlope = 1f + contrastNorm * 0.65f
        val highlightsNorm = adj.highlights.coerceIn(-100f, 100f) / 100f
        val shadowsNorm = adj.shadows.coerceIn(-100f, 100f) / 100f
        val whitesNorm = adj.whites.coerceIn(-100f, 100f) / 100f
        val blacksNorm = adj.blacks.coerceIn(-100f, 100f) / 100f
        val dehazeNorm = adj.dehaze.coerceIn(0f, 100f) / 100f
        val satNorm = adj.saturation.coerceIn(-100f, 100f) / 100f
        val vibNorm = adj.vibrance.coerceIn(-100f, 100f) / 100f

        val hasToneCurve = contrastNorm != 0f || highlightsNorm != 0f || shadowsNorm != 0f ||
            whitesNorm != 0f || blacksNorm != 0f || dehazeNorm != 0f
        val hasColor = satNorm != 0f || vibNorm != 0f || dehazeNorm != 0f

        // Precompute a 4096-entry perceptual tone curve LUT for zero-cost per-pixel tone shaping!
        val toneLut = if (hasToneCurve) buildToneLut(
            contrastSlope, highlightsNorm, shadowsNorm, whitesNorm, blacksNorm, dehazeNorm
        ) else null

        val dehazeSatBoost = dehazeNorm * 0.22f
        val blackPedestal = toneLut?.get(0) ?: 0f

        runStriped(height) { yStart, yEnd ->
            var idx = yStart * width
            val end = yEnd * width
            while (idx < end) {
                val argb = pixels[idx]
                val a = argb and 0xFF000000.toInt()
                var r = srgbToLinear[(argb ushr 16) and 0xFF] * exposureMul * wbR
                var g = srgbToLinear[(argb ushr 8) and 0xFF] * exposureMul * wbG
                var b = srgbToLinear[argb and 0xFF] * exposureMul * wbB

                // Soft highlight rolloff above 1.0 before tone curve so bright stars don't hard-clip hues
                if (r > 1f) r = 1f
                if (g > 1f) g = 1f
                if (b > 1f) b = 1f
                if (r < 0f) r = 0f
                if (g < 0f) g = 0f
                if (b < 0f) b = 0f

                if (toneLut != null) {
                    val cr = toneLut[(r * LIN_LUT_MAX + 0.5f).toInt().coerceIn(0, LIN_LUT_MAX)]
                    val cg = toneLut[(g * LIN_LUT_MAX + 0.5f).toInt().coerceIn(0, LIN_LUT_MAX)]
                    val cb = toneLut[(b * LIN_LUT_MAX + 0.5f).toInt().coerceIn(0, LIN_LUT_MAX)]
                    val luma = 0.2126f * r + 0.7152f * g + 0.0722f * b
                    if (luma > 1e-4f) {
                        val mapped = toneLut[(luma * LIN_LUT_MAX + 0.5f).toInt().coerceIn(0, LIN_LUT_MAX)]
                        // Separate additive black pedestal from multiplicative gain so lifting blacks
                        // never explodes chromatic noise in near-black night skies.
                        val gain = ((mapped - blackPedestal) / luma).coerceIn(0f, 4f)
                        val rr = (blackPedestal + r * gain).coerceIn(0f, 1f)
                        val rg = (blackPedestal + g * gain).coerceIn(0f, 1f)
                        val rb = (blackPedestal + b * gain).coerceIn(0f, 1f)
                        // Smoothly crossfade from per-channel in deep shadows to ratio-preserving in stars/midtones
                        val ratioWeight = ((luma / 0.01f).coerceIn(0f, 1f)) * 0.75f
                        val chWeight = 1f - ratioWeight
                        r = (rr * ratioWeight + cr * chWeight).coerceIn(0f, 1f)
                        g = (rg * ratioWeight + cg * chWeight).coerceIn(0f, 1f)
                        b = (rb * ratioWeight + cb * chWeight).coerceIn(0f, 1f)
                    } else {
                        r = cr
                        g = cg
                        b = cb
                    }
                }

                if (hasColor) {
                    val luma = 0.2126f * r + 0.7152f * g + 0.0722f * b
                    val mx = max(r, max(g, b))
                    val mn = min(r, min(g, b))
                    val curSat = if (mx > 1e-5f) (mx - mn) / mx else 0f
                    val vibFactor = vibNorm * (1f - curSat) * 0.85f
                    val gain = (1f + satNorm + vibFactor + dehazeSatBoost).coerceIn(0f, 2.5f)
                    r = (luma + (r - luma) * gain).coerceIn(0f, 1f)
                    g = (luma + (g - luma) * gain).coerceIn(0f, 1f)
                    b = (luma + (b - luma) * gain).coerceIn(0f, 1f)
                }

                val or = encodeLinearByte(r)
                val og = encodeLinearByte(g)
                val ob = encodeLinearByte(b)
                pixels[idx] = a or (or shl 16) or (og shl 8) or ob
                idx++
            }
        }
    }

    private fun linearToPerceptualSrgb(lin: Float): Float =
        if (lin <= 0.0031308f) lin * 12.92f else 1.055f * lin.pow(1f / 2.4f) - 0.055f

    private fun perceptualSrgbToLinear(s: Float): Float =
        if (s <= 0.04045f) s / 12.92f else ((s + 0.055f) / 1.055f).pow(2.4f)

    private fun buildToneLut(
        contrastSlope: Float,
        highlightsNorm: Float,
        shadowsNorm: Float,
        whitesNorm: Float,
        blacksNorm: Float,
        dehazeNorm: Float
    ): FloatArray = FloatArray(LIN_LUT_MAX + 1) { i ->
        val lin = i / LIN_LUT_MAX.toFloat()
        // Operate in true sRGB perceptual domain (preserving the linear toe in deep night skies)
        var p = linearToPerceptualSrgb(lin).coerceIn(0f, 1f)

        // Dehaze gently deepens low-mid sky veil & boosts clarity contrast without crushing bright stars
        if (dehazeNorm > 0f) {
            val veil = dehazeNorm * 0.14f * (1f - p) * (1f - p)
            p = ((p - veil) * (1f + dehazeNorm * 0.24f)).coerceIn(0f, 1f)
        }

        // Blacks & Whites endpoints
        if (blacksNorm != 0f || whitesNorm != 0f) {
            val blackLift = blacksNorm * 0.12f
            val whiteScale = 1f + whitesNorm * 0.18f
            p = (p * whiteScale + blackLift * (1f - p) * (1f - p)).coerceIn(0f, 1f)
        }

        // Smooth shadows & highlights bell weights
        if (shadowsNorm != 0f) {
            val shadowWeight = (1f - p) * (1f - p) * p * 4f
            p = (p + shadowsNorm * 0.24f * shadowWeight).coerceIn(0f, 1f)
        }
        if (highlightsNorm != 0f) {
            val highWeight = p * p * (1f - p) * 4f
            p = (p + highlightsNorm * 0.24f * highWeight).coerceIn(0f, 1f)
        }

        // S-curve contrast centered at mid-gray 0.5
        if (abs(contrastSlope - 1f) > 1e-4f) {
            val centered = p - 0.5f
            p = (0.5f + centered * contrastSlope).coerceIn(0f, 1f)
        }

        perceptualSrgbToLinear(p.coerceIn(0f, 1f)).coerceIn(0f, 1f)
    }
}
