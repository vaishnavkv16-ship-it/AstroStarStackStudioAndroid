package com.vaishnav.astrostack

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import kotlin.math.max

data class Photo(val uri: Uri, val name: String, val modified: Long)

object Media {

    /** Reads the file name and modification time of a picked photo. */
    fun describe(ctx: Context, uri: Uri): Photo {
        var name = uri.lastPathSegment ?: "photo"
        var modified = 0L
        try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (i >= 0) name = c.getString(i) ?: name
                }
            }
        } catch (e: Exception) {
            // keep fallback name
        }
        try {
            ctx.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val i = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                    if (i >= 0 && !c.isNull(i)) modified = c.getLong(i)
                }
            }
        } catch (e: Exception) {
            // not every provider reports it
        }
        return Photo(uri, name, modified)
    }

    fun sortPhotos(list: List<Photo>, byDate: Boolean): List<Photo> =
        if (byDate) list.sortedWith(compareBy<Photo> { it.modified }.thenComparator { a, b -> Engine.naturalCompare(a.name, b.name) })
        else list.sortedWith { a, b -> Engine.naturalCompare(a.name, b.name) }

    /**
     * Decodes JPG / PNG / WebP / HEIC / DNG (whatever the phone supports) as ARGB_8888.
     * maxSide > 0 shrinks the longest side; sample > 1 decodes a fast small copy.
     */
    fun decode(ctx: Context, uri: Uri, maxSide: Int = 0, sample: Int = 1): Bitmap {
        val src = ImageDecoder.createSource(ctx.contentResolver, uri)
        val bmp = ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            val w = info.size.width
            val h = info.size.height
            if (sample > 1) {
                decoder.setTargetSampleSize(sample)
            } else if (maxSide > 0 && max(w, h) > maxSide) {
                val s = maxSide.toFloat() / max(w, h)
                decoder.setTargetSize(max(1, (w * s).toInt()), max(1, (h * s).toInt()))
            }
        }
        if (bmp.config == Bitmap.Config.ARGB_8888) return bmp
        val copy = bmp.copy(Bitmap.Config.ARGB_8888, false)
        bmp.recycle()
        return copy
    }

    /** Decodes a photo and returns its pixels at exactly w x h. */
    fun decodePixels(ctx: Context, uri: Uri, w: Int, h: Int, out: IntArray) {
        var bmp = decode(ctx, uri, maxSide = max(w, h))
        if (bmp.width != w || bmp.height != h) {
            val scaled = Bitmap.createScaledBitmap(bmp, w, h, true)
            if (scaled !== bmp) bmp.recycle()
            bmp = scaled
        }
        bmp.getPixels(out, 0, w, 0, 0, w, h)
        bmp.recycle()
    }

    fun savePng(ctx: Context, bmp: Bitmap, baseName: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "$baseName.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/AstroStarStack")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw RuntimeException("Could not create the picture file")
        val stream = ctx.contentResolver.openOutputStream(uri) ?: throw RuntimeException("Could not open the picture file")
        stream.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        ctx.contentResolver.update(uri, values, null, null)
        return uri
    }
}

/**
 * Writes an H.264 MP4 into Movies/AstroStarStack using the phone's hardware encoder.
 * Frames are handed over as raw YUV with exact timestamps, so the frame rate is always correct.
 */
class VideoWriter(
    private val ctx: Context,
    val width: Int,
    val height: Int,
    private val fps: Int,
    bitrate: Int,
    baseName: String
) {
    val uri: Uri
    private val pfd: ParcelFileDescriptor
    private val codec: MediaCodec
    private val muxer: MediaMuxer
    private val info = MediaCodec.BufferInfo()
    private var track = -1
    private var started = false
    private var frameIndex = 0L
    private val yBuf = ByteArray(width * height)
    private val uBuf = ByteArray(width * height / 4)
    private val vBuf = ByteArray(width * height / 4)

    init {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "$baseName.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/AstroStarStack")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        uri = ctx.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw RuntimeException("Could not create the video file")
        pfd = ctx.contentResolver.openFileDescriptor(uri, "rw") ?: throw RuntimeException("Could not open the video file")

        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
            setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
            setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
        }
        val encoderName = MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(format)
        if (encoderName == null) {
            cleanupFile()
            throw UnsupportedOperationException("This phone cannot encode ${width}x$height video at $fps fps. Choose a smaller size or lower speed.")
        }
        codec = MediaCodec.createByCodecName(encoderName)
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
        } catch (e: Exception) {
            codec.release()
            cleanupFile()
            throw e
        }
        muxer = MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    }

    private fun cleanupFile() {
        try { pfd.close() } catch (e: Exception) { }
        try { ctx.contentResolver.delete(uri, null, null) } catch (e: Exception) { }
    }

    /** Adds one frame. Pass null to repeat the previous frame without converting it again. */
    fun addFrame(px: IntArray?) {
        if (px != null) Engine.argbToYuv420(px, width, height, yBuf, uBuf, vBuf)
        var tries = 0
        while (true) {
            val idx = codec.dequeueInputBuffer(10_000)
            if (idx >= 0) {
                val img = codec.getInputImage(idx) ?: throw RuntimeException("The video encoder gave no input buffer")
                fillPlane(img.planes[0], yBuf, width, height)
                fillPlane(img.planes[1], uBuf, width / 2, height / 2)
                fillPlane(img.planes[2], vBuf, width / 2, height / 2)
                codec.queueInputBuffer(idx, 0, width * height * 3 / 2, frameIndex * 1_000_000L / fps, 0)
                frameIndex++
                break
            }
            drain(false)
            if (++tries > 3000) throw RuntimeException("The video encoder stopped responding")
        }
        drain(false)
    }

    private fun fillPlane(p: Image.Plane, src: ByteArray, w: Int, h: Int) {
        val buf = p.buffer
        val rowStride = p.rowStride
        val pixelStride = p.pixelStride
        if (pixelStride == 1 && rowStride == w) {
            buf.position(0)
            buf.put(src, 0, w * h)
            return
        }
        if (pixelStride == 1) {
            for (r in 0 until h) {
                buf.position(r * rowStride)
                buf.put(src, r * w, w)
            }
            return
        }
        val limit = buf.limit()
        for (r in 0 until h) {
            val base = r * rowStride
            for (c in 0 until w) {
                val pos = base + c * pixelStride
                if (pos < limit) buf.put(pos, src[r * w + c])
            }
        }
    }

    private fun drain(endOfStream: Boolean) {
        var idle = 0
        while (true) {
            val out = codec.dequeueOutputBuffer(info, if (endOfStream) 10_000 else 2_000)
            if (out == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!endOfStream) return
                if (++idle > 3000) throw RuntimeException("The video encoder did not finish")
            } else if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track = muxer.addTrack(codec.outputFormat)
                muxer.start()
                started = true
            } else if (out >= 0) {
                val data = codec.getOutputBuffer(out)
                if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0
                if (data != null && info.size > 0 && started) {
                    data.position(info.offset)
                    data.limit(info.offset + info.size)
                    muxer.writeSampleData(track, data, info)
                }
                codec.releaseOutputBuffer(out, false)
                if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return
            }
        }
    }

    fun finish(): Uri {
        var tries = 0
        while (true) {
            val idx = codec.dequeueInputBuffer(10_000)
            if (idx >= 0) {
                codec.queueInputBuffer(idx, 0, 0, frameIndex * 1_000_000L / fps, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                break
            }
            drain(false)
            if (++tries > 3000) throw RuntimeException("The video encoder stopped responding")
        }
        drain(true)
        codec.stop()
        codec.release()
        if (started) muxer.stop()
        muxer.release()
        pfd.close()
        val values = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
        ctx.contentResolver.update(uri, values, null, null)
        return uri
    }

    /** Stops everything and deletes the half-written file. */
    fun abort() {
        try { codec.stop() } catch (e: Exception) { }
        try { codec.release() } catch (e: Exception) { }
        try { muxer.release() } catch (e: Exception) { }
        cleanupFile()
    }
}
