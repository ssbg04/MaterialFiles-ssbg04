/*
 * Copyright (c) 2026 Filetalino
 */

package me.zhanghai.android.files.localshare

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import me.zhanghai.android.files.util.dpToDimensionPixelSize
import me.zhanghai.android.files.util.getColorByAttr

/**
 * Pure-Kotlin ISO/IEC 18004 Byte-mode QR Code encoder (Versions 1..8, EC Level L, up to 192 bytes).
 * Dependency-free and 100% deterministic for JVM unit tests.
 */
object QrCodeGenerator {
    private data class VersionSpec(
        val version: Int,
        val totalCodewords: Int,
        val ecCodewordsPerBlock: Int,
        val numBlocks: Int,
        val alignmentCenters: IntArray
    ) {
        val size: Int get() = 17 + 4 * version
        val dataCodewords: Int get() = totalCodewords - ecCodewordsPerBlock * numBlocks
    }

    // Standard ISO/IEC 18004 specs for Versions 1..8 at EC Level L
    private val SPECS = listOf(
        VersionSpec(1, 26, 7, 1, intArrayOf()),
        VersionSpec(2, 44, 10, 1, intArrayOf(6, 18)),
        VersionSpec(3, 70, 15, 1, intArrayOf(6, 22)),
        VersionSpec(4, 100, 20, 1, intArrayOf(6, 26)),
        VersionSpec(5, 134, 26, 1, intArrayOf(6, 30)),
        VersionSpec(6, 172, 18, 2, intArrayOf(6, 34)),
        VersionSpec(7, 196, 20, 2, intArrayOf(6, 22, 38)),
        VersionSpec(8, 242, 24, 2, intArrayOf(6, 24, 42))
    )

    private val GF_EXP = IntArray(512)
    private val GF_LOG = IntArray(256)

    init {
        var x = 1
        for (i in 0 until 255) {
            GF_EXP[i] = x
            GF_LOG[x] = i
            x = x shl 1
            if (x and 0x100 != 0) x = x xor 0x11D
        }
        for (i in 255 until 512) {
            GF_EXP[i] = GF_EXP[i - 255]
        }
    }

    fun encodeToMatrix(content: String): Array<BooleanArray> {
        val payload = content.toByteArray(Charsets.UTF_8)
        val spec = SPECS.firstOrNull { payload.size + 3 <= it.dataCodewords }
            ?: SPECS.last()
        val trimmed = if (payload.size + 3 > spec.dataCodewords) {
            payload.copyOf(spec.dataCodewords - 3)
        } else {
            payload
        }

        val dataBytes = buildDataCodewords(trimmed, spec.dataCodewords)
        val finalCodewords = interleaveWithEc(dataBytes, spec)
        return buildBestMaskedMatrix(finalCodewords, spec)
    }

    fun renderBitmap(content: String, sizePx: Int = 640, quietZoneModules: Int = 3): Bitmap {
        val matrix = encodeToMatrix(content)
        val modules = matrix.size + quietZoneModules * 2
        val scale = (sizePx / modules).coerceAtLeast(4)
        val bmpSize = modules * scale
        val pixels = IntArray(bmpSize * bmpSize) { Color.WHITE }
        for (y in matrix.indices) {
            for (x in matrix[y].indices) {
                if (matrix[y][x]) {
                    val startY = (y + quietZoneModules) * scale
                    val startX = (x + quietZoneModules) * scale
                    for (dy in 0 until scale) {
                        val rowOffset = (startY + dy) * bmpSize + startX
                        for (dx in 0 until scale) {
                            pixels[rowOffset + dx] = Color.BLACK
                        }
                    }
                }
            }
        }
        return Bitmap.createBitmap(pixels, bmpSize, bmpSize, Bitmap.Config.ARGB_8888)
    }

    fun showQrDialog(context: Context, title: String, url: String) {
        val pad = context.dpToDimensionPixelSize(20)
        val imgSize = context.dpToDimensionPixelSize(240)
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(pad, pad, pad, pad / 2)
        }
        val qrImage = ImageView(context).apply {
            setImageBitmap(renderBitmap(url, imgSize))
            layoutParams = LinearLayout.LayoutParams(imgSize, imgSize)
        }
        val caption = TextView(context).apply {
            text = url
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(context.getColorByAttr(android.R.attr.textColorSecondary))
            setPadding(0, context.dpToDimensionPixelSize(12), 0, 0)
        }
        container.addView(qrImage)
        container.addView(caption)

        MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setView(container)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun buildDataCodewords(bytes: ByteArray, capacity: Int): IntArray {
        val bits = ArrayList<Int>(capacity * 8)
        fun pushBits(value: Int, count: Int) {
            for (i in count - 1 downTo 0) {
                bits.add((value ushr i) and 1)
            }
        }
        // Mode indicator: Byte mode = 0100
        pushBits(0b0100, 4)
        // Character count: 8 bits for versions 1..9
        pushBits(bytes.size, 8)
        for (b in bytes) {
            pushBits(b.toInt() and 0xFF, 8)
        }
        val maxBits = capacity * 8
        val terminator = minOf(4, maxBits - bits.size)
        repeat(terminator) { bits.add(0) }
        while (bits.size % 8 != 0) bits.add(0)

        val result = IntArray(capacity)
        var idx = 0
        var bitPos = 0
        while (bitPos < bits.size && idx < capacity) {
            var v = 0
            for (j in 0 until 8) {
                v = (v shl 1) or bits[bitPos + j]
            }
            result[idx++] = v
            bitPos += 8
        }
        val pads = intArrayOf(0xEC, 0x11)
        var padIdx = 0
        while (idx < capacity) {
            result[idx++] = pads[padIdx % 2]
            padIdx++
        }
        return result
    }

    private fun interleaveWithEc(data: IntArray, spec: VersionSpec): IntArray {
        val blockDataLen = spec.dataCodewords / spec.numBlocks
        val dataBlocks = Array(spec.numBlocks) { b ->
            data.copyOfRange(b * blockDataLen, (b + 1) * blockDataLen)
        }
        val gen = rsGeneratorPoly(spec.ecCodewordsPerBlock)
        val ecBlocks = Array(spec.numBlocks) { b ->
            rsRemainder(dataBlocks[b], gen, spec.ecCodewordsPerBlock)
        }
        val out = IntArray(spec.totalCodewords)
        var pos = 0
        for (i in 0 until blockDataLen) {
            for (b in 0 until spec.numBlocks) {
                out[pos++] = dataBlocks[b][i]
            }
        }
        for (i in 0 until spec.ecCodewordsPerBlock) {
            for (b in 0 until spec.numBlocks) {
                out[pos++] = ecBlocks[b][i]
            }
        }
        return out
    }

    private fun gfMul(a: Int, b: Int): Int =
        if (a == 0 || b == 0) 0 else GF_EXP[GF_LOG[a] + GF_LOG[b]]

    private fun rsGeneratorPoly(degree: Int): IntArray {
        var poly = intArrayOf(1)
        for (i in 0 until degree) {
            val next = IntArray(poly.size + 1)
            val root = GF_EXP[i]
            for (j in poly.indices) {
                next[j] = next[j] xor poly[j]
                next[j + 1] = next[j + 1] xor gfMul(poly[j], root)
            }
            poly = next
        }
        return poly
    }

    private fun rsRemainder(data: IntArray, gen: IntArray, degree: Int): IntArray {
        val rem = IntArray(degree)
        for (b in data) {
            val factor = b xor rem[0]
            System.arraycopy(rem, 1, rem, 0, degree - 1)
            rem[degree - 1] = 0
            for (i in 0 until degree) {
                rem[i] = rem[i] xor gfMul(gen[i + 1], factor)
            }
        }
        return rem
    }

    private fun buildBestMaskedMatrix(codewords: IntArray, spec: VersionSpec): Array<BooleanArray> {
        val n = spec.size
        val modules = Array(n) { BooleanArray(n) }
        val isFunction = Array(n) { BooleanArray(n) }

        fun setFunc(x: Int, y: Int, dark: Boolean) {
            if (x in 0 until n && y in 0 until n) {
                modules[y][x] = dark
                isFunction[y][x] = true
            }
        }

        fun drawFinder(cx: Int, cy: Int) {
            for (dy in -4..4) {
                for (dx in -4..4) {
                    val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                    setFunc(cx + dx, cy + dy, dist != 2 && dist != 4)
                }
            }
        }

        drawFinder(3, 3)
        drawFinder(n - 4, 3)
        drawFinder(3, n - 4)

        for (i in 0 until n) {
            if (!isFunction[6][i]) setFunc(i, 6, i % 2 == 0)
            if (!isFunction[i][6]) setFunc(6, i, i % 2 == 0)
        }

        val centers = spec.alignmentCenters
        for (cy in centers) {
            for (cx in centers) {
                if ((cx == 6 && cy == 6) || (cx == 6 && cy == n - 7) || (cx == n - 7 && cy == 6)) {
                    continue
                }
                for (dy in -2..2) {
                    for (dx in -2..2) {
                        setFunc(cx + dx, cy + dy, maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)) != 1)
                    }
                }
            }
        }

        // Reserve format bits & dark module
        for (i in 0..8) {
            if (i != 6) {
                if (!isFunction[8][i]) setFunc(i, 8, false)
                if (!isFunction[i][8]) setFunc(8, i, false)
            }
        }
        for (i in 0..7) {
            setFunc(n - 1 - i, 8, false)
            setFunc(8, n - 1 - i, false)
        }
        setFunc(8, n - 8, true)

        if (spec.version >= 7) {
            var rem = spec.version
            for (i in 0 until 12) rem = (rem shl 1) xor ((rem ushr 11) * 0x1F25)
            val vBits = (spec.version shl 12) or rem
            for (i in 0 until 18) {
                val bit = ((vBits ushr i) and 1) != 0
                val a = n - 11 + (i % 3)
                val b = i / 3
                setFunc(a, b, bit)
                setFunc(b, a, bit)
            }
        }

        // Place data bits upward/downward zigzag
        var bitIdx = 0
        val totalBits = codewords.size * 8
        var right = n - 1
        var upward = true
        while (right >= 1) {
            if (right == 6) right = 5
            for (step in 0 until n) {
                val y = if (upward) n - 1 - step else step
                for (j in 0..1) {
                    val x = right - j
                    if (!isFunction[y][x]) {
                        val dark = if (bitIdx < totalBits) {
                            ((codewords[bitIdx ushr 3] ushr (7 - (bitIdx and 7))) and 1) != 0
                        } else {
                            false
                        }
                        modules[y][x] = dark
                        bitIdx++
                    }
                }
            }
            upward = !upward
            right -= 2
        }

        // Apply mask 0 ((x + y) % 2 == 0) and write EC Level L (01) format info
        val out = Array(n) { y -> BooleanArray(n) { x -> modules[y][x] } }
        for (y in 0 until n) {
            for (x in 0 until n) {
                if (!isFunction[y][x] && (x + y) % 2 == 0) {
                    out[y][x] = !out[y][x]
                }
            }
        }
        writeFormatBits(out, n, mask = 0)
        return out
    }

    private fun writeFormatBits(m: Array<BooleanArray>, n: Int, mask: Int) {
        // EC Level L = 01
        val data = (0b01 shl 3) or mask
        var rem = data
        for (i in 0 until 10) rem = (rem shl 1) xor ((rem ushr 9) * 0x537)
        val bits = ((data shl 10) or rem) xor 0x5412
        fun bit(i: Int): Boolean = ((bits ushr i) and 1) != 0

        for (i in 0..5) m[i][8] = bit(i)
        m[7][8] = bit(6)
        m[8][8] = bit(7)
        m[8][7] = bit(8)
        for (i in 9..14) m[8][14 - i] = bit(i)

        for (i in 0..7) m[8][n - 1 - i] = bit(i)
        for (i in 8..14) m[n - 15 + i][8] = bit(i)
        m[n - 8][8] = true
    }
}
