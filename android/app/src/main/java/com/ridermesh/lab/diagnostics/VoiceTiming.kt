package com.ridermesh.lab.diagnostics

import com.ridermesh.lab.protocol.ProbePacket
import java.security.SecureRandom

/** Engine worker only. At most one timing echo in flight per side, sampled
 * once per second. Echoes share the verified link and existing packet format. */
internal class VoiceTiming(private val id: Long = SecureRandom().nextLong() or Long.MIN_VALUE) {
    private var seq = 0L
    private var sent: Long? = null
    private var expired = 0
    private var refused = 0
    private val rtts = ArrayList<Int>()
    private var latestRtt = -1
    private var latestEchoAt = Long.MIN_VALUE

    /** -1 = unknown/not recent; -2 = pending or recent echo timed out. */
    fun recentRttMs(now: Long): Int {
        val pending = sent
        if (pending != null && now - pending >= 1_000_000_000L) return -2
        if (latestEchoAt == Long.MIN_VALUE || now - latestEchoAt > 3_000_000_000L) return -1
        return latestRtt
    }

    fun tick(now: Long, send: (ByteArray) -> Boolean) {
        val prior = sent
        if (prior != null) {
            if (now - prior < TIMEOUT) return
            expired++
            sent = null
        }
        val data = ProbePacket(false, id, ++seq).encode()
        if (send(data)) sent = now else refused++
    }
    fun receive(packet: ProbePacket, arrival: Long): Boolean {
        if (!packet.echo || packet.runId != id) return false
        val start = sent ?: return true
        if (packet.sequence != seq || arrival < start) return true
        sent = null
        val delta = arrival - start
        if (delta >= TIMEOUT) expired++
        else {
            latestRtt = ((delta + 999_999L) / 1_000_000L).toInt()
            latestEchoAt = arrival
            rtts.add(latestRtt)
        }
        return true
    }
    fun summary(): String {
        val sorted = rtts.sorted()
        fun percentile(p: Int) = if (sorted.isEmpty()) "—" else
            sorted[(sorted.size * p + 99) / 100 - 1].toString()
        return "Link RTT p50/p95 " + percentile(50) + "/" + percentile(95) +
            " ms · echoes " + sorted.size + " · timeout " + expired +
            " · refused " + refused + " · pending " + (if (sent != null) 1 else 0)
    }
    private companion object { const val TIMEOUT = 2_000_000_000L }
}
