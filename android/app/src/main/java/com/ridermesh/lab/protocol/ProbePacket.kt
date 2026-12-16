package com.ridermesh.lab.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Test protocol only; security is provided by a manually verified Nearby link. */
data class ProbePacket(val echo: Boolean, val runId: Long, val sequence: Long) {
    fun encode(): ByteArray = ByteBuffer.allocate(SIZE).order(ByteOrder.BIG_ENDIAN).apply {
        putInt(MAGIC)
        put((if (echo) 2 else 1).toByte())
        put(0); put(0); put(0)
        putLong(runId)
        putInt(sequence.toInt())
        // ByteBuffer.allocate initializes the reserved 60-byte body to zero.
    }.array()

    companion object {
        private const val MAGIC = 0x524d4c31
        const val SIZE = 80
        fun decode(bytes: ByteArray): ProbePacket? {
            if (bytes.size != SIZE) return null
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
            if (b.int != MAGIC) return null
            val kind = b.get().toInt()
            if ((kind != 1 && kind != 2) || b.get().toInt() != 0 ||
                b.get().toInt() != 0 || b.get().toInt() != 0) return null
            val runId = b.long
            val sequence = b.int.toLong() and 0xffffffffL
            if (sequence == 0L) return null
            for (i in 20 until SIZE) if (bytes[i].toInt() != 0) return null
            return ProbePacket(kind == 2, runId, sequence)
        }
    }
}
