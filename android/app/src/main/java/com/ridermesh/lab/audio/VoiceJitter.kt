package com.ridermesh.lab.audio

import com.ridermesh.lab.protocol.VoicePacket
import java.util.TreeMap

/** Bounded receiver jitter buffer. All clocks are local monotonic clocks.
 * Never allows overflow to permanently keep the playout cursor behind the queue.
 */
internal class VoiceJitter {
    data class Snapshot(val queued: Int, val accepted: Int, val late: Int, val duplicates: Int,
                        val overflow: Int, val missing: Int, val resync: Int,
                        val targetMs: Int, val peakTargetMs: Int, val jitterMs: Int, val maxGapMs: Int,
                        val waitP95: Int, val peakWaitMs: Int, val quality: String)
    data class Frame(val packet: VoicePacket?, val missing: Boolean = false, val resetDecoder: Boolean = false,
                     val following: VoicePacket? = null, val samples: Int = 960)
    private data class Entry(val packet: VoicePacket, val time: Long)
    private val frames = TreeMap<Int, Entry>()
    private val policy = PlayoutPolicy()
    private var overflowSincePoll = false
    private val retired = LinkedHashSet<Long>()
    private var stream: Long? = null
    private var expected: Long? = null
    private var floor = 1L
    private var resetPending = true
    private var bufferingSince: Long? = null
    private var lastArrival = 0L
    private var accepted = 0
    private var late = 0
    private var duplicate = 0
    private var overflow = 0
    private var missing = 0
    private var resync = 0

    @Synchronized fun offer(packet: VoicePacket, now: Long) {
        if (packet.streamId in retired) { late++; return }
        if (stream != packet.streamId) {
            stream?.let { retired.add(it) }
            while (retired.size > 32) retired.remove(retired.first())
            stream = packet.streamId
            policy.resetStream()
            overflowSincePoll = false
            floor = 1
            clearForRebuffer()
        }
        val seq = packet.sequence.toLong()
        val next = expected
        if (seq < floor || (next != null && seq < next)) { late++; return }
        if (frames.containsKey(packet.sequence)) { duplicate++; return }
        if (next != null && seq - next > MAX_FRAMES * 2L) {
            // Muted / resumed sender, or a large gap: avoid replaying stale media.
            clearForRebuffer()
            floor = seq
            resync++
        }
        if (bufferingSince == null && expected == null) bufferingSince = now
        policy.arrival(seq, now)
        frames[packet.sequence] = Entry(packet, now)
        lastArrival = now
        accepted++
        var evicted = false
        val capacity = MAX_FRAMES + (policy.targetMs() - 60) / 20
        while (frames.size > capacity || (frames.lastKey().toLong() - frames.firstKey() >= capacity)) {
            val dropped = frames.pollFirstEntry()
            floor = maxOf(floor, dropped.key.toLong() + 1)
            overflow++
            evicted = true
            overflowSincePoll = true
        }
        // IMPORTANT: if overflow evicted the expected frame, advance NOW.
        // The old ">= MAX_FRAMES" gap check could leave the cursor permanently
        // behind a full sliding queue even when packets arrived at 50/s.
        val cursor = expected
        if (evicted && cursor != null && cursor < floor && frames.isNotEmpty()) {
            expected = frames.firstKey().toLong()
            floor = maxOf(floor, expected!!)
            resetPending = true
            resync++
        }
    }

    @Synchronized fun poll(now: Long): Frame {
        if (frames.isEmpty() && stream != null && now - lastArrival > IDLE_NS) {
            clearForRebuffer()
            return Frame(null)
        }
        if (expected == null) {
            val since = bufferingSince ?: return Frame(null)
            if (now - since < policy.targetMs() * 1_000_000L || frames.isEmpty()) return Frame(null)
            policy.beginPlayout()
            expected = frames.firstKey().toLong()
            bufferingSince = null
        }
        val seq = expected ?: return Frame(null)
        if (seq > Int.MAX_VALUE) { clearForRebuffer(); return Frame(null) }
        expected = seq + 1L
        floor = maxOf(floor, seq + 1L)
        val entry = frames.remove(seq.toInt())
        policy.slot(entry == null || overflowSincePoll)
        overflowSincePoll = false
        if (entry == null) {
            missing++
            if (now - lastArrival <= 120_000_000L) policy.stress(now)
            // Peek only. Next slot still decodes its own packet normally.
            return Frame(null, missing = true, following = frames[(seq + 1).toInt()]?.packet,
                samples = policy.nextSamples())
        }
        policy.played(now - entry.time)
        val reset = resetPending
        resetPending = false
        return Frame(entry.packet, resetDecoder = reset, samples = policy.nextSamples())
    }

    @Synchronized fun skipForLatePlayback(now: Long) {
        // Drop queued audio, never replay a burst after a stalled worker.
        if (frames.isNotEmpty()) floor = maxOf(floor, frames.lastKey().toLong() + 1)
        clearForRebuffer()
        lastArrival = now
        resync++
    }

    private fun clearForRebuffer() {
        frames.clear(); expected = null; bufferingSince = null; resetPending = true
    }

    @Synchronized fun rejectLate() { late++ }
    @Synchronized fun snapshot(now: Long = lastArrival) = Snapshot(frames.size, accepted, late, duplicate, overflow, missing, resync,
        policy.targetMs(), policy.peakMs(), policy.jitterMs(), policy.maxGapMs(), policy.waitP95(),
        policy.peakWaitMs(), policy.quality(now))

    companion object {
        const val MAX_FRAMES = 8
        private const val IDLE_NS = 240_000_000L
    }
}
