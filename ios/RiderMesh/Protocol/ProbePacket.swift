import Foundation

struct ProbePacket: Equatable {
    static let size = 80
    let echo: Bool
    let runID: UInt64
    let sequence: UInt32

    func encode() -> Data {
        var bytes: [UInt8] = [0x52, 0x4d, 0x4c, 0x31, echo ? 2 : 1, 0, 0, 0]
        for shift in stride(from: 56, through: 0, by: -8) {
            bytes.append(UInt8(truncatingIfNeeded: runID >> shift))
        }
        for shift in stride(from: 24, through: 0, by: -8) {
            bytes.append(UInt8(truncatingIfNeeded: sequence >> shift))
        }
        bytes.append(contentsOf: repeatElement(0, count: 60))
        return Data(bytes)
    }

    static func decode(_ data: Data) -> ProbePacket? {
        guard data.count == size else { return nil }
        let b = [UInt8](data)
        guard Array(b[0..<4]) == [0x52, 0x4d, 0x4c, 0x31],
              b[4] == 1 || b[4] == 2, b[5] == 0, b[6] == 0, b[7] == 0,
              b[20..<80].allSatisfy({ $0 == 0 }) else { return nil }
        let id = b[8..<16].reduce(UInt64(0)) { ($0 << 8) | UInt64($1) }
        let seq = b[16..<20].reduce(UInt32(0)) { ($0 << 8) | UInt32($1) }
        guard seq != 0 else { return nil }
        return ProbePacket(echo: b[4] == 2, runID: id, sequence: seq)
    }
}
