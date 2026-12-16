package com.ridermesh.lab.diagnostics

import com.ridermesh.lab.protocol.ProbePacket
import java.security.SecureRandom
import kotlin.math.ceil

data class Snapshot(
    val elapsed: Double = 0.0, val ticks: Int = 0, val submitted: Int = 0,
    val echoed: Int = 0, val missed: Int = 0, val skipped: Int = 0,
    val pending: Int = 0, val late: Int = 0, val within100: Int = 0,
    val p50: Double? = null, val p95: Double? = null, val maxGapMs: Double = 0.0
)

class ProbeRun(private val started: Long, val durationSeconds: Int, val rate: Int = 50) {
    init { require(rate in listOf(10, 25, 50)); require(durationSeconds > 0) }
    private val slotNanos = 1_000_000_000L / rate
    private var lastSlot = -1L
    val runId = SecureRandom().nextLong()
    private val pending = linkedMapOf<Long, Long>()
    private val samples = mutableListOf<Double>()
    private var seq = 0L
    private var ticks = 0
    private var submitted = 0
    private var missed = 0
    private var skipped = 0
    private var late = 0
    private var within100 = 0
    private var lastTick = started
    private var maxGap = 0.0
    fun tick(now: Long, send: (ByteArray) -> Boolean) {
        expire(now)
        maxGap = maxOf(maxGap, (now - lastTick) / 1e6)
        lastTick = now
        if (now - started >= durationSeconds * 1_000_000_000L) return
        // Do not count/send a second tick inside the same elapsed-time slot.
        val slot = (now - started) / slotNanos
        if (slot <= lastSlot) return
        lastSlot = slot
        ticks++; seq++
        if (pending.size >= 64) { skipped++; return }
        if (send(ProbePacket(false, runId, seq).encode())) {
            pending[seq] = now; submitted++
        } else skipped++
    }
    fun receive(packet: ProbePacket, now: Long) {
        if (!packet.echo || packet.runId != runId) return
        expire(now)
        val start = pending.remove(packet.sequence)
        if (start == null) { late++; return }
        val rtt = (now - start) / 1e6
        if (rtt <= 100) within100++
        samples.add(rtt)
    }
    fun expire(now: Long) {
        val expired = pending.filterValues { now - it >= 2_000_000_000L }.keys.toList()
        expired.forEach { pending.remove(it); missed++ }
    }
    fun done(now: Long) = now - started >= durationSeconds * 1_000_000_000L + 2_000_000_000L
    fun snapshot(now: Long): Snapshot {
        val sorted = samples.sorted()
        fun pct(p: Double): Double? = if (sorted.isEmpty()) null else sorted[(ceil(p * sorted.size).toInt()-1).coerceAtLeast(0)]
        return Snapshot((now-started)/1e9, ticks, submitted, samples.size, missed, skipped, pending.size, late, within100, pct(.5), pct(.95), maxGap)
    }
}
