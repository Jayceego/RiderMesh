package com.ridermesh.lab.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** RMA1: one mono 20 ms Opus packet, inside an already verified Nearby connection. */
data class VoicePacket(val streamId: Long, val sequence: Int, val opus: ByteArray) {
    fun encode(): ByteArray {
        require(streamId != 0L && sequence > 0 && validOpus(opus))
        return ByteBuffer.allocate(HEADER + opus.size).order(ByteOrder.BIG_ENDIAN)
            .putInt(MAGIC).putLong(streamId).putInt(sequence).put(opus).array()
    }

    companion object {
        private const val MAGIC = 0x524d4131
        private const val HEADER = 16
        const val MAX_OPUS = 1275
        const val MAX_WIRE = HEADER + MAX_OPUS

        fun hasMagic(data: ByteArray): Boolean =
            data.size >= 4 && ByteBuffer.wrap(data).int == MAGIC

        fun decode(data: ByteArray): VoicePacket? {
            if (data.size !in (HEADER + 1)..MAX_WIRE) return null
            val b = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
            if (b.int != MAGIC) return null
            val stream = b.long
            val seq = b.int
            if (stream == 0L || seq <= 0) return null
            val payload = ByteArray(b.remaining()).also { b.get(it) }
            return if (validOpus(payload)) VoicePacket(stream, seq, payload) else null
        }

        // Validate TOC channel flag and aggregate duration (2.5 ms units).
        // Full bitstream validation remains the job of the platform Opus decoder.
        fun validOpus(data: ByteArray): Boolean {
            if (data.size !in 1..MAX_OPUS) return false
            val toc = data[0].toInt() and 255
            if (toc and 4 != 0) return false
            val config = toc ushr 3
            val units = when {
                config < 12 -> intArrayOf(4, 8, 16, 24)[config and 3]
                config < 16 -> if (config and 1 == 0) 4 else 8
                else -> 1 shl (config and 3)
            }
            val count = when (toc and 3) {
                0 -> 1
                1, 2 -> if (data.size >= 2) 2 else return false
                else -> if (data.size >= 2) data[1].toInt() and 63 else return false
            }
            return count in 1..48 && count * units == 8
        }
    }
}
