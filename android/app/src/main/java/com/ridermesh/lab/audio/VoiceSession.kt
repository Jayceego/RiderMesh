package com.ridermesh.lab.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Process
import android.os.SystemClock
import com.ridermesh.lab.protocol.VoicePacket
import java.security.SecureRandom
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport

data class VoiceSnapshot(
    val status: String = "Not started", val muted: Boolean = false,
    val elapsedSeconds: Double = 0.0, val codec: String = "Opus / 48 kHz mono / 20 ms / 24 kbps target",
    val route: String = "Not initialized", val effects: String = "Not initialized",
    val captured: Int = 0, val encoded: Int = 0, val submitted: Int = 0,
    val mutedFrames: Int = 0, val captureDrops: Int = 0, val txDrops: Int = 0,
    val received: Int = 0, val decoded: Int = 0, val missing: Int = 0, val late: Int = 0,
    val duplicates: Int = 0, val overflow: Int = 0, val resync: Int = 0, val queued: Int = 0,
    val decodeMisses: Int = 0, val playbackDrops: Int = 0, val underruns: Int = 0,
    val maxCaptureGapMs: Int = 0, val maxPlaybackGapMs: Int = 0,
    val rejectedVoice: Int = 0, val micPeak: Int = 0, val remotePeak: Int = 0
)

/** Voice workers own audio resources; the networking worker never performs codec
 * or audio I/O. Callbacks carry only bounded compressed frames and counters.
 * No voice samples are retained in diagnostics or stored on disk.
 */
internal class VoiceSession(
    private val context: Context,
    private val send: (VoiceSession, ByteArray, Long, Int) -> Unit,
    private val finished: (VoiceSession, String) -> Unit
) {
    private val alive = AtomicBoolean(true)
    private val stopReason = AtomicReference<String?>(null)
    private val status = AtomicReference("Starting audio…")
    private val muteEpoch = AtomicInteger(0) // odd: muted; even: unmuted
    private val route = AtomicReference("Starting")
    private val effects = AtomicReference("Starting")
    private val codecs = AtomicReference("Opus / 48 kHz mono / 20 ms / 24 kbps target")
    private val jitter = VoiceJitter()
    private val start = now()
    @Volatile private var ended = 0L
    private val streamId = SecureRandom().nextLong().let { if (it == 0L) 1L else it }
    private val captured = AtomicInteger()
    private val encoded = AtomicInteger()
    private val submitted = AtomicInteger()
    private val mutedFrames = AtomicInteger()
    private val captureDrops = AtomicInteger()
    private val txDrops = AtomicInteger()
    private val decoded = AtomicInteger()
    private val decodeMisses = AtomicInteger()
    private val playbackDrops = AtomicInteger()
    private val underruns = AtomicInteger()
    private val maxCaptureGap = AtomicInteger()
    private val maxPlaybackGap = AtomicInteger()
    private val micPeak = AtomicInteger()
    private val remotePeak = AtomicInteger()

    fun start() { Thread({ runAudio() }, "RiderMesh-VoicePlayback").start() }
    fun stop(reason: String) {
        if (ended != 0L) return
        if (stopReason.compareAndSet(null, reason)) {
            status.set("Stopping audio…")
            alive.set(false)
        }
    }
    fun setMuted(value: Boolean) {
        while (alive.get()) {
            val old = muteEpoch.get()
            if ((old and 1 != 0) == value || muteEpoch.compareAndSet(old, old + 1)) return
        }
    }
    fun maySend(epoch: Int): Boolean = alive.get() && epoch and 1 == 0 && muteEpoch.get() == epoch
    fun recordSubmitted() { submitted.incrementAndGet() }
    fun recordTxDrop() { txDrops.incrementAndGet() }
    fun receive(packet: VoicePacket, arrival: Long) {
        if (alive.get()) {
            if (now() - arrival > TX_MAX_AGE_NS) jitter.rejectLate()
            else jitter.offer(packet, arrival)
        }
    }
    fun snapshot() : VoiceSnapshot {
        val j = jitter.snapshot()
        return VoiceSnapshot(status.get(), muteEpoch.get() and 1 != 0,
            ((ended.takeIf { it != 0L } ?: now()) - start).coerceAtLeast(0L) / 1e9,
            codecs.get(), route.get(), effects.get(), captured.get(), encoded.get(), submitted.get(),
            mutedFrames.get(), captureDrops.get(), txDrops.get(), j.accepted, decoded.get(),
            j.missing, j.late, j.duplicates, j.overflow, j.resync, j.queued,
            decodeMisses.get(), playbackDrops.get(), underruns.get(), maxCaptureGap.get(), maxPlaybackGap.get(),
            micPeak = micPeak.get(), remotePeak = remotePeak.get())
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun runAudio() {
        var manager: AudioManager? = null
        var focus: AudioFocusRequest? = null
        var oldMode: Int? = null
        var oldSpeaker = false
        var oldDevice: AudioDeviceInfo? = null
        var routeChanged = false
        var record: AudioRecord? = null
        var track: AudioTrack? = null
        var encoder: PlatformOpus? = null
        var decoder: PlatformOpus? = null
        var aec: AcousticEchoCanceler? = null
        var ns: NoiseSuppressor? = null
        var captureThread: Thread? = null
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            check(Build.VERSION.SDK_INT >= 29) { "Voice requires Android 10 or later for Opus encoding" }
            check(alive.get()) { "Voice stopped before setup" }
            val audio = requireNotNull(context.getSystemService(AudioManager::class.java))
            manager = audio
            val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(attributes)
                .setOnAudioFocusChangeListener { change ->
                    if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
                        stop("Audio focus lost; start voice again when ready")
                }.build()
            focus = request
            check(audio.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) { "Audio focus not granted; close other calls or audio apps" }
            oldMode = audio.mode
            oldSpeaker = audio.isSpeakerphoneOn
            if (Build.VERSION.SDK_INT >= 31) oldDevice = audio.communicationDevice
            audio.mode = AudioManager.MODE_IN_COMMUNICATION
            if (Build.VERSION.SDK_INT >= 31) {
                val speaker = audio.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                    ?: error("Built-in speaker route unavailable")
                check(audio.setCommunicationDevice(speaker)) { "Cannot select built-in speaker" }
                routeChanged = true
            } else {
                audio.isSpeakerphoneOn = true
                routeChanged = true
            }

            val recMin = AudioRecord.getMinBufferSize(PlatformOpus.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val playMin = AudioTrack.getMinBufferSize(PlatformOpus.SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            check(recMin > 0 && playMin > 0) { "48 kHz mono PCM not supported" }
            val rec = AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(PlatformOpus.SAMPLE_RATE)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
                .setBufferSizeInBytes(maxOf(recMin, PlatformOpus.FRAME_BYTES * 4)).build()
            record = rec
            check(rec.state == AudioRecord.STATE_INITIALIZED) { "Microphone failed to initialize" }
            aec = runCatching { if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(rec.audioSessionId) else null }.getOrNull()
            ns = runCatching { if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(rec.audioSessionId) else null }.getOrNull()
            val aecEnabled = runCatching { aec?.setEnabled(true); aec?.enabled == true }.getOrDefault(false)
            val nsEnabled = runCatching { ns?.setEnabled(true); ns?.enabled == true }.getOrDefault(false)
            effects.set("AEC enabled=$aecEnabled; noise suppression enabled=$nsEnabled (platform effects)")
            val player = AudioTrack.Builder().setAudioAttributes(attributes)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(PlatformOpus.SAMPLE_RATE)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(maxOf(playMin, PlatformOpus.FRAME_BYTES * 3)).build()
            track = player
            check(player.state == AudioTrack.STATE_INITIALIZED) { "Speaker failed to initialize" }
            val enc = PlatformOpus.create(true); encoder = enc
            val dec = PlatformOpus.create(false); decoder = dec
            codecs.set("Opus / 48 kHz mono / 20 ms / 24 kbps target; encoder=${enc.name}; decoder=${dec.name}")
            check(alive.get()) { "Voice stopped before capture" }
            rec.startRecording()
            check(rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Microphone not recording; check permission and privacy switch" }
            player.play()
            check(player.playState == AudioTrack.PLAYSTATE_PLAYING) { "AudioTrack did not start" }
            check(alive.get()) { "Voice stopped during setup" }
            status.set("Voice active")
            val capture = Thread({
                try { captureLoop(rec, enc) }
                catch (e: Exception) { if (alive.get()) stop("Capture/encode error: ${e.javaClass.simpleName}: ${e.message}") }
            }, "RiderMesh-VoiceCapture")
            captureThread = capture
            capture.start()
            playbackLoop(rec, player, dec)
        } catch (e: Exception) {
            if (alive.get()) stop("Audio startup/playback error: ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            alive.set(false)
            // Capture uses nonblocking reads and bounded MediaCodec waits. Stop it
            // before releasing resources it owns. This join never blocks the SDK worker.
            runCatching { record?.stop() }
            captureThread?.let { thread ->
                var interrupted = false
                while (thread.isAlive) {
                    try { thread.join(100) } catch (_: InterruptedException) { interrupted = true }
                }
                if (interrupted) Thread.currentThread().interrupt()
            }
            runCatching { track?.stop() }; runCatching { track?.release() }
            runCatching { aec?.release() }; runCatching { ns?.release() }
            runCatching { record?.release() }; encoder?.close(); decoder?.close()
            manager?.let { audio ->
                if (routeChanged) runCatching {
                    if (Build.VERSION.SDK_INT >= 31) {
                        audio.clearCommunicationDevice()
                        if (oldMode == AudioManager.MODE_IN_COMMUNICATION)
                            oldDevice?.let { if (audio.availableCommunicationDevices.any { d -> d.id == it.id }) audio.setCommunicationDevice(it) }
                    } else audio.isSpeakerphoneOn = oldSpeaker
                }
                oldMode?.let { mode -> runCatching { audio.mode = mode } }
                focus?.let { req -> runCatching { audio.abandonAudioFocusRequest(req) } }
            }
            val result = stopReason.get() ?: "Voice ended"
            ended = now()
            status.set(result)
            finished(this, result)
        }
    }

    private data class Meta(val sequence: Int, val at: Long, val epoch: Int)

    private fun captureLoop(record: AudioRecord, encoder: PlatformOpus) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val samples = ShortArray(PlatformOpus.FRAME_SAMPLES)
        val bytes = ByteArray(PlatformOpus.FRAME_BYTES)
        val pending = ArrayDeque<Meta>()
        var previous = now()
        var codecSequence = 0L
        var seq = 0
        var inputEpoch = muteEpoch.get()
        var suppressAfterUnmute = 0
        fun drain(wait: Long) {
            var waitUs = wait
            repeat(12) {
                val output = encoder.output(waitUs) ?: return
                waitUs = 0
                val meta = pending.pollFirst() ?: error("Unexpected Opus encoder output")
                check(VoicePacket.validOpus(output.bytes)) { "Codec returned a non-mono or non-20ms Opus packet" }
                encoded.incrementAndGet()
                if (meta.epoch and 1 != 0 || !maySend(meta.epoch)) {
                    mutedFrames.incrementAndGet()
                } else if (now() - meta.at > TX_MAX_AGE_NS) {
                    txDrops.incrementAndGet()
                } else {
                    send(this, VoicePacket(streamId, meta.sequence, output.bytes).encode(), meta.at, meta.epoch)
                }
            }
        }
        while (alive.get()) {
            var offset = 0
            val readStarted = now()
            val readEpoch = muteEpoch.get()
            while (offset < samples.size && alive.get()) {
                val n = record.read(samples, offset, samples.size - offset, AudioRecord.READ_NON_BLOCKING)
                if (n < 0) {
                    if (!alive.get()) return
                    error("AudioRecord read failed: $n")
                }
                if (n == 0) {
                    check(now() - readStarted < 500_000_000L) { "Microphone stopped supplying samples" }
                    LockSupport.parkNanos(1_000_000L)
                } else offset += n
            }
            if (!alive.get()) break
            val time = now()
            maxGap(maxCaptureGap, time - previous)
            previous = time
            captured.incrementAndGet()
            seq++
            val epoch = muteEpoch.get()
            if (epoch != inputEpoch) {
                suppressAfterUnmute = 2
                inputEpoch = epoch
            }
            // Never transmit a frame spanning a mute transition. Feed zeros to reset
            // codec history while muted and for two frames after unmute.
            val suppress = epoch and 1 != 0 || epoch != readEpoch || suppressAfterUnmute > 0
            if (suppressAfterUnmute > 0) suppressAfterUnmute--
            if (suppress) samples.fill(0)
            updatePeak(micPeak, samples.maxOf { kotlin.math.abs(it.toInt()) })
            for (i in samples.indices) {
                val v = samples[i].toInt()
                bytes[i * 2] = v.toByte()
                bytes[i * 2 + 1] = (v shr 8).toByte()
            }
            drain(0)
            if (encoder.input(bytes, codecSequence * 20_000L)) {
                codecSequence++
                pending.addLast(Meta(seq, time, if (suppress) epoch or 1 else epoch))
                drain(2_000)
                check(pending.size <= 8) { "Opus encoder stalled (more than eight queued frames)" }
            } else captureDrops.incrementAndGet()
        }
    }

    private fun playbackLoop(record: AudioRecord, track: AudioTrack, decoder: PlatformOpus) {
        val silence = ByteArray(PlatformOpus.FRAME_BYTES)
        var next = now()
        var previous = next
        var pts = 0L
        var nextRouteCheck = next
        var consecutiveDecodeMisses = 0
        while (alive.get()) {
            val t = now()
            if (t < next) {
                LockSupport.parkNanos(minOf(next - t, 2_000_000L))
                continue
            }
            maxGap(maxPlaybackGap, t - previous); previous = t
            if (t - next >= 40_000_000L) {
                jitter.skipForLatePlayback(t)
                track.pause(); track.flush(); track.play()
                playbackDrops.incrementAndGet()
                next = t
            }
            next += FRAME_NS
            if (t >= nextRouteCheck) {
                nextRouteCheck = t + 1_000_000_000L
                fun device(d: AudioDeviceInfo?) = d?.let { "${it.productName} (type ${it.type})" } ?: "unknown"
                route.set("Input: ${device(record.routedDevice)}; output: ${device(track.routedDevice)}")
                underruns.set(track.underrunCount)
            }
            val frame = jitter.poll(t)
            var pcm = silence
            val packet = frame.packet
            if (packet != null) {
                // Do not allow old decoded output to play after its time slot.
                if (decoder.input(packet.opus, pts)) {
                    val end = now() + 9_000_000L
                    for (attempt in 0 until 8) {
                        if (now() >= end) break
                        val out = decoder.output(((end - now()) / 1_000L).coerceAtLeast(0)) ?: break
                        if (out.ptsUs == pts && out.bytes.size == PlatformOpus.FRAME_BYTES) {
                            pcm = out.bytes; decoded.incrementAndGet()
                            break
                        }
                    }
                }
                if (pcm === silence) {
                    decodeMisses.incrementAndGet()
                    consecutiveDecodeMisses++
                    check(consecutiveDecodeMisses < 50) { "Opus decoder produced no timely 20ms PCM for 50 consecutive packets" }
                } else {
                    consecutiveDecodeMisses = 0
                    var peak = 0
                    for (i in pcm.indices step 2) {
                        val sample = ((pcm[i].toInt() and 255) or (pcm[i + 1].toInt() shl 8)).toShort().toInt()
                        peak = maxOf(peak, kotlin.math.abs(sample))
                    }
                    updatePeak(remotePeak, peak)
                }
            }
            pts += 20_000L
            var offset = 0
            // Bounded non-blocking writes; never queue old audio indefinitely.
            while (offset < pcm.size && alive.get()) {
                val n = track.write(pcm, offset, pcm.size - offset, AudioTrack.WRITE_NON_BLOCKING)
                if (n < 0) error("AudioTrack write failed: $n")
                offset += n
                if (offset >= pcm.size || now() >= next) break
                if (n == 0) LockSupport.parkNanos(1_000_000L)
            }
            if (offset < pcm.size && alive.get()) playbackDrops.incrementAndGet()
        }
    }

    companion object {
        const val TX_MAX_AGE_NS = 80_000_000L
        private const val FRAME_NS = 20_000_000L
        private fun now() = SystemClock.elapsedRealtimeNanos()
        private fun maxGap(counter: AtomicInteger, nanos: Long) {
            val ms = (nanos.coerceAtLeast(0L) / 1_000_000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            updatePeak(counter, ms)
        }
        private fun updatePeak(counter: AtomicInteger, value: Int) {
            var current = counter.get()
            while (value > current && !counter.compareAndSet(current, value)) current = counter.get()
        }
    }
}
