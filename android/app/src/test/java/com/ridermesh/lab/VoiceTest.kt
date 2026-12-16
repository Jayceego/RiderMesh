package com.ridermesh.lab

import com.ridermesh.lab.audio.VoiceJitter
import com.ridermesh.lab.protocol.VoicePacket
import org.junit.Assert.*
import org.junit.Test

class VoiceTest {
    private fun p(seq: Int, stream: Long = 7) = VoicePacket(stream, seq, byteArrayOf(0x08, 0x11))
    @Test fun wireFormatAndValidation() {
        val wire = p(1).encode()
        assertEquals("524d41310000000000000007000000010811",
            wire.joinToString("") { "%02x".format(it.toInt() and 255) })
        val parsed = VoicePacket.decode(wire)!!
        assertEquals(7L, parsed.streamId)
        assertEquals(1, parsed.sequence)
        assertArrayEquals(p(1).opus, parsed.opus)
        assertNull(VoicePacket.decode(wire.copyOf(15)))
        assertNull(VoicePacket.decode(wire.copyOf(VoicePacket.MAX_WIRE + 1)))
        assertNull(VoicePacket.decode(wire.copyOf().apply { this[15] = 0 }))
        assertNull(VoicePacket.decode(wire.copyOf().apply { this[4] = 0; this[11] = 0 }))
        assertNull(VoicePacket.decode(wire.copyOf().apply { this[16] = 0x0c }))
        assertNull(VoicePacket.decode(wire.copyOf().apply { this[16] = 0 }))
        assertTrue(VoicePacket.validOpus(byteArrayOf(0xf8.toByte(), 0x00))) // 20ms CELT
        assertTrue(VoicePacket.validOpus(byteArrayOf(0x91.toByte(), 1, 2))) // 2 x 10ms
        assertFalse(VoicePacket.validOpus(byteArrayOf(0x83.toByte(), 0))) // invalid count
    }

    @Test fun reorderDuplicateAndMissing() {
        val j = VoiceJitter()
        j.offer(p(10), 0)
        j.offer(p(12), 20_000_000)
        j.offer(p(11), 30_000_000)
        j.offer(p(11), 40_000_000)
        assertNull(j.poll(59_000_000).packet)
        assertEquals(10, j.poll(60_000_000).packet!!.sequence)
        assertEquals(11, j.poll(80_000_000).packet!!.sequence)
        assertEquals(12, j.poll(100_000_000).packet!!.sequence)
        assertTrue(j.poll(120_000_000).missing)
        j.offer(p(11), 121_000_000)
        assertEquals(1, j.snapshot().late)
        assertEquals(1, j.snapshot().duplicates)
        assertEquals(1, j.snapshot().missing)
    }

    @Test fun boundedOverflowAndResume() {
        val j = VoiceJitter()
        for (i in 1..20) j.offer(p(i), i * 1_000_000L)
        assertEquals(VoiceJitter.MAX_FRAMES, j.snapshot().queued)
        assertEquals(12, j.snapshot().overflow)
        assertEquals(13, j.poll(80_000_000).packet!!.sequence)
        j.skipForLatePlayback(500_000_000)
        assertNull(j.poll(500_000_000).packet)
        assertEquals(0, j.snapshot().queued)
        j.offer(p(100), 520_000_000)
        assertNull(j.poll(570_000_000).packet)
        assertEquals(100, j.poll(580_000_000).packet!!.sequence)
        j.offer(p(1, 8), 600_000_000)
        j.offer(p(101, 7), 601_000_000)  // retired sender stream
        assertEquals(8L, j.poll(660_000_000).packet!!.streamId)
        assertEquals(1, j.snapshot().late)
    }
    @Test fun pauseDoesNotCreateAnUnboundedLossCounter() {
        val j = VoiceJitter()
        j.offer(p(1), 0)
        assertEquals(1, j.poll(60_000_000).packet!!.sequence)
        assertTrue(j.poll(80_000_000).missing)
        assertFalse(j.poll(300_000_000).missing)
        assertFalse(j.poll(3_000_000_000).missing)
        j.offer(p(900), 3_020_000_000)
        assertEquals(900, j.poll(3_080_000_000).packet!!.sequence)
    }
}
