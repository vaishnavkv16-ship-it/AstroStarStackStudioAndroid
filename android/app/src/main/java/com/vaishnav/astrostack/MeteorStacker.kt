package com.vaishnav.astrostack

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Lightweight transient-streak detector; no native OpenCV dependency required. */
object MeteorStacker {
    data class Detection(val frameIndex: Int, val pixelCount: Int, val left: Int, val top: Int, val right: Int, val bottom: Int)
    data class Result(val pixels: IntArray, val detections: List<Detection>, val width: Int, val height: Int)

    fun detectAndStack(base: IntArray, frame: IntArray, width: Int, height: Int, frameIndex: Int,
                       sensitivity: Int = 35, minLength: Int = 10): Pair<IntArray, List<Detection>> {
        require(base.size == width * height && frame.size == base.size)
        val n = base.size
        val candidate = BooleanArray(n)
        for (i in 0 until n) {
            val b = base[i]; val f = frame[i]
            val br = (b shr 16) and 255; val bg = (b shr 8) and 255; val bb = b and 255
            val fr = (f shr 16) and 255; val fg = (f shr 8) and 255; val fb = f and 255
            val baseL = (br * 30 + bg * 59 + bb * 11) / 100
            val frameL = (fr * 30 + fg * 59 + fb * 11) / 100
            candidate[i] = frameL >= 48 && frameL - baseL >= sensitivity &&
                abs(fr - br) + abs(fg - bg) + abs(fb - bb) >= sensitivity * 2
        }
        val visited = BooleanArray(n)
        val queue = IntArray(n)
        val keep = IntArray(n)
        var keepCount = 0
        val found = ArrayList<Detection>()
        for (start in 0 until n) {
            if (!candidate[start] || visited[start]) continue
            var head = 0; var tail = 0
            queue[tail++] = start; visited[start] = true
            var minX = width; var minY = height; var maxX = 0; var maxY = 0; var count = 0
            while (head < tail) {
                val at = queue[head++]
                val x = at % width; val y = at / width
                minX = min(minX, x); minY = min(minY, y); maxX = max(maxX, x); maxY = max(maxY, y)
                count++
                for (dy in -1..1) for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val nx = x + dx; val ny = y + dy
                    if (nx !in 0 until width || ny !in 0 until height) continue
                    val ni = ny * width + nx
                    if (candidate[ni] && !visited[ni]) { visited[ni] = true; queue[tail++] = ni }
                }
            }
            val bw = maxX - minX + 1; val bh = maxY - minY + 1
            val longSide = max(bw, bh); val shortSide = max(1, min(bw, bh))
            if (longSide >= minLength && longSide.toFloat() / shortSide >= 2.0f && count >= 4) {
                for (k in 0 until tail) keep[keepCount++] = queue[k]
                found.add(Detection(frameIndex, count, minX, minY, maxX, maxY))
            }
        }
        return IntArray(keepCount) { keep[it] } to found
    }

    class Session(private val base: IntArray, val width: Int, val height: Int,
                  private val sensitivity: Int = 35, private val minLength: Int = 10) {
        private val output = base.copyOf()
        private val detections = ArrayList<Detection>()
        private var frameIndex = 0

        fun addFrame(frame: IntArray) {
            frameIndex++
            if (frame.size != base.size) return
            val (indices, found) = detectAndStack(base, frame, width, height, frameIndex, sensitivity, minLength)
            for (index in indices) {
                val src = frame[index]; val dst = output[index]
                val r = max((dst shr 16) and 255, (src shr 16) and 255)
                val g = max((dst shr 8) and 255, (src shr 8) and 255)
                val b = max(dst and 255, src and 255)
                output[index] = (0xff shl 24) or (r shl 16) or (g shl 8) or b
            }
            detections.addAll(found)
        }

        fun result(): Result = Result(output, detections.toList(), width, height)
    }

}
