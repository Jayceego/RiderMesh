import SwiftUI

private let mint = Color(red: 0.34, green: 0.9, blue: 0.7)
private let navy = Color(red: 0.067, green: 0.10, blue: 0.13)
private let panel = Color(red: 0.11, green: 0.165, blue: 0.21)

struct LabScreen: View {
    @ObservedObject var model: LabModel
    @Environment(\.scenePhase) private var phase
    private let columns = [GridItem(.flexible()), GridItem(.flexible())]
    private func number(_ value: Double?) -> String {
        value.map { String(format: "%.1f", $0) } ?? "—"
    }
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Text("RiderMesh").font(.largeTitle.bold()).foregroundStyle(mint)
                Text("CONNECTIVITY LAB  /  v0.0.1").font(.caption).foregroundStyle(.secondary)
                VStack(alignment: .leading, spacing: 8) {
                    Text(model.state).font(.headline)
                    Text("Nearby Connections · Cluster · Two-device lab")
                    Text("Use only while stationary. Voice is not enabled in this build.").font(.caption)
                }.frame(maxWidth: .infinity, alignment: .leading).padding().background(panel, in: RoundedRectangle(cornerRadius: 14))
                TextField("Device label", text: $model.deviceName)
                    .textFieldStyle(.roundedBorder).disabled(model.role != "Idle")
                HStack {
                    Button("Advertise") { model.startRole("Advertise") }.buttonStyle(.borderedProminent)
                    Button("Discover") { model.startRole("Discover") }.buttonStyle(.borderedProminent)
                }.disabled(model.role != "Idle").frame(maxWidth: .infinity)
                if model.role != "Idle" {
                    Button("Disconnect / reset", role: .destructive) { model.reset() }.buttonStyle(.bordered)
                }
                Button("Allow optional hotspot upgrade location access") { model.requestHotspotLocation() }
                    .font(.caption).disabled(model.role != "Idle")
                if let q = model.verificationRequest {
                    VStack(alignment: .leading, spacing: 10) {
                        Text("Verify \(q.name)").font(.headline)
                        Text(q.code).font(.system(size: 36, weight: .semibold, design: .monospaced)).foregroundStyle(mint)
                        Text("Compare this exact code on both phones. Confirm only if it matches and you recognize the other rider.")
                        HStack {
                            Button("Codes match") { model.verify(true) }.buttonStyle(.borderedProminent)
                            Button("Reject", role: .destructive) { model.verify(false) }.buttonStyle(.bordered)
                        }
                    }.padding().frame(maxWidth: .infinity, alignment: .leading).background(panel, in: RoundedRectangle(cornerRadius: 14))
                }
                if model.role == "Discover" && model.connectedPeer == nil && model.verificationRequest == nil {
                    Text("Nearby devices").font(.headline)
                    if model.peers.isEmpty { Text("Waiting for an advertiser…").foregroundStyle(.secondary) }
                    ForEach(model.peers) { peer in
                        Button("Connect · \(peer.name)") { model.request(peer) }.buttonStyle(.bordered)
                    }
                }
                if let p = model.connectedPeer { Text("Verified link: \(p.name)").foregroundStyle(mint) }
                Divider()
                Text("Packet diagnostics").font(.title2.bold())
                Text("50 probes/sec target · 60-byte body · 80 bytes on wire before SDK overhead").font(.caption)
                Picker("Duration", selection: Binding(get: {model.duration}, set: {model.changeDuration($0)})) {
                    Text("10s").tag(10); Text("60s").tag(60); Text("10 min").tag(600)
                }.pickerStyle(.segmented).disabled(model.running)
                Button(model.running ? "Stop probe" : "Start probe") {
                    if model.running { model.stopProbe() } else { model.startProbe() }
                }.buttonStyle(.borderedProminent).disabled(model.connectedPeer == nil)
                Text(model.runOutcome).font(.caption)
                let s = model.metrics
                LazyVGrid(columns: columns, spacing: 10) {
                    metric("RTT p50", "\(number(s.p50)) ms")
                    metric("RTT p95", "\(number(s.p95)) ms")
                    metric("Echoed / submitted", "\(s.echoed) / \(s.submitted)")
                    metric("Timed out / skipped", "\(s.missed) / \(s.skipped)")
                    metric("RTT ≤100 ms", "\(s.within100)")
                    metric("Pending", "\(s.pending)")
                    metric("Max timer gap", "\(number(s.maxGapMs)) ms")
                    metric("Elapsed", "\(number(s.elapsed)) s")
                }
                Text("Received peer probes: \(model.incoming) · Echo drops: \(model.echoSkipped)\nSDK send errors: \(model.sendErrors) · Late/duplicate: \(s.late) · Malformed: \(model.malformed)\nScheduled ticks: \(s.ticks)").font(.caption)
                Text("Metrics are round-trip tests, not one-way audio latency. Screen-lock continuity is experimental.").font(.caption).foregroundStyle(.secondary)
                HStack {
                    ShareLink(item: model.report()) { Label("Share report", systemImage: "square.and.arrow.up") }.buttonStyle(.bordered)
                    Button("Clear metrics") { model.clearCounters() }.buttonStyle(.bordered).disabled(model.running)
                }
                Text("Event log").font(.headline)
                if model.logLines.isEmpty { Text("No events yet").foregroundStyle(.secondary) }
                ForEach(Array(model.logLines.enumerated()), id: \.offset) { _, line in
                    Text(line).font(.system(size: 11, design: .monospaced)).frame(maxWidth: .infinity, alignment: .leading)
                }
            }.padding(20)
        }
        .background(navy.ignoresSafeArea())
        .preferredColorScheme(.dark)
        .tint(mint)
        .onChange(of: phase) { value in
            model.note("Scene phase: \(String(describing: value))")
        }
    }
    private func metric(_ label: String, _ value: String) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(label).font(.caption).foregroundStyle(.secondary)
            Text(value).font(.headline.monospacedDigit()).foregroundStyle(mint)
        }.padding(12).frame(maxWidth: .infinity, minHeight: 68, alignment: .leading)
            .background(panel, in: RoundedRectangle(cornerRadius: 12))
    }
}
