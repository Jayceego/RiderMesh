import Foundation
import SwiftUI
import UIKit
import CoreLocation

struct Peer: Identifiable {
    let id: String
    let name: String
}
struct Verification {
    let id: String
    let name: String
    let code: String
}

final class LabModel: ObservableObject, LabTransportEvents {
    @Published private(set) var role = "Idle"
    @Published private(set) var state = "Ready"
    @Published private(set) var peers: [Peer] = []
    @Published private(set) var verificationRequest: Verification?
    @Published private(set) var connectedPeer: Peer?
    @Published private(set) var metrics = Snapshot()
    @Published private(set) var running = false
    @Published private(set) var duration = 60
    @Published private(set) var incoming = 0
    @Published private(set) var echoSkipped = 0
    @Published private(set) var sendErrors = 0
    @Published private(set) var malformed = 0
    @Published private(set) var runOutcome = "Not started"
    @Published private(set) var logLines: [String] = []
    @Published var deviceName = "iPhone"
    private var transport: LabTransport?
    private var run: ProbeRun?
    private var requestedID: String?
    private var approvedID: String?
    private var requestedName: String?
    private var lastRunDuration: Int?
    private var nextRefresh: UInt64 = 0
    private var ticker: Timer?
    private var generation = UUID()
    private let location = CLLocationManager()
    private let logFormatter: DateFormatter = {
        let f = DateFormatter(); f.dateFormat = "HH:mm:ss.SSS"; return f
    }()

    private func now() -> UInt64 { DispatchTime.now().uptimeNanoseconds }
    func note(_ message: String) {
        logLines.insert("\(logFormatter.string(from: Date()))  \(message)", at: 0)
        if logLines.count > 120 { logLines.removeLast(logLines.count - 120) }
    }
    func changeDuration(_ value: Int) { if !running { duration = value } }
    func requestHotspotLocation() {
        location.requestWhenInUseAuthorization()
        note("Requested location authorization for optional hotspot bandwidth upgrade")
    }
    func startRole(_ value: String) {
        reset("Starting \(value)")
        let name = String(deviceName.trimmingCharacters(in: .whitespacesAndNewlines).prefix(40))
        guard !name.isEmpty else { error("Enter a device label"); return }
        role = value
        let t = NearbyLabTransport(events: self); transport = t
        if value == "Advertise" { t.advertise(name) } else { t.discover() }
    }
    func request(_ peer: Peer) {
        guard role == "Discover", requestedID == nil, connectedPeer == nil, verificationRequest == nil else { return }
        requestedID = peer.id; requestedName = peer.name
        state = "Requesting connection to \(peer.name)"; note(state)
        transport?.connect(name: String(deviceName.prefix(40)), endpoint: peer.id)
        armPairingTimeout(peer.id)
    }
    private func armPairingTimeout(_ endpoint: String) {
        let current = generation
        DispatchQueue.main.asyncAfter(deadline: .now() + 45) { [weak self] in
            guard let self = self, self.generation == current,
                  self.connectedPeer == nil, self.requestedID == endpoint else { return }
            self.reset("Pairing timed out; start again")
        }
    }
    func status(_ message: String) {
        if connectedPeer == nil && requestedID == nil { state = message }
        note(message)
    }
    func error(_ message: String) { reset(message) }
    func found(_ endpoint: String, name: String) {
        guard role == "Discover", connectedPeer == nil else { return }
        peers.removeAll { $0.id == endpoint }
        peers.append(Peer(id: endpoint, name: name)); note("Discovered \(name)")
    }
    func lost(_ endpoint: String) { peers.removeAll { $0.id == endpoint } }
    func verification(_ endpoint: String, name: String, code: String) {
        guard role != "Idle", connectedPeer == nil, requestedID == nil || requestedID == endpoint else {
            transport?.verify(endpoint: endpoint, approved: false); return
        }
        requestedID = endpoint; requestedName = name
        guard !code.isEmpty else { reset("Missing verification code; rejected"); return }
        verificationRequest = Verification(id: endpoint, name: name, code: code)
        state = "Compare the code on both phones"; note("Pairing request from \(name)")
        armPairingTimeout(endpoint)
    }
    func verify(_ matches: Bool) {
        guard let q = verificationRequest else { return }
        verificationRequest = nil
        if matches {
            approvedID = q.id; state = "Waiting for the other phone to approve"
            transport?.verify(endpoint: q.id, approved: true)
        } else {
            transport?.verify(endpoint: q.id, approved: false)
            reset("Pairing rejected")
        }
    }
    func connected(_ endpoint: String) {
        guard approvedID == endpoint, requestedID == endpoint else { reset("Unverified connection refused"); return }
        connectedPeer = Peer(id: endpoint, name: requestedName ?? "Verified peer")
        peers = []; verificationRequest = nil
        transport?.stopDiscoveryAndAdvertising()
        state = "Connected · code verified"; note(state)
    }
    func disconnected(_ endpoint: String, reason: String) {
        if requestedID == endpoint || connectedPeer?.id == endpoint { reset(reason) }
    }
    func received(_ endpoint: String, data: Data) {
        guard connectedPeer?.id == endpoint, approvedID == endpoint else { return }
        guard let packet = ProbePacket.decode(data) else { malformed += 1; return }
        if packet.echo { run?.receive(packet, now: now()) }
        else {
            incoming += 1
            let echo = ProbePacket(echo: true, runID: packet.runID, sequence: packet.sequence)
            if transport?.send(endpoint: endpoint, data: echo.encode()) != true { echoSkipped += 1 }
        }
    }
    func sendFailure(_ message: String) {
        sendErrors += 1
        if sendErrors <= 3 || sendErrors % 100 == 0 { note(message) }
    }
    func startProbe() {
        guard connectedPeer != nil, !running else { return }
        let start = now(); run = ProbeRun(started: start, durationSeconds: duration); lastRunDuration = duration
        nextRefresh = start; metrics = Snapshot(); running = true; runOutcome = "Running"
        note("Started \(duration)s probe; 20ms target interval")
        let timer = Timer(timeInterval: 0.02, repeats: true) { [weak self] _ in self?.tick() }
        ticker = timer; RunLoop.main.add(timer, forMode: .common)
        tick()
    }
    private func tick() {
        guard let r = run, let peer = connectedPeer else { return }
        let t = now()
        r.tick(now: t) { self.transport?.send(endpoint: peer.id, data: $0) == true }
        if t >= nextRefresh || r.done(now: t) {
            metrics = r.snapshot(now: t); nextRefresh = t + 250_000_000
        }
        if r.done(now: t) { stopProbe("Completed; 2-second drain finished") }
    }
    func stopProbe(_ reason: String = "Stopped manually; pending probes are unsettled") {
        guard let r = run else { return }
        let t = now(); r.expire(now: t); metrics = r.snapshot(now: t)
        running = false; run = nil; ticker?.invalidate(); ticker = nil
        runOutcome = reason; note(reason)
    }
    func reset(_ reason: String = "Disconnected manually") {
        stopProbe("Interrupted: \(reason)")
        generation = UUID()
        transport?.close(); transport = nil
        connectedPeer = nil; verificationRequest = nil; peers = []
        requestedID = nil; approvedID = nil; requestedName = nil
        role = "Idle"; state = reason; note(reason)
    }
    func clearCounters() {
        guard !running else { return }
        metrics = Snapshot(); incoming = 0; echoSkipped = 0; sendErrors = 0; malformed = 0
        runOutcome = "Not started"; lastRunDuration = nil; logLines = []
    }
    func report() -> String {
        let device = UIDevice.current
        let p50 = metrics.p50.map { String(format: "%.1f", $0) } ?? "n/a"
        let p95 = metrics.p95.map { String(format: "%.1f", $0) } ?? "n/a"
        return """
        RiderMesh Connectivity Lab v0.0.1 / iOS
        Device label: \(deviceName); \(device.model) iOS \(device.systemVersion)
        State: \(state)
        Run: \(runOutcome)
        Probe planned duration: \(lastRunDuration ?? duration)s; observed elapsed: \(metrics.elapsed)s
        Expected ticks for a complete run: \((lastRunDuration ?? duration)*50)
        Ticks=\(metrics.ticks); submitted=\(metrics.submitted); echoed=\(metrics.echoed); timeout=\(metrics.missed); skipped=\(metrics.skipped); pending=\(metrics.pending); late/duplicate=\(metrics.late)
        RTT<=100ms=\(metrics.within100); p50=\(p50); p95=\(p95); max scheduler gap=\(metrics.maxGapMs)ms
        Cumulative peer probes=\(incoming); echo drops=\(echoSkipped); SDK send errors=\(sendErrors); malformed=\(malformed)
        RTT is round trip, not voice latency. Test traffic only. Offline conditions must be recorded manually.
        --- Event log (newest first) ---
        \(logLines.joined(separator: "\n"))
        """
    }
}
