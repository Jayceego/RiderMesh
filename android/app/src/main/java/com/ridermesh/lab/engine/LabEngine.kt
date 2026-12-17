package com.ridermesh.lab.engine

import android.app.Application
import android.content.pm.PackageManager
import android.content.Intent
import android.os.PowerManager
import com.ridermesh.lab.session.LabSessionService
import android.net.wifi.aware.WifiAwareManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.ridermesh.lab.ui.LabUiState
import com.ridermesh.lab.ui.Peer
import com.ridermesh.lab.ui.Verification
import com.ridermesh.lab.diagnostics.*
import com.ridermesh.lab.protocol.ProbePacket
import com.ridermesh.lab.protocol.VoicePacket
import com.ridermesh.lab.audio.VoiceSession
import com.ridermesh.lab.audio.VoiceSnapshot
import java.util.concurrent.atomic.AtomicInteger
import com.ridermesh.lab.transport.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** All engine state, Nearby operations and deadline accounting are worker-confined. */
internal class LabEngine(
    private val app: Application,
    private val handler: Handler,
    private val onState: (LabUiState) -> Unit
) : LabTransport.Events {
    private var transport: LabTransport? = null
    private var voice: VoiceSession? = null
    private var voiceStats = VoiceSnapshot()
    private var helmet = false
    private var fieldTag = "Indoor"
    private var timing: VoiceTiming? = null
    private var linkPolicy = LinkPolicy()
    private var lastVoiceDrops = 0
    private var linkHealth = "Not sampled"
    private var internetPath = "Not checked"
    private var lastTransportSummary = "SDK queue unavailable"
    private fun refreshInternet() {
        internetPath = runCatching {
            val cm = app.getSystemService(ConnectivityManager::class.java)
            val caps = cm?.let { it.getNetworkCapabilities(it.activeNetwork) }
            if (caps == null) "No default network" else {
                val medium = when {
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Cellular"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                    else -> "Other"
                }
                medium + if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
                    " · internet validated by Android" else " · internet not validated"
            }
        }.getOrDefault("Default network unknown")
    }
    fun changeHelmet(value: Boolean) {
        if (voice == null && (!value || Build.VERSION.SDK_INT >= 31)) helmet = value
    }
    fun changeTag(value: String) {
        if (voice == null && value in listOf("Indoor", "Wall", "10 m", "25 m", "50 m", "100 m")) fieldTag = value
    }
    private var voiceRejected = 0
    private var voiceArchive: String? = null
    private val outboundVoiceQueue = AtomicInteger()
    private val voiceRefresh = object : Runnable {
        private var lastSave = 0L
        override fun run() {
            val active = voice ?: return
            voiceStats = active.snapshot().copy(rejectedVoice = voiceRejected)
            val peer = connectedPeer
            if (voiceStats.status == "Voice active" && peer != null && peer.id == approvedId) {
                val t = now()
                val pending = transport?.oldestPendingMs() ?: 0L
                val rtt = timing?.recentRttMs(t) ?: -1
                val drops = (voiceStats.txDrops - lastVoiceDrops).coerceAtLeast(0)
                lastVoiceDrops = voiceStats.txDrops
                val bitrate = linkPolicy.sample(pending, rtt, drops)
                active.changeBitrate(bitrate)
                linkHealth = linkPolicy.label() + " · oldest SDK pending=" + pending + "ms · recent RTT=" +
                    (if (rtt >= 0) "${rtt}ms" else if (rtt == -2) "stalled" else "unknown") +
                    " · last interval TX drops=" + drops
                timing?.tick(t) { bytes -> transport?.send(peer.id, bytes) == true }
            }
            refreshInternet()
            publish()
            val t = now()
            if (t - lastSave >= 5_000_000_000L) { lastSave = t; saveReport() }
            handler.postDelayed(this, 1000L)
        }
    }
    private var run: ProbeRun? = null
    private var approvedId: String? = null
    private var requestedId: String? = null
    private var requestedName: String? = null
    private var lastRunDuration: Int? = null
    private var generation = 0L
    private var nextRefresh = 0L
    private var nextReport = 0L
    private var lastRunRate: Int? = null
    private var lastRunStrategy: String? = null
    private var activeArchive: String? = null
    private val pacer = ProbePacer(handler)
    private var recoveryCount = 0
    var foregroundActive = false; private set
    var wakeRequested = false; private set
    var pointToPoint = true; private set
    var rate = 50; private set
    val strategyLabel: String get() = if (pointToPoint) "Point-to-point" else "Cluster"
    private var powerSummary = "Power state not checked"
    private var awareStatus = "Wi-Fi Aware not checked"
    private val awareFeature = app.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE)
    private fun refreshPower() {
        powerSummary = runCatching {
            val pm = app.getSystemService(PowerManager::class.java)
            if (pm == null) "Power state unavailable" else
                "Power saver=" + pm.isPowerSaveMode + "; battery optimization exempt=" +
                    pm.isIgnoringBatteryOptimizations(app.packageName) + "; screen interactive=" + pm.isInteractive
        }.getOrDefault("Power state unavailable")
    }
    private fun refreshAware() {
        awareStatus = if (!awareFeature) "Not declared by device" else runCatching {
            if (app.getSystemService(WifiAwareManager::class.java)?.isAvailable == true) "Declared and currently available"
            else "Declared; not currently available"
        }.getOrDefault("Declared; availability unknown")
    }
    val canStart: Boolean get() = role == "Idle" && !foregroundActive
    var radioSummary = "Radio status not checked"; private set
    var radioBlockers: List<String> = emptyList(); private set
    var role = "Idle"; private set
    var state = "Ready"; private set
    var peers: List<Peer> = emptyList(); private set
    var verification: Verification? = null; private set
    var connectedPeer: Peer? = null; private set
    var metrics = Snapshot(); private set
    var running = false; private set
    var duration = 60; private set
    var incoming = 0; private set
    var echoSkipped = 0; private set
    var sendErrors = 0; private set
    var malformed = 0; private set
    var runOutcome = "Not started"; private set
    var logLines: List<String> = emptyList(); private set
    var deviceName = "Android ${Build.MODEL.take(32)}"; private set

    fun publish() {
        check(Looper.myLooper() == handler.looper)
        onState(LabUiState(
            foregroundActive = foregroundActive, pointToPoint = pointToPoint,
            rate = rate, powerSummary = powerSummary, radioSummary = radioSummary,
            radioBlockers = radioBlockers, role = role, state = state, peers = peers,
            verification = verification, connectedPeer = connectedPeer, metrics = metrics,
            running = running, duration = duration, incoming = incoming,
            echoSkipped = echoSkipped, sendErrors = sendErrors, malformed = malformed,
            runOutcome = runOutcome, logLines = logLines, deviceName = deviceName,
            helmet = helmet, fieldTag = fieldTag, timing = timing?.summary().orEmpty(),
            awareStatus = awareStatus, internetPath = internetPath, linkHealth = linkHealth, voiceBusy = voice != null, voice = voiceStats
        ))
    }

    fun note(message: String) {
        val timestamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        logLines = (listOf("$timestamp  $message") + logLines).take(120)
    }
    fun updateReadiness(summary: String, blockers: List<String>) {
        refreshAware(); refreshPower()
        if (radioSummary != summary || radioBlockers != blockers) {
            radioSummary = summary; radioBlockers = blockers
            note("Radio status updated: " + summary.replace("\n", " | "))
        }
    }
    fun serviceStarted(wakeHeld: Boolean) {
        foregroundActive = true; wakeRequested = wakeHeld; recoveryCount = 0
        note("Foreground session started; bounded partial wake lock acquired=" + wakeHeld)
        saveReport()
    }
    fun serviceStopped() {
        foregroundActive = false; wakeRequested = false
        if (role != "Idle") reset("Foreground session ended", stopService = false)
        else stopVoice("Foreground session ended")
        note("Foreground session stopped; wake lock released")
        saveReport()
    }
    fun changeStrategy(value: Boolean) { if (canStart) pointToPoint = value }
    fun changeRate(value: Int) { if (!running && voice == null && value in listOf(10, 25, 50)) rate = value }
    fun changeDuration(value: Int) { if (!running && voice == null && value in listOf(10, 60, 600)) duration = value }
    fun setName(value: String) { if (role == "Idle") deviceName = value.take(40) }
    fun startRole(value: String) {
        if (!foregroundActive) { error("Foreground service is not active"); return }
        reset("Starting $value", stopService = false)
        val name = deviceName.trim()
        if (name.isEmpty()) { error("Enter a device label"); return }
        role = value
        try {
            transport = NearbyLabTransport(app, this, pointToPoint, handler.looper)
            if (role == "Advertise") transport?.advertise(name) else transport?.discover()
        } catch (e: Exception) { error("Unable to start: ${e.message}") }
    }
    fun request(peer: Peer) {
        if (role != "Discover" || requestedId != null || connectedPeer != null || verification != null || peer !in peers) return
        requestedId = peer.id; requestedName = peer.name
        state = "Requesting connection to ${peer.name}"
        note(state)
        transport?.connect(deviceName.trim(), peer.id)
        armPairingTimeout(peer.id)
    }
    private fun armPairingTimeout(endpoint: String) {
        val current = generation
        handler.postDelayed({
            if (generation == current && connectedPeer == null && requestedId == endpoint) reset("Pairing timed out; start again")
        }, 45_000)
    }
    override fun status(message: String) { if (connectedPeer == null && requestedId == null) state = message; note(message); saveReport() }
    override fun error(message: String) { reset(message) }
    override fun found(endpoint: String, name: String) {
        if (role == "Discover" && connectedPeer == null) {
            peers = peers.filterNot { it.id == endpoint } + Peer(endpoint, name.take(80))
            note("Discovered ${name.take(80)}")
            publish()
        }
    }
    override fun lost(endpoint: String) { peers = peers.filterNot { it.id == endpoint }; publish() }
    override fun verification(endpoint: String, name: String, code: String) {
        if (role == "Idle" || connectedPeer != null || (requestedId != null && requestedId != endpoint)) {
            transport?.verify(endpoint, false); return
        }
        requestedId = endpoint; requestedName = name.take(80)
        if (code.isBlank()) { reset("No verification code; rejected"); return }
        verification = Verification(endpoint, name.take(80), code, generation)
        state = "Compare the code on both phones"
        note("Pairing request from ${name.take(80)}")
        armPairingTimeout(endpoint)
        publish()
    }
    fun verify(expected: Verification, matches: Boolean) {
        val q = verification ?: return
        if (q != expected) return
        verification = null
        if (matches) {
            approvedId = q.id
            state = "Waiting for other phone to approve"
            transport?.verify(q.id, true)
        } else {
            transport?.verify(q.id, false)
            reset("Pairing rejected")
        }
    }
    override fun connected(endpoint: String) {
        if (approvedId != endpoint || requestedId != endpoint) {
            reset("Unverified connection refused"); return
        }
        connectedPeer = Peer(endpoint, requestedName ?: "Verified peer")
        transport?.stopDiscoveryAndAdvertising()
        peers = emptyList(); verification = null
        state = "Connected · code verified"
        note(state)
        saveReport()
    }
    override fun disconnected(endpoint: String, reason: String) {
        if (requestedId != endpoint && connectedPeer?.id != endpoint) return
        // Only recover a previously verified link; never accept a new peer by its label.
        val wasConnected = connectedPeer != null
        val previousRole = role
        if (wasConnected && foregroundActive && recoveryCount < 3 &&
            previousRole in listOf("Advertise", "Discover")) {
            recoveryCount++
            reset(reason, stopService = false)
            role = "Recovering"
            state = "Link lost; restarting discovery. Verify the new code on both phones."
            note(state)
            saveReport()
            val token = generation
            handler.postDelayed({
                if (generation == token && role == "Recovering" && foregroundActive) {
                    role = "Idle"
                    startRole(previousRole)
                }
            }, 1_500)
        } else reset(reason)
    }
    override fun received(endpoint: String, data: ByteArray, arrivalNanos: Long) {
        if (connectedPeer?.id != endpoint || approvedId != endpoint) return
        val handled = now()
        if (VoicePacket.hasMagic(data)) {
            val packet = VoicePacket.decode(data)
            if (packet == null) voiceRejected++
            else voice?.receive(packet, arrivalNanos)
            return
        }
        run?.recordCallbackQueue(handled - arrivalNanos)
        val packet = ProbePacket.decode(data)
        if (packet == null) { malformed++; return }
        if (packet.echo) {
            if (voice == null || timing?.receive(packet, arrivalNanos) != true)
                run?.receive(packet, arrivalNanos)
        }
        else {
            incoming++
            if (transport?.send(endpoint, packet.copy(echo = true).encode()) != true) echoSkipped++
            if (!running && handled >= nextRefresh) {
                nextRefresh = handled + 1_000_000_000L
                publish()
            }
            if (!running && handled >= nextReport) {
                nextReport = handled + 5_000_000_000L
                saveReport()
            }
        }
    }
    override fun sendFailure(message: String) {
        sendErrors++
        if (sendErrors <= 3 || sendErrors % 100 == 0) { note(message); publish() }
    }
    private fun now() = SystemClock.elapsedRealtimeNanos()

    private fun tick() {
        val r = run ?: return
        val peer = connectedPeer ?: return
        val t = now()
        r.tick(t) { packet ->
            val start = now()
            try { transport?.send(peer.id, packet) == true }
            finally { r.recordSendCall(now() - start) }
        }
        if (t >= nextRefresh || r.done(t)) {
            metrics = r.snapshot(t); nextRefresh = t + 1_000_000_000L
            publish()
        }
        if (r.done(t)) stopProbe("Completed; 2-second drain finished")
        else if (t >= nextReport) {
            nextReport = t + 5_000_000_000L
            saveReport()
        }
    }
    fun voiceError(message: String) {
        if (voice == null) voiceStats = voiceStats.copy(status = message)
        note(message)
        saveReport()
    }

    fun startVoice() {
        if (voice != null) return
        if (!foregroundActive || connectedPeer == null || approvedId != connectedPeer?.id ||
            running || !pointToPoint) {
            voiceError("Voice needs a verified point-to-point link and no active probe")
            return
        }
        if (app.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            voiceError("Microphone permission required")
            return
        }
        voiceRejected = 0
        timing = VoiceTiming()
        linkPolicy = LinkPolicy(); lastVoiceDrops = 0; linkHealth = "Waiting for samples"
        val session = VoiceSession(app, helmet, fieldTag, ::queueVoice, { sender, reason ->
            handler.post { voiceEnded(sender, reason) }
        })
        voice = session
        voiceStats = session.snapshot()
        // Preserve existing Windows collector compatibility: archived voice reports
        // use the recognized probe-* filename but contain their own voice section.
        voiceArchive = "probe-" + System.currentTimeMillis() + "-" +
            java.lang.Long.toHexString(SystemClock.elapsedRealtimeNanos()) + ".txt"
        note("Voice start requested locally · $fieldTag · helmet=$helmet")
        saveReport()
        session.start()
        handler.removeCallbacks(voiceRefresh)
        handler.postDelayed(voiceRefresh, 1000L)
    }

    private fun queueVoice(sender: VoiceSession, data: ByteArray, created: Long, epoch: Int) {
        if (outboundVoiceQueue.incrementAndGet() > 4) {
            outboundVoiceQueue.decrementAndGet(); sender.recordTxDrop(); return
        }
        val posted = handler.post {
            try {
                val peer = connectedPeer
                if (voice !== sender || peer == null || approvedId != peer.id ||
                    !sender.maySend(epoch) || now() - created > VoiceSession.TX_MAX_AGE_NS ||
                    transport?.send(peer.id, data) != true) {
                    sender.recordTxDrop()
                } else sender.recordSubmitted()
            } finally { outboundVoiceQueue.decrementAndGet() }
        }
        if (!posted) { outboundVoiceQueue.decrementAndGet(); sender.recordTxDrop() }
    }

    fun stopVoice(reason: String = "Voice stopped manually") {
        voice?.let {
            it.stop(reason)
            voiceStats = it.snapshot().copy(rejectedVoice = voiceRejected)
            publish()
        }
    }

    fun muteVoice(muted: Boolean) {
        val session = voice ?: return
        session.setMuted(muted)
        voiceStats = session.snapshot().copy(rejectedVoice = voiceRejected)
        note(if (muted) "Microphone transmit muted" else "Microphone transmit unmuted")
        saveReport()
    }

    private fun voiceEnded(sender: VoiceSession, reason: String) {
        if (voice !== sender) return
        handler.removeCallbacks(voiceRefresh)
        voiceStats = sender.snapshot().copy(rejectedVoice = voiceRejected)
        voice = null
        note(reason)
        saveReport(voiceArchive)
        voiceArchive = null
    }

    fun startProbe() {
        if (connectedPeer == null || running || !foregroundActive || voice != null) return
        val t = now()
        val r = ProbeRun(t, duration, rate)
        run = r; lastRunDuration = duration; lastRunRate = rate; lastRunStrategy = strategyLabel
        activeArchive = "probe-" + System.currentTimeMillis() + "-" + java.lang.Long.toHexString(r.runId) + ".txt"
        nextRefresh = t; nextReport = t + 5_000_000_000L
        metrics = Snapshot(); running = true; runOutcome = "Running"
        note("Started " + duration + "s probe at " + rate + "/s; " + strategyLabel)
        saveReport()
        pacer.start({ t -> run?.nextDeadline(t) }, ::tick)
    }
    fun stopProbe(reason: String = "Stopped manually; pending probes are unsettled") {
        val r = run ?: return
        val t = now(); r.expire(t); metrics = r.snapshot(t)
        running = false; run = null; pacer.stop()
        runOutcome = reason; note(reason)
        saveReport(activeArchive)
        activeArchive = null
    }
    fun reset(reason: String = "Disconnected manually", stopService: Boolean = true) {
        stopProbe("Interrupted: $reason")
        stopVoice("Interrupted: $reason")
        lastTransportSummary = transport?.queueSummary() ?: lastTransportSummary
        transport?.close(); transport = null
        connectedPeer = null; verification = null; peers = emptyList()
        requestedId = null; approvedId = null; requestedName = null; generation++
        role = "Idle"; state = reason; note(reason)
        if (stopService && foregroundActive) app.stopService(Intent(app, LabSessionService::class.java))
        saveReport()
    }
    fun clearCounters() {
        if (running || voice != null) return
        voiceStats = VoiceSnapshot(); voiceRejected = 0; timing = null
        metrics = Snapshot(); incoming = 0; echoSkipped = 0; sendErrors = 0; malformed = 0
        runOutcome = "Not started"; lastRunDuration = null; lastRunRate = null; lastRunStrategy = null
        logLines = emptyList()
        // History remains stored on the device, even if the displayed metrics are cleared.
        saveReport()
    }
    fun saveReport(archive: String? = null) {
        refreshPower(); refreshInternet()
        run?.let { metrics = it.snapshot(now()) }
        voice?.let { voiceStats = it.snapshot().copy(rejectedVoice = voiceRejected) }
        ReportStore.save(app, report(), archive)
        publish()
    }
    fun currentReport(): String {
        saveReport()
        return report()
    }
    fun report(): String = buildString {
        appendLine("RiderMesh Connectivity Lab v0.0.7 / Android")
        appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}; Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        appendLine("Wi-Fi Aware: $awareStatus"); appendLine(radioSummary.replace('·', '|')); appendLine("Radio blockers: " + if (radioBlockers.isEmpty()) "none" else radioBlockers.joinToString(" | ")); appendLine("State: " + state.replace('·', '|')); appendLine("Run: $runOutcome")
        appendLine("Probe planned duration: ${lastRunDuration ?: duration}s; observed elapsed: ${metrics.elapsed}s")
        appendLine("Connection strategy: " + (lastRunStrategy ?: strategyLabel) + "; probe rate=" + (lastRunRate ?: rate) + "/s")
        appendLine("Foreground active=$foregroundActive; bounded wake lock acquired at start=$wakeRequested; recovery attempts=$recoveryCount")
        appendLine(powerSummary)
        appendLine(transport?.queueSummary() ?: "Last link: $lastTransportSummary")
        appendLine("Android default network: $internetPath; local voice still uses Nearby, not cloud")
        appendLine("Engine: serialized worker; deadline clock=elapsed realtime; RTT percentiles rounded up to 1ms")
        appendLine("Scheduler missed=" + metrics.schedulerMissed + "; worker callbacks=" + metrics.callbacks +
            "; early callbacks=" + metrics.earlyCallbacks + "; max slot lateness=" + metrics.maxDeadlineLateMs + "ms")
        appendLine("Pending-window skips=" + metrics.pendingLimited + "; transport refusals=" + metrics.transportRefused +
            "; max SDK send call=" + metrics.maxSendCallMs + "ms; max SDK callback-to-worker queue=" + metrics.maxCallbackQueueMs + "ms")
        appendLine("Expected ticks for a complete run: ${(lastRunDuration ?: duration)*(lastRunRate ?: rate)}")
        appendLine("Ticks=${metrics.ticks}; submitted=${metrics.submitted}; echoed=${metrics.echoed}; timeout=${metrics.missed}; skipped=${metrics.skipped}; pending=${metrics.pending}; late/duplicate=${metrics.late}")
        appendLine("RTT<=100ms=${metrics.within100}; p50=${metrics.p50}; p95=${metrics.p95}; max scheduler gap=${metrics.maxGapMs}ms")
        appendLine("Cumulative peer probes=$incoming; echo drops=$echoSkipped; SDK send errors=$sendErrors; malformed=$malformed")
        appendLine("RTT is round trip, not voice latency. Offline conditions must be recorded manually.")
        appendLine("--- Voice diagnostics (independent of probe diagnostics) ---")
        val v = voiceStats
        appendLine("Voice: ${v.status}; muted=${v.muted}; elapsed=${v.elapsedSeconds}s")
        appendLine(v.codec)
        appendLine("Applied encoder target=${v.bitrate / 1000}kbps; outgoing link: $linkHealth")
        appendLine("Native codec self-test: ${v.codecSelfTest}")
        appendLine(v.route); appendLine(v.effects)
        appendLine("Voice captured=${v.captured}; encoded=${v.encoded}; submitted=${v.submitted}; muted/suppressed=${v.mutedFrames}; capture drops=${v.captureDrops}; TX drops=${v.txDrops}")
        appendLine("Voice received=${v.received}; decoded=${v.decoded}; missing=${v.missing}; late=${v.late}; duplicate=${v.duplicates}; overflow=${v.overflow}; resync=${v.resync}; buffered=${v.queued}; rejected=${v.rejectedVoice}")
        appendLine("Voice decode misses=${v.decodeMisses}; playback drops=${v.playbackDrops}; AudioTrack underruns=${v.underruns}; max capture gap=${v.maxCaptureGapMs}ms; max playback gap=${v.maxPlaybackGapMs}ms")
        appendLine("PCM peak amplitudes (0..32768): local unmuted capture=${v.micPeak}; remote decoded=${v.remotePeak}")
        appendLine("PLC frames=${v.concealed}; decoder resets=${v.decoderResets}; max native encode=${v.maxEncodeUs}us; max native decode=${v.maxDecodeUs}us")
        appendLine("Test label (manual): ${v.fieldTag} | helmet requested=${v.helmet} | recent receive quality=${v.quality}")
        appendLine("Adaptive target=${v.targetMs}ms; peak target=${v.peakTargetMs}ms; recent arrival variation=${v.jitterMs}ms; max short-sequence arrival gap=${v.arrivalGapMs}ms")
        appendLine("Receiver queue wait p95=${v.waitP95}ms (-1=no sample, 250=250+); peak=${v.peakWaitMs}ms; FEC attempts=${v.fecAttempts} (may use PLC)")
        timing?.let { appendLine(it.summary()) }
        appendLine("RTT and receiver queue wait do not measure mouth-to-ear latency. Mute can cause gaps. Reports contain no audio.")
        appendLine("--- Event log (newest first) ---")
        logLines.forEach { appendLine(it.replace('·', '|')) }
    }
    fun dispose() { stopVoice("Engine disposed"); pacer.stop(); transport?.close(); transport = null; handler.removeCallbacksAndMessages(null) }
}
