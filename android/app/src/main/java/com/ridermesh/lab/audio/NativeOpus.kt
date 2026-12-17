package com.ridermesh.lab.audio

import com.ridermesh.lab.protocol.VoicePacket
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Synchronous, portable libopus codec. Identical RMA1 wire payload as v0.0.5.
 * Handles are worker-confined (close only following worker shutdown).
 */
internal object NativeOpus {
    const val SAMPLE_RATE = 48_000
    const val FRAME_SAMPLES = 960
    const val FRAME_BYTES = FRAME_SAMPLES * 2
    const val BITRATE = 24_000

    fun version(): String = try { NativeOpusBridge.version() }
    catch (e: LinkageError) { throw IllegalStateException("Native Opus library unavailable: ${e.message}", e) }

    class Encoder : AutoCloseable {
        private var handle = try { NativeOpusBridge.createEncoder() }
        catch (e: LinkageError) { throw IllegalStateException("Native Opus encoder unavailable", e) }
        private val output = ByteArray(VoicePacket.MAX_OPUS)
        init { check(handle != 0L) { "Cannot initialize native Opus encoder" } }
        fun setBitrate(bitrate: Int) {
            check(handle != 0L)
            check(NativeOpusBridge.setBitrate(handle, bitrate) == 0) { "Native Opus bitrate change failed" }
        }
        fun encode(samples: ShortArray): ByteArray {
            check(handle != 0L && samples.size == FRAME_SAMPLES)
            val n = NativeOpusBridge.encode(handle, samples, output)
            check(n in 1..output.size) { "Native Opus encode failed: $n" }
            return output.copyOf(n).also {
                check(VoicePacket.validOpus(it)) { "Encoder returned invalid mono 20ms Opus packet" }
            }
        }
        override fun close() {
            val h = handle; handle = 0
            if (h != 0L) NativeOpusBridge.destroyEncoder(h)
        }
    }
    class Decoder : AutoCloseable {
        private var handle = try { NativeOpusBridge.createDecoder() }
        catch (e: LinkageError) { throw IllegalStateException("Native Opus decoder unavailable", e) }
        init { check(handle != 0L) { "Cannot initialize native Opus decoder" } }
        // Null packet is real Opus packet-loss concealment.
        fun decode(packet: ByteArray?, output: ShortArray, fec: Boolean = false): Int {
            check(handle != 0L && output.size == FRAME_SAMPLES)
            return NativeOpusBridge.decode(handle, packet, output, fec)
        }
        fun reset() {
            check(handle != 0L)
            check(NativeOpusBridge.resetDecoder(handle) == 0) { "Native Opus reset failed" }
        }
        override fun close() {
            val h = handle; handle = 0
            if (h != 0L) NativeOpusBridge.destroyDecoder(h)
        }
    }

    /** Synthetic local codec loopback, no microphone, network, or audio playback.
     * Run on actual installed ABI before activating voice.
     */
    fun selfTest(): String {
        val version = version()
        val enc = Encoder()
        try {
            val dec = Decoder()
            try {
                val samples = ShortArray(FRAME_SAMPLES)
                val output = ShortArray(FRAME_SAMPLES)
                var peak = 0
                repeat(12) { frame ->
                    if (frame == 4) enc.setBitrate(16_000)
                    if (frame == 8) enc.setBitrate(12_000)
                    for (i in samples.indices) {
                        samples[i] = (8_000 * sin(2 * PI * 440.0 *
                            (frame * FRAME_SAMPLES + i) / SAMPLE_RATE)).toInt().toShort()
                    }
                    val packet = enc.encode(samples)
                    check(dec.decode(packet, output) == FRAME_SAMPLES) { "Local Opus loopback failed at frame $frame" }
                    peak = maxOf(peak, output.maxOf { abs(it.toInt()) })
                }
                check(peak > 100) { "Local Opus loopback returned silence" }
                check(dec.decode(null, output) == FRAME_SAMPLES) { "Local Opus PLC self-test failed" }
                enc.encode(samples) // simulate a lost frame
                val next = enc.encode(samples)
                check(dec.decode(next, output, true) == FRAME_SAMPLES) { "Opus loss recovery test failed" }
                check(dec.decode(next, output) == FRAME_SAMPLES) { "Opus lookahead replay failed" }
                dec.reset()
                return "$version: loopback 12/12; PLC 1/1; FEC path OK; peak=$peak"
            } finally { dec.close() }
        } finally { enc.close() }
    }
}
