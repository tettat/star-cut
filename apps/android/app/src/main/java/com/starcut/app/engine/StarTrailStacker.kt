package com.starcut.app.engine

import com.starcut.app.model.StackMode
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure JVM, multi-threaded streaming star-trail stacking core.
 *
 * Supports:
 * - Lighten (classic max-channel star trails)
 * - Comet mode (16-bit fixed-point exponential decay -> zero banding, normalized to sequence length)
 * - Average (noise-reduction stacking)
 * - Dark-frame master averaging & per-channel hot-pixel subtraction
 * - Directional star-arc Gap Filling (heals breaks from interval pauses / culled frames)
 * - Band-only Foreground Mean Accumulator & smooth cosine-feathered Horizon Blend
 */
class StarTrailStacker(
    val width: Int,
    val height: Int,
    val mode: StackMode,
    val totalFrames: Int,
    cometLength: Float = 0.72f
) {
    private val pixelCount: Int = width * height

    // Mode-specific accumulators (only the active one is allocated, and released right after final snapshot)
    private var lightenAcc: IntArray? = if (mode == StackMode.LIGHTEN) IntArray(pixelCount) else null

    // 16-bit unsigned fixed-point [0..65535] (257 * byte) for silky banding-free comet fades
    private var cometR: ShortArray? = if (mode == StackMode.COMET) ShortArray(pixelCount) else null
    private var cometG: ShortArray? = if (mode == StackMode.COMET) ShortArray(pixelCount) else null
    private var cometB: ShortArray? = if (mode == StackMode.COMET) ShortArray(pixelCount) else null

    // 32-bit running sum for AVERAGE mode
    private var avgR: IntArray? = if (mode == StackMode.AVERAGE) IntArray(pixelCount) else null
    private var avgG: IntArray? = if (mode == StackMode.AVERAGE) IntArray(pixelCount) else null
    private var avgB: IntArray? = if (mode == StackMode.AVERAGE) IntArray(pixelCount) else null

    /**
     * Decay multiplier scaled by 65536 for integer fixed-point math in COMET mode.
     * Normalized against [totalFrames] so cometLength feels consistent across 15 or 300 frames.
     */
    internal val cometDecayFloat: Float = run {
        val clamped = cometLength.coerceIn(0.15f, 0.96f)
        val tailFrames = max(3.0, totalFrames.coerceAtLeast(2) * clamped.toDouble())
        exp(-2.4 / tailFrames).toFloat().coerceIn(0.45f, 0.996f)
    }
    private val cometDecayFp: Int = (cometDecayFloat * 65536f).roundToInt().coerceIn(1, 65535)

    var frameCount: Int = 0
        private set

    /**
     * Feed one ARGB_8888 frame (size == width * height) into the streaming accumulator.
     * Optional [darkMaster] subtracts thermal/hot-pixel bias per channel before stacking.
     */
    fun addFrame(framePixels: IntArray, darkMaster: IntArray? = null) {
        require(framePixels.size == pixelCount) { "Frame buffer size mismatch" }
        if (darkMaster != null) require(darkMaster.size == pixelCount) { "Dark master size mismatch" }

        when (mode) {
            StackMode.LIGHTEN -> addLighten(framePixels, darkMaster)
            StackMode.COMET -> addComet(framePixels, darkMaster)
            StackMode.AVERAGE -> addAverage(framePixels, darkMaster)
        }
        frameCount++
    }

    private fun addLighten(frame: IntArray, dark: IntArray?) {
        val acc = lightenAcc!!
        val isFirst = frameCount == 0
        PreprocessColorEngine.runStriped(height) { yStart, yEnd ->
            var i = yStart * width
            val end = yEnd * width
            if (isFirst) {
                if (dark == null) {
                    while (i < end) {
                        acc[i] = frame[i] or 0xFF000000.toInt()
                        i++
                    }
                } else {
                    while (i < end) {
                        val fp = frame[i]
                        val dp = dark[i]
                        val r = (((fp ushr 16) and 0xFF) - ((dp ushr 16) and 0xFF)).coerceAtLeast(0)
                        val g = (((fp ushr 8) and 0xFF) - ((dp ushr 8) and 0xFF)).coerceAtLeast(0)
                        val b = ((fp and 0xFF) - (dp and 0xFF)).coerceAtLeast(0)
                        acc[i] = 0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
                        i++
                    }
                }
            } else {
                if (dark == null) {
                    while (i < end) {
                        val fp = frame[i]
                        val ap = acc[i]
                        val r = max((fp ushr 16) and 0xFF, (ap ushr 16) and 0xFF)
                        val g = max((fp ushr 8) and 0xFF, (ap ushr 8) and 0xFF)
                        val b = max(fp and 0xFF, ap and 0xFF)
                        acc[i] = 0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
                        i++
                    }
                } else {
                    while (i < end) {
                        val fp = frame[i]
                        val dp = dark[i]
                        val ap = acc[i]
                        val fr = (((fp ushr 16) and 0xFF) - ((dp ushr 16) and 0xFF)).coerceAtLeast(0)
                        val fg = (((fp ushr 8) and 0xFF) - ((dp ushr 8) and 0xFF)).coerceAtLeast(0)
                        val fb = ((fp and 0xFF) - (dp and 0xFF)).coerceAtLeast(0)
                        val r = max(fr, (ap ushr 16) and 0xFF)
                        val g = max(fg, (ap ushr 8) and 0xFF)
                        val b = max(fb, ap and 0xFF)
                        acc[i] = 0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
                        i++
                    }
                }
            }
        }
    }

    private fun addComet(frame: IntArray, dark: IntArray?) {
        val cr = cometR!!
        val cg = cometG!!
        val cb = cometB!!
        val decay = cometDecayFp
        val isFirst = frameCount == 0
        PreprocessColorEngine.runStriped(height) { yStart, yEnd ->
            var i = yStart * width
            val end = yEnd * width
            if (isFirst) {
                while (i < end) {
                    val fp = frame[i]
                    var r = (fp ushr 16) and 0xFF
                    var g = (fp ushr 8) and 0xFF
                    var b = fp and 0xFF
                    if (dark != null) {
                        val dp = dark[i]
                        r = (r - ((dp ushr 16) and 0xFF)).coerceAtLeast(0)
                        g = (g - ((dp ushr 8) and 0xFF)).coerceAtLeast(0)
                        b = (b - (dp and 0xFF)).coerceAtLeast(0)
                    }
                    cr[i] = (r * 257).toShort()
                    cg[i] = (g * 257).toShort()
                    cb[i] = (b * 257).toShort()
                    i++
                }
            } else {
                while (i < end) {
                    val fp = frame[i]
                    var fr = (fp ushr 16) and 0xFF
                    var fg = (fp ushr 8) and 0xFF
                    var fb = fp and 0xFF
                    if (dark != null) {
                        val dp = dark[i]
                        fr = (fr - ((dp ushr 16) and 0xFF)).coerceAtLeast(0)
                        fg = (fg - ((dp ushr 8) and 0xFF)).coerceAtLeast(0)
                        fb = (fb - (dp and 0xFF)).coerceAtLeast(0)
                    }
                    val prevR = ((cr[i].toInt() and 0xFFFF) * decay) ushr 16
                    val prevG = ((cg[i].toInt() and 0xFFFF) * decay) ushr 16
                    val prevB = ((cb[i].toInt() and 0xFFFF) * decay) ushr 16
                    val nr = max(prevR, fr * 257)
                    val ng = max(prevG, fg * 257)
                    val nb = max(prevB, fb * 257)
                    cr[i] = nr.toShort()
                    cg[i] = ng.toShort()
                    cb[i] = nb.toShort()
                    i++
                }
            }
        }
    }

    private fun addAverage(frame: IntArray, dark: IntArray?) {
        val sr = avgR!!
        val sg = avgG!!
        val sb = avgB!!
        PreprocessColorEngine.runStriped(height) { yStart, yEnd ->
            var i = yStart * width
            val end = yEnd * width
            if (dark == null) {
                while (i < end) {
                    val fp = frame[i]
                    sr[i] += (fp ushr 16) and 0xFF
                    sg[i] += (fp ushr 8) and 0xFF
                    sb[i] += fp and 0xFF
                    i++
                }
            } else {
                while (i < end) {
                    val fp = frame[i]
                    val dp = dark[i]
                    sr[i] += (((fp ushr 16) and 0xFF) - ((dp ushr 16) and 0xFF)).coerceAtLeast(0)
                    sg[i] += (((fp ushr 8) and 0xFF) - ((dp ushr 8) and 0xFF)).coerceAtLeast(0)
                    sb[i] += ((fp and 0xFF) - (dp and 0xFF)).coerceAtLeast(0)
                    i++
                }
            }
        }
    }

    /** Export current stacked pixels into [out] (or allocate a fresh array). */
    fun snapshotTo(out: IntArray = IntArray(pixelCount)): IntArray {
        require(out.size == pixelCount)
        val count = frameCount.coerceAtLeast(1)
        when (mode) {
            StackMode.LIGHTEN -> {
                System.arraycopy(lightenAcc!!, 0, out, 0, pixelCount)
            }
            StackMode.COMET -> {
                val cr = cometR!!
                val cg = cometG!!
                val cb = cometB!!
                PreprocessColorEngine.runStriped(height) { yStart, yEnd ->
                    var i = yStart * width
                    val end = yEnd * width
                    while (i < end) {
                        val r = ((cr[i].toInt() and 0xFFFF) + 128) / 257
                        val g = ((cg[i].toInt() and 0xFFFF) + 128) / 257
                        val b = ((cb[i].toInt() and 0xFFFF) + 128) / 257
                        out[i] = 0xFF000000.toInt() or (r.coerceIn(0, 255) shl 16) or
                            (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
                        i++
                    }
                }
            }
            StackMode.AVERAGE -> {
                val sr = avgR!!
                val sg = avgG!!
                val sb = avgB!!
                val half = count ushr 1
                PreprocessColorEngine.runStriped(height) { yStart, yEnd ->
                    var i = yStart * width
                    val end = yEnd * width
                    while (i < end) {
                        val r = ((sr[i] + half) / count).coerceIn(0, 255)
                        val g = ((sg[i] + half) / count).coerceIn(0, 255)
                        val b = ((sb[i] + half) / count).coerceIn(0, 255)
                        out[i] = 0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
                        i++
                    }
                }
            }
        }
        return out
    }

    /** Release internal accumulator arrays immediately after final snapshot to cut peak RAM during gap-fill/save. */
    fun releaseAccumulators() {
        lightenAcc = null
        cometR = null
        cometG = null
        cometB = null
        avgR = null
        avgG = null
        avgB = null
    }

    companion object {
        /**
         * Build an averaged Dark Master frame from N dark frames.
         * Uses streaming IntArray sums so memory stays bounded.
         */
        class DarkMasterBuilder(val width: Int, val height: Int) {
            private val countPixels = width * height
            private val rSum = IntArray(countPixels)
            private val gSum = IntArray(countPixels)
            private val bSum = IntArray(countPixels)
            var count: Int = 0
                private set

            fun addDarkFrame(pixels: IntArray) {
                require(pixels.size == countPixels)
                PreprocessColorEngine.runStriped(height) { yStart, yEnd ->
                    var i = yStart * width
                    val end = yEnd * width
                    while (i < end) {
                        val p = pixels[i]
                        rSum[i] += (p ushr 16) and 0xFF
                        gSum[i] += (p ushr 8) and 0xFF
                        bSum[i] += p and 0xFF
                        i++
                    }
                }
                count++
            }

            fun build(): IntArray {
                val n = count.coerceAtLeast(1)
                val half = n ushr 1
                val out = IntArray(countPixels)
                PreprocessColorEngine.runStriped(height) { yStart, yEnd ->
                    var i = yStart * width
                    val end = yEnd * width
                    while (i < end) {
                        val r = ((rSum[i] + half) / n).coerceIn(0, 255)
                        val g = ((gSum[i] + half) / n).coerceIn(0, 255)
                        val b = ((bSum[i] + half) / n).coerceIn(0, 255)
                        out[i] = 0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
                        i++
                    }
                }
                return out
            }
        }

        /**
         * Memory-saving band accumulator for Foreground Mean Denoising:
         * only allocates rows from [startRow] to [height], saving 50-75% RAM over full-frame mean!
         */
        class ForegroundMeanBand(val width: Int, val height: Int, val startRow: Int) {
            private val bandRows = (height - startRow).coerceAtLeast(0)
            private val bandPixels = width * bandRows
            private val rSum = IntArray(bandPixels)
            private val gSum = IntArray(bandPixels)
            private val bSum = IntArray(bandPixels)
            var count: Int = 0
                private set

            fun addFrame(framePixels: IntArray, darkMaster: IntArray? = null) {
                if (bandRows <= 0) return
                val baseOffset = startRow * width
                PreprocessColorEngine.runStriped(bandRows) { r0, r1 ->
                    var bi = r0 * width
                    val bEnd = r1 * width
                    var fi = baseOffset + bi
                    if (darkMaster == null) {
                        while (bi < bEnd) {
                            val p = framePixels[fi]
                            rSum[bi] += (p ushr 16) and 0xFF
                            gSum[bi] += (p ushr 8) and 0xFF
                            bSum[bi] += p and 0xFF
                            bi++
                            fi++
                        }
                    } else {
                        while (bi < bEnd) {
                            val p = framePixels[fi]
                            val d = darkMaster[fi]
                            rSum[bi] += (((p ushr 16) and 0xFF) - ((d ushr 16) and 0xFF)).coerceAtLeast(0)
                            gSum[bi] += (((p ushr 8) and 0xFF) - ((d ushr 8) and 0xFF)).coerceAtLeast(0)
                            bSum[bi] += ((p and 0xFF) - (d and 0xFF)).coerceAtLeast(0)
                            bi++
                            fi++
                        }
                    }
                }
                count++
            }

            fun buildBandPixels(): IntArray {
                val n = count.coerceAtLeast(1)
                val half = n ushr 1
                val out = IntArray(bandPixels)
                PreprocessColorEngine.runStriped(bandRows) { r0, r1 ->
                    var bi = r0 * width
                    val bEnd = r1 * width
                    while (bi < bEnd) {
                        val r = ((rSum[bi] + half) / n).coerceIn(0, 255)
                        val g = ((gSum[bi] + half) / n).coerceIn(0, 255)
                        val b = ((bSum[bi] + half) / n).coerceIn(0, 255)
                        out[bi] = 0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
                        bi++
                    }
                }
                return out
            }
        }

        /**
         * Directional Star-Arc Gap Filling (StarStaX-inspired).
         * Bridges small dark breaks along bright star arcs by checking the 4 opposing neighbor
         * axes (H, V, Diag1, Diag2) at radius 1 and radius 2. Only fills when BOTH opposite
         * neighbors exceed center + threshold, preserving crisp isolated stars and clean sky.
         */
        fun applyGapFilling(
            pixels: IntArray,
            width: Int,
            height: Int,
            thresholdNorm: Float = 0.08f,
            passes: Int = 2,
            reusableScratch: IntArray? = null
        ) {
            if (width < 5 || height < 5 || passes <= 0) return
            val threshold = (thresholdNorm.coerceIn(0.01f, 0.45f) * 255f).roundToInt().coerceAtLeast(3)
            val scratch = if (reusableScratch != null && reusableScratch.size == pixels.size) {
                reusableScratch
            } else {
                IntArray(pixels.size)
            }

            repeat(passes) {
                System.arraycopy(pixels, 0, scratch, 0, pixels.size)
                PreprocessColorEngine.runStriped(height - 4) { rowOffset0, rowOffset1 ->
                    val yStart = rowOffset0 + 2
                    val yEnd = rowOffset1 + 2
                    for (y in yStart until yEnd) {
                        val rowBase = y * width
                        for (x in 2 until width - 2) {
                            val idx = rowBase + x
                            val c = scratch[idx]
                            val cr = (c ushr 16) and 0xFF
                            val cg = (c ushr 8) and 0xFF
                            val cb = c and 0xFF
                            val cLuma = (cr * 54 + cg * 183 + cb * 19) ushr 8

                            var bestMin = cLuma + threshold - 1
                            var bestR = cr
                            var bestG = cg
                            var bestB = cb

                            // Check 4 opposing pairs at step 1 (1px gap) and step 2 (2-3px gap)
                            for (step in 1..2) {
                                val dxS = step
                                val dyS = step * width
                                // 0: Horizontal
                                val p1 = scratch[idx - dxS]
                                val p2 = scratch[idx + dxS]
                                val mH = pairMinLuma(p1, p2)
                                if (mH > bestMin) {
                                    bestMin = mH
                                    bestR = (((p1 ushr 16) and 0xFF) + ((p2 ushr 16) and 0xFF)) ushr 1
                                    bestG = (((p1 ushr 8) and 0xFF) + ((p2 ushr 8) and 0xFF)) ushr 1
                                    bestB = ((p1 and 0xFF) + (p2 and 0xFF)) ushr 1
                                }
                                // 1: Vertical
                                val p3 = scratch[idx - dyS]
                                val p4 = scratch[idx + dyS]
                                val mV = pairMinLuma(p3, p4)
                                if (mV > bestMin) {
                                    bestMin = mV
                                    bestR = (((p3 ushr 16) and 0xFF) + ((p4 ushr 16) and 0xFF)) ushr 1
                                    bestG = (((p3 ushr 8) and 0xFF) + ((p4 ushr 8) and 0xFF)) ushr 1
                                    bestB = ((p3 and 0xFF) + (p4 and 0xFF)) ushr 1
                                }
                                // 2: Diagonal NW-SE
                                val p5 = scratch[idx - dyS - dxS]
                                val p6 = scratch[idx + dyS + dxS]
                                val mD1 = pairMinLuma(p5, p6)
                                if (mD1 > bestMin) {
                                    bestMin = mD1
                                    bestR = (((p5 ushr 16) and 0xFF) + ((p6 ushr 16) and 0xFF)) ushr 1
                                    bestG = (((p5 ushr 8) and 0xFF) + ((p6 ushr 8) and 0xFF)) ushr 1
                                    bestB = ((p5 and 0xFF) + (p6 and 0xFF)) ushr 1
                                }
                                // 3: Diagonal NE-SW
                                val p7 = scratch[idx - dyS + dxS]
                                val p8 = scratch[idx + dyS - dxS]
                                val mD2 = pairMinLuma(p7, p8)
                                if (mD2 > bestMin) {
                                    bestMin = mD2
                                    bestR = (((p7 ushr 16) and 0xFF) + ((p8 ushr 16) and 0xFF)) ushr 1
                                    bestG = (((p7 ushr 8) and 0xFF) + ((p8 ushr 8) and 0xFF)) ushr 1
                                    bestB = ((p7 and 0xFF) + (p8 and 0xFF)) ushr 1
                                }
                            }

                            if (bestMin >= cLuma + threshold) {
                                val nr = max(cr, bestR)
                                val ng = max(cg, bestG)
                                val nb = max(cb, bestB)
                                pixels[idx] = 0xFF000000.toInt() or (nr shl 16) or (ng shl 8) or nb
                            }
                        }
                    }
                }
            }
        }

        private fun pairMinLuma(a: Int, b: Int): Int {
            val la = (((a ushr 16) and 0xFF) * 54 + ((a ushr 8) and 0xFF) * 183 + (a and 0xFF) * 19) ushr 8
            val lb = (((b ushr 16) and 0xFF) * 54 + ((b ushr 8) and 0xFF) * 183 + (b and 0xFF) * 19) ushr 8
            return min(la, lb)
        }

        /**
         * Smoothly blend a clean or mean-denoised foreground band into [skyPixels] below [horizonPosition],
         * using a cosine-eased transition zone of width [horizonFeather] (both normalized 0..1 of height).
         * [fgPixels] starts at [fgStartRow] (0 for a full-frame clean foreground, or band startRow).
         */
        fun blendForegroundInPlace(
            skyPixels: IntArray,
            fgPixels: IntArray,
            width: Int,
            height: Int,
            fgStartRow: Int,
            horizonPosition: Float,
            horizonFeather: Float
        ) {
            val hPos = horizonPosition.coerceIn(0.05f, 0.95f)
            val feather = horizonFeather.coerceIn(0.01f, 0.40f)
            val yTop = ((hPos - feather * 0.5f) * height).roundToInt().coerceIn(fgStartRow, height)
            val yBot = ((hPos + feather * 0.5f) * height).roundToInt().coerceIn(yTop + 1, height)
            val span = (yBot - yTop).coerceAtLeast(1).toFloat()

            val activeRows = height - yTop
            if (activeRows <= 0) return

            PreprocessColorEngine.runStriped(activeRows) { r0, r1 ->
                for (r in r0 until r1) {
                    val y = yTop + r
                    val fgRow = y - fgStartRow
                    if (fgRow < 0) continue
                    val alpha: Float = if (y >= yBot) {
                        1f
                    } else {
                        val t = ((y - yTop) / span).coerceIn(0f, 1f)
                        (0.5 - 0.5 * cos(PI * t)).toFloat()
                    }
                    val aFp = (alpha * 256f).roundToInt().coerceIn(0, 256)
                    val invFp = 256 - aFp
                    val skyBase = y * width
                    val fgBase = fgRow * width
                    for (x in 0 until width) {
                        val si = skyBase + x
                        val fi = fgBase + x
                        if (aFp >= 256) {
                            skyPixels[si] = fgPixels[fi] or 0xFF000000.toInt()
                        } else if (aFp > 0) {
                            val sp = skyPixels[si]
                            val fp = fgPixels[fi]
                            val nr = ((((sp ushr 16) and 0xFF) * invFp + ((fp ushr 16) and 0xFF) * aFp) + 128) ushr 8
                            val ng = ((((sp ushr 8) and 0xFF) * invFp + ((fp ushr 8) and 0xFF) * aFp) + 128) ushr 8
                            val nb = (((sp and 0xFF) * invFp + (fp and 0xFF) * aFp) + 128) ushr 8
                            skyPixels[si] = 0xFF000000.toInt() or (nr shl 16) or (ng shl 8) or nb
                        }
                    }
                }
            }
        }
    }
}
