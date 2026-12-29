package com.starcut.app.poster

import android.graphics.Bitmap
import android.graphics.Color
import java.nio.charset.StandardCharsets
import kotlin.math.abs

/**
 * Pure-Kotlin ISO/IEC 18004 QR Code encoder (Byte mode, ECC Level M, Versions 1..6, up to 106 UTF-8 bytes).
 * Zero external dependencies and 100% JVM unit-testable.
 */
data class StarCutQrMatrix(
    val version: Int,
    val size: Int,
    val modules: BooleanArray
) {
    fun get(row: Int, col: Int): Boolean = modules[row * size + col]

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is StarCutQrMatrix) return false
        return version == other.version && size == other.size && modules.contentEquals(other.modules)
    }

    override fun hashCode(): Int {
        var result = version
        result = 31 * result + size
        result = 31 * result + modules.contentHashCode()
        return result
    }
}

object StarCutQrEncoder {
    private data class VersionSpec(
        val version: Int,
        val totalCodewords: Int,
        val dataCodewords: Int,
        val ecPerBlock: Int,
        val numBlocks: Int,
        val alignCenters: IntArray
    )

    // ISO/IEC 18004 Table 9 — ECC Level M (Versions 1..6)
    private val VERSION_SPECS = arrayOf(
        VersionSpec(1, 26, 16, 10, 1, intArrayOf()),
        VersionSpec(2, 44, 28, 16, 1, intArrayOf(6, 18)),
        VersionSpec(3, 70, 44, 26, 1, intArrayOf(6, 22)),
        VersionSpec(4, 100, 64, 18, 2, intArrayOf(6, 26)),
        VersionSpec(5, 134, 86, 24, 2, intArrayOf(6, 30)),
        VersionSpec(6, 172, 108, 16, 4, intArrayOf(6, 34))
    )

    private val gfExp = IntArray(512)
    private val gfLog = IntArray(256)

    init {
        var x = 1
        for (i in 0 until 255) {
            gfExp[i] = x
            gfLog[x] = i
            x = x shl 1
            if (x >= 256) x = x xor 0x11D
        }
        for (i in 255 until 512) {
            gfExp[i] = gfExp[i - 255]
        }
    }

    fun encode(text: String): StarCutQrMatrix {
        val dataBytes = text.toByteArray(StandardCharsets.UTF_8)
        require(dataBytes.isNotEmpty()) { "QR payload must not be empty" }

        val requiredBits = 4 + 8 + dataBytes.size * 8
        val spec = VERSION_SPECS.firstOrNull { it.dataCodewords * 8 >= requiredBits }
            ?: throw IllegalArgumentException("QR payload too long (${dataBytes.size} bytes, max 106)")

        val dataCodewords = buildDataCodewords(dataBytes, spec.dataCodewords)
        val interleaved = addEccAndInterleave(dataCodewords, spec)

        val size = spec.version * 4 + 17
        val baseModules = BooleanArray(size * size)
        val isFunction = BooleanArray(size * size)

        drawFunctionPatterns(spec, size, baseModules, isFunction)
        drawCodewords(interleaved, size, baseModules, isFunction)

        var bestMask = 0
        var bestPenalty = Int.MAX_VALUE
        var bestModules = BooleanArray(size * size)

        for (mask in 0..7) {
            val candidate = baseModules.copyOf()
            applyMask(mask, size, candidate, isFunction)
            drawFormatBits(mask, size, candidate)
            val penalty = computePenalty(size, candidate)
            if (penalty < bestPenalty) {
                bestPenalty = penalty
                bestMask = mask
                bestModules = candidate
            }
        }
        require(bestMask in 0..7)
        return StarCutQrMatrix(version = spec.version, size = size, modules = bestModules)
    }

    fun renderToBitmap(
        matrix: StarCutQrMatrix,
        pixelSize: Int = 360,
        quietZoneModules: Int = 4,
        darkColor: Int = Color.BLACK,
        lightColor: Int = Color.WHITE
    ): Bitmap {
        val totalModules = matrix.size + quietZoneModules * 2
        val modulePx = (pixelSize / totalModules).coerceAtLeast(2)
        val outSize = totalModules * modulePx
        val pixels = IntArray(outSize * outSize) { lightColor }

        for (r in 0 until matrix.size) {
            for (c in 0 until matrix.size) {
                if (!matrix.get(r, c)) continue
                val startY = (r + quietZoneModules) * modulePx
                val startX = (c + quietZoneModules) * modulePx
                for (dy in 0 until modulePx) {
                    val rowOffset = (startY + dy) * outSize + startX
                    for (dx in 0 until modulePx) {
                        pixels[rowOffset + dx] = darkColor
                    }
                }
            }
        }

        val bitmap = Bitmap.createBitmap(outSize, outSize, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(pixels, 0, outSize, 0, 0, outSize, outSize)
        return bitmap
    }

    private fun buildDataCodewords(data: ByteArray, capacityBytes: Int): ByteArray {
        val bits = ArrayList<Boolean>(capacityBytes * 8)
        fun appendBits(value: Int, bitLen: Int) {
            for (i in (bitLen - 1) downTo 0) {
                bits.add(((value ushr i) and 1) != 0)
            }
        }

        appendBits(0b0100, 4) // Byte mode
        appendBits(data.size, 8)
        for (b in data) {
            appendBits(b.toInt() and 0xFF, 8)
        }

        val capacityBits = capacityBytes * 8
        val termLen = minOf(4, capacityBits - bits.size)
        repeat(termLen) { bits.add(false) }
        while (bits.size % 8 != 0) bits.add(false)

        val out = ByteArray(capacityBytes)
        val byteCount = bits.size / 8
        for (i in 0 until byteCount) {
            var v = 0
            for (b in 0 until 8) {
                v = (v shl 1) or if (bits[i * 8 + b]) 1 else 0
            }
            out[i] = v.toByte()
        }

        var padToggle = false
        for (i in byteCount until capacityBytes) {
            out[i] = (if (padToggle) 0x11 else 0xEC).toByte()
            padToggle = !padToggle
        }
        return out
    }

    private fun addEccAndInterleave(data: ByteArray, spec: VersionSpec): ByteArray {
        val blockDataLen = spec.dataCodewords / spec.numBlocks
        val gen = rsGeneratorPoly(spec.ecPerBlock)
        val dataBlocks = Array(spec.numBlocks) { ByteArray(blockDataLen) }
        val ecBlocks = Array(spec.numBlocks) { ByteArray(spec.ecPerBlock) }

        for (b in 0 until spec.numBlocks) {
            val offset = b * blockDataLen
            System.arraycopy(data, offset, dataBlocks[b], 0, blockDataLen)
            ecBlocks[b] = rsRemainder(dataBlocks[b], gen)
        }

        val result = ByteArray(spec.totalCodewords)
        var idx = 0
        for (i in 0 until blockDataLen) {
            for (b in 0 until spec.numBlocks) {
                result[idx++] = dataBlocks[b][i]
            }
        }
        for (i in 0 until spec.ecPerBlock) {
            for (b in 0 until spec.numBlocks) {
                result[idx++] = ecBlocks[b][i]
            }
        }
        return result
    }

    private fun gfMul(a: Int, b: Int): Int {
        if (a == 0 || b == 0) return 0
        return gfExp[gfLog[a] + gfLog[b]]
    }

    private fun rsGeneratorPoly(degree: Int): IntArray {
        var poly = intArrayOf(1)
        for (i in 0 until degree) {
            val factor = intArrayOf(1, gfExp[i])
            val next = IntArray(poly.size + 1)
            for (a in poly.indices) {
                for (b in factor.indices) {
                    next[a + b] = next[a + b] xor gfMul(poly[a], factor[b])
                }
            }
            poly = next
        }
        return poly
    }

    private fun rsRemainder(data: ByteArray, gen: IntArray): ByteArray {
        val ecLen = gen.size - 1
        val rem = IntArray(ecLen)
        for (b in data) {
            val factor = (b.toInt() and 0xFF) xor rem[0]
            System.arraycopy(rem, 1, rem, 0, ecLen - 1)
            rem[ecLen - 1] = 0
            if (factor != 0) {
                for (i in 0 until ecLen) {
                    rem[i] = rem[i] xor gfMul(gen[i + 1], factor)
                }
            }
        }
        return ByteArray(ecLen) { rem[it].toByte() }
    }

    private fun drawFunctionPatterns(
        spec: VersionSpec,
        size: Int,
        modules: BooleanArray,
        isFunction: BooleanArray
    ) {
        fun setFn(r: Int, c: Int, dark: Boolean) {
            if (r in 0 until size && c in 0 until size) {
                modules[r * size + c] = dark
                isFunction[r * size + c] = true
            }
        }

        for (i in 0 until size) {
            setFn(6, i, i % 2 == 0)
            setFn(i, 6, i % 2 == 0)
        }

        fun drawFinder(top: Int, left: Int) {
            for (dr in -1..7) {
                for (dc in -1..7) {
                    val r = top + dr
                    val c = left + dc
                    if (r !in 0 until size || c !in 0 until size) continue
                    val dist = maxOf(abs(dr - 3), abs(dc - 3))
                    val dark = dist != 2 && dist != 4
                    setFn(r, c, dark)
                }
            }
        }
        drawFinder(0, 0)
        drawFinder(0, size - 7)
        drawFinder(size - 7, 0)

        val centers = spec.alignCenters
        for (i in centers.indices) {
            for (j in centers.indices) {
                if ((i == 0 && j == 0) ||
                    (i == 0 && j == centers.lastIndex) ||
                    (i == centers.lastIndex && j == 0)
                ) continue
                val cr = centers[i]
                val cc = centers[j]
                for (dr in -2..2) {
                    for (dc in -2..2) {
                        val dist = maxOf(abs(dr), abs(dc))
                        setFn(cr + dr, cc + dc, dist != 1)
                    }
                }
            }
        }

        for (i in 0..8) {
            if (i != 6) {
                setFn(8, i, false)
                setFn(i, 8, false)
            }
        }
        for (i in 0 until 8) {
            setFn(8, size - 1 - i, false)
            setFn(size - 1 - i, 8, false)
        }
        setFn(size - 8, 8, true)
    }

    private fun drawCodewords(
        codewords: ByteArray,
        size: Int,
        modules: BooleanArray,
        isFunction: BooleanArray
    ) {
        val totalBits = codewords.size * 8
        var bitIdx = 0
        var upward = true
        var col = size - 1
        while (col >= 1) {
            if (col == 6) col--
            for (step in 0 until size) {
                val row = if (upward) size - 1 - step else step
                for (dx in 0..1) {
                    val c = col - dx
                    val pos = row * size + c
                    if (!isFunction[pos]) {
                        val dark = if (bitIdx < totalBits) {
                            val byteVal = codewords[bitIdx ushr 3].toInt() and 0xFF
                            ((byteVal ushr (7 - (bitIdx and 7))) and 1) != 0
                        } else {
                            false
                        }
                        modules[pos] = dark
                        bitIdx++
                    }
                }
            }
            upward = !upward
            col -= 2
        }
    }

    private fun applyMask(
        mask: Int,
        size: Int,
        modules: BooleanArray,
        isFunction: BooleanArray
    ) {
        for (r in 0 until size) {
            for (c in 0 until size) {
                val pos = r * size + c
                if (isFunction[pos]) continue
                val invert = when (mask) {
                    0 -> (r + c) % 2 == 0
                    1 -> r % 2 == 0
                    2 -> c % 3 == 0
                    3 -> (r + c) % 3 == 0
                    4 -> ((r / 2) + (c / 3)) % 2 == 0
                    5 -> ((r * c) % 2) + ((r * c) % 3) == 0
                    6 -> ((((r * c) % 2) + ((r * c) % 3)) % 2) == 0
                    7 -> ((((r + c) % 2) + ((r * c) % 3)) % 2) == 0
                    else -> false
                }
                if (invert) modules[pos] = !modules[pos]
            }
        }
    }

    private fun drawFormatBits(mask: Int, size: Int, modules: BooleanArray) {
        val data5 = mask and 0x07
        var rem = data5 shl 10
        for (i in 14 downTo 10) {
            if (((rem ushr i) and 1) != 0) {
                rem = rem xor (0x537 shl (i - 10))
            }
        }
        val bits = ((data5 shl 10) or rem) xor 0x5412
        fun bitAt(idx: Int): Boolean = ((bits ushr (14 - idx)) and 1) != 0

        val tlCols = intArrayOf(0, 1, 2, 3, 4, 5, 7, 8)
        for (i in 0..7) {
            modules[8 * size + tlCols[i]] = bitAt(i)
        }
        val tlRows = intArrayOf(7, 5, 4, 3, 2, 1, 0)
        for (i in 0..6) {
            modules[tlRows[i] * size + 8] = bitAt(8 + i)
        }
        for (i in 0..6) {
            modules[(size - 1 - i) * size + 8] = bitAt(i)
        }
        for (i in 0..7) {
            modules[8 * size + (size - 8 + i)] = bitAt(7 + i)
        }
    }

    private fun computePenalty(size: Int, modules: BooleanArray): Int {
        var penalty = 0
        for (r in 0 until size) {
            var runColor = modules[r * size]
            var runLen = 1
            for (c in 1 until size) {
                val cur = modules[r * size + c]
                if (cur == runColor) {
                    runLen++
                } else {
                    if (runLen >= 5) penalty += 3 + (runLen - 5)
                    runColor = cur
                    runLen = 1
                }
            }
            if (runLen >= 5) penalty += 3 + (runLen - 5)
        }
        for (c in 0 until size) {
            var runColor = modules[c]
            var runLen = 1
            for (r in 1 until size) {
                val cur = modules[r * size + c]
                if (cur == runColor) {
                    runLen++
                } else {
                    if (runLen >= 5) penalty += 3 + (runLen - 5)
                    runColor = cur
                    runLen = 1
                }
            }
            if (runLen >= 5) penalty += 3 + (runLen - 5)
        }
        for (r in 0 until size - 1) {
            for (c in 0 until size - 1) {
                val v = modules[r * size + c]
                if (v == modules[r * size + c + 1] &&
                    v == modules[(r + 1) * size + c] &&
                    v == modules[(r + 1) * size + c + 1]
                ) {
                    penalty += 3
                }
            }
        }
        var darkCount = 0
        for (m in modules) if (m) darkCount++
        val pct = (darkCount * 100) / modules.size
        val k = abs(pct - 50) / 5
        penalty += k * 10
        return penalty
    }
}
