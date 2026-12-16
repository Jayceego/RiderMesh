package com.ridermesh.lab.diagnostics

import com.ridermesh.lab.protocol.ProbePacket
import java.security.SecureRandom
import kotlin.math.ceil

data class Snapshot(
    val elapsed: Double = 0.0, val ticks: Int = 0, val submitted: Int = 0,
    val echoed: Int = 0, val missed: Int = 0, val skipped: Int = 0,
    val pending: Int = 0, val late: Int = 0, val within100: Int = 0,
    val p50: Double? = null, val p95: Double? = null, val maxGapMs: Double = 0.0,
    val schedulerMissed: Int = 0, val callbacks: Int = 0, val earlyCallbacks: Int = 0,
    val maxDeadlineLateMs: Double = 0.0, val maxCallbackQueueMs: Double = 0.0,
    val pendingLimited: Int = 0, val transportRefused: Int = 0,
    val maxSendCallMs: Double = 0.0
)

/**
 * One elapsed-realtime clock owns the deadline and packet slots. The Android
 * scheduler never independently invents a second slot. A late wake sends only
 * its current slot; expired slots are counted and never replayed.
 * This pure scheduling primitive is shared by the worker and unit tests.
 */
class ProbeTimeline(private val started: Long, durationSeconds: Int, rate: Int) {
    init { require(rate in listOf(10, 25, 50)); require(durationSeconds in 1..600) }
    private val period = 1_000_000_000L / rate
    val expected = durationSeconds * rate
    val endNanos = started + durationSeconds * 1_000_000_000L
    val drainEndNanos = endNanos + 2_000_000_000L
    private var nextSlot = 0
    var missedSlots = 0; private set
    var earlyCallbacks = 0; private set
    var maxLatenessNanos = 0L; private set

    /** Returns the current due slot, or null if early or sending is over. */
    fun take(now: Long): Int? {
        if (now >= endNanos) {
            missedSlots += expected - nextSlot
            nextSlot = expected
            return null
        }
        if (now < started) { earlyCallbacks++; return null }
        val due = ((now - started) / period).toInt()
        if (due < nextSlot) { earlyCallbacks++; return null }
        missedSlots += due - nextSlot
        nextSlot = due + 1
        maxLatenessNanos = maxOf(maxLatenessNanos, now - (started + due * period))
        return due
    }

    /** Next send deadline, or the boundary that begins/ends the drain. */
    fun nextDeadline(now: Long): Long = when {
        nextSlot < expected -> started + nextSlot * period
        now < endNanos -> endNanos
        else -> minOf(drainEndNanos, now + 50_000_000L)
    }
}

/** Bounded histogram: percentiles are rounded up to 1 ms, not sorted every tick. */
private class RttHistogram {
    private val bins = IntArray(2001)
    var count = 0; private set
    fun record(nanos: Long) {
        val ms = ((nanos.coerceAtLeast(0L) + 999_999L) / 1_000_000L).toInt().coerceIn(0, 2000)
        bins[ms]++
        count++
    }
    fun percentile(p: Double): Double? {
        if (count == 0) return null
        val rank = ceil(p * count).toInt().coerceAtLeast(1)
        var total = 0
        for (i in bins.indices) {
            total += bins[i]
            if (total >= rank) return i.toDouble()
        }
        return null
    }
}

class ProbeRun(private val started: Long, val durationSeconds: Int, val rate: Int = 50) {
    private val timeline = ProbeTimeline(started, durationSeconds, rate)
    val runId = SecureRandom().nextLong()
    private val pending = linkedMapOf<Long, Long>()
    private val samples = RttHistogram()
    private var ticks = 0
    private var submitted = 0
    private var missed = 0
    private var pendingLimited = 0
    private var transportRefused = 0
    private var late = 0
    private var within100 = 0
    private var callbacks = 0
    private var lastTick = started
    private var maxGap = 0.0
    private var maxCallbackQueue = 0.0
    private var maxSendCall = 0.0

    fun tick(now: Long, send: (ByteArray) -> Boolean) {
        expire(now)
        callbacks++
        if (now < timeline.endNanos) {
            maxGap = maxOf(maxGap, (now - lastTick) / 1e6)
            lastTick = now
        } else {
            // Include the last incomplete interval, but not the deliberate drain.
            maxGap = maxOf(maxGap, (timeline.endNanos - lastTick) / 1e6)
        }
        val slot = timeline.take(now) ?: return
        ticks++
        // Include skipped slots in sequence numbering for future media diagnostics.
        val sequence = slot.toLong() + 1L
        if (pending.size >= 64) { pendingLimited++; return }
        if (send(ProbePacket(false, runId, sequence).encode())) {
            pending[sequence] = now; submitted++
        } else transportRefused++
    }

    fun recordSendCall(nanos: Long) { maxSendCall = maxOf(maxSendCall, nanos / 1e6) }
    fun recordCallbackQueue(nanos: Long) { maxCallbackQueue = maxOf(maxCallbackQueue, nanos.coerceAtLeast(0L) / 1e6) }

    fun receive(packet: ProbePacket, arrivalNanos: Long) {
        if (!packet.echo || packet.runId != runId) return
        expire(arrivalNanos)
        val start = pending.remove(packet.sequence)
        if (start == null) { late++; return }
        val rtt = (arrivalNanos - start).coerceAtLeast(0L)
        if (rtt <= 100_000_000L) within100++
        samples.record(rtt)
    }

    fun expire(now: Long) {
        // Insertion order is time order: avoid allocating a map/list every 20ms.
        val iterator = pending.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (now - entry.value < 2_000_000_000L) break
            iterator.remove()
            missed++
        }
    }

    fun nextDeadline(now: Long): Long = timeline.nextDeadline(now)
    fun done(now: Long) = now >= timeline.drainEndNanos

    fun snapshot(now: Long): Snapshot = Snapshot(
        elapsed = (now - started) / 1e9,
        ticks = ticks, submitted = submitted, echoed = samples.count,
        missed = missed, skipped = pendingLimited + transportRefused,
        pending = pending.size, late = late, within100 = within100,
        p50 = samples.percentile(.5), p95 = samples.percentile(.95), maxGapMs = maxGap,
        schedulerMissed = timeline.missedSlots, callbacks = callbacks,
        earlyCallbacks = timeline.earlyCallbacks,
        maxDeadlineLateMs = timeline.maxLatenessNanos / 1e6,
        maxCallbackQueueMs = maxCallbackQueue,
        pendingLimited = pendingLimited, transportRefused = transportRefused,
        maxSendCallMs = maxSendCall
    )
}
