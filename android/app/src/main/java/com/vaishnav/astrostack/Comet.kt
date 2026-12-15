package com.vaishnav.astrostack

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * Forward / Reverse comet rendering.
 *
 * Every output frame t is   screen( head(F[t]),  tail(t) )   where
 *   Forward comet:  tail(t) = max over k = 1..N-1 of  w(k) * star(F[t - k])
 *   Reverse comet:  tail(t) = max over k = 1..N-1 of  w(k) * star(F[t + k])
 * w(k) = (1 - k/N)^gamma is a finite window that reaches exactly 0 at k = N, so a tail never ends
 * with a sudden cut. gamma comes from "Fade strength". star() is the frame with the sky background
 * and noise removed, so noise is never accumulated.
 *
 * The max over a window is kept exactly with a running "layer": each pixel remembers the strongest
 * still-visible contribution (its colour at full strength and how many frames old it is). Because w is
 * log-concave, a contribution that loses to a newer one can never win again, so one pass over the
 * frames gives the exact result and only 1 frame of state is needed (not N frames).
 *
 * Reverse needs the future, so the frames are walked backwards once; the layer of every frame is saved
 * to a small compressed file (sparse: only star pixels), then a forward pass reads those files in
 * normal order. Nothing but the current frame and one layer is ever held in memory.
 */

enum class CometDirection { FORWARD, REVERSE }

/** User settings of one comet mode. Values are clamped to the ranges shown in the app. */
class CometSettings(
    trailLength: Int = 150,
    fade: Float = 0.35f,
    tailOpacity: Float = 0.9f,
    headBrightness: Float = 1.3f,
    smoothness: Float = 0.5f
) {
    val trailLength: Int = trailLength.coerceIn(10, 300)   // frames
    val fade: Float = fade.coerceIn(0f, 1f)                // 0 = long bright tail, 1 = tail dies off quickly
    val tailOpacity: Float = tailOpacity.coerceIn(0f, 1f)
    val headBrightness: Float = headBrightness.coerceIn(0f, 2f)
    val smoothness: Float = smoothness.coerceIn(0f, 1f)    // bridges the gaps between star positions
}

/** Where the frames come from (the app decodes photos; the tests generate them). */
interface CometFrameSource {
    val count: Int
    val width: Int
    val height: Int
    /** Fills [out] with ARGB pixels of frame [i]. Returns false when the frame cannot be read. */
    fun load(i: Int, out: IntArray): Boolean
}

class CometControl(val progress: (Int, Int, String) -> Unit, val cancelled: () -> Boolean) {
    fun check() {
        if (cancelled()) throw CancelledException()
    }
}

/** Per-channel sky background level of a frame, smoothed over time so the tail does not flicker. */
class NoiseFloor {
    private val level = FloatArray(3)
    private var started = false
    private val hist = Array(3) { IntArray(256) }

    fun update(px: IntArray): IntArray {
        for (h in hist) h.fill(0)
        val step = max(1, px.size / 200_000) or 1
        var count = 0
        var i = 0
        while (i < px.size) {
            val p = px[i]
            hist[0][(p shr 16) and 255]++
            hist[1][(p shr 8) and 255]++
            hist[2][p and 255]++
            count++
            i += step
        }
        for (c in 0 until 3) {
            val h = hist[c]
            var acc = 0
            var med = 0
            var p84 = 255
            var gotMed = false
            for (v in 0 until 256) {
                acc += h[v]
                if (!gotMed && acc * 2 >= count) { med = v; gotMed = true }
                if (acc * 100 >= count * 84) { p84 = v; break }
            }
            val sigma = max(1.5f, (p84 - med).toFloat())
            val target = min(250f, med + 2.5f * sigma)
            level[c] = if (!started) target else level[c] * 0.75f + target * 0.25f
        }
        started = true
        return IntArray(3) { level[it].roundToInt() }
    }
}

/** The running tail layer: per pixel the strongest contribution still visible, and its age in frames. */
class CometLayer(val w: Int, val h: Int, private val s: CometSettings) {
    private val n = w * h
    private val color = IntArray(n)          // 0xRRGGBB at full strength, 0 = nothing here
    private val age = ShortArray(n)
    private val len = s.trailLength
    private val lut = IntArray(len + 1)      // w(age) in 0..65536, 0 from age == len on
    private val op256 = (s.tailOpacity * 256f).roundToInt()
    private val head256 = (s.headBrightness * 256f).roundToInt()
    private val offX: IntArray
    private val offY: IntArray
    private val offW: IntArray               // brightness 0..256 of the smoothing splat at that offset

    init {
        val gamma = 0.6 + s.fade * 3.4
        for (k in 0..len) lut[k] = if (k >= len) 0 else (65536.0 * (1.0 - k.toDouble() / len).pow(gamma)).toInt()
        val radius = (s.smoothness * 3f * max(1f, w / 1920f)).roundToInt()
        val xs = ArrayList<Int>()
        val ys = ArrayList<Int>()
        val ws = ArrayList<Int>()
        for (dy in -radius..radius) for (dx in -radius..radius) {
            val d = sqrt((dx * dx + dy * dy).toDouble())
            if (d > radius + 0.01) continue
            xs.add(dx); ys.add(dy)
            ws.add(if (radius == 0) 256 else (256.0 * (1.0 - 0.4 * d / (radius + 0.5))).toInt())
        }
        offX = xs.toIntArray(); offY = ys.toIntArray(); offW = ws.toIntArray()
    }

    fun clear() {
        color.fill(0)
        age.fill(0)
    }

    /** One frame has passed: everything gets one frame older, contributions that reach the end vanish. */
    fun advance() {
        for (i in 0 until n) {
            if (color[i] != 0) {
                val a = age[i] + 1
                if (a >= len) color[i] = 0 else age[i] = a.toShort()
            }
        }
    }

    private fun maxCh(c: Int): Int = max((c shr 16) and 255, max((c shr 8) and 255, c and 255))

    private fun mergeAt(i: Int, s: Int, m: Int) {
        val c = color[i]
        if (c == 0 || m * 65536 >= maxCh(c) * lut[age[i].toInt()]) {
            color[i] = s
            age[i] = 0
        }
    }

    /** Adds the stars of [px] (background removed, smoothed by the splat) as age 0. Call after render(). */
    fun merge(px: IntArray, floor: IntArray) {
        val fr = floor[0]; val fg = floor[1]; val fb = floor[2]
        val kr = 255 * 256 / (255 - fr)
        val kg = 255 * 256 / (255 - fg)
        val kb = 255 * 256 / (255 - fb)
        val single = offX.size == 1
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val p = px[row + x]
                val r0 = (p shr 16) and 255
                val g0 = (p shr 8) and 255
                val b0 = p and 255
                if (r0 <= fr && g0 <= fg && b0 <= fb) continue
                val r = if (r0 > fr) min(255, ((r0 - fr) * kr) shr 8) else 0
                val g = if (g0 > fg) min(255, ((g0 - fg) * kg) shr 8) else 0
                val b = if (b0 > fb) min(255, ((b0 - fb) * kb) shr 8) else 0
                val m = max(r, max(g, b))
                if (m < 8) continue
                if (single) {
                    mergeAt(row + x, (r shl 16) or (g shl 8) or b, m)
                    continue
                }
                for (k in offX.indices) {
                    val nx = x + offX[k]
                    val ny = y + offY[k]
                    if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                    val f = offW[k]
                    val sm = (m * f) shr 8
                    if (sm < 4) continue
                    val packed = if (f == 256) (r shl 16) or (g shl 8) or b
                    else (((r * f) shr 8) shl 16) or (((g * f) shr 8) shl 8) or ((b * f) shr 8)
                    mergeAt(ny * w + nx, packed, sm)
                }
            }
        }
    }

    /** One channel: sky background stays as it is, the light above the sky is max(star light, tail light). */
    private fun mixChannel(v: Int, floor: Int, tail: Int): Int {
        val bg = if (v < floor) v else floor
        var star = v - bg
        if (head256 != 256) star = (star * head256) shr 8
        return min(255, bg + max(star, tail))
    }

    /**
     * out = the frame with its stars scaled by Head brightness and the tail added behind them. The tail is
     * combined with the star light by max(), so a head is never made brighter by its own tail and the tail
     * fades smoothly into the sky. [px] is not changed.
     */
    fun render(px: IntArray, out: IntArray, floor: IntArray) {
        val fr = floor[0]; val fg = floor[1]; val fb = floor[2]
        for (i in 0 until n) {
            val p = px[i]
            val c = color[i]
            var tr = 0
            var tg = 0
            var tb = 0
            if (c != 0) {
                val wt = (lut[age[i].toInt()] * op256) shr 8          // 0..65536
                if (wt > 0) {
                    tr = (((c shr 16) and 255) * wt) shr 16
                    tg = (((c shr 8) and 255) * wt) shr 16
                    tb = ((c and 255) * wt) shr 16
                }
            }
            val r = mixChannel((p shr 16) and 255, fr, tr)
            val g = mixChannel((p shr 8) and 255, fg, tg)
            val b = mixChannel(p and 255, fb, tb)
            out[i] = -16777216 or (r shl 16) or (g shl 8) or b
        }
    }

    // ---- disk cache of a layer (sparse + compressed) ----------------------------------------------
    fun write(file: File) {
        val raw = java.io.ByteArrayOutputStream(1 shl 16)
        var last = -1
        for (i in 0 until n) {
            val c = color[i]
            if (c == 0) continue
            putVar(raw, i - last)
            last = i
            raw.write((c shr 16) and 255); raw.write((c shr 8) and 255); raw.write(c and 255)
            putVar(raw, age[i].toInt())
        }
        putVar(raw, 0) // end marker (a real delta is always >= 1)
        val def = Deflater(1)
        try {
            DeflaterOutputStream(BufferedOutputStream(FileOutputStream(file), 1 shl 16), def).use { raw.writeTo(it) }
        } finally {
            def.end()
        }
    }

    fun read(file: File) {
        clear()
        DataInputStream(InflaterInputStream(BufferedInputStream(FileInputStream(file), 1 shl 16))).use { inp ->
            var idx = -1
            while (true) {
                val d = getVar(inp)
                if (d == 0) break
                idx += d
                val r = inp.readUnsignedByte()
                val g = inp.readUnsignedByte()
                val b = inp.readUnsignedByte()
                val a = getVar(inp)
                color[idx] = (r shl 16) or (g shl 8) or b
                age[idx] = a.toShort()
            }
        }
    }

    private fun putVar(o: java.io.OutputStream, v: Int) {
        var x = v
        while (x >= 128) { o.write((x and 127) or 128); x = x ushr 7 }
        o.write(x)
    }

    private fun getVar(i: DataInputStream): Int {
        var shift = 0
        var v = 0
        while (true) {
            val b = i.readUnsignedByte()
            v = v or ((b and 127) shl shift)
            if (b < 128) return v
            shift += 7
        }
    }
}

/** Temporary files of a reverse render. Always purge() in a finally block. */
class CometCache(parent: File) {
    val dir = File(parent, "comet_" + System.nanoTime())

    init {
        if (!dir.mkdirs() && !dir.isDirectory) throw IOException("Could not create the temporary folder")
    }

    fun file(i: Int) = File(dir, "layer_$i.bin")

    fun purge() {
        dir.deleteRecursively()
    }

    companion object {
        /** Removes folders left behind by a crashed run. Safe because only one job runs at a time. */
        fun sweep(parent: File) {
            parent.listFiles { f -> f.isDirectory && f.name.startsWith("comet_") }?.forEach { it.deleteRecursively() }
        }
    }
}

/** One way of turning a frame sequence into comet output. */
abstract class CometStrategy(val settings: CometSettings) {
    /** Calls [emit] once per output frame, in normal playback order. Returns the number of unreadable frames. */
    abstract fun renderVideo(src: CometFrameSource, ctl: CometControl, emit: (IntArray) -> Unit): Int

    /** One still picture: Forward = comet heads at the last frame, Reverse = comet heads at the first frame. */
    abstract fun renderStill(src: CometFrameSource, ctl: CometControl): IntArray

    protected fun newBuffers(src: CometFrameSource) = IntArray(src.width * src.height)
}

/** Tail behind the star: frame t uses frames t-1, t-2 ... t-N. One pass, no disk. */
class ForwardCometStrategy(settings: CometSettings) : CometStrategy(settings) {

    override fun renderVideo(src: CometFrameSource, ctl: CometControl, emit: (IntArray) -> Unit): Int {
        val layer = CometLayer(src.width, src.height, settings)
        val px = newBuffers(src)
        val out = newBuffers(src)
        val nf = NoiseFloor()
        var skipped = 0
        for (t in 0 until src.count) {
            ctl.check()
            ctl.progress(t, src.count, "Rendering forward comet ${t + 1}/${src.count}")
            if (!src.load(t, px)) { skipped++; continue }
            layer.advance()
            val floor = nf.update(px)
            layer.render(px, out, floor)
            emit(out)
            layer.merge(px, floor)
        }
        return skipped
    }

    override fun renderStill(src: CometFrameSource, ctl: CometControl): IntArray {
        val px = newBuffers(src)
        var last = src.count - 1
        while (last >= 0 && !src.load(last, px)) last--
        if (last < 0) throw RuntimeException("None of the photos could be opened")
        val layer = CometLayer(src.width, src.height, settings)
        val nf = NoiseFloor()
        for (t in 0 until last) {
            ctl.check()
            ctl.progress(t, src.count, "Stacking forward comet ${t + 1}/${src.count}")
            if (!src.load(t, px)) continue
            layer.advance()
            layer.merge(px, nf.update(px))
        }
        src.load(last, px)
        layer.advance()
        layer.render(px, px, nf.update(px))   // in place: every pixel only depends on itself
        return px
    }
}

/** Tail in front of the star: frame t uses frames t+1, t+2 ... t+N, with the video still playing forwards. */
class ReverseCometStrategy(settings: CometSettings, private val cacheParent: File) : CometStrategy(settings) {

    override fun renderVideo(src: CometFrameSource, ctl: CometControl, emit: (IntArray) -> Unit): Int {
        val n = src.count
        CometCache.sweep(cacheParent)
        val cache = CometCache(cacheParent)
        try {
            val layer = CometLayer(src.width, src.height, settings)
            val px = newBuffers(src)
            val out = newBuffers(src)
            // pass 1: walk backwards through time, remembering what the future looks like from every frame
            val nfBack = NoiseFloor()
            for (i in n - 1 downTo 0) {
                ctl.check()
                ctl.progress(n - 1 - i, 2 * n, "Looking ahead ${n - i}/$n")
                layer.advance()
                try {
                    layer.write(cache.file(i))
                } catch (e: IOException) {
                    throw RuntimeException("Not enough free storage for the temporary comet cache", e)
                }
                if (src.load(i, px)) layer.merge(px, nfBack.update(px))
            }
            // pass 2: normal order, the stored future trail goes behind each frame
            val nf = NoiseFloor()
            var skipped = 0
            for (t in 0 until n) {
                ctl.check()
                ctl.progress(n + t, 2 * n, "Rendering reverse comet ${t + 1}/$n")
                val f = cache.file(t)
                if (!src.load(t, px)) { skipped++; f.delete(); continue }
                layer.read(f)
                f.delete()
                layer.render(px, out, nf.update(px))
                emit(out)
            }
            return skipped
        } finally {
            cache.purge()
        }
    }

    override fun renderStill(src: CometFrameSource, ctl: CometControl): IntArray {
        val px = newBuffers(src)
        var first = 0
        while (first < src.count && !src.load(first, px)) first++
        if (first >= src.count) throw RuntimeException("None of the photos could be opened")
        val layer = CometLayer(src.width, src.height, settings)
        val nf = NoiseFloor()
        for (i in src.count - 1 downTo first + 1) {
            ctl.check()
            ctl.progress(src.count - 1 - i, src.count, "Stacking reverse comet ${src.count - i}/${src.count}")
            if (!src.load(i, px)) continue
            layer.advance()
            layer.merge(px, nf.update(px))
        }
        src.load(first, px)
        layer.advance()
        layer.render(px, px, nf.update(px))
        return px
    }
}

object Comet {
    fun strategy(dir: CometDirection, s: CometSettings, cacheParent: File): CometStrategy =
        if (dir == CometDirection.FORWARD) ForwardCometStrategy(s) else ReverseCometStrategy(s, cacheParent)
}
