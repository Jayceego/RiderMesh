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
fun LabScreen(m: LabModel, startRole: (String) -> Unit, refresh: () -> Unit, openSettings: (String) -> Unit, share: () -> Unit) {
    MaterialTheme(colorScheme = colors) {
        Surface(Modifier.fillMaxSize(), color = Navy) {
            Column(Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("RiderMesh", fontSize = 32.sp, fontWeight = FontWeight.Bold, color = Mint)
                Text("CONNECTIVITY LAB  /  v0.0.2", fontSize = 12.sp, color = Color.LightGray)
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(m.state, fontWeight = FontWeight.SemiBold, fontSize = 19.sp)
                        Text("Nearby Connections · Cluster · Two-device lab")
                        Text("Wi-Fi Aware: ${m.awareStatus}", fontSize = 12.sp)
                        Text("Use only while stationary. Voice is not enabled in this build.", fontSize = 12.sp)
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
                        OutlinedButton(onClick = refresh, modifier = Modifier.fillMaxWidth()) { Text("Check radios again") }
                    }
                }
                OutlinedTextField(value = m.deviceName, onValueChange = m::setName, label = { Text("Device label") },
                    singleLine = true, enabled = m.role == "Idle", modifier = Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = { startRole("Advertise") }, enabled = m.role == "Idle", modifier = Modifier.weight(1f)) { Text("Advertise") }
                    Button(onClick = { startRole("Discover") }, enabled = m.role == "Idle", modifier = Modifier.weight(1f)) { Text("Discover") }
                }
                if (m.role != "Idle") OutlinedButton(onClick = { m.reset() }, modifier = Modifier.fillMaxWidth()) { Text("Disconnect / reset") }
                m.verification?.let { q ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Verify ${q.name}", fontWeight = FontWeight.Bold)
                            Text(q.code, fontSize = 36.sp, fontFamily = FontFamily.Monospace, color = Mint)
                            Text("Compare this exact code on both phones. Confirm only if it matches and you recognize the other rider.")
                            Button(onClick = { m.verify(true) }, modifier = Modifier.fillMaxWidth()) { Text("Codes match") }
                            OutlinedButton(onClick = { m.verify(false) }, modifier = Modifier.fillMaxWidth()) { Text("Reject") }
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
                Text("Packet diagnostics", style = MaterialTheme.typography.titleLarge)
                Text("50 probes/sec target · 60-byte body · 80 bytes on wire before SDK overhead")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(10, 60, 600).forEach { d ->
                        FilterChip(selected = m.duration == d, onClick = { m.changeDuration(d) }, enabled = !m.running,
                            label = { Text(if (d == 600) "10 min" else "${d}s") })
                    }
                }
                Button(onClick = { if (m.running) m.stopProbe() else m.startProbe() },
                    enabled = m.connectedPeer != null, modifier = Modifier.fillMaxWidth()) {
                    Text(if (m.running) "Stop probe" else "Start probe")
                }
                Text(m.runOutcome, fontSize = 13.sp)
                val s = m.metrics
                val summary = listOf("RTT p50" to "${number(s.p50)} ms", "RTT p95" to "${number(s.p95)} ms",
                    "Echoed / submitted" to "${s.echoed} / ${s.submitted}", "Timed out / skipped" to "${s.missed} / ${s.skipped}",
                    "RTT ≤100 ms" to "${s.within100}", "Pending" to "${s.pending}",
                    "Max timer gap" to "${number(s.maxGapMs)} ms", "Elapsed" to "${number(s.elapsed)} s")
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
                Text("Metrics are round-trip tests, not one-way audio latency. Screen-lock continuity is experimental.", fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = share, modifier = Modifier.weight(1f)) { Text("Share report") }
                    OutlinedButton(onClick = m::clearCounters, enabled = !m.running, modifier = Modifier.weight(1f)) { Text("Clear metrics") }
                }
                Text("Event log", style = MaterialTheme.typography.titleMedium)
                if (m.logLines.isEmpty()) Text("No events yet")
                m.logLines.forEach { Text(it, fontSize = 11.sp, fontFamily = FontFamily.Monospace) }
            }
        }
    }
}
