import Foundation

protocol LabTransport: AnyObject {
    func advertise(_ name: String)
    func discover()
    func connect(name: String, endpoint: String)
    func verify(endpoint: String, approved: Bool)
    func stopDiscoveryAndAdvertising()
    func disconnect(_ endpoint: String)
    func send(endpoint: String, data: Data) -> Bool
    func close()
}

protocol LabTransportEvents: AnyObject {
    func status(_ message: String)
    func error(_ message: String)
    func found(_ endpoint: String, name: String)
    func lost(_ endpoint: String)
    func verification(_ endpoint: String, name: String, code: String)
    func connected(_ endpoint: String)
    func disconnected(_ endpoint: String, reason: String)
    func received(_ endpoint: String, data: Data)
    func sendFailure(_ message: String)
}
