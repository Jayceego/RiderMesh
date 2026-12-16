package com.ridermesh.lab.ui

import android.app.Application
import android.content.pm.PackageManager
import android.net.wifi.aware.WifiAwareManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import com.ridermesh.lab.diagnostics.*
import com.ridermesh.lab.protocol.ProbePacket
import com.ridermesh.lab.transport.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class Peer(val id: String, val name: String)
data class Verification(val id: String, val name: String, val code: String)

class LabModel(private val app: Application) : AndroidViewModel(app), LabTransport.Events {
    private val handler = Handler(Looper.getMainLooper())
    private var transport: LabTransport? = null
    private var run: ProbeRun? = null
    private var approvedId: String? = null
    private var requestedId: String? = null
    private var requestedName: String? = null
    private var lastRunDuration: Int? = null
    private var generation = 0L
    private var nextRefresh = 0L
    var radioSummary by mutableStateOf("Radio status not checked"); private set
    var radioBlockers by mutableStateOf<List<String>>(emptyList()); private set
    var role by mutableStateOf("Idle"); private set
    var state by mutableStateOf("Ready"); private set
    var peers by mutableStateOf<List<Peer>>(emptyList()); private set
    var verification by mutableStateOf<Verification?>(null); private set
    var connectedPeer by mutableStateOf<Peer?>(null); private set
    var metrics by mutableStateOf(Snapshot()); private set
    var running by mutableStateOf(false); private set
    var duration by mutableStateOf(60); private set
    var incoming by mutableIntStateOf(0); private set
    var echoSkipped by mutableIntStateOf(0); private set
    var sendErrors by mutableIntStateOf(0); private set
    var malformed by mutableIntStateOf(0); private set
    var runOutcome by mutableStateOf("Not started"); private set
    var logLines by mutableStateOf<List<String>>(emptyList()); private set
    var deviceName by mutableStateOf("Android ${Build.MODEL.take(32)}"); private set
    val awareFeature = app.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE)
    val awareStatus: String
        get() = if (!awareFeature) "Not declared by device" else runCatching {
            if (app.getSystemService(WifiAwareManager::class.java)?.isAvailable == true) "Declared and currently available" else "Declared; not currently available"
        }.getOrDefault("Declared; availability unknown")

    fun note(message: String) {
        val timestamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        logLines = (listOf("$timestamp  $message") + logLines).take(120)
    }
    fun updateReadiness(summary: String, blockers: List<String>) {
        if (radioSummary != summary || radioBlockers != blockers) {
            radioSummary = summary; radioBlockers = blockers
            note("Radio status updated: " + summary.replace("\n", " | "))
        }
    }
    fun changeDuration(value: Int) { if (!running) duration = value }
    fun setName(value: String) { if (role == "Idle") deviceName = value.take(40) }
    fun startRole(value: String) {
        reset("Starting $value")
        val name = deviceName.trim()
        if (name.isEmpty()) { error("Enter a device label"); return }
        role = value
        try {
            transport = NearbyLabTransport(app, this)
            if (role == "Advertise") transport?.advertise(name) else transport?.discover()
        } catch (e: Exception) { error("Unable to start: ${e.message}") }
    }
    fun request(peer: Peer) {
        if (role != "Discover" || requestedId != null || connectedPeer != null || verification != null) return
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
    override fun status(message: String) { if (connectedPeer == null && requestedId == null) state = message; note(message) }
    override fun error(message: String) { reset(message) }
    override fun found(endpoint: String, name: String) {
        if (role == "Discover" && connectedPeer == null) {
            peers = peers.filterNot { it.id == endpoint } + Peer(endpoint, name.take(80))
            note("Discovered ${name.take(80)}")
        }
    }
    override fun lost(endpoint: String) { peers = peers.filterNot { it.id == endpoint } }
    override fun verification(endpoint: String, name: String, code: String) {
        if (role == "Idle" || connectedPeer != null || (requestedId != null && requestedId != endpoint)) {
            transport?.verify(endpoint, false); return
        }
        requestedId = endpoint; requestedName = name.take(80)
        if (code.isBlank()) { reset("No verification code; rejected"); return }
        verification = Verification(endpoint, name.take(80), code)
        state = "Compare the code on both phones"
        note("Pairing request from ${name.take(80)}")
        armPairingTimeout(endpoint)
    }
    fun verify(matches: Boolean) {
        val q = verification ?: return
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
    }
    override fun disconnected(endpoint: String, reason: String) {
        if (requestedId == endpoint || connectedPeer?.id == endpoint) reset(reason)
    }
    override fun received(endpoint: String, data: ByteArray) {
        if (connectedPeer?.id != endpoint || approvedId != endpoint) return
        val packet = ProbePacket.decode(data)
        if (packet == null) { malformed++; return }
        if (packet.echo) run?.receive(packet, now())
        else {
            incoming++
            if (transport?.send(endpoint, packet.copy(echo = true).encode()) != true) echoSkipped++
        }
    }
    override fun sendFailure(message: String) { sendErrors++; if (sendErrors <= 3 || sendErrors % 100 == 0) note(message) }
    private fun now() = SystemClock.elapsedRealtimeNanos()
    private val ticker = object : Runnable {
        override fun run() {
            val r = this@LabModel.run ?: return
            val peer = connectedPeer ?: return
            val t = now()
            r.tick(t) { transport?.send(peer.id, it) == true }
            if (t >= nextRefresh || r.done(t)) {
                metrics = r.snapshot(t); nextRefresh = t + 250_000_000L
            }
            if (r.done(t)) stopProbe("Completed; 2-second drain finished")
            else handler.postDelayed(this, 20)
        }
    }
    fun startProbe() {
        if (connectedPeer == null || running) return
        val t = now()
        run = ProbeRun(t, duration); lastRunDuration = duration; nextRefresh = t
        metrics = Snapshot(); running = true; runOutcome = "Running"
        note("Started ${duration}s probe; 20ms target interval")
        handler.post(ticker)
    }
    fun stopProbe(reason: String = "Stopped manually; pending probes are unsettled") {
        val r = run ?: return
        val t = now(); r.expire(t); metrics = r.snapshot(t)
        running = false; run = null; handler.removeCallbacks(ticker)
        runOutcome = reason; note(reason)
    }
    fun reset(reason: String = "Disconnected manually") {
        stopProbe("Interrupted: $reason")
        transport?.close(); transport = null
        connectedPeer = null; verification = null; peers = emptyList()
        requestedId = null; approvedId = null; requestedName = null; generation++
        role = "Idle"; state = reason; note(reason)
    }
    fun clearCounters() {
        if (running) return
        metrics = Snapshot(); incoming = 0; echoSkipped = 0; sendErrors = 0; malformed = 0
        runOutcome = "Not started"; lastRunDuration = null; logLines = emptyList()
    }
    fun report(): String = buildString {
        appendLine("RiderMesh Connectivity Lab v0.0.2 / Android")
        appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}; Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        appendLine("Wi-Fi Aware: $awareStatus"); appendLine(radioSummary); appendLine("Radio blockers: " + if (radioBlockers.isEmpty()) "none" else radioBlockers.joinToString(" | ")); appendLine("State: $state"); appendLine("Run: $runOutcome")
        appendLine("Probe planned duration: ${lastRunDuration ?: duration}s; observed elapsed: ${metrics.elapsed}s")
        appendLine("Expected ticks for a complete run: ${(lastRunDuration ?: duration)*50}")
        appendLine("Ticks=${metrics.ticks}; submitted=${metrics.submitted}; echoed=${metrics.echoed}; timeout=${metrics.missed}; skipped=${metrics.skipped}; pending=${metrics.pending}; late/duplicate=${metrics.late}")
        appendLine("RTT<=100ms=${metrics.within100}; p50=${metrics.p50}; p95=${metrics.p95}; max scheduler gap=${metrics.maxGapMs}ms")
        appendLine("Cumulative peer probes=$incoming; echo drops=$echoSkipped; SDK send errors=$sendErrors; malformed=$malformed")
        appendLine("RTT is round trip, not voice latency. Test traffic only. Offline conditions must be recorded manually.")
        appendLine("--- Event log (newest first) ---")
        logLines.forEach { appendLine(it) }
    }
    override fun onCleared() { handler.removeCallbacksAndMessages(null); transport?.close(); super.onCleared() }
}
