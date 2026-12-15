package com.vaishnav.astrostack

import kotlin.math.max
import kotlin.math.min

class CancelledException : RuntimeException("Cancelled")

/** Pure image maths on ARGB int arrays. No Android classes, so it can be unit-tested anywhere. */
object Engine {

    /** Natural order: "burst 2" < "burst 10" < "burst 100". */
    fun naturalCompare(a: String, b: String): Int {
        val x = a.lowercase()
        val y = b.lowercase()
        var i = 0
        var j = 0
        while (i < x.length && j < y.length) {
            val cx = x[i]
            val cy = y[j]
            if (cx.isDigit() && cy.isDigit()) {
                var i2 = i
                while (i2 < x.length && x[i2].isDigit()) i2++
                var j2 = j
                while (j2 < y.length && y[j2].isDigit()) j2++
                val nx = x.substring(i, i2).trimStart('0')
                val ny = y.substring(j, j2).trimStart('0')
                if (nx.length != ny.length) return nx.length - ny.length
                val c = nx.compareTo(ny)
                if (c != 0) return c
                i = i2
                j = j2
            } else {
                if (cx != cy) return cx.compareTo(cy)
                i++
                j++
            }
        }
        return (x.length - i) - (y.length - j)
    }

    private const val OPAQUE = -16777216 // 0xFF000000

    /** acc = per-channel maximum of acc and px (star-trail "lighten" blend). */
    fun lighten(acc: IntArray, px: IntArray) {
        for (i in acc.indices) {
            val a = acc[i]
            val p = px[i]
            val r = max((a shr 16) and 255, (p shr 16) and 255)
            val g = max((a shr 8) and 255, (p shr 8) and 255)
            val b = max(a and 255, p and 255)
            acc[i] = OPAQUE or (r shl 16) or (g shl 8) or b
        }
    }

    /** Bridges the tiny gaps between shutter exposures by also taking the mean of two neighbouring frames. */
    fun gapFill(acc: IntArray, prev: IntArray, cur: IntArray) {
        for (i in acc.indices) {
            val a = acc[i]
            val p = prev[i]
            val c = cur[i]
            val r = max((a shr 16) and 255, (((p shr 16) and 255) + ((c shr 16) and 255)) shr 1)
            val g = max((a shr 8) and 255, (((p shr 8) and 255) + ((c shr 8) and 255)) shr 1)
            val b = max(a and 255, ((p and 255) + (c and 255)) shr 1)
            acc[i] = OPAQUE or (r shl 16) or (g shl 8) or b
        }
    }

    fun applyGain(px: IntArray, gain: Float) {
        val g256 = (gain * 256f).toInt()
        for (i in px.indices) {
            val p = px[i]
            val r = min(255, (((p shr 16) and 255) * g256) shr 8)
            val g = min(255, (((p shr 8) and 255) * g256) shr 8)
            val b = min(255, ((p and 255) * g256) shr 8)
            px[i] = OPAQUE or (r shl 16) or (g shl 8) or b
        }
    }

    fun meanLuma(px: IntArray, step: Int): Float {
        var sum = 0L
        var n = 0
        var i = 0
        while (i < px.size) {
            val p = px[i]
            sum += (77 * ((p shr 16) and 255) + 150 * ((p shr 8) and 255) + 29 * (p and 255)) shr 8
            n++
            i += step
        }
        return if (n == 0) 0f else sum.toFloat() / n
    }

    /** Gain per frame so brightness follows a moving average (removes flicker). */
    fun deflickerGains(lums: FloatArray, window: Int): FloatArray {
        val k = max(1, window or 1)
        val pad = k / 2
        val n = lums.size
        val out = FloatArray(n)
        for (i in 0 until n) {
            var s = 0f
            for (d in -pad..pad) s += lums[(i + d).coerceIn(0, n - 1)]
            val smooth = s / k
            out[i] = (smooth / max(lums[i], 1f)).coerceIn(0.5f, 2f)
        }
        return out
    }

    /** out = per-channel mean of the first [count] frames. */
    fun average(frames: Array<IntArray>, count: Int, out: IntArray) {
        for (i in out.indices) {
            var r = 0
            var g = 0
            var b = 0
            for (f in 0 until count) {
                val p = frames[f][i]
                r += (p shr 16) and 255
                g += (p shr 8) and 255
                b += p and 255
            }
            out[i] = OPAQUE or ((r / count) shl 16) or ((g / count) shl 8) or (b / count)
        }
    }

    /** Largest even-sized rectangle with the photo's shape that fits the box (box is swapped for portrait). Never enlarges. */
    fun fitInside(srcW: Int, srcH: Int, boxW: Int, boxH: Int): Pair<Int, Int> {
        val bw = if (srcW >= srcH) boxW else boxH
        val bh = if (srcW >= srcH) boxH else boxW
        val s = min(1.0, min(bw.toDouble() / srcW, bh.toDouble() / srcH))
        val w = max(16, (srcW * s).toInt() and 1.inv())
        val h = max(16, (srcH * s).toInt() and 1.inv())
        return Pair(w, h)
    }

    /** ARGB -> blurred 8-bit brightness (helper). */
    fun grayBlur(px: IntArray, w: Int, h: Int): ByteArray {
        val g = IntArray(w * h) { i ->
            val p = px[i]
            (77 * ((p shr 16) and 255) + 150 * ((p shr 8) and 255) + 29 * (p and 255)) shr 8
        }
        val t = IntArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                t[row + x] = g[row + max(0, x - 1)] + 2 * g[row + x] + g[row + min(w - 1, x + 1)]
            }
        }
        val out = ByteArray(w * h)
        for (y in 0 until h) {
            val up = max(0, y - 1) * w
            val dn = min(h - 1, y + 1) * w
            val row = y * w
            for (x in 0 until w) out[row + x] = ((t[up + x] + 2 * t[row + x] + t[dn + x] + 8) shr 4).toByte()
        }
        return out
    }

    /** ARGB -> planar YUV 4:2:0 (BT.709, limited range). w and h must be even. */
    fun argbToYuv420(px: IntArray, w: Int, h: Int, yOut: ByteArray, uOut: ByteArray, vOut: ByteArray) {
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val p = px[row + x]
                val r = (p shr 16) and 255
                val g = (p shr 8) and 255
                val b = p and 255
                yOut[row + x] = (((47 * r + 157 * g + 16 * b + 128) shr 8) + 16).coerceIn(16, 235).toByte()
            }
        }
        val cw = w / 2
        for (cy in 0 until h / 2) {
            for (cx in 0 until cw) {
                val i0 = (cy * 2) * w + cx * 2
                val p0 = px[i0]
                val p1 = px[i0 + 1]
                val p2 = px[i0 + w]
                val p3 = px[i0 + w + 1]
                val r = (((p0 shr 16) and 255) + ((p1 shr 16) and 255) + ((p2 shr 16) and 255) + ((p3 shr 16) and 255) + 2) shr 2
                val g = (((p0 shr 8) and 255) + ((p1 shr 8) and 255) + ((p2 shr 8) and 255) + ((p3 shr 8) and 255) + 2) shr 2
                val b = ((p0 and 255) + (p1 and 255) + (p2 and 255) + (p3 and 255) + 2) shr 2
                uOut[cy * cw + cx] = (((-26 * r - 87 * g + 112 * b + 128) shr 8) + 128).coerceIn(16, 240).toByte()
                vOut[cy * cw + cx] = (((112 * r - 102 * g - 10 * b + 128) shr 8) + 128).coerceIn(16, 240).toByte()
            }
        }
    }
}

/** Running star-trail stack (full trails), optional gap filling. */
class TrailAccumulator(private val gapFill: Boolean) {
    var acc: IntArray? = null
        private set
    private var prev: IntArray? = null

    fun add(px: IntArray): IntArray {
        val a = acc
        if (a == null) {
            val first = px.copyOf()
            acc = first
            if (gapFill) prev = px.copyOf()
            return first
        }
        Engine.lighten(a, px)
        if (gapFill) {
            val p = prev
            if (p != null) Engine.gapFill(a, p, px)
            System.arraycopy(px, 0, prev ?: px.copyOf().also { prev = it }, 0, px.size)
        }
        return a
    }
}
