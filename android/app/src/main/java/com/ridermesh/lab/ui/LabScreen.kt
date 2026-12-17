package com.ridermesh.lab.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

private val Mint = Color(0xFF57E5B3)
private val Navy = Color(0xFF111A22)
private val Panel = Color(0xFF1C2A34)
private val colors = darkColorScheme(primary = Mint, onPrimary = Navy, background = Navy, surface = Panel)
private fun number(value: Double?) = value?.let { String.format(Locale.US, "%.1f", it) } ?: "—"

@Composable
fun LabScreen(m: LabModel, startRole: (String) -> Unit, startVoice: () -> Unit, refresh: () -> Unit, openSettings: (String) -> Unit, share: () -> Unit) {
    MaterialTheme(colorScheme = colors) {
        Surface(Modifier.fillMaxSize(), color = Navy) {
            Column(Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("RiderMesh", fontSize = 32.sp, fontWeight = FontWeight.Bold, color = Mint)
                Text("VOICE & CONNECTIVITY LAB  /  v0.0.7", fontSize = 12.sp, color = Color.LightGray)
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(m.state, fontWeight = FontWeight.SemiBold, fontSize = 19.sp)
                        Text("Nearby Connections · " + m.strategyLabel + " · Two-device lab")
                        Text("Wi-Fi Aware: ${m.awareStatus}", fontSize = 12.sp)
                        Text("Default network: ${m.internetPath}", fontSize = 12.sp)
                        Text("Voice: local Nearby only", fontSize = 12.sp)
                        Text("Foreground service: " + if (m.foregroundActive) "active" else "idle")
                        Text("Session limit: 20 minutes · disconnect to stop", fontSize = 12.sp)
                        Text(m.powerSummary, fontSize = 12.sp)
                        Text("Stationary testing only. Start voice explicitly on both devices.", fontSize = 12.sp)
                    }
                }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Radio readiness", style = MaterialTheme.typography.titleMedium)
                        Text(m.radioSummary, fontSize = 13.sp)
                        if (m.radioBlockers.isEmpty()) Text("Readiness checks passed; actual connection still requires testing.", color = Mint, fontSize = 12.sp)
                        else m.radioBlockers.forEach { Text(it, color = Color(0xFFFFC487), fontSize = 12.sp) }
                        Text("Both radios must be on. No internet connection is required.", fontSize = 12.sp)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { openSettings("Bluetooth") }, modifier = Modifier.weight(1f)) { Text("Bluetooth") }
                            OutlinedButton(onClick = { openSettings("Wi-Fi") }, modifier = Modifier.weight(1f)) { Text("Wi-Fi") }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { openSettings("App") }, modifier = Modifier.weight(1f)) { Text("App permissions") }
                            OutlinedButton(onClick = { openSettings("Location") }, modifier = Modifier.weight(1f)) { Text("Location") }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { openSettings("Battery") }, modifier = Modifier.weight(1f)) { Text("Battery") }
                            OutlinedButton(onClick = { openSettings("Notifications") }, modifier = Modifier.weight(1f)) { Text("Notifications") }
                        }
                        OutlinedButton(onClick = refresh, modifier = Modifier.fillMaxWidth()) { Text("Check radios again") }
                    }
                }
                Text("Connection strategy (same on both phones)")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !m.pointToPoint, onClick = { m.changeStrategy(false) }, enabled = m.canStart, label = { Text("Cluster") })
                    FilterChip(selected = m.pointToPoint, onClick = { m.changeStrategy(true) }, enabled = m.canStart, label = { Text("Point-to-point") })
                }
                OutlinedTextField(value = m.deviceName, onValueChange = m::setName, label = { Text("Device label") },
                    singleLine = true, enabled = m.canStart, modifier = Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = { startRole("Advertise") }, enabled = m.canStart, modifier = Modifier.weight(1f)) { Text("Advertise") }
                    Button(onClick = { startRole("Discover") }, enabled = m.canStart, modifier = Modifier.weight(1f)) { Text("Discover") }
                }
                if (m.role != "Idle") OutlinedButton(onClick = { m.reset() }, modifier = Modifier.fillMaxWidth()) { Text("Disconnect / reset") }
                m.verification?.let { q ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Verify ${q.name}", fontWeight = FontWeight.Bold)
                            Text(q.code, fontSize = 36.sp, fontFamily = FontFamily.Monospace, color = Mint)
                            Text("Compare this exact code on both phones. Confirm only if it matches and you recognize the other rider.")
                            Button(onClick = { m.verify(q, true) }, modifier = Modifier.fillMaxWidth()) { Text("Codes match") }
                            OutlinedButton(onClick = { m.verify(q, false) }, modifier = Modifier.fillMaxWidth()) { Text("Reject") }
                        }
                    }
                }
                if (m.role == "Discover" && m.connectedPeer == null && m.verification == null) {
                    Text("Nearby devices", style = MaterialTheme.typography.titleMedium)
                    if (m.peers.isEmpty()) Text("Waiting for an advertiser…")
                    m.peers.forEach { peer ->
                        OutlinedButton(onClick = { m.request(peer) }, modifier = Modifier.fillMaxWidth()) { Text("Connect · ${peer.name}") }
                    }
                }
                m.connectedPeer?.let { Text("Verified link: ${it.name}", color = Mint) }
                HorizontalDivider()
                Text("Live voice", style = MaterialTheme.typography.titleLarge)
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        val v = m.voice
                        Text(v.status, fontWeight = FontWeight.SemiBold, color = Mint)
                        Text("Native Opus · 48 kHz mono · 20 ms · ${v.bitrate / 1000} kbps target", fontSize = 12.sp)
                        Text("Outgoing link: ${m.linkHealth}", fontSize = 12.sp)
                        Text("Codec check: ${v.codecSelfTest}", fontSize = 12.sp)
                        Text("Audio route", fontWeight = FontWeight.SemiBold)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = !m.helmet, onClick = { m.changeHelmet(false) },
                                enabled = !m.voiceBusy, label = { Text("Phone") })
                            FilterChip(selected = m.helmet, onClick = { m.changeHelmet(true) },
                                enabled = !m.voiceBusy && android.os.Build.VERSION.SDK_INT >= 31,
                                label = { Text("Helmet") })
                        }
                        Text(if (m.helmet) "Connect one Bluetooth headset with calls enabled. Voice stops on route loss."
                            else "Phone speaker selected. Keep volume low. Helmet mode requires Android 12+.",
                            fontSize = 12.sp)
                        Text("Test location · manual label", fontWeight = FontWeight.SemiBold)
                        listOf("Indoor", "Wall", "10 m", "25 m", "50 m", "100 m").chunked(3).forEach { group ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                group.forEach { tag ->
                                    FilterChip(selected = m.fieldTag == tag, onClick = { m.changeTag(tag) },
                                        enabled = !m.voiceBusy, label = { Text(tag, fontSize = 12.sp) })
                                }
                            }
                        }
                        Text("Use point-to-point mode and start voice on both devices.", fontSize = 12.sp)
                        Button(onClick = { if (m.voiceBusy) m.stopVoice() else startVoice() },
                            enabled = m.voiceBusy || (m.connectedPeer != null && m.foregroundActive && m.pointToPoint && !m.running),
                            modifier = Modifier.fillMaxWidth()) {
                            Text(if (m.voiceBusy) "Stop voice" else "Start voice")
                        }
                        if (m.voiceBusy) {
                            OutlinedButton(onClick = { m.muteVoice(!v.muted) },
                                enabled = v.status == "Voice active", modifier = Modifier.fillMaxWidth()) {
                                Text(if (v.muted) "Unmute microphone" else "Mute microphone")
                            }
                            Text(if (v.muted) "Transmit muted · microphone stays initialized" else "Microphone live when voice is active", fontSize = 12.sp)
                        }
                        if (m.voiceBusy || v.captured > 0) {
                            Text((if (m.voiceBusy) "Incoming audio" else "Last test · ${v.fieldTag}") + " · " + v.quality,
                                fontWeight = FontWeight.Bold,
                                color = when(v.quality) {
                                    "Steady" -> Mint
                                    "Interrupted" -> Color(0xFFFF968F)
                                    "Variable" -> Color(0xFFFFC487)
                                    else -> Color.LightGray
                                })
                            Text("Buffer target ${v.targetMs} ms · arrival variation ${v.jitterMs} ms", fontSize = 13.sp)
                            if (v.waitP95 >= 0) Text("Receiver queue p95 ${if (v.waitP95 == 250) "250+" else v.waitP95.toString()} ms", fontSize = 12.sp)
                            Text(m.timing, fontSize = 12.sp)
                            Text("Network round trip excludes microphone and speaker delay.", fontSize = 12.sp)
                        }
                        Text(v.route, fontSize = 12.sp)
                        Text(v.effects, fontSize = 12.sp)
                        Text("Sent ${v.submitted} · received ${v.received} · decoded ${v.decoded}", color = Mint)
                        Text("TX drops ${v.txDrops} · missing ${v.missing} · late ${v.late} · decode misses ${v.decodeMisses}", fontSize = 12.sp)
                        Text("Elapsed ${number(v.elapsedSeconds)} s · playback drops ${v.playbackDrops}", fontSize = 12.sp)
                        Text("Peak amplitude: mic ${v.micPeak} · remote ${v.remotePeak}", fontSize = 12.sp)
                        Text("FEC attempts ${v.fecAttempts} · PLC ${v.concealed} · resets ${v.decoderResets} · max encode/decode ${v.maxEncodeUs}/${v.maxDecodeUs} µs", fontSize = 12.sp)
                        Text("Stop voice on both phones to save separate reports for this location. No audio is saved.", fontSize = 12.sp)
                    }
                }
                HorizontalDivider()
                Text("Packet diagnostics", style = MaterialTheme.typography.titleLarge)
                Text("Dedicated timing and packet worker. 80-byte probes; choose the same rate for comparisons.")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(10, 25, 50).forEach { rate ->
                        FilterChip(selected = m.rate == rate, onClick = { m.changeRate(rate) }, enabled = !m.running && !m.voiceBusy,
                            label = { Text("$rate/s") })
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(10, 60, 600).forEach { d ->
                        FilterChip(selected = m.duration == d, onClick = { m.changeDuration(d) }, enabled = !m.running && !m.voiceBusy,
                            label = { Text(if (d == 600) "10 min" else "${d}s") })
                    }
                }
                Button(onClick = { if (m.running) m.stopProbe() else m.startProbe() },
                    enabled = m.connectedPeer != null && m.foregroundActive && !m.voiceBusy, modifier = Modifier.fillMaxWidth()) {
                    Text(if (m.running) "Stop probe" else "Start probe")
                }
                Text(m.runOutcome, fontSize = 13.sp)
                val s = m.metrics
                val summary = listOf("RTT p50" to "${number(s.p50)} ms", "RTT p95" to "${number(s.p95)} ms",
                    "Echoed / submitted" to "${s.echoed} / ${s.submitted}", "Timed out / skipped" to "${s.missed} / ${s.skipped}",
                    "RTT ≤100 ms" to "${s.within100}", "Pending" to "${s.pending}",
                    "Scheduler missed" to s.schedulerMissed.toString(),
                    "SDK callback queue max" to (number(s.maxCallbackQueueMs) + " ms"),
                    "Max worker gap" to "${number(s.maxGapMs)} ms", "Elapsed" to "${number(s.elapsed)} s")
                summary.chunked(2).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        row.forEach { (label, value) ->
                            Card(Modifier.weight(1f)) {
                                Column(Modifier.padding(12.dp)) {
                                    Text(label, fontSize = 12.sp)
                                    Text(value, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, color = Mint)
                                }
                            }
                        }
                    }
                }
                Text("Received peer probes: ${m.incoming} · Echo drops: ${m.echoSkipped}\nSDK send errors: ${m.sendErrors} · Late/duplicate: ${s.late} · Malformed: ${m.malformed}\nScheduled ticks: ${s.ticks}",
                    fontSize = 12.sp)
                Text("Reports are saved privately on this phone. Metrics are round-trip, not one-way audio latency. Screen-lock continuity is experimental.", fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = share, modifier = Modifier.weight(1f)) { Text("Share report") }
                    OutlinedButton(onClick = m::clearCounters, enabled = !m.running && !m.voiceBusy, modifier = Modifier.weight(1f)) { Text("Clear metrics") }
                }
                Text("Event log", style = MaterialTheme.typography.titleMedium)
                if (m.logLines.isEmpty()) Text("No events yet")
                m.logLines.forEach { Text(it, fontSize = 11.sp, fontFamily = FontFamily.Monospace) }
            }
        }
    }
}
