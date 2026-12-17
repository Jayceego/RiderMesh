package com.ridermesh.lab

import com.ridermesh.lab.audio.VoiceJitter
import com.ridermesh.lab.diagnostics.VoiceTiming
import com.ridermesh.lab.protocol.ProbePacket
import com.ridermesh.lab.protocol.VoicePacket
import org.junit.Assert.*
import org.junit.Test

class VoiceFieldTest {
    private fun p(i: Int) = VoicePacket(12L, i, byteArrayOf(8, 1))
    @Test fun missingCanPeekButNeverConsumeNextPacket() {
        val j = VoiceJitter()
        j.offer(p(1),0)
        j.offer(p(3),40_000_000L)
        assertEquals(1,j.poll(60_000_000L).packet!!.sequence)
        val gap = j.poll(80_000_000L)
        assertTrue(gap.missing)
        assertEquals(3,gap.following!!.sequence)
        assertEquals(3,j.poll(100_000_000L).packet!!.sequence)
        assertEquals(60,j.snapshot().waitP95)
    }
    @Test fun adaptsWhilePlayingAndResetsOnNewStream() {
        val j = VoiceJitter()
        for (i in 1..4) j.offer(p(i), (i-1)*20_000_000L)
        for (i in 1..40) {
            val t = (i+2)*20_000_000L
            assertEquals(i, j.poll(t).packet!!.sequence)
            j.offer(p(i+4),t+20_000_000L)
        }
        for (i in 41..44) j.poll((i+2)*20_000_000L)
        val gap = j.poll(940_000_000L)
        assertTrue(gap.missing && gap.samples > 960)
        assertEquals(80,j.snapshot().targetMs)
        j.offer(p(1).copy(streamId=13L),960_000_000L)
        assertEquals(60,j.snapshot().targetMs)
        assertTrue(j.poll(1_020_000_000L).resetDecoder)
    }
    @Test fun timingIgnoresUnrelatedAndExpiredEchoes() {
        val meter = VoiceTiming(-9L)
        meter.tick(0) { true }
        assertFalse(meter.receive(ProbePacket(true,-8L,1L),500L))
        meter.tick(1_000_000_000L) { fail("Must have only one pending echo"); false }
        meter.tick(2_000_000_000L) { true }
        meter.receive(ProbePacket(true,-9L,1L),2_001_000_000L)
        meter.receive(ProbePacket(true,-9L,2L),2_012_500_000L)
        meter.receive(ProbePacket(true,-9L,2L),2_014_000_000L)
        meter.tick(3_000_000_000L) { false }
        assertTrue(meter.summary().contains("13/13 ms · echoes 1 · timeout 1 · refused 1 · pending 0"))
    }
}
