package com.ridermesh.lab.diagnostics

import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * Schedules on the same dedicated worker as the probe and transport.
 * Deadlines are elapsed-realtime nanos. Handler delays are rounded up to
 * milliseconds and recomputed after each callback; the deadline belongs to
 * ProbeTimeline alone. No main-thread hops or fixed-rate catch-up bursts.
 */
class ProbePacer(private val worker: Handler) {
    private var task: Runnable? = null

    fun start(next: (Long) -> Long?, tick: () -> Unit) {
        check(Looper.myLooper() == worker.looper)
        stop()
        val job = object : Runnable {
            override fun run() {
                if (task !== this) return
                tick()
                if (task !== this) return
                val now = SystemClock.elapsedRealtimeNanos()
                val due = next(now) ?: run { stop(); return }
                val remaining = (due - now).coerceAtLeast(0L)
                val delayMs = (remaining + 999_999L) / 1_000_000L
                worker.postDelayed(this, delayMs)
            }
        }
        task = job
        worker.post(job)
    }

    fun stop() {
        task?.let { worker.removeCallbacks(it) }
        task = null
    }
}
