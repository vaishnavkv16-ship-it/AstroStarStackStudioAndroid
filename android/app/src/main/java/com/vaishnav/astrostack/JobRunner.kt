package com.vaishnav.astrostack

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper

/** What a finished job hands back to the screen. */
class JobResult(
    val kind: String,
    val ok: Boolean,
    val message: String,
    val uri: Uri? = null,
    val mime: String? = null,
    val preview: Bitmap? = null,
    val payload: Any? = null,
    val error: Throwable? = null
) {
    companion object {
        fun saved(kind: String, uri: Uri, mime: String, message: String, preview: Bitmap? = null) =
            JobResult(kind, true, message, uri, mime, preview)

        fun data(kind: String, message: String, payload: Any?) = JobResult(kind, true, message, payload = payload)

        fun failed(kind: String, t: Throwable) = JobResult(kind, false, t.message ?: t.javaClass.simpleName, error = t)
    }
}

/**
 * Holds the running job. The work itself runs inside [ProcessingService] (a foreground service), so it keeps
 * going when the app is minimised or the screen is off. The screen only attaches a listener to show progress.
 */
object JobRunner {
    interface Listener {
        fun onProgress(done: Int, total: Int, message: String)
        fun onFinished(result: JobResult)
    }

    private val main = Handler(Looper.getMainLooper())

    /** Elapsed time, speed and remaining time of the running (or last) job. */
    val stats = ProcessingStats()

    @Volatile var running = false
        private set
    @Volatile private var cancelFlag = false
    @Volatile var done = 0
        private set
    @Volatile var total = 0
        private set
    @Volatile var message = ""
        private set
    @Volatile var title = ""
        private set
    @Volatile private var kind = ""
    private var work: ((Progress, () -> Boolean) -> JobResult)? = null
    private var listener: Listener? = null
    private var pending: JobResult? = null

    /** Called when the screen becomes visible: shows the current progress, or a result that arrived meanwhile. */
    fun attach(l: Listener) {
        listener = l
        if (running) {
            l.onProgress(done, total, message)
        } else {
            val p = pending
            if (p != null) {
                pending = null
                l.onFinished(p)
            }
        }
    }

    fun detach(l: Listener) {
        if (listener === l) listener = null
    }

    fun start(ctx: Context, kind: String, title: String, work: (Progress, () -> Boolean) -> JobResult): Boolean {
        if (running) return false
        running = true
        cancelFlag = false
        done = 0
        total = 0
        message = "Starting…"
        this.kind = kind
        this.title = title
        this.work = work
        pending = null
        stats.start()
        ctx.startForegroundService(Intent(ctx, ProcessingService::class.java))
        return true
    }

    fun cancel() {
        cancelFlag = true
    }

    /** Runs on the service's worker thread. */
    fun execute(onProgress: (Int, Int, String) -> Unit): JobResult {
        val w = work
        val result = if (w == null) {
            JobResult.failed(kind, RuntimeException("Nothing to do"))
        } else {
            try {
                w({ d, t, m ->
                    done = d
                    total = t
                    message = m
                    stats.update(d, t)
                    onProgress(d, t, m)
                    main.post { listener?.onProgress(d, t, m) }
                }, { cancelFlag })
            } catch (t: Throwable) {
                JobResult.failed(kind, t)
            }
        }
        stats.finish()
        running = false
        work = null
        main.post {
            val l = listener
            if (l != null) l.onFinished(result) else pending = result
        }
        return result
    }
}
