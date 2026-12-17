package com.ridermesh.lab.audio

import com.ridermesh.lab.protocol.VoicePacket
import java.util.TreeMap

/** Bounded receiver jitter buffer. All clocks are local monotonic clocks.
 * Never allows overflow to permanently keep the playout cursor behind the queue.
 */
internal class VoiceJitter {
    data class Snapshot(val queued: Int, val accepted: Int, val late: Int, val duplicates: Int,
                        val overflow: Int, val missing: Int, val resync: Int)
    data class Frame(val packet: VoicePacket?, val missing: Boolean = false, val resetDecoder: Boolean = false)
    private val frames = TreeMap<Int, VoicePacket>()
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
        frames[packet.sequence] = packet
        lastArrival = now
        accepted++
        var evicted = false
        while (frames.size > MAX_FRAMES || (frames.lastKey().toLong() - frames.firstKey() >= MAX_FRAMES)) {
            val dropped = frames.pollFirstEntry()
            floor = maxOf(floor, dropped.key.toLong() + 1)
            overflow++
            evicted = true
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
            if (now - since < TARGET_NS || frames.isEmpty()) return Frame(null)
            expected = frames.firstKey().toLong()
            bufferingSince = null
        }
        val seq = expected ?: return Frame(null)
        if (seq > Int.MAX_VALUE) { clearForRebuffer(); return Frame(null) }
        expected = seq + 1L
        floor = maxOf(floor, seq + 1L)
        val packet = frames.remove(seq.toInt())
        if (packet == null) {
            missing++
            return Frame(null, missing = true)
        }
        val reset = resetPending
        resetPending = false
        return Frame(packet, resetDecoder = reset)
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
    @Synchronized fun snapshot() = Snapshot(frames.size, accepted, late, duplicate, overflow, missing, resync)

    companion object {
        const val TARGET_NS = 60_000_000L
        const val MAX_FRAMES = 8
        private const val IDLE_NS = 240_000_000L
    }
}
