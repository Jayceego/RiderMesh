package com.ridermesh.lab.diagnostics

import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Deadline-based clock on a dedicated thread. SDK callbacks/state stay on the main looper.
 * At most one tick is queued to main: never burst-send stale intervals after suspension.
 */
class ProbePacer(private val main: Handler) {
    private var cancel: (() -> Unit)? = null

    fun start(rate: Int, tick: () -> Unit) {
        stop()
        require(rate in listOf(10, 25, 50))
        val interval = 1000L / rate
        val alive = AtomicBoolean(true)
        val pending = AtomicBoolean(false)
        val thread = HandlerThread("RiderMesh-Pacer").apply { start() }
        val worker = Handler(thread.looper)
        val origin = SystemClock.uptimeMillis()
        val job = object : Runnable {
            override fun run() {
                if (!alive.get()) return
                if (pending.compareAndSet(false, true)) {
                    main.post {
                        try { if (alive.get()) tick() }
                        finally { pending.set(false) }
                    }
                }
                val now = SystemClock.uptimeMillis()
                val next = origin + ((now - origin) / interval + 1) * interval
                if (alive.get()) worker.postAtTime(this, next)
            }
        }
        cancel = {
            alive.set(false)
            worker.removeCallbacksAndMessages(null)
            thread.quitSafely()
        }
        worker.post(job)
    }

    fun stop() {
        cancel?.invoke()
        cancel = null
    }
}
