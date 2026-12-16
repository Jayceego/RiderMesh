import XCTest
@testable import RiderMesh

final class ProbeTests: XCTestCase {
    func testGoldenVector() {
        let expected = "524d4c3101000000fedcba987654321001020304" + String(repeating: "00", count: 60)
        let p = ProbePacket(echo: false, runID: 0xfedcba9876543210, sequence: 0x01020304)
        XCTAssertEqual(p.encode().map { String(format: "%02x", $0) }.joined(), expected)
        XCTAssertEqual(ProbePacket.decode(p.encode()), p)
        let echo = ProbePacket(echo: true, runID: p.runID, sequence: p.sequence)
        XCTAssertEqual(ProbePacket.decode(echo.encode()), echo)
        XCTAssertNil(ProbePacket.decode(Data(p.encode().dropLast())))
        var corrupt = p.encode(); corrupt[5] = 1
        XCTAssertNil(ProbePacket.decode(corrupt))
        XCTAssertNil(ProbePacket.decode(ProbePacket(echo: false, runID: 0, sequence: 0).encode()))
    }
    func testRTTDuplicateAndTimeout() {
        let run = ProbeRun(started: 0, durationSeconds: 60)
        var sent: ProbePacket?
        run.tick(now: 20_000_000) { sent = ProbePacket.decode($0); return true }
        guard let p = sent else { XCTFail("No packet encoded"); return }
        let echo = ProbePacket(echo: true, runID: p.runID, sequence: p.sequence)
        run.receive(echo, now: 60_000_000)
        run.receive(echo, now: 80_000_000)
        run.tick(now: 100_000_000) { _ in true }
        run.tick(now: 120_000_000) { _ in false }
        run.expire(now: 2_200_000_000)
        let s = run.snapshot(now: 2_200_000_000)
        XCTAssertEqual(s.ticks, 3); XCTAssertEqual(s.submitted, 2)
        XCTAssertEqual(s.echoed, 1); XCTAssertEqual(s.missed, 1)
        XCTAssertEqual(s.skipped, 1); XCTAssertEqual(s.late, 1)
        XCTAssertEqual(s.pending, 0); XCTAssertEqual(s.p95, 40)
    }
    func testLimitsAndForeignRun() {
        let run = ProbeRun(started: 0, durationSeconds: 60)
        for i in 0..<65 { run.tick(now: UInt64(i) * 20_000_000) { _ in true } }
        run.receive(ProbePacket(echo: true, runID: run.runID ^ 1, sequence: 1), now: 1_300_000_000)
        let s = run.snapshot(now: 1_300_000_000)
        XCTAssertEqual(s.pending, 64); XCTAssertEqual(s.skipped, 1); XCTAssertEqual(s.echoed, 0)
    }
}
