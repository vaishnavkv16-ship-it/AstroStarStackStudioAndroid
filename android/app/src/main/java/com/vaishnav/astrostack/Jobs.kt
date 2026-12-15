package com.vaishnav.astrostack

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.pow

typealias Progress = (done: Int, total: Int, message: String) -> Unit

/** [cometMode]: 0 = the existing styles, 1 = Forward Comet, 2 = Reverse Comet (settings in [cometSettings]). */
class TrailOptions(
    val gapFill: Boolean,
    val maxSide: Int,
    val cometMode: Int = 0,
    val cometSettings: CometSettings? = null,
    val dotEvery: Int = 1            // 1 = continuous trails; 3 = only every 3rd photo is stacked, so trails become dotted
)

class TimelapseOptions(
    val effect: Int,            // 0 normal, 1 growing trails, 2 forward comet, 3 reverse comet
    val fps: Int,
    val boxW: Int,
    val boxH: Int,
    val deflicker: Boolean,
    val blend: Int,             // 1 = off, 2/3/5 = frames blended
    val holdSeconds: Int,
    val cometSettings: CometSettings? = null   // used by effect 2 = Forward Comet, 3 = Reverse Comet
)

class TrailResult(val uri: Uri, val preview: Bitmap, val skipped: Int)
class VideoResult(val uri: Uri, val skipped: Int, val width: Int, val height: Int)

object Jobs {

    private fun stamp(): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    /** Stacks all photos into one star-trail picture and saves it as PNG. */
    fun makeStarTrail(ctx: Context, photos: List<Photo>, o: TrailOptions, progress: Progress, cancelled: () -> Boolean): TrailResult {
        if (o.cometMode != 0 && o.cometSettings != null) return makeCometTrail(ctx, photos, o, progress, cancelled)
        val acc = TrailAccumulator(o.gapFill && o.dotEvery <= 1)   // filling gaps would turn the dots back into lines
        var w = 0
        var h = 0
        var px = IntArray(0)
        var used = 0
        var skipped = 0
        for ((i, p) in photos.withIndex()) {
            if (cancelled()) throw CancelledException()
            progress(i, photos.size, "Stacking ${p.name}")
            if (o.dotEvery > 1 && i % o.dotEvery != 0) continue
            try {
                var bmp = Media.decode(ctx, p.uri, maxSide = o.maxSide)
                if (w == 0) {
                    w = bmp.width
                    h = bmp.height
                    px = IntArray(w * h)
                } else if (bmp.width != w || bmp.height != h) {
                    val scaled = Bitmap.createScaledBitmap(bmp, w, h, true)
                    if (scaled !== bmp) bmp.recycle()
                    bmp = scaled
                }
                bmp.getPixels(px, 0, w, 0, 0, w, h)
                bmp.recycle()
                acc.add(px)
                used++
            } catch (e: CancelledException) {
                throw e
            } catch (e: Exception) {
                skipped++
            }
        }
        val result = acc.acc ?: throw RuntimeException("None of the photos could be opened")
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(result, 0, w, 0, 0, w, h)
        progress(photos.size, photos.size, "Saving picture…")
        val uri = Media.savePng(ctx, out, "StarTrail_${stamp()}")
        return TrailResult(uri, out, skipped)
    }

    private fun bitrateFor(w: Int, h: Int): Int {
        val area = w.toLong() * h
        return when {
            area >= 6_000_000L -> 50_000_000
            area >= 1_800_000L -> 20_000_000
            else -> 10_000_000
        }
    }

    /** Renders the photos into an MP4: normal timelapse, growing star trails, Forward or Reverse Comet. */
    fun makeTimelapse(ctx: Context, photos: List<Photo>, o: TimelapseOptions, progress: Progress, cancelled: () -> Boolean): VideoResult {
        if (o.effect >= 2 && o.cometSettings != null) return makeCometTimelapse(ctx, photos, o, progress, cancelled)
        val n = photos.size
        val probe = Media.decode(ctx, photos[0].uri, maxSide = max(o.boxW, o.boxH))
        val size = Engine.fitInside(probe.width, probe.height, o.boxW, o.boxH)
        probe.recycle()
        val w = size.first
        val h = size.second
        val eff = if (o.effect >= 2) 0 else o.effect
        var gains: FloatArray? = null
        if (o.deflicker && eff == 0) gains = measureGains(ctx, photos, progress, cancelled)

        val writer = VideoWriter(ctx, w, h, o.fps, bitrateFor(w, h), "Timelapse_${stamp()}")
        var skipped = 0
        try {
            val px = IntArray(w * h)
            val trail = if (eff == 1) TrailAccumulator(false) else null
            val ring = if (trail == null && o.blend > 1) Array(o.blend) { IntArray(w * h) } else null
            val blended = if (ring != null) IntArray(w * h) else null
            var frames = 0
            var lastFrame: IntArray? = null
            for (i in 0 until n) {
                if (cancelled()) throw CancelledException()
                progress(i, n, "Rendering frame ${i + 1}/$n")
                try {
                    Media.decodePixels(ctx, photos[i].uri, w, h, px)
                } catch (e: CancelledException) {
                    throw e
                } catch (e: Exception) {
                    skipped++
                    continue
                }
                gains?.let { Engine.applyGain(px, it[i]) }
                val frame: IntArray = when {
                    trail != null -> trail.add(px)
                    ring != null && blended != null -> {
                        System.arraycopy(px, 0, ring[frames % o.blend], 0, px.size)
                        Engine.average(ring, minOf(frames + 1, o.blend), blended)
                        blended
                    }
                    else -> px
                }
                writer.addFrame(frame)
                lastFrame = frame
                frames++
            }
            if (frames == 0) throw RuntimeException("None of the photos could be opened")
            if (trail != null && o.holdSeconds > 0 && lastFrame != null) {
                for (k in 0 until o.fps * o.holdSeconds) {
                    if (cancelled()) throw CancelledException()
                    writer.addFrame(null)
                }
            }
            progress(n, n, "Finishing video…")
            val uri = writer.finish()
            return VideoResult(uri, skipped, w, h)
        } catch (t: Throwable) {
            writer.abort()
            throw t
        }
    }

    /** Brightness of every photo (fast, small copies) -> gain per frame that removes brightness flicker. */
    private fun measureGains(ctx: Context, photos: List<Photo>, progress: Progress, cancelled: () -> Boolean): FloatArray {
        val n = photos.size
        val lums = FloatArray(n)
        var last = 100f
        for (i in 0 until n) {
            if (cancelled()) throw CancelledException()
            progress(i, n, "Measuring brightness ${i + 1}/$n")
            try {
                val b = Media.decode(ctx, photos[i].uri, sample = 8)
                val tmp = IntArray(b.width * b.height)
                b.getPixels(tmp, 0, b.width, 0, 0, b.width, b.height)
                b.recycle()
                last = Engine.meanLuma(tmp, 4).coerceAtLeast(1f)
            } catch (e: Exception) {
                // reuse the previous brightness
            }
            lums[i] = last
        }
        return Engine.deflickerGains(lums, 7)
    }

    /** Photos as frames for the comet engine (decoded on demand, brightness-matched, never all in memory). */
    private class PhotoFrames(
        private val ctx: Context,
        private val photos: List<Photo>,
        override val width: Int,
        override val height: Int,
        private val gains: FloatArray?
    ) : CometFrameSource {
        override val count: Int get() = photos.size
        override fun load(i: Int, out: IntArray): Boolean = try {
            Media.decodePixels(ctx, photos[i].uri, width, height, out)
            gains?.let { Engine.applyGain(out, it[i]) }
            true
        } catch (e: CancelledException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    private fun cometStrategy(ctx: Context, mode: Int, s: CometSettings) =
        Comet.strategy(if (mode == 1) CometDirection.FORWARD else CometDirection.REVERSE, s, ctx.cacheDir)

    /** Forward Comet (effect 2) and Reverse Comet (effect 3) as MP4. Normal frame order in both. */
    private fun makeCometTimelapse(ctx: Context, photos: List<Photo>, o: TimelapseOptions, progress: Progress, cancelled: () -> Boolean): VideoResult {
        val s = o.cometSettings ?: CometSettings()
        val probe = Media.decode(ctx, photos[0].uri, maxSide = max(o.boxW, o.boxH))
        val size = Engine.fitInside(probe.width, probe.height, o.boxW, o.boxH)
        probe.recycle()
        val w = size.first
        val h = size.second
        val gains = measureGains(ctx, photos, progress, cancelled)   // always on: no brightness flicker in the output
        val forward = o.effect == 2
        val writer = VideoWriter(ctx, w, h, o.fps, bitrateFor(w, h), (if (forward) "ForwardComet_" else "ReverseComet_") + stamp())
        try {
            var frames = 0
            val skipped = cometStrategy(ctx, o.effect - 1, s).renderVideo(PhotoFrames(ctx, photos, w, h, gains), CometControl(progress, cancelled)) { f ->
                writer.addFrame(f)
                frames++
            }
            if (frames == 0) throw RuntimeException("None of the photos could be opened")
            if (forward && o.holdSeconds > 0) {
                for (k in 0 until o.fps * o.holdSeconds) {
                    if (cancelled()) throw CancelledException()
                    writer.addFrame(null)
                }
            }
            progress(photos.size, photos.size, "Finishing video…")
            return VideoResult(writer.finish(), skipped, w, h)
        } catch (t: Throwable) {
            writer.abort()
            throw t
        }
    }

    /** Forward / Reverse Comet star trail picture (PNG). Forward: heads at the last photo. Reverse: heads at the first. */
    private fun makeCometTrail(ctx: Context, photos: List<Photo>, o: TrailOptions, progress: Progress, cancelled: () -> Boolean): TrailResult {
        val s = o.cometSettings ?: CometSettings()
        val side = if (o.maxSide == 0 || o.maxSide > 4096) 4096 else o.maxSide   // keeps memory in check
        val probe = Media.decode(ctx, photos[0].uri, maxSide = side)
        val w = probe.width and 1.inv()
        val h = probe.height and 1.inv()
        probe.recycle()
        val px = cometStrategy(ctx, o.cometMode, s).renderStill(PhotoFrames(ctx, photos, w, h, null), CometControl(progress, cancelled))
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(px, 0, w, 0, 0, w, h)
        progress(photos.size, photos.size, "Saving picture…")
        val name = (if (o.cometMode == 1) "ForwardCometTrail_" else "ReverseCometTrail_") + stamp()
        return TrailResult(Media.savePng(ctx, out, name), out, 0)
    }
}
