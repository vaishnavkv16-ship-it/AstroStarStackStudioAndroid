package com.vaishnav.astrostack

import android.os.SystemClock
import java.util.ArrayDeque
import java.util.Locale

/**
 * Timing of the running job: elapsed time, speed and remaining time.
 * Uses the monotonic clock (SystemClock.elapsedRealtime) so changes of the phone's date/time never matter.
 * Speed and remaining time come from a rolling window of the last few seconds, so the estimate follows the
 * real speed without jumping around, and it stays "unknown" at the start and during stalls instead of guessing.
 */
class ProcessingStats(private val clock: () -> Long = { SystemClock.elapsedRealtime() }) {

    class Snapshot(
        val done: Int,
        val total: Int,
        val elapsedMs: Long,
        val perSecond: Float,      // 0 = not known yet
        val remainingMs: Long,     // -1 = not known yet
        val finished: Boolean
    ) {
        val percent: Int get() = if (total > 0) (done.toLong() * 100 / total).toInt().coerceIn(0, 100) else 0
        val totalMs: Long get() = if (remainingMs >= 0) elapsedMs + remainingMs else -1
    }

    private class Sample(val t: Long, val done: Int)

    private val lock = Any()
    private val window = ArrayDeque<Sample>()
    private var startMs = 0L
    private var endMs = 0L
    private var running = false
    private var done = 0
    private var total = 0
    private var lastAdvanceMs = 0L

    fun start() {
        synchronized(lock) {
        startMs = clock()
        endMs = 0L
        running = true
        done = 0
        total = 0
        lastAdvanceMs = startMs
        window.clear()
        }
    }

    fun update(d: Int, t: Int) {
        synchronized(lock) {
        if (!running) return
        val now = clock()
        if (d > done) lastAdvanceMs = now
        done = d
        total = t
        // keep one sample per 250 ms, forget anything older than the window
        val last = window.peekLast()
        if (last == null || now - last.t >= 250 || d == t) window.addLast(Sample(now, d))
        while (window.size > 2 && now - window.peekFirst()!!.t > WINDOW_MS) window.removeFirst()
        }
    }

    fun finish() {
        synchronized(lock) {
            if (running) {
                endMs = clock()
                running = false
            }
        }
    }

    fun snapshot(): Snapshot = synchronized(lock) {
        val now = if (running) clock() else endMs
        val elapsed = (now - startMs).coerceAtLeast(0)
        var rate = 0f   // steps per millisecond
        val first = window.peekFirst()
        val last = window.peekLast()
        if (first != null && last != null && last.t - first.t >= 2_000 && last.done > first.done) {
            rate = (last.done - first.done).toFloat() / (last.t - first.t)
        } else if (elapsed >= MIN_WARMUP_MS && done > 0) {
            rate = done.toFloat() / elapsed      // not enough recent samples: use the whole run so far
        }
        val stalled = running && clock() - lastAdvanceMs > STALL_MS
        val remaining = if (rate > 0f && total > done && !stalled && elapsed >= MIN_WARMUP_MS) ((total - done) / rate).toLong() else -1L
        Snapshot(done, total, elapsed, rate * 1000f, if (!running && total > 0 && done >= total) 0L else remaining, !running)
    }

    /** One line for the screen, e.g. "42%  ·  126/300  ·  2.1/s  ·  1:02 elapsed  ·  about 1:23 left". */
    fun line(): String {
        val s = snapshot()
        val sb = StringBuilder()
        sb.append(s.percent).append("%  ·  ").append(s.done).append('/').append(s.total)
        if (s.perSecond > 0f) sb.append("  ·  ").append(String.format(Locale.US, "%.1f", s.perSecond)).append("/s")
        sb.append("  ·  ").append(duration(s.elapsedMs)).append(" elapsed")
        sb.append("  ·  ").append(if (s.remainingMs >= 0) "about " + duration(s.remainingMs) + " left" else "estimating time left…")
        return sb.toString()
    }

    /** Summary once the job is over. */
    fun summary(): String {
        val s = snapshot()
        val avg = if (s.elapsedMs > 0 && s.done > 0) String.format(Locale.US, "%.1f", s.done * 1000f / s.elapsedMs) else "-"
        return "Total time " + duration(s.elapsedMs) + "  ·  " + s.done + " steps  ·  average " + avg + "/s"
    }

    companion object {
        private const val WINDOW_MS = 15_000L
        private const val MIN_WARMUP_MS = 3_000L
        private const val STALL_MS = 30_000L

        fun duration(ms: Long): String {
            val sec = (ms / 1000).coerceAtLeast(0)
            val h = sec / 3600
            val m = (sec % 3600) / 60
            val s = sec % 60
            return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%d:%02d", m, s)
        }
    }
}
