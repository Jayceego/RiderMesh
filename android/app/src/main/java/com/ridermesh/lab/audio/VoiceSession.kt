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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport

data class VoiceSnapshot(
    val status: String = "Not started", val muted: Boolean = false,
    val elapsedSeconds: Double = 0.0, val codec: String = "Opus / 48 kHz mono / 20 ms / 12–24 kbps adaptive target",
    val route: String = "Not initialized", val effects: String = "Not initialized",
    val captured: Int = 0, val encoded: Int = 0, val submitted: Int = 0,
    val mutedFrames: Int = 0, val captureDrops: Int = 0, val txDrops: Int = 0,
    val received: Int = 0, val decoded: Int = 0, val missing: Int = 0, val late: Int = 0,
    val duplicates: Int = 0, val overflow: Int = 0, val resync: Int = 0, val queued: Int = 0,
    val decodeMisses: Int = 0, val playbackDrops: Int = 0, val underruns: Int = 0,
    val maxCaptureGapMs: Int = 0, val maxPlaybackGapMs: Int = 0,
    val rejectedVoice: Int = 0, val micPeak: Int = 0, val remotePeak: Int = 0,
    val codecSelfTest: String = "Not run", val concealed: Int = 0,
    val decoderResets: Int = 0, val maxEncodeUs: Int = 0, val maxDecodeUs: Int = 0,
    val quality: String = "Waiting", val targetMs: Int = 60, val peakTargetMs: Int = 60,
    val jitterMs: Int = 0, val arrivalGapMs: Int = 0, val waitP95: Int = -1, val peakWaitMs: Int = 0,
    val fecAttempts: Int = 0, val helmet: Boolean = false, val fieldTag: String = "Indoor",
    val bitrate: Int = 24_000
)

/** Voice workers own audio resources; the networking worker never performs codec
 * or audio I/O. Callbacks carry only bounded compressed frames and counters.
 * No voice samples are retained in diagnostics or stored on disk.
 */
internal class VoiceSession(
    private val context: Context,
    private val helmet: Boolean, private val fieldTag: String,
    private val send: (VoiceSession, ByteArray, Long, Int) -> Unit,
    private val finished: (VoiceSession, String) -> Unit
) {
    private val alive = AtomicBoolean(true)
    private val stopReason = AtomicReference<String?>(null)
    private val status = AtomicReference("Starting audio…")
    private val muteEpoch = AtomicInteger(0) // odd: muted; even: unmuted
    private val route = AtomicReference("Starting")
    private val effects = AtomicReference("Starting")
    private val codecs = AtomicReference("Opus / 48 kHz mono / 20 ms / 12–24 kbps adaptive target")
    private val desiredBitrate = AtomicInteger(NativeOpus.BITRATE)
    private val appliedBitrate = AtomicInteger(NativeOpus.BITRATE)
    fun changeBitrate(value: Int) { desiredBitrate.set(value) }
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
    private val codecSelfTest = AtomicReference("Not run")
    private val fecAttempts = AtomicInteger()
    private val concealed = AtomicInteger()
    private val decoderResets = AtomicInteger()
    private val maxEncodeUs = AtomicInteger()
    private val maxDecodeUs = AtomicInteger()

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
        if (alive.get() && status.get() == "Voice active") {
            if (now() - arrival > TX_MAX_AGE_NS) jitter.rejectLate()
            else jitter.offer(packet, arrival)
        }
    }
    fun snapshot() : VoiceSnapshot {
        val j = jitter.snapshot(now())
        return VoiceSnapshot(status.get(), muteEpoch.get() and 1 != 0,
            ((ended.takeIf { it != 0L } ?: now()) - start).coerceAtLeast(0L) / 1e9,
            codecs.get(), route.get(), effects.get(), captured.get(), encoded.get(), submitted.get(),
            mutedFrames.get(), captureDrops.get(), txDrops.get(), j.accepted, decoded.get(),
            j.missing, j.late, j.duplicates, j.overflow, j.resync, j.queued,
            decodeMisses.get(), playbackDrops.get(), underruns.get(), maxCaptureGap.get(), maxPlaybackGap.get(),
            micPeak = micPeak.get(), remotePeak = remotePeak.get(),
            codecSelfTest = codecSelfTest.get(), concealed = concealed.get(),
            decoderResets = decoderResets.get(), maxEncodeUs = maxEncodeUs.get(), maxDecodeUs = maxDecodeUs.get(),
            quality = j.quality, targetMs = j.targetMs, peakTargetMs = j.peakTargetMs,
            jitterMs = j.jitterMs, arrivalGapMs = j.maxGapMs, waitP95 = j.waitP95,
            peakWaitMs = j.peakWaitMs, fecAttempts = fecAttempts.get(), helmet = helmet, fieldTag = fieldTag, bitrate = appliedBitrate.get())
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
        var headset: HelmetRoute? = null
        var record: AudioRecord? = null
        var track: AudioTrack? = null
        var encoder: NativeOpus.Encoder? = null
        var decoder: NativeOpus.Decoder? = null
        var aec: AcousticEchoCanceler? = null
        var ns: NoiseSuppressor? = null
        var captureThread: Thread? = null
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            check(Build.VERSION.SDK_INT >= 29) { "Voice requires Android 10 or later in this lab" }
            check(alive.get()) { "Voice stopped before setup" }
            status.set("Checking native audio codec…")
            codecSelfTest.set("Running")
            try { codecSelfTest.set(NativeOpus.selfTest()) }
            catch (e: Exception) {
                codecSelfTest.set("Failed: ${e.message}")
                throw e
            }
            check(alive.get()) { "Voice stopped during codec self-test" }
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
            if (helmet) {
                check(Build.VERSION.SDK_INT >= 31) { "Helmet mode requires Android 12+" }
                status.set("Connecting to helmet…")
                val selected = HelmetRoute(audio)
                headset = selected
                selected.select()
                routeChanged = true
                selected.awaitSelection { alive.get() }
            } else if (Build.VERSION.SDK_INT >= 31) {
                val speaker = audio.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                    ?: error("Built-in speaker route unavailable")
                check(audio.setCommunicationDevice(speaker)) { "Cannot select built-in speaker" }
                routeChanged = true
            } else {
                audio.isSpeakerphoneOn = true
                routeChanged = true
            }

            val recMin = AudioRecord.getMinBufferSize(NativeOpus.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val playMin = AudioTrack.getMinBufferSize(NativeOpus.SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            check(recMin > 0 && playMin > 0) { "48 kHz mono PCM not supported" }
            val rec = AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(NativeOpus.SAMPLE_RATE)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
                .setBufferSizeInBytes(maxOf(recMin, NativeOpus.FRAME_BYTES * 4)).build()
            record = rec
            check(rec.state == AudioRecord.STATE_INITIALIZED) { "Microphone failed to initialize" }
            aec = runCatching { if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(rec.audioSessionId) else null }.getOrNull()
            ns = runCatching { if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(rec.audioSessionId) else null }.getOrNull()
            val aecEnabled = runCatching { aec?.setEnabled(true); aec?.enabled == true }.getOrDefault(false)
            val nsEnabled = runCatching { ns?.setEnabled(true); ns?.enabled == true }.getOrDefault(false)
            effects.set("AEC enabled=$aecEnabled; noise suppression enabled=$nsEnabled (platform effects)")
            val player = AudioTrack.Builder().setAudioAttributes(attributes)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(NativeOpus.SAMPLE_RATE)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(maxOf(playMin, NativeOpus.FRAME_BYTES * 3)).build()
            track = player
            check(player.state == AudioTrack.STATE_INITIALIZED) { "Speaker failed to initialize" }
            val enc = NativeOpus.Encoder(); encoder = enc
            val dec = NativeOpus.Decoder(); decoder = dec
            codecs.set("Native ${NativeOpus.version()} / 48 kHz mono / 20 ms / 12–24 kbps adaptive target; synchronous encode/decode; in-band FEC + PLC")
            check(alive.get()) { "Voice stopped before capture" }
            rec.startRecording()
            check(rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Microphone not recording; check permission and privacy switch" }
            player.play()
            check(player.playState == AudioTrack.PLAYSTATE_PLAYING) { "AudioTrack did not start" }
            check(alive.get()) { "Voice stopped during setup" }
            if (headset != null) {
                status.set("Checking helmet microphone and speaker…")
                headset.confirm(rec, player, { alive.get() }) {
                    stop("Helmet route changed. Reconnect the headset and restart voice.")
                }
                route.set("Helmet microphone and speaker verified")
            }
            check(alive.get()) { "Voice stopped before activation" }
            status.set("Voice active")
            val capture = Thread({
                try { captureLoop(rec, enc) }
                catch (e: Exception) { if (alive.get()) stop("Capture/encode error: ${e.javaClass.simpleName}: ${e.message}") }
            }, "RiderMesh-VoiceCapture")
            captureThread = capture
            capture.start()
            playbackLoop(rec, player, dec, headset)
        } catch (e: Exception) {
            if (alive.get()) stop("Audio startup/playback error: ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            alive.set(false)
            // Capture uses nonblocking reads and synchronous libopus. Stop it
            // before releasing its codec. This join never blocks the SDK worker.
            headset?.release()
            if (helmet) {
                runCatching { track?.pause() }
                runCatching { track?.flush() }
            }
            runCatching { record?.stop() }
            captureThread?.let { thread ->
                var interrupted = false
                while (thread.isAlive) {
                    try { thread.join(100) } catch (_: InterruptedException) { interrupted = true }
                }
                if (interrupted) Thread.currentThread().interrupt()
            }
            // Discard queued samples on stop, including a lost headset route.
            runCatching { track?.pause() }
            runCatching { track?.flush() }
            runCatching { track?.stop() }; runCatching { track?.release() }
            runCatching { aec?.release() }; runCatching { ns?.release() }
            runCatching { record?.release() }; runCatching { encoder?.close() }; runCatching { decoder?.close() }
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

    private fun captureLoop(record: AudioRecord, encoder: NativeOpus.Encoder) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val samples = ShortArray(NativeOpus.FRAME_SAMPLES)
        var previous = now()
        var seq = 0
        var inputEpoch = muteEpoch.get()
        var suppressAfterUnmute = 0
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
            // Feed zeros to reset codec history during mute transitions.
            // Frames captured across a transition or queued before mute cannot send.
            val suppress = epoch and 1 != 0 || epoch != readEpoch || suppressAfterUnmute > 0
            if (suppressAfterUnmute > 0) suppressAfterUnmute--
            if (suppress) samples.fill(0)
            updatePeak(micPeak, samples.maxOf { kotlin.math.abs(it.toInt()) })
            val started = now()
            val target = desiredBitrate.get()
            if (target != appliedBitrate.get()) {
                encoder.setBitrate(target)
                appliedBitrate.set(target)
            }
            val packet = encoder.encode(samples)
            maxMicros(maxEncodeUs, now() - started)
            encoded.incrementAndGet()
            if (suppress || !maySend(epoch)) {
                mutedFrames.incrementAndGet()
            } else if (now() - time > TX_MAX_AGE_NS) {
                txDrops.incrementAndGet()
            } else {
                send(this, VoicePacket(streamId, seq, packet).encode(), time, epoch)
            }
        }
    }

    private fun playbackLoop(record: AudioRecord, track: AudioTrack, decoder: NativeOpus.Decoder, headset: HelmetRoute?) {
        val adjusted = ShortArray(NativeOpus.FRAME_SAMPLES + PlayoutPolicy.STEP)
        val silence = ShortArray(NativeOpus.FRAME_SAMPLES)
        val output = ShortArray(NativeOpus.FRAME_SAMPLES)
        var next = now()
        var previous = next
        var nextRouteCheck = next
        var consecutiveDecodeMisses = 0
        var lossRun = 0
        var hasDecoded = false
        fun resetCodec() {
            decoder.reset()
            decoderResets.incrementAndGet()
            lossRun = 0
            hasDecoded = false
        }
        fun decode(packet: ByteArray?, fec: Boolean = false): Boolean {
            val begun = now()
            val n = decoder.decode(packet, output, fec)
            maxMicros(maxDecodeUs, now() - begun)
            return n == output.size
        }
        fun conceal(following: VoicePacket? = null): ShortArray {
            lossRun++
            // Avoid extended synthesized speech after a peer mutes or stops.
            // PLC covers at most 3 missing 20ms frames; longer gaps use silence.
            if (hasDecoded && lossRun <= 3 && following != null) {
                fecAttempts.incrementAndGet()
                // libopus performs PLC if this packet has no in-band redundancy.
                if (decode(following.opus, true)) return output
            }
            if (hasDecoded && lossRun <= 3 && decode(null)) {
                concealed.incrementAndGet()
                return output
            }
            if (hasDecoded) resetCodec()
            return silence
        }
        while (alive.get()) {
            val t = now()
            if (t < next) {
                LockSupport.parkNanos(minOf(next - t, 2_000_000L))
                continue
            }
            maxGap(maxPlaybackGap, t - previous); previous = t
            if (t - next >= 40_000_000L) {
                jitter.skipForLatePlayback(t)
                resetCodec()
                track.pause(); track.flush(); track.play()
                playbackDrops.incrementAndGet()
                next = t
            } else if (t - next >= FRAME_NS) {
                // Don't execute multiple old output slots back-to-back.
                next = t
            }
            if (t >= nextRouteCheck) {
                headset?.verify(record, track)
                nextRouteCheck = t + if (helmet) 250_000_000L else 1_000_000_000L
                fun device(d: AudioDeviceInfo?) = d?.let { "${it.productName} (type ${it.type})" } ?: "unknown"
                route.set((if (helmet) "Helmet verified · " else "") + "Input: ${device(record.routedDevice)}; output: ${device(track.routedDevice)}")
                underruns.set(track.underrunCount)
            }

            val frame = jitter.poll(t)
            next += frame.samples * 1_000_000_000L / NativeOpus.SAMPLE_RATE
            val packet = frame.packet
            // Decoding is synchronous: one input frame, one 960-sample output.
            // No MediaCodec presentation timestamp or dequeue deadline to match.
            val pcm = if (packet != null) {
                if (frame.resetDecoder) resetCodec()
                if (decode(packet.opus)) {
                    decoded.incrementAndGet()
                    consecutiveDecodeMisses = 0
                    lossRun = 0
                    hasDecoded = true
                    updatePeak(remotePeak, output.maxOf { kotlin.math.abs(it.toInt()) })
                    output
                } else {
                    decodeMisses.incrementAndGet()
                    consecutiveDecodeMisses++
                    check(consecutiveDecodeMisses < 50) { "50 consecutive invalid Opus payloads" }
                    conceal()
                }
            } else if (frame.missing) conceal(frame.following) else {
                if (hasDecoded) resetCodec()
                silence
            }

            var offset = 0
            val size = frame.samples
            val playable = if (size == pcm.size) pcm else {
                PlayoutPolicy.resize(pcm, adjusted, size)
                adjusted
            }
            // Short-array write, length measured in samples. Bound queued audio.
            while (offset < size && alive.get()) {
                val n = track.write(playable, offset, size - offset, AudioTrack.WRITE_NON_BLOCKING)
                if (n < 0) error("AudioTrack write failed: $n")
                offset += n
                if (offset >= size || now() >= next) break
                if (n == 0) LockSupport.parkNanos(1_000_000L)
            }
            if (offset < size && alive.get()) playbackDrops.incrementAndGet()
        }
    }

    companion object {
        const val TX_MAX_AGE_NS = 80_000_000L
        private const val FRAME_NS = 20_000_000L
        private fun now() = SystemClock.elapsedRealtimeNanos()
        private fun maxMicros(counter: AtomicInteger, nanos: Long) {
            updatePeak(counter, (nanos.coerceAtLeast(0L) / 1_000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        }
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
