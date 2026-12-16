package com.ridermesh.lab.audio

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.SystemClock
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Public Android MediaCodec API; no additional Maven/native dependencies.
 * Each instance is confined to a single voice worker after setup.
 */
internal class PlatformOpus private constructor(private val codec: MediaCodec, private val encoder: Boolean) {
    data class Output(val bytes: ByteArray, val ptsUs: Long)
    val name: String = codec.name
    private val info = MediaCodec.BufferInfo()

    fun input(data: ByteArray, ptsUs: Long): Boolean {
        val index = codec.dequeueInputBuffer(2_000)
        if (index < 0) return false
        val buffer = requireNotNull(codec.getInputBuffer(index))
        buffer.clear()
        check(buffer.remaining() >= data.size) { "Opus codec input buffer too small" }
        buffer.put(data)
        codec.queueInputBuffer(index, 0, data.size, ptsUs, 0)
        return true
    }

    fun output(waitUs: Long): Output? {
        val deadline = SystemClock.elapsedRealtimeNanos() + waitUs * 1_000L
        repeat(12) {
            val remaining = ((deadline - SystemClock.elapsedRealtimeNanos()) / 1_000).coerceAtLeast(0)
            val index = codec.dequeueOutputBuffer(info, remaining)
            if (index == MediaCodec.INFO_TRY_AGAIN_LATER) return null
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val f = codec.outputFormat
                if (!encoder) {
                    check(f.getInteger(MediaFormat.KEY_SAMPLE_RATE) == SAMPLE_RATE &&
                        f.getInteger(MediaFormat.KEY_CHANNEL_COUNT) == 1) { "Unexpected Opus decoder output: $f" }
                    if (f.containsKey(MediaFormat.KEY_PCM_ENCODING))
                        check(f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_16BIT)
                }
            } else if (index >= 0) {
                try {
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                        val buffer = requireNotNull(codec.getOutputBuffer(index))
                        check(info.size <= 8192) { "Unexpected Opus codec buffer size" }
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        val data = ByteArray(info.size).also { buffer.get(it) }
                        return Output(data, info.presentationTimeUs)
                    }
                } finally { codec.releaseOutputBuffer(index, false) }
            }
        }
        return null
    }
    fun close() { runCatching { codec.stop() }; runCatching { codec.release() } }

    companion object {
        const val SAMPLE_RATE = 48_000
        const val FRAME_SAMPLES = 960
        const val FRAME_BYTES = FRAME_SAMPLES * 2
        const val BITRATE = 24_000
        private const val MIME = "audio/opus"

        fun create(encoder: Boolean): PlatformOpus {
            val format = MediaFormat.createAudioFormat(MIME, SAMPLE_RATE, 1)
            format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            if (encoder) {
                format.setInteger(MediaFormat.KEY_BIT_RATE, BITRATE)
                format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, FRAME_BYTES)
            } else {
                // RFC 7845 OpusHead, mono, mapping family 0, no file pre-skip.
                // Voice runs continuously; keep encoder lookahead rather than trim
                // the first decoded 20 ms audio frame down to a partial frame.
                val head = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
                    .put("OpusHead".toByteArray(Charsets.US_ASCII)).put(1.toByte()).put(1.toByte())
                    .putShort(0.toShort()).putInt(SAMPLE_RATE).putShort(0.toShort()).put(0.toByte()).array()
                fun nativeLong(value: Long) = ByteBuffer.wrap(ByteBuffer.allocate(8)
                    .order(ByteOrder.nativeOrder()).putLong(value).array())
                format.setByteBuffer("csd-0", ByteBuffer.wrap(head))
                format.setByteBuffer("csd-1", nativeLong(0L))
                format.setByteBuffer("csd-2", nativeLong(80_000_000L))
                format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 1275)
            }
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            // Prefer the platform software codec, if available, for consistent 20ms frames.
            val preferred = if (encoder) "c2.android.opus.encoder" else "c2.android.opus.decoder"
            val names = list.codecInfos.filter { it.isEncoder == encoder &&
                it.supportedTypes.any { mime -> mime.equals(MIME, ignoreCase = true) } }
                .map { it.name }.sortedBy { if (it == preferred) 0 else 1 }
            var problem = "No compatible codec listed"
            for (name in names) {
                val codec = try { MediaCodec.createByCodecName(name) } catch (e: Exception) {
                    problem = e.message ?: e.javaClass.simpleName; continue
                }
                try {
                    codec.configure(format, null, null, if (encoder) MediaCodec.CONFIGURE_FLAG_ENCODE else 0)
                    codec.start()
                    return PlatformOpus(codec, encoder)
                } catch (e: Exception) {
                    problem = e.message ?: e.javaClass.simpleName
                    runCatching { codec.release() }
                }
            }
            error("Opus " + if (encoder) "encoder unavailable: $problem" else "decoder unavailable: $problem")
        }
    }
}
