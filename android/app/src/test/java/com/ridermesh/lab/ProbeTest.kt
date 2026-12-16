package com.ridermesh.lab

import com.ridermesh.lab.protocol.ProbePacket
import com.ridermesh.lab.diagnostics.ProbeRun
import org.junit.Assert.*
import org.junit.Test

class ProbeTest {
    @Test fun goldenVector() {
        val expected = "524d4c3101000000fedcba987654321001020304" + "00".repeat(60)
        val bytes = expected.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val p = ProbePacket(false, 0xfedcba9876543210uL.toLong(), 0x01020304L)
        assertArrayEquals(bytes, p.encode())
        assertEquals(p, ProbePacket.decode(bytes))
        assertEquals(p.copy(echo = true), ProbePacket.decode(p.copy(echo = true).encode()))
        assertNull(ProbePacket.decode(bytes.copyOf(79)))
        assertNull(ProbePacket.decode(bytes.copyOf().apply { this[5] = 1 }))
        assertNull(ProbePacket.decode(ProbePacket(false, 0, 0).encode()))
    }
    @Test fun rttDuplicateAndTimeout() {
        val r = ProbeRun(0, 60)
        lateinit var sent: ProbePacket
        r.tick(20_000_000) { sent = ProbePacket.decode(it)!!; true }
        r.receive(sent.copy(echo = true), 60_000_000)
        r.receive(sent.copy(echo = true), 80_000_000)
        r.tick(100_000_000) { true }
        r.tick(120_000_000) { false }
        r.expire(2_200_000_000)
        val s = r.snapshot(2_200_000_000)
        assertEquals(3, s.ticks)
        assertEquals(2, s.submitted)
        assertEquals(1, s.echoed)
        assertEquals(1, s.missed)
        assertEquals(1, s.skipped)
        assertEquals(1, s.late)
        assertEquals(0, s.pending)
        assertEquals(40.0, s.p95!!, 1e-9)
    }
    @Test fun limitsAndForeignRun() {
        val r = ProbeRun(0, 60)
        repeat(65) { i -> r.tick(i*20_000_000L) { true } }
        r.receive(ProbePacket(true, r.runId xor 1L, 1), 1_300_000_000)
        val s = r.snapshot(1_300_000_000)
        assertEquals(64, s.pending)
        assertEquals(1, s.skipped)
        assertEquals(0, s.echoed)
    }

    @Test fun cadenceAvoidsBurstAfterLongGap() {
        val r = ProbeRun(0, 10, 50)
        r.tick(0L) { true }
        r.tick(5_000_000L) { true } // duplicate within slot 0
        r.tick(20_000_000L) { true }
        r.tick(1_000_000_000L) { true } // 980ms gap: no catch-up burst
        r.tick(1_001_000_000L) { true }
        val s = r.snapshot(1_001_000_000L)
        assertEquals(3, s.ticks)
        assertEquals(3, s.submitted)
        assertEquals(980.0, s.maxGapMs, 1e-9)
    }
    @Test fun selectableRatesAndDrain() {
        for (rate in listOf(10, 25, 50)) {
            val r = ProbeRun(0, 1, rate)
            val period = 1_000_000_000L / rate
            repeat(rate) { i ->
                var packet: ProbePacket? = null
                val now = i * period
                r.tick(now) { packet = ProbePacket.decode(it); true }
                r.receive(packet!!.copy(echo = true), now + 1_000_000L)
            }
            r.tick(1_000_000_000L) { fail("Sent after duration"); false }
            r.tick(3_000_000_000L) { fail("Sent during drain"); false }
            assertTrue(r.done(3_000_000_000L))
            val s = r.snapshot(3_000_000_000L)
            assertEquals(rate, s.submitted)
            assertEquals(rate, s.echoed)
            assertEquals(0, s.pending)
        }
    }
}
