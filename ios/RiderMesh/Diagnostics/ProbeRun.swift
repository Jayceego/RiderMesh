import Foundation

struct Snapshot {
    var elapsed = 0.0
    var ticks = 0
    var submitted = 0
    var echoed = 0
    var missed = 0
    var skipped = 0
    var pending = 0
    var late = 0
    var within100 = 0
    var p50: Double?
    var p95: Double?
    var maxGapMs = 0.0
}

final class ProbeRun {
    let runID = UInt64.random(in: UInt64.min...UInt64.max)
    let started: UInt64
    let durationSeconds: Int
    private var lastTick: UInt64
    private var pending: [UInt32: UInt64] = [:]
    private var samples: [Double] = []
    private var sequence: UInt32 = 0
    private var counters = Snapshot()

    init(started: UInt64, durationSeconds: Int) {
        self.started = started
        self.lastTick = started
        self.durationSeconds = durationSeconds
    }
    func tick(now: UInt64, send: (Data) -> Bool) {
        expire(now: now)
        counters.maxGapMs = max(counters.maxGapMs, Double(now - lastTick) / 1e6)
        lastTick = now
        guard now - started < UInt64(durationSeconds) * 1_000_000_000 else { return }
        counters.ticks += 1; sequence += 1
        guard pending.count < 64 else { counters.skipped += 1; return }
        let p = ProbePacket(echo: false, runID: runID, sequence: sequence)
        if send(p.encode()) {
            pending[sequence] = now; counters.submitted += 1
        } else { counters.skipped += 1 }
    }
    func receive(_ packet: ProbePacket, now: UInt64) {
        guard packet.echo && packet.runID == runID else { return }
        expire(now: now)
        guard let sent = pending.removeValue(forKey: packet.sequence) else {
            counters.late += 1; return
        }
        let rtt = Double(now - sent) / 1e6
        if rtt <= 100 { counters.within100 += 1 }
        samples.append(rtt)
    }
    func expire(now: UInt64) {
        let expired = pending.filter { now - $0.value >= 2_000_000_000 }.map { $0.key }
        for seq in expired { pending.removeValue(forKey: seq); counters.missed += 1 }
    }
    func done(now: UInt64) -> Bool { now - started >= UInt64(durationSeconds + 2) * 1_000_000_000 }
    func snapshot(now: UInt64) -> Snapshot {
        var s = counters
        s.elapsed = Double(now - started) / 1e9
        s.pending = pending.count; s.echoed = samples.count
        let sorted = samples.sorted()
        func percentile(_ p: Double) -> Double? {
            sorted.isEmpty ? nil : sorted[max(0, Int(ceil(p * Double(sorted.count))) - 1)]
        }
        s.p50 = percentile(0.5); s.p95 = percentile(0.95)
        return s
    }
}
