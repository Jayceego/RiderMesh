package com.ridermesh.lab.audio

import com.ridermesh.lab.protocol.VoicePacket
import java.util.TreeMap

/** Small sequence-ordered buffer. Never waits indefinitely or accumulates old voice.
 * All timestamps are on the receiver's local monotonic clock. No clock sync assumed.
 */
internal class VoiceJitter {
    data class Snapshot(val queued: Int, val accepted: Int, val late: Int, val duplicates: Int,
                        val overflow: Int, val missing: Int, val resync: Int)
    data class Frame(val packet: VoicePacket?, val missing: Boolean = false)
    private val frames = TreeMap<Int, VoicePacket>()
    private val retired = LinkedHashSet<Long>()
    private var stream: Long? = null
    private var expected: Long? = null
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
            // Stream changes are local user actions; bound memory even for invalid traffic.
            while (retired.size > 32) retired.remove(retired.first())
            stream = packet.streamId
            clearForRebuffer()
        }
        val next = expected
        if (next != null && packet.sequence.toLong() < next) { late++; return }
        if (frames.containsKey(packet.sequence)) { duplicate++; return }
        if (next != null && packet.sequence.toLong() - next > MAX_FRAMES * 2L) {
            // Do not play minutes of silence for a large jump / resumed sender.
            clearForRebuffer()
            resync++
        }
        if (bufferingSince == null && expected == null) bufferingSince = now
        frames[packet.sequence] = packet
        lastArrival = now
        accepted++
        while (frames.size > MAX_FRAMES || (frames.lastKey().toLong() - frames.firstKey() >= MAX_FRAMES)) {
            frames.pollFirstEntry()
            overflow++
        }
        if (expected != null && frames.firstKey().toLong() - expected!! >= MAX_FRAMES) {
            expected = null
            bufferingSince = now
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
        val packet = frames.remove(seq.toInt())
        if (packet == null) missing++
        return Frame(packet, packet == null)
    }

    @Synchronized fun skipForLatePlayback(now: Long) {
        // A stalled playback worker must not replay buffered audio at high speed.
        frames.clear()
        expected = null
        bufferingSince = null
        lastArrival = now
        resync++
    }

    private fun clearForRebuffer() {
        frames.clear(); expected = null; bufferingSince = null
    }

    @Synchronized fun rejectLate() { late++ }

    @Synchronized fun snapshot() = Snapshot(frames.size, accepted, late, duplicate, overflow, missing, resync)

    companion object {
        const val TARGET_NS = 60_000_000L
        const val MAX_FRAMES = 8
        private const val IDLE_NS = 240_000_000L
    }
}
